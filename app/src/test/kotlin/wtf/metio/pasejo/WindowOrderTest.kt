// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Syncing, discarding edits and opening a file listed late reach git hosts
 * only outside the window between the authentication and the last
 * decryption, which a hardware key keeps short.
 */
class WindowOrderTest {
    private val url = "git@example.org:me/team.git"

    /** A model with one open store in a repository holding `text`, and the events of the unlock forgotten. */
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
        env.events.clear()
        return Triple(model, env, host)
    }

    @Test
    fun syncNowFetchesBeforeTheAuthenticationAndPushesAfterTheMerge() {
        val (model, env, host) = unlocked("mail=pw")
        env.vault.files.setSecret("git-1", "mail", "new")
        host.bytes = "mail=pw;bank=laptop;"
        model.openSync("git-1")
        model.syncNow()
        env.finishAll()
        assertNull(model.ui.route.let { it as Route.Sync }.problem)
        assertEquals(listOf("git.pull:git-1", "authenticate", "push:git-1"), env.events.network())
        assertNoGitCallWhileDecrypting(env.events)
        assertTrue(env.events.indexOf("core.merge:git-1") < env.events.indexOf("git.save:git-1"))
        assertEquals("mail=new;bank=laptop;", host.bytes)
        assertFalse(env.vault.files.edited("git-1"))
    }

    @Test
    fun syncNowWithoutEditsReadsTheFetchedBranch() {
        val (model, env, host) = unlocked("mail=pw")
        host.bytes = "mail=pw;bank=laptop;"
        model.openSync("git-1")
        model.syncNow()
        env.finishAll()
        assertNoGitCallWhileDecrypting(env.events)
        assertEquals(listOf("mail", "bank"), env.vault.files.stores().single().secrets)
    }

    @Test
    fun aBranchThatMovesAfterTheFetchKeepsTheEditsAndSaysSo() {
        val (model, env, host) = unlocked("mail=pw")
        env.vault.files.setSecret("git-1", "mail", "new")
        env.git.beforeSave = { host.bytes = "mail=pw;bank=tablet;" }
        model.openSync("git-1")
        model.syncNow()
        env.finishAll()
        assertEquals("text ${R.string.sync_moved_on} []", (model.ui.route as Route.Sync).problem)
        assertEquals("mail=pw;bank=tablet;", host.bytes)
        assertTrue(env.vault.files.edited("git-1"))
        assertEquals("the merge after the window ran without the key", 1, env.events.count { it == "core.merge:git-1" })
    }

    @Test
    fun discardingEditsRefetchesBeforeTheAuthentication() {
        val (model, env, host) = unlocked("mail=pw")
        host.offline = true
        val view = env.vault.stores().single()
        model.openStore(view)
        model.openEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        assertTrue(env.git.pending("git-1"))
        host.offline = false
        env.events.clear()
        model.discardEdits(env.vault.stores().single())
        env.finishAll()
        assertEquals(listOf("git.pull:git-1", "authenticate", "git.open:git-1"), env.events.network())
        assertNoGitCallWhileDecrypting(env.events)
        assertEquals("pw", env.vault.files.reveal("git-1", "mail"))
        assertFalse(env.vault.files.edited("git-1"))
        assertFalse("the waiting commit is dropped", env.git.pending("git-1"))
        assertFalse(env.vault.files.repository("git-1")!!.waiting)
        assertEquals("mail=pw", host.bytes)
    }

    @Test
    fun aCancelledDiscardKeepsTheWaitingCommit() {
        val (model, env, host) = unlocked("mail=pw")
        host.offline = true
        val view = env.vault.stores().single()
        model.openStore(view)
        model.openEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        host.offline = false
        env.authentication = Result.failure(SecurityException("cancelled"))
        model.discardEdits(env.vault.stores().single())
        env.finishAll()
        assertTrue(env.git.pending("git-1"))
        assertTrue(env.vault.files.edited("git-1"))
    }

    @Test
    fun aFileListedAfterTheFetchIsNotReadInsideTheWindow() {
        val platform = FakePlatform(null)
        platform.fileList.add(StoreFile("file-1", "content://personal", "Personal"))
        platform.documents["content://personal"] = "note=x"
        var result: Result<Unit>? = null
        platform.unlockStores { result = it }
        platform.finish()
        platform.repositoryStore("mail=pw")
        platform.finishAll()
        assertTrue(result.toString(), result!!.isSuccess)
        assertEquals(listOf("authenticate"), platform.events.network())
        assertNoGitCallWhileDecrypting(platform.events)
        assertEquals(listOf("file-1"), platform.vault.files.stores().map { it.id })
        assertTrue(platform.vault.files.failed().single().error is NotFetchedException)
        assertEquals("text ${R.string.error_not_fetched} []", platform.describe(platform.vault.files.failed().single().error))
    }

    /**
     * A save whose branch moved on asks for the key and saves again: the
     * branch is fetched before the authentication and pushed after the
     * merge.
     */
    @Test
    fun aSaveThatNeedsTheKeyForItsMergeFetchesBeforeTheAuthentication() {
        val (model, env, host) = unlocked("mail=pw")
        host.bytes = "mail=pw;bank=laptop;"
        val view = env.vault.stores().single()
        model.openStore(view)
        model.openEntry("mail")
        model.removeSecret(view, "mail")
        env.finishAll()
        assertNoGitCallWhileDecrypting(env.events)
        assertEquals(listOf("git.pull:git-1", "authenticate", "push:git-1"), env.events.network())
        assertFalse(env.vault.files.edited("git-1"))
        assertTrue(model.ui.route is Route.Entries)
    }
}
