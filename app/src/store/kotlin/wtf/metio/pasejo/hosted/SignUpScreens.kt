// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo.hosted

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Date
import wtf.metio.pasejo.Busy
import wtf.metio.pasejo.Hero
import wtf.metio.pasejo.Notice
import wtf.metio.pasejo.Page
import wtf.metio.pasejo.R
import wtf.metio.pasejo.Tone
import wtf.metio.pasejo.core.FoundingRequestState

/** The step of the sign-up that `ui` names. */
@Composable
fun SignUpContent(ui: SignUpUi, model: SignUpModel) = when (ui) {
    is SignUpUi.Busy -> Busy(ui.text)
    is SignUpUi.Explain -> ExplainScreen(ui, model::choose, model::back)
    is SignUpUi.Pending -> PendingScreen(ui, model::finish, model::cancel, model::back)
    is SignUpUi.RecoveryCodes -> RecoveryCodesScreen(
        ui,
        model::copy,
        onAccountPage = model::openAccountPage,
        phonePasskeySignsIn = booleanResource(R.bool.credential_provider),
        onKept = model::codesKept,
    )
    is SignUpUi.Found -> FoundScreen(ui, model::found, model::requestAccess, model::back)
    is SignUpUi.FoundingWaits -> FoundingWaitsScreen(ui, model::finishFounding, model::back)
    is SignUpUi.Request -> RequestScreen(ui, model::sendRequest, model::cancelRequest)
    is SignUpUi.Done -> DoneScreen(ui, model::done)
}

/**
 * What the account is and where its passkey lives, with the account's
 * name and the server. The server field starts at the hosted service; a
 * self-hosted server that lists the app's origin works the same way.
 */
@Composable
fun ExplainScreen(ui: SignUpUi.Explain, onChoose: (String, String) -> Unit, onBack: () -> Unit) =
    Page(title = stringResource(R.string.sign_up_title), onBack = onBack) {
        var name by rememberSaveable(ui.name) { mutableStateOf(ui.name) }
        var server by rememberSaveable(ui.server) { mutableStateOf(ui.server) }
        Text(stringResource(R.string.sign_up_explanation), style = MaterialTheme.typography.bodyMedium)
        Notice(stringResource(R.string.sign_up_no_email), Tone.INFO, Icons.Filled.Info)
        if (ui.problem != null) Notice(ui.problem, if (ui.blocked) Tone.WARNING else Tone.ERROR, Icons.Filled.Warning)
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.sign_up_name)) },
            supportingText = { Text(stringResource(R.string.sign_up_name_hint)) },
            singleLine = true,
            enabled = !ui.blocked,
            modifier = Modifier.fillMaxWidth().testTag("sign-up-name"),
        )
        OutlinedTextField(
            value = server,
            onValueChange = { server = it },
            label = { Text(stringResource(R.string.setup_server)) },
            singleLine = true,
            enabled = !ui.blocked,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("sign-up-server"),
        )
        Button(
            onClick = { onChoose(server.trim(), name.trim()) },
            enabled = !ui.blocked && name.isNotBlank() && server.isNotBlank(),
            modifier = Modifier.fillMaxWidth().testTag("sign-up-create"),
        ) { Text(stringResource(R.string.action_sign_up_create)) }
    }

/** A saved passkey whose account is not created yet, as after the app ended between the two. */
@Composable
fun PendingScreen(ui: SignUpUi.Pending, onFinish: () -> Unit, onCancel: () -> Unit, onBack: () -> Unit) =
    Page(title = stringResource(R.string.sign_up_title), onBack = onBack) {
        val context = LocalContext.current
        val time = DateFormat.getTimeFormat(context).format(Date(ui.expires))
        Text(stringResource(R.string.sign_up_pending, time), style = MaterialTheme.typography.bodyMedium)
        if (ui.problem != null) Notice(ui.problem, Tone.ERROR, Icons.Filled.Warning)
        Button(onClick = onFinish, modifier = Modifier.fillMaxWidth().testTag("sign-up-finish")) {
            Text(stringResource(R.string.action_sign_up_finish))
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().testTag("sign-up-cancel")) {
            Text(stringResource(R.string.action_sign_up_cancel))
        }
    }

/**
 * The account's recovery codes, which the server shows only this once.
 * There is no way back: the screen leaves only once the person says they
 * kept the codes. Lost codes are replaced on the account's page, where
 * the new account's only passkey signs in when browsers on this phone can
 * use it, which `phonePasskeySignsIn` says; otherwise the screen names the
 * devices that can and offers no button.
 */
@Composable
fun RecoveryCodesScreen(
    ui: SignUpUi.RecoveryCodes,
    onCopy: (String) -> Unit,
    onAccountPage: () -> Unit,
    phonePasskeySignsIn: Boolean,
    onKept: () -> Unit,
) =
    Page(title = stringResource(R.string.sign_up_codes_title)) {
        if (ui.lost) {
            Notice(
                stringResource(if (phonePasskeySignsIn) R.string.sign_up_codes_lost else R.string.sign_up_codes_lost_elsewhere),
                Tone.WARNING,
                Icons.Filled.Warning,
            )
            if (phonePasskeySignsIn) Text(stringResource(R.string.account_page_phone_passkey), style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(stringResource(R.string.sign_up_codes_explanation), style = MaterialTheme.typography.bodyMedium)
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp).testTag("sign-up-codes"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ui.codes.forEach { code ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SelectionContainer(Modifier.weight(1f)) { Text(code, fontFamily = FontFamily.Monospace) }
                            TextButton(onClick = { onCopy(code) }) { Text(stringResource(R.string.action_copy)) }
                        }
                    }
                }
            }
        }
        if (ui.problem != null) Notice(ui.problem, Tone.ERROR, Icons.Filled.Warning)
        if (ui.lost && phonePasskeySignsIn) {
            OutlinedButton(onClick = onAccountPage, modifier = Modifier.fillMaxWidth().testTag("account-page")) {
                Text(stringResource(R.string.action_account_page))
            }
        }
        Button(onClick = onKept, modifier = Modifier.fillMaxWidth().testTag("sign-up-codes-kept")) {
            Text(stringResource(if (ui.lost) R.string.action_continue else R.string.action_sign_up_codes_kept))
        }
    }

/**
 * Founding the account's first organization, with this phone as its first
 * device. A server that does not let the account found one says so in
 * place of the form, and a server that founds by invitation offers a
 * request for early access and shows where it stands. "Later" leaves the
 * account signed in without an organization.
 */
@Composable
fun FoundScreen(ui: SignUpUi.Found, onFound: (String) -> Unit, onRequest: () -> Unit, onLater: () -> Unit) =
    Page(title = stringResource(R.string.sign_up_found_title)) {
        var name by rememberSaveable(ui.name) { mutableStateOf(ui.name) }
        val founding = ui.founding
        Text(stringResource(R.string.sign_up_found_explanation), style = MaterialTheme.typography.bodyMedium)
        if (ui.problem != null) Notice(ui.problem, Tone.ERROR, Icons.Filled.Warning)
        val request = founding?.request
        if (request != null) FoundingRequestNotice(request)
        when {
            founding?.mayRequest == true -> Button(onClick = onRequest, modifier = Modifier.fillMaxWidth().testTag("sign-up-request")) {
                Text(stringResource(R.string.action_founding_request))
            }
            founding?.mayFound == false && request == null ->
                Notice(stringResource(R.string.founding_forbidden), Tone.WARNING, Icons.Filled.Info)
            founding?.mayFound == false -> Unit
            else -> {
                if (ui.problem != null && founding == null) {
                    Text(stringResource(R.string.sign_up_found_subscription), style = MaterialTheme.typography.bodyMedium)
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.sign_up_organization)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("sign-up-organization"),
                )
                Button(
                    onClick = { onFound(name.trim()) },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().testTag("sign-up-found"),
                ) { Text(stringResource(R.string.action_sign_up_found)) }
            }
        }
        OutlinedButton(onClick = onLater, modifier = Modifier.fillMaxWidth().testTag("sign-up-later")) {
            Text(stringResource(R.string.action_later))
        }
    }

/**
 * A founding that is not settled, as after a lost answer or after the app
 * ended during the request. The name is fixed, since the server may hold
 * the organization under it already. "Later" keeps the founding waiting.
 */
@Composable
fun FoundingWaitsScreen(ui: SignUpUi.FoundingWaits, onFinish: () -> Unit, onLater: () -> Unit) =
    Page(title = stringResource(R.string.sign_up_found_title)) {
        Text(stringResource(R.string.sign_up_founding_waits, ui.name), style = MaterialTheme.typography.bodyMedium)
        if (ui.problem != null) Notice(ui.problem, Tone.ERROR, Icons.Filled.Warning)
        Button(onClick = onFinish, modifier = Modifier.fillMaxWidth().testTag("sign-up-finish-founding")) {
            Text(stringResource(R.string.action_sign_up_finish_founding))
        }
        OutlinedButton(onClick = onLater, modifier = Modifier.fillMaxWidth().testTag("sign-up-later")) {
            Text(stringResource(R.string.action_later))
        }
    }

/** Where the account's request for early access stands, on a server that founds by invitation. */
@Composable
fun FoundingRequestNotice(state: FoundingRequestState) = when (state) {
    FoundingRequestState.NONE -> Notice(stringResource(R.string.founding_request_intro), Tone.INFO, Icons.Filled.Info)
    FoundingRequestState.PENDING -> Notice(stringResource(R.string.founding_request_pending), Tone.INFO, Icons.Filled.Info)
    FoundingRequestState.DECLINED -> Notice(stringResource(R.string.founding_request_declined), Tone.WARNING, Icons.Filled.Warning)
    FoundingRequestState.GRANTED -> Notice(stringResource(R.string.founding_request_granted), Tone.INFO, Icons.Filled.CheckCircle)
}

/** A request for early access, with an optional note for the operator. */
@Composable
fun RequestScreen(ui: SignUpUi.Request, onSend: (String) -> Unit, onCancel: () -> Unit) =
    Page(title = stringResource(R.string.action_founding_request), onBack = onCancel) {
        var note by rememberSaveable(ui.note) { mutableStateOf(ui.note) }
        Text(stringResource(R.string.founding_request_intro), style = MaterialTheme.typography.bodyMedium)
        if (ui.problem != null) Notice(ui.problem, Tone.ERROR, Icons.Filled.Warning)
        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text(stringResource(R.string.founding_request_note)) },
            supportingText = { Text("${note.trim().codePointCount(0, note.trim().length)} / ${ui.maxNote}") },
            modifier = Modifier.fillMaxWidth().testTag("sign-up-request-note"),
        )
        Button(onClick = { onSend(note) }, modifier = Modifier.fillMaxWidth().testTag("sign-up-request-send")) {
            Text(stringResource(R.string.action_founding_request))
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().testTag("sign-up-request-cancel")) {
            Text(stringResource(R.string.action_back))
        }
    }

/**
 * The organization exists. The passkeys store is on this phone alone, so
 * the screen asks for a second copy: another recipient of the store, or
 * the store kept in a git repository.
 */
@Composable
fun DoneScreen(ui: SignUpUi.Done, onDone: () -> Unit) = Page(title = null) {
    Hero(stringResource(R.string.sign_up_done_title), stringResource(R.string.sign_up_done, ui.organization))
    Notice(stringResource(R.string.sign_up_second_copy, ui.store), Tone.WARNING, Icons.Filled.CheckCircle)
    Button(onClick = onDone, modifier = Modifier.fillMaxWidth().testTag("sign-up-done")) {
        Text(stringResource(R.string.action_continue))
    }
}
