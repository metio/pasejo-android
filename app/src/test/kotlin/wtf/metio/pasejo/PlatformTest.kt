// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException

class PlatformTest {
    /**
     * A device the organization removed, as the core sees it at an unlock:
     * fetching the log clears the offline copy and reports the journal in
     * the device state, then the unlock fails with "not approved".
     */
    @Test
    fun aFailedUnlockSavesWhatTheCoreChangedInTheDeviceState() {
        val device = FakeDevice().apply {
            unlocked = false
            state = "{\"offline\":[\"copy\"],\"journal\":[\"read\"]}"
            onUnlock = { state = "{\"offline\":[],\"journal\":[]}" }
            unlockError = MobileException.Invalid(InvalidReason.NOT_APPROVED)
        }
        val env = FakePlatform(device)
        env.periodOpen = false
        var outcome: Result<Unit>? = null
        env.unlockStores { outcome = it }
        env.finishAll()
        assertTrue("the unlock failed: $outcome", outcome?.isFailure == true)
        assertEquals("{\"offline\":[],\"journal\":[]}", env.saved)
    }

    @Test
    fun aSaveThatFailsBehindAFailedWorkReportsTheWorksFailure() {
        val saveError = java.io.IOException("disk full")
        val env = object : FakePlatform(null) {
            override fun save() = throw saveError
        }
        val workError = IllegalStateException("refused")
        val thrown = runCatching { env.persisting { throw workError } }.exceptionOrNull()
        assertSame(workError, thrown)
        assertSame(saveError, thrown?.suppressed?.single())
        assertSame(saveError, runCatching { env.persisting { 1 } }.exceptionOrNull())
    }
}
