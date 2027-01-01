// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.StoreRoleKind

/**
 * The organization of the server device: its members, active devices, the
 * waiting devices the server lists to this phone, trusted SPIFFE domains,
 * machine identities, teams and stores with their grants, all read-only,
 * and the way to its settings. [org] is what
 * the last load left, shown beside a [problem] of a later one; Refresh
 * reads it again.
 */
@Composable
fun OrganizationScreen(
    org: Organization?,
    loading: Boolean,
    problem: String?,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
    onBack: () -> Unit,
) = Page(
    title = org?.name?.ifEmpty { null } ?: stringResource(R.string.organization_title),
    onBack = onBack,
    actions = { RefreshAction(loading, onRefresh) },
) {
    LoadState(org != null, loading, problem, onRefresh)
    if (org != null) {
        Card(onClick = onSettings, enabled = !loading, modifier = Modifier.fillMaxWidth().testTag("organization-settings")) {
            ListItem(
                headlineContent = { Text(stringResource(R.string.settings_title)) },
                supportingContent = { Text(stringResource(R.string.settings_entry_note)) },
            )
        }
        Sections(org)
    }
}

/** The top bar's button that reads the organization again. */
@Composable
fun RefreshAction(loading: Boolean, onRefresh: () -> Unit) = IconButton(onClick = onRefresh, enabled = !loading, modifier = Modifier.testTag("organization-refresh")) {
    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.organization_refresh))
}

/** What a load of the organization is doing: a spinner before the first content, and why the last load failed with a way to try again. */
@Composable
fun LoadState(content: Boolean, loading: Boolean, problem: String?, onRetry: () -> Unit) {
    if (loading && !content) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator()
            Text(stringResource(R.string.organization_reading), style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (problem != null) {
        Notice(problem, Tone.ERROR, Icons.Filled.Warning)
        OutlinedButton(onClick = onRetry, enabled = !loading, modifier = Modifier.testTag("organization-retry")) {
            Text(stringResource(R.string.action_retry))
        }
    }
}

@Composable
private fun Sections(org: Organization) {
    Section(stringResource(R.string.organization_members), org.members.size)
    Rows(org.members, empty = null) { member ->
        ListItem(
            headlineContent = { Text(member.name) },
            overlineContent = { Text(memberRole(member.role)) },
            supportingContent = {
                Column {
                    if (member.email.isNotEmpty() && member.email != member.name) Text(member.email)
                    if (member.devices.isNotEmpty()) Text(stringResource(R.string.organization_member_devices, member.devices.joinToString(", ")))
                    if (member.teams.isNotEmpty()) Text(stringResource(R.string.organization_member_teams, member.teams.joinToString(", ")))
                    member.spiffeId?.let {
                        Text(
                            stringResource(R.string.organization_spiffe_id, it),
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.testTag("org-member-spiffe-${member.user}"),
                        )
                    }
                    Marks(you = member.you, machine = member.machine)
                }
            },
            leadingContent = { Monogram(member.name) },
            modifier = Modifier.testTag("org-member-${member.user}"),
        )
    }
    Section(stringResource(R.string.organization_devices), org.devices.size)
    Rows(org.devices, empty = null) { device ->
        ListItem(
            headlineContent = { Text(device.label) },
            overlineContent = { Text(device.owner) },
            supportingContent = {
                Column {
                    Text(device.fingerprint, fontFamily = FontFamily.Monospace)
                    val kind = stringResource(if (device.postQuantum) R.string.organization_post_quantum else R.string.organization_classic)
                    Text(if (device.paper) "$kind · ${stringResource(R.string.organization_paper)}" else kind)
                    Marks(thisPhone = device.thisPhone)
                }
            },
            modifier = Modifier.testTag("org-device-${device.device}"),
        )
    }
    // The server lists every waiting device only to admins and approvers,
    // and none when it could not be asked, so an empty list proves nothing.
    if (org.pending.isNotEmpty()) {
        Section(stringResource(R.string.organization_pending), org.pending.size)
        Text(
            stringResource(R.string.organization_pending_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Rows(org.pending, empty = null) { pending ->
            ListItem(
                headlineContent = { Text(pending.label) },
                overlineContent = { Text(pending.owner) },
                supportingContent = {
                    Column {
                        Text(pending.fingerprint, fontFamily = FontFamily.Monospace)
                        Text(stringResource(R.string.organization_requested, dateTime(pending.requested)))
                        Marks(thisPhone = pending.thisPhone)
                    }
                },
                modifier = Modifier.testTag("org-pending-${pending.device}"),
            )
        }
    }
    if (org.trustDomains.isNotEmpty()) {
        Section(stringResource(R.string.organization_trust_domains), org.trustDomains.size)
        Rows(org.trustDomains, empty = null) { domain ->
            ListItem(
                headlineContent = { Text(domain, fontFamily = FontFamily.Monospace) },
                modifier = Modifier.testTag("org-trust-domain-$domain"),
            )
        }
    }
    if (org.workloads.isNotEmpty()) {
        Section(stringResource(R.string.organization_workloads), org.workloads.size)
        Rows(org.workloads, empty = null) { Workload(it) }
    }
    Section(stringResource(R.string.organization_teams), org.teams.size)
    Rows(org.teams, empty = R.string.organization_no_teams) { team ->
        ListItem(
            headlineContent = { Text(team.name) },
            supportingContent = {
                Column {
                    Text(if (team.members.isEmpty()) stringResource(R.string.organization_team_empty) else team.members.joinToString(", "))
                    Marks(you = team.you)
                }
            },
            leadingContent = { Monogram(team.name) },
            modifier = Modifier.testTag("org-team-${team.team}"),
        )
    }
    Section(stringResource(R.string.organization_stores), org.stores.size)
    Rows(org.stores, empty = R.string.organization_no_stores) { store ->
        Column(Modifier.testTag("org-store-${store.store}")) {
            ListItem(
                headlineContent = { Text(store.label) },
                supportingContent = when {
                    !store.open -> ({ Text(stringResource(R.string.organization_store_unopened)) })
                    store.grants.isEmpty() -> ({ Text(stringResource(R.string.organization_store_no_grants)) })
                    else -> null
                },
                leadingContent = { Monogram(store.label) },
            )
            if (!store.open && store.grants.isEmpty()) {
                ListItem(headlineContent = { Text(stringResource(R.string.organization_store_no_grants)) })
            }
            store.grants.forEach { grant -> Grant(store.store, grant) }
        }
    }
}

/** A machine's record: its SPIFFE ID in full, its member and the devices the log lists for it. */
@Composable
private fun Workload(workload: OrgWorkload) = ListItem(
    headlineContent = {
        val id = workload.spiffeId
        if (id != null) Text(id, fontFamily = FontFamily.Monospace) else Text(stringResource(R.string.organization_no_spiffe_id))
    },
    overlineContent = { Text(workload.name) },
    supportingContent = {
        Column {
            Marks(machine = workload.machine)
            if (workload.devices.isNotEmpty()) Text(stringResource(R.string.organization_listed_devices), style = MaterialTheme.typography.labelMedium)
            workload.devices.forEach { device ->
                Text(device.digest, fontFamily = FontFamily.Monospace)
                val state = when (device.state) {
                    ListedDevice.ACTIVE -> null
                    ListedDevice.WAITING -> stringResource(R.string.organization_listed_waiting)
                    ListedDevice.NOT_ACTIVE -> stringResource(R.string.organization_listed_inactive)
                }
                Text(listOfNotNull(device.label, state).joinToString(" · "))
            }
        }
    },
    modifier = Modifier.testTag("org-workload-${workload.user}"),
)

@Composable
private fun Grant(store: String, grant: OrgGrant) = ListItem(
    headlineContent = { Text(if (grant.team) stringResource(R.string.organization_grant_team, grant.holder) else grant.holder) },
    supportingContent = {
        Column {
            Text(storeRole(grant.role))
            val expires = grant.expires
            when {
                expires == null -> {}
                grant.expired -> Text(
                    stringResource(R.string.organization_grant_expired, dateTime(expires)),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("org-expired"),
                )
                else -> Text(stringResource(R.string.organization_grant_until, dateTime(expires)))
            }
            Marks(you = grant.you)
        }
    },
    modifier = Modifier.testTag("org-grant-$store-${grant.id}"),
)

/** A section's heading with how many rows it holds. */
@Composable
private fun Section(title: String, count: Int) = SectionTitle(stringResource(R.string.organization_count, title, count))

/** `items` in one card, or the text `empty` without any. */
@Composable
private fun <T> Rows(items: List<T>, empty: Int?, row: @Composable (T) -> Unit) {
    if (items.isEmpty()) {
        if (empty != null) {
            Text(stringResource(empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Card(Modifier.fillMaxWidth()) {
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider()
            row(item)
        }
    }
}

/** The marks of a row that concerns this phone or its user, or a machine user. */
@Composable
private fun Marks(you: Boolean = false, thisPhone: Boolean = false, machine: Boolean = false) {
    if (machine) Text(stringResource(R.string.organization_machine), style = MaterialTheme.typography.labelMedium)
    if (you) {
        Text(
            stringResource(R.string.organization_you),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("org-you"),
        )
    }
    if (thisPhone) {
        Text(
            stringResource(R.string.organization_this_phone),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("org-this-phone"),
        )
    }
}

@Composable
private fun memberRole(role: OrgRole) = stringResource(
    when (role) {
        OrgRole.ADMIN -> R.string.organization_role_admin
        OrgRole.APPROVER -> R.string.organization_role_approver
        OrgRole.AUDITOR -> R.string.organization_role_auditor
        OrgRole.MEMBER -> R.string.organization_role_member
    },
)

@Composable
private fun storeRole(role: StoreRoleKind) = stringResource(
    when (role) {
        StoreRoleKind.READER -> R.string.organization_store_reader
        StoreRoleKind.WRITER -> R.string.organization_store_writer
        StoreRoleKind.ADMIN -> R.string.organization_store_admin
    },
)
