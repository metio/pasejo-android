// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.git.GitException

/**
 * Unlocking reaches git hosts before the person authenticates, since a
 * hardware key agrees only for a short window after that, and pushes only
 * once every store is decrypted.
 */
/** The authentications, fetches and pushes among `this`, without the core's calls and the git saves that wrap a push. */
fun List<String>.network() = filter { it == "authenticate" || it.startsWith("git.open") || it.startsWith("git.pull") || it.startsWith("push:") }

/**
 * Asserts that no git call sits between the last authentication and the
 * last decryption or merge with the device's key after it.
 */
fun assertNoGitCallWhileDecrypting(events: List<String>) {
    val authenticated = events.lastIndexOf("authenticate")
    assertTrue("no authentication in $events", authenticated >= 0)
    val decrypting = listOf("core.open:", "core.restore:", "core.refresh:", "core.merge:")
    val last = events.indexOfLast { event -> decrypting.any(event::startsWith) }
    assertTrue("nothing decrypted after the authentication in $events", last > authenticated)
    val window = events.subList(authenticated, last)
    assertTrue("a git call inside the window: $window", window.none { it.startsWith("git.") || it.startsWith("push:") })
}

class UnlockOrderTest {
    private fun FakePlatform.unlock(): Result<Unit> {
        var result: Result<Unit>? = null
        unlockStores { result = it }
        finishAll()
        return requireNotNull(result)
    }

    /** Two repository stores whose saves wait for a push, closed again, with the hosts back online. */
    private fun waitingStores(device: FakeDevice? = null): FakePlatform {
        val platform = FakePlatform(device)
        val (_, team) = platform.repositoryStore("mail=pw")
        val (_, family) = platform.repositoryStore("bank=pin", url = "git@example.org:me/family.git", id = "git-2", label = "Family")
        platform.vault.files.open(Identities(unusedIdentity))
        team.offline = true
        family.offline = true
        platform.vault.files.setSecret("git-1", "mail", "new")
        platform.vault.files.save("git-1", null)
        platform.vault.files.setSecret("git-2", "bank", "new")
        platform.vault.files.save("git-2", null)
        platform.vault.files.lock()
        team.offline = false
        family.offline = false
        platform.events.clear()
        return platform
    }

    @Test
    fun everyGitFetchHappensBeforeTheAuthentication() {
        val platform = FakePlatform(null)
        platform.repositoryStore("mail=pw")
        platform.repositoryStore("bank=pin", url = "git@example.org:me/family.git", id = "git-2", label = "Family")
        assertTrue(platform.unlock().isSuccess)
        assertEquals(listOf("git.open:git-1", "git.open:git-2", "authenticate"), platform.events.network())
        assertNoGitCallWhileDecrypting(platform.events)
        assertEquals(listOf("git-1", "git-2"), platform.vault.files.stores().map { it.id })
    }

    @Test
    fun anUnreachableHostDoesNotStopTheOtherStores() {
        val platform = FakePlatform(null)
        val (_, team) = platform.repositoryStore("mail=pw")
        platform.repositoryStore("bank=pin", url = "git@example.org:me/family.git", id = "git-2", label = "Family")
        platform.fileList.add(StoreFile("file-1", "content://personal", "Personal"))
        platform.documents["content://personal"] = "note=x"
        team.offline = true
        assertTrue(platform.unlock().isSuccess)
        assertEquals(listOf("git-2", "file-1"), platform.vault.files.stores().map { it.id })
        assertTrue(platform.vault.files.failed().single().error is GitException.Unreachable)
        assertEquals("authenticate", platform.events.network().last())
        assertNoGitCallWhileDecrypting(platform.events)
    }

    @Test
    fun aStoreFetchedBeforeOpensOfflineFromItsLastHead() {
        val platform = waitingStores()
        platform.git.hosts.getValue("git@example.org:me/team.git").offline = true
        assertTrue(platform.unlock().isSuccess)
        assertEquals(listOf("git-1", "git-2"), platform.vault.files.stores().map { it.id })
        assertTrue(platform.vault.files.repository("git-1")!!.waiting)
        assertFalse(platform.vault.files.repository("git-2")!!.waiting)
    }

    @Test
    fun noPushHappensBeforeEveryStoreIsDecrypted() {
        val device = FakeDevice().apply { unlocked = false }
        val platform = waitingStores(device)
        platform.git.beforePush = {
            assertEquals(setOf("git-1", "git-2"), platform.vault.files.stores().map { it.id }.toSet())
            assertTrue("the device unlocked before the push", device.unlocked)
        }
        assertTrue(platform.unlock().isSuccess)
        assertEquals(listOf("git.open:git-1", "git.open:git-2", "authenticate", "push:git-1", "push:git-2"), platform.events.network())
        assertNoGitCallWhileDecrypting(platform.events)
        assertEquals("mail=new;", platform.git.hosts.getValue("git@example.org:me/team.git").bytes)
        assertEquals("bank=new;", platform.git.hosts.getValue("git@example.org:me/family.git").bytes)
    }

    @Test
    fun addingAStoreFetchesItsRepositoryBeforeTheAuthentication() {
        val platform = FakePlatform(null)
        val (file, _) = platform.repositoryStore("mail=pw")
        platform.fileList.remove(file.id)
        var result: Result<Unit>? = null
        platform.addRepository(file) { result = it }
        platform.finishAll()
        assertTrue(result.toString(), result!!.isSuccess)
        assertEquals(listOf("git.open:git-1", "authenticate"), platform.events.network())
        assertNoGitCallWhileDecrypting(platform.events)
    }

    @Test
    fun trustingAChangedHostKeyFetchesBeforeTheAuthentication() {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore("mail=pw")
        host.hostKey = "ssh-ed25519 AAAAotherHostKey"
        assertTrue(platform.unlock().isFailure)
        platform.events.clear()
        var result: Result<Unit>? = null
        platform.trustHostKey("git-1", "ssh-ed25519 AAAAotherHostKey") { result = it }
        platform.finishAll()
        assertTrue(result.toString(), result!!.isSuccess)
        assertEquals(listOf("git.open:git-1", "authenticate"), platform.events.network())
        assertNoGitCallWhileDecrypting(platform.events)
        assertEquals("ssh-ed25519 AAAAotherHostKey", platform.vault.files.repository("git-1")!!.hostKey)
        assertEquals(listOf("git-1"), platform.vault.files.stores().map { it.id })
    }

    @Test
    fun aCancelledAuthenticationPinsNothing() {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore("mail=pw")
        host.hostKey = "ssh-ed25519 AAAAotherHostKey"
        platform.unlock()
        platform.authentication = Result.failure(IllegalStateException("cancelled"))
        platform.trustHostKey("git-1", "ssh-ed25519 AAAAotherHostKey") {}
        platform.finishAll()
        assertEquals(HOST_KEY, platform.vault.files.repository("git-1")!!.hostKey)
    }

    @Test
    fun aWaitingCommitWhoseBranchMovedOnIsMergedBeforeAnyPush() {
        val platform = waitingStores()
        val team = platform.git.hosts.getValue("git@example.org:me/team.git")
        team.bytes = "mail=pw;bank=laptop;"
        assertTrue(platform.unlock().isSuccess)
        assertNoGitCallWhileDecrypting(platform.events)
        assertEquals(listOf("git.open:git-1", "git.open:git-2", "authenticate", "push:git-1", "push:git-2"), platform.events.network())
        assertEquals("mail=new;bank=laptop;", team.bytes)
        assertFalse(platform.vault.files.repository("git-1")!!.waiting)
    }
}
