// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreView

/** What the save screen shows. */
sealed interface SaveUi {
    data class Message(val text: String) : SaveUi

    data class Busy(val text: String) : SaveUi

    /**
     * The login and where it goes: the writable store files, the chosen
     * one, and the secret's name. `replacing` names an existing secret
     * waiting for the person to confirm that the save changes it.
     */
    data class Form(
        val stores: List<StoreView>,
        val store: String,
        val name: String,
        val username: String,
        val url: String,
        val problem: String? = null,
        val replacing: String? = null,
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
 * when they are closed, lets the person choose a writable store file and
 * the name, and writes the secret only once they confirm, asking first
 * when a secret of that name exists. Saving goes through the store file's
 * editor as an edit in the app does, with its merge of a file that
 * changed and its conflicts. Stores of a server are not offered, and
 * store files an organization's policy locks do not open.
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
        if (env.vault.files.listed().isEmpty()) return message(R.string.save_no_store_file)
        if (env.unlocked()) return form()
        ui = SaveUi.Busy(env.text(R.string.add_file_opening))
        env.unlockStores { opened ->
            opened.onSuccess { form() }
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
        if (!env.unlocked()) return start()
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
        env.withIdentityAfter({ editor(store).reread(store) }, { identity, read -> editor(store).reopen(store, identity, read) }) { result ->
            result.onSuccess {
                applied = null
                form()
            }
            result.onFailure { ui = conflicts.copy(problem = env.describe(it)) }
        }
    }

    fun cancel() = env.close()

    private fun editor(store: String): StoreEditor = env.vault.editor(store) ?: throw MobileException.NotFound()

    /** The open store files this phone can write, read as one request. */
    private fun form(problem: String? = null) {
        if (!env.unlocked()) return start()
        env.background({ env.vault.files.stores().filter { env.vault.files.unwritable(it.id) == null } }) { result ->
            result.onFailure { message(env.describe(it)) }
            result.onSuccess { stores ->
                if (stores.isEmpty()) return@onSuccess message(R.string.save_no_writable_store)
                val store = chosen?.takeIf { id -> stores.any { it.id == id } } ?: stores.first().id
                chosen = store
                ui = SaveUi.Form(stores, store, name, draft.username, draft.url, problem)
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
        if (!env.unlocked()) return start()
        ui = SaveUi.Busy(env.text(R.string.saving))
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
     * Follows one save's outcome as the app's editor does: a file that
     * changed meanwhile needs the device's key for the merge, read before
     * the authentication so nothing waits inside a hardware key's window.
     */
    private fun outcome(store: String, result: SaveResult, authenticated: Boolean) {
        when (result) {
            SaveResult.Saved, SaveResult.Pending -> {
                val label = env.vault.files.listed().firstOrNull { it.id == store }?.label ?: store
                env.done(env.text(R.string.save_done, name, label))
            }
            SaveResult.NeedsIdentity -> {
                if (authenticated) return form(env.text(R.string.sync_moved_on))
                ui = SaveUi.Busy(env.text(R.string.saving))
                env.withIdentityAfter({ editor(store).reread(store) }, { identity, read -> editor(store).save(store, identity, read) }) { merged ->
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
