// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class AtomicWriteTest {
    @Test
    fun aWriteReplacesTheContentAndLeavesNoTemporaryFile() {
        val dir = Files.createTempDirectory("atomic").toFile()
        try {
            val file = dir.resolve("files.json")
            atomicWrite(file, "first".toByteArray())
            atomicWrite(file, "second".toByteArray())
            assertEquals("second", file.readText())
            assertEquals(listOf("files.json"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }
}
