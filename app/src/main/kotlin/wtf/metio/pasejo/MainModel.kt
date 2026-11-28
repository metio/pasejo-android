// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.util.UUID
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TotpCode

/** What the activity shows; each screen gets everything it needs from here. */
sealed interface Route {
    data class Busy(val text: String) : Route
    data class Failed(val message: String) : Route
    data class RestoreFailed(val reason: String) : Route

    /** The first screen without a server device or a store file: either way in. */
    data object Welcome : Route

    /** Adding a store file: this phone's recipient, the command that adds it, and why the last file did not open. */
    data class AddFile(val recipient: String, val command: String, val problem: String?) : Route

    /** Set-up of a server device; [cancellable] when the person chose it and may go back. */
    data class Setup(
        val server: SetupField,
        val org: SetupField,
        val genesis: SetupField,
        val checkpoint: SetupField,
        val tier: Tier,
        val cancellable: Boolean = false,
    ) : Route
    data class SignIn(val server: String) : Route
    data class Locked(val fingerprint: String, val command: String, val tier: Tier?) : Route

    /** Locked without a server device: only store files to open. */
    data class FilesLocked(val tier: Tier?) : Route
    data class Stores(
        val stores: List<StoreRow>,
        val offline: Boolean,
        /** Why the server device's stores did not open while store files did. */
        val deviceProblem: String?,
        val offerAutofill: Boolean,
        val unlockChoices: List<Int>,
        val unlockSeconds: Int,
        /** Whether a server device can still be set up. */
        val canConnect: Boolean,
    ) : Route
    data class Entries(val store: StoreView) : Route
    data class Entry(val store: StoreView, val name: String, val allowCopy: Boolean) : Route
}

/** Everything the main screen shows at one moment. */
data class MainUi(
    val route: Route = Route.Busy(""),
    val lockStatus: LockStatus? = null,
    val value: Shown = Shown.Hidden,
    val code: Shown = Shown.Hidden,
    val liveCode: TotpCode? = null,
    /** Changes with every code fetched, so a countdown restarts even for an equal code. */
    val codeGeneration: Int = 0,
) {
    val navigable: Boolean
        get() = route is Route.Entries || route is Route.Entry || route is Route.AddFile || (route as? Route.Setup)?.cancellable == true
}

/** What the main screen needs from the app and the platform. */
interface MainEnvironment : Platform {
    val restoreError: String?

    /** Tries the saved device again, setting or clearing [restoreError]. */
    fun restore()
    val managed: ManagedConfig
    val keyTier: Tier?
    val supportedTier: Tier
    var chosenUnlockSeconds: Int
    var setup: SetupValues
    fun unlockSeconds(): Int
    fun reset()

    /** Forgets the server device and keeps the keys. */
    fun forgetServer()
    fun create(server: String): DeviceInterface

    /** Creates the device keys unless they exist. */
    fun ensureKeys()

    /** This phone's age recipient; needs the keys. */
    fun recipient(): String

    /** The name this phone gets as a recipient. */
    val deviceName: String
    fun autofillMissing(): Boolean
    fun copy(value: String)

    /** Opens `url` in a browser tab; fails when the phone has no browser. */
    fun browse(url: String)
}

/**
 * The main screen's state and actions. Device calls take the core's lock,
 * which a running request holds, so the device is read on the main thread
 * only while no request of the app runs; a redraw asked for meanwhile runs
 * once the last one finished.
 */
class MainModel(private val env: MainEnvironment, private val changed: (MainUi) -> Unit = {}) {
    var ui = MainUi()
        private set(value) {
            field = value
            changed(value)
        }

    private var store: StoreView? = null
    private var entry: String? = null
    private var adding = false
    private var addProblem: String? = null
    private var recipient: String? = null
    private var connecting = false

    /** Whether a request runs, during which the device must not be read here. */
    val working: Boolean get() = env.requests.busy

    /** Draws the screen the app's state calls for, hiding every shown value. */
    fun render() {
        if (working) {
            env.requests.redrawLater()
            return
        }
        val device = env.device
        val error = env.restoreError
        val route = when {
            error != null -> Route.RestoreFailed(error)
            adding -> return addFileRoute()
            device == null -> withoutDevice()
            !device.signedIn() -> Route.SignIn(device.serverUrl())
            device.organization() == null -> return join(device)
            !env.unlocked() -> return locked(device)
            else -> openRoute(device)
        }
        ui = MainUi(route = route)
    }

    private fun withoutDevice(): Route {
        val files = env.vault.files.listed()
        return when {
            connecting || (files.isEmpty() && env.managed.serverUrl != null) -> setupRoute(cancellable = connecting)
            files.isEmpty() -> Route.Welcome
            !env.unlocked() -> Route.FilesLocked(env.keyTier)
            else -> openRoute(null)
        }
    }

    private fun openRoute(device: DeviceInterface?): Route = when (val open = store) {
        null -> {
            val vault = env.vault
            Route.Stores(
                stores = vault.listed().map { StoreRow(it.label, it.view, it.file, it.problem?.let(env::describe)) },
                offline = vault.offline(),
                deviceProblem = vault.deviceError?.let(env::describe),
                offerAutofill = env.autofillMissing(),
                unlockChoices = env.managed.unlockChoices(),
                unlockSeconds = env.unlockSeconds(),
                canConnect = device == null,
            )
        }
        else -> when (val name = entry) {
            null -> Route.Entries(open)
            else -> Route.Entry(open, name, env.managed.allowCopy)
        }
    }

    /** The add-file screen, once the keys exist; creating them is a request of its own. */
    private fun addFileRoute() {
        val known = recipient
        if (known != null) {
            ui = MainUi(route = Route.AddFile(known, recipientCommand(known, env.deviceName), addProblem))
            return
        }
        busy(R.string.add_file_keys)
        work({
            env.ensureKeys()
            env.recipient()
        }) { result ->
            result.onSuccess {
                recipient = it
                render()
            }
            result.onFailure {
                adding = false
                failed(it)
            }
        }
    }

    /** Hides shown values and codes, as when the screen goes out of sight. */
    fun hide() {
        ui = ui.copy(value = Shown.Hidden, code = Shown.Hidden, liveCode = null)
    }

    fun back() {
        when {
            adding -> {
                adding = false
                addProblem = null
            }
            connecting -> connecting = false
            entry != null -> entry = null
            else -> store = null
        }
        render()
    }

    /** Leaves the welcome or the stores screen for the set-up of a server device. */
    fun connect() {
        connecting = true
        render()
    }

    /** Opens the screen that adds a store file. */
    fun addFile() {
        adding = true
        addProblem = null
        render()
    }

    /**
     * Opens and lists the document the person chose. A file that does not
     * open keeps the screen with the reason; one not encrypted to this
     * phone says how to add the phone as a recipient.
     */
    fun fileChosen(uri: String, label: String) {
        if (working) return
        val file = StoreFile("file-${UUID.randomUUID()}", uri, label)
        busy(R.string.add_file_opening)
        env.addStoreFile(file) { result ->
            result.onSuccess {
                adding = false
                addProblem = null
            }
            result.onFailure { error ->
                addProblem = if (error is MobileException.NotARecipient) env.text(R.string.add_file_not_recipient) else env.describe(error)
            }
            render()
        }
    }

    fun openStore(open: StoreView) {
        store = open
        render()
    }

    fun openEntry(name: String) {
        entry = name
        render()
    }

    fun chooseUnlock(seconds: Int) {
        env.chosenUnlockSeconds = seconds
        render()
    }

    fun lock() {
        env.lock()
        render()
    }

    /** Shows why the chosen document cannot be kept, such as a provider that grants no lasting access. */
    fun fileRefused(error: Throwable) {
        addProblem = env.describe(error)
        render()
    }

    fun reset() = work({ env.reset() }) {
        adding = false
        addProblem = null
        recipient = null
        connecting = false
        store = null
        entry = null
        render()
    }

    fun retryRestore() = work({ env.restore() }) { render() }

    fun create(values: SetupValues) {
        env.setup = values
        busy(R.string.setup_creating)
        // The device is saved only once its server checked out, and a failed
        // set-up is undone inside the request, so neither depends on this
        // screen still being there when it finishes.
        work({
            try {
                env.create(values.server).connect(values.checkpoint.ifEmpty { null })
                env.save()
            } catch (error: Exception) {
                env.forgetServer()
                throw error
            }
        }) { result ->
            result.onFailure(::failed)
            result.onSuccess {
                connecting = false
                // Open store files lock, so the next unlock opens them and
                // the new device's stores with one authentication, and the
                // locked screen shows the device for approval.
                env.lock()
                render()
            }
        }
    }

    /**
     * Opens the server's sign-in page. The pending sign-in is part of the
     * saved state, so it is saved before the browser comes to the front,
     * where the system may end the app.
     */
    fun signIn() {
        if (working) return
        val device = env.device ?: return
        work({ device.startSignIn(MainActivity.REDIRECT).also { env.save() } }) { result ->
            result.mapCatching(env::browse).onFailure(::failed)
        }
    }

    fun finishSignIn(redirect: String) {
        val device = env.device ?: return
        busy(R.string.sign_in_finishing)
        work({
            device.finishSignIn(redirect)
            env.save()
        }) { result ->
            result.onFailure(::failed)
            result.onSuccess { render() }
        }
    }

    fun unlock() {
        if (working) return
        env.unlockStores { result ->
            result.onFailure(::failed)
            result.onSuccess { render() }
        }
    }

    fun reveal(store: StoreView, name: String) = read({ it.reveal(store.id, name) }) { result ->
        ui = ui.copy(value = result.fold({ Shown.Value(it) }, { Shown.Message(env.describe(it)) }))
    }

    fun copyPassword(store: StoreView, name: String) = read({ it.reveal(store.id, name).lineSequence().first() }) { result ->
        result.onSuccess(env::copy)
        ui = ui.copy(value = copied(result))
    }

    fun showCode(store: StoreView, name: String) = read({ it.totp(store.id, name) }) { result ->
        ui = result.fold(
            { ui.copy(liveCode = it, code = Shown.Hidden, codeGeneration = ui.codeGeneration + 1) },
            { ui.copy(liveCode = null, code = Shown.Message(env.describe(it))) },
        )
    }

    /** Fetches the next code once the shown one expired, while the entry stays open. */
    fun nextCode() {
        val current = ui.route as? Route.Entry ?: return
        if (working) {
            // The expired code must not stay; the person asks for a new one.
            ui = ui.copy(liveCode = null, code = Shown.Hidden)
            return
        }
        showCode(current.store, current.name)
    }

    fun copyCode(store: StoreView, name: String) = read({ it.totp(store.id, name).code }) { result ->
        result.onSuccess(env::copy)
        ui = ui.copy(liveCode = null, code = copied(result))
    }

    private fun copied(result: Result<String>): Shown = result.fold(
        { Shown.Message(env.text(R.string.entry_copied, Clipboard.CLEAR_SECONDS)) },
        { Shown.Message(env.describe(it)) },
    )

    /**
     * Reads from the open stores and hands the result to `shown`, unless the
     * entry was left meanwhile; renders the locked screen instead when the
     * stores closed.
     */
    private fun <T> read(task: (StoreSource) -> T, shown: (Result<T>) -> Unit) {
        if (working) return
        if (!env.unlocked()) return render()
        val route = ui.route
        val stores = env.vault
        work({ task(stores).also { env.save() } }) { result ->
            if (ui.route == route) shown(result)
        }
    }

    private fun setupRoute(cancellable: Boolean): Route.Setup {
        val managed = env.managed
        val saved = env.setup
        fun field(policy: String?, value: String) = SetupField(policy ?: value, policy != null)
        return Route.Setup(
            server = field(managed.serverUrl, saved.server),
            org = field(managed.organization, saved.org),
            genesis = field(managed.genesisHash, saved.genesis),
            checkpoint = field(managed.checkpointKey, saved.checkpoint),
            tier = env.supportedTier,
            cancellable = cancellable,
        )
    }

    private fun join(device: DeviceInterface) {
        val org = env.managed.organization ?: env.setup.org
        val genesis = env.managed.genesisHash ?: env.setup.genesis
        busy(R.string.join_running)
        work({
            device.join(org, genesis).also { env.save() }
        }) { result ->
            result.onFailure(::failed)
            result.onSuccess { render() }
        }
    }

    private fun locked(device: DeviceInterface) {
        // Store files open whatever the device's approval says.
        val files = env.vault.files.listed().isNotEmpty()
        val fingerprint = device.fingerprint()
        val route = Route.Locked(fingerprint, approveCommand(device.deviceId(), fingerprint, device.organization()), env.keyTier)
        ui = MainUi(route = route)
        work({ (device.enrollment() to device.refresh()).also { env.save() } }) { result ->
            if (ui.route != route) return@work
            val status = result.fold(
                { (enrollment, org) ->
                    when {
                        org.active -> LockStatus(env.text(R.string.locked_active, org.name), canUnlock = true)
                        enrollment.pending -> LockStatus(env.text(R.string.locked_pending, org.name), canUnlock = false)
                        else -> LockStatus(env.text(R.string.locked_inactive, org.name), canUnlock = false, Tone.WARNING)
                    }
                },
                // Without the server, unlocking opens the offline copy where
                // the organization allows one; the core decides.
                { error ->
                    val offline = error is MobileException.Network
                    LockStatus(env.describe(error), canUnlock = offline, if (offline) Tone.WARNING else Tone.ERROR)
                },
            )
            ui = ui.copy(lockStatus = if (files) status.copy(canUnlock = true) else status)
        }
    }

    private fun busy(text: Int) {
        ui = MainUi(route = Route.Busy(env.text(text)))
    }

    private fun failed(error: Throwable) {
        ui = MainUi(route = Route.Failed(env.describe(error)))
    }

    private fun <T> work(task: () -> T, done: (Result<T>) -> Unit) = env.background(task, done)
}
