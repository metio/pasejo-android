// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.DeviceApproval
import wtf.metio.pasejo.core.OrgSettings
import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.ProposalView
import wtf.metio.pasejo.core.SettingsChange

/** What a settings change sends and warns about, and how the policies in force are worded. */
class OrganizationSettingsTest {
    private val current = OrgSettings(DeviceApproval.MANUAL, twoAdmin = false, autoJoin = false, offlineReads = true, pqWrappings = false)

    @Test
    fun aChangeNamesOnlyTheSettingsThatDiffer() {
        assertEquals(SettingsChange(), SettingsDraft().changeFrom(current))
        assertEquals(SettingsChange(autoJoin = true), SettingsDraft(autoJoin = true).changeFrom(current))
        assertEquals(
            SettingsChange(DeviceApproval.AUTOMATIC, twoAdmin = true, autoJoin = true, offlineReads = false, pqWrappings = true),
            SettingsDraft(DeviceApproval.AUTOMATIC, twoAdmin = true, autoJoin = true, offlineReads = false, pqWrappings = true).changeFrom(current),
        )
    }

    @Test
    fun aValueMovedBackIsNoChange() {
        val back = SettingsDraft(DeviceApproval.MANUAL, twoAdmin = false, autoJoin = false, offlineReads = true, pqWrappings = false)
        assertTrue(back.changeFrom(current).empty)
        assertEquals(SettingsDraft(), back.over(current))
        assertEquals(SettingsDraft(autoJoin = true), back.copy(autoJoin = true).over(current))
        assertFalse(SettingsChange(autoJoin = false).empty)
    }

    @Test
    fun aChangeKeepsTheOtherSettings() {
        assertEquals(current.copy(offlineReads = false), current.with(SettingsChange(offlineReads = false)))
        assertEquals(
            OrgSettings(DeviceApproval.AUTOMATIC, twoAdmin = true, autoJoin = true, offlineReads = true, pqWrappings = true),
            current.with(SettingsChange(DeviceApproval.AUTOMATIC, twoAdmin = true, autoJoin = true, pqWrappings = true)),
        )
    }

    @Test
    fun postQuantumRecipientsFollowTheCoresRule() {
        for (recipient in listOf("age1pq1qqqqzzz", "AGE1PQ1QQQQZZZ", "age1tagpq1qqqqzzz")) assertTrue(recipient, postQuantumRecipient(recipient))
        for (recipient in listOf("age1ql3z7hjy", "age1tag1qqqqzzz", "age1yubikey1qqqqzzz", "ssh-ed25519 AAAAC3", "age1pq", "")) {
            assertFalse(recipient, postQuantumRecipient(recipient))
        }
    }

    private fun review(
        change: SettingsChange = SettingsChange(autoJoin = true),
        current: OrgSettings = this.current,
        waiting: WaitingChanges = WaitingChanges(),
        signingAdmins: Int = 2,
        classicRecovery: Boolean = false,
    ) = SettingsReview(current, change, emptyList(), waiting, signingAdmins, classicRecovery)

    @Test
    fun aSecondAdminIsNeededWhileTwoAdminsAreOnAndForTurningThemOnOrOff() {
        assertFalse(review().needsSecondAdmin)
        assertTrue(review(current = current.copy(twoAdmin = true)).needsSecondAdmin)
        assertTrue(review(SettingsChange(twoAdmin = true)).needsSecondAdmin)
        assertTrue(review(SettingsChange(twoAdmin = false), current.copy(twoAdmin = true)).needsSecondAdmin)
    }

    @Test
    fun nobodyCanCosignWithFewerThanTwoSigningAdmins() {
        val twoAdmin = current.copy(twoAdmin = true)
        assertTrue(review(current = twoAdmin, signingAdmins = 1).nobodyToCosign)
        assertFalse(review(current = twoAdmin, signingAdmins = 2).nobodyToCosign)
        assertFalse(review(signingAdmins = 1).nobodyToCosign)
    }

    @Test
    fun aRecordedChangeLapsesWhateverWaits() {
        val waiting = WaitingChanges(total = 1)
        assertTrue(review(waiting = waiting).lapsesWaiting)
        assertFalse(review().lapsesWaiting)
        // A proposal does not touch the log.
        assertFalse(review(current = current.copy(twoAdmin = true), waiting = waiting).lapsesWaiting)
    }

    @Test
    fun postQuantumKeysOnlyIsBlockedByAClassicRecoveryRecipient() {
        val change = SettingsChange(pqWrappings = true)
        assertTrue(review(change, classicRecovery = true).blocked)
        assertFalse(review(change).blocked)
        assertFalse(review(classicRecovery = true).blocked)
    }

    @Test
    fun theNewestSettingsProposalIsNamedByItsAuthorsOwner() {
        val org = organizationOf(orgView(), emptyMap(), "device-1", 600)
        fun proposal(kind: String, author: String, label: String, created: ULong) = ProposalView("p-$created", kind, author, label, created)
        val waiting = waitingChanges(
            listOf(
                proposal("org.settings", "device-1", "Pixel", 10u),
                proposal("org.settings", "device-2", "", 20u),
                proposal("member.role", "device-1", "Pixel", 30u),
            ),
            org,
        )
        assertEquals(WaitingChanges(WaitingChange("bob@example.com", 20), total = 3), waiting)
        assertEquals("Laptop", waitingChanges(listOf(proposal("org.settings", "device-gone-1", "Laptop", 1u)), org).settings?.author)
        assertEquals("device-g", waitingChanges(listOf(proposal("org.settings", "device-gone-1", "", 1u)), org).settings?.author)
        assertEquals(WaitingChanges(total = 1), waitingChanges(listOf(proposal("member.role", "device-1", "", 1u)), org))
    }

    private val open = PolicyView(null, true, null, true, true, true, "any", null, false, emptyList())

    private fun rows(policy: PolicyView, managed: ManagedConfig = ManagedConfig(), offlineReads: Boolean? = null) =
        policiesOf(policy, managed, offlineReads).rows.associateBy { it.key }

    @Test
    fun everyPolicyHasARowWithItsValue() {
        val allowed = Phrase(R.string.policy_allowed)
        val unlimited = Phrase(R.string.policy_no_limit)
        assertEquals(
            mapOf(
                "unlock_max_seconds" to unlimited,
                "clipboard_allowed" to allowed,
                "clipboard_clear_seconds" to unlimited,
                "export_allowed" to allowed,
                "file_stores_allowed" to allowed,
                "offline_reads" to allowed,
                "key_protection" to Phrase(R.string.key_protection_any),
                "min_client_version" to Phrase(R.string.policy_any_release),
            ),
            rows(open).mapValues { it.value.value },
        )
        val forbidden = Phrase(R.string.policy_not_allowed)
        assertEquals(
            mapOf(
                "unlock_max_seconds" to Phrase(R.string.policy_at_most, listOf(60L)),
                "clipboard_allowed" to forbidden,
                "clipboard_clear_seconds" to Phrase(R.string.policy_at_most, listOf(20L)),
                "export_allowed" to forbidden,
                "file_stores_allowed" to forbidden,
                "offline_reads" to forbidden,
                "key_protection" to Phrase(R.string.key_protection_hardware),
                "min_client_version" to "2026.12.7",
            ),
            rows(PolicyView(60u, false, 20u, false, false, false, "hardware", "2026.12.7", false, emptyList())).mapValues { it.value.value },
        )
        assertEquals(8, rows(open).values.map { it.label }.distinct().size)
    }

    @Test
    fun protectionLevelsThisReleaseDoesNotWordStayAsTheyAre() {
        assertEquals(Phrase(R.string.key_protection_verified), rows(open.copy(keyProtection = "verified")).getValue("key_protection").value)
        assertEquals("quantum", rows(open.copy(keyProtection = "quantum")).getValue("key_protection").value)
    }

    @Test
    fun aRowNamesWhatTheManagedConfigurationSets() {
        assertTrue(rows(open).values.all { it.managed == null })
        val managed = ManagedConfig(
            maxUnlockSeconds = 120,
            allowCopy = false,
            clipboardClearSeconds = 30,
            exportAllowed = true,
            offlineReads = false,
            keyProtection = "verified",
            minClientVersion = "2026.12.1",
        )
        assertEquals(
            mapOf(
                "unlock_max_seconds" to Phrase(R.string.policy_at_most, listOf(120L)),
                "clipboard_allowed" to Phrase(R.string.policy_not_allowed),
                "clipboard_clear_seconds" to Phrase(R.string.policy_at_most, listOf(30L)),
                "export_allowed" to Phrase(R.string.policy_allowed),
                "file_stores_allowed" to null,
                "offline_reads" to Phrase(R.string.policy_not_allowed),
                "key_protection" to Phrase(R.string.key_protection_verified),
                "min_client_version" to "2026.12.1",
            ),
            rows(open, managed).mapValues { it.value.managed },
        )
    }

    @Test
    fun offlineReadsAreMarkedStricterOnlyWhenTheOrganizationAllowsThem() {
        val forbidden = open.copy(offlineReads = false)
        assertTrue(rows(forbidden, offlineReads = true).getValue("offline_reads").stricter)
        assertFalse(rows(forbidden, offlineReads = false).getValue("offline_reads").stricter)
        assertFalse(rows(forbidden).getValue("offline_reads").stricter)
        assertFalse(rows(open, offlineReads = true).getValue("offline_reads").stricter)
    }

    @Test
    fun anOutdatedReleaseAndUnknownPoliciesAreNamed() {
        val policies = policiesOf(open.copy(minClientVersion = "2027.1.1", outdated = true, unsupported = listOf("new_key", "other_key")), ManagedConfig())
        assertEquals("2027.1.1", policies.outdated)
        assertEquals(listOf("new_key", "other_key"), policies.unsupported)
        assertNull(policiesOf(open.copy(minClientVersion = "2026.1.1"), ManagedConfig()).outdated)
    }
}
