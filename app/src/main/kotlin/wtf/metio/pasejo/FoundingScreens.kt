// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import wtf.metio.pasejo.core.FoundingRequestState

/** Naming the organization this phone creates and becomes the first device of. */
@Composable
fun FoundOrganizationScreen(route: Route.FoundOrganization, onFound: (String) -> Unit, onBack: () -> Unit) =
    Page(title = stringResource(R.string.action_sign_up_found), onBack = onBack) {
        Text(stringResource(R.string.sign_up_found_explanation), style = MaterialTheme.typography.bodyMedium)
        if (route.serverDecides) Notice(stringResource(R.string.founding_server_decides), Tone.INFO, Icons.Filled.Info)
        if (route.problem != null) Notice(route.problem, Tone.ERROR, Icons.Filled.Warning)
        FoundingForm(route.name, onFound)
    }

/** The name of a new organization, starting at `name`, and the button that creates it. */
@Composable
fun FoundingForm(name: String, onFound: (String) -> Unit) {
    var typed by rememberSaveable(name) { mutableStateOf(name) }
    OutlinedTextField(
        value = typed,
        onValueChange = { typed = it },
        label = { Text(stringResource(R.string.sign_up_organization)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("sign-up-organization"),
    )
    Button(
        onClick = { onFound(typed.trim()) },
        enabled = typed.isNotBlank(),
        modifier = Modifier.fillMaxWidth().testTag("sign-up-found"),
    ) { Text(stringResource(R.string.action_sign_up_found)) }
}

/** Where the account's request for early access stands, on a server that founds by invitation. */
@Composable
fun FoundingRequestNotice(state: FoundingRequestState) = when (state) {
    FoundingRequestState.NONE -> Notice(stringResource(R.string.founding_request_intro), Tone.INFO, Icons.Filled.Info)
    FoundingRequestState.PENDING -> Notice(stringResource(R.string.founding_request_pending), Tone.INFO, Icons.Filled.Info)
    FoundingRequestState.DECLINED -> Notice(stringResource(R.string.founding_request_declined), Tone.WARNING, Icons.Filled.Warning)
    FoundingRequestState.GRANTED -> Notice(stringResource(R.string.founding_request_granted), Tone.INFO, Icons.Filled.CheckCircle)
}

/** A request for early access, with an optional `note` of at most `maxNote` characters for the operator. */
@Composable
fun FoundingRequestScreen(note: String, maxNote: Int, problem: String?, onSend: (String) -> Unit, onCancel: () -> Unit) =
    Page(title = stringResource(R.string.action_founding_request), onBack = onCancel) {
        var typed by rememberSaveable(note) { mutableStateOf(note) }
        Text(stringResource(R.string.founding_request_intro), style = MaterialTheme.typography.bodyMedium)
        if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
        OutlinedTextField(
            value = typed,
            onValueChange = { typed = it },
            label = { Text(stringResource(R.string.founding_request_note)) },
            supportingText = { Text("${typed.trim().codePointCount(0, typed.trim().length)} / $maxNote") },
            modifier = Modifier.fillMaxWidth().testTag("sign-up-request-note"),
        )
        Button(onClick = { onSend(typed) }, modifier = Modifier.fillMaxWidth().testTag("sign-up-request-send")) {
            Text(stringResource(R.string.action_founding_request))
        }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().testTag("sign-up-request-cancel")) {
            Text(stringResource(R.string.action_back))
        }
    }
