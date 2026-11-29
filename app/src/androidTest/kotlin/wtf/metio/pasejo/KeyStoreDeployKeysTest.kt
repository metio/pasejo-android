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
    private lateinit var keys: KeyStoreDeployKeys

    @Before
    fun setUp() {
        dir = File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir, "test-deploy-keys")
        keys = KeyStoreDeployKeys(dir, TEST_ALIAS_PREFIX)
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
        assertEquals(KeyStoreDeployKeys.SEED_BYTES, seed.size)
        assertArrayEquals(seed, KeyStoreDeployKeys(dir, TEST_ALIAS_PREFIX).seed("git-1"))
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
        } catch (_: java.io.IOException) {
        }
        assertArrayEquals(second, keys.seed("git-2"))
    }

    @Test
    fun destroyRemovesEverySeedAndTheSealingKey() {
        keys.create("git-1")
        keys.destroy()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(store.containsAlias(keys.sealAlias))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun testSeedsLeaveTheAppsKeysAlone() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val app = KeyStoreDeployKeys(File(dir, "app-view"), DeviceKeys.APP_ALIAS_PREFIX)
        assertNotEquals(app.sealAlias, keys.sealAlias)
        val had = store.containsAlias(app.sealAlias)
        keys.create("git-1")
        assertEquals(had, store.containsAlias(app.sealAlias))
        keys.destroy()
        assertEquals(had, store.containsAlias(app.sealAlias))
    }
}
