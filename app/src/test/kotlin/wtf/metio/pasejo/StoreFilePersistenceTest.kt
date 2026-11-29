// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The store-file list and the repository set-up as the app keeps them, with org.json in place of the platform's. */
class StoreFilePersistenceTest {
    private val dir: File = Files.createTempDirectory("pasejo-files").toFile().apply { deleteOnExit() }
    private val git = GitSettings("git@example.org:me/team.git", "main", "team.age", "ssh-ed25519 AAAAdeploy", HOST_KEY, 500L)

    @Test
    fun entriesWrittenBeforeGitSyncStillRead() {
        val file = File(dir, "files.json")
        file.writeText("""[{"id":"file-1","uri":"content://personal","label":"Personal","name":"personal.age"}]""")
        assertEquals(listOf(StoreFile("file-1", "content://personal", "Personal", "personal.age")), JsonStoreFileList(file).all())
    }

    @Test
    fun gitSettingsSurviveARestart() {
        val file = File(dir, "files.json")
        val list = JsonStoreFileList(file)
        list.add(StoreFile("file-1", "content://personal", "Personal"))
        list.add(StoreFile("git-1", "", "Team", "team.age", git))
        list.update("git-1") { it.copy(git = it.git?.copy(lastSync = 900L, waiting = true, presented = "ssh-ed25519 AAAAother")) }
        val read = JsonStoreFileList(file).all()
        assertEquals(listOf("file-1", "git-1"), read.map { it.id })
        assertNull(read[0].git)
        assertEquals(git.copy(lastSync = 900L, waiting = true, presented = "ssh-ed25519 AAAAother"), read[1].git)
    }

    @Test
    fun theRepositorySetUpSurvivesARestart() {
        val file = File(dir, "repository-setup.json")
        val pending = PendingRepository("git-1", "Team", "git@example.org:me/team.git", "main", "team.age", "ssh-ed25519 AAAAdeploy")
        JsonPendingRepositories(file).save(pending)
        assertEquals(pending, JsonPendingRepositories(file).load())
        val pinned = pending.copy(hostKey = HOST_KEY, hostKeyConfirmed = 700L)
        JsonPendingRepositories(file).save(pinned)
        assertEquals(pinned, JsonPendingRepositories(file).load())
        JsonPendingRepositories(file).clear()
        assertNull(JsonPendingRepositories(file).load())
    }
}
