// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreFileListTest {
    private lateinit var file: File

    @Before
    fun setUp() {
        file = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "test-files.json").apply { delete() }
    }

    @After
    fun tearDown() {
        file.delete()
    }

    @Test
    fun addedFilesSurviveARestart() {
        val first = StoreFile("file-1", "content://docs/one", "Personal \"home\"")
        val second = StoreFile("file-2", "content://docs/two", "Work", "work store.age")
        JsonStoreFileList(file).apply {
            add(first)
            add(second)
        }
        assertEquals(listOf(first, second), JsonStoreFileList(file).all())
    }

    @Test
    fun aFileListedWithoutItsDocumentNameIsNamedAfterItsLabel() {
        file.writeText("""[{"id":"file-1","uri":"content://docs/one","label":"Personal.age"}]""")
        assertEquals(listOf(StoreFile("file-1", "content://docs/one", "Personal.age", "Personal.age")), JsonStoreFileList(file).all())
    }

    @Test
    fun theGitSettingsOfAStoreSurviveARestart() {
        val git = GitSettings("git@example.org:me/team.git", "main", "team.age", "ssh-ed25519 AAAAdeploy", "ssh-ed25519 AAAAhost", 500L)
        JsonStoreFileList(file).apply {
            add(StoreFile("file-1", "content://docs/one", "Personal"))
            add(StoreFile("git-1", "", "Team", "team.age", git))
            update("git-1") { it.copy(git = it.git?.copy(lastSync = 900L, waiting = true)) }
        }
        val read = JsonStoreFileList(file).all()
        assertEquals(StoreFile("file-1", "content://docs/one", "Personal"), read[0])
        assertEquals(git.copy(lastSync = 900L, waiting = true), read[1].git)
    }

    @Test
    fun clearingForgetsEveryFile() {
        val list = JsonStoreFileList(file)
        list.add(StoreFile("file-1", "content://docs/one", "Personal"))
        list.clear()
        assertEquals(emptyList<StoreFile>(), list.all())
        assertFalse(file.exists())
        assertEquals(emptyList<StoreFile>(), JsonStoreFileList(file).all())
    }

    @Test
    fun aRemovedFileStaysRemovedAfterARestart() {
        val first = StoreFile("file-1", "content://docs/one", "Personal")
        val second = StoreFile("file-2", "content://docs/two", "Work")
        JsonStoreFileList(file).apply {
            add(first)
            add(second)
            remove("file-1")
        }
        assertEquals(listOf(second), JsonStoreFileList(file).all())
    }
}
