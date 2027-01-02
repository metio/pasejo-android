// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.AdminRefusal
import wtf.metio.pasejo.core.AuditFailure
import wtf.metio.pasejo.core.AuditRefusal
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.ImportRefusal
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyRefusal
import wtf.metio.pasejo.core.PlanRefusal
import wtf.metio.pasejo.core.PolicyDenial
import wtf.metio.pasejo.core.PolicyReason
import wtf.metio.pasejo.core.PolicySource
import wtf.metio.pasejo.core.TransferRefusal
import wtf.metio.pasejo.core.WriteRefusal
import wtf.metio.pasejo.core.maxFoundingNote
import wtf.metio.pasejo.git.GitException

/** A string resource and its arguments; an argument may be a phrase itself, worded before it is put in. */
data class Phrase(val text: Int, val args: List<Any> = emptyList())

/**
 * The text saying what went wrong, as a string resource and its
 * arguments, which may be [Phrase]s. An exception's own text is English,
 * may name file paths, and means nothing to the person, so an error
 * without a text of its own gets [R.string.error_unexpected] and its text
 * stays out of the result.
 */
fun errorText(error: Throwable): Pair<Int, List<Any>> = when (error) {
    is MobileException.Network -> R.string.error_network to listOf(error.reason)
    is MobileException.Refused -> R.string.error_refused to listOf(error.reason)
    is MobileException.Verification -> R.string.error_verification to listOf(error.reason)
    is MobileException.NotSignedIn -> R.string.error_not_signed_in to emptyList()
    is MobileException.Locked -> R.string.error_locked to emptyList()
    is NotFetchedException -> R.string.error_not_fetched to emptyList()
    is NothingOpenedException -> R.string.error_nothing_opened to emptyList()
    is MobileException.NotFound -> R.string.error_not_found to emptyList()
    is MobileException.NotARecipient -> R.string.error_not_a_recipient to emptyList()
    is MobileException.Key -> R.string.error_key to listOf(error.reason)
    is MobileException.File -> refusalText(error.refusal) to emptyList()
    is MobileException.Password -> passwordRefusalText(error.refusal) to emptyList()
    is MobileException.Invalid -> invalidText(error.reason) to emptyList()
    is MobileException.Outdated -> R.string.error_outdated to emptyList()
    is MobileException.Policy -> policyText(error.denial)
    is MobileException.Write -> writeRefusalText(error.refusal)
    is MobileException.Plan -> planRefusalText(error.refusal) to emptyList()
    is MobileException.Import -> importRefusalText(error.refusal)
    is MobileException.Passkey -> passkeyRefusalText(error.refusal) to emptyList()
    is MobileException.Founding -> foundingRefusalText(error.refusal)
    is MobileException.Admin -> adminRefusalText(error.refusal) to emptyList()
    is MobileException.Transfer -> transferRefusalText(error.refusal) to emptyList()
    is MobileException.Audit -> auditRefusalText(error.refusal) to emptyList()
    is MobileException.AuditFailed -> R.string.audit_failed to listOf(Phrase(auditFailureText(error.failure)))
    is TargetRefusedException -> targetRefusalText(error.refusal) to emptyList()
    is InsecureKeyStoreException -> R.string.error_insecure_key_store to emptyList()
    is NoScreenLockException -> R.string.error_no_screen_lock to emptyList()
    is DocumentNotDeletedException -> R.string.error_delete_refused to emptyList()
    is DeployKeyMissingException -> R.string.error_deploy_key_missing to emptyList()
    is GitException -> gitErrorText(error)
    is NoSignInException -> R.string.error_no_sign_in to listOf(error.server)
    is android.content.ActivityNotFoundException -> R.string.error_no_browser to emptyList()
    else -> R.string.error_unexpected to emptyList()
}

/** The text of a write to a server store that the core or the server refused. */
fun writeRefusalText(refusal: WriteRefusal): Pair<Int, List<Any>> = when (refusal) {
    WriteRefusal.ReadOnly -> R.string.write_read_only to emptyList()
    WriteRefusal.Offline -> R.string.write_offline to emptyList()
    WriteRefusal.NameMissing -> R.string.refusal_name_missing to emptyList()
    WriteRefusal.NameTaken -> R.string.refusal_name_taken to emptyList()
    WriteRefusal.MultilineValue -> R.string.write_multiline to emptyList()
    is WriteRefusal.ConcurrentChange -> R.string.write_concurrent to listOf(refusal.name)
    WriteRefusal.Busy -> R.string.write_busy to emptyList()
    WriteRefusal.Rekeyed -> R.string.write_rekeyed to emptyList()
    WriteRefusal.TooLarge -> R.string.write_too_large to emptyList()
}

/**
 * The text of a copy or move the core refused. The reason inside
 * [TransferRefusal.SourceKept] is English and stays out.
 */
fun transferRefusalText(refusal: TransferRefusal): Int = when (refusal) {
    TransferRefusal.SameStore -> R.string.transfer_same_store
    TransferRefusal.TargetTaken -> R.string.transfer_target_taken
    TransferRefusal.NameMissing -> R.string.refusal_name_missing
    TransferRefusal.NeedsDevice -> R.string.transfer_needs_device
    TransferRefusal.TargetNotSaved -> R.string.transfer_target_not_saved
    is TransferRefusal.SourceKept -> R.string.transfer_source_kept
}

/** Why an open store cannot take an entry; `null` stands for a store that is no target any more. */
fun targetRefusalText(refusal: TargetRefusal?): Int = when (refusal) {
    TargetRefusal.EXPORT_FORBIDDEN -> R.string.transfer_export_forbidden
    TargetRefusal.HOTP_ON_SERVER -> R.string.transfer_hotp_on_server
    TargetRefusal.UNSAVED -> R.string.transfer_unsaved
    null -> R.string.transfer_target_gone
}

/** Why a passkey could not be created or used. */
fun passkeyRefusalText(refusal: PasskeyRefusal): Int = when (refusal) {
    PasskeyRefusal.APP_ORIGIN -> R.string.passkey_app_origin
    PasskeyRefusal.RELYING_PARTY -> R.string.passkey_relying_party
    PasskeyRefusal.ALGORITHM -> R.string.passkey_algorithm
    PasskeyRefusal.STORE_REFUSES -> R.string.passkey_store_refuses
    PasskeyRefusal.OTHER_RELYING_PARTY -> R.string.passkey_other_relying_party
    PasskeyRefusal.NOT_ACCEPTED -> R.string.passkey_not_accepted
    PasskeyRefusal.UNCONFIRMED -> R.string.passkey_unconfirmed
    PasskeyRefusal.NO_SIGN_UP -> R.string.passkey_no_sign_up
    PasskeyRefusal.NOT_SAVED -> R.string.passkey_not_saved
    PasskeyRefusal.ORIGIN_MISMATCH -> R.string.passkey_origin_mismatch
    PasskeyRefusal.EXCLUDED -> R.string.passkey_excluded
    PasskeyRefusal.NOT_OFFERED -> R.string.passkey_not_offered
    PasskeyRefusal.VERIFICATION_REQUIRED -> R.string.passkey_verification_required
    PasskeyRefusal.PRF_NOT_SUPPORTED -> R.string.passkey_prf_not_supported
    PasskeyRefusal.PRF_SYNTAX -> R.string.passkey_prf_syntax
}

/** Why a request for early access was refused. */
fun foundingRefusalText(refusal: FoundingRefusal): Pair<Int, List<Any>> = when (refusal) {
    FoundingRefusal.NO_REQUESTS -> R.string.founding_no_requests to emptyList()
    FoundingRefusal.NOTE_TOO_LONG -> R.string.founding_note_too_long to listOf(maxFoundingNote().toInt())
    FoundingRefusal.NOTE_CONTROL_CHARACTER -> R.string.founding_note_control to emptyList()
}

/**
 * Why the core refused a change of the organization before signing it. A
 * change by somebody who is no admin mostly fails in the log's rules
 * instead, as [MobileException.Refused]. The reason inside
 * [AdminRefusal.Attestation] is English and stays out.
 */
fun adminRefusalText(refusal: AdminRefusal): Int = when (refusal) {
    AdminRefusal.Unchanged -> R.string.admin_unchanged
    AdminRefusal.NotAdmin -> R.string.admin_not_admin
    is AdminRefusal.TeamExists -> R.string.team_name_taken
    is AdminRefusal.UnknownTeam -> R.string.admin_unknown_team
    AdminRefusal.FingerprintMismatch -> R.string.admin_fingerprint_mismatch
    AdminRefusal.InvalidApprovalLink -> R.string.admin_invalid_link
    is AdminRefusal.NotPending -> R.string.admin_not_pending
    is AdminRefusal.NotMember -> R.string.admin_not_member
    is AdminRefusal.Attestation -> R.string.admin_attestation
    else -> R.string.admin_refused
}

/** Why the server shows this person no audit trail. */
fun auditRefusalText(refusal: AuditRefusal): Int = when (refusal) {
    AuditRefusal.NOT_PERMITTED -> R.string.audit_not_permitted
    AuditRefusal.NOT_OFFERED -> R.string.audit_not_offered
}

/** Which check an audit trail failed; [R.string.audit_failed] follows it with the advice not to trust the server. */
fun auditFailureText(failure: AuditFailure): Int = when (failure) {
    AuditFailure.CHECKPOINT -> R.string.audit_failed_checkpoint
    AuditFailure.COSIGNATURE -> R.string.audit_failed_cosignature
    AuditFailure.CHAIN -> R.string.audit_failed_chain
    AuditFailure.TREE -> R.string.audit_failed_tree
}

/** The text of a request the organization's plan refused. */
fun planRefusalText(refusal: PlanRefusal): Int = when (refusal) {
    PlanRefusal.LIMIT -> R.string.plan_limit
    PlanRefusal.LAPSED -> R.string.plan_lapsed
    PlanRefusal.LAPSED_LIMIT -> R.string.plan_lapsed_limit
    PlanRefusal.DISABLED -> R.string.plan_disabled
    PlanRefusal.OTHER -> R.string.plan_other
}

/**
 * Why a file to import does not read. The parser's own message is English
 * and stays out, as for any error without a text of its own.
 */
fun importRefusalText(refusal: ImportRefusal): Pair<Int, List<Any>> = when (refusal) {
    is ImportRefusal.NotCsv -> R.string.import_refusal_not_csv to emptyList()
    is ImportRefusal.MissingColumn -> R.string.import_refusal_missing_column to listOf(refusal.column)
    is ImportRefusal.DuplicateColumn -> R.string.import_refusal_duplicate_column to listOf(refusal.column)
}

/** The text of a reason the core gave in [MobileException.Invalid]. */
fun invalidText(reason: InvalidReason): Int = when (reason) {
    InvalidReason.NOT_A_URL -> R.string.invalid_server_url
    InvalidReason.SERVER_NOT_HTTPS -> R.string.invalid_server_https
    InvalidReason.SERVER_WITH_PATH -> R.string.invalid_server_path
    InvalidReason.NOT_AN_IDENTIFIER -> R.string.invalid_organization
    InvalidReason.NOT_A_FINGERPRINT -> R.string.invalid_genesis
    InvalidReason.OTHER_ORGANIZATION -> R.string.invalid_other_organization
    InvalidReason.NOT_JOINED -> R.string.invalid_not_joined
    InvalidReason.NOT_APPROVED -> R.string.invalid_not_approved
    InvalidReason.NO_SIGN_IN -> R.string.invalid_no_sign_in
    InvalidReason.MALFORMED_STATE, InvalidReason.UNSUPPORTED_STATE -> R.string.invalid_device_state
    InvalidReason.ONLY_TOTP -> R.string.invalid_only_totp
    InvalidReason.INVALID_ONE_TIME_PASSWORD -> R.string.refusal_one_time_password_invalid
    InvalidReason.STORE_WITHOUT_KEYS -> R.string.invalid_store_no_keys
    InvalidReason.NOT_SHARED -> R.string.invalid_store_not_shared
    InvalidReason.EPOCH_KEYS -> R.string.invalid_store_epoch_keys
    InvalidReason.APP_LINKS, InvalidReason.NOT_A_HOST_NAME -> R.string.invalid_app_links
    // The core never refuses a request of this app for these reasons: it asks for nothing unsupported, redeems no invitation and sets no recovery recipient.
    InvalidReason.UNSUPPORTED, InvalidReason.INVITATION_UNUSABLE, InvalidReason.NOT_A_RECIPIENT_KEY -> R.string.error_unexpected
}

/**
 * The text of a policy refusal: why, naming the policy's key, followed by
 * the layer that set the value, when the core knows it. A refusal by the
 * server names no layer.
 */
fun policyText(denial: PolicyDenial): Pair<Int, List<Any>> {
    val reason = policyReasonText(denial)
    val source = when (denial.source) {
        PolicySource.ORGANIZATION -> R.string.policy_source_organization
        PolicySource.DEVICE -> R.string.policy_source_device
        PolicySource.OPERATOR -> R.string.policy_source_operator
        null -> return reason.text to reason.args
    }
    return R.string.policy_denied to listOf(reason, Phrase(source))
}

private fun policyReasonText(denial: PolicyDenial): Phrase = when (val reason = denial.reason) {
    PolicyReason.Forbidden -> Phrase(R.string.policy_forbidden, listOf(denial.key))
    is PolicyReason.Limit -> Phrase(R.string.policy_limit, listOf(denial.key, reason.max.toInt()))
    PolicyReason.Unsupported -> Phrase(R.string.policy_unsupported, listOf(denial.key))
    is PolicyReason.Outdated -> Phrase(R.string.policy_outdated, listOf(reason.minimum))
    is PolicyReason.Protection -> Phrase(R.string.policy_protection, listOf(denial.key, protectionText(reason.required)))
    PolicyReason.NotCompared -> Phrase(R.string.policy_not_compared, listOf(denial.key))
    PolicyReason.Server -> if (denial.key.isEmpty()) Phrase(R.string.policy_server_unnamed) else Phrase(R.string.policy_server, listOf(denial.key))
}

/** The words for a level of `key_protection`; a level this release does not word stays as the policy names it. */
private fun protectionText(level: String): Any = when (level) {
    "hardware" -> Phrase(R.string.protection_hardware)
    "verified" -> Phrase(R.string.protection_verified)
    else -> level
}
