// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * The places a store can live, each with what choosing it means. A choice
 * closes the sheet before its action runs, and back or a tap outside closes
 * it without one. The server row shows only when [canConnect].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddStoreSheet(
    canConnect: Boolean,
    onConnect: () -> Unit,
    onAddRepository: () -> Unit,
    onOpenFile: () -> Unit,
    onCreateFile: () -> Unit,
    onDismiss: () -> Unit,
    onSignUp: (() -> Unit)? = null,
) = ModalBottomSheet(onDismissRequest = onDismiss) {
    val choose = { action: () -> Unit ->
        onDismiss()
        action()
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text(
            stringResource(R.string.add_store_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp).semantics { heading() },
        )
        if (canConnect) {
            Place(
                R.drawable.ic_server,
                R.string.add_store_server,
                R.string.add_store_server_detail,
                Modifier.clickable(role = Role.Button) { choose(onConnect) }.testTag("add-store-server"),
            )
            if (onSignUp != null) {
                Place(
                    R.drawable.ic_server,
                    R.string.add_store_sign_up,
                    R.string.add_store_sign_up_detail,
                    Modifier.clickable(role = Role.Button) { choose(onSignUp) }.testTag("add-store-sign-up"),
                )
            }
        }
        Place(
            R.drawable.ic_repository,
            R.string.add_store_repository,
            R.string.add_store_repository_detail,
            Modifier.clickable(role = Role.Button) { choose(onAddRepository) }.testTag("add-store-repository"),
        )
        Place(R.drawable.ic_file, R.string.add_store_file, R.string.add_store_file_detail, heading = true)
        // The short labels read well beside the row's title; the accessible
        // names say the whole action for a screen reader that lands on them.
        val openFile = stringResource(R.string.action_open_file)
        val createFile = stringResource(R.string.action_create_file)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            OutlinedButton(
                onClick = { choose(onOpenFile) },
                modifier = Modifier.semantics { contentDescription = openFile }.testTag("add-store-open-file"),
            ) { Text(stringResource(R.string.action_open_existing)) }
            FilledTonalButton(
                onClick = { choose(onCreateFile) },
                modifier = Modifier.semantics { contentDescription = createFile }.testTag("add-store-create-file"),
            ) { Text(stringResource(R.string.action_new_file)) }
        }
    }
}

/** One place in [AddStoreSheet]: an icon, its name and one line on what it means. */
@Composable
private fun Place(icon: Int, title: Int, detail: Int, modifier: Modifier = Modifier, heading: Boolean = false) = ListItem(
    headlineContent = {
        Text(stringResource(title), modifier = if (heading) Modifier.semantics { heading() } else Modifier)
    },
    supportingContent = { Text(stringResource(detail)) },
    leadingContent = { Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    modifier = modifier.padding(horizontal = 8.dp),
)
