// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo.hosted

import java.net.URI
import java.util.UUID
import wtf.metio.pasejo.Identities
import wtf.metio.pasejo.Platform
import wtf.metio.pasejo.R
import wtf.metio.pasejo.SaveResult
import wtf.metio.pasejo.StoreFile
import wtf.metio.pasejo.accountPageUrl
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyClient
import wtf.metio.pasejo.core.PasskeyRefusal
import wtf.metio.pasejo.core.PasskeySignUp
import wtf.metio.pasejo.core.maxFoundingNote
import wtf.metio.pasejo.persisting
import wtf.metio.pasejo.withIdentities

/** What the sign-up shows at one moment. */
sealed interface SignUpUi {
    data class Busy(val text: String) : SignUpUi

    /**
     * What the account is, with the name it gets and the server it lives
     * on. `blocked` says that this phone cannot sign up, because it uses a
     * server already; `problem` says why.
     */
    data class Explain(val server: String, val name: String, val problem: String?, val blocked: Boolean = false) : SignUpUi

    /**
     * A passkey is saved and the account waits to be created, as after the
     * app ended between the two; the server accepts it until `expires`, in
     * milliseconds since the epoch.
     */
    data class Pending(val expires: Long, val problem: String?) : SignUpUi

    /**
     * The account exists. The server shows its recovery codes only once;
     * `lost` says that they were not shown, because the account was
     * created by an attempt whose answer never arrived, and `problem` why
     * the account page, which replaces them, did not open.
     */
    data class RecoveryCodes(val codes: List<String>, val lost: Boolean, val problem: String? = null) : SignUpUi

    /**
     * The account is signed in without an organization; founding one makes
     * this phone its first device. `founding` is what the server says about
     * the account founding one, `null` while it said nothing: whether it
     * may, and where its request for early access stands.
     */
    data class Found(val name: String, val problem: String?, val founding: Founding? = null) : SignUpUi

    /**
     * A request for early access to the server's operator, with an optional
     * note of at most `maxNote` characters.
     */
    data class Request(val note: String, val maxNote: Int, val problem: String?) : SignUpUi

    /**
     * The founding of the organization `name` was prepared and is not
     * settled: the server may hold the organization already. Finishing it is
     * safe to repeat and founds no second one. `problem` says why it did not
     * finish.
     */
    data class FoundingWaits(val name: String, val problem: String?) : SignUpUi

    /** The organization exists; the passkeys store `store` holds the account passkey on this phone alone. */
    data class Done(val organization: String, val store: String) : SignUpUi
}

/** What the sign-up needs from the app and the platform. */
interface SignUpEnvironment : Platform {
    /** The server an account is created on unless the person names another. */
    val defaultServer: String

    /** The name this phone gets as the passkeys store's recipient. */
    val deviceName: String

    /** Creates the device keys unless they exist. */
    fun ensureKeys()

    /** Creates the device for `server`, unsaved. */
    fun create(server: String): DeviceInterface

    /** Signs out and forgets the server device, keeping the keys and the store files. */
    fun forgetServer()

    /**
     * Asks where to create the passkeys store's document, suggesting
     * `name`; the choice reaches [SignUpModel.documentCreated], a closed
     * picker [SignUpModel.documentCancelled].
     */
    fun createDocument(name: String)

    /** The ceremony's client as this app; `verified` says the person authenticated for it. */
    fun passkeyClient(verified: Boolean): PasskeyClient

    /** Copies `value` to the clipboard and clears it after `seconds`. */
    fun copy(value: String, seconds: Int)

    /** Opens `url` in a browser tab; fails when the phone has no browser. */
    fun browse(url: String)

    /** Leaves the sign-up. */
    fun close()
}

/** The server named no passkey sign-up among the sign-ins it offers. */
class NoPasskeySignUpException(val server: String) : Exception()

/** The passkeys store could not be written; the core took the passkey back out and no sign-up began. */
class PasskeyNotWrittenException(val result: SaveResult) : Exception()

/**
 * Creates an account on a pasejo server with a passkey that this phone
 * keeps in a store file of its own, `passkeys`, then founds the account's
 * first organization with this phone as its first device. The core is the
 * WebAuthn client and the authenticator; this model only orders its calls,
 * writes the store file between them and says what each answer means.
 *
 * The account exists only for a passkey the file holds: the core saves the
 * passkey, the app keeps the device state and writes the file, and only
 * then asks the server to create the account. The state carries the
 * sign-up across the app ending, which [SignUpUi.Pending] finishes.
 */
class SignUpModel(
    private val env: SignUpEnvironment,
    request: Boolean = false,
    private val changed: (SignUpUi) -> Unit = {},
) {
    var ui: SignUpUi = SignUpUi.Busy("")
        private set(value) {
            field = value
            changed(value)
        }

    private var server = env.defaultServer
    private var name = ""
    private var organization = ""
    private var problem: String? = null
    private var codes: SignUpUi.RecoveryCodes? = null
    private var founded: String? = null

    /** Whether the device was created by this sign-up and is not saved yet, so leaving forgets it. */
    private var created = false

    /** What the server said about the account founding an organization, once [askedFounding] got an answer. */
    private var founding: Founding? = null
    private var askedFounding = Asked.NOT_YET

    /** Whether the person asks for early access, which the server must still offer. */
    private var requesting = request
    private var note = ""

    /** Draws the step the device's state calls for. The device is read only while no request runs. */
    fun render() {
        if (env.requests.busy) {
            env.requests.redrawLater()
            return
        }
        val device = env.device
        ui = when {
            codes != null -> codes!!
            founded != null -> SignUpUi.Done(founded!!, PASSKEYS)
            device == null -> SignUpUi.Explain(server, name, problem)
            device.pendingPasskeySignUp() != null -> SignUpUi.Pending(device.pendingPasskeySignUp()!!.expires.toLong(), problem)
            // A founding waits also once the session ended, so it comes before the signed-in steps.
            device.organization() == null && device.pendingFounding() != null -> SignUpUi.FoundingWaits(device.pendingFounding()!!, problem)
            device.signedIn() && device.organization() == null -> foundStep()
            created -> SignUpUi.Explain(server, name, problem)
            else -> SignUpUi.Explain(server, name, env.text(R.string.sign_up_blocked), blocked = true)
        }
        // Asked only once the step is drawn, since the answer draws again.
        if (device != null && ui is SignUpUi.Busy && askedFounding == Asked.NOT_YET) askFounding(device)
    }

    private fun askFounding(device: DeviceInterface) {
        askedFounding = Asked.ASKING
        env.background({ device.founding() }) { result ->
            // A server that cannot say leaves the founding to its answer.
            founding = result.getOrNull()
            askedFounding = Asked.ANSWERED
            render()
        }
    }

    /**
     * Checks that `server` takes passkey sign-ups, then asks where to keep
     * the passkeys store, unless one is listed already. `server` defaults
     * to the hosted service; `name` is what the account is called.
     */
    fun choose(server: String, name: String) {
        if (env.requests.busy || name.isBlank() || server.isBlank()) return
        this.server = server.trim()
        this.name = name.trim()
        problem = null
        busy(R.string.sign_up_checking)
        val chosen = this.server
        env.background({
            env.ensureKeys()
            val device = env.create(chosen)
            created = true
            try {
                if (!device.connect(null).passkeys) throw NoPasskeySignUpException(chosen)
            } catch (error: Exception) {
                env.forgetServer()
                created = false
                throw error
            }
        }) { result ->
            result.onFailure { return@background failed(it) }
            val listed = passkeysFile()
            if (listed != null) return@background register(listed, new = false)
            render()
            env.createDocument("$PASSKEYS.age")
        }
    }

    /** The picker closed without a document; the device of this sign-up goes. */
    fun documentCancelled() = forget(null)

    /**
     * The picker created the document `uri`, named `fileName`: the passkeys
     * store is created in it and the passkey registered, with one
     * authentication.
     */
    fun documentCreated(uri: String, fileName: String) =
        register(StoreFile("file-${UUID.randomUUID()}", uri, PASSKEYS, fileName), new = true)

    /** The picker's document cannot be kept, such as a provider that grants no lasting access. */
    fun documentRefused(uri: String, error: Throwable) {
        val files = env.vault.files
        env.background({ files.abandon(uri) }) { failed(error) }
    }

    /**
     * Authenticates, opens or creates the passkeys store `file`, keeps a
     * new passkey in it and writes it, then creates the account. The
     * authentication verifies the person for the ceremony.
     */
    private fun register(file: StoreFile, new: Boolean) {
        val device = env.device ?: return render()
        busy(R.string.sign_up_registering)
        val files = env.vault.files
        val client = env.passkeyClient(verified = true)
        var passkey = ""
        env.withIdentities({ identities ->
            if (new) files.create(file, env.deviceName, identities.fileIdentity) else open(file, identities)
            passkey = freeName(file.id)
            val saved = files.savePasskey(file.id, { stores, current ->
                device.beginPasskeySignUp(client, name, stores, file.id, passkey, current, null).save
            }, persist = env::save)
            if (saved != SaveResult.Saved) throw PasskeyNotWrittenException(saved)
            env.persisting { device.finishPasskeySignUp(files.passkeyStores) }
        }) { result ->
            if (result.isFailure && new && files.listed().none { it.id == file.id }) {
                env.background({ files.abandon(file.uri) }) {}
            }
            finished(file.id, passkey, result)
        }
    }

    /**
     * Finishes the sign-up kept in the device state, after an
     * authentication that opens its passkeys store when it is closed.
     */
    fun finish() {
        if (env.requests.busy) return
        val device = env.device ?: return render()
        val pending = device.pendingPasskeySignUp() ?: return render()
        problem = null
        busy(R.string.sign_up_registering)
        val files = env.vault.files
        env.withIdentities({ identities ->
            files.listed().firstOrNull { it.id == pending.store }?.let { open(it, identities) }
            env.persisting { device.finishPasskeySignUp(files.passkeyStores) }
        }) { finished(pending.store, pending.name, it) }
    }

    /**
     * Gives up the sign-up kept in the device state and forgets the device.
     * The saved passkey stays in the store: the server may have created an
     * account for it whose answer was lost, and the passkey is then the
     * only way into that account.
     */
    fun cancel() = forget(null)

    private fun finished(store: String, passkey: String, result: Result<PasskeySignUp>) {
        result.onSuccess {
            created = false
            codes = SignUpUi.RecoveryCodes(it.recoveryCodes, lost = false)
            return render()
        }
        val error = result.exceptionOrNull()!!
        problem = describe(error)
        when {
            error is PasskeyNotWrittenException -> forget(error)
            error is MobileException.Passkey && error.refusal == PasskeyRefusal.UNCONFIRMED -> confirm(store, passkey)
            // The sign-up is over and no account holds the passkey.
            error is MobileException.Passkey || error is MobileException.Refused -> discard(store, passkey, error)
            // A lost answer or a closed store keeps the sign-up for another try.
            else -> render()
        }
    }

    /**
     * Signs in with the passkey of a sign-up that may have created its
     * account: a sign-in that works means it did, and its recovery codes
     * were lost. A refused sign-in means no account holds the passkey.
     */
    private fun confirm(store: String, passkey: String) {
        val device = env.device ?: return render()
        val files = env.vault.files
        val client = env.passkeyClient(verified = true)
        busy(R.string.sign_up_confirming)
        env.background({ env.persisting { device.signInWithPasskey(client, files.passkeyStores, store, passkey) } }) { result ->
            result.onSuccess {
                created = false
                problem = null
                codes = SignUpUi.RecoveryCodes(emptyList(), lost = true)
                render()
            }
            result.onFailure { discard(store, passkey, it) }
        }
    }

    /** Takes the orphaned passkey out of its store, writes the store and forgets the device. */
    private fun discard(store: String, passkey: String, error: Throwable) {
        val files = env.vault.files
        env.background({
            runCatching {
                files.removePasskey(store, passkey)
                files.save(store, null)
            }
            env.forgetServer()
            created = false
        }) {
            problem = describe(error)
            render()
        }
    }

    /** Forgets the device, saying why when `error` is set. */
    private fun forget(error: Throwable?) {
        env.background({
            env.forgetServer()
            created = false
        }) {
            problem = error?.let(::describe)
            render()
        }
    }

    /**
     * Founding the organization, once the server said whether the account
     * may and where its request stands; the request's own step while the
     * person asks for early access and the server still offers it.
     */
    private fun foundStep(): SignUpUi {
        if (askedFounding != Asked.ANSWERED) return SignUpUi.Busy(env.text(R.string.founding_checking))
        if (requesting && founding?.mayRequest == true) return SignUpUi.Request(note, MAX_NOTE, problem)
        requesting = false
        return SignUpUi.Found(organization, problem, founding)
    }

    /** The app returns to the front: the operator may have decided the request meanwhile. */
    fun resumed() {
        if (askedFounding == Asked.ANSWERED) askedFounding = Asked.NOT_YET
        render()
    }

    /** Opens the request for early access. */
    fun requestAccess() {
        if (env.requests.busy) return
        requesting = true
        problem = null
        render()
    }

    /**
     * Asks the operator for early access with `note`, which may be empty.
     * The core refuses a note the server would refuse before sending it.
     */
    fun sendRequest(note: String) {
        if (env.requests.busy) return
        val device = env.device ?: return render()
        this.note = note
        problem = null
        busy(R.string.founding_requesting)
        env.background({ device.requestFounding(note.trim().ifEmpty { null }) }) { result ->
            result.onSuccess {
                requesting = false
                this.note = ""
                askedFounding = Asked.NOT_YET
            }
            result.onFailure { problem = describe(it) }
            render()
        }
    }

    /** Leaves the request without sending it. */
    fun cancelRequest() {
        if (env.requests.busy) return
        requesting = false
        problem = null
        render()
    }

    /**
     * Opens the account's page on the server, which replaces lost recovery
     * codes. The step stays, so the person comes back to it.
     */
    fun openAccountPage() {
        if (env.requests.busy) return
        val device = env.device ?: return render()
        val opened = runCatching { env.browse(accountPageUrl(device.serverUrl())) }
        codes = codes?.copy(problem = opened.exceptionOrNull()?.let(::describe))
        render()
    }

    /** The person read the recovery codes; founding the organization comes next. */
    fun codesKept() {
        codes = null
        render()
    }

    /** Copies one recovery code, cleared after the usual time. */
    fun copy(code: String) = env.copy(code, CLIPBOARD_SECONDS)

    /**
     * Founds the organization `name` with this phone as its first device.
     * The server decides whether the account may found one; a refused
     * founding keeps the account signed in for a later try.
     */
    fun found(name: String) {
        if (env.requests.busy || name.isBlank()) return
        val device = env.device ?: return render()
        organization = name.trim()
        settleFounding(device) { device.beginFounding(organization) }
    }

    /** Finishes the founding kept in the device state, whose answer was lost or whose request was never sent. */
    fun finishFounding() {
        if (env.requests.busy) return
        val device = env.device ?: return render()
        val waiting = device.pendingFounding() ?: return render()
        // A founding the server refuses leads back to the form with its name.
        organization = waiting
        settleFounding(device) { waiting }
    }

    /**
     * Sends the founding that `prepare` names. The device state is saved
     * before the request, so an app that ends after it finishes the same
     * founding at the next start instead of founding a second organization;
     * a save that fails sends nothing. The step that follows is read from
     * the device and not from the error, since the core alone knows whether
     * the founding still waits, and the phone may be in its organization
     * although the save after the answer failed.
     */
    private fun settleFounding(device: DeviceInterface, prepare: () -> String) {
        problem = null
        busy(R.string.sign_up_founding)
        env.background({
            val name = prepare()
            env.save()
            runCatching { env.persisting { device.finishFounding() } }.onFailure { if (device.organization() == null) throw it }
            name
        }) { result ->
            result.onSuccess {
                founded = it
                // The next unlock opens the passkeys store and the new
                // organization's stores with one authentication.
                env.lock()
            }
            result.onFailure {
                problem = describe(it)
                // The refusal may come with a request for early access to offer.
                askedFounding = Asked.NOT_YET
            }
            render()
        }
    }

    /** Leaves the sign-up; a device this sign-up created and nothing kept is forgotten first. */
    fun back() {
        if (env.requests.busy) return
        val device = env.device
        if (created && device != null && device.pendingPasskeySignUp() == null && !device.signedIn()) {
            env.background({ env.forgetServer() }) { env.close() }
        } else {
            env.close()
        }
    }

    fun done() = env.close()

    private fun open(file: StoreFile, identities: Identities) {
        val files = env.vault.files
        if (files.stores().none { it.id == file.id }) files.open(identities, files.fetch(listOf(file)))
    }

    /** The listed passkeys store, which a sign-up after an earlier one keeps its passkey in too. */
    private fun passkeysFile(): StoreFile? = env.vault.files.listed().firstOrNull { it.label == PASSKEYS && it.git == null }

    /** The host of the server, or a free variant of it, as the name of the passkey in the open `store`. */
    private fun freeName(store: String): String {
        val taken = env.vault.files.passkeys().firstOrNull { it.first == store }?.second.orEmpty().map { it.name }.toSet()
        val host = runCatching { URI(server).host }.getOrNull() ?: server
        return generateSequence(1) { it + 1 }.map { if (it == 1) host else "$host-$it" }.first { it !in taken }
    }

    private fun describe(error: Throwable): String = when (error) {
        is NoPasskeySignUpException -> env.text(R.string.sign_up_no_passkeys, error.server)
        is PasskeyNotWrittenException -> env.text(R.string.sign_up_not_written)
        else -> env.describe(error)
    }

    private fun failed(error: Throwable) {
        problem = describe(error)
        render()
    }

    private fun busy(text: Int) {
        ui = SignUpUi.Busy(env.text(text))
    }

    private enum class Asked { NOT_YET, ASKING, ANSWERED }

    companion object {
        /** The label of the store file that keeps the account passkey. */
        const val PASSKEYS = "passkeys"
        private const val CLIPBOARD_SECONDS = 45
        private val MAX_NOTE = maxFoundingNote().toInt()
    }
}
