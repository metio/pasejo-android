// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.StoreView

/** What the export for Google Password Manager shows. */
sealed interface ExportUi {
    data class Busy(val text: String) : ExportUi

    /** Nothing to export, exports are forbidden, or the stores did not open. */
    data class Message(val text: String) : ExportUi

    /** The open store files, the chosen one, and why the last export wrote nothing. */
    data class Form(val stores: List<StoreView>, val store: String, val problem: String? = null) : ExportUi

    /**
     * The file is written. [withoutUrl] names the entries Google skips for
     * want of an address, [withoutPassword] and [oneTimePasswords] the
     * ones the file leaves out.
     */
    data class Done(
        val label: String,
        val rows: Int,
        val withoutUrl: List<String>,
        val withoutPassword: List<String>,
        val oneTimePasswords: List<String>,
    ) : ExportUi
}

/** What the export needs beyond [Platform]. */
interface ExportEnvironment : Platform {
    /** Whether the managed configuration forbids exports on this phone. */
    val exportForbidden: Boolean

    /**
     * Asks the person where to create the CSV file, suggesting `name`; the
     * choice reaches [ExportModel.created], a cancelled picker
     * [ExportModel.cancelled].
     */
    fun createFile(name: String)

    /** Writes `bytes` to the document at `uri`, off the main thread. */
    fun writeDocument(uri: String, bytes: ByteArray)

    fun close()
}

/**
 * Writes one store file as Google Password Manager's CSV into a document
 * the person creates, for importing into Google Password Manager or
 * another password manager. The file holds every password in the clear,
 * which the form says before the person chooses where it goes. Stores of a
 * server are not offered; the organization's policy and the managed
 * configuration can forbid exports.
 */
class ExportModel(private val env: ExportEnvironment, private val changed: (ExportUi) -> Unit = {}) {
    var ui: ExportUi = ExportUi.Busy("")
        private set(value) {
            field = value
            changed(value)
        }

    private var chosen: String? = null

    fun start() {
        if (env.exportForbidden) return message(env.text(R.string.export_forbidden))
        if (env.vault.files.listed().isEmpty()) return message(env.text(R.string.export_no_store))
        if (env.unlocked()) return form()
        ui = ExportUi.Busy(env.text(R.string.add_file_opening))
        env.unlockStores { opened ->
            opened.onSuccess { form() }
            opened.onFailure { message(env.describe(it)) }
        }
    }

    fun choose(store: String) {
        val form = ui as? ExportUi.Form ?: return
        if (form.stores.none { it.id == store }) return
        chosen = store
        ui = form.copy(store = store, problem = null)
    }

    /** Asks where the file goes, named after the chosen store. */
    fun export() {
        val form = ui as? ExportUi.Form ?: return
        val label = form.stores.firstOrNull { it.id == form.store }?.label ?: return
        chosen = form.store
        env.createFile("$label.csv")
    }

    fun cancelled() = Unit

    /** Writes the chosen store into the document the picker created. */
    fun created(uri: String) {
        val form = ui as? ExportUi.Form ?: return
        if (!env.unlocked()) return start()
        val store = form.store
        ui = ExportUi.Busy(env.text(R.string.export_writing))
        env.background({
            val export = editor(store).exportGoogleCsv(store)
            // The bytes hold every password of the store, so they are cleared even when the write fails.
            try {
                env.writeDocument(uri, export.csv)
            } finally {
                export.csv.fill(0)
            }
            export
        }) { result ->
            result.onFailure { ui = form.copy(problem = env.text(R.string.export_failed, env.describe(it))) }
            result.onSuccess { export ->
                val view = env.vault.files.stores().firstOrNull { it.id == store }
                // Every secret with a password is one row; a note can span lines, so lines do not count rows.
                val rows = (view?.secrets?.size ?: 0) - export.withoutPassword.size
                ui = ExportUi.Done(view?.label ?: store, rows.coerceAtLeast(0), export.withoutUrl, export.withoutPassword, export.oneTimePasswords)
            }
        }
    }

    fun close() = env.close()

    private fun editor(store: String): StoreEditor = env.vault.editor(store) ?: throw MobileException.NotFound()

    private fun form() {
        if (!env.unlocked()) return start()
        env.background({ env.vault.files.stores() }) { result ->
            result.onFailure { message(env.describe(it)) }
            result.onSuccess { stores ->
                if (stores.isEmpty()) return@onSuccess message(env.text(R.string.export_no_store))
                val store = chosen?.takeIf { id -> stores.any { it.id == id } } ?: stores.first().id
                chosen = store
                ui = ExportUi.Form(stores, store)
            }
        }
    }

    private fun message(text: String) {
        ui = ExportUi.Message(text)
    }
}
