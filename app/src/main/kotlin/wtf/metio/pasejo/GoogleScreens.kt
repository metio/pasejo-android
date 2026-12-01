// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import wtf.metio.pasejo.core.StoreView

/**
 * The import from Google Password Manager, one step at a time; the
 * settings the last step opens are the activity's to start.
 */
@Composable
fun ImportContent(
    ui: ImportUi,
    model: ImportModel,
    onAutofill: () -> Unit,
    onPasswordSettings: () -> Unit,
    onChromeSettings: () -> Unit,
) {
    when (ui) {
        is ImportUi.Busy -> Busy(ui.text)
        is ImportUi.Message -> MigrationMessageScreen(stringResource(R.string.import_title), ui.text, model::close)
        is ImportUi.Explain -> ImportExplainScreen(ui.problem, onPick = model::pick, onClose = model::close)
        is ImportUi.Preview -> ImportPreviewScreen(
            ui,
            onChoose = model::choose,
            onReplace = model::replace,
            onImport = model::import,
            onBack = model::back,
        )
        is ImportUi.Conflicts -> ConflictsScreen(
            label = ui.store.label,
            conflicts = ui.conflicts,
            problem = ui.problem,
            onRetry = model::retry,
            onDiscard = model::discard,
            onBack = model::close,
        )
        is ImportUi.Imported -> ImportedScreen(ui, onDelete = model::deleteFile, onKeep = model::keepFile)
        is ImportUi.Autofill -> ImportAutofillScreen(ui, onAutofill, onPasswordSettings, onChromeSettings, onDone = model::close)
    }
}

/** The export for Google Password Manager, one step at a time. */
@Composable
fun ExportContent(ui: ExportUi, model: ExportModel) {
    when (ui) {
        is ExportUi.Busy -> Busy(ui.text)
        is ExportUi.Message -> MigrationMessageScreen(stringResource(R.string.export_title), ui.text, model::close)
        is ExportUi.Form -> ExportFormScreen(ui.stores, ui.store, ui.problem, onChoose = model::choose, onExport = model::export, onClose = model::close)
        is ExportUi.Done -> ExportDoneScreen(ui, onClose = model::close)
    }
}

@Composable
fun MigrationMessageScreen(title: String, text: String, onClose: () -> Unit) = Page(title = null) {
    Hero(title, text)
    OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_close)) }
}

/** The steps of Google's export, before the person chooses the file it wrote. */
@Composable
fun ImportExplainScreen(problem: String?, onPick: () -> Unit, onClose: () -> Unit) =
    Page(title = stringResource(R.string.import_title), onBack = onClose) {
        Text(stringResource(R.string.import_explanation), style = MaterialTheme.typography.bodyLarge)
        if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
        Card(Modifier.fillMaxWidth()) {
            listOf(R.string.import_step_open, R.string.import_step_export, R.string.import_step_choose).forEachIndexed { index, step ->
                if (index > 0) HorizontalDivider()
                ListItem(
                    leadingContent = { Monogram("${index + 1}") },
                    headlineContent = { Text(stringResource(step)) },
                )
            }
        }
        Notice(stringResource(R.string.import_plaintext_warning), Tone.WARNING, Icons.Filled.Warning)
        Button(onClick = onPick, modifier = Modifier.fillMaxWidth().testTag("import-pick")) {
            Text(stringResource(R.string.action_choose_export))
        }
    }

/**
 * What the file holds and where it goes: how many logins, the app
 * sign-ins among them, names told apart, secrets the store holds already
 * with the choice to replace them, the entries left out and what Google's
 * export never held.
 */
@Composable
fun ImportPreviewScreen(
    ui: ImportUi.Preview,
    onChoose: (String) -> Unit,
    onReplace: (Boolean) -> Unit,
    onImport: () -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.import_title), onBack = onBack) {
    val preview = ui.preview
    if (ui.problem != null) Notice(ui.problem, Tone.ERROR, Icons.Filled.Warning)
    Text(
        stringResource(R.string.import_preview_count, preview.names.size),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("import-count"),
    )
    if (preview.apps > 0u) Text(stringResource(R.string.import_preview_apps, preview.apps.toInt()), style = MaterialTheme.typography.bodyMedium)
    if (preview.renamed.isNotEmpty()) {
        SectionTitle(stringResource(R.string.import_renamed_title))
        Card(Modifier.fillMaxWidth()) {
            preview.renamed.forEachIndexed { index, renamed ->
                if (index > 0) HorizontalDivider()
                ListItem(headlineContent = { Text(stringResource(R.string.import_renamed, renamed.from, renamed.line.toInt(), renamed.to)) })
            }
        }
    }
    if (preview.existing.isNotEmpty()) {
        SectionTitle(stringResource(R.string.import_existing_title, preview.existing.size))
        Text(preview.existing.joinToString(", "), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("import-existing"))
        Row(
            Modifier.fillMaxWidth()
                .toggleable(value = ui.replace, role = Role.Switch, onValueChange = onReplace)
                .testTag("import-replace"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(if (ui.replace) R.string.import_replace_on else R.string.import_replace_off),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = ui.replace, onCheckedChange = null)
        }
    }
    if (preview.leftOut.isNotEmpty()) {
        SectionTitle(stringResource(R.string.import_left_out_title, preview.leftOut.size))
        Card(Modifier.fillMaxWidth()) {
            preview.leftOut.forEachIndexed { index, entry ->
                if (index > 0) HorizontalDivider()
                ListItem(
                    overlineContent = { Text(stringResource(R.string.import_line, entry.line.toInt())) },
                    headlineContent = { Text(entry.name.ifEmpty { stringResource(R.string.import_unnamed) }) },
                    supportingContent = { Text(stringResource(leftOutText(entry.reason))) },
                )
            }
        }
    }
    Notice(stringResource(R.string.import_not_carried))
    SectionTitle(stringResource(R.string.import_store))
    StoreChoice(ui.stores, ui.store, onChoose)
    Button(
        onClick = onImport,
        enabled = preview.names.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().testTag("import-confirm"),
    ) { Text(stringResource(R.string.action_import)) }
}

/** The store files to choose from, one selected. */
@Composable
private fun StoreChoice(stores: List<StoreView>, store: String, onChoose: (String) -> Unit) = Card(Modifier.fillMaxWidth()) {
    stores.forEachIndexed { index, open ->
        if (index > 0) HorizontalDivider()
        ListItem(
            headlineContent = { Text(open.label) },
            leadingContent = { RadioButton(selected = open.id == store, onClick = null) },
            modifier = Modifier.selectable(selected = open.id == store, role = Role.RadioButton) { onChoose(open.id) },
        )
    }
}

/** The logins are in the store; the exported file is still there, and deleting it is asked for. */
@Composable
fun ImportedScreen(ui: ImportUi.Imported, onDelete: () -> Unit, onKeep: () -> Unit) = Page(title = null) {
    val outcome = ui.outcome
    Hero(stringResource(R.string.import_done_title), stringResource(R.string.import_done, outcome.written.size, ui.label))
    if (outcome.kept.isNotEmpty()) Text(stringResource(R.string.import_done_kept, outcome.kept.size), style = MaterialTheme.typography.bodyMedium)
    if (outcome.leftOut.isNotEmpty()) Text(stringResource(R.string.import_done_left_out, outcome.leftOut.size), style = MaterialTheme.typography.bodyMedium)
    Notice(stringResource(R.string.import_delete_question), Tone.WARNING, Icons.Filled.Warning)
    if (ui.deleteProblem != null) Notice(ui.deleteProblem, Tone.ERROR, Icons.Filled.Warning)
    Button(
        onClick = onDelete,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth().testTag("import-delete"),
    ) { Text(stringResource(R.string.action_delete_export)) }
    OutlinedButton(onClick = onKeep, modifier = Modifier.fillMaxWidth().testTag("import-keep")) {
        Text(stringResource(R.string.action_keep_export))
    }
}

/**
 * Making pasejo fill the imported passwords: the autofill service, the
 * system's passwords and passkeys settings, and Chrome's own choice of
 * filler.
 */
@Composable
fun ImportAutofillScreen(
    ui: ImportUi.Autofill,
    onAutofill: () -> Unit,
    onPasswordSettings: () -> Unit,
    onChromeSettings: () -> Unit,
    onDone: () -> Unit,
) = Page(title = stringResource(R.string.import_autofill_title)) {
    if (!ui.deleted) Notice(stringResource(R.string.import_export_kept), Tone.WARNING, Icons.Filled.Warning)
    SetupCard(
        text = stringResource(if (ui.autofillMissing) R.string.autofill_setup else R.string.import_autofill_set),
        action = if (ui.autofillMissing) stringResource(R.string.action_autofill) else null,
        onAction = onAutofill,
        tag = "import-autofill",
    )
    SetupCard(stringResource(R.string.import_passwords_settings), stringResource(R.string.action_password_settings), onPasswordSettings, "import-passwords")
    SetupCard(stringResource(R.string.import_chrome_settings), stringResource(R.string.action_chrome_settings), onChromeSettings, "import-chrome")
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth().testTag("import-done")) { Text(stringResource(R.string.action_done)) }
}

@Composable
private fun SetupCard(text: String, action: String?, onAction: () -> Unit, tag: String) = ElevatedCard(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        if (action != null) FilledTonalButton(onClick = onAction, modifier = Modifier.testTag(tag)) { Text(action) }
    }
}

/** The store file to export, with the warning that the file holds every password in the clear. */
@Composable
fun ExportFormScreen(
    stores: List<StoreView>,
    store: String,
    problem: String?,
    onChoose: (String) -> Unit,
    onExport: () -> Unit,
    onClose: () -> Unit,
) = Page(title = stringResource(R.string.export_title), onBack = onClose) {
    Text(stringResource(R.string.export_explanation), style = MaterialTheme.typography.bodyLarge)
    Notice(stringResource(R.string.export_plaintext_warning), Tone.WARNING, Icons.Filled.Warning)
    if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
    SectionTitle(stringResource(R.string.export_store))
    StoreChoice(stores, store, onChoose)
    Button(onClick = onExport, modifier = Modifier.fillMaxWidth().testTag("export-confirm")) {
        Text(stringResource(R.string.action_choose_location))
    }
}

/** The file is written: how many logins, what it leaves out, and how Google imports it. */
@Composable
fun ExportDoneScreen(ui: ExportUi.Done, onClose: () -> Unit) = Page(title = null) {
    val export = ui.export
    Hero(stringResource(R.string.export_done_title), stringResource(R.string.export_done, ui.rows, ui.label))
    if (export.withoutUrl.isNotEmpty()) {
        Text(stringResource(R.string.export_without_url, export.withoutUrl.joinToString(", ")), style = MaterialTheme.typography.bodyMedium)
    }
    if (export.withoutPassword.isNotEmpty()) {
        Text(stringResource(R.string.export_without_password, export.withoutPassword.joinToString(", ")), style = MaterialTheme.typography.bodyMedium)
    }
    if (export.oneTimePasswords.isNotEmpty()) {
        Text(stringResource(R.string.export_without_otp, export.oneTimePasswords.joinToString(", ")), style = MaterialTheme.typography.bodyMedium)
    }
    Notice(stringResource(R.string.export_next), Tone.WARNING, Icons.Filled.Warning)
    Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_done)) }
}
