// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType

/**
 * Creating an organization or joining one, for a signed-in phone without
 * one. A server that lets the account create none says so in place of the
 * button, and one that founds by invitation offers a request. A founding
 * that waits to be finished leaves only finishing it and starting over,
 * since joining would leave behind an organization nobody knows of.
 */
@Composable
fun ChoiceScreen(
    route: Route.Choice,
    onFound: () -> Unit,
    onRequest: () -> Unit,
    onJoin: () -> Unit,
    onFinish: () -> Unit,
    onStartOver: () -> Unit,
    onBack: () -> Unit,
) = Page(title = null, onBack = if (route.cancellable) onBack else null) {
    val waits = route.pendingFounding
    Hero(
        stringResource(R.string.sign_up_found_title),
        if (waits != null) {
            stringResource(R.string.account_founding_waits, waits, route.server)
        } else {
            stringResource(R.string.choice_explanation, route.server)
        },
    )
    if (route.problem != null) Notice(route.problem, Tone.ERROR, Icons.Filled.Warning)
    if (waits != null) {
        Button(onClick = onFinish, modifier = Modifier.fillMaxWidth().testTag("choice-finish")) {
            Text(stringResource(R.string.action_sign_up_finish_founding))
        }
    } else {
        FoundingOffer(route, onFound, onRequest)
        OutlinedButton(onClick = onJoin, modifier = Modifier.fillMaxWidth().testTag("choice-join")) {
            Text(stringResource(R.string.action_join_organization))
        }
    }
    if (waits != null || !route.cancellable) StartOverButton(onStartOver)
}

/** What the server lets the account do about an organization of its own. */
@Composable
private fun FoundingOffer(route: Route.Choice, onFound: () -> Unit, onRequest: () -> Unit) {
    val founding = route.founding
    val request = founding?.request
    if (route.asking) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.founding_checking), style = MaterialTheme.typography.bodyMedium)
        return
    }
    if (request != null) FoundingRequestNotice(request)
    when {
        founding?.mayRequest == true -> Button(onClick = onRequest, modifier = Modifier.fillMaxWidth().testTag("choice-request")) {
            Text(stringResource(R.string.action_founding_request))
        }
        founding?.mayFound == false && request == null -> Notice(stringResource(R.string.founding_forbidden), Tone.WARNING, Icons.Filled.Info)
        founding?.mayFound == false -> Unit
        else -> Button(onClick = onFound, modifier = Modifier.fillMaxWidth().testTag("choice-found")) {
            Text(stringResource(R.string.action_sign_up_found))
        }
    }
}

@Composable
private fun StartOverButton(onStartOver: () -> Unit) =
    TextButton(onClick = onStartOver, modifier = Modifier.fillMaxWidth().testTag("choice-start-over")) {
        Text(stringResource(R.string.action_start_over))
    }

/**
 * Joining an organization with a pasted invitation or typed values. The
 * model holds the values and none of them is saved with the screen's
 * state, which the system may write to storage. The pasted text leaves
 * once [onPaste] is done with it.
 */
@Composable
fun JoinOrganizationScreen(
    route: Route.JoinOrganization,
    onEdit: (JoinDraft) -> Unit,
    onPaste: (String) -> Boolean,
    onJoin: () -> Unit,
    onJoinWithout: () -> Unit,
    onStartOver: () -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.action_join_organization), onBack = if (route.cancellable) onBack else null) {
    var pasted by remember { mutableStateOf("") }
    val draft = route.draft
    Text(stringResource(R.string.join_explanation), style = MaterialTheme.typography.bodyMedium)
    if (route.problem != null) Notice(route.problem, Tone.ERROR, Icons.Filled.Warning)
    if (route.spent != null) Notice(stringResource(spentText(route.spent)), Tone.WARNING, Icons.Filled.Warning)
    OutlinedTextField(
        value = pasted,
        onValueChange = { pasted = if (onPaste(it)) "" else it },
        label = { Text(stringResource(R.string.join_paste)) },
        supportingText = { Text(route.pasteProblem ?: stringResource(R.string.join_paste_hint)) },
        isError = route.pasteProblem != null,
        maxLines = 4,
        // The text may hold the token, which keyboards do not learn from a password field.
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().testTag("join-paste"),
    )
    SetupInput("join-org", R.string.setup_org, draft.org, route.orgManaged) { onEdit(draft.copy(org = it)) }
    SetupInput("join-fingerprint", R.string.setup_genesis, draft.fingerprint, route.fingerprintManaged) { onEdit(draft.copy(fingerprint = it)) }
    OutlinedTextField(
        value = draft.token,
        onValueChange = { onEdit(draft.copy(token = it)) },
        label = { Text(stringResource(R.string.join_token)) },
        supportingText = { Text(stringResource(R.string.join_token_hint)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().testTag("join-token"),
    )
    val complete = draft.org.isNotBlank() && draft.fingerprint.isNotBlank()
    // Without a token, this button would silently be the one below.
    Button(onClick = onJoin, enabled = complete && (route.spent == null || draft.token.isNotBlank()), modifier = Modifier.fillMaxWidth().testTag("join-send")) {
        Text(stringResource(R.string.action_join))
    }
    if (route.spent != null) {
        Text(stringResource(R.string.join_without_explanation), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = onJoinWithout, enabled = complete, modifier = Modifier.fillMaxWidth().testTag("join-without")) {
            Text(stringResource(R.string.action_join_without))
        }
    }
    if (!route.cancellable) StartOverButton(onStartOver)
}

/** What to do about an invitation that was sent and did not get the phone in. */
private fun spentText(spent: SpentToken): Int = when (spent) {
    SpentToken.UNUSABLE -> R.string.join_spent_unusable
    SpentToken.OTHER_ORGANIZATION -> R.string.join_spent_other_organization
    SpentToken.UNKNOWN -> R.string.join_spent_unknown
}
