// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.Manifest
import android.content.pm.PackageManager
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The most pending devices the stores screen shows; whoever holds the person's sign-in can enroll more. */
const val MAX_PENDING_SHOWN = 3

/** When something at `millis` happened, counted from now. */
private fun ago(millis: Long): String =
    DateUtils.getRelativeTimeSpanString(millis, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

/**
 * The person's other devices that wait for approval. None is approved from
 * here: Approve opens the screen that compares the new device's code.
 */
@Composable
fun PendingDevicesCard(pending: List<PendingRow>, onApprove: (String) -> Unit, onRefuse: (String) -> Unit) {
    if (pending.isEmpty()) return
    SectionTitle(stringResource(R.string.pending_title))
    for (row in pending.take(MAX_PENDING_SHOWN)) {
        ElevatedCard(Modifier.fillMaxWidth().testTag("pending-${row.device}")) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.pending_row, row.label, ago(row.requested)),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.automatic) Text(stringResource(R.string.pending_automatic), style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!row.automatic) {
                        FilledTonalButton(onClick = { onApprove(row.device) }, modifier = Modifier.testTag("approve-${row.device}")) {
                            Text(stringResource(R.string.action_approve))
                        }
                    }
                    RefuseButton(row.label, "refuse-${row.device}") { onRefuse(row.device) }
                }
            }
        }
    }
    val more = pending.size - MAX_PENDING_SHOWN
    if (more > 0) Text(stringResource(R.string.pending_more, more), Modifier.testTag("pending-more"), style = MaterialTheme.typography.bodyMedium)
}

/** Refuses the device called `label` once the person confirmed it. */
@Composable
private fun RefuseButton(label: String, tag: String, enabled: Boolean = true, onRefuse: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    TextButton(
        onClick = { confirming = true },
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.testTag(tag),
    ) { Text(stringResource(R.string.action_not_mine)) }
    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.refuse_confirm_title, label),
            text = stringResource(R.string.refuse_confirm_text),
            confirm = stringResource(R.string.action_not_mine),
            onConfirm = {
                confirming = false
                onRefuse()
            },
            onDismiss = { confirming = false },
        )
    }
}

/**
 * Approves one device of the person after its code was compared: scanned
 * from the new device's screen, or typed. [onScan] is `null` on a phone
 * without a camera.
 */
@Composable
fun ApproveDeviceScreen(
    route: Route.ApproveDevice,
    onType: (String) -> Unit,
    onApprove: () -> Unit,
    onRefuse: () -> Unit,
    onScan: (() -> Unit)?,
    onStopScan: () -> Unit,
    onScanned: (String) -> Boolean,
    onCameraUnavailable: () -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.approve_title), onBack = onBack) {
    val step = route.step
    Text(
        stringResource(R.string.pending_row, route.label, ago(route.requested)),
        style = MaterialTheme.typography.titleMedium,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
    Text(stringResource(R.string.approve_explanation), style = MaterialTheme.typography.bodyMedium)
    if (step == ApprovalStep.Scanning) {
        QrScanner(onScanned, onCameraUnavailable)
        OutlinedButton(onClick = onStopScan, modifier = Modifier.fillMaxWidth().testTag("stop-scan")) {
            Text(stringResource(R.string.action_cancel))
        }
        return@Page
    }
    if (step == ApprovalStep.Sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    (step as? ApprovalStep.Typing)?.problem?.let { Notice(it, Tone.ERROR, Icons.Filled.Warning) }
    val typing = step is ApprovalStep.Typing
    if (onScan != null) ScanButton(typing, onScan, onCameraUnavailable)
    OutlinedTextField(
        value = route.typed,
        onValueChange = onType,
        enabled = typing,
        label = { Text(stringResource(R.string.approve_field)) },
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().testTag("approval-field"),
    )
    Button(onClick = onApprove, enabled = typing && route.typed.isNotBlank(), modifier = Modifier.fillMaxWidth().testTag("approve-typed")) {
        Text(stringResource(R.string.action_approve))
    }
    RefuseButton(route.label, "refuse", enabled = typing, onRefuse = onRefuse)
}

/** Opens the camera, asking for it first while the app may not use it. */
@Composable
private fun ScanButton(enabled: Boolean, onScan: () -> Unit, onDenied: () -> Unit) {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) onScan() else onDenied()
    }
    FilledTonalButton(
        onClick = {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                onScan()
            } else {
                permission.launch(Manifest.permission.CAMERA)
            }
        },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("scan"),
    ) { Text(stringResource(R.string.action_scan)) }
}
