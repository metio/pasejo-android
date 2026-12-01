// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.CsvImportOutcome
import wtf.metio.pasejo.core.CsvImportPreview
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.LeftOutReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreView

/** What the import from Google Password Manager shows, one step at a time. */
sealed interface ImportUi {
    data class Busy(val text: String) : ImportUi

    /**
     * How to export the passwords from Google Password Manager, and the
     * way to choose the exported file; [problem] says why the last file
     * did not import.
     */
    data class Explain(val problem: String? = null) : ImportUi

    /** Nothing to import into, or the stores did not open. */
    data class Message(val text: String) : ImportUi

    /**
     * What the file holds and where it goes: the writable store files,
     * the chosen one, what importing into it would do, and whether secrets
     * of the same name are replaced.
     */
    data class Preview(
        val stores: List<StoreView>,
        val store: String,
        val preview: CsvImportPreview,
        val replace: Boolean,
        val problem: String? = null,
    ) : ImportUi

    /** The store file changed elsewhere in the same entries; nothing was written. */
    data class Conflicts(val store: StoreView, val conflicts: List<FileConflict>, val problem: String? = null) : ImportUi

    /**
     * The logins are in the store; asks whether to delete the exported
     * file, which holds every password in the clear. [deleteProblem] says
     * why the last delete failed.
     */
    data class Imported(val label: String, val outcome: CsvImportOutcome, val deleteProblem: String? = null) : ImportUi

    /**
     * The last step: making pasejo fill passwords. [autofillMissing] when
     * no autofill service is set; [deleted] says whether the exported file
     * is gone.
     */
    data class Autofill(val autofillMissing: Boolean, val deleted: Boolean) : ImportUi
}

/** One line of the preview: an entry left out, with the words for why. */
fun leftOutText(reason: LeftOutReason): Int = when (reason) {
    LeftOutReason.MISSING_PASSWORD -> R.string.import_left_out_password
    LeftOutReason.LINE_BREAK -> R.string.import_left_out_line_break
    LeftOutReason.MISSING_NAME -> R.string.import_left_out_name
}

/** What the import needs beyond [Platform]. */
interface ImportEnvironment : Platform {
    /** Opens the system's file picker; the choice reaches [ImportModel.picked], a cancelled picker nothing. */
    fun pickFile()

    /** The bytes of the document at `uri`, read off the main thread. */
    fun readDocument(uri: String): ByteArray

    /** Deletes the document at `uri`, off the main thread; fails when its provider refuses. */
    fun deleteDocument(uri: String)

    /** Whether the phone supports autofill and has no service set. */
    fun autofillMissing(): Boolean

    fun close()
}

/**
 * Moves the passwords of a Google Password Manager export into a store
 * file: explains the export, reads the file the person chose, opens the
 * stores when they are closed, previews what importing into the chosen
 * store would do, and only then adds the logins to the store's edits and
 * saves them as any edit, with the merge of a file that changed and its
 * conflicts. The file's bytes stay in memory only until the import is
 * written or the screen closes. Afterwards it asks before deleting the
 * exported file and offers the autofill settings. Stores of a server are
 * not offered.
 */
class ImportModel(private val env: ImportEnvironment, private val changed: (ImportUi) -> Unit = {}) {
    var ui: ImportUi = ImportUi.Explain()
        private set(value) {
            field = value
            changed(value)
        }

    private var uri: String? = null
    private var csv: ByteArray? = null
    private var chosen: String? = null
    private var replace = false

    /**
     * The store whose edits hold the import that is not written yet, and
     * how often the stores had locked then: a lock drops the edits, and
     * the core refuses further edits while a save waits to be written.
     */
    private var applied: String? = null
    private var appliedLocks = 0
    private var outcome: CsvImportOutcome? = null

    /** The last preview, which stays in force while its import waits to be written. */
    private var previewed: CsvImportPreview? = null
    private var deleted = false

    fun start() {
        ui = ImportUi.Explain()
    }

    fun pick() = env.pickFile()

    /** Reads the chosen file, opens the stores and previews the import into the first writable store. */
    fun picked(uri: String) {
        forget()
        this.uri = uri
        ui = ImportUi.Busy(env.text(R.string.import_reading))
        env.background({ env.readDocument(uri) }) { result ->
            result.onFailure { ui = ImportUi.Explain(env.describe(it)) }
            result.onSuccess {
                csv = it
                stores()
            }
        }
    }

    /** Chooses the store to import into; once an import waits to be written, it stays in its store. */
    fun choose(store: String) {
        val preview = ui as? ImportUi.Preview ?: return
        if (preview.stores.none { it.id == store } || applied != null) return
        chosen = store
        preview(preview.stores, store)
    }

    fun replace(replace: Boolean) {
        val preview = ui as? ImportUi.Preview ?: return
        this.replace = replace
        ui = preview.copy(replace = replace, problem = null)
    }

    /** Adds the logins to the chosen store's edits and saves them. */
    fun import() {
        val preview = ui as? ImportUi.Preview ?: return
        val bytes = csv ?: return
        if (!env.unlocked()) return stores()
        val store = preview.store
        ui = ImportUi.Busy(env.text(R.string.import_importing))
        env.background({
            val editor = editor(store)
            // A save whose write failed left the import as an edit, which
            // the core holds until those bytes are written, so the save is
            // only tried again.
            if (env.locks != appliedLocks) applied = null
            if (applied != store) {
                outcome = editor.importGoogleCsv(store, bytes, preview.replace)
                applied = store
                appliedLocks = env.locks
            }
            editor.save(store, null)
        }) { result ->
            result.fold({ saved(store, it, authenticated = false) }, ::failed)
        }
    }

    /** Saves the store's edits again, after a conflict. */
    fun retry() {
        val conflicts = ui as? ImportUi.Conflicts ?: return
        if (!env.unlocked()) return stores()
        val store = conflicts.store.id
        ui = ImportUi.Busy(env.text(R.string.saving))
        env.background({ editor(store).save(store, null) }) { result ->
            result.fold({ saved(store, it, authenticated = false) }, ::failed)
        }
    }

    /**
     * Drops the store's unsaved edits, the import with them, by opening it
     * again from its file, which needs the device's key, and previews again.
     */
    fun discard() {
        val conflicts = ui as? ImportUi.Conflicts ?: return
        val store = conflicts.store.id
        ui = ImportUi.Busy(env.text(R.string.add_file_opening))
        env.withIdentityAfter({ editor(store).reread(store) }, { identity, read -> editor(store).reopen(store, identity, read) }) { result ->
            result.onSuccess {
                applied = null
                stores()
            }
            result.onFailure { ui = conflicts.copy(problem = env.describe(it)) }
        }
    }

    /** Deletes the exported file. */
    fun deleteFile() {
        val imported = ui as? ImportUi.Imported ?: return
        val document = uri ?: return autofill()
        ui = ImportUi.Busy(env.text(R.string.import_deleting))
        env.background({ env.deleteDocument(document) }) { result ->
            result.onSuccess {
                deleted = true
                autofill()
            }
            result.onFailure { ui = imported.copy(deleteProblem = env.describe(it)) }
        }
    }

    fun keepFile() {
        if (ui !is ImportUi.Imported) return
        autofill()
    }

    /** Draws the autofill step again, as when the person returns from the settings. */
    fun resume() {
        if (ui is ImportUi.Autofill) autofill()
    }

    /** Goes one step back: from the preview to the explanation; anywhere else the screen closes. */
    fun back() {
        if (ui is ImportUi.Preview) {
            forget()
            ui = ImportUi.Explain()
        } else {
            close()
        }
    }

    fun close() {
        forget()
        env.close()
    }

    private fun editor(store: String): StoreEditor = env.vault.editor(store) ?: throw MobileException.NotFound()

    /** Drops the file's bytes; they hold every password in the clear. */
    private fun forget() {
        csv?.fill(0)
        csv = null
    }

    /** Opens the stores when they are closed, then previews into a writable store file. */
    private fun stores() {
        if (!env.unlocked()) {
            ui = ImportUi.Busy(env.text(R.string.add_file_opening))
            return env.unlockStores { opened ->
                opened.onSuccess { stores() }
                opened.onFailure { ui = ImportUi.Message(env.describe(it)) }
            }
        }
        env.background({ env.vault.files.stores().filter { env.vault.files.unwritable(it.id) == null } }) { result ->
            result.onFailure { ui = ImportUi.Message(env.describe(it)) }
            result.onSuccess { stores ->
                if (stores.isEmpty()) return@onSuccess run { ui = ImportUi.Message(env.text(R.string.import_no_store)) }
                val store = chosen?.takeIf { id -> stores.any { it.id == id } } ?: stores.first().id
                chosen = store
                preview(stores, store)
            }
        }
    }

    /** Previews the import of the file into `store`; a file that does not import goes back to the explanation. */
    private fun preview(stores: List<StoreView>, store: String, problem: String? = null) {
        val bytes = csv ?: return start()
        if (!env.unlocked()) return stores()
        // The store's edits hold the import already, so a preview now would
        // count its own secrets as the store's.
        val waiting = previewed?.takeIf { applied == store && env.locks == appliedLocks }
        if (waiting != null) {
            ui = ImportUi.Preview(stores, store, waiting, replace, problem)
            return
        }
        ui = ImportUi.Busy(env.text(R.string.import_reading))
        env.background({ editor(store).previewGoogleCsv(store, bytes) }) { result ->
            result.onSuccess {
                previewed = it
                ui = ImportUi.Preview(stores, store, it, replace, problem)
            }
            result.onFailure { error ->
                if (error is MobileException.Import) {
                    forget()
                    ui = ImportUi.Explain(env.describe(error))
                } else {
                    ui = ImportUi.Message(env.describe(error))
                }
            }
        }
    }

    /**
     * Follows one save's outcome as the app's editor does: a file that
     * changed meanwhile needs the device's key for the merge, read before
     * the authentication so nothing waits inside a hardware key's window.
     */
    private fun saved(store: String, result: SaveResult, authenticated: Boolean) {
        when (result) {
            SaveResult.Saved, SaveResult.Pending -> {
                applied = null
                forget()
                val label = env.vault.files.listed().firstOrNull { it.id == store }?.label ?: store
                ui = ImportUi.Imported(label, outcome ?: CsvImportOutcome(emptyList(), emptyList(), emptyList()))
            }
            SaveResult.NeedsIdentity -> {
                if (authenticated) return stores(env.text(R.string.sync_moved_on))
                ui = ImportUi.Busy(env.text(R.string.saving))
                env.withIdentityAfter({ editor(store).reread(store) }, { identity, read -> editor(store).save(store, identity, read) }) { merged ->
                    merged.fold({ saved(store, it, authenticated = true) }, ::failed)
                }
            }
            is SaveResult.Conflicts -> {
                val view = env.vault.files.stores().firstOrNull { it.id == store } ?: return stores()
                ui = ImportUi.Conflicts(view, result.conflicts)
            }
            is SaveResult.Unwritable -> stores(env.text(R.string.store_read_only, result.recipient))
        }
    }

    /** Previews again with `problem`, after a save that did not write. */
    private fun stores(problem: String) {
        if (!env.unlocked()) return stores()
        env.background({ env.vault.files.stores().filter { env.vault.files.unwritable(it.id) == null } }) { result ->
            result.onFailure { ui = ImportUi.Message(env.describe(it)) }
            result.onSuccess { stores ->
                val store = chosen?.takeIf { id -> stores.any { it.id == id } } ?: stores.firstOrNull()?.id
                    ?: return@onSuccess run { ui = ImportUi.Message(problem) }
                preview(stores, store, problem)
            }
        }
    }

    private fun failed(error: Throwable) = stores(env.text(R.string.import_failed, env.describe(error)))

    private fun autofill() {
        ui = ImportUi.Autofill(env.autofillMissing(), deleted)
    }
}
