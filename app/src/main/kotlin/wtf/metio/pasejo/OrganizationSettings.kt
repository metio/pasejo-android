// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceApproval
import wtf.metio.pasejo.core.OrgSettings
import wtf.metio.pasejo.core.PolicyValue
import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.ProposalView
import wtf.metio.pasejo.core.SettingsChange
import wtf.metio.pasejo.core.SettingsNotice

/** The settings an admin changed on the screen and did not record yet; `null` leaves a setting as the organization has it. */
data class SettingsDraft(
    val deviceApproval: DeviceApproval? = null,
    val twoAdmin: Boolean? = null,
    val autoJoin: Boolean? = null,
    val offlineReads: Boolean? = null,
    val pqWrappings: Boolean? = null,
) {
    /** The change that turns `current` into what the admin chose, naming only the settings that differ. */
    fun changeFrom(current: OrgSettings) = SettingsChange(
        deviceApproval = deviceApproval.takeIf { it != current.deviceApproval },
        twoAdmin = twoAdmin.takeIf { it != current.twoAdmin },
        autoJoin = autoJoin.takeIf { it != current.autoJoin },
        offlineReads = offlineReads.takeIf { it != current.offlineReads },
        pqWrappings = pqWrappings.takeIf { it != current.pqWrappings },
    )

    /**
     * The draft without the values `current` already has, so a setting moved
     * back is untouched again and follows what other admins make of it.
     */
    fun over(current: OrgSettings): SettingsDraft =
        changeFrom(current).run { SettingsDraft(deviceApproval, twoAdmin, autoJoin, offlineReads, pqWrappings) }
}

/** Whether the change names no setting. */
val SettingsChange.empty: Boolean get() = this == SettingsChange()

/** These settings once `change` took effect. */
fun OrgSettings.with(change: SettingsChange) = OrgSettings(
    deviceApproval = change.deviceApproval ?: deviceApproval,
    twoAdmin = change.twoAdmin ?: twoAdmin,
    autoJoin = change.autoJoin ?: autoJoin,
    offlineReads = change.offlineReads ?: offlineReads,
    pqWrappings = change.pqWrappings ?: pqWrappings,
)

/** A settings change that waits for a second admin, proposed by [author] at [created] in milliseconds since the epoch. */
data class WaitingChange(val author: String, val created: Long)

/**
 * The changes waiting for a second admin: the newest one of the settings
 * and how many wait in [total], of whatever kind. [unknown] says that the
 * server did not list them, so nothing about waiting changes is known.
 */
data class WaitingChanges(val settings: WaitingChange? = null, val total: Int = 0, val unknown: Boolean = false)

/** The kind the core gives a proposal that changes the organization's settings. */
const val SETTINGS_PROPOSAL = "org.settings"

/** Shapes the core's `proposals`, naming an author by the owner of the signing device in `org`. */
fun waitingChanges(proposals: List<ProposalView>, org: Organization): WaitingChanges = WaitingChanges(
    settings = proposals.filter { it.kind == SETTINGS_PROPOSAL }.maxByOrNull { it.created }?.let { proposal ->
        val owner = org.devices.firstOrNull { it.device == proposal.author }?.owner
        WaitingChange(owner ?: proposal.authorLabel.ifEmpty { shortId(proposal.author) }, proposal.created.millis())
    },
    total = proposals.size,
)

/**
 * A settings change as the admin reviews it before confirming: the
 * organization's settings and everything else as one request read them.
 */
data class SettingsReview(
    val current: OrgSettings,
    val change: SettingsChange,
    val notices: List<SettingsNotice>,
    val waiting: WaitingChanges,
    val signingAdmins: Int,
    val classicRecovery: Boolean,
) {
    private val after = current.with(change)

    /** Whether the change waits for a second admin; turning two admins on and turning it off both do. */
    val needsSecondAdmin: Boolean get() = current.twoAdmin || after.twoAdmin

    /** Whether nobody could co-sign the change at present. */
    val nobodyToCosign: Boolean get() = needsSecondAdmin && signingAdmins < 2

    /**
     * Whether recording the change makes waiting proposals lapse: a proposal
     * builds on the log's last entry, which a recorded change replaces.
     */
    val lapsesWaiting: Boolean get() = !needsSecondAdmin && waiting.total > 0

    /**
     * Whether the change can never take effect: the log refuses post-quantum
     * wrappings beside a classic recovery recipient. It checks the two
     * signatures first, so with two admins such a change would be accepted
     * as a proposal that nobody can co-sign.
     */
    val blocked: Boolean get() = after.pqWrappings && classicRecovery
}

/** What became of a reviewed change, worded, with how much it wants attention. */
data class SettingsOutcome(val text: String, val tone: Tone)

/**
 * Whether the age recipient `recipient` is a post-quantum key, by the rule
 * the core applies to a recovery recipient. The human-readable part of a
 * Bech32 string ends at its last `1`.
 */
fun postQuantumRecipient(recipient: String): Boolean {
    val end = recipient.lastIndexOf('1')
    return end >= 0 && POST_QUANTUM_PREFIXES.any { it.equals(recipient.take(end), ignoreCase = true) }
}

private val POST_QUANTUM_PREFIXES = listOf("age1pq", "age1tagpq")

/**
 * A policy in force on this phone: its [key] in the organization's log, its
 * label, and its value as text or a [Phrase]. [managed] is the value this
 * phone's managed configuration sets for it, if any. [stricter] marks a
 * value the organization's own setting would allow.
 */
data class PolicyRow(val key: String, val label: Int, val value: Any, val managed: Any? = null, val stricter: Boolean = false)

/** The policies in force on this phone; [outdated] names the oldest release allowed while this one is older, [unsupported] the keys it does not know. */
data class PoliciesInForce(val rows: List<PolicyRow>, val outdated: String? = null, val unsupported: List<String> = emptyList())

/**
 * The policies of `policy`, each beside what `managed` sets for it.
 * `offlineReads` is the organization's own setting, which the policy in
 * force may be stricter than; `null` while it is unknown.
 */
fun policiesOf(policy: PolicyView, managed: ManagedConfig, offlineReads: Boolean? = null): PoliciesInForce {
    val device = managed.policyEntries().associate { it.key to managedValue(it.key, it.value) }
    fun row(key: String, label: Int, value: Any, stricter: Boolean = false) = PolicyRow(key, label, value, device[key], stricter)
    val rows = listOf(
        row("unlock_max_seconds", R.string.policy_unlock, atMost(policy.unlockMaxSeconds?.toLong())),
        row("clipboard_allowed", R.string.policy_clipboard, allowed(policy.clipboardAllowed)),
        row("clipboard_clear_seconds", R.string.policy_clipboard_clear, atMost(policy.clipboardClearSeconds?.toLong())),
        row("export_allowed", R.string.policy_export, allowed(policy.exportAllowed)),
        row("file_stores_allowed", R.string.policy_file_stores, allowed(policy.fileStoresAllowed)),
        row("offline_reads", R.string.policy_offline_reads, allowed(policy.offlineReads), stricter = offlineReads == true && !policy.offlineReads),
        row("key_protection", R.string.policy_key_protection, protection(policy.keyProtection)),
        row("min_client_version", R.string.policy_min_version, policy.minClientVersion ?: Phrase(R.string.policy_any_release)),
    )
    return PoliciesInForce(rows, policy.minClientVersion.takeIf { policy.outdated }, policy.unsupported)
}

private fun managedValue(key: String, value: PolicyValue): Any = when (value) {
    is PolicyValue.Flag -> allowed(value.value)
    is PolicyValue.Number -> atMost(value.value)
    is PolicyValue.Text -> if (key == "key_protection") protection(value.value) else value.value
}

private fun allowed(value: Boolean) = Phrase(if (value) R.string.policy_allowed else R.string.policy_not_allowed)

private fun atMost(seconds: Long?) = if (seconds == null) Phrase(R.string.policy_no_limit) else Phrase(R.string.policy_at_most, listOf(seconds))

/** The words for a level of `key_protection`; a level this release does not word stays as the policy names it. */
private fun protection(level: String): Any = when (level) {
    "any" -> Phrase(R.string.key_protection_any)
    "verified" -> Phrase(R.string.key_protection_verified)
    "hardware" -> Phrase(R.string.key_protection_hardware)
    else -> level
}
