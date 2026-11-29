// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyStoreDeployKeysTest {
    private lateinit var dir: File
    private lateinit var keys: SealedDeployKeys
    private val sealAlias = KeyStoreSealer.deployKeys(TEST_ALIAS_PREFIX).alias

    private fun deployKeys(dir: File, aliasPrefix: String) = SealedDeployKeys(dir, KeyStoreSealer.deployKeys(aliasPrefix))

    @Before
    fun setUp() {
        dir = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "test-deploy-keys")
        keys = deployKeys(dir, TEST_ALIAS_PREFIX)
        keys.destroy()
    }

    @After
    fun tearDown() {
        keys.destroy()
        dir.delete()
    }

    @Test
    fun aSeedReadsBackAfterARestart() {
        val seed = keys.create("git-1")
        assertEquals(SealedDeployKeys.SEED_BYTES, seed.size)
        assertArrayEquals(seed, deployKeys(dir, TEST_ALIAS_PREFIX).seed("git-1"))
        assertNotEquals(seed.toList(), keys.create("git-2").toList())
    }

    @Test
    fun aSeedIsKeptSealed() {
        val seed = keys.create("git-1")
        val kept = dir.listFiles().orEmpty().single().readBytes()
        assertFalse("the file holds the seed in plaintext", kept.toList().windowed(seed.size).any { it == seed.toList() })
    }

    @Test
    fun deletingASeedLeavesTheOthers() {
        keys.create("git-1")
        val second = keys.create("git-2")
        keys.delete("git-1")
        try {
            keys.seed("git-1")
            fail("read a deleted seed")
        } catch (_: DeployKeyMissingException) {
        }
        assertArrayEquals(second, keys.seed("git-2"))
    }

    @Test
    fun destroyRemovesEverySeedAndTheSealingKey() {
        keys.create("git-1")
        keys.destroy()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(store.containsAlias(sealAlias))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun testSeedsLeaveTheAppsKeysAlone() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val appAlias = KeyStoreSealer.deployKeys(DeviceKeys.APP_ALIAS_PREFIX).alias
        assertNotEquals(appAlias, sealAlias)
        val had = store.containsAlias(appAlias)
        keys.create("git-1")
        assertEquals(had, store.containsAlias(appAlias))
        keys.destroy()
        assertEquals(had, store.containsAlias(appAlias))
    }
}
