// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.PolicyEntry
import wtf.metio.pasejo.core.PolicyValue

class ManagedConfigTest {
    @Test
    fun valuesAreReadAndTrimmed() {
        val values = mapOf(
            "server_url" to " https://pasejo.example ",
            "organization" to "org",
            "genesis_hash" to "hash",
            "checkpoint_key" to "key",
            "max_unlock_seconds" to 60,
            "allow_copy" to false,
        )
        val config = ManagedConfig.parse(values::get)
        assertEquals("https://pasejo.example", config.serverUrl)
        assertEquals("org", config.organization)
        assertEquals("hash", config.genesisHash)
        assertEquals("key", config.checkpointKey)
        assertEquals(60, config.maxUnlockSeconds)
        assertFalse(config.allowCopy)
    }

    @Test
    fun absentOrMistypedValuesLeaveTheChoiceToThePerson() {
        val config = ManagedConfig.parse(mapOf("server_url" to "  ", "max_unlock_seconds" to "60", "allow_copy" to "no")::get)
        assertNull(config.serverUrl)
        assertNull(config.maxUnlockSeconds)
        assertTrue(config.allowCopy)
    }

    @Test
    fun withoutPolicyEveryUsualPeriodCanBeChosen() =
        assertEquals(listOf(60, 300, 900, 3600), ManagedConfig().unlockChoices())

    @Test
    fun thePolicyRemovesLongerChoices() =
        assertEquals(listOf(60, 300), ManagedConfig(maxUnlockSeconds = 600).unlockChoices())

    @Test
    fun aCapBelowEveryChoiceIsTheOnlyChoice() =
        assertEquals(listOf(30), ManagedConfig(maxUnlockSeconds = 30).unlockChoices())

    @Test
    fun thePolicyCapsTheUnlockPeriod() {
        assertEquals(300, ManagedConfig().unlockSeconds())
        assertEquals(60, ManagedConfig(maxUnlockSeconds = 60).unlockSeconds())
        assertEquals(300, ManagedConfig(maxUnlockSeconds = 900).unlockSeconds())
        assertEquals(ManagedConfig.MIN_UNLOCK_SECONDS, ManagedConfig(maxUnlockSeconds = 1).unlockSeconds())
        assertEquals(ManagedConfig.MAX_UNLOCK_SECONDS, ManagedConfig().unlockSeconds(100_000))
        assertEquals(ManagedConfig.MIN_UNLOCK_SECONDS, ManagedConfig().unlockSeconds(0))
    }

    @Test
    fun thePolicyKeysAreReadAndTrimmed() {
        val values = mapOf(
            "clipboard_clear_seconds" to 20,
            "export_allowed" to false,
            "offline_reads" to false,
            "key_protection" to " hardware ",
            "min_client_version" to "2026.12.7",
        )
        val config = ManagedConfig.parse(values::get)
        assertEquals(20, config.clipboardClearSeconds)
        assertEquals(false, config.exportAllowed)
        assertEquals(false, config.offlineReads)
        assertEquals("hardware", config.keyProtection)
        assertEquals("2026.12.7", config.minClientVersion)
    }

    @Test
    fun mistypedPolicyKeysAreIgnored() {
        val values = mapOf(
            "clipboard_clear_seconds" to "20",
            "export_allowed" to "no",
            "offline_reads" to 0,
            "key_protection" to 2,
            "min_client_version" to "  ",
        )
        assertEquals(ManagedConfig(), ManagedConfig.parse(values::get))
    }

    @Test
    fun withoutRestrictionsThePhoneAddsNoPolicy() =
        assertEquals(emptyList<PolicyEntry>(), ManagedConfig.parse { null }.policyEntries())

    @Test
    fun everyRestrictionTheControllerSetBecomesAPolicyEntryUnderTheLogsKey() {
        val values = mapOf(
            "max_unlock_seconds" to 60,
            "allow_copy" to false,
            "clipboard_clear_seconds" to 20,
            "export_allowed" to false,
            "offline_reads" to true,
            "key_protection" to "verified",
            "min_client_version" to "2026.12.7",
        )
        assertEquals(
            listOf(
                PolicyEntry("unlock_max_seconds", PolicyValue.Number(60)),
                PolicyEntry("clipboard_allowed", PolicyValue.Flag(false)),
                PolicyEntry("clipboard_clear_seconds", PolicyValue.Number(20)),
                PolicyEntry("export_allowed", PolicyValue.Flag(false)),
                PolicyEntry("offline_reads", PolicyValue.Flag(true)),
                PolicyEntry("key_protection", PolicyValue.Text("verified")),
                PolicyEntry("min_client_version", PolicyValue.Text("2026.12.7")),
            ),
            ManagedConfig.parse(values::get).policyEntries(),
        )
    }

    @Test
    fun allowedCopyingAddsNothingSinceItIsTheDefault() =
        assertEquals(emptyList<PolicyEntry>(), ManagedConfig.parse(mapOf("allow_copy" to true)::get).policyEntries())

    @Test
    fun periodsOutsideThePolicysRangeAreMovedIntoIt() =
        assertEquals(
            listOf(
                PolicyEntry("unlock_max_seconds", PolicyValue.Number(10)),
                PolicyEntry("clipboard_clear_seconds", PolicyValue.Number(3600)),
            ),
            ManagedConfig(maxUnlockSeconds = 1, clipboardClearSeconds = 100_000).policyEntries(),
        )

    @Test
    fun theSmallerOfBothCapsLimitsTheUnlockPeriod() {
        assertEquals(60, ManagedConfig(maxUnlockSeconds = 900).unlockSeconds(300, policyMax = 60))
        assertEquals(60, ManagedConfig(maxUnlockSeconds = 60).unlockSeconds(300, policyMax = 900))
        assertEquals(120, ManagedConfig().unlockSeconds(300, policyMax = 120))
        assertEquals(listOf(60, 300), ManagedConfig().unlockChoices(policyMax = 600))
        assertEquals(listOf(30), ManagedConfig(maxUnlockSeconds = 900).unlockChoices(policyMax = 30))
    }

    @Test
    fun theClipboardClearTimeIsCappedByTheManagedConfiguration() {
        assertEquals(45, ManagedConfig().clipboardSeconds())
        assertEquals(20, ManagedConfig(clipboardClearSeconds = 20).clipboardSeconds())
        assertEquals(45, ManagedConfig(clipboardClearSeconds = 600).clipboardSeconds())
        assertEquals(5, ManagedConfig(clipboardClearSeconds = 1).clipboardSeconds())
    }
}
