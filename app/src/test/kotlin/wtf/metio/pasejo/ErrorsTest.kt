// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import wtf.metio.pasejo.core.AdminRefusal
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyRefusal
import wtf.metio.pasejo.core.PlanRefusal
import wtf.metio.pasejo.core.PolicyDenial
import wtf.metio.pasejo.core.PolicyReason
import wtf.metio.pasejo.core.PolicySource
import wtf.metio.pasejo.core.TransferRefusal
import wtf.metio.pasejo.core.WriteRefusal

class ErrorsTest {
    /** The reasons no request of this app leads to. */
    private val unmet = setOf(
        InvalidReason.UNSUPPORTED, InvalidReason.INVITATION_UNUSABLE, InvalidReason.INVITATION_FOR_OTHER_ORGANIZATION,
        InvalidReason.NOT_A_RECIPIENT_KEY,
    )

    @Test
    fun everyReasonThisAppCanMeetHasATextOfItsOwn() {
        for (reason in InvalidReason.entries - unmet) {
            assertNotEquals(reason.name, R.string.error_unexpected, invalidText(reason))
        }
    }

    @Test
    fun everyWriteRefusalHasATextOfItsOwn() {
        val refusals = listOf(
            WriteRefusal.ReadOnly, WriteRefusal.Offline, WriteRefusal.NameMissing, WriteRefusal.NameTaken,
            WriteRefusal.MultilineValue, WriteRefusal.ConcurrentChange("mail"), WriteRefusal.Busy, WriteRefusal.Rekeyed,
            WriteRefusal.TooLarge,
        )
        val texts = refusals.map { errorText(MobileException.Write(it)).first }
        assertEquals(refusals.size, texts.distinct().size)
        assertEquals(false, R.string.error_unexpected in texts)
        assertEquals(R.string.write_concurrent to listOf<Any>("mail"), errorText(MobileException.Write(WriteRefusal.ConcurrentChange("mail"))))
    }

    @Test
    fun everyTransferRefusalHasATextOfItsOwnWithoutTheCoresReason() {
        val refusals = listOf(
            TransferRefusal.SameStore, TransferRefusal.TargetTaken, TransferRefusal.NameMissing,
            TransferRefusal.NeedsDevice, TransferRefusal.TargetNotSaved, TransferRefusal.SourceKept("disk full"),
        )
        val texts = refusals.map { errorText(MobileException.Transfer(it)) } + (TargetRefusal.entries + null).map { errorText(TargetRefusedException(it)) }
        assertEquals(texts.size, texts.distinct().size)
        assertEquals(false, R.string.error_unexpected in texts.map { it.first })
        assertEquals(true, texts.all { it.second.isEmpty() })
    }

    @Test
    fun anAdminRefusalSaysWhatTheAppCanNameAndOtherwiseThatPasejoRefused() {
        val named = mapOf(
            AdminRefusal.Unchanged to R.string.admin_unchanged,
            AdminRefusal.NotAdmin to R.string.admin_not_admin,
            AdminRefusal.TeamExists("Ops") to R.string.team_name_taken,
            AdminRefusal.UnknownTeam("team-ops") to R.string.admin_unknown_team,
            AdminRefusal.FingerprintMismatch to R.string.admin_fingerprint_mismatch,
            AdminRefusal.InvalidApprovalLink to R.string.admin_invalid_link,
            AdminRefusal.NotPending("d") to R.string.admin_not_pending,
            AdminRefusal.NotMember("u") to R.string.admin_not_member,
            AdminRefusal.Attestation("none") to R.string.admin_attestation,
            AdminRefusal.RotatingDevice to R.string.admin_rotating_device,
            AdminRefusal.RecoveryRecipient to R.string.admin_recovery_recipient,
        )
        val general = listOf(
            AdminRefusal.UnknownDevice("d"), AdminRefusal.UnknownStore("s"),
            AdminRefusal.NotPaper, AdminRefusal.InvalidPolicyKey("k"), AdminRefusal.UnknownPolicyKey("k"), AdminRefusal.InvalidPolicyValue("k"),
            AdminRefusal.RepeatedPolicyKey("k"), AdminRefusal.NotJson("k"), AdminRefusal.BadSignature, AdminRefusal.UnknownProposal("p"),
        )
        for ((refusal, text) in named + general.associateWith { R.string.admin_refused }) {
            assertEquals("$refusal", text to emptyList<Any>(), errorText(MobileException.Admin(refusal)))
        }
    }

    @Test
    fun everyPasskeyRefusalHasATextOfItsOwn() {
        val texts = PasskeyRefusal.entries.map { errorText(MobileException.Passkey(it)).first }
        assertEquals(PasskeyRefusal.entries.size, texts.distinct().size)
        assertEquals(false, R.string.error_unexpected in texts)
    }

    @Test
    fun everyFoundingRefusalThisAppCanMeetHasATextOfItsOwn() {
        val met = FoundingRefusal.entries - FoundingRefusal.NO_FOUNDING
        val texts = met.map { errorText(MobileException.Founding(it)).first }
        assertEquals(met.size, texts.distinct().size)
        assertEquals(false, R.string.error_unexpected in texts)
    }

    @Test
    fun everyPlanRefusalHasATextOfItsOwn() {
        val texts = PlanRefusal.entries.map { errorText(MobileException.Plan(it)).first }
        assertEquals(PlanRefusal.entries.size, texts.distinct().size)
        assertEquals(false, R.string.error_unexpected in texts)
    }

    @Test
    fun theCoresInvalidReasonsAreWordedByTheApp() {
        assertEquals(
            R.string.invalid_server_https to emptyList<Any>(),
            errorText(MobileException.Invalid(InvalidReason.SERVER_NOT_HTTPS)),
        )
    }

    @Test
    fun anExceptionWithoutATextOfItsOwnIsUnexpected() {
        assertEquals(R.string.error_unexpected to emptyList<Any>(), errorText(java.io.FileNotFoundException("/data/user/0/secret")))
    }

    private fun refused(key: String, reason: PolicyReason, source: PolicySource?) =
        errorText(MobileException.Policy(PolicyDenial(key, reason, source)))

    @Test
    fun anOutdatedReleaseNamesTheOldestAllowedOneAndWhoSetIt() {
        assertEquals(
            R.string.policy_denied to listOf(
                Phrase(R.string.policy_outdated, listOf("2026.12.7")),
                Phrase(R.string.policy_source_organization),
            ),
            refused("min_client_version", PolicyReason.Outdated("2026.12.7"), PolicySource.ORGANIZATION),
        )
    }

    @Test
    fun aRefusalNamesThePolicyAndTheLayerThatSetIt() {
        assertEquals(
            R.string.policy_denied to listOf(Phrase(R.string.policy_forbidden, listOf("clipboard_allowed")), Phrase(R.string.policy_source_device)),
            refused("clipboard_allowed", PolicyReason.Forbidden, PolicySource.DEVICE),
        )
        assertEquals(
            R.string.policy_denied to listOf(Phrase(R.string.policy_limit, listOf("unlock_max_seconds", 60)), Phrase(R.string.policy_source_operator)),
            refused("unlock_max_seconds", PolicyReason.Limit(60u), PolicySource.OPERATOR),
        )
    }

    @Test
    fun aKeyProtectionRefusalWordsTheRequiredLevel() {
        assertEquals(
            R.string.policy_denied to listOf(
                Phrase(R.string.policy_protection, listOf("key_protection", Phrase(R.string.protection_hardware))),
                Phrase(R.string.policy_source_organization),
            ),
            refused("key_protection", PolicyReason.Protection("hardware"), PolicySource.ORGANIZATION),
        )
    }

    @Test
    fun aServerRefusalNamesNoLayer() {
        assertEquals(R.string.policy_server to listOf<Any>("export_allowed"), refused("export_allowed", PolicyReason.Server, null))
        assertEquals(R.string.policy_server_unnamed to emptyList<Any>(), refused("", PolicyReason.Server, null))
    }

    @Test
    fun everyPolicyReasonHasATextOfItsOwn() {
        val reasons = listOf(
            PolicyReason.Forbidden,
            PolicyReason.Limit(1u),
            PolicyReason.Unsupported,
            PolicyReason.Outdated("2026.12.7"),
            PolicyReason.Protection("verified"),
            PolicyReason.NotCompared,
            PolicyReason.Server,
        )
        for (reason in reasons) {
            assertNotEquals(reason.toString(), R.string.error_unexpected, refused("key", reason, null).first)
        }
    }

    @Test
    fun aServerThatIsTooOldNamesItsOperator() =
        assertEquals(R.string.error_server_outdated to emptyList<Any>(), errorText(MobileException.ServerOutdated()))

    @Test
    fun aNewerOrganizationAsksForAnUpdate() =
        assertEquals(R.string.error_outdated to emptyList<Any>(), errorText(MobileException.Outdated()))
}
