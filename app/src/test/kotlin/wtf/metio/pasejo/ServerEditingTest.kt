// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PlanRefusal
import wtf.metio.pasejo.core.WriteRefusal

/** Adding, changing, renaming and removing secrets of a server's store, each a commit of its own. */
class ServerEditingTest {
    private fun model(): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(FakeDevice())
        val model = MainModel(env)
        env.redraw = model::render
        return model to env
    }

    private fun MainModel.entry() = ui.route as Route.Entry

    private fun MainModel.form() = ui.route as Route.EditSecret

    /** Opens the editor of `name` in the team store, its value read as one request. */
    private fun MainModel.editing(env: FakeEnvironment, name: String = "mail") {
        openStore(teamStore)
        openEntry(name)
        editSecret(teamStore, name)
        env.finishAll()
    }

    @Test
    fun aNewSecretIsCommittedAndItsEntryOpens() {
        val (model, env) = model()
        model.openStore(teamStore)
        model.addSecret()
        val saves = env.saves
        model.saveSecret("wiki", "pw\nuser: me")
        env.finishAll()
        assertEquals(listOf("set:wiki"), env.fake.writes)
        assertEquals("pw\nuser: me", env.fake.secrets["wiki"])
        assertEquals("wiki", model.entry().name)
        assertEquals(Edits.Commits, model.entry().edits)
        assertTrue("the device state is saved after a write", env.saves > saves)
    }

    @Test
    fun theEditorReadsTheValueAgainForEveryEdit() {
        val (model, env) = model()
        model.editing(env)
        assertEquals("hunter2\nuser: me", model.form().value)
        model.back()
        env.fake.secrets["mail"] = "changed elsewhere"
        model.editSecret(teamStore, "mail")
        env.finishAll()
        assertEquals("changed elsewhere", model.form().value)
    }

    @Test
    fun aConcurrentChangeReloadsTheFormAndSaysThatNothingWasSaved() {
        val (model, env) = model()
        model.editing(env)
        env.fake.writeErrors += MobileException.Write(WriteRefusal.ConcurrentChange("mail"))
        env.fake.beforeRefusal = { env.fake.secrets["mail"] = "theirs" }
        model.saveSecret("mail", "mine")
        env.finishAll()
        val form = model.form()
        assertEquals("theirs", form.value)
        assertEquals(env.text(R.string.edit_reloaded, "mail"), form.saveProblem)
        assertEquals(emptyList<String>(), env.fake.writes)
        model.saveSecret("mail", "mine again")
        env.finishAll()
        assertEquals(listOf("set:mail"), env.fake.writes)
        assertNull(model.entry().saveProblem)
    }

    @Test
    fun aSecretRemovedElsewhereClosesItsFormAndSaysWhy() {
        val (model, env) = model()
        model.editing(env)
        env.fake.writeErrors += MobileException.Write(WriteRefusal.ConcurrentChange("mail"))
        env.fake.beforeRefusal = { env.fake.names -= "mail" }
        model.saveSecret("mail", "mine")
        env.finishAll()
        // The one-time password of that name stays, so its entry does.
        val entry = model.entry()
        assertEquals(env.text(R.string.write_concurrent, "mail"), entry.saveProblem)
        assertFalse("mail" in entry.store.secrets)
    }

    @Test
    fun rotatedKeysOpenTheDeviceAgainAndKeepTheForm() {
        val (model, env) = model()
        model.editing(env)
        env.fake.writeErrors += MobileException.Write(WriteRefusal.Rekeyed)
        val authentications = env.authentications
        model.saveSecret("mail", "mine")
        env.finishAll()
        assertEquals(authentications + 1, env.authentications)
        val form = model.form()
        assertEquals("mine", form.value)
        assertEquals(env.text(R.string.write_reopened), form.saveProblem)
        model.saveSecret("mail", "mine")
        env.finishAll()
        assertEquals(listOf("set:mail"), env.fake.writes)
    }

    @Test
    fun aStoreWithoutAWriterGrantOffersNoEditsBeforeAnyWrite() {
        val (model, env) = model()
        env.fake.writable = false
        model.openStore(teamStore)
        val edits = (model.ui.route as Route.Entries).edits
        assertEquals(Edits.NoGrant, edits)
        assertFalse(edits.writable)
        model.addSecret()
        assertTrue(model.ui.route is Route.Entries)
        model.openEntry("mail")
        assertEquals(Edits.NoGrant, model.entry().edits)
        model.editSecret(teamStore, "mail")
        env.finishAll()
        model.renameSecret(teamStore, "mail", "post")
        env.finishAll()
        model.removeSecret(teamStore, "mail")
        env.finishAll()
        assertEquals("mail", model.entry().name)
        assertEquals(emptyList<String>(), env.fake.writes)
        assertNull(model.entry().saveProblem)
    }

    @Test
    fun aStoreOfAnOutdatedReleaseNamesTheReleaseItNeeds() {
        val (model, env) = model()
        env.fake.writable = false
        env.fake.policy = env.fake.policy.copy(minClientVersion = "2027.1.4", outdated = true)
        model.openStore(teamStore)
        val edits = (model.ui.route as Route.Entries).edits
        assertEquals(Edits.Outdated("2027.1.4"), edits)
        assertFalse(edits.writable)
    }

    @Test
    fun aGrantLostWhileTheFormIsOpenClosesIt() {
        val (model, env) = model()
        model.editing(env)
        env.fake.writable = false
        model.render()
        assertEquals(Edits.NoGrant, model.entry().edits)
        model.saveSecret("mail", "mine")
        env.finishAll()
        assertEquals(emptyList<String>(), env.fake.writes)
    }

    @Test
    fun aRefusalByTheServerKeepsTheFormAndSaysWhy() {
        val (model, env) = model()
        model.editing(env)
        env.fake.writeErrors += MobileException.Write(WriteRefusal.ReadOnly)
        model.saveSecret("mail", "mine")
        env.finishAll()
        val form = model.form()
        assertEquals("mine", form.value)
        assertEquals(env.text(R.string.save_failed, env.text(R.string.write_read_only)), form.saveProblem)
        model.back()
        assertEquals(Edits.Commits, model.entry().edits)
    }

    @Test
    fun theOfflineCopyOffersNoEdits() {
        val (model, env) = model()
        env.fake.offline = true
        model.openStore(teamStore)
        val edits = (model.ui.route as Route.Entries).edits
        assertEquals(Edits.Offline, edits)
        assertFalse(edits.writable)
        assertFalse(edits.file)
    }

    @Test
    fun aPlanRefusalKeepsWhatWasTyped() {
        val (model, env) = model()
        model.editing(env)
        env.fake.writeErrors += MobileException.Plan(PlanRefusal.LAPSED)
        model.saveSecret("mail", "mine")
        env.finishAll()
        val form = model.form()
        assertEquals("mine", form.value)
        assertEquals(env.text(R.string.save_failed, env.text(R.string.plan_lapsed)), form.saveProblem)
    }

    @Test
    fun aRenameAndARemoveAreCommits() {
        val (model, env) = model()
        model.openStore(teamStore)
        model.openEntry("bank")
        model.renameSecret(teamStore, "bank", "savings")
        env.finishAll()
        assertEquals("savings", model.entry().name)
        model.removeSecret(teamStore, "savings")
        env.finishAll()
        assertEquals(listOf("rename:bank>savings", "remove:savings"), env.fake.writes)
        assertFalse("savings" in (model.ui.route as Route.Entries).store.secrets)
    }

    @Test
    fun aRenameToATakenNameWritesNothing() {
        val (model, env) = model()
        model.openStore(teamStore)
        model.openEntry("bank")
        model.renameSecret(teamStore, "bank", "mail")
        env.finishAll()
        assertEquals(emptyList<String>(), env.fake.writes)
        assertEquals(env.text(R.string.edit_name_taken, "mail"), model.entry().saveProblem)
    }
}
