// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AppRequest
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.WriteRefusal

class SaveModelTest {
    private class FakeSaveEnvironment(device: FakeDevice?, vararg files: StoreFile) : FakePlatform(device, *files), SaveEnvironment {
        val done = mutableListOf<String>()
        var closed = false

        override fun done(text: String) {
            done += text
        }

        override fun close() {
            closed = true
        }
    }

    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val work = StoreFile("file-2", "content://work", "Work")
    private val site = SaveDraft("bank.example", "me", "pw", "https://bank.example", emptyList())
    private val newSecret = "pw\nusername: me\nurl: https://bank.example"

    /** A model whose store files hold `texts` by URI, closed until it starts. */
    private fun model(
        vararg files: StoreFile,
        texts: Map<String, String> = files.associate { it.uri to "mail=old" },
        device: FakeDevice? = null,
        draft: SaveDraft = site,
    ): Pair<SaveModel, FakeSaveEnvironment> {
        val env = FakeSaveEnvironment(device, *files)
        env.documents.putAll(texts)
        env.periodOpen = false
        device?.unlocked = false
        return SaveModel(env, draft) to env
    }

    /** A joined server device whose team store holds `mail` and `bank`. */
    private fun server() = FakeDevice()

    private val app = SaveDraft(
        "com.example.mail",
        "me",
        "pw",
        "androidapp://com.example.mail",
        listOf("14:6D:E9:83:C5:73:06:50:D8:EE:B9:95:2F:34:FC:64:16:A0:83:42:E6:1D:BE:A8:8A:04:96:B2:3F:CF:44:E5"),
    )

    private fun SaveModel.form() = ui as SaveUi.Form

    @Test
    fun withoutStoreFilesTheScreenSaysWhereLoginsGo() {
        val (model, env) = model()
        model.start()
        env.finishAll()
        assertEquals(SaveUi.Message("text ${R.string.save_no_store_file} []"), model.ui)
        assertEquals(0, env.authentications)
    }

    @Test
    fun closedStoresOpenBeforeTheFormShows() {
        val (model, env) = model(personal, work)
        model.start()
        env.finishAll()
        assertEquals(1, env.authentications)
        val form = model.form()
        assertEquals(listOf("Personal", "Work"), form.stores.map { it.label })
        assertEquals("file-1", form.store)
        assertEquals("bank.example", form.name)
        assertEquals("me", form.username)
        assertEquals("https://bank.example", form.url)
    }

    @Test
    fun aCancelledPromptSavesNothing() {
        val (model, env) = model(personal)
        env.authentication = Result.failure(SecurityException("cancelled"))
        model.start()
        env.finishAll()
        assertTrue(model.ui is SaveUi.Message)
        assertEquals("mail=old", env.documents[personal.uri])
    }

    @Test
    fun storesThisPhoneCannotWriteAreNotOffered() {
        val (model, env) = model(personal, work)
        env.core.unwritable["file-1"] = "age1plugin"
        model.start()
        env.finishAll()
        assertEquals(listOf("file-2"), model.form().stores.map { it.id })
    }

    @Test
    fun withoutAWritableStoreTheScreenSaysSo() {
        val (model, env) = model(personal)
        env.core.unwritable["file-1"] = "age1plugin"
        model.start()
        env.finishAll()
        assertEquals(SaveUi.Message("text ${R.string.save_no_writable_store} []"), model.ui)
    }

    @Test
    fun nothingIsWrittenBeforeTheSaveIsConfirmed() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        assertEquals(emptyList<String>(), env.docs.writes)
        model.cancel()
        assertTrue(env.closed)
        assertEquals("mail=old", env.documents[personal.uri])
        assertFalse(env.core.edited("file-1"))
    }

    @Test
    fun aConfirmedSaveWritesTheSecretIntoTheChosenStore() {
        val (model, env) = model(personal, work)
        model.start()
        env.finishAll()
        model.choose("file-2")
        model.save(" bank ")
        assertTrue(model.ui is SaveUi.Busy)
        env.finishAll()
        assertEquals("mail=old", env.documents[personal.uri])
        assertEquals("mail=old;bank=$newSecret;", env.documents[work.uri])
        assertEquals(listOf("text ${R.string.save_done} [bank, Work]"), env.done)
    }

    @Test
    fun anExistingSecretIsChangedOnlyAfterTheConfirmation() {
        val (model, env) = model(personal, texts = mapOf(personal.uri to "bank.example=old\nuser: me\nnotes: keep"))
        model.start()
        env.finishAll()
        model.save("bank.example")
        env.finishAll()
        assertEquals("bank.example", model.form().replacing)
        assertEquals(emptyList<String>(), env.docs.writes)
        model.keep()
        assertNull(model.form().replacing)
        model.save("bank.example")
        env.finishAll()
        model.replace()
        env.finishAll()
        assertEquals("bank.example=pw\nuser: me\nnotes: keep\nurl: https://bank.example;", env.documents[personal.uri])
        assertEquals(1, env.done.size)
    }

    @Test
    fun choosingAnotherStoreDropsTheQuestion() {
        val (model, env) = model(personal, work, texts = mapOf(personal.uri to "bank.example=old", work.uri to "mail=old"))
        model.start()
        env.finishAll()
        model.save("bank.example")
        env.finishAll()
        model.choose("file-2")
        assertNull(model.form().replacing)
        model.save("bank.example")
        env.finishAll()
        assertEquals("mail=old;bank.example=$newSecret;", env.documents[work.uri])
    }

    @Test
    fun aFileChangedElsewhereIsMergedWithTheDeviceKey() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        env.documents[personal.uri] = "mail=old;other=new"
        val before = env.authentications
        model.save("bank.example")
        env.finishAll()
        assertEquals(before + 1, env.authentications)
        assertEquals("mail=old;other=new;bank.example=$newSecret;", env.documents[personal.uri])
        assertEquals(1, env.done.size)
    }

    @Test
    fun aConflictWritesNothingAndOffersRetryAndDiscard() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        env.documents[personal.uri] = "mail=old;bank.example=theirs"
        env.core.conflicting += FileConflict("secret", "bank.example")
        model.save("bank.example")
        env.finishAll()
        val conflicts = model.ui as SaveUi.Conflicts
        assertEquals("Personal", conflicts.store.label)
        assertEquals(listOf("bank.example"), conflicts.conflicts.map { it.name })
        assertEquals("mail=old;bank.example=theirs", env.documents[personal.uri])
        assertTrue(env.done.isEmpty())

        env.core.conflicting.clear()
        model.retry()
        env.finishAll()
        assertEquals("mail=old;bank.example=$newSecret;", env.documents[personal.uri])
        assertEquals(1, env.done.size)
    }

    @Test
    fun discardingAConflictOpensTheFileAgainAndAsksBeforeChangingTheirSecret() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        env.documents[personal.uri] = "mail=old;bank.example=theirs"
        env.core.conflicting += FileConflict("secret", "bank.example")
        model.save("bank.example")
        env.finishAll()
        env.core.conflicting.clear()
        model.discard()
        env.finishAll()
        assertFalse(env.core.edited("file-1"))
        assertTrue(model.ui is SaveUi.Form)
        model.save("bank.example")
        env.finishAll()
        assertEquals("bank.example", model.form().replacing)
        model.replace()
        env.finishAll()
        assertEquals("mail=old;bank.example=pw\nusername: me\nurl: https://bank.example;", env.documents[personal.uri])
    }

    @Test
    fun aSaveThatFailsKeepsTheFormAndSavingAgainNeedsNoQuestion() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        env.docs.writeError = java.io.IOException("provider gone")
        model.save("bank.example")
        env.finishAll()
        val form = model.form()
        assertEquals("text ${R.string.save_failed} [text ${R.string.error_unexpected} []]", form.problem)
        env.docs.writeError = null
        model.save("bank.example")
        env.finishAll()
        assertNull((model.ui as? SaveUi.Form)?.replacing)
        assertEquals("mail=old;bank.example=$newSecret;", env.documents[personal.uri])
        assertEquals(1, env.done.size)
    }

    @Test
    fun aBlankNameSavesNothing() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        model.save("  ")
        assertTrue(env.queue.isEmpty())
        assertTrue(model.ui is SaveUi.Form)
    }

    @Test
    fun storesThatLockedMeanwhileOpenAgainBeforeTheSave() {
        val (model, env) = model(personal)
        model.start()
        env.finishAll()
        env.lock()
        model.save("bank.example")
        env.finishAll()
        assertEquals(2, env.authentications)
        assertTrue(model.ui is SaveUi.Form)
        assertEquals(emptyList<String>(), env.docs.writes)
    }

    @Test
    fun aServerAloneIsEnoughToSave() {
        val (model, env) = model(device = server())
        model.start()
        env.finishAll()
        assertEquals(1, env.authentications)
        assertEquals(listOf("s1"), model.form().stores.map { it.id })
    }

    @Test
    fun aServersStoreIsOfferedBesideTheStoreFiles() {
        val (model, env) = model(personal, device = server())
        model.start()
        env.finishAll()
        assertEquals(listOf("s1", "file-1"), model.form().stores.map { it.id })
    }

    @Test
    fun aServerSaveCommitsTheTextTheCoreWritesForTheRequest() {
        val (model, env) = model(personal, device = server())
        model.start()
        env.finishAll()
        model.choose("s1")
        model.save("bank.example")
        env.finishAll()
        assertEquals(listOf("set:bank.example"), env.fake.writes)
        assertEquals("pw\nusername: me\nurl: https://bank.example", env.fake.secrets["bank.example"])
        assertEquals("mail=old", env.documents[personal.uri])
        assertEquals(listOf("text ${R.string.save_done} [bank.example, Team]"), env.done)
    }

    @Test
    fun anAppsLoginNamesItsPackageAndCertificatesOnTheScreenAndInTheSecret() {
        val (model, env) = model(device = server(), draft = app)
        model.start()
        env.finishAll()
        val form = model.form()
        assertEquals("androidapp://com.example.mail", form.url)
        assertEquals(app.certificates, form.certificates)
        model.save("mail app")
        env.finishAll()
        val text = env.fake.secrets.getValue("mail app")
        assertTrue(text, text.startsWith("pw\nusername: me\nurl: androidapp://com.example.mail\nandroid-cert: "))
    }

    @Test
    fun aServersSecretIsChangedOnlyAfterTheConfirmationAndKeepsItsOtherLines() {
        val device = server()
        device.secrets["bank"] = "old\nuser: me\nnotes: keep"
        val (model, env) = model(device = device)
        model.start()
        env.finishAll()
        model.save("bank")
        env.finishAll()
        assertEquals("bank", model.form().replacing)
        assertEquals(emptyList<String>(), device.writes)
        model.replace()
        env.finishAll()
        assertEquals("pw\nuser: me\nnotes: keep\nurl: https://bank.example", device.secrets["bank"])
    }

    @Test
    fun aSecretAnotherDeviceCreatedMeanwhileIsAskedAbout() {
        val device = server()
        val (model, env) = model(device = device)
        model.start()
        env.finishAll()
        device.writeErrors += MobileException.Write(WriteRefusal.ConcurrentChange("bank.example"))
        device.beforeRefusal = { device.names += "bank.example" }
        model.save("bank.example")
        env.finishAll()
        assertEquals(env.text(R.string.write_concurrent, "bank.example"), model.form().problem)
        model.save("bank.example")
        env.finishAll()
        assertEquals("bank.example", model.form().replacing)
        assertEquals(emptyList<String>(), device.writes)
    }

    @Test
    fun aServersStoreWithoutAWriterGrantIsNotOffered() {
        val device = server()
        device.writable = false
        val (model, env) = model(personal, device = device)
        model.start()
        env.finishAll()
        assertEquals(listOf("file-1"), model.form().stores.map { it.id })
    }

    @Test
    fun aRefusalByTheServerKeepsTheStoreAndSaysWhy() {
        val device = server()
        val (model, env) = model(personal, device = device)
        model.start()
        env.finishAll()
        device.writeErrors += MobileException.Write(WriteRefusal.ReadOnly)
        model.choose("s1")
        model.save("bank.example")
        env.finishAll()
        val form = model.form()
        assertEquals(listOf("file-1", "s1"), form.stores.map { it.id }.sorted())
        assertEquals(env.text(R.string.save_failed, env.text(R.string.write_read_only)), form.problem)
        assertEquals(emptyList<String>(), device.writes)
    }

    @Test
    fun rotatedKeysOpenTheDeviceAgainBeforeTheNextSave() {
        val device = server()
        val (model, env) = model(device = device)
        model.start()
        env.finishAll()
        device.writeErrors += MobileException.Write(WriteRefusal.Rekeyed)
        model.save("bank.example")
        env.finishAll()
        assertEquals(2, env.authentications)
        assertEquals(env.text(R.string.write_reopened), model.form().problem)
        model.save("bank.example")
        env.finishAll()
        assertEquals(listOf("set:bank.example"), device.writes)
    }

    @Test
    fun theOfflineCopyIsNoSaveTarget() {
        val device = server()
        device.offline = true
        val (model, env) = model(device = device)
        model.start()
        env.finishAll()
        assertEquals(SaveUi.Message("text ${R.string.save_no_writable_store} []"), model.ui)
    }

    @Test
    fun theRequestOfADraftIsTheOneItsFillMatches() {
        assertEquals(FillRequest(listOf("bank.example"), "https", null), Saves.request(site))
        assertEquals(FillRequest(emptyList(), null, AppRequest("com.example.mail", app.certificates)), Saves.request(app))
    }
}
