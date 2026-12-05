// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.WriteRefusal
import wtf.metio.pasejo.core.autofillSecret

/** What the save screen shows. */
sealed interface SaveUi {
    data class Message(val text: String) : SaveUi

    data class Busy(val text: String) : SaveUi

    /**
     * The login and where it goes: the stores this phone writes, the chosen
     * one, and the secret's name. `url` and `certificates` name the site,
     * or the app and the certificates it is signed with, which the secret
     * will fill. `replacing` names an existing secret waiting for the
     * person to confirm that the save changes it.
     */
    data class Form(
        val stores: List<StoreView>,
        val store: String,
        val name: String,
        val username: String,
        val url: String,
        val problem: String? = null,
        val replacing: String? = null,
        val certificates: List<String> = emptyList(),
    ) : SaveUi

    /** The store file changed elsewhere in the same entries; nothing was written. */
    data class Conflicts(val store: StoreView, val conflicts: List<FileConflict>, val problem: String? = null) : SaveUi
}

/** What the save screen needs beyond [Platform]. */
interface SaveEnvironment : Platform {
    /** Says `text` and closes the screen after a save. */
    fun done(text: String)

    fun close()
}

/**
 * Saves one login that the autofill service received: opens the stores
 * when they are closed, lets the person choose a store this phone writes
 * and the name, and writes the secret only once they confirm, asking
 * first when a secret of that name exists. A store file's save goes
 * through its editor as an edit in the app does, with its merge of a file
 * that changed and its conflicts. A server's store takes the secret as
 * one commit, written by the core from the request so the same request
 * finds it, and is offered unless its stores are open from the offline
 * copy or the server refused a write for a missing grant. Store files an
 * organization's policy locks do not open.
 */
class SaveModel(
    private val env: SaveEnvironment,
    private val draft: SaveDraft,
    private val changed: (SaveUi) -> Unit = {},
) {
    var ui: SaveUi = SaveUi.Busy("")
        private set(value) {
            field = value
            changed(value)
        }

    private var chosen: String? = null
    private var name = draft.name

    /**
     * The store and name whose secret already holds this login as an edit
     * that is not written yet, so saving it again needs no confirmation,
     * and how often the stores had locked then: a lock drops the edits.
     */
    private var applied: Pair<String, String>? = null
    private var appliedLocks = 0

    fun start() {
        env.background({ env.vault.files.listed().isNotEmpty() || env.vault.deviceJoined() }) { result ->
            result.onFailure { message(env.describe(it)) }
            result.onSuccess { any -> if (any) open() else message(R.string.save_no_store_file) }
        }
    }

    private fun open(problem: String? = null) {
        if (env.unlocked()) return form(problem)
        ui = SaveUi.Busy(env.text(R.string.add_file_opening))
        env.unlockStores { opened ->
            opened.onSuccess { form(problem) }
            opened.onFailure { message(env.describe(it)) }
        }
    }

    fun choose(store: String) {
        val form = ui as? SaveUi.Form ?: return
        if (form.stores.none { it.id == store }) return
        chosen = store
        ui = form.copy(store = store, problem = null, replacing = null)
    }

    /** Saves the login as `typed`, asking first when the chosen store holds a secret of that name. */
    fun save(typed: String) {
        val form = ui as? SaveUi.Form ?: return
        val target = typed.trim()
        if (target.isEmpty()) return
        name = target
        chosen = form.store
        write(form.store, target, replace = false)
    }

    /** Confirms that the save changes the existing secret. */
    fun replace() {
        val form = ui as? SaveUi.Form ?: return
        val target = form.replacing ?: return
        write(form.store, target, replace = true)
    }

    fun keep() {
        val form = ui as? SaveUi.Form ?: return
        ui = form.copy(replacing = null)
    }

    /** Saves the store's edits again, after a conflict. */
    fun retry() {
        val conflicts = ui as? SaveUi.Conflicts ?: return
        if (!env.unlocked()) return open()
        ui = SaveUi.Busy(env.text(R.string.saving))
        val store = conflicts.store.id
        env.background({ editor(store).save(store, null) }) { result ->
            result.fold({ outcome(store, it, authenticated = false) }, ::failed)
        }
    }

    /**
     * Drops the store's unsaved edits by opening it again from its file,
     * which needs the device's key, and shows the form again.
     */
    fun discard() {
        val conflicts = ui as? SaveUi.Conflicts ?: return
        val store = conflicts.store.id
        ui = SaveUi.Busy(env.text(R.string.add_file_opening))
        env.withIdentitiesAfter({ editor(store).reread(store) }, { identities, read -> editor(store).reopen(store, identities, read) }) { result ->
            result.onSuccess {
                applied = null
                form()
            }
            result.onFailure { ui = conflicts.copy(problem = env.describe(it)) }
        }
    }

    fun cancel() = env.close()

    private fun editor(store: String): StoreEditor = env.vault.editor(store) ?: throw MobileException.NotFound()

    /** The open stores this phone can write, read as one request. */
    private fun form(problem: String? = null) {
        if (!env.unlocked()) return open(problem)
        env.background({ env.vault.stores().filter { env.vault.edits(it.id).writable } }) { result ->
            result.onFailure { message(env.describe(it)) }
            result.onSuccess { stores ->
                if (stores.isEmpty()) return@onSuccess message(problem ?: env.text(R.string.save_no_writable_store))
                val store = chosen?.takeIf { id -> stores.any { it.id == id } } ?: stores.first().id
                chosen = store
                ui = SaveUi.Form(stores, store, name, draft.username, draft.url, problem, certificates = draft.certificates)
            }
        }
    }

    /** What one write came to: a secret of that name that needs a confirmation, or the save's result. */
    private sealed interface Written {
        data object Taken : Written

        data class Outcome(val result: SaveResult) : Written
    }

    private fun write(store: String, target: String, replace: Boolean) {
        val form = ui as? SaveUi.Form ?: return
        if (!env.unlocked()) return open()
        ui = SaveUi.Busy(env.text(R.string.saving))
        val writer = env.vault.writer(store)
        if (writer != null) return commit(writer, form, store, target, replace)
        env.background({
            val editor = editor(store)
            // A save whose write failed left the secret as an edit; the core
            // refuses further edits until those bytes are written, so the
            // save is only tried again.
            if (env.locks != appliedLocks) applied = null
            if (applied != store to target) {
                val exists = env.vault.stores().firstOrNull { it.id == store }?.secrets.orEmpty().contains(target)
                if (exists && !replace) return@background Written.Taken
                val value = if (exists) Saves.merged(env.vault.reveal(store, target), draft) else Saves.text(draft)
                editor.setSecret(store, target, value)
                applied = store to target
                appliedLocks = env.locks
            }
            Written.Outcome(editor.save(store, null))
        }) { result ->
            result.onFailure(::failed)
            result.onSuccess { written ->
                when (written) {
                    Written.Taken -> ui = form.copy(name = target, problem = null, replacing = target)
                    is Written.Outcome -> outcome(store, written.result, authenticated = false)
                }
            }
        }
    }

    /**
     * Writes the login to a server's store as one commit. A secret of that
     * name is read first, which also moves the store's index to the
     * server's, and keeps its other lines; a new one gets the text the core
     * writes for the request.
     */
    private fun commit(writer: SecretWriter, form: SaveUi.Form, store: String, target: String, replace: Boolean) {
        env.background({
            env.persisting {
                val exists = env.vault.stores().firstOrNull { it.id == store }?.secrets.orEmpty().contains(target)
                if (exists && !replace) return@persisting Written.Taken
                val value = if (exists) {
                    Saves.merged(env.vault.reveal(store, target), draft)
                } else {
                    autofillSecret(Saves.request(draft), draft.username, draft.password)
                }
                writer.setSecret(store, target, value)
                Written.Outcome(SaveResult.Saved)
            }
        }) { result ->
            result.onFailure { commitFailed(store, target, it) }
            result.onSuccess { written ->
                when (written) {
                    Written.Taken -> ui = form.copy(name = target, problem = null, replacing = target)
                    is Written.Outcome -> outcome(store, written.result, authenticated = false)
                }
            }
        }
    }

    /**
     * Follows a commit that did not happen: a secret another device
     * created or changed meanwhile is read again, so the form asks before
     * replacing it; rotated keys need the stores opened again. A store
     * without a writer grant, and every server's store while the offline
     * copy is open, is no target to begin with, since the core's view says
     * it takes no writes; a refusal by the server shows the form again with
     * why.
     */
    private fun commitFailed(store: String, target: String, error: Throwable) {
        val refusal = (error as? MobileException.Write)?.refusal
        when {
            refusal is WriteRefusal.ConcurrentChange -> {
                ui = SaveUi.Busy(env.text(R.string.saving))
                env.background({ env.persisting { runCatching { env.vault.reveal(store, target) } } }) { form(env.describe(error)) }
            }
            refusal == WriteRefusal.Rekeyed -> {
                ui = SaveUi.Busy(env.text(R.string.add_file_opening))
                env.reopenDevice { reopened ->
                    form(reopened.fold({ env.text(R.string.write_reopened) }, { env.text(R.string.save_failed, env.describe(it)) }))
                }
            }
            else -> form(env.text(R.string.save_failed, env.describe(error)))
        }
    }

    /**
     * Follows one save's outcome as the app's editor does: a file that
     * changed meanwhile needs the device's key for the merge, read before
     * the authentication so nothing waits inside a hardware key's window.
     */
    private fun outcome(store: String, result: SaveResult, authenticated: Boolean) {
        when (result) {
            SaveResult.Saved, SaveResult.Pending -> {
                val label = env.vault.stores().firstOrNull { it.id == store }?.label
                    ?: env.vault.files.listed().firstOrNull { it.id == store }?.label ?: store
                env.done(env.text(R.string.save_done, name, label))
            }
            SaveResult.NeedsIdentity -> {
                if (authenticated) return form(env.text(R.string.sync_moved_on))
                ui = SaveUi.Busy(env.text(R.string.saving))
                env.withIdentitiesAfter({ editor(store).reread(store) }, { identities, read -> editor(store).save(store, identities, read) }) { merged ->
                    merged.fold({ outcome(store, it, authenticated = true) }, ::failed)
                }
            }
            is SaveResult.Conflicts -> {
                val view = env.vault.files.stores().firstOrNull { it.id == store } ?: return form()
                ui = SaveUi.Conflicts(view, result.conflicts)
            }
            is SaveResult.Unwritable -> form(env.text(R.string.store_read_only, result.recipient))
        }
    }

    private fun failed(error: Throwable) = form(env.text(R.string.save_failed, env.describe(error)))

    private fun message(text: Int) = message(env.text(text))

    private fun message(text: String) {
        ui = SaveUi.Message(text)
    }
}
