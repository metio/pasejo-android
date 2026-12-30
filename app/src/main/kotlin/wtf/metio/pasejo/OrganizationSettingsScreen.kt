// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import wtf.metio.pasejo.core.DeviceApproval
import wtf.metio.pasejo.core.OrgSettings
import wtf.metio.pasejo.core.SettingsNotice

/**
 * The organization's settings, which an admin changes and everybody else
 * reads, and the policies in force on this phone. A change leaves the
 * phone only after its review; see [SettingsReviewScreen].
 */
@Composable
fun OrganizationSettingsScreen(
    route: Route.OrganizationSettings,
    onEdit: (SettingsDraft) -> Unit,
    onReview: () -> Unit,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
) = Page(
    title = stringResource(R.string.settings_title),
    onBack = onBack,
    actions = { RefreshAction(route.loading, onRefresh) },
) {
    val org = route.org
    route.outcome?.let { Notice(it.text, it.tone, Icons.Filled.Warning.takeIf { _ -> it.tone != Tone.INFO }) }
    LoadState(org != null, route.loading, route.problem, onRefresh)
    if (org != null) {
        route.waiting?.let { Waiting(it) }
        SectionTitle(stringResource(R.string.settings_section))
        if (org.admin) {
            Controls(org.settings, route.draft, enabled = !route.loading, onEdit)
            Button(
                onClick = onReview,
                enabled = !route.loading && !route.draft.changeFrom(org.settings).empty,
                modifier = Modifier.fillMaxWidth().testTag("settings-review"),
            ) { Text(stringResource(R.string.settings_review)) }
        } else {
            Note(stringResource(R.string.settings_admins_only))
            Values(org.settings)
        }
    }
    route.policies?.let { Policies(it) }
}

/** The settings change that waits for a second admin, or that the server did not say whether one does. */
@Composable
private fun Waiting(waiting: WaitingChanges) {
    val change = waiting.settings
    when {
        waiting.unknown -> Notice(stringResource(R.string.settings_waiting_unknown), Tone.WARNING, Icons.Filled.Warning)
        change != null -> Notice(stringResource(R.string.settings_waiting, change.author, dateTime(change.created)), Tone.WARNING, Icons.Filled.Warning)
    }
}

/** The settings with the values of `draft` over those the organization has. */
@Composable
private fun Controls(current: OrgSettings, draft: SettingsDraft, enabled: Boolean, onEdit: (SettingsDraft) -> Unit) {
    val shown = current.with(draft.changeFrom(current))
    Card(Modifier.fillMaxWidth()) {
        ListItem(headlineContent = { Text(stringResource(R.string.setting_device_approval)) })
        Column(Modifier.selectableGroup()) {
            DeviceApproval.entries.forEach { approval ->
                ListItem(
                    headlineContent = { Text(stringResource(approvalText(approval))) },
                    supportingContent = { Text(stringResource(approvalNote(approval))) },
                    leadingContent = { RadioButton(selected = shown.deviceApproval == approval, onClick = null, enabled = enabled) },
                    modifier = Modifier
                        .selectable(shown.deviceApproval == approval, enabled = enabled, role = Role.RadioButton) { onEdit(draft.copy(deviceApproval = approval)) }
                        .testTag("setting-approval-${approval.name.lowercase()}"),
                )
            }
        }
        HorizontalDivider()
        Toggle("two-admin", R.string.setting_two_admin, R.string.setting_two_admin_note, shown.twoAdmin, enabled) { onEdit(draft.copy(twoAdmin = it)) }
        HorizontalDivider()
        Toggle("auto-join", R.string.setting_auto_join, R.string.setting_auto_join_note, shown.autoJoin, enabled) { onEdit(draft.copy(autoJoin = it)) }
        HorizontalDivider()
        Toggle("offline-reads", R.string.setting_offline_reads, R.string.setting_offline_reads_note, shown.offlineReads, enabled) { onEdit(draft.copy(offlineReads = it)) }
        HorizontalDivider()
        Toggle("pq-wrappings", R.string.setting_pq_wrappings, R.string.setting_pq_wrappings_note, shown.pqWrappings, enabled) { onEdit(draft.copy(pqWrappings = it)) }
    }
}

@Composable
private fun Toggle(tag: String, label: Int, note: Int, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = ListItem(
    headlineContent = { Text(stringResource(label)) },
    supportingContent = { Text(stringResource(note)) },
    trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
    modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).testTag("setting-$tag"),
)

/** The settings as text, for somebody who cannot change them. */
@Composable
private fun Values(settings: OrgSettings) = Card(Modifier.fillMaxWidth()) {
    Value("device-approval", R.string.setting_device_approval, approvalText(settings.deviceApproval), approvalNote(settings.deviceApproval))
    HorizontalDivider()
    Value("two-admin", R.string.setting_two_admin, onOff(settings.twoAdmin), R.string.setting_two_admin_note)
    HorizontalDivider()
    Value("auto-join", R.string.setting_auto_join, onOff(settings.autoJoin), R.string.setting_auto_join_note)
    HorizontalDivider()
    Value("offline-reads", R.string.setting_offline_reads, onOff(settings.offlineReads), R.string.setting_offline_reads_note)
    HorizontalDivider()
    Value("pq-wrappings", R.string.setting_pq_wrappings, onOff(settings.pqWrappings), R.string.setting_pq_wrappings_note)
}

@Composable
private fun Value(tag: String, label: Int, value: Int, note: Int) = ListItem(
    overlineContent = { Text(stringResource(label)) },
    headlineContent = { Text(stringResource(value)) },
    supportingContent = { Text(stringResource(note)) },
    modifier = Modifier.testTag("setting-value-$tag"),
)

/** The policies in force on this phone, merged from every layer that sets one. */
@Composable
private fun Policies(policies: PoliciesInForce) {
    SectionTitle(stringResource(R.string.policies_section))
    Note(stringResource(R.string.policies_note))
    policies.outdated?.let { Notice(stringResource(R.string.policy_outdated, it), Tone.WARNING, Icons.Filled.Warning) }
    policies.unsupported.forEach { Notice(stringResource(R.string.policy_unsupported, it), Tone.WARNING, Icons.Filled.Warning) }
    Card(Modifier.fillMaxWidth()) {
        policies.rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider()
            ListItem(
                overlineContent = { Text(stringResource(row.label)) },
                headlineContent = { Text(worded(row.value)) },
                supportingContent = if (row.managed == null && !row.stricter) {
                    null
                } else {
                    {
                        Column {
                            if (row.stricter) Text(stringResource(R.string.policy_stricter))
                            row.managed?.let { Text(stringResource(R.string.policy_managed, worded(it))) }
                        }
                    }
                },
                modifier = Modifier.testTag("policy-${row.key}"),
            )
        }
    }
}

/**
 * A settings change before it is made: each old and new value and what the
 * change loosens or needs. While it is sent nothing can be changed.
 */
@Composable
fun SettingsReviewScreen(review: SettingsReview, sending: Boolean, onConfirm: () -> Unit, onBack: () -> Unit) = Page(
    title = stringResource(R.string.settings_review_title),
    onBack = onBack,
) {
    val old = review.current
    val change = review.change
    val rows = listOfNotNull(
        change.deviceApproval?.let { Triple(R.string.setting_device_approval, approvalText(old.deviceApproval), approvalText(it)) },
        change.twoAdmin?.let { Triple(R.string.setting_two_admin, onOff(old.twoAdmin), onOff(it)) },
        change.autoJoin?.let { Triple(R.string.setting_auto_join, onOff(old.autoJoin), onOff(it)) },
        change.offlineReads?.let { Triple(R.string.setting_offline_reads, onOff(old.offlineReads), onOff(it)) },
        change.pqWrappings?.let { Triple(R.string.setting_pq_wrappings, onOff(old.pqWrappings), onOff(it)) },
    )
    Card(Modifier.fillMaxWidth()) {
        rows.forEachIndexed { index, (label, from, to) ->
            if (index > 0) HorizontalDivider()
            ListItem(
                overlineContent = { Text(stringResource(label)) },
                headlineContent = { Text(stringResource(R.string.settings_from_to, stringResource(from), stringResource(to))) },
            )
        }
    }
    if (review.blocked) Notice(stringResource(R.string.settings_classic_recovery), Tone.ERROR, Icons.Filled.Warning)
    review.notices.forEach { Notice(noticeText(it), Tone.WARNING, Icons.Filled.Warning) }
    if (review.needsSecondAdmin) Notice(stringResource(R.string.settings_needs_second_admin))
    if (review.nobodyToCosign) Notice(stringResource(R.string.settings_nobody_to_cosign), Tone.WARNING, Icons.Filled.Warning)
    if (review.waiting.unknown) Notice(stringResource(R.string.settings_waiting_unknown), Tone.WARNING, Icons.Filled.Warning)
    if (review.waiting.settings != null) Notice(stringResource(R.string.settings_one_takes_effect), Tone.WARNING, Icons.Filled.Warning)
    if (review.lapsesWaiting) Notice(stringResource(R.string.settings_lapses_waiting), Tone.WARNING, Icons.Filled.Warning)
    if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    Button(
        onClick = onConfirm,
        enabled = !sending && !review.blocked,
        modifier = Modifier.fillMaxWidth().testTag("settings-confirm"),
    ) { Text(stringResource(R.string.settings_confirm)) }
}

@Composable
private fun noticeText(notice: SettingsNotice): String = when (notice) {
    SettingsNotice.AutomaticApproval -> stringResource(R.string.settings_warn_automatic)
    SettingsNotice.OfflineReads -> stringResource(R.string.settings_warn_offline)
    is SettingsNotice.ClassicDevices -> stringResource(R.string.settings_warn_classic, notice.count.toLong())
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun onOff(value: Boolean) = if (value) R.string.settings_on else R.string.settings_off

private fun approvalText(approval: DeviceApproval) = when (approval) {
    DeviceApproval.MANUAL -> R.string.approval_manual
    DeviceApproval.AUTOMATIC -> R.string.approval_automatic
}

private fun approvalNote(approval: DeviceApproval) = when (approval) {
    DeviceApproval.MANUAL -> R.string.approval_manual_note
    DeviceApproval.AUTOMATIC -> R.string.approval_automatic_note
}

/** `value` as text, a [Phrase] with its arguments worded first. */
@Composable
private fun worded(value: Any): String =
    if (value is Phrase) stringResource(value.text, *value.args.map { if (it is Phrase) worded(it) else it }.toTypedArray()) else value.toString()
