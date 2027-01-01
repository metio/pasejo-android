// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareXwing

/**
 * Walks the import from Google Password Manager on the phone, with the
 * core built for it: the explanation, the file picker (answered with an
 * export held in memory), the preview, the import into a store file, the
 * question about the exported file and the autofill step.
 */
@RunWith(AndroidJUnit4::class)
class GoogleImportTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private val identity = DecryptionIdentity.postQuantum(softwareXwing(generateSecret()))
    private val file = StoreFile("personal", "memory://personal", "Personal")
    private val exportUri = "memory://passwords.csv"
    private val export = """
        name,url,username,password,note
        bank.example,https://bank.example/login,me,b1,
        shop.example,https://shop.example,me,s1,
        empty.example,https://empty.example,me,,
        """.trimIndent().toByteArray()

    private class Documents : StoreDocuments {
        val bytes = HashMap<String, ByteArray>()
        override fun read(uri: String) = bytes[uri] ?: throw java.io.FileNotFoundException(uri)
        override fun write(uri: String, bytes: ByteArray) {
            this.bytes[uri] = bytes
        }
        override fun release(uri: String) = Unit
        override fun delete(uri: String) {
            bytes.remove(uri)
        }
    }

    private class Files(vararg files: StoreFile) : StoreFileList {
        private val files = files.toMutableList()
        override fun all() = files.toList()
        override fun add(file: StoreFile) {
            files += file
        }
        override fun remove(id: String) {
            files.removeAll { it.id == id }
        }
        override fun clear() = files.clear()
        override fun update(id: String, change: (StoreFile) -> StoreFile) {
            val at = files.indexOfFirst { it.id == id }
            if (at >= 0) files[at] = change(files[at])
        }
    }

    /**
     * The app without a server device, whose requests run at once, whose
     * authentication hands out `identity`, and whose file picker chooses
     * the export at once.
     */
    private inner class Phone(override val vault: Vault, val documents: Documents) : ImportEnvironment {
        override val requests = InFlight()
        override val device: DeviceInterface? = null
        override val restoreError: Throwable? = null
        override var locks = 0
        var open = false
        var authentications = 0
        var closed = false
        lateinit var model: ImportModel

        override fun unlocked() = open && vault.files.unlocked()
        override fun lock() {
            open = false
            locks++
            vault.lock()
        }
        override fun save() = Unit
        override fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
        override fun describe(error: Throwable) = error.toString()
        override fun authenticate(done: (Result<() -> Identities>) -> Unit) {
            authentications++
            done(Result.success { Identities(identity) })
        }
        override fun opened() {
            open = true
        }
        override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) = done(runCatching(work))
        override fun pickFile() = model.picked(exportUri)
        override fun readDocument(uri: String) = documents.read(uri)
        override fun deleteDocument(uri: String) = documents.delete(uri)
        override fun autofillMissing() = true
        override fun close() {
            closed = true
        }
    }

    @Test
    fun anExportIsPreviewedImportedDeletedAndAutofillIsOffered() {
        val documents = Documents()
        val computer = FileStores()
        documents.bytes[file.uri] = computer.create(file.id, file.label, "phone", identity)
        documents.bytes[exportUri] = export
        val phone = Phone(Vault({ null }, FileSource(FileStores(), Files(file), documents)), documents)
        var ui by mutableStateOf<ImportUi>(ImportUi.Explain())
        val model = ImportModel(phone) { ui = it }
        phone.model = model
        var settings = 0
        compose.setContent {
            PasejoTheme {
                ImportContent(ui, model, onAutofill = { settings++ }, onPasswordSettings = { settings++ }, onChromeSettings = { settings++ })
            }
        }

        compose.onNodeWithText(text(R.string.import_step_export)).assertIsDisplayed()
        compose.onNodeWithTag("import-pick").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, phone.authentications)
        compose.onNodeWithTag("import-count").assertTextContains(text(R.string.import_preview_count, 2))
        compose.onNodeWithText(text(R.string.import_left_out_password)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(file.label).performScrollTo().assertIsDisplayed()

        compose.onNodeWithTag("import-confirm").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.import_done, 2, file.label)).assertIsDisplayed()
        val reader = FileStores()
        reader.open(file.id, file.label, documents.bytes.getValue(file.uri), identity)
        assertEquals("b1\nusername: me\nurl: https://bank.example/login", String(reader.reveal(file.id, "bank.example")))
        assertTrue(exportUri in documents.bytes)

        compose.onNodeWithTag("import-delete").performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(exportUri in documents.bytes)
        compose.onNodeWithText(text(R.string.import_autofill_title)).assertIsDisplayed()
        compose.onNodeWithTag("import-autofill").performScrollTo().performClick()
        compose.onNodeWithTag("import-passwords").performScrollTo().performClick()
        compose.onNodeWithTag("import-chrome").performScrollTo().performClick()
        assertEquals(3, settings)
        compose.onNodeWithTag("import-done").performScrollTo().performClick()
        assertTrue(phone.closed)
    }

    @Test
    fun aStoredSecretOfTheSameNameIsKeptUnlessReplaced() {
        val documents = Documents()
        val computer = FileStores()
        val created = computer.create(file.id, file.label, "phone", identity)
        computer.setSecret(file.id, "bank.example", "old")
        val saved = (computer.save(file.id, created, identity) as wtf.metio.pasejo.core.SaveOutcome.Write).bytes
        documents.bytes[file.uri] = saved
        documents.bytes[exportUri] = export
        val phone = Phone(Vault({ null }, FileSource(FileStores(), Files(file), documents)), documents)
        var ui by mutableStateOf<ImportUi>(ImportUi.Explain())
        val model = ImportModel(phone) { ui = it }
        phone.model = model
        compose.setContent { PasejoTheme { ImportContent(ui, model, {}, {}, {}) } }

        compose.onNodeWithTag("import-pick").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.import_existing_title, 1)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("import-existing").assertTextContains("bank.example")
        compose.onNodeWithTag("import-replace").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.import_replace_on)).assertIsDisplayed()
        compose.onNodeWithTag("import-confirm").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("import-keep").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.import_export_kept)).assertIsDisplayed()
        assertTrue(exportUri in documents.bytes)
        val reader = FileStores()
        reader.open(file.id, file.label, documents.bytes.getValue(file.uri), identity)
        assertEquals("b1\nusername: me\nurl: https://bank.example/login", String(reader.reveal(file.id, "bank.example")))
    }
}
