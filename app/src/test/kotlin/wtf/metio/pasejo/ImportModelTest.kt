// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.LeftOutEntry
import wtf.metio.pasejo.core.LeftOutReason

class ImportModelTest {
    private class FakeImportEnvironment(vararg files: StoreFile) : FakePlatform(null, *files), ImportEnvironment {
        val picks = mutableListOf<Unit>()
        var closed = false
        var autofill = true
        val deletedDocuments = mutableListOf<String>()
        var deleteError: Throwable? = null

        override fun pickFile() {
            picks += Unit
        }
        override fun readDocument(uri: String) = docs.read(uri)
        override fun deleteDocument(uri: String) {
            deleteError?.let { throw it }
            deletedDocuments += uri
            documents.remove(uri)
        }
        override fun autofillMissing() = autofill
        override fun close() {
            closed = true
        }
    }

    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val work = StoreFile("file-2", "content://work", "Work")
    private val export = "content://export.csv"

    /** A model whose store files hold `texts` by URI and whose export holds `csv`, closed until a file is chosen. */
    private fun model(
        vararg files: StoreFile,
        csv: String = "bank=new;shop=pw;broken=;",
        texts: Map<String, String> = files.associate { it.uri to "bank=old;" },
    ): Pair<ImportModel, FakeImportEnvironment> {
        val env = FakeImportEnvironment(*files)
        env.documents.putAll(texts)
        env.documents[export] = csv
        env.periodOpen = false
        return ImportModel(env).also { it.start() } to env
    }

    private fun ImportModel.preview() = ui as ImportUi.Preview

    @Test
    fun theFileIsPreviewedAgainstTheChosenStoreAfterTheStoresOpen() {
        val (model, env) = model(personal, work, texts = mapOf(personal.uri to "bank=old;", work.uri to "mail=pw;"))
        assertEquals(ImportUi.Explain(), model.ui)
        model.pick()
        assertEquals(1, env.picks.size)
        model.picked(export)
        env.finishAll()
        assertEquals(1, env.authentications)
        val preview = model.preview()
        assertEquals(listOf("Personal", "Work"), preview.stores.map { it.label })
        assertEquals("file-1", preview.store)
        assertEquals(listOf("bank", "shop"), preview.preview.names)
        assertEquals(listOf("bank"), preview.preview.existing)
        assertEquals(listOf(LeftOutEntry(4u, "broken", LeftOutReason.MISSING_PASSWORD)), preview.preview.leftOut)
        assertFalse(preview.replace)

        model.choose("file-2")
        env.finishAll()
        assertEquals("file-2", model.preview().store)
        assertEquals(emptyList<String>(), model.preview().preview.existing)
    }

    @Test
    fun importingKeepsSecretsOfTheSameNameUnlessReplacing() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        model.import()
        env.finishAll()
        assertEquals("bank=old;shop=pw;", env.documents[personal.uri])
        val imported = model.ui as ImportUi.Imported
        assertEquals("Personal", imported.label)
        assertEquals(listOf("shop"), imported.outcome.written)
        assertEquals(listOf("bank"), imported.outcome.kept)
        assertEquals(1, imported.outcome.leftOut.size)
    }

    @Test
    fun replacingWritesTheImportedLoginsOverTheStoredSecrets() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        model.replace(true)
        assertTrue(model.preview().replace)
        model.import()
        env.finishAll()
        assertEquals("bank=new;shop=pw;", env.documents[personal.uri])
        assertEquals(listOf("file-1" to true), env.core.googleImports)
    }

    @Test
    fun theExportIsDeletedOnlyWhenThePersonAsks() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        model.import()
        env.finishAll()
        assertTrue(export in env.documents)
        model.deleteFile()
        env.finishAll()
        assertEquals(listOf(export), env.deletedDocuments)
        assertEquals(ImportUi.Autofill(autofillMissing = true, deleted = true), model.ui)
    }

    @Test
    fun keepingTheExportLeavesItAndSaysSo() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        model.import()
        env.finishAll()
        model.keepFile()
        assertEquals(ImportUi.Autofill(autofillMissing = true, deleted = false), model.ui)
        assertTrue(export in env.documents)
        env.autofill = false
        model.resume()
        assertEquals(ImportUi.Autofill(autofillMissing = false, deleted = false), model.ui)
        model.close()
        assertTrue(env.closed)
    }

    @Test
    fun aDeleteTheProviderRefusesStaysOnTheQuestion() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        model.import()
        env.finishAll()
        env.deleteError = DocumentNotDeletedException()
        model.deleteFile()
        env.finishAll()
        val imported = model.ui as ImportUi.Imported
        assertEquals("text ${R.string.error_delete_refused} []", imported.deleteProblem)
    }

    @Test
    fun aFileThatIsNoExportGoesBackToTheExplanation() {
        val (model, env) = model(personal, csv = "not-csv")
        model.picked(export)
        env.finishAll()
        assertEquals(ImportUi.Explain("text ${R.string.import_refusal_not_csv} []"), model.ui)
    }

    @Test
    fun aFileThatDoesNotReadGoesBackToTheExplanation() {
        val (model, env) = model(personal)
        model.picked("content://gone")
        env.finishAll()
        assertTrue((model.ui as ImportUi.Explain).problem != null)
        assertEquals(0, env.authentications)
    }

    @Test
    fun withoutAWritableStoreFileTheImportSaysSo() {
        val (model, env) = model(personal)
        env.core.unwritable["file-1"] = "age1plugin"
        model.picked(export)
        env.finishAll()
        assertEquals(ImportUi.Message("text ${R.string.import_no_store} []"), model.ui)
    }

    @Test
    fun aCancelledUnlockImportsNothing() {
        val (model, env) = model(personal)
        env.authentication = Result.failure(SecurityException("cancelled"))
        model.picked(export)
        env.finishAll()
        assertTrue(model.ui is ImportUi.Message)
        assertEquals("bank=old;", env.documents[personal.uri])
    }

    @Test
    fun aFileThatChangedIsMergedWithTheDevicesKey() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        env.documents[personal.uri] = "bank=old;mail=theirs;"
        model.import()
        env.finishAll()
        assertTrue(model.ui is ImportUi.Imported)
        assertEquals(listOf(false, true), env.core.saves)
        assertEquals("bank=old;mail=theirs;shop=pw;", env.documents[personal.uri])
    }

    @Test
    fun conflictsWriteNothingUntilRetriedAndDiscardingDropsTheImport() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        env.documents[personal.uri] = "bank=theirs;"
        env.core.conflicting += FileConflict("secret", "shop")
        model.import()
        env.finishAll()
        val conflicts = model.ui as ImportUi.Conflicts
        assertEquals(listOf("shop"), conflicts.conflicts.map { it.name })
        assertEquals("bank=theirs;", env.documents[personal.uri])

        model.discard()
        env.finishAll()
        env.core.conflicting.clear()
        val preview = model.preview()
        assertEquals(listOf("bank"), preview.preview.existing)
        assertFalse(env.core.edited("file-1"))
        model.import()
        env.finishAll()
        assertEquals("bank=theirs;shop=pw;", env.documents[personal.uri])
        assertEquals(2, env.core.googleImports.size)
    }

    @Test
    fun aFailedWriteIsSavedAgainWithoutImportingTwice() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        env.docs.writeError = SecurityException("revoked")
        model.import()
        env.finishAll()
        val preview = model.preview()
        assertEquals("text ${R.string.import_failed} [text ${R.string.error_unexpected} []]", preview.problem)
        assertEquals(listOf("bank"), preview.preview.existing)
        env.docs.writeError = null
        model.import()
        env.finishAll()
        assertTrue(model.ui is ImportUi.Imported)
        assertEquals(1, env.core.googleImports.size)
        assertEquals("bank=old;shop=pw;", env.documents[personal.uri])
    }

    @Test
    fun backFromThePreviewForgetsTheFileAndClosingCloses() {
        val (model, env) = model(personal)
        model.picked(export)
        env.finishAll()
        model.back()
        assertEquals(ImportUi.Explain(), model.ui)
        model.import()
        assertEquals(ImportUi.Explain(), model.ui)
        assertNull(env.core.googleImports.firstOrNull())
        model.back()
        assertTrue(env.closed)
    }
}
