// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import wtf.metio.pasejo.git.GitException

/** A store in a fake git repository, listed and with its deploy key accepted by the host. */
fun FakePlatform.repositoryStore(
    text: String,
    url: String = "git@example.org:me/team.git",
    id: String = "git-1",
    label: String = "Team",
): Pair<StoreFile, FakeGitHost> {
    val host = FakeGitHost(text)
    git.hosts[url] = host
    host.authorize(seeds.create(id))
    val file = StoreFile(id, "", label, "team.age", GitSettings(url, "main", "team.age", "ssh-ed25519 AAAAdeploy pasejo", HOST_KEY, 500L))
    fileList.add(file)
    return file to host
}

class GitSyncTest {
    private fun settings(url: String, branch: String = "main", path: String = "team.age") = GitSettings(url, branch, path, "key", HOST_KEY, 0)

    @Test
    fun oneFileOfARepositoryIsRecognizedInEveryFormOfItsAddress() {
        val file = settings("git@example.org:me/team.git")
        for (same in listOf(
            "git@example.org:me/team", "Example.ORG:/me/team.git/", "ssh://git@example.org/me/team.git",
            "ssh://other@example.org:22/me/team", "SSH://example.org/me/team.git",
        )) {
            assertTrue(same, file.sameFile(settings(same)) && settings(same).sameFile(file))
        }
        assertTrue(file.sameFile(settings(file.url, path = "./team.age")))
        assertTrue(settings("ssh://git@[2001:db8::1]:2222/me/team").sameFile(settings("ssh://[2001:DB8::1]:2222/me/team.git")))
        assertTrue(settings("git@[2001:db8::1]:me/team").sameFile(settings("ssh://git@[2001:db8::1]/me/team")))
    }

    @Test
    fun anotherHostPortRepositoryBranchOrPathIsAnotherFile() {
        val file = settings("git@example.org:me/team.git")
        for (other in listOf("git@example.net:me/team.git", "ssh://git@example.org:2222/me/team.git", "git@example.org:me/Team.git", "git@example.org:team.git")) {
            assertEquals(other, false, file.sameFile(settings(other)))
        }
        assertEquals(false, file.sameFile(settings(file.url, branch = "next")))
        assertEquals(false, file.sameFile(settings(file.url, path = "other.age")))
    }

    private fun opened(text: String): Triple<FakePlatform, FileSource, FakeGitHost> {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore(text)
        val files = platform.vault.files
        files.open(Identities(unusedIdentity))
        assertTrue(files.failed().toString(), files.failed().isEmpty())
        return Triple(platform, files, host)
    }

    @Test
    fun aRepositoryStoreOpensFromTheFetchedHead() {
        val (platform, files, _) = opened("mail=pw")
        assertEquals(listOf("mail"), files.stores().single().secrets)
        assertEquals(platform.time, files.repository("git-1")?.lastSync)
        assertFalse(files.repository("git-1")!!.waiting)
    }

    @Test
    fun aSaveIsCommittedOnlyOnceThePushIsAccepted() {
        val (platform, files, host) = opened("mail=pw")
        files.setSecret("git-1", "mail", "new")
        platform.core.onCommit = { assertEquals("the push came before committed", 1, host.pushes) }
        assertEquals(SaveResult.Saved, files.save("git-1", null))
        assertEquals("mail=new;", host.bytes)
        assertEquals(listOf("git-1"), platform.core.commits)
        assertFalse(files.edited("git-1"))
    }

    @Test
    fun aSaveWithoutNetworkWaitsAndSaysSo() {
        val (platform, files, host) = opened("mail=pw")
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        assertEquals(SaveResult.Pending, files.save("git-1", null))
        assertTrue(files.repository("git-1")!!.waiting)
        assertEquals(1, platform.waits)
        assertEquals("mail=pw", host.bytes)
        assertTrue(platform.core.commits.isEmpty())
        host.offline = false
        assertEquals(SaveResult.Saved, files.save("git-1", null))
        assertEquals("mail=new;", host.bytes)
        assertFalse(files.repository("git-1")!!.waiting)
    }

    @Test
    fun theBackgroundJobPushesAWaitingCommitWhileTheStoresAreLocked() {
        val (platform, files, host) = opened("mail=pw")
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        files.save("git-1", null)
        files.lock()
        host.offline = false
        assertFalse(files.syncInBackground())
        assertEquals("mail=new;", host.bytes)
        assertFalse(files.repository("git-1")!!.waiting)
        assertFalse(platform.git.isOpen("git-1"))
    }

    @Test
    fun theBackgroundJobRunsAgainWhileTheHostIsUnreachable() {
        val (_, files, host) = opened("mail=pw")
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        files.save("git-1", null)
        files.lock()
        assertTrue(files.syncInBackground())
        assertEquals("mail=pw", host.bytes)
        assertTrue(files.repository("git-1")!!.waiting)
    }

    @Test
    fun theBackgroundJobLeavesAMergeForTheDevicesKey() {
        val (_, files, host) = opened("mail=pw")
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        files.save("git-1", null)
        files.lock()
        host.offline = false
        host.bytes = "mail=pw;bank=laptop;"
        assertFalse(files.syncInBackground())
        assertEquals("mail=pw;bank=laptop;", host.bytes)
        assertTrue(files.repository("git-1")!!.waiting)
    }

    @Test
    fun anUnpushedCommitIsRestoredAndPushedOnUnlock() {
        val (platform, files, host) = opened("mail=pw")
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        files.save("git-1", null)
        files.lock()
        host.offline = false
        files.open(Identities(unusedIdentity))
        assertEquals("mail=new;", host.bytes)
        assertEquals(listOf("git-1"), platform.core.commits)
        assertFalse(files.repository("git-1")!!.waiting)
    }

    @Test
    fun anUnpushedCommitOpensAsAPendingSaveWithoutNetwork() {
        val (_, files, host) = opened("mail=pw")
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        files.save("git-1", null)
        files.lock()
        files.open(Identities(unusedIdentity))
        assertEquals("new", files.reveal("git-1", "mail"))
        assertTrue(files.edited("git-1"))
        assertTrue(files.repository("git-1")!!.waiting)
    }

    @Test
    fun anotherKeyFromTheHostStopsTheSyncUntilConfirmed() {
        val (platform, files, host) = opened("mail=pw")
        host.hostKey = "ssh-ed25519 AAAAanotherKey"
        files.setSecret("git-1", "mail", "new")
        try {
            files.save("git-1", null)
            fail("saved to a host with another key")
        } catch (error: GitException.HostKeyMismatch) {
            assertEquals("ssh-ed25519 AAAAanotherKey", error.presented)
        }
        assertEquals("ssh-ed25519 AAAAanotherKey", files.repository("git-1")!!.presented)
        assertEquals("mail=pw", host.bytes)
        val saves = platform.git.saves.size
        files.syncInBackground()
        assertEquals(saves, platform.git.saves.size)
        platform.time = 9_000L
        files.trustPresentedKey("git-1", Identities(unusedIdentity))
        val settings = files.repository("git-1")!!
        assertEquals("ssh-ed25519 AAAAanotherKey", settings.hostKey)
        assertEquals(9_000L, settings.hostKeyConfirmed)
        assertNull(settings.presented)
        assertEquals("new", files.reveal("git-1", "mail"))
        assertEquals(SaveResult.Saved, files.save("git-1", null))
        assertEquals("mail=new;", host.bytes)
    }

    @Test
    fun aStoreWhoseHostChangedItsKeyDoesNotOpen() {
        val (_, files, host) = opened("mail=pw")
        files.lock()
        host.hostKey = "ssh-ed25519 AAAAanotherKey"
        files.open(Identities(unusedIdentity))
        assertTrue(files.failed().single().error is GitException.HostKeyMismatch)
        files.trustPresentedKey("git-1", Identities(unusedIdentity))
        assertEquals(listOf("git-1"), files.stores().map { it.id })
    }

    @Test
    fun syncingReadsWhatOtherDevicesPushed() {
        val (_, files, host) = opened("mail=pw")
        host.bytes = "mail=pw;bank=laptop;"
        assertEquals(SaveResult.Saved, files.sync("git-1", Identities(unusedIdentity)))
        assertEquals(listOf("mail", "bank"), files.stores().single().secrets)
    }

    @Test
    fun aPushRacedByAnotherDeviceIsMerged() {
        val (_, files, host) = opened("mail=pw")
        host.racing += "mail=pw;bank=laptop;"
        files.setSecret("git-1", "mail", "new")
        assertEquals(SaveResult.NeedsIdentity, files.save("git-1", null))
        assertEquals(SaveResult.Saved, files.save("git-1", Identities(unusedIdentity)))
        assertEquals("mail=new;bank=laptop;", host.bytes)
    }

    @Test
    fun conflictsOfAMergeAreNamed() {
        val (platform, files, host) = opened("mail=pw")
        host.bytes = "mail=laptop;"
        platform.core.conflicting += wtf.metio.pasejo.core.FileConflict("secret", "mail")
        files.setSecret("git-1", "mail", "phone")
        val result = files.save("git-1", Identities(unusedIdentity))
        assertEquals(SaveResult.Conflicts(listOf(wtf.metio.pasejo.core.FileConflict("secret", "mail"))), result)
        assertEquals("mail=laptop;", host.bytes)
    }

    @Test
    fun aRepositoryFileTheCoreNoLongerTrustsIsNotWrittenOverAndKeepsTheEdit() {
        val (platform, files, host) = opened("mail=pw")
        host.bytes = "mail=forged;"
        platform.core.storeChange = storeChange
        files.setSecret("git-1", "mail", "phone")
        try {
            files.save("git-1", Identities(unusedIdentity))
            fail("the file was written over")
        } catch (error: wtf.metio.pasejo.core.MobileException.File) {
            assertEquals(wtf.metio.pasejo.core.FileRefusal.STORE_CHANGED, error.refusal)
        }
        assertEquals("mail=forged;", host.bytes)
        assertTrue(files.edited("git-1"))
    }

    @Test
    fun aRefusalOfTheStoreReachesTheCallerAsItself() {
        val (platform, files, _) = opened("mail=pw")
        files.setSecret("git-1", "mail", "new")
        platform.core.onCommit = { throw wtf.metio.pasejo.core.MobileException.NotFound() }
        try {
            files.save("git-1", null)
            fail("the refusal disappeared")
        } catch (_: wtf.metio.pasejo.core.MobileException.NotFound) {
        }
    }

    @Test
    fun removingARepositoryStoreDeletesItsSeedAndLocalRepository() {
        val (platform, files, host) = opened("mail=pw")
        files.remove("git-1")
        assertTrue(platform.seeds.seeds.isEmpty())
        assertFalse(platform.git.kept("git-1"))
        assertTrue(files.listed().isEmpty())
        assertTrue(files.stores().isEmpty())
        assertEquals("the repository on the host stays", "mail=pw", host.bytes)
        assertTrue("no document to release", platform.docs.released.isEmpty())
    }

    @Test
    fun forgettingTheStoresDeletesEverySeed() {
        val (platform, files, _) = opened("mail=pw")
        files.forget()
        assertTrue(platform.seeds.seeds.isEmpty())
        assertFalse(platform.git.kept("git-1"))
    }

    @Test
    fun discardingEditsDropsAnUnpushedCommit() {
        val (_, files, host) = opened("mail=pw")
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        files.save("git-1", null)
        host.offline = false
        files.reopen("git-1", Identities(unusedIdentity))
        assertEquals("pw", files.reveal("git-1", "mail"))
        assertFalse(files.edited("git-1"))
        assertEquals("mail=pw", host.bytes)
    }

    @Test
    fun aRefusedDeployKeyKeepsTheStoreClosed() {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore("mail=pw")
        host.authorized.clear()
        platform.vault.files.open(Identities(unusedIdentity))
        assertTrue(platform.vault.files.failed().single().error is GitException.AuthenticationFailed)
    }

    /** Every seed handed to the git library is overwritten once used, as [DeployKeys.seed] asks of its caller. */
    @Test
    fun seedsHandedToTheGitLibraryAreOverwritten() {
        val url = "git@example.org:me/team.git"
        val handed = mutableListOf<ByteArray>()
        val seeds = FakeDeployKeys()
        val recording = object : DeployKeys by seeds {
            override fun seed(store: String) = seeds.seed(store).also { handed += it }
        }
        val git = FakeGitStores()
        val host = FakeGitHost("mail=pw")
        git.hosts[url] = host
        host.authorize(seeds.create("git-1"))
        val list = FakeStoreFileList(
            StoreFile("git-1", "", "Team", "team.age", GitSettings(url, "main", "team.age", "ssh-ed25519 AAAAdeploy", HOST_KEY, 500L)),
        )
        val files = FileSource(FakeFileStores(), list, FakeDocuments(), git, recording)
        files.open(Identities(unusedIdentity))
        assertEquals(listOf("git-1"), files.stores().map { it.id })
        files.reopen("git-1", Identities(unusedIdentity))
        files.lock()
        files.syncInBackground()
        assertEquals("unlock, reopen and background push", 3, handed.size)
        assertTrue("a seed stays in memory", handed.all { seed -> seed.all { it == 0.toByte() } })
    }

    /**
     * A host that presented another key once, such as on a network that
     * intercepts SSH, and the pinned key since: the store syncs again
     * without the person trusting the other key.
     */
    @Test
    fun aSaveWithThePinnedKeyClearsAKeyPresentedEarlier() {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore("mail=pw")
        val files = platform.vault.files
        files.open(Identities(unusedIdentity))
        host.hostKey = "ssh-ed25519 AAAAinterceptingKey"
        files.setSecret("git-1", "mail", "new")
        runCatching { files.save("git-1", null) }
        assertEquals("ssh-ed25519 AAAAinterceptingKey", files.presentedKey("git-1"))
        host.hostKey = HOST_KEY
        assertEquals(SaveResult.Saved, files.save("git-1", null))
        assertEquals("mail=new;", host.bytes)
        assertEquals("the host presented the pinned key again", null, files.presentedKey("git-1"))
    }

    /**
     * Trusting connects with the shown key before the person authenticates;
     * a cancelled authentication leaves no repository trusting it, so a
     * later save of the open store never reaches a host that presents it.
     */
    @Test
    fun aTrustWhoseAuthenticationIsCancelledLeavesNoRepositoryTrustingTheShownKey() {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore("mail=pw")
        val files = platform.vault.files
        files.open(Identities(unusedIdentity))
        val other = "ssh-ed25519 AAAAinterceptingKey"
        host.hostKey = other
        files.setSecret("git-1", "mail", "new")
        runCatching { files.save("git-1", null) }
        assertEquals(other, files.presentedKey("git-1"))
        platform.authentication = Result.failure(IllegalStateException("cancelled"))
        var trusted: Result<Unit>? = null
        platform.trustHostKey("git-1", other) { trusted = it }
        platform.finishAll()
        assertTrue(requireNotNull(trusted).isFailure)
        runCatching { files.save("git-1", null) }
        assertEquals("a save reached a host presenting a key nobody pinned", "mail=pw", host.bytes)
        assertEquals(HOST_KEY, files.repository("git-1")!!.hostKey)
    }

    @Test
    fun anUnlockWithThePinnedKeyClearsAKeyPresentedEarlier() {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore("mail=pw")
        val files = platform.vault.files
        host.hostKey = "ssh-ed25519 AAAAinterceptingKey"
        files.open(Identities(unusedIdentity))
        assertEquals("ssh-ed25519 AAAAinterceptingKey", files.presentedKey("git-1"))
        host.hostKey = HOST_KEY
        files.open(Identities(unusedIdentity))
        assertEquals(listOf("git-1"), files.stores().map { it.id })
        assertNull(files.presentedKey("git-1"))
    }

    /**
     * The background job runs on the worker between the unlock's fetch and
     * its open, while the person authenticates. The store opens with the
     * repository the fetch opened, so its saves reach the host, and the job
     * runs again later.
     */
    @Test
    fun theBackgroundJobLeavesAStoreAnUnlockFetchedToThatUnlock() {
        val platform = FakePlatform(null)
        platform.repositoryStore("mail=pw")
        var result: Result<Unit>? = null
        platform.unlockStores { result = it }
        platform.finish()
        assertTrue("the job runs again", platform.vault.files.syncInBackground())
        platform.finishAll()
        assertTrue(result.toString(), result!!.isSuccess)
        val files = platform.vault.files
        assertEquals(listOf("git-1"), files.stores().map { it.id })
        files.setSecret("git-1", "mail", "new")
        assertEquals(Result.success(SaveResult.Saved), runCatching { files.save("git-1", null) })
    }

    /** A background job that cannot merge an open store's waiting save keeps saying the save waits. */
    @Test
    fun theBackgroundJobLeavesAnOpenStoresMergeForTheDevicesKey() {
        val platform = FakePlatform(null)
        val (_, host) = platform.repositoryStore("mail=pw")
        val files = platform.vault.files
        files.open(Identities(unusedIdentity))
        host.offline = true
        files.setSecret("git-1", "mail", "new")
        assertEquals(SaveResult.Pending, files.save("git-1", null))
        host.offline = false
        host.bytes = "mail=pw;bank=laptop;"
        files.syncInBackground()
        assertTrue("the edits are not in the repository", files.edited("git-1"))
        assertTrue(platform.git.pending("git-1"))
        assertTrue("the store no longer says its save waits", files.repository("git-1")!!.waiting)
    }
}
