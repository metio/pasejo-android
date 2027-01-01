// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyOffer
import wtf.metio.pasejo.core.PasskeyRefusal
import wtf.metio.pasejo.core.StoreView

/** One option of a sign-in that Credential Manager asked about while the stores were closed. */
data class PasskeyQuery(val request: PasskeyRequest, val requester: Requester)

/** What the provider's screen was opened for. */
sealed interface PasskeyTask {
    /** Open the stores, then answer the begin phase with the passkeys of each query. */
    data class Unlock(val queries: List<PasskeyQuery>) : PasskeyTask

    /** Sign in with passkey `name` of `store` for the request options `request`. */
    data class Get(val store: String, val name: String, val confirm: Boolean, val request: String, val requester: Requester) : PasskeyTask

    /** Create a passkey for the creation options `options`, in `store` or in a store the person picks. */
    data class Create(val store: String?, val options: String, val requester: Requester) : PasskeyTask
}

/** How a ceremony that did not complete is reported to the caller. */
enum class PasskeyFailure {
    /** The person backed out or did not verify. */
    CANCELLED,

    /** Nothing pasejo holds answers the request. */
    NO_CREDENTIAL,

    /** A store already holds a credential the relying party excluded. */
    EXCLUDED,

    /** The request uses the `prf` extension where WebAuthn does not support it. */
    NOT_SUPPORTED,

    /** The `prf` extension's input names a credential the request does not allow. */
    SYNTAX,

    /** Anything else. */
    UNKNOWN,
}

/** What the provider's screen shows. */
sealed interface PasskeyUi {
    data class Busy(val text: String) : PasskeyUi

    /** Why the ceremony ends; closing reports `failure` to the caller. */
    data class Message(val text: String, val failure: PasskeyFailure) : PasskeyUi

    /** The stores a new passkey of `rpId` may go to. */
    data class Stores(val rpId: String, val stores: List<StoreView>) : PasskeyUi

    /** The passkey `name` waits for the person to confirm its use for `rpId`. */
    data class Confirm(val name: String, val rpId: String) : PasskeyUi
}

/** What the provider's screen needs beyond [Platform]. */
interface PasskeyEnvironment : Platform {
    /** Asks the person to verify for this one ceremony, with `subtitle` saying what for. */
    fun verify(subtitle: Int, done: (Result<Unit>) -> Unit)

    /**
     * Whether the Digital Asset Links of `rpId` let the app `requester`
     * use its passkeys. Reaches the network, so it runs off the main
     * thread.
     */
    fun linked(rpId: String, requester: Requester.App): Boolean

    /** Answers the begin phase with `offers`, each with the index of the query it was found for. */
    fun answerEntries(offers: List<Pair<PasskeyOffer, Int>>)

    /** Answers a sign-in with the assertion `json`. */
    fun answerGet(json: String)

    /** Answers a creation with the registration `json`. */
    fun answerCreate(json: String)

    /** Reports `failure`, worded as `text`, to the caller and closes the screen. */
    fun fail(failure: PasskeyFailure, text: String)
}

/**
 * Answers one Credential Manager ceremony as the provider's screen.
 *
 * Every signature follows a verification of the person for that
 * ceremony: the unlock when the stores were closed, the system's prompt
 * otherwise. The core sets the UV flag for it. An app's request counts
 * only for a relying party whose Digital Asset Links name the app; a
 * browser's origin was checked by Credential Manager against the list of
 * browsers, and the core checks it against the relying party.
 */
class PasskeyModel(
    private val env: PasskeyEnvironment,
    private val task: PasskeyTask,
    private val changed: (PasskeyUi) -> Unit = {},
) {
    var ui: PasskeyUi = PasskeyUi.Busy("")
        private set(value) {
            field = value
            changed(value)
        }

    /** The relying party and user of a creation, once read. */
    private var creation: PasskeyCreation? = null

    fun start() {
        when (task) {
            is PasskeyTask.Unlock -> unlock(task)
            is PasskeyTask.Get -> get(task)
            is PasskeyTask.Create -> create(task)
        }
    }

    /** The person confirmed the use of a passkey whose login asks for it. */
    fun confirm() {
        val task = task as? PasskeyTask.Get ?: return
        if (ui !is PasskeyUi.Confirm) return
        verified(R.string.provider_sign_in_subtitle) { sign(task) }
    }

    /** The person picked `store` for the new passkey. */
    fun choose(store: String) {
        val task = task as? PasskeyTask.Create ?: return
        val stores = ui as? PasskeyUi.Stores ?: return
        if (stores.stores.none { it.id == store }) return
        write(task, store)
    }

    /** The person backed out; the caller learns that the ceremony was cancelled. */
    fun cancel() = env.fail(PasskeyFailure.CANCELLED, "")

    /** Closes the message, reporting its failure to the caller. */
    fun close() {
        val message = ui as? PasskeyUi.Message ?: return cancel()
        env.fail(message.failure, message.text)
    }

    private fun unlock(task: PasskeyTask.Unlock) {
        ui = PasskeyUi.Busy(env.text(R.string.add_file_opening))
        open {
            env.background({
                task.queries.withIndex().flatMap { (index, query) ->
                    val rpId = Passkeys.rpId(query.request, query.requester) ?: return@flatMap emptyList()
                    val requester = query.requester
                    if (requester is Requester.App && !env.linked(rpId, requester)) return@flatMap emptyList()
                    env.vault.files.queryPasskeys(rpId, Passkeys.origin(requester), query.request.allow).map { it to index }
                }
            }) { result ->
                result.onSuccess(env::answerEntries)
                result.onFailure(::failed)
            }
        }
    }

    private fun get(task: PasskeyTask.Get) {
        val request = Passkeys.request(task.request) ?: return message(R.string.provider_unreadable, PasskeyFailure.UNKNOWN)
        val rpId = Passkeys.rpId(request, task.requester) ?: return message(R.string.provider_unreadable, PasskeyFailure.UNKNOWN)
        if (Passkeys.caller(task.requester) == null) return message(R.string.provider_no_hash, PasskeyFailure.UNKNOWN)
        ui = PasskeyUi.Busy(env.text(R.string.fill_checking))
        linked(rpId, task.requester) {
            if (task.confirm) ui = PasskeyUi.Confirm(task.name, rpId) else verified(R.string.provider_sign_in_subtitle) { sign(task) }
        }
    }

    private fun sign(task: PasskeyTask.Get) {
        val caller = Passkeys.caller(task.requester) ?: return message(R.string.provider_no_hash, PasskeyFailure.UNKNOWN)
        ui = PasskeyUi.Busy(env.text(R.string.fill_checking))
        env.background({
            if (!env.unlocked()) throw MobileException.Locked()
            env.vault.files.assertPasskey(task.store, task.name, task.request, caller, verified = true)
        }) { result ->
            result.onSuccess(env::answerGet)
            result.onFailure(::failed)
        }
    }

    private fun create(task: PasskeyTask.Create) {
        val read = Passkeys.creation(task.options) ?: return message(R.string.provider_unreadable, PasskeyFailure.UNKNOWN)
        creation = read
        if (Passkeys.caller(task.requester) == null) return message(R.string.provider_no_hash, PasskeyFailure.UNKNOWN)
        ui = PasskeyUi.Busy(env.text(R.string.fill_checking))
        linked(read.rpId, task.requester) {
            verified(R.string.provider_create_subtitle) { targets(task, read) }
        }
    }

    /** The stores the passkey may go to: the one the person chose in the system's sheet, the only one, or a pick. */
    private fun targets(task: PasskeyTask.Create, read: PasskeyCreation) {
        env.background({ env.vault.files.passkeyTargets() }) { result ->
            result.onFailure(::failed)
            result.onSuccess { stores ->
                val chosen = task.store?.takeIf { id -> stores.any { it.id == id } }
                when {
                    chosen != null -> write(task, chosen)
                    stores.isEmpty() -> message(R.string.provider_no_store, PasskeyFailure.UNKNOWN)
                    stores.size == 1 -> write(task, stores.single().id)
                    else -> ui = PasskeyUi.Stores(read.rpId, stores)
                }
            }
        }
    }

    /**
     * Creates the passkey in `store` and answers once the store file holds
     * it. A file that changed since it was read needs the device's key for
     * the merge, which the second attempt brings.
     */
    private fun write(task: PasskeyTask.Create, store: String) {
        val read = creation ?: return
        val caller = Passkeys.caller(task.requester) ?: return message(R.string.provider_no_hash, PasskeyFailure.UNKNOWN)
        ui = PasskeyUi.Busy(env.text(R.string.saving))
        val files = env.vault.files
        val attempt = { ids: Identities? ->
            if (!env.unlocked()) throw MobileException.Locked()
            val name = Passkeys.name(read.rpId, read.userName, files.passkeyNames(store))
            val saved = files.createPasskey(store, name, task.options, caller, verified = true, identities = ids)
            saved to (if (saved == SaveResult.Saved) files.passkeyRegistration(store, name) else null)
        }
        env.background({ attempt(null) }) { result ->
            result.onFailure(::failed)
            result.onSuccess { (saved, registration) ->
                when {
                    registration != null -> env.answerCreate(registration)
                    saved == SaveResult.NeedsIdentity -> env.withIdentities({ ids -> attempt(ids) }) { again ->
                        again.onFailure(::failed)
                        again.onSuccess { (resaved, registered) ->
                            if (registered != null) env.answerCreate(registered) else unsaved(resaved)
                        }
                    }
                    else -> unsaved(saved)
                }
            }
        }
    }

    private fun unsaved(saved: SaveResult) = when (saved) {
        is SaveResult.Unwritable -> message(env.text(R.string.store_read_only, saved.recipient), PasskeyFailure.UNKNOWN)
        else -> message(env.text(R.string.sync_moved_on), PasskeyFailure.UNKNOWN)
    }

    /** Runs `then` once an app may use `rpId`; a browser needs no check here. */
    private fun linked(rpId: String, requester: Requester, then: () -> Unit) {
        if (requester !is Requester.App) return then()
        env.background({ env.linked(rpId, requester) }) { result ->
            if (result.getOrDefault(false)) then() else message(env.text(R.string.provider_app_unverified, rpId), PasskeyFailure.NO_CREDENTIAL)
        }
    }

    /**
     * Runs `then` once the person verified for this ceremony: an unlock
     * of the closed stores counts, and open stores ask the system's
     * prompt.
     */
    private fun verified(subtitle: Int, then: () -> Unit) {
        if (!env.unlocked()) return open(then)
        env.verify(subtitle) { result ->
            result.onSuccess { then() }
            result.onFailure { cancel() }
        }
    }

    /** Opens the stores, which asks the person to authenticate, then runs `then`. */
    private fun open(then: () -> Unit) {
        if (env.unlocked()) return then()
        ui = PasskeyUi.Busy(env.text(R.string.add_file_opening))
        env.unlockStores { opened ->
            opened.onSuccess { then() }
            opened.onFailure { error ->
                if (error is SecurityException) cancel() else failed(error)
            }
        }
    }

    private fun failed(error: Throwable) {
        val failure = when ((error as? MobileException.Passkey)?.refusal) {
            PasskeyRefusal.EXCLUDED -> PasskeyFailure.EXCLUDED
            PasskeyRefusal.NOT_OFFERED -> PasskeyFailure.NO_CREDENTIAL
            PasskeyRefusal.PRF_NOT_SUPPORTED -> PasskeyFailure.NOT_SUPPORTED
            PasskeyRefusal.PRF_SYNTAX -> PasskeyFailure.SYNTAX
            else -> PasskeyFailure.UNKNOWN
        }
        message(env.describe(error), failure)
    }

    private fun message(text: Int, failure: PasskeyFailure) = message(env.text(text), failure)

    private fun message(text: String, failure: PasskeyFailure) {
        ui = PasskeyUi.Message(text, failure)
    }
}
