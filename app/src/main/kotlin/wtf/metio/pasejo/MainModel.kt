// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.util.UUID
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasswordOptions
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TotpCode

/** What a store allows on this phone: nothing beyond reading (a server's store), reading only, or edits. */
sealed interface Edits {
    data object None : Edits

    /** A store file that lists [recipient], which this phone cannot encrypt to. */
    data class ReadOnly(val recipient: String) : Edits
    data object Allowed : Edits
}

/** What the activity shows; each screen gets everything it needs from here. */
sealed interface Route {
    data class Busy(val text: String) : Route
    data class Failed(val message: String) : Route
    data class RestoreFailed(val reason: String) : Route

    /** The first screen without a server device or a store file: either way in. */
    data object Welcome : Route

    /** Creating a store file: the label typed so far and why the last attempt created nothing. */
    data class CreateFile(val label: String, val problem: String?) : Route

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
        /** Why the last save or removal from this screen failed. */
        val problem: String? = null,
    ) : Route
    data class Entries(val store: StoreView, val edits: Edits = Edits.None, val saveProblem: String? = null) : Route
    data class Entry(
        val store: StoreView,
        val name: String,
        val allowCopy: Boolean,
        val edits: Edits = Edits.None,
        /** Whether the entry's one-time password counts codes, so the next code is an edit to save. */
        val hotp: Boolean = false,
        val saveProblem: String? = null,
    ) : Route

    /**
     * Adding a secret ([new]) or changing the value of secret [name]. The
     * password generator starts from [defaults]; [generateProblem] says why
     * the last options generated nothing.
     */
    data class EditSecret(
        val store: StoreView,
        val name: String,
        val value: String,
        val new: Boolean,
        val defaults: PasswordOptions,
        val saveProblem: String? = null,
        val generateProblem: String? = null,
    ) : Route

    /** The recipients of a store file and the [command] that adds the store to the command line on a computer. */
    data class Recipients(
        val store: StoreView,
        val recipients: List<RecipientRow>,
        val edits: Edits,
        val command: String,
        val saveProblem: String? = null,
    ) : Route

    /**
     * This phone as a recipient: its age [recipient], its [deviceName]
     * among a store's recipients and the [command] that adds it to a store
     * on a computer. Without keys there is no recipient and no command.
     */
    data class ThisPhone(val recipient: String?, val deviceName: String, val command: String?) : Route

    /** Adding a recipient to a store file: what was typed and why the core refused it. */
    data class AddRecipient(val store: StoreView, val name: String, val publicKey: String, val problem: String? = null) : Route

    /** Entries the store file and this phone changed differently; the edits stay unsaved. */
    data class Conflicts(val store: StoreView, val conflicts: List<FileConflict>, val problem: String? = null) : Route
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
        get() = route is Route.Entries || route is Route.Entry || route is Route.EditSecret || route is Route.Conflicts ||
            route is Route.AddFile || route is Route.CreateFile || route is Route.Recipients || route is Route.AddRecipient ||
            route is Route.ThisPhone ||
            (route as? Route.Setup)?.cancellable == true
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

    /**
     * Asks the person where to create a new document, suggesting `name`.
     * The choice reaches [MainModel.documentCreated], a cancelled picker
     * [MainModel.documentCancelled].
     */
    fun createDocument(name: String)
    fun autofillMissing(): Boolean
    fun copy(value: String)

    /** Opens `url` in a browser tab; fails when the phone has no browser. */
    fun browse(url: String)

    /** The defaults of the password generator, which the command line's `secret generate` shares. */
    fun passwordDefaults(): PasswordOptions

    /** One password following `options`; options the core refuses throw [MobileException.Password]. */
    fun generatePassword(options: PasswordOptions): String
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
    private var creating = false
    private var createLabel = ""
    private var createProblem: String? = null
    private var recipientsOpen = false
    private var phoneOpen = false

    /** The recipient being added to the open store: what was typed and why the core refused it. */
    private data class RecipientDraft(val name: String, val publicKey: String, val problem: String?)

    private var recipientDraft: RecipientDraft? = null

    /**
     * The secret being added or changed in the open store: its original
     * name (`null` for a new one), name and value, and why the last
     * generated password failed.
     */
    private data class Draft(val original: String?, val name: String, val value: String, val generateProblem: String? = null)

    private var draft: Draft? = null
    private var conflicts: List<FileConflict>? = null
    private var saveProblem: String? = null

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
            creating -> Route.CreateFile(createLabel, createProblem)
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
            !env.unlocked() -> Route.FilesLocked(env.keyTier).also { forgetEdits() }
            else -> openRoute(null)
        }
    }

    private fun openRoute(device: DeviceInterface?): Route {
        if (phoneOpen) return phoneRoute()
        val chosen = store ?: return storesRoute(device)
        // The store as it is now, since edits change its names; a store that
        // closed meanwhile, such as a removed file, leads back to the list.
        val open = env.vault.stores().firstOrNull { it.id == chosen.id }
        if (open == null) {
            store = null
            entry = null
            recipientsOpen = false
            forgetEdits()
            return storesRoute(device)
        }
        store = open
        val editor = env.vault.editor(open.id)
        val edits = when (editor) {
            null -> Edits.None
            else -> editor.unwritable(open.id)?.let(Edits::ReadOnly) ?: Edits.Allowed
        }
        conflicts?.let { return Route.Conflicts(open, it, saveProblem) }
        recipientDraft?.let { return Route.AddRecipient(open, it.name, it.publicKey, it.problem) }
        draft?.let {
            return Route.EditSecret(open, it.name, it.value, new = it.original == null, env.passwordDefaults(), saveProblem, it.generateProblem)
        }
        if (recipientsOpen && editor != null) return recipientsRoute(open, editor, edits)
        val name = entry?.takeIf { it in open.secrets || it in open.otp }
        entry = name
        if (name == null) return Route.Entries(open, edits, saveProblem)
        val hotp = editor != null && edits == Edits.Allowed && name in open.otp && editor.hotpEntry(open.id, name)
        return Route.Entry(open, name, env.managed.allowCopy, edits, hotp, saveProblem)
    }

    /**
     * The recipients of `open`; only other recipients of a writable store
     * can be removed. The command names the store's document, which is
     * the file the person copies to the computer.
     */
    private fun recipientsRoute(open: StoreView, editor: StoreEditor, edits: Edits): Route.Recipients {
        val file = env.vault.files.listed().firstOrNull { it.id == open.id }
        return Route.Recipients(
            store = open,
            recipients = editor.recipients(open.id).map {
                RecipientRow(it.name, it.publicKey, it.device, it.supported, removable = !it.device && edits == Edits.Allowed)
            },
            edits = edits,
            command = storeAddCommand(file?.name ?: open.label, file?.label ?: open.label),
            saveProblem = saveProblem,
        )
    }

    /** This phone's screen; reading the recipient from the key store is a request of its own. */
    private fun phoneRoute(): Route {
        val name = env.deviceName
        if (env.keyTier == null) return Route.ThisPhone(null, name, null)
        val known = recipient
        if (known != null) return Route.ThisPhone(known, name, recipientCommand(known, name))
        work({ env.recipient() }) { result ->
            result.fold(
                {
                    recipient = it
                    render()
                },
                {
                    phoneOpen = false
                    failed(it)
                },
            )
        }
        return Route.Busy(env.text(R.string.this_phone_reading))
    }

    private fun storesRoute(device: DeviceInterface?): Route.Stores {
        val vault = env.vault
        return Route.Stores(
            stores = vault.listed().map {
                StoreRow(it.label, it.view, it.file, it.problem?.let(env::describe), fileId = it.fileId, unsaved = it.unsaved)
            },
            offline = vault.offline(),
            deviceProblem = vault.deviceError?.let(env::describe),
            offerAutofill = env.autofillMissing(),
            unlockChoices = env.managed.unlockChoices(),
            unlockSeconds = env.unlockSeconds(),
            canConnect = device == null,
            problem = saveProblem,
        )
    }

    /** Drops the draft, the conflicts and the last save problem; the core forgets unsaved edits on its own when it locks. */
    private fun forgetEdits() {
        draft = null
        recipientDraft = null
        conflicts = null
        saveProblem = null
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
            creating -> {
                creating = false
                createProblem = null
            }
            connecting -> connecting = false
            phoneOpen -> phoneOpen = false
            conflicts != null -> conflicts = null
            recipientDraft != null -> recipientDraft = null
            draft != null -> draft = null
            recipientsOpen -> recipientsOpen = false
            entry != null -> entry = null
            else -> store = null
        }
        saveProblem = null
        render()
    }

    /** Leaves the welcome or the stores screen for the set-up of a server device. */
    fun connect() {
        connecting = true
        render()
    }

    /** Opens the screen that shows this phone as a recipient. */
    fun openPhone() {
        phoneOpen = true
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

    /** Opens the screen that creates a new store file. */
    fun newFile() {
        creating = true
        createLabel = ""
        createProblem = null
        render()
    }

    /**
     * Creates the device keys unless they exist, then asks where to create
     * the store file, suggesting `label` plus `.age` as its name.
     */
    fun chooseLocation(label: String) {
        val name = label.trim()
        if (working || name.isEmpty()) return
        createLabel = name
        createProblem = null
        busy(R.string.add_file_keys)
        work({ env.ensureKeys() }) { result ->
            result.onFailure { createProblem = env.describe(it) }
            render()
            if (result.isSuccess) env.createDocument("$name.age")
        }
    }

    /** The picker closed without a document; nothing changes. */
    fun documentCancelled() = render()

    /**
     * Creates the store in the document the picker created, named
     * `fileName`, and lists it, after an authentication: the store's only
     * recipient is this phone. The new store opens at once on its entries.
     * A store that was not created or not written lists nothing and gives
     * up the new document.
     */
    fun documentCreated(uri: String, fileName: String) {
        // A recreated screen has lost the label; the file name stands in.
        val label = createLabel.ifEmpty { fileName.removeSuffix(".age") }
        val file = StoreFile("file-${UUID.randomUUID()}", uri, label, fileName)
        busy(R.string.create_file_creating)
        env.createStoreFile(file, env.deviceName) { result ->
            result.onSuccess {
                creating = false
                createLabel = ""
                createProblem = null
                store = env.vault.stores().firstOrNull { it.id == file.id }
                entry = null
                forgetEdits()
                recipientsOpen = false
                render()
            }
            result.onFailure { error -> createFailed(file, label, error) }
        }
    }

    /** Shows why the created document cannot be kept, such as a provider that grants no lasting access, and gives it up. */
    fun createRefused(uri: String, error: Throwable) {
        creating = true
        createProblem = env.describe(error)
        work({ env.vault.files.abandon(uri) }) { render() }
    }

    /**
     * Keeps the create screen with the reason, and gives up the new
     * document unless its store got listed, as when a lock while the
     * request ran is the failure.
     */
    private fun createFailed(file: StoreFile, label: String, error: Throwable) {
        creating = true
        createLabel = label
        createProblem = env.describe(error)
        val files = env.vault.files
        work({ if (files.listed().none { it.id == file.id }) files.abandon(file.uri) }) { render() }
    }

    fun openStore(open: StoreView) {
        store = open
        recipientsOpen = false
        saveProblem = null
        render()
    }

    fun openEntry(name: String) {
        entry = name
        saveProblem = null
        render()
    }

    /** Opens the recipients of the open store, which only a store file has. */
    fun openRecipients() {
        val open = store ?: return
        if (env.vault.editor(open.id) == null) return
        recipientsOpen = true
        saveProblem = null
        render()
    }

    /** Opens the form that adds a recipient to the open store. */
    fun addRecipient() {
        if (store == null || !recipientsOpen) return
        recipientDraft = RecipientDraft("", "", null)
        saveProblem = null
        render()
    }

    /**
     * Adds the form's recipient and saves the store. A key the core refuses
     * shows the form again with what was typed and the core's reason; a
     * save that does not write leaves the recipients screen saying why.
     */
    fun saveRecipient(name: String, publicKey: String) {
        val open = store ?: return
        if (working || recipientDraft == null) return
        val typed = RecipientDraft(name, publicKey, null)
        recipientDraft = null
        change(open, { it.addRecipient(open.id, name.trim(), publicKey.trim()) }, refused = { error ->
            recipientDraft = typed.copy(problem = env.describe(error))
            render()
        }) { render() }
    }

    /** Removes the recipient `publicKey` from later saves of `store` and saves it. */
    fun removeRecipient(store: StoreView, publicKey: String) = change(store, { it.removeRecipient(store.id, publicKey) }) { render() }

    /** Opens the form for a new secret in the open store. */
    fun addSecret() {
        if (store == null) return
        draft = Draft(null, "", "")
        saveProblem = null
        render()
    }

    /** Opens the form that changes the value of secret `name`, filled with its current value. */
    fun editSecret(store: StoreView, name: String) = read({ it.reveal(store.id, name) }) { result ->
        result.onSuccess {
            draft = Draft(name, name, it)
            saveProblem = null
            render()
        }
        result.onFailure { ui = ui.copy(value = Shown.Message(env.describe(it))) }
    }

    /**
     * Saves the form's secret and opens its entry. A new secret never
     * replaces one of the same name. The draft keeps what was typed, so a
     * save that fails shows the form again with it.
     */
    fun saveSecret(name: String, value: String) {
        val open = store ?: return
        val current = draft ?: return
        if (working) return
        val target = current.original ?: name.trim()
        draft = current.copy(name = target, value = value, generateProblem = null)
        if (current.original == null && taken(open, target)) return
        change(open, { it.setSecret(open.id, target, value) }) {
            draft = null
            entry = target
            render()
        }
    }

    /**
     * Replaces the first line of `value`, the password, with a password
     * following `options` and keeps every other line and the typed `name`.
     * Options the core refuses keep what was typed and say why.
     */
    fun generatePassword(name: String, value: String, options: PasswordOptions) {
        val current = draft ?: return
        draft = try {
            current.copy(name = name, value = withPassword(value, env.generatePassword(options)), generateProblem = null)
        } catch (error: MobileException) {
            current.copy(name = name, value = value, generateProblem = env.describe(error))
        }
        render()
    }

    fun renameSecret(store: StoreView, from: String, to: String) {
        val target = to.trim()
        if (working || target == from || taken(store, target)) return
        change(store, { it.renameSecret(store.id, from, target) }) {
            entry = target
            render()
        }
    }

    fun removeSecret(store: StoreView, name: String) = change(store, { it.removeSecret(store.id, name) }) {
        entry = null
        render()
    }

    /**
     * Advances the HOTP counter, saves it and shows the code only once the
     * document holds the advanced counter; a code whose counter was not
     * written could be handed out twice.
     */
    fun nextHotp(store: StoreView, name: String) = change(store, { it.advanceHotp(store.id, name) }) {
        work({ editorOf(store).hotpCode(store.id, name) }) { result ->
            render()
            if ((ui.route as? Route.Entry)?.name == name) {
                ui = ui.copy(code = result.fold({ Shown.Value(it) }, { Shown.Message(env.describe(it)) }), liveCode = null)
            }
        }
    }

    /** Saves the unsaved edits of `store` again. */
    fun retrySave(store: StoreView) = change(store, {}) { render() }

    /**
     * Drops the unsaved edits of `store` by opening it again from its
     * document. The core keeps the decrypted store but not the device's key,
     * so reading the document again needs an authentication.
     */
    fun discardEdits(store: StoreView) {
        if (working) return
        busy(R.string.add_file_opening)
        env.withIdentity({ identity -> editorOf(store).reopen(store.id, identity) }) { result ->
            result.onSuccess { forgetEdits() }
            result.onFailure { saveProblem = env.describe(it) }
            render()
        }
    }

    /**
     * Forgets the store file of `row` and gives up the access to its
     * document, which stays unless `delete` asks to delete it too. A delete
     * the provider refuses keeps the store listed and says why.
     */
    fun removeFile(row: StoreRow, delete: Boolean = false) {
        val id = row.fileId ?: return
        if (working) return
        work({ env.vault.files.remove(id, delete) }) { result ->
            saveProblem = result.exceptionOrNull()?.let(env::describe)
            render()
        }
    }

    /** Whether `name` is already a secret of `store`, saying so on the screen when it is. */
    private fun taken(store: StoreView, name: String): Boolean {
        val names = env.vault.stores().firstOrNull { it.id == store.id }?.secrets ?: store.secrets
        if (name !in names) return false
        saveProblem = env.text(R.string.edit_name_taken, name)
        render()
        return true
    }

    private fun editorOf(store: StoreView): StoreEditor = env.vault.editor(store.id) ?: throw MobileException.NotFound()

    /**
     * Applies `edit` to `store` and saves it as one request, then hands the
     * edit's result to `saved` once the document holds it. A save that
     * does not write keeps the edits unsaved and says why.
     */
    private fun <T> change(
        store: StoreView,
        edit: (StoreEditor) -> T,
        refused: (MobileException.File) -> Unit = ::saveFailed,
        saved: (T) -> Unit,
    ) {
        if (working) return
        if (!env.unlocked()) return render()
        busy(R.string.saving)
        work({
            val editor = editorOf(store)
            val value = try {
                edit(editor)
            } catch (error: MobileException.File) {
                throw Refused(error)
            }
            value to editor.save(store.id, null)
        }) { result ->
            result.fold(
                { (value, outcome) -> saving(store, value, outcome, authenticated = false, saved) },
                { error -> if (error is Refused) refused(error.reason) else saveFailed(error) },
            )
        }
    }

    /** The core refused an edit before anything was saved. */
    private class Refused(val reason: MobileException.File) : Exception(reason)

    /**
     * Follows one save's outcome: a document that changed meanwhile needs
     * the device's key for the merge, so the person authenticates and the
     * save runs again with it.
     */
    private fun <T> saving(store: StoreView, value: T, outcome: SaveResult, authenticated: Boolean, saved: (T) -> Unit) {
        when (outcome) {
            SaveResult.Saved -> {
                conflicts = null
                saveProblem = null
                saved(value)
            }
            SaveResult.NeedsIdentity -> {
                if (authenticated) return saveFailed(IllegalStateException("the merge needs the key again"))
                busy(R.string.saving)
                env.withIdentity({ identity -> editorOf(store).save(store.id, identity) }) { result ->
                    result.fold({ saving(store, value, it, authenticated = true, saved) }, ::saveFailed)
                }
            }
            is SaveResult.Conflicts -> {
                if (this.store?.id != store.id) {
                    this.store = store
                    entry = null
                }
                conflicts = outcome.conflicts
                saveProblem = null
                render()
            }
            is SaveResult.Unwritable -> {
                saveProblem = env.text(R.string.store_read_only, outcome.recipient)
                render()
            }
        }
    }

    private fun saveFailed(error: Throwable) {
        saveProblem = env.text(R.string.save_failed, env.describe(error))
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
        creating = false
        createProblem = null
        recipientsOpen = false
        phoneOpen = false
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
        forgetEdits()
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
