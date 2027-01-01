// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.softwareXwing

/**
 * Saves a login from autofill into a store file with the core built for
 * the phone, while another installation with the same key, standing for a
 * computer, saved a secret of the same name into the file first.
 */
@RunWith(AndroidJUnit4::class)
class SaveConflictTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val identity = DecryptionIdentity.postQuantum(softwareXwing(generateSecret()))
    private val file = StoreFile("team", "memory://team", "Team")
    private val draft = SaveDraft("bank.example", "me", "hunter2", "https://bank.example", emptyList())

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

    /** The app without a server device, whose requests run at once and whose authentication hands out `identity`. */
    private inner class Phone(override val vault: Vault) : SaveEnvironment {
        override val requests = InFlight()
        override val device: DeviceInterface? = null
        override val restoreError: Throwable? = null
        override var locks = 0
        var open = false
        var authentications = 0
        val done = mutableListOf<String>()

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
        override fun done(text: String) {
            done += text
        }
        override fun close() = Unit
    }

    @Test
    fun aSecretSavedElsewhereFirstCollidesUntilThePhoneDiscardsAndChangesIt() {
        val documents = Documents()
        val computer = FileStores()
        val created = computer.create(file.id, file.label, "phone", identity)
        documents.bytes[file.uri] = created
        val phone = Phone(Vault({ null }, FileSource(FileStores(), Files(file), documents)))
        val model = SaveModel(phone, draft)
        model.start()
        assertEquals(1, phone.authentications)
        assertTrue(model.ui is SaveUi.Form)

        computer.setSecret(file.id, "bank.example", "theirs\nusername: you")
        val theirs = (computer.save(file.id, created, identity) as SaveOutcome.Write).bytes
        computer.committed(file.id, theirs)
        documents.bytes[file.uri] = theirs

        model.save("bank.example")
        val conflicts = model.ui as SaveUi.Conflicts
        assertEquals(listOf("bank.example"), conflicts.conflicts.map { it.name })
        assertTrue("the file was written despite the conflict", documents.bytes.getValue(file.uri).contentEquals(theirs))
        assertTrue(phone.done.isEmpty())

        model.discard()
        model.save("bank.example")
        assertEquals("bank.example", (model.ui as SaveUi.Form).replacing)
        model.replace()
        assertEquals(1, phone.done.size)

        val reader = FileStores()
        reader.open(file.id, file.label, documents.bytes.getValue(file.uri), identity)
        assertEquals("hunter2\nusername: me\nurl: https://bank.example", String(reader.reveal(file.id, "bank.example")))
    }
}
