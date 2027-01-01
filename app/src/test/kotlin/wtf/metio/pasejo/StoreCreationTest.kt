// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.SaveOutcome

class StoreCreationTest {
    private val created = "content://created"
    private val personal = StoreFile("file-1", "content://personal", "Personal")

    /** A model on its first screen, or on the stores screen when `files` are listed and open. */
    private fun model(vararg files: StoreFile): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(null, *files)
        val model = MainModel(env)
        env.redraw = model::render
        files.forEach { env.documents[it.uri] = "mail=pw" }
        env.periodOpen = false
        model.render()
        if (files.isNotEmpty()) {
            model.unlock()
            env.finishAll()
        }
        return model to env
    }

    /** Names the store `label` and lets the picker ask where it goes. */
    private fun MainModel.named(env: FakeEnvironment, label: String = "Personal") {
        newFile()
        chooseLocation(label)
        env.finishAll()
    }

    @Test
    fun aCreatedStoreIsWrittenListedAndOpensOnItsEntries() {
        val (model, env) = model()
        assertEquals(Route.Welcome, model.ui.route)
        model.newFile()
        assertEquals(Route.CreateFile("", null), model.ui.route)
        assertTrue(model.ui.navigable)
        model.chooseLocation(" Personal ")
        assertTrue(model.ui.route is Route.Busy)
        env.finishAll()
        assertEquals(1, env.keysEnsured)
        assertEquals(listOf("Personal.age"), env.documentRequests)
        assertEquals(Route.CreateFile("Personal", null), model.ui.route)
        assertEquals(0, env.authentications)

        model.documentCreated(created, "Personal.age")
        env.finishAll()
        assertEquals(1, env.authentications)
        assertEquals(listOf("Pixel 9a"), env.core.created)
        assertEquals("!Pixel 9a=$PHONE_KEY;", env.documents[created])
        val file = env.fileList.files.single()
        assertEquals(created, file.uri)
        assertEquals("Personal", file.label)
        assertEquals("Personal.age", file.name)
        assertTrue(env.periodOpen)
        val route = model.ui.route as Route.Entries
        assertEquals("Personal", route.store.label)
        assertEquals(Edits.Allowed, route.edits)

        model.openRecipients()
        val recipients = model.ui.route as Route.Recipients
        assertEquals(listOf(RecipientRow("Pixel 9a", PHONE_KEY, device = true, supported = true, removable = false)), recipients.recipients)
        assertEquals("pasejo store add --path Personal.age --name Personal", recipients.command)

        model.back()
        model.back()
        val row = (model.ui.route as Route.Stores).stores.single()
        assertTrue(row.file)
        assertEquals(file.id, row.fileId)
    }

    @Test
    fun aFailedWriteClosesTheStoreListsNothingAndGivesUpTheDocument() {
        val (model, env) = model()
        env.docs.writeError = SecurityException("revoked")
        model.named(env)
        model.documentCreated(created, "Personal.age")
        env.finishAll()
        assertEquals(listOf("Pixel 9a"), env.core.created)
        assertFalse(env.core.unlocked())
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
        assertEquals(listOf(created), env.docs.deleted)
        assertEquals(listOf(created), env.docs.released)
        assertEquals(Route.CreateFile("Personal", "text ${R.string.error_unexpected} []"), model.ui.route)
        model.back()
        assertEquals(Route.Welcome, model.ui.route)
    }

    @Test
    fun aStoreThatDoesNotOpenAgainIsClosedAndNeitherWrittenNorListed() {
        val (model, env) = model()
        env.core.refused += "!Pixel 9a=$PHONE_KEY;"
        model.named(env)
        model.documentCreated(created, "Personal.age")
        env.finishAll()
        assertEquals(listOf("Pixel 9a"), env.core.created)
        assertFalse(env.core.unlocked())
        assertEquals(emptyList<String>(), env.docs.writes)
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
        assertEquals(listOf(created), env.docs.deleted)
        assertEquals(Route.CreateFile("Personal", "text ${R.string.error_not_a_recipient} []"), model.ui.route)
    }

    /** Against the real core, whose files are binary. */
    @Test
    fun aCreatedStoreTakesASaveAfterAnotherClientAddedARecipient() {
        val documents = object : StoreDocuments {
            var bytes = ByteArray(0)
            override fun read(uri: String) = bytes
            override fun write(uri: String, bytes: ByteArray) {
                this.bytes = bytes
            }
            override fun release(uri: String) = Unit
            override fun delete(uri: String) = Unit
        }
        val identity = pqIdentity()
        val files = FileSource(FileStores(), FakeStoreFileList(), documents)
        files.create(personal, "Pixel", identity)

        val laptop = FileStores()
        laptop.open(personal.id, personal.label, documents.bytes, identity)
        laptop.addRecipient(personal.id, "Laptop", pqIdentity().recipient())
        val changed = (laptop.save(personal.id, documents.bytes, null) as SaveOutcome.Write).bytes
        documents.bytes = changed

        files.setSecret(personal.id, "mail", "hunter2")
        assertEquals(SaveResult.Saved, files.save(personal.id, Identities(identity)))
        assertFalse(changed.contentEquals(documents.bytes))
        assertEquals(listOf("Pixel", "Laptop"), files.recipients(personal.id).map { it.name })
    }

    @Test
    fun aFailedWriteKeepsTheOtherStoresOpen() {
        val (model, env) = model(personal)
        env.docs.writeError = SecurityException("revoked")
        model.named(env, "Work")
        model.documentCreated(created, "Work.age")
        env.finishAll()
        assertEquals(listOf("file-1"), env.core.stores().map { it.id })
        assertEquals(listOf(personal), env.fileList.files)
        model.back()
        assertEquals(listOf("Personal"), (model.ui.route as Route.Stores).stores.map { it.label })
    }

    @Test
    fun aCancelledPickerChangesNothing() {
        val (model, env) = model()
        model.named(env)
        model.documentCancelled()
        assertEquals(Route.CreateFile("Personal", null), model.ui.route)
        assertEquals(0, env.authentications)
        assertEquals(emptyList<String>(), env.core.created)
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
        assertEquals(emptyList<String>(), env.docs.deleted)
    }

    @Test
    fun aCancelledPromptCreatesNothingAndGivesUpTheDocument() {
        val (model, env) = model()
        env.authentication = Result.failure(SecurityException("cancelled"))
        model.named(env)
        model.documentCreated(created, "Personal.age")
        env.finishAll()
        assertEquals(emptyList<String>(), env.core.created)
        assertFalse(env.core.unlocked())
        assertEquals(emptyList<StoreFile>(), env.fileList.files)
        assertEquals(emptyList<String>(), env.docs.writes)
        assertEquals(listOf(created), env.docs.deleted)
        assertFalse(env.periodOpen)
        assertEquals(Route.CreateFile("Personal", "text ${R.string.error_unexpected} []"), model.ui.route)
    }

    @Test
    fun aStoreCreatedFromTheStoresScreenJoinsTheOpenOnes() {
        val (model, env) = model(personal)
        model.named(env, "Work")
        model.documentCreated(created, "Work.age")
        env.finishAll()
        assertEquals(2, env.authentications)
        assertEquals("Work", (model.ui.route as Route.Entries).store.label)
        model.back()
        assertEquals(listOf("Personal", "Work"), (model.ui.route as Route.Stores).stores.map { it.label })
    }

    @Test
    fun aCreateOverAListedDocumentIsRefusedAndLeavesThatStoreAsItIs() {
        val (model, env) = model(personal)
        model.named(env)
        // The picker's overwrite confirmation hands back the listed document.
        model.documentCreated(personal.uri, "Personal.age")
        env.finishAll()
        assertEquals(Route.CreateFile("Personal", "text ${R.string.create_file_listed} [Personal]"), model.ui.route)
        assertEquals("one document listed twice opens as two stores that save over each other", listOf(personal), env.fileList.files)
        assertEquals("the listed store's secrets are not replaced by an empty store", "mail=pw", env.documents[personal.uri])
        assertEquals(emptyList<String>(), env.core.created)
        assertEquals(emptyList<String>(), env.docs.deleted)
        assertEquals(emptyList<String>(), env.docs.released)
    }

    @Test
    fun aCancelledCreateOverAListedDocumentKeepsThatDocument() {
        val (model, env) = model(personal)
        model.named(env)
        env.authentication = Result.failure(SecurityException("cancelled"))
        model.documentCreated(personal.uri, "Personal.age")
        env.finishAll()
        assertEquals("the listed store's document is not deleted", emptyList<String>(), env.docs.deleted)
        assertEquals("the listed store keeps its access", emptyList<String>(), env.docs.released)
        assertEquals("mail=pw", env.documents[personal.uri])
    }

    @Test
    fun aRefusedCreateKeepsADocumentAListedStoreReads() {
        val (model, env) = model(personal)
        model.named(env)
        model.createRefused(personal.uri, SecurityException("no lasting access"))
        env.finishAll()
        assertEquals("the listed store's document is not deleted", emptyList<String>(), env.docs.deleted)
        assertEquals("the listed store keeps its access", emptyList<String>(), env.docs.released)
        assertEquals(listOf(personal), env.fileList.files)
        assertEquals(Route.CreateFile("Personal", "text ${R.string.error_unexpected} []"), model.ui.route)
    }

    @Test
    fun aPhoneWithoutKeysCreatesNoStore() {
        val (model, env) = model()
        env.keysError = NoScreenLockException()
        model.named(env)
        assertEquals(Route.CreateFile("Personal", "text ${R.string.error_no_screen_lock} []"), model.ui.route)
        assertEquals(emptyList<String>(), env.documentRequests)
    }

    @Test
    fun aRecreatedScreenNamesTheStoreAfterItsFile() {
        val (model, env) = model()
        model.documentCreated(created, "Banking.age")
        env.finishAll()
        assertEquals("Banking", env.fileList.files.single().label)
        model.openRecipients()
        assertEquals("pasejo store add --path Banking.age --name Banking", (model.ui.route as Route.Recipients).command)
    }

    @Test
    fun theCommandNamesTheDocumentThePickerCreated() {
        val (model, env) = model()
        model.named(env, "Bank")
        model.documentCreated(created, "Bank (1).age")
        env.finishAll()
        model.openRecipients()
        assertEquals("pasejo store add --path 'Bank (1).age' --name Bank", (model.ui.route as Route.Recipients).command)
    }

    @Test
    fun theCommandQuotesNamesTheShellWouldSplit() {
        assertEquals("pasejo store add --path 'My store.age' --name 'My store'", storeAddCommand("My store.age", "My store"))
    }
}
