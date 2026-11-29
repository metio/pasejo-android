// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.StoreView

class SyncSectionTest {
    /** A model on the stores screen with one open store in a repository holding `text`. */
    private fun unlocked(text: String): Triple<MainModel, FakeEnvironment, FakeGitHost> {
        val env = FakeEnvironment(null)
        val (_, host) = env.repositoryStore(text)
        val model = MainModel(env)
        env.redraw = model::render
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
        return Triple(model, env, host)
    }

    private fun MainModel.row() = (ui.route as Route.Stores).stores.single()
    private fun MainModel.view(): StoreView = requireNotNull(row().view)
    private val MainModel.sync get() = ui.route as Route.Sync

    @Test
    fun theStoreRowNamesTheRepository() {
        val (model, _, _) = unlocked("mail=pw")
        val row = model.row()
        assertTrue(row.repository)
        assertFalse(row.waiting)
        assertFalse(row.hostKeyChanged)
    }

    @Test
    fun theSyncSectionShowsWhereAndHowTheStoreSyncs() {
        val (model, env, _) = unlocked("mail=pw")
        model.openStore(model.view())
        assertTrue((model.ui.route as Route.Entries).repository)
        model.openSync()
        val route = model.sync
        assertEquals("Team", route.label)
        assertTrue(route.open)
        assertEquals(
            SyncInfo(
                url = "git@example.org:me/team.git",
                branch = "main",
                path = "team.age",
                lastSync = env.time,
                waiting = false,
                publicKey = "ssh-ed25519 AAAAdeploy pasejo",
                keyFingerprint = KeyFingerprints.short("ssh-ed25519 AAAAdeploy pasejo"),
                hostFingerprint = KeyFingerprints.ssh(HOST_KEY),
                hostKeyConfirmed = 500L,
            ),
            route.sync,
        )
        assertTrue(model.ui.navigable)
        model.back()
        assertTrue(model.ui.route is Route.Entries)
    }

    @Test
    fun aSaveWaitingForTheRepositoryIsShown() {
        val (model, env, host) = unlocked("mail=pw")
        host.offline = true
        val view = model.view()
        model.openStore(view)
        model.openEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        val entries = model.ui.route as Route.Entries
        assertTrue(entries.waiting)
        assertNull("a waiting save is no failure", entries.saveProblem)
        assertEquals(1, env.waits)
        model.openSync()
        assertTrue(model.sync.sync.waiting)
        model.back()
        model.back()
        assertTrue(model.row().waiting)
    }

    @Test
    fun syncNowPushesAndReadsTheNewHead() {
        val (model, env, host) = unlocked("mail=pw")
        host.offline = true
        val view = model.view()
        model.openStore(view)
        model.openEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        host.offline = false
        model.openSync()
        env.time = 7_000L
        model.syncNow()
        env.finishAll()
        assertEquals("", host.bytes)
        assertFalse(model.sync.sync.waiting)
        assertEquals(7_000L, model.sync.sync.lastSync)
        assertNull(model.sync.problem)
    }

    @Test
    fun aFailedSyncSaysWhy() {
        val (model, env, host) = unlocked("mail=pw")
        model.openSync(model.view().id)
        host.offline = true
        model.syncNow()
        env.finishAll()
        assertEquals("text ${R.string.git_unreachable} []", model.sync.problem)
    }

    @Test
    fun aChangedHostKeyStopsTheSyncUntilTheNewKeyIsConfirmed() {
        val (model, env, host) = unlocked("mail=pw")
        val other = "ssh-ed25519 AAAAotherHostKey"
        host.hostKey = other
        model.openSync(model.view().id)
        model.syncNow()
        env.finishAll()
        assertEquals(KeyFingerprints.ssh(other), model.sync.sync.presentedFingerprint)
        assertEquals(KeyFingerprints.ssh(HOST_KEY), model.sync.sync.hostFingerprint)
        model.back()
        assertTrue(model.row().hostKeyChanged)
        model.openSync(model.view().id)
        env.time = 8_000L
        model.trustHostKey(model.sync.sync.presentedKey!!)
        env.finishAll()
        val sync = model.sync.sync
        assertNull(sync.presentedFingerprint)
        assertEquals(KeyFingerprints.ssh(other), sync.hostFingerprint)
        assertEquals(8_000L, sync.hostKeyConfirmed)
    }

    @Test
    fun aStoreThatDidNotOpenForAChangedKeyLeadsToItsSyncSection() {
        val env = FakeEnvironment(null)
        val (file, host) = env.repositoryStore("mail=pw")
        host.hostKey = "ssh-ed25519 AAAAotherHostKey"
        val model = MainModel(env)
        env.redraw = model::render
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        assertEquals(file.id, model.sync.store)
        assertFalse(model.sync.open)
        assertEquals(KeyFingerprints.ssh("ssh-ed25519 AAAAotherHostKey"), model.sync.sync.presentedFingerprint)
        model.trustHostKey(model.sync.sync.presentedKey!!)
        env.finishAll()
        assertTrue(model.sync.open)
        model.back()
        assertTrue(model.row().view != null)
    }

    @Test
    fun aStoreThatDidNotOpenBesideOthersShowsItsChangedKeyInTheList() {
        val env = FakeEnvironment(null)
        env.fileList.add(StoreFile("file-1", "content://personal", "Personal"))
        env.documents["content://personal"] = "note=x"
        val (file, host) = env.repositoryStore("mail=pw")
        host.hostKey = "ssh-ed25519 AAAAotherHostKey"
        val model = MainModel(env)
        env.redraw = model::render
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        val row = (model.ui.route as Route.Stores).stores.single { it.fileId == file.id }
        assertNull(row.view)
        assertTrue(row.hostKeyChanged)
        model.openSync(file.id)
        assertFalse(model.sync.open)
    }

    @Test
    fun aHotpCodeIsShownOnlyOnceThePushOfItsCounterIsAccepted() {
        val (model, env, host) = unlocked("#bank=0")
        val view = model.view()
        model.openStore(view)
        model.openEntry("bank")
        model.nextHotp(view, "bank")
        env.core.onCommit = { assertEquals(Shown.Hidden, model.ui.code) }
        env.finishAll()
        assertEquals(Shown.Value("code-0"), model.ui.code)
        assertEquals("#bank=1;", host.bytes)
    }

    @Test
    fun aHotpCodeWaitingForTheRepositoryIsHeldAndSaysWhy() {
        val (model, env, host) = unlocked("#bank=0")
        host.offline = true
        val view = model.view()
        model.openStore(view)
        model.openEntry("bank")
        model.nextHotp(view, "bank")
        env.finishAll()
        assertEquals(Shown.Message("text ${refusalText(FileRefusal.HOTP_NOT_WRITTEN)} []"), model.ui.code)
        assertEquals("#bank=0", host.bytes)
    }

    @Test
    fun aHigherCounterFromAnotherDeviceShowsNoCode() {
        val (model, env, host) = unlocked("#bank=0")
        host.bytes = "#bank=5;"
        val view = model.view()
        model.openStore(view)
        model.openEntry("bank")
        model.nextHotp(view, "bank")
        env.finishAll()
        assertEquals(Shown.Message("text ${refusalText(FileRefusal.HOTP_NOT_ADVANCED)} []"), model.ui.code)
        assertEquals("#bank=5;", host.bytes)
        assertEquals("the merge needed the key", 2, env.authentications)
    }

    @Test
    fun removingTheStoreOffersNoDocumentAndDeletesTheSeed() {
        val (model, env, _) = unlocked("mail=pw")
        model.removeFile(model.row())
        env.finishAll()
        assertTrue(env.seeds.seeds.isEmpty())
        assertTrue(env.vault.files.listed().isEmpty())
    }

    /** The Sync section of a store that did not open because its host presented `presented`. */
    private fun presenting(presented: String): Triple<MainModel, FakeEnvironment, FakeGitHost> {
        val env = FakeEnvironment(null)
        val (_, host) = env.repositoryStore("mail=pw")
        host.hostKey = presented
        val model = MainModel(env)
        env.redraw = model::render
        env.periodOpen = false
        model.render()
        model.unlock()
        env.finishAll()
        assertEquals(KeyFingerprints.ssh(presented), model.sync.sync.presentedFingerprint)
        return Triple(model, env, host)
    }

    /** The fill screen unlocks while the person compares the key shown and meets yet another key; trusting pins neither. */
    @Test
    fun trustingPinsNoKeyThePersonDidNotSee() {
        val (model, env, host) = presenting("ssh-ed25519 AAAAsecondKey")
        val shown = model.sync.sync.presentedKey!!
        host.hostKey = "ssh-ed25519 AAAAthirdKey"
        env.vault.fetch()
        model.trustHostKey(shown)
        env.finishAll()
        assertEquals(HOST_KEY, env.vault.files.repository("git-1")!!.hostKey)
        assertEquals(KeyFingerprints.ssh("ssh-ed25519 AAAAthirdKey"), model.sync.sync.presentedFingerprint)
        assertFalse(model.sync.open)
    }

    /** Another key recorded after the person saw theirs does not replace the key they confirmed. */
    @Test
    fun trustingPinsTheKeyThePersonSaw() {
        val (model, env, host) = presenting("ssh-ed25519 AAAAsecondKey")
        val shown = model.sync.sync.presentedKey!!
        host.hostKey = "ssh-ed25519 AAAAthirdKey"
        env.vault.fetch()
        host.hostKey = "ssh-ed25519 AAAAsecondKey"
        model.trustHostKey(shown)
        env.finishAll()
        assertEquals("ssh-ed25519 AAAAsecondKey", env.vault.files.repository("git-1")!!.hostKey)
        assertNull(model.sync.sync.presentedFingerprint)
        assertTrue(model.sync.open)
    }

    /** A host that presents the pinned key to a connection trusting another key presents no other key. */
    @Test
    fun trustingAKeyTheHostNoLongerPresentsLeavesThePinnedKey() {
        val (model, env, host) = presenting("ssh-ed25519 AAAAsecondKey")
        val shown = model.sync.sync.presentedKey!!
        host.hostKey = HOST_KEY
        model.trustHostKey(shown)
        env.finishAll()
        val settings = env.vault.files.repository("git-1")!!
        assertEquals(HOST_KEY, settings.hostKey)
        assertNull(settings.presented)
    }
}
