// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/** A moment as the person's locale writes a date and time. */
fun dateTime(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

/**
 * Adding a store from a git repository: the form, then the deploy key to
 * add to the repository, then the host key to compare. Each problem shows
 * next to what it concerns.
 */
@Composable
fun AddRepositoryScreen(
    route: Route.AddRepository,
    onSubmit: (label: String, url: String, branch: String, path: String) -> Unit,
    onEdit: () -> Unit,
    onConnect: () -> Unit,
    onConfirm: () -> Unit,
    onReject: () -> Unit,
    onCancel: () -> Unit,
    onCopy: (String) -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.repository_title), onBack = onBack) {
    var cancelling by remember { mutableStateOf(false) }
    val problem = route.problem
    when (route.step) {
        RepositoryStep.FORM -> RepositoryForm(route, onSubmit)
        RepositoryStep.DEPLOY_KEY -> {
            if (problem != null && problem.concern != Concern.DEPLOY_KEY) Notice(problem.text, Tone.ERROR, Icons.Filled.Warning)
            Text(stringResource(R.string.repository_add_deploy_key), style = MaterialTheme.typography.bodyLarge)
            KeyCard(
                purpose = stringResource(R.string.repository_key_purpose, route.label),
                publicKey = route.publicKey.orEmpty(),
                fingerprint = route.keyFingerprint.orEmpty(),
                onCopy = onCopy,
            )
            if (problem?.concern == Concern.DEPLOY_KEY) Notice(problem.text, Tone.ERROR, Icons.Filled.Warning)
            RepositorySummary(route.url, route.branch, route.path, onEdit)
            Button(onClick = onConnect, modifier = Modifier.fillMaxWidth().testTag("repository-connect")) {
                Text(stringResource(R.string.action_connect_repository))
            }
        }
        RepositoryStep.HOST_KEY -> {
            Text(stringResource(R.string.repository_compare_host_key), style = MaterialTheme.typography.bodyLarge)
            Text(hostOf(route.url), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SelectionContainer {
                Text(
                    route.hostFingerprint.orEmpty(),
                    Modifier.testTag("host-fingerprint"),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = FontFamily.Monospace,
                )
            }
            if (problem != null) Notice(problem.text, Tone.ERROR, Icons.Filled.Warning)
            Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth().testTag("host-key-match")) {
                Text(stringResource(R.string.action_keys_match))
            }
            OutlinedButton(onClick = onReject, modifier = Modifier.fillMaxWidth().testTag("host-key-differ")) {
                Text(stringResource(R.string.action_keys_differ))
            }
        }
    }
    if (route.publicKey != null) {
        TextButton(
            onClick = { cancelling = true },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth().testTag("repository-cancel"),
        ) { Text(stringResource(R.string.action_start_over)) }
    }
    if (cancelling) {
        ConfirmDialog(
            title = stringResource(R.string.repository_start_over_title),
            text = stringResource(R.string.repository_start_over_message),
            confirm = stringResource(R.string.action_start_over),
            onConfirm = {
                cancelling = false
                onCancel()
            },
            onDismiss = { cancelling = false },
        )
    }
}

/** The repository's host as the URL names it, for the screen that compares its key. */
fun hostOf(url: String): String {
    val rest = url.trim().removePrefix("ssh://")
    val authority = if (url.trim().startsWith("ssh://")) rest.substringBefore('/') else rest.substringBefore(':')
    return authority.substringAfter('@').substringBefore(':').removePrefix("[").substringBefore(']')
}

@Composable
private fun RepositoryForm(route: Route.AddRepository, onSubmit: (String, String, String, String) -> Unit) {
    var label by rememberSaveable(route.label) { mutableStateOf(route.label) }
    var url by rememberSaveable(route.url) { mutableStateOf(route.url) }
    var branch by rememberSaveable(route.branch) { mutableStateOf(route.branch) }
    var path by rememberSaveable(route.path) { mutableStateOf(route.path) }
    val problem = route.problem
    Text(stringResource(R.string.repository_explanation), style = MaterialTheme.typography.bodyMedium)
    if (problem != null && problem.concern !in setOf(Concern.URL, Concern.BRANCH, Concern.PATH)) {
        Notice(problem.text, Tone.ERROR, Icons.Filled.Warning)
    }
    RepositoryField("repository-label", R.string.create_file_label, label, null, null) { label = it }
    RepositoryField(
        "repository-url",
        R.string.repository_url,
        url,
        stringResource(R.string.repository_url_hint),
        problem?.text?.takeIf { problem.concern == Concern.URL },
        KeyboardType.Uri,
    ) { url = it }
    RepositoryField("repository-branch", R.string.repository_branch, branch, null, problem?.text?.takeIf { problem.concern == Concern.BRANCH }) {
        branch = it
    }
    RepositoryField(
        "repository-path",
        R.string.repository_path,
        path,
        stringResource(R.string.repository_path_hint),
        problem?.text?.takeIf { problem.concern == Concern.PATH },
    ) { path = it }
    Button(
        onClick = { onSubmit(label, url, branch, path) },
        enabled = listOf(label, url, branch, path).all { it.isNotBlank() },
        modifier = Modifier.fillMaxWidth().testTag("repository-submit"),
    ) { Text(stringResource(R.string.action_continue)) }
}

@Composable
private fun RepositoryField(
    tag: String,
    label: Int,
    value: String,
    hint: String?,
    error: String?,
    keyboard: KeyboardType = KeyboardType.Ascii,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(stringResource(label)) },
    singleLine = true,
    isError = error != null,
    supportingText = (error ?: hint)?.let { text -> { Text(text) } },
    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
    modifier = Modifier.fillMaxWidth().testTag(tag),
)

/** Where the store lives, with the way back to the form. */
@Composable
private fun RepositorySummary(url: String, branch: String, path: String, onEdit: (() -> Unit)?) = Column(
    verticalArrangement = Arrangement.spacedBy(4.dp),
) {
    Detail(R.string.repository_url, url, "summary-url")
    Detail(R.string.repository_branch, branch, "summary-branch")
    Detail(R.string.repository_path, path, "summary-path")
    if (onEdit != null) {
        TextButton(onClick = onEdit, modifier = Modifier.testTag("repository-edit")) { Text(stringResource(R.string.action_edit)) }
    }
}

/** One labelled value, quiet. */
@Composable
private fun Detail(label: Int, value: String, tag: String) = Column {
    Text(stringResource(label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, Modifier.testTag(tag), style = MaterialTheme.typography.bodyMedium)
}

/**
 * The Sync section of a store in a git repository: where it lives, when
 * it last reached the repository and whether a save waits, the deploy
 * key, and the pinned host key. A host that presented another key stops
 * the sync until the person confirms the new key.
 */
@Composable
fun SyncScreen(
    route: Route.Sync,
    onSyncNow: () -> Unit,
    onTrust: (String) -> Unit,
    onCopy: (String) -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.sync_title, route.label), onBack = onBack) {
    // The key and fingerprint shown when the person tapped Trust, so the
    // dialog and the trust stay with what they compared even if a redraw
    // shows another key meanwhile.
    var trusting by remember { mutableStateOf<Pair<String, String>?>(null) }
    val sync = route.sync
    val presented = sync.presentedFingerprint
    val presentedKey = sync.presentedKey
    if (presented != null && presentedKey != null) {
        Notice(stringResource(R.string.sync_host_key_changed), Tone.WARNING, Icons.Filled.Warning)
        Detail(R.string.sync_presented_key, presented, "presented-fingerprint")
        Button(onClick = { trusting = presentedKey to presented }, modifier = Modifier.fillMaxWidth().testTag("trust-host-key")) {
            Text(stringResource(R.string.action_trust_host_key))
        }
    }
    if (route.problem != null) Notice(route.problem, Tone.ERROR, Icons.Filled.Warning)
    RepositorySummary(sync.url, sync.branch, sync.path, onEdit = null)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            sync.lastSync?.let { stringResource(R.string.sync_last, dateTime(it)) } ?: stringResource(R.string.sync_never),
            Modifier.testTag("sync-last"),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (sync.waiting) {
            Text(stringResource(R.string.sync_waiting), Modifier.testTag("sync-waiting"), style = MaterialTheme.typography.bodyMedium)
        }
    }
    Button(
        onClick = onSyncNow,
        enabled = route.open && presented == null,
        modifier = Modifier.fillMaxWidth().testTag("sync-now"),
    ) { Text(stringResource(R.string.action_sync_now)) }
    KeyCard(
        purpose = stringResource(R.string.repository_key_purpose, route.label),
        publicKey = sync.publicKey,
        fingerprint = sync.keyFingerprint,
        onCopy = onCopy,
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionTitle(stringResource(R.string.sync_host_key))
        Text(sync.hostFingerprint, Modifier.testTag("pinned-fingerprint"), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        Text(
            stringResource(R.string.sync_host_key_confirmed, dateTime(sync.hostKeyConfirmed)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    trusting?.let { (key, fingerprint) ->
        ConfirmDialog(
            title = stringResource(R.string.trust_host_key_title),
            text = stringResource(R.string.trust_host_key_message, fingerprint),
            confirm = stringResource(R.string.action_trust_host_key),
            onConfirm = {
                trusting = null
                onTrust(key)
            },
            onDismiss = { trusting = null },
        )
    }
}
