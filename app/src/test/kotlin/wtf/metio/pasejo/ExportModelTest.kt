// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportModelTest {
    private class FakeExportEnvironment(vararg files: StoreFile) : FakePlatform(null, *files), ExportEnvironment {
        override var exportForbidden = false
        val requested = mutableListOf<String>()
        val written = mutableMapOf<String, String>()
        var closed = false

        override fun createFile(name: String) {
            requested += name
        }
        override fun writeDocument(uri: String, bytes: ByteArray) {
            written[uri] = String(bytes)
        }
        override fun close() {
            closed = true
        }
    }

    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val work = StoreFile("file-2", "content://work", "Work")

    private fun model(vararg files: StoreFile): Pair<ExportModel, FakeExportEnvironment> {
        val env = FakeExportEnvironment(*files)
        env.documents[personal.uri] = "bank=pw;@code=JBSW;"
        env.documents[work.uri] = "mail=pw;"
        env.periodOpen = false
        return ExportModel(env) to env
    }

    @Test
    fun theChosenStoreIsWrittenWhereThePersonSaysWithWhatItLeavesOut() {
        val (model, env) = model(personal, work)
        model.start()
        env.finishAll()
        assertEquals(1, env.authentications)
        val form = model.ui as ExportUi.Form
        assertEquals(listOf("Personal", "Work"), form.stores.map { it.label })
        model.choose("file-1")
        model.export()
        assertEquals(listOf("Personal.csv"), env.requested)
        model.created("content://export.csv")
        env.finishAll()
        assertEquals("name,url,username,password,note\nbank,,,pw,\n", env.written["content://export.csv"])
        val done = model.ui as ExportUi.Done
        assertEquals("Personal", done.label)
        assertEquals(1, done.rows)
        assertEquals(listOf("bank"), done.export.withoutUrl)
        assertEquals(listOf("code"), done.export.oneTimePasswords)
    }

    @Test
    fun aCancelledPickerWritesNothing() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        model.export()
        model.cancelled()
        assertTrue(model.ui is ExportUi.Form)
        assertTrue(env.written.isEmpty())
    }

    @Test
    fun theManagedConfigurationForbiddingExportsStopsBeforeTheUnlock() {
        val (model, env) = model(personal)
        env.exportForbidden = true
        model.start()
        env.finishAll()
        assertEquals(ExportUi.Message("text ${R.string.export_forbidden} []"), model.ui)
        assertEquals(0, env.authentications)
    }

    @Test
    fun theOrganizationForbiddingExportsKeepsTheFormWithTheReason() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        env.core.exportForbidden = true
        model.export()
        model.created("content://export.csv")
        env.finishAll()
        val form = model.ui as ExportUi.Form
        assertEquals(
            "text ${R.string.export_failed} [text ${R.string.policy_forbidden} [export_allowed]]",
            form.problem,
        )
        assertTrue(env.written.isEmpty())
    }

    @Test
    fun withoutStoreFilesThereIsNothingToExport() {
        val (model, env) = model()
        model.start()
        assertEquals(ExportUi.Message("text ${R.string.export_no_store} []"), model.ui)
        model.close()
        assertTrue(env.closed)
    }
}
