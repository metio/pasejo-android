// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferMode

/**
 * Copies or moves an entry to another store: the name there and the store,
 * then, once the check ran for both, what the person has to know before
 * going on. Another name than the checked one needs a new check. What the
 * target would lose is confirmed in a dialog of its own, which opens at
 * once after finishing a move found other values there.
 */
@Composable
fun TransferScreen(
    transfer: Route.Transfer,
    onChoose: (id: String, newName: String) -> Unit,
    onCheck: (newName: String) -> Unit,
    onRun: (replace: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val copying = transfer.mode == TransferMode.COPY
    val title = stringResource(if (copying) R.string.transfer_copy_title else R.string.transfer_move_title, transfer.name)
    Page(title = title, onBack = onBack) {
        var newName by remember(transfer.newName) { mutableStateOf(transfer.newName) }
        val check = transfer.check?.takeIf { it.newName == newName.trim() }
        var replacing by remember(transfer.check) { mutableStateOf(transfer.check?.differs == true) }
        if (transfer.problem != null) Notice(transfer.problem, Tone.ERROR, Icons.Filled.Warning)
        if (transfer.kinds.size > 1) Text(stringResource(R.string.transfer_both), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = newName,
            onValueChange = { newName = it },
            label = { Text(stringResource(R.string.edit_name)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("transfer-name"),
        )
        SectionTitle(stringResource(R.string.transfer_target))
        Card(Modifier.fillMaxWidth()) {
            transfer.targets.forEachIndexed { index, target ->
                if (index > 0) HorizontalDivider()
                Target(target, selected = target.store.id == transfer.chosen) { onChoose(target.store.id, newName) }
            }
        }
        val label = transfer.targets.firstOrNull { it.store.id == check?.target }?.store?.label
        if (check == null || label == null) {
            Button(
                onClick = { onCheck(newName) },
                enabled = newName.isNotBlank() && transfer.chosen != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.action_continue)) }
            return@Page
        }
        Findings(transfer, check, label)
        Button(
            onClick = { if (check.replaces) replacing = true else onRun(false) },
            modifier = Modifier.fillMaxWidth().testTag("transfer-run"),
        ) { Text(stringResource(if (copying) R.string.action_copy else R.string.action_move)) }
        if (replacing) {
            ReplaceDialog(transfer, check, label, onReplace = {
                replacing = false
                onRun(true)
            }) { replacing = false }
        }
    }
}

/** One store to choose; one that cannot be chosen says why. */
@Composable
private fun Target(target: TransferTarget, selected: Boolean, onChoose: () -> Unit) {
    val open = target.refusal == null
    ListItem(
        headlineContent = { Text(target.store.label) },
        supportingContent = target.refusal?.let { { Text(stringResource(targetRefusalText(it))) } },
        leadingContent = { RadioButton(selected = selected, onClick = null, enabled = open) },
        modifier = Modifier
            .selectable(selected = selected, enabled = open, role = Role.RadioButton, onClick = onChoose)
            .testTag("transfer-target-${target.store.id}"),
    )
}

/** What the check found for the store [label]: where the entry goes, who reads it there and what it changes. */
@Composable
private fun Findings(transfer: Route.Transfer, check: TransferCheck, label: String) {
    val copying = transfer.mode == TransferMode.COPY
    Text(
        stringResource(if (copying) R.string.transfer_copy_confirm else R.string.transfer_move_confirm, check.newName, label),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("transfer-confirm"),
    )
    val readers = check.readers
    if (check.readersProblem != null) {
        Notice(stringResource(R.string.transfer_readers_unknown, label, check.readersProblem), Tone.WARNING, Icons.Filled.Person)
    } else if (readers != null && readers.differ) {
        Notice(stringResource(R.string.transfer_readers, label, readers.target.joinToString(", ") { it.name.ifEmpty { shortKey(it.key) } }), Tone.WARNING, Icons.Filled.Person)
    }
    if (TransferEntry.ONE_TIME_PASSWORD in check.beside) {
        Notice(stringResource(R.string.transfer_beside_otp, label, check.newName), Tone.WARNING, Icons.Filled.Warning)
    }
    if (TransferEntry.SECRET in check.beside) {
        Notice(stringResource(R.string.transfer_beside_secret, label, check.newName), Tone.WARNING, Icons.Filled.Warning)
    }
    if (copying && check.hotp) {
        Notice(stringResource(R.string.transfer_hotp_copy), Tone.WARNING, Icons.Filled.Warning)
        if (!check.file) Notice(stringResource(R.string.transfer_hotp_copy_server, label), Tone.WARNING, Icons.Filled.Warning)
    }
    if (!copying && check.repository) Notice(stringResource(R.string.transfer_move_offline, label, transfer.store.label), icon = Icons.Filled.Info)
}

/** Asks before what [label] holds under the name is lost. */
@Composable
private fun ReplaceDialog(transfer: Route.Transfer, check: TransferCheck, label: String, onReplace: () -> Unit, onDismiss: () -> Unit) {
    val lost = when {
        check.taken.size > 1 -> R.string.transfer_replace_both
        TransferEntry.SECRET in check.taken -> R.string.transfer_replace_secret
        else -> R.string.transfer_replace_otp
    }
    val differs = if (check.differs) stringResource(R.string.transfer_differs, label, transfer.store.label) + " " else ""
    ConfirmDialog(
        title = stringResource(R.string.transfer_replace_title, check.newName, label),
        text = differs + stringResource(lost, label),
        confirm = stringResource(R.string.action_transfer_replace),
        onConfirm = onReplace,
        onDismiss = onDismiss,
    )
}
