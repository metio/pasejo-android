// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * The audit trails of the organization and of the signed-in account, one
 * per tab: the verification of the whole trail, then its events as the
 * server returned them. No event is marked as verified, since the
 * verification fetches the trail by itself and a lying server could show
 * other events here.
 */
@Composable
fun AuditScreen(
    route: Route.Audit,
    onTab: (AuditTab) -> Unit,
    onVerify: () -> Unit,
    onMore: () -> Unit,
    onNewest: () -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val reading = route.chain.pages is AuditPages.Reading
    Page(
        title = stringResource(R.string.audit_title),
        onBack = onBack,
        scroll = false,
        actions = {
            IconButton(onClick = onRefresh, enabled = !reading, modifier = Modifier.testTag("audit-refresh")) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.organization_refresh))
            }
        },
    ) {
        PrimaryTabRow(selectedTabIndex = route.tab.ordinal) {
            AuditTab.entries.forEach { tab ->
                val (text, tag) = when (tab) {
                    AuditTab.ORGANIZATION -> R.string.organization_title to "audit-tab-org"
                    AuditTab.ACCOUNT -> R.string.audit_tab_account to "audit-tab-account"
                }
                Tab(
                    selected = tab == route.tab,
                    onClick = { onTab(tab) },
                    enabled = !reading,
                    text = { Text(stringResource(text)) },
                    modifier = Modifier.testTag(tag),
                )
            }
        }
        // Each trail starts at its top.
        key(route.tab) {
            LazyColumn(
                Modifier.fillMaxSize().testTag("audit-list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { chain(route.chain, onVerify, onMore, onNewest, onRetry) }
        }
    }
}

private fun LazyListScope.chain(chain: AuditChain, onVerify: () -> Unit, onMore: () -> Unit, onNewest: () -> Unit, onRetry: () -> Unit) {
    val pages = chain.pages
    if (pages is AuditPages.Unavailable) {
        chain.check.distrust?.let { item { Notice(worded(it.problem), Tone.ERROR, Icons.Filled.Warning) } }
        item {
            val text = when (pages.why) {
                AuditUnavailable.NOT_OFFERED -> R.string.audit_not_offered
                AuditUnavailable.NOT_PERMITTED -> R.string.audit_not_permitted
            }
            Notice(stringResource(text), icon = Icons.Filled.Info)
        }
        return
    }
    item { Verification(chain, onVerify) }
    val events = pages.events
    items(events?.periods.orEmpty()) { Period(it) }
    if (pages is AuditPages.Failed) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Notice(pages.problem, Tone.ERROR, Icons.Filled.Warning)
                OutlinedButton(onClick = onRetry, modifier = Modifier.testTag("audit-retry")) { Text(stringResource(R.string.action_retry)) }
            }
        }
    }
    if (chain.newest != null) {
        item {
            OutlinedButton(onClick = onNewest, enabled = pages !is AuditPages.Reading, modifier = Modifier.testTag("audit-newest")) {
                Text(stringResource(R.string.audit_newest))
            }
        }
    }
    if (events != null && events.rows.isNotEmpty()) {
        if (chain.check.distrust != null) {
            item {
                Text(
                    stringResource(R.string.audit_unverified),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("audit-unverified"),
                )
            }
        }
        // No keys: a server could repeat a sequence number, which a key must not.
        items(events.rows) { Event(it) }
    }
    when {
        pages is AuditPages.Reading -> item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text(stringResource(R.string.audit_reading), style = MaterialTheme.typography.bodyLarge)
            }
        }
        events == null -> {}
        events.next != null -> item {
            OutlinedButton(onClick = onMore, modifier = Modifier.testTag("audit-more")) { Text(stringResource(R.string.audit_more)) }
        }
        events.rows.isEmpty() -> item {
            Text(stringResource(R.string.audit_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What the last verification said about the whole trail, and the button that runs one. */
@Composable
private fun Verification(chain: AuditChain, onVerify: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    val check = chain.check
    // A failure stays in front until a later verification takes it back.
    check.distrust?.let { Notice(worded(it.problem), Tone.ERROR, Icons.Filled.Warning) }
    if (check is AuditCheck.Interrupted) Notice(worded(check.problem), Tone.ERROR, Icons.Filled.Warning)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (check) {
                is AuditCheck.Running -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("audit-progress"))
                    Text(stringResource(R.string.audit_running))
                }
                is AuditCheck.Verified -> Summary(check.summary)
                AuditCheck.NotRun, is AuditCheck.Interrupted, is AuditCheck.Untrusted -> Text(stringResource(R.string.audit_not_run))
            }
            Button(onClick = onVerify, enabled = chain.verifiable, modifier = Modifier.testTag("audit-verify")) {
                Text(stringResource(R.string.audit_verify))
            }
        }
    }
}

@Composable
private fun Summary(summary: AuditSummary) {
    val (events, checkpoints) = summary.events.toString() to summary.checkpoints.toString()
    val cosignatures = summary.cosignatures?.toString()
    Text(
        if (cosignatures == null) {
            stringResource(R.string.audit_verified, events, checkpoints)
        } else {
            stringResource(R.string.audit_verified_cosigned, events, checkpoints, cosignatures)
        },
        modifier = Modifier.testTag("audit-verified"),
    )
    val (tree, anchored) = summary.tree to summary.anchoredSeq
    Text(
        if (tree != null && anchored != null) {
            stringResource(R.string.audit_anchored, anchored.toString(), tree.toString())
        } else {
            stringResource(R.string.audit_not_anchored)
        },
    )
}

@Composable
private fun Period(period: OfflinePeriod) = Notice(
    if (period.until == null) {
        stringResource(R.string.audit_offline_open, dateTime(period.from))
    } else {
        stringResource(R.string.audit_offline_closed, dateTime(period.from), dateTime(period.until))
    },
    Tone.WARNING,
    Icons.Filled.Warning,
)

@Composable
private fun Event(row: AuditRow) = Card(Modifier.fillMaxWidth()) {
    val denied = row.outcome == AuditOutcome.Denied
    val outcome = when (val outcome = row.outcome) {
        AuditOutcome.Ok -> stringResource(R.string.audit_allowed)
        AuditOutcome.Denied -> stringResource(R.string.audit_denied)
        is AuditOutcome.Other -> outcome.text
    }
    ListItem(
        headlineContent = { Text(row.action, fontFamily = FontFamily.Monospace) },
        overlineContent = { Text("#${row.seq} · ${dateTime(row.time)}") },
        supportingContent = {
            Column {
                Text(
                    outcome,
                    color = if (denied) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = if (denied) Modifier.testTag("audit-denied") else Modifier,
                )
                val actor = row.actor ?: stringResource(R.string.audit_server)
                Text(if (row.device == null) actor else stringResource(R.string.audit_actor_device, actor, row.device))
                if (row.store != null) Text(stringResource(R.string.audit_store, row.store))
                if (!row.detail.isNullOrEmpty()) Text(row.detail)
            }
        },
        modifier = Modifier.testTag("audit-event-${row.seq}"),
    )
}
