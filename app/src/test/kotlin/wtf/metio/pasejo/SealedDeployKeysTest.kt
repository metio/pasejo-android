// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SealedDeployKeysTest {
    /** Seals by flipping every bit, under a key that [destroy] removes. */
    private class FlippingSealer : Sealer {
        var key = true
        override fun seal(plain: ByteArray) = ByteArray(plain.size) { plain[it].toInt().inv().toByte() }
        override fun unseal(sealed: ByteArray): ByteArray {
            if (!key) throw DeployKeyMissingException()
            return seal(sealed)
        }
        override fun destroy() {
            key = false
        }
    }

    private val dir: File = Files.createTempDirectory("deploy-keys").toFile()
    private val sealer = FlippingSealer()
    private val keys = SealedDeployKeys(dir, sealer)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun aSeedReadsBackSealed() {
        val seed = keys.create("git-1")
        assertEquals(SealedDeployKeys.SEED_BYTES, seed.size)
        assertArrayEquals(seed, keys.seed("git-1"))
        assertFalse(dir.listFiles()!!.single().readBytes().contentEquals(seed))
    }

    @Test(expected = DeployKeyMissingException::class)
    fun aDeletedSeedIsMissing() {
        keys.create("git-1")
        keys.delete("git-1")
        keys.seed("git-1")
    }

    @Test(expected = DeployKeyMissingException::class)
    fun aSeedWithoutItsSealingKeyIsMissing() {
        keys.create("git-1")
        sealer.destroy()
        keys.seed("git-1")
    }

    @Test
    fun destroyRemovesEverySeedAndTheSealingKey() {
        keys.create("git-1")
        keys.create("git-2")
        keys.destroy()
        assertEquals(0, dir.listFiles()!!.size)
        assertFalse(sealer.key)
    }
}
