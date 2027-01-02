// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import wtf.metio.pasejo.core.InvitationState

/** What a section of the administration calls back. */
class AdminCalls(
    val onRefresh: () -> Unit = {},
    val onAsk: (AdminAction) -> Unit = {},
    val onConfirm: () -> Unit = {},
    val onDismiss: () -> Unit = {},
    val onDismissLost: () -> Unit = {},
    val onBack: () -> Unit = {},
)

@Composable
fun InvitationsScreen(route: Route.Invitations, calls: AdminCalls) = SectionPage(
    title = R.string.admin_invitations,
    content = route.rows != null,
    loading = route.loading,
    problem = route.problem,
    message = route.message,
    lost = route.lost,
    confirm = route.confirm,
    calls = calls,
) {
    Text(stringResource(R.string.invitations_intro), style = MaterialTheme.typography.bodyMedium)
    CreateButton(R.string.invitation_create, route.loading) { calls.onAsk(AdminAction.CreateInvitation) }
    AdminRows(route.rows, R.string.invitations_none) { row ->
        ListItem(
            modifier = Modifier.testTag("invitation-${row.id}"),
            overlineContent = { Text(stringResource(stateText(row.state))) },
            headlineContent = { Text(shortId(row.id)) },
            supportingContent = {
                Column {
                    Text(stringResource(R.string.invitation_created_by, row.createdBy))
                    row.usedBy?.let { Text(stringResource(R.string.invitation_used_by, it)) }
                    if (row.state == InvitationState.OPEN) Text(stringResource(R.string.invitation_expires, dateTime(row.expires)))
                }
            },
            trailingContent = if (row.state == InvitationState.OPEN) {
                { RevokeButton(R.string.invitation_revoke, "invitation-revoke-${row.id}", route.loading) { calls.onAsk(AdminAction.RevokeInvitation(row.id)) } }
            } else {
                null
            },
        )
    }
}

private fun stateText(state: InvitationState): Int = when (state) {
    InvitationState.OPEN -> R.string.invitation_state_open
    InvitationState.USED -> R.string.invitation_state_used
    InvitationState.REVOKED -> R.string.invitation_state_revoked
    InvitationState.EXPIRED -> R.string.invitation_state_expired
}

@Composable
fun ScimTokensScreen(route: Route.ScimTokens, calls: AdminCalls) = SectionPage(
    title = R.string.admin_scim,
    content = route.rows != null,
    loading = route.loading,
    problem = route.problem,
    message = route.message,
    lost = route.lost,
    confirm = route.confirm,
    calls = calls,
) {
    Text(stringResource(R.string.scim_intro), style = MaterialTheme.typography.bodyMedium)
    CreateButton(R.string.scim_create, route.loading) { calls.onAsk(AdminAction.CreateScimToken) }
    AdminRows(route.rows, R.string.scim_none) { row ->
        ListItem(
            modifier = Modifier.testTag("scim-${row.tokenId}"),
            headlineContent = { Text(shortId(row.tokenId)) },
            supportingContent = { Text(stringResource(R.string.scim_created, dateTime(row.created.millis()))) },
            trailingContent = {
                RevokeButton(R.string.scim_revoke, "scim-revoke-${row.tokenId}", route.loading) { calls.onAsk(AdminAction.RevokeScimToken(row.tokenId)) }
            },
        )
    }
}

@Composable
fun WebhookScreen(route: Route.Webhook, calls: AdminCalls) = SectionPage(
    title = R.string.admin_webhook,
    content = route.content != null,
    loading = route.loading,
    problem = route.problem,
    message = route.message,
    lost = route.lost,
    confirm = route.confirm,
    calls = calls,
) {
    val content = route.content ?: return@SectionPage
    val webhook = content.webhook
    if (webhook == null) {
        Text(stringResource(R.string.webhook_none), style = MaterialTheme.typography.bodyMedium)
    } else {
        Column {
            Text(stringResource(R.string.webhook_created, dateTime(webhook.created.millis())), style = MaterialTheme.typography.bodyMedium)
            if (webhook.rotated > webhook.created) {
                Text(stringResource(R.string.webhook_rotated, dateTime(webhook.rotated.millis())), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    var url by rememberSaveable(webhook?.url) { mutableStateOf(webhook?.url.orEmpty()) }
    OutlinedTextField(
        value = url,
        onValueChange = { url = it },
        label = { Text(stringResource(R.string.webhook_url)) },
        singleLine = true,
        enabled = !route.loading,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth().testTag("webhook-url"),
    )
    Button(
        onClick = { calls.onAsk(AdminAction.SetWebhook(url)) },
        enabled = !route.loading && url.isNotBlank() && url.trim() != webhook?.url,
        modifier = Modifier.fillMaxWidth().testTag("webhook-set"),
    ) { Text(stringResource(R.string.webhook_set)) }
    if (webhook == null) return@SectionPage
    OutlinedButton(
        onClick = { calls.onAsk(AdminAction.RotateWebhook) },
        enabled = !route.loading,
        modifier = Modifier.fillMaxWidth().testTag("webhook-rotate"),
    ) { Text(stringResource(R.string.webhook_rotate)) }
    OutlinedButton(
        onClick = { calls.onAsk(AdminAction.RemoveWebhook) },
        enabled = !route.loading,
        modifier = Modifier.fillMaxWidth().testTag("webhook-remove"),
    ) { Text(stringResource(R.string.webhook_remove)) }
}

/** The frame the sections share: what was lost and what the last action did above the content, and the question of a pending one over it. */
@Composable
private fun SectionPage(
    title: Int,
    content: Boolean,
    loading: Boolean,
    problem: String?,
    message: AdminMessage?,
    lost: LostSecret?,
    confirm: AdminAction?,
    calls: AdminCalls,
    body: @Composable () -> Unit,
) = Page(
    title = stringResource(title),
    onBack = calls.onBack,
    actions = {
        TextButton(onClick = calls.onRefresh, enabled = !loading, modifier = Modifier.testTag("admin-refresh")) {
            Text(stringResource(R.string.organization_refresh))
        }
    },
) {
    if (lost != null) LostNotice(lost, loading, calls.onDismissLost)
    if (message != null) Notice(message.text, message.tone)
    LoadState(content, loading, problem, calls.onRefresh)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { body() }
    if (confirm != null) ConfirmDialog(confirm, calls.onConfirm, calls.onDismiss)
}

@Composable
private fun LostNotice(lost: LostSecret, loading: Boolean, onDismiss: () -> Unit) = Column(Modifier.fillMaxWidth().testTag("admin-lost")) {
    val text = when (lost.kind) {
        SecretKind.INVITATION -> stringResource(R.string.lost_invitation, shortId(lost.id))
        SecretKind.SCIM_TOKEN -> stringResource(R.string.lost_scim, shortId(lost.id))
        SecretKind.WEBHOOK_SECRET -> stringResource(R.string.lost_webhook)
    }
    Notice(text, Tone.WARNING, Icons.Filled.Warning)
    TextButton(onClick = onDismiss, enabled = !loading, modifier = Modifier.testTag("admin-lost-ok")) { Text(stringResource(android.R.string.ok)) }
}

@Composable
private fun CreateButton(text: Int, loading: Boolean, onClick: () -> Unit) =
    Button(onClick = onClick, enabled = !loading, modifier = Modifier.fillMaxWidth().testTag("admin-create")) { Text(stringResource(text)) }

@Composable
private fun RevokeButton(text: Int, tag: String, loading: Boolean, onClick: () -> Unit) =
    TextButton(onClick = onClick, enabled = !loading, modifier = Modifier.testTag(tag)) { Text(stringResource(text)) }

/** `rows` in one card, the text `empty` without any, and nothing before the first load. */
@Composable
private fun <T> AdminRows(rows: List<T>?, empty: Int, row: @Composable (T) -> Unit) {
    if (rows == null) return
    if (rows.isEmpty()) {
        Text(stringResource(empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Card(Modifier.fillMaxWidth()) {
        rows.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider()
            row(item)
        }
    }
}

/** The question before an action that takes something away; the others are sent without one. */
@Composable
private fun ConfirmDialog(action: AdminAction, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val (question, button) = when (action) {
        is AdminAction.RevokeInvitation -> R.string.invitation_revoke_confirm to R.string.invitation_revoke
        is AdminAction.RevokeScimToken -> R.string.scim_revoke_confirm to R.string.scim_revoke
        AdminAction.RotateWebhook -> R.string.webhook_rotate_confirm to R.string.webhook_rotate
        AdminAction.RemoveWebhook -> R.string.webhook_remove_confirm to R.string.webhook_remove
        AdminAction.CreateInvitation, AdminAction.CreateScimToken, is AdminAction.SetWebhook -> return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(question)) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("confirm-ok")) { Text(stringResource(button)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** A token or secret that is shown once; only the person's word that it is kept leaves the screen. */
@Composable
fun RevealedScreen(route: Route.Revealed, onCopy: () -> Unit, onShare: () -> Unit, onKept: () -> Unit, onBack: () -> Unit) = Page(
    title = stringResource(
        when (route.kind) {
            SecretKind.INVITATION -> R.string.admin_invitations
            SecretKind.SCIM_TOKEN -> R.string.admin_scim
            SecretKind.WEBHOOK_SECRET -> R.string.admin_webhook
        },
    ),
    onBack = onBack,
) {
    val intro = when (route.kind) {
        SecretKind.INVITATION -> stringResource(R.string.revealed_invitation_intro, route.expires?.let(::dateTime).orEmpty())
        SecretKind.SCIM_TOKEN -> stringResource(R.string.revealed_scim_intro)
        SecretKind.WEBHOOK_SECRET -> stringResource(R.string.revealed_webhook_intro)
    }
    Text(intro, style = MaterialTheme.typography.bodyMedium)
    NoCopy(forbidden = !route.copyAllowed) {
        SelectionContainer { Grouped(route.value, Modifier.testTag("revealed-value")) }
    }
    if (route.copyAllowed) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCopy, modifier = Modifier.testTag("revealed-copy")) { Text(stringResource(R.string.action_copy)) }
            if (route.share != null) {
                OutlinedButton(onClick = onShare, modifier = Modifier.testTag("revealed-share")) { Text(stringResource(R.string.action_share)) }
            }
        }
    } else {
        Text(stringResource(R.string.revealed_no_copy), modifier = Modifier.testTag("revealed-no-copy"), style = MaterialTheme.typography.bodyMedium)
    }
    Button(onClick = onKept, modifier = Modifier.fillMaxWidth().testTag("revealed-kept")) { Text(stringResource(R.string.revealed_kept)) }
}
