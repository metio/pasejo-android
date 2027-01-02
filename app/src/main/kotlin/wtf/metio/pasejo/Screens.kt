// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.PasswordOptions
import wtf.metio.pasejo.core.PasswordRefusal
import wtf.metio.pasejo.core.StoreView

/** One set-up field: its value and whether the organization's policy fixes it. */
data class SetupField(val value: String, val managed: Boolean = false)

/** What a person enters to set up a device, as the set-up screen hands it on. */
data class SetupValues(val server: String, val org: String, val genesis: String, val checkpoint: String)

/**
 * The approval check on the locked screen; [canUnlock] only for an active
 * device. [approval] shows how an admin approves the device, which only a
 * device the server has not made active needs.
 */
data class LockStatus(val text: String, val canUnlock: Boolean, val tone: Tone = Tone.INFO, val approval: Boolean = false)

/** What the entry screen shows in place of a value or a code. */
sealed interface Shown {
    data object Hidden : Shown
    data class Value(val text: String) : Shown
    data class Message(val text: String) : Shown
}

/**
 * The command an approver runs to approve this device, ready to paste into
 * a POSIX shell. `--fingerprint` takes the approval `code` as well as the
 * fingerprint, which holds spaces, so it is always quoted; the device and
 * organization only when they hold anything but safe characters.
 */
fun approveCommand(device: String, code: String, org: String?): String = buildString {
    append("pasejo org approve ").append(shellWord(device)).append(" --fingerprint ").append(quoted(code))
    if (org != null) append(" --org ").append(shellWord(org))
}

/**
 * The command that adds this phone as a recipient of a store on the
 * person's computer, ready to paste into a POSIX shell; the CLI re-encrypts
 * the store to every recipient.
 */
fun recipientCommand(recipient: String, name: String): String =
    "pasejo recipient add --public-key ${shellWord(recipient)} --name ${quoted(name)}"

/**
 * One row of the stores screen; a file that did not open has no [view] and
 * says why in [problem]. A store file carries its [fileId] and whether it
 * holds [unsaved] edits. A store in a git [repository] says whether a save
 * is [waiting] for the repository and whether its host presented another
 * key, which stops its sync.
 */
data class StoreRow(
    val label: String,
    val view: StoreView?,
    val file: Boolean,
    val problem: String? = null,
    val fileId: String? = null,
    val unsaved: Boolean = false,
    val repository: Boolean = false,
    val waiting: Boolean = false,
    val hostKeyChanged: Boolean = false,
)

/**
 * The command that adds a store file to the command line, once the file
 * named `fileName` is on the computer; the person replaces the name with
 * the file's path there.
 */
fun storeAddCommand(fileName: String, label: String): String =
    "pasejo store add --path ${shellWord(fileName)} --name ${shellWord(label)}"

/**
 * One recipient on the recipients screen: whether it is this phone's own,
 * whether this phone can encrypt to it, and whether the screen offers to
 * remove it.
 */
data class RecipientRow(
    val name: String,
    val publicKey: String,
    val device: Boolean,
    val supported: Boolean,
    val removable: Boolean,
)

/** A public key short enough for one line: its start and its end. */
fun shortKey(key: String): String = if (key.length <= 24) key else key.take(14) + "…" + key.takeLast(8)

/** The text saying why a store file refused a read or an edit. */
fun refusalText(refusal: FileRefusal): Int = when (refusal) {
    FileRefusal.SAVE_NOT_WRITTEN -> R.string.refusal_save_not_written
    FileRefusal.READ_ONLY -> R.string.refusal_read_only
    FileRefusal.NAME_MISSING -> R.string.refusal_name_missing
    FileRefusal.NAME_TAKEN -> R.string.refusal_name_taken
    FileRefusal.NOT_HOTP -> R.string.refusal_not_hotp
    FileRefusal.HOTP_NOT_WRITTEN -> R.string.refusal_hotp_not_written
    FileRefusal.HOTP_NOT_ADVANCED -> R.string.refusal_hotp_not_advanced
    FileRefusal.ONE_TIME_PASSWORD_INVALID -> R.string.refusal_one_time_password_invalid
    FileRefusal.NOT_A_KEY -> R.string.refusal_not_a_key
    FileRefusal.RECIPIENT_UNSUPPORTED -> R.string.refusal_recipient_unsupported
    FileRefusal.RECIPIENT_LISTED -> R.string.refusal_recipient_listed
    FileRefusal.DEVICE_RECIPIENT -> R.string.refusal_device_recipient
    FileRefusal.CLASSIC_RECIPIENTS -> R.string.refusal_classic_recipients
    FileRefusal.NOT_LAST_SAVE -> R.string.refusal_not_last_save
    FileRefusal.NOT_A_STORE_FILE -> R.string.refusal_not_a_store_file
    FileRefusal.ENCRYPTION_FAILED -> R.string.refusal_encryption_failed
    FileRefusal.STORE_CHANGED -> R.string.refusal_store_changed
    FileRefusal.PIN_UNREADABLE -> R.string.refusal_pin_unreadable
}

/** The text saying why the password options generated nothing. */
fun passwordRefusalText(refusal: PasswordRefusal): Int = when (refusal) {
    PasswordRefusal.LENGTH_ZERO -> R.string.password_length_zero
    PasswordRefusal.LENGTH_TOO_SHORT -> R.string.password_length_too_short
    PasswordRefusal.NO_CHARACTER_KINDS -> R.string.password_no_character_kinds
    PasswordRefusal.REFUSED -> R.string.password_refused
}

/** `value` with its first line, the password, replaced by `password`; every other line stays. */
fun withPassword(value: String, password: String): String =
    (listOf(password) + value.lines().drop(1)).joinToString("\n")

/** The lengths the password generator offers. */
val PASSWORD_LENGTHS = 8..64

/** The text naming one conflicting entry by its kind: `recipient`, `otp` or `secret`. */
fun conflictText(kind: String): Int = when (kind) {
    "recipient" -> R.string.conflict_recipient
    "otp" -> R.string.conflict_otp
    else -> R.string.conflict_secret
}

private val SAFE = Regex("[A-Za-z0-9._:/@%+=-]+")

private fun shellWord(value: String) = if (SAFE.matches(value)) value else quoted(value)

private fun quoted(value: String) = "'" + value.replace("'", "'\\''") + "'"

/** The names of a store an entry list shows for [query]: each name once, sorted. */
fun entryNames(store: StoreView, query: String): List<String> =
    (store.secrets + store.otp).distinct().sorted().filter { it.contains(query.trim(), ignoreCase = true) }

/** A fill candidate's second line: the user name and the store it comes from. */
fun matchDetail(match: FillMatch): String =
    listOf(match.username, match.storeLabel).filter { it.isNotEmpty() }.joinToString(" · ")

@Composable
fun SetupScreen(
    server: SetupField,
    org: SetupField,
    genesis: SetupField,
    checkpoint: SetupField,
    tier: Tier,
    onBack: (() -> Unit)? = null,
    onContinue: (SetupValues) -> Unit,
) = Page(title = null, onBack = onBack) {
    var serverValue by rememberSaveable { mutableStateOf(server.value) }
    var orgValue by rememberSaveable { mutableStateOf(org.value) }
    var genesisValue by rememberSaveable { mutableStateOf(genesis.value) }
    var checkpointValue by rememberSaveable { mutableStateOf(checkpoint.value) }
    Hero(stringResource(R.string.setup_title), stringResource(R.string.setup_explanation))
    SetupInput("setup-server", R.string.setup_server, serverValue, server.managed, KeyboardType.Uri) { serverValue = it }
    SetupInput("setup-org", R.string.setup_org, orgValue, org.managed) { orgValue = it }
    SetupInput("setup-genesis", R.string.setup_genesis, genesisValue, genesis.managed) { genesisValue = it }
    SetupInput("setup-checkpoint", R.string.setup_checkpoint, checkpointValue, checkpoint.managed) { checkpointValue = it }
    TierNotice(tier)
    Button(
        onClick = { onContinue(SetupValues(serverValue.trim(), orgValue.trim(), genesisValue.trim(), checkpointValue.trim())) },
        enabled = listOf(serverValue, orgValue, genesisValue).all { it.isNotBlank() },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.action_continue)) }
}

@Composable
private fun SetupInput(
    tag: String,
    label: Int,
    value: String,
    managed: Boolean,
    keyboard: KeyboardType = KeyboardType.Ascii,
    onChange: (String) -> Unit,
) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(stringResource(label)) },
    enabled = !managed,
    singleLine = true,
    trailingIcon = if (managed) ({ Icon(Icons.Filled.Lock, contentDescription = null) }) else null,
    supportingText = if (managed) ({ Text(stringResource(R.string.setup_managed)) }) else null,
    keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
    modifier = Modifier.fillMaxWidth().testTag(tag),
)

@Composable
fun WelcomeScreen(
    onConnect: () -> Unit,
    onOpenFile: () -> Unit,
    onCreateFile: () -> Unit = {},
    onAddRepository: () -> Unit = {},
    onMigrate: () -> Unit = {},
    onSignUp: (() -> Unit)? = null,
) = Page(title = null) {
    var adding by rememberSaveable { mutableStateOf(false) }
    Hero(stringResource(R.string.welcome_title), stringResource(R.string.welcome_explanation))
    Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().testTag("add-store")) {
        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.action_add_store))
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.welcome_migrate), style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onMigrate, modifier = Modifier.fillMaxWidth().testTag("migrate")) {
                Text(stringResource(R.string.action_migrate))
            }
        }
    }
    if (onSignUp != null) {
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.welcome_sign_up), style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onSignUp, modifier = Modifier.fillMaxWidth().testTag("sign-up")) {
                    Text(stringResource(R.string.action_sign_up))
                }
            }
        }
    }
    if (adding) {
        AddStoreSheet(
            canConnect = true,
            onConnect = onConnect,
            onAddRepository = onAddRepository,
            onOpenFile = onOpenFile,
            onCreateFile = onCreateFile,
            onDismiss = { adding = false },
            onSignUp = onSignUp,
        )
    }
}

/**
 * A server account whose sign-up is not over: its passkey waits for the
 * account, or the account has no organization yet. On a server that founds
 * by invitation, it shows where the account's request for early access
 * stands and offers one. The sign-up continues it; starting over forgets
 * the server device and keeps the store files, the passkey included.
 */
@Composable
fun AccountScreen(
    route: Route.Account,
    onContinue: () -> Unit,
    onRequest: () -> Unit,
    onStartOver: () -> Unit,
) = Page(title = null) {
    Hero(
        stringResource(R.string.account_title),
        stringResource(if (route.pending) R.string.account_pending else R.string.account_no_organization, route.server),
    )
    when (route.request) {
        FoundingRequestState.PENDING -> Notice(stringResource(R.string.founding_request_pending), Tone.INFO, Icons.Filled.Info)
        FoundingRequestState.DECLINED -> Notice(stringResource(R.string.founding_request_declined), Tone.WARNING, Icons.Filled.Warning)
        FoundingRequestState.NONE -> Notice(stringResource(R.string.founding_request_intro), Tone.INFO, Icons.Filled.Info)
        FoundingRequestState.GRANTED, null -> Unit
    }
    if (route.mayRequest) {
        Button(onClick = onRequest, modifier = Modifier.fillMaxWidth().testTag("account-request")) {
            Text(stringResource(R.string.action_founding_request))
        }
    }
    Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().testTag("account-continue")) {
        Text(stringResource(R.string.action_continue))
    }
    TextButton(onClick = onStartOver, modifier = Modifier.fillMaxWidth().testTag("account-start-over")) {
        Text(stringResource(R.string.action_start_over))
    }
}

/** Naming a new store file before choosing where to save it. */
@Composable
fun CreateFileScreen(label: String, problem: String?, onChoose: (String) -> Unit, onBack: () -> Unit) =
    Page(title = stringResource(R.string.create_file_title), onBack = onBack) {
        var labelValue by rememberSaveable(label) { mutableStateOf(label) }
        Text(stringResource(R.string.create_file_explanation), style = MaterialTheme.typography.bodyMedium)
        if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
        OutlinedTextField(
            value = labelValue,
            onValueChange = { labelValue = it },
            label = { Text(stringResource(R.string.create_file_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("create-label"),
        )
        Button(
            onClick = { onChoose(labelValue.trim()) },
            enabled = labelValue.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.action_choose_location)) }
    }

/**
 * The recipients of a store file, each with its key shortened and a copy
 * action. This phone's own recipient is marked and never removable; a
 * removal asks first. A read-only store lists them without changes. The
 * command that adds the store on a computer stays below the list.
 */
@Composable
fun RecipientsScreen(
    label: String,
    recipients: List<RecipientRow>,
    edits: Edits,
    saveProblem: String?,
    command: String,
    onCopy: (String) -> Unit,
    onAdd: () -> Unit,
    onRemove: (RecipientRow) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.recipients_title, label), onBack = onBack) {
    var removing by remember { mutableStateOf<RecipientRow?>(null) }
    EditNotices(edits, saveProblem, onRetry)
    Card(Modifier.fillMaxWidth()) {
        recipients.forEachIndexed { index, recipient ->
            if (index > 0) HorizontalDivider()
            ListItem(
                headlineContent = { Text(recipient.name) },
                supportingContent = {
                    Column {
                        Text(shortKey(recipient.publicKey), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        if (recipient.device) Text(stringResource(R.string.recipients_this_phone), color = MaterialTheme.colorScheme.primary)
                        if (!recipient.supported) {
                            Text(stringResource(R.string.recipients_unsupported), color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                leadingContent = { Monogram(recipient.name) },
                trailingContent = {
                    Row {
                        TextButton(onClick = { onCopy(recipient.publicKey) }, modifier = Modifier.testTag("copy-${recipient.name}")) {
                            Text(stringResource(R.string.action_copy))
                        }
                        if (recipient.removable) {
                            IconButton(onClick = { removing = recipient }, modifier = Modifier.testTag("remove-${recipient.name}")) {
                                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_remove))
                            }
                        }
                    }
                },
            )
        }
    }
    if (edits == Edits.Allowed) {
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
            Text(stringResource(R.string.action_add_recipient))
        }
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.recipients_computer))
            Text(stringResource(R.string.recipients_hint), style = MaterialTheme.typography.bodyMedium)
            SelectionContainer {
                Text(command, Modifier.testTag("store-add"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(onClick = { onCopy(command) }, modifier = Modifier.testTag("copy-store-add")) {
                Text(stringResource(R.string.action_copy))
            }
        }
    }
    removing?.let { recipient ->
        ConfirmDialog(
            title = stringResource(R.string.remove_recipient_title, recipient.name),
            text = stringResource(R.string.remove_recipient_message),
            confirm = stringResource(R.string.action_remove),
            onConfirm = {
                removing = null
                onRemove(recipient)
            },
            onDismiss = { removing = null },
        )
    }
}

/** The form that adds a recipient by its pasted public key, naming the kinds of key this phone accepts. */
@Composable
fun AddRecipientScreen(
    name: String,
    publicKey: String,
    problem: String?,
    onSave: (name: String, publicKey: String) -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.add_recipient_title), onBack = onBack) {
    var nameValue by rememberSaveable(name) { mutableStateOf(name) }
    var keyValue by rememberSaveable(publicKey) { mutableStateOf(publicKey) }
    if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
    OutlinedTextField(
        value = nameValue,
        onValueChange = { nameValue = it },
        label = { Text(stringResource(R.string.edit_name)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().testTag("recipient-name"),
    )
    OutlinedTextField(
        value = keyValue,
        onValueChange = { keyValue = it },
        label = { Text(stringResource(R.string.add_recipient_key)) },
        supportingText = { Text(stringResource(R.string.add_recipient_key_hint)) },
        minLines = 2,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth().testTag("recipient-key"),
    )
    Button(
        onClick = { onSave(nameValue, keyValue) },
        enabled = nameValue.isNotBlank() && keyValue.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.action_save)) }
}

/**
 * This phone as a recipient: its key card, its name among a store's
 * recipients, whether pasejo fills logins, the command that adds it to a
 * store on a computer, then the stores it syncs with git repositories,
 * each with its deploy key's fingerprint. Without keys it says so and
 * offers nothing to copy. With `onRotate` the key card offers to replace
 * the key, and `rotation` says how far a replacement got. With
 * `accountPage` the screen leads to the account's page on the server;
 * `phonePasskeySignsIn` says whether browsers on this phone can use the
 * passkeys pasejo stores.
 */
@Composable
fun ThisPhoneScreen(
    recipient: String?,
    deviceName: String,
    command: String?,
    onCopy: (String) -> Unit,
    onBack: () -> Unit,
    repositories: List<RepositoryRow> = emptyList(),
    onRepository: (String) -> Unit = {},
    autofill: AutofillStatus? = null,
    onChooseService: () -> Unit = {},
    onChromeSettings: (String) -> Unit = {},
    onRotate: (() -> Unit)? = null,
    rotation: String? = null,
    accountPage: String? = null,
    onAccountPage: () -> Unit = {},
    phonePasskeySignsIn: Boolean = false,
) = Page(title = stringResource(R.string.this_phone_title), onBack = onBack) {
    Text(stringResource(R.string.this_phone_explanation), style = MaterialTheme.typography.bodyMedium)
    if (recipient == null) {
        Notice(stringResource(R.string.this_phone_no_keys), icon = Icons.Filled.Info)
    } else {
        KeyCard(
            purpose = stringResource(R.string.this_phone_key_purpose),
            publicKey = recipient,
            fingerprint = KeyFingerprints.short(recipient),
            onCopy = onCopy,
            onRotate = onRotate,
        )
    }
    if (rotation != null) Notice(rotation, Tone.INFO, Icons.Filled.Info)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.this_phone_name))
        Text(deviceName, Modifier.testTag("device-name"), style = MaterialTheme.typography.bodyLarge)
    }
    if (autofill != null) AutofillSection(autofill, onChooseService, onChromeSettings)
    if (accountPage != null) AccountSection(accountPage, phonePasskeySignsIn, onAccountPage)
    if (command != null) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.add_file_command))
            SelectionContainer {
                Text(command, Modifier.testTag("command"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(onClick = { onCopy(command) }, modifier = Modifier.testTag("copy-command")) {
                Text(stringResource(R.string.action_copy))
            }
        }
    }
    SectionTitle(stringResource(R.string.this_phone_repositories))
    if (repositories.isEmpty()) {
        Text(
            stringResource(R.string.this_phone_no_repositories),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Card(Modifier.fillMaxWidth()) {
            repositories.forEachIndexed { index, repository ->
                if (index > 0) HorizontalDivider()
                ListItem(
                    headlineContent = { Text(repository.label) },
                    supportingContent = { Text(repository.fingerprint, fontFamily = FontFamily.Monospace) },
                    leadingContent = { Monogram(repository.label) },
                    modifier = Modifier.clickable { onRepository(repository.store) }.testTag("repository-${repository.label}"),
                )
            }
        }
    }
}

/**
 * The way to the account's page `url` on the server: what it is for, who can sign in
 * there from this phone, and what stays here when a passkey is removed there.
 */
@Composable
private fun AccountSection(url: String, phonePasskeySignsIn: Boolean, onOpen: () -> Unit) =
    Column(Modifier.testTag("account"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.account_section))
        Text(stringResource(R.string.account_page_explanation, url), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(if (phonePasskeySignsIn) R.string.account_page_phone_passkey else R.string.account_page_other_passkey),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(stringResource(R.string.account_page_removed), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = onOpen, modifier = Modifier.testTag("account-page")) {
            Text(stringResource(R.string.action_account_page))
        }
    }

/** The smartphone glyph of the "This phone" action. */
@Composable
fun SmartphoneIcon() = Icon(painterResource(R.drawable.ic_smartphone), contentDescription = stringResource(R.string.this_phone_title))

@Composable
fun AddFileScreen(
    recipient: String,
    command: String,
    problem: String?,
    onCopy: (String) -> Unit,
    onChoose: () -> Unit,
    onBack: () -> Unit,
) = Page(title = stringResource(R.string.add_file_title), onBack = onBack) {
    Text(stringResource(R.string.add_file_explanation), style = MaterialTheme.typography.bodyMedium)
    if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(R.string.add_file_recipient))
            Text(recipient, Modifier.testTag("recipient"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            OutlinedButton(onClick = { onCopy(recipient) }, modifier = Modifier.testTag("copy-recipient")) {
                Text(stringResource(R.string.action_copy))
            }
            SectionTitle(stringResource(R.string.add_file_command))
            Text(command, Modifier.testTag("command"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            OutlinedButton(onClick = { onCopy(command) }, modifier = Modifier.testTag("copy-command")) {
                Text(stringResource(R.string.action_copy))
            }
        }
    }
    Button(onClick = onChoose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_choose_file)) }
}

@Composable
fun SignInScreen(server: String, onSignIn: () -> Unit, onReset: () -> Unit) = Page(title = null) {
    Hero(stringResource(R.string.sign_in_title), stringResource(R.string.sign_in_explanation, server))
    Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_sign_in)) }
    ResetButton(onReset)
}

/** Why the sign-in goes on in the browser: the server took none of the passkeys stored on this phone. */
@Composable
fun BrowserSignInScreen(server: String, onContinue: () -> Unit, onBack: () -> Unit) =
    Page(title = stringResource(R.string.browser_sign_in_title), onBack = onBack) {
        Notice(stringResource(R.string.browser_sign_in_refused, server), Tone.WARNING, Icons.Filled.Warning)
        Text(stringResource(R.string.browser_sign_in_explanation), style = MaterialTheme.typography.bodyMedium)
        Button(onClick = onContinue, modifier = Modifier.fillMaxWidth().testTag("browser-sign-in")) {
            Text(stringResource(R.string.action_continue))
        }
    }

@Composable
fun LockedScreen(
    fingerprint: String,
    command: String,
    tier: Tier?,
    status: LockStatus?,
    onUnlock: () -> Unit,
    code: String,
    link: String,
    onCheckAgain: () -> Unit,
    onReset: () -> Unit,
) = Page(title = null) {
    Hero(stringResource(R.string.locked_title))
    if (status == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Notice(stringResource(R.string.locked_checking))
    } else {
        Notice(status.text, status.tone, icon = if (status.tone == Tone.INFO) Icons.Filled.Info else Icons.Filled.Warning)
    }
    // Until the check answers, the device may be active or unknown to the
    // server, and neither needs an approval.
    if (status?.approval == true) ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.locked_approval_code), style = MaterialTheme.typography.bodyMedium)
            Grouped(code, Modifier.testTag("approval-code"))
            QrCode(link, stringResource(R.string.locked_approval_qr), tag = "approval-qr")
            OutlinedButton(onClick = onCheckAgain, modifier = Modifier.fillMaxWidth().testTag("check-again")) {
                Text(stringResource(R.string.action_check_again))
            }
            Text(stringResource(R.string.locked_fingerprint), style = MaterialTheme.typography.bodyMedium)
            Grouped(fingerprint, Modifier.testTag("fingerprint"))
            Text(stringResource(R.string.locked_approve), style = MaterialTheme.typography.bodyMedium)
            Text(
                command,
                modifier = Modifier.testTag("approve"),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
    if (tier != null) TierNotice(tier)
    Button(
        onClick = onUnlock,
        enabled = status?.canUnlock == true,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
        Text(stringResource(R.string.action_unlock))
    }
    ResetButton(onReset)
}

/**
 * The locked screen with only store files to open: no approval to show.
 * A server device whose session ended offers its sign-in through
 * [onSignIn]; one whose join failed names why in [deviceProblem],
 * offers the join again through [onJoin] and forgetting the device
 * through [onForget].
 */
@Composable
fun FilesLockedScreen(
    tier: Tier?,
    onUnlock: () -> Unit,
    onSignIn: (() -> Unit)? = null,
    deviceProblem: String? = null,
    onJoin: (() -> Unit)? = null,
    onForget: (() -> Unit)? = null,
    onReset: () -> Unit,
) = Page(title = null) {
    Hero(stringResource(R.string.locked_title), stringResource(R.string.files_locked_explanation))
    if (tier != null) TierNotice(tier)
    Button(onClick = onUnlock, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
        Text(stringResource(R.string.action_unlock))
    }
    ServerProblem(deviceProblem, onSignIn, onJoin, onForget)
    ResetButton(onReset)
}

/**
 * What a server device that is not usable shows: why, in [deviceProblem],
 * its sign-in through [onSignIn], another attempt through [onRetry], and
 * forgetting the device through [onForget] after a confirmation, which
 * keeps the keys and the store files.
 */
@Composable
private fun ServerProblem(
    deviceProblem: String?,
    onSignIn: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onForget: (() -> Unit)?,
) {
    if (deviceProblem != null) Notice(stringResource(R.string.stores_device_problem, deviceProblem), Tone.WARNING, Icons.Filled.Warning)
    if (onSignIn != null) {
        OutlinedButton(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_sign_in)) }
    }
    if (onRetry != null) {
        OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_retry)) }
    }
    if (onForget != null) {
        var confirming by remember { mutableStateOf(false) }
        TextButton(onClick = { confirming = true }, modifier = Modifier.fillMaxWidth().testTag("forget-server")) {
            Text(stringResource(R.string.action_forget_server))
        }
        if (confirming) {
            ConfirmDialog(
                stringResource(R.string.forget_server_title),
                stringResource(R.string.forget_server_explanation),
                stringResource(R.string.action_forget_server),
                onConfirm = {
                    confirming = false
                    onForget()
                },
                onDismiss = { confirming = false },
            )
        }
    }
}

/** Where this phone keeps, or will keep, the device keys. */
@Composable
private fun TierNotice(tier: Tier) =
    Notice(stringResource(if (tier == Tier.HARDWARE) R.string.tier_hardware else R.string.tier_sealed), icon = Icons.Filled.Lock)

@Composable
private fun ResetButton(onReset: () -> Unit) = TextButton(
    onClick = onReset,
    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
    modifier = Modifier.fillMaxWidth(),
) { Text(stringResource(R.string.action_reset)) }

@Composable
fun StoresScreen(
    stores: List<StoreRow>,
    offline: Boolean,
    autofill: AutofillStep?,
    unlockChoices: List<Int>,
    unlockSeconds: Int,
    onChooseUnlock: (Int) -> Unit,
    onOpen: (StoreView) -> Unit,
    onAutofill: (AutofillStep) -> Unit,
    onLock: () -> Unit,
    deviceProblem: String? = null,
    outdated: String? = null,
    keyMove: List<String> = emptyList(),
    canConnect: Boolean = false,
    onSignUp: (() -> Unit)? = null,
    onSignIn: (() -> Unit)? = null,
    onRetryRestore: (() -> Unit)? = null,
    onRetryJoin: (() -> Unit)? = null,
    onForgetServer: (() -> Unit)? = null,
    onAddFile: () -> Unit = {},
    onConnect: () -> Unit = {},
    problem: String? = null,
    onCreateFile: () -> Unit = {},
    onRetry: (StoreView) -> Unit = {},
    onRemove: (row: StoreRow, delete: Boolean) -> Unit = { _, _ -> },
    onThisPhone: () -> Unit = {},
    onAddRepository: () -> Unit = {},
    onSync: (String) -> Unit = {},
    onImport: () -> Unit = {},
    onExport: () -> Unit = {},
    onOrganization: (() -> Unit)? = null,
    report: OrgChangeReport? = null,
    onDismissReport: () -> Unit = {},
    pending: List<PendingRow> = emptyList(),
    approvalNotice: String? = null,
    onApprovePending: (String) -> Unit = {},
    onRefusePending: (String) -> Unit = {},
    onAudit: (() -> Unit)? = null,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Page(
        title = stringResource(R.string.stores_title),
        actions = {
            if (onOrganization != null) {
                IconButton(onClick = onOrganization, modifier = Modifier.testTag("organization")) {
                    Icon(painterResource(R.drawable.ic_groups), contentDescription = stringResource(R.string.action_organization))
                }
            }
            IconButton(onClick = onThisPhone, modifier = Modifier.testTag("this-phone")) { SmartphoneIcon() }
            IconButton(onClick = onLock) { Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.action_lock)) }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("stores-menu")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_import_google)) },
                        onClick = {
                            menu = false
                            onImport()
                        },
                        modifier = Modifier.testTag("import-google"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_export_google)) },
                        onClick = {
                            menu = false
                            onExport()
                        },
                        modifier = Modifier.testTag("export-google"),
                    )
                    if (onAudit != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.audit_title)) },
                            onClick = {
                                menu = false
                                onAudit()
                            },
                            modifier = Modifier.testTag("audit-log"),
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            val label = stringResource(R.string.action_add_store)
            ExtendedFloatingActionButton(
                onClick = { adding = true },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                // The button carries the name itself, so the label reads once.
                text = { Text(label, Modifier.clearAndSetSemantics {}) },
                modifier = Modifier.testTag("add-store").semantics { contentDescription = label },
            )
        },
    ) {
        if (report != null) ChangeReport(report, onDismissReport)
        if (approvalNotice != null) Notice(approvalNotice, icon = Icons.Filled.Info)
        PendingDevicesCard(pending, onApprovePending, onRefusePending)
        if (offline) Notice(stringResource(R.string.offline_notice), Tone.WARNING, Icons.Filled.Warning)
        if (outdated != null) Notice(stringResource(R.string.policy_outdated, outdated), Tone.WARNING, Icons.Filled.Warning)
        keyMove.forEach { Notice(it, Tone.INFO, Icons.Filled.Info) }
        ServerProblem(deviceProblem, onSignIn, onRetryRestore ?: onRetryJoin, onForgetServer)
        if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
        var removing by remember { mutableStateOf<StoreRow?>(null) }
        var deleting by remember { mutableStateOf<StoreRow?>(null) }
        if (stores.isEmpty()) {
            Text(
                stringResource(R.string.stores_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Card(Modifier.fillMaxWidth()) {
                stores.forEachIndexed { index, store ->
                    if (index > 0) HorizontalDivider()
                    val view = store.view
                    ListItem(
                        headlineContent = { Text(store.label) },
                        supportingContent = when {
                            store.hostKeyChanged -> ({ Text(stringResource(R.string.stores_host_key_changed), color = MaterialTheme.colorScheme.error) })
                            store.problem != null -> ({ Text(store.problem, color = MaterialTheme.colorScheme.error) })
                            store.waiting -> ({ Text(stringResource(R.string.stores_waiting)) })
                            store.unsaved -> ({ Text(stringResource(R.string.stores_unsaved), color = MaterialTheme.colorScheme.error) })
                            store.repository -> ({ Text(stringResource(R.string.stores_repository)) })
                            store.file -> ({ Text(stringResource(R.string.stores_file)) })
                            else -> null
                        },
                        leadingContent = { Monogram(store.label) },
                        trailingContent = if (store.fileId != null) {
                            {
                                Row {
                                    if (store.unsaved && view != null) {
                                        IconButton(onClick = { onRetry(view) }, modifier = Modifier.testTag("retry-${store.label}")) {
                                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.action_retry))
                                        }
                                    }
                                    IconButton(onClick = { removing = store }, modifier = Modifier.testTag("remove-${store.label}")) {
                                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_remove))
                                    }
                                }
                            }
                        } else {
                            null
                        },
                        modifier = when {
                            view != null -> Modifier.clickable { onOpen(view) }
                            store.repository && store.fileId != null -> Modifier.clickable { onSync(store.fileId) }
                            else -> Modifier
                        },
                    )
                }
            }
        }
        removing?.let { row ->
            AlertDialog(
                onDismissRequest = { removing = null },
                title = { Text(stringResource(R.string.remove_file_title, row.label)) },
                text = { Text(stringResource(if (row.repository) R.string.remove_repository_message else R.string.remove_file_message)) },
                confirmButton = {
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = {
                            removing = null
                            onRemove(row, false)
                        }) { Text(stringResource(R.string.action_remove_from_app)) }
                        // The file in a repository stays with the repository's other history.
                        if (!row.repository) {
                            TextButton(
                                onClick = {
                                    removing = null
                                    deleting = row
                                },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) { Text(stringResource(R.string.action_delete_file)) }
                        }
                        TextButton(onClick = { removing = null }) { Text(stringResource(android.R.string.cancel)) }
                    }
                },
            )
        }
        deleting?.let { row ->
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text(stringResource(R.string.delete_file_title, row.label)) },
                text = { Text(stringResource(R.string.delete_file_message)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            deleting = null
                            onRemove(row, true)
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.action_delete)) }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) } },
            )
        }
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle(stringResource(R.string.unlock_period))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (seconds in unlockChoices) {
                        FilterChip(
                            selected = seconds == unlockSeconds,
                            onClick = { onChooseUnlock(seconds) },
                            label = { Text(unlockLabel(seconds)) },
                        )
                    }
                }
            }
        }
        if (autofill != null) {
            ElevatedCard(Modifier.fillMaxWidth().testTag("autofill-step")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(autofillStepText(autofill), style = MaterialTheme.typography.bodyMedium)
                    FilledTonalButton(onClick = { onAutofill(autofill) }) { Text(autofillStepAction(autofill)) }
                }
            }
        }
        if (adding) {
            AddStoreSheet(
                canConnect = canConnect,
                onConnect = onConnect,
                onAddRepository = onAddRepository,
                onOpenFile = onAddFile,
                onCreateFile = onCreateFile,
                onDismiss = { adding = false },
                onSignUp = onSignUp,
            )
        }
    }
}

@Composable
private fun autofillStepText(step: AutofillStep): String = stringResource(
    when (step) {
        is AutofillStep.ChooseService -> if (step.another) R.string.autofill_another else R.string.autofill_missing
        is AutofillStep.ChromeSettings -> R.string.import_chrome_settings
    },
)

@Composable
private fun autofillStepAction(step: AutofillStep): String = stringResource(
    when (step) {
        is AutofillStep.ChooseService -> R.string.action_autofill
        is AutofillStep.ChromeSettings -> R.string.action_chrome_settings
    },
)

/**
 * Whether pasejo fills logins: the autofill service first, then, unless
 * the phone forbids autofill services, whether Chrome hands its forms to
 * the service, each with the button to the screen that changes it.
 */
@Composable
fun AutofillSection(status: AutofillStatus, onChooseService: () -> Unit, onChromeSettings: (String) -> Unit) =
    Column(Modifier.testTag("autofill-status"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.this_phone_autofill))
        when (val service = status.service) {
            ServiceStatus.Active -> Notice(stringResource(R.string.import_autofill_set), icon = Icons.Filled.CheckCircle)
            ServiceStatus.Unsupported -> Notice(stringResource(R.string.autofill_unsupported), Tone.WARNING, Icons.Filled.Info)
            is ServiceStatus.Missing -> {
                Notice(stringResource(if (service.another) R.string.autofill_another else R.string.autofill_missing), Tone.WARNING, Icons.Filled.Warning)
                FilledTonalButton(onClick = onChooseService, modifier = Modifier.testTag("choose-autofill")) {
                    Text(stringResource(R.string.action_autofill))
                }
            }
        }
        if (status.service == ServiceStatus.Unsupported) return@Column
        when (val chrome = status.chrome) {
            ChromeStatus.Absent -> Unit
            ChromeStatus.Forwards -> Notice(stringResource(R.string.chrome_forwards), icon = Icons.Filled.CheckCircle)
            is ChromeStatus.Google -> {
                Notice(stringResource(R.string.import_chrome_settings), Tone.WARNING, Icons.Filled.Warning)
                ChromeButton { onChromeSettings(chrome.packageName) }
            }
            is ChromeStatus.Unknown -> {
                Notice(stringResource(R.string.chrome_unknown), icon = Icons.Filled.Info)
                ChromeButton { onChromeSettings(chrome.packageName) }
            }
        }
    }

@Composable
private fun ChromeButton(onClick: () -> Unit) = OutlinedButton(onClick = onClick, modifier = Modifier.testTag("chrome-settings")) {
    Text(stringResource(R.string.action_chrome_settings))
}

@Composable
private fun unlockLabel(seconds: Int): String =
    if (seconds % 60 == 0) stringResource(R.string.unlock_minutes, seconds / 60) else stringResource(R.string.unlock_seconds, seconds)

/**
 * Why a store is read-only, or why its last change did not write; a store
 * file's unsaved edits can be saved again, while a server's store has
 * nothing waiting.
 */
@Composable
private fun EditNotices(edits: Edits, saveProblem: String?, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val readOnly = when (edits) {
        is Edits.ReadOnly -> stringResource(R.string.store_read_only, edits.recipient)
        Edits.Offline -> stringResource(R.string.write_offline)
        Edits.NoGrant -> stringResource(R.string.write_read_only)
        is Edits.Outdated -> stringResource(R.string.write_outdated, edits.minimum)
        Edits.None, Edits.Allowed, Edits.Commits -> null
    }
    if (readOnly == null && saveProblem == null) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (readOnly != null) Notice(readOnly, icon = Icons.Filled.Lock)
        if (saveProblem != null) {
            Notice(saveProblem, Tone.ERROR, Icons.Filled.Warning)
            if (edits.file) OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
        }
    }
}

@Composable
fun EntriesScreen(
    store: StoreView,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    edits: Edits = Edits.None,
    saveProblem: String? = null,
    onAdd: () -> Unit = {},
    onRetry: () -> Unit = {},
    onRecipients: () -> Unit = {},
    repository: Boolean = false,
    waiting: Boolean = false,
    onSync: () -> Unit = {},
    transferred: String? = null,
) = Page(
    title = store.label,
    onBack = onBack,
    scroll = false,
    actions = {
        if (repository) {
            IconButton(onClick = onSync, modifier = Modifier.testTag("open-sync")) {
                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.action_sync))
            }
        }
        if (edits.file) {
            IconButton(onClick = onRecipients) {
                Icon(Icons.Filled.Person, contentDescription = stringResource(R.string.action_recipients))
            }
        }
        if (edits.writable) {
            IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.action_add_secret)) }
        }
    },
) {
    var query by rememberSaveable { mutableStateOf("") }
    if (waiting) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) { Notice(stringResource(R.string.sync_waiting), icon = Icons.Filled.Info) }
    }
    if (transferred != null) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) { Notice(transferred, icon = Icons.Filled.Info) }
    }
    EditNotices(edits, saveProblem, onRetry, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        label = { Text(stringResource(R.string.entries_filter)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).testTag("filter"),
    )
    LazyColumn(Modifier.fillMaxSize()) {
        items(entryNames(store, query)) { name ->
            ListItem(
                headlineContent = { Text(name) },
                leadingContent = { Monogram(name.substringAfterLast('/')) },
                modifier = Modifier.clickable { onOpen(name) },
            )
        }
    }
}

@Composable
fun EntryScreen(
    name: String,
    secret: Boolean,
    otp: Boolean,
    allowCopy: Boolean,
    value: Shown,
    code: Shown,
    onReveal: () -> Unit,
    onCopyPassword: () -> Unit,
    onShowCode: () -> Unit,
    onCopyCode: () -> Unit,
    onBack: () -> Unit,
    edits: Edits = Edits.None,
    hotp: Boolean = false,
    saveProblem: String? = null,
    onNextCode: () -> Unit = {},
    onEdit: () -> Unit = {},
    onRename: (String) -> Unit = {},
    onRemove: () -> Unit = {},
    onRetry: () -> Unit = {},
    waiting: Boolean = false,
    transferred: String? = null,
    onCopyTo: (() -> Unit)? = null,
    onMoveTo: (() -> Unit)? = null,
) = Page(title = name, onBack = onBack) {
    var renaming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    if (waiting) Notice(stringResource(R.string.sync_waiting), icon = Icons.Filled.Info)
    if (transferred != null) Notice(transferred, icon = Icons.Filled.Info)
    EditNotices(edits, saveProblem, onRetry)
    if (secret) {
        ValueCard(R.string.entry_secret, value, "value") {
            FilledTonalButton(onClick = onReveal) { Text(stringResource(R.string.action_reveal)) }
            if (allowCopy) OutlinedButton(onClick = onCopyPassword) { Text(stringResource(R.string.action_copy_password)) }
        }
        if (edits.writable) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onEdit) { Text(stringResource(R.string.action_edit)) }
                OutlinedButton(onClick = { renaming = true }) { Text(stringResource(R.string.action_rename)) }
                TextButton(
                    onClick = { removing = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.action_remove)) }
            }
        }
    }
    if (otp) {
        ValueCard(R.string.entry_otp, code, "code") {
            if (hotp) {
                FilledTonalButton(onClick = onNextCode) { Text(stringResource(R.string.action_next_code)) }
            } else {
                FilledTonalButton(onClick = onShowCode) { Text(stringResource(R.string.action_show_code)) }
                if (allowCopy) OutlinedButton(onClick = onCopyCode) { Text(stringResource(R.string.action_copy_code)) }
            }
        }
    }
    if (onCopyTo != null || onMoveTo != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onCopyTo != null) OutlinedButton(onClick = onCopyTo) { Text(stringResource(R.string.action_copy_to)) }
            if (onMoveTo != null) OutlinedButton(onClick = onMoveTo) { Text(stringResource(R.string.action_move_to)) }
        }
    }
    if (renaming) {
        RenameDialog(name, keepsOtp = otp, onRename = {
            renaming = false
            onRename(it)
        }) { renaming = false }
    }
    if (removing) {
        ConfirmDialog(
            title = stringResource(R.string.remove_secret_title, name),
            text = stringResource(R.string.remove_secret_message),
            confirm = stringResource(R.string.action_remove),
            onConfirm = {
                removing = false
                onRemove()
            },
            onDismiss = { removing = false },
        )
    }
}

/**
 * Asks for a secret's new name. A one-time password of the same name
 * ([keepsOtp]) stays where it is, and autofill attaches a code only to the
 * login of its name, so the dialog says that the two part.
 */
@Composable
private fun RenameDialog(name: String, keepsOtp: Boolean, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var to by remember { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_title, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = to,
                    onValueChange = { to = it },
                    label = { Text(stringResource(R.string.edit_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    modifier = Modifier.testTag("rename-name"),
                )
                if (keepsOtp) {
                    Text(
                        stringResource(R.string.rename_otp_stays, name),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("rename-otp-stays"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onRename(to) }, enabled = to.isNotBlank() && to.trim() != name) {
                Text(stringResource(R.string.action_rename))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/**
 * The form for a new secret or a secret's new value, with a password
 * generator whose options start from [defaults]. The value lives only in
 * this composition and the model's draft, never in saved instance state,
 * which the system may write to storage; a generated password arrives as
 * a new [value] and shows in the value field.
 */
@Composable
fun EditSecretScreen(
    name: String,
    value: String,
    new: Boolean,
    defaults: PasswordOptions,
    saveProblem: String?,
    onSave: (name: String, value: String) -> Unit,
    onBack: () -> Unit,
    allowCopy: Boolean = true,
    generateProblem: String? = null,
    onGenerate: (name: String, value: String, options: PasswordOptions) -> Unit = { _, _, _ -> },
) = Page(title = if (new) stringResource(R.string.edit_title_new) else name, onBack = onBack) {
    var nameValue by remember(name) { mutableStateOf(name) }
    var secretValue by remember(value) { mutableStateOf(value) }
    var options by remember(defaults) { mutableStateOf(defaults) }
    if (saveProblem != null) Notice(saveProblem, Tone.ERROR, Icons.Filled.Warning)
    if (new) {
        OutlinedTextField(
            value = nameValue,
            onValueChange = { nameValue = it },
            label = { Text(stringResource(R.string.edit_name)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("edit-name"),
        )
    }
    NoCopy(forbidden = !allowCopy) {
        OutlinedTextField(
            value = secretValue,
            onValueChange = { secretValue = it },
            label = { Text(stringResource(R.string.entry_secret)) },
            supportingText = { Text(stringResource(R.string.edit_value_hint)) },
            minLines = 4,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth().testTag("edit-value"),
        )
    }
    PasswordGenerator(options, generateProblem, onChange = { options = it }) { onGenerate(nameValue, secretValue, options) }
    Button(
        onClick = { onSave(nameValue, secretValue) },
        enabled = nameValue.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.action_save)) }
}

/** The password generator's options and its Generate action. */
@Composable
private fun PasswordGenerator(
    options: PasswordOptions,
    problem: String?,
    onChange: (PasswordOptions) -> Unit,
    onGenerate: () -> Unit,
) = ElevatedCard(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.generate_title))
        Text(stringResource(R.string.generate_explanation), style = MaterialTheme.typography.bodySmall)
        if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
        val length = options.length.toInt()
        Text(stringResource(R.string.generate_length, length), style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = length.coerceIn(PASSWORD_LENGTHS).toFloat(),
            onValueChange = { onChange(options.copy(length = it.toInt().toUInt())) },
            valueRange = PASSWORD_LENGTHS.first.toFloat()..PASSWORD_LENGTHS.last.toFloat(),
            steps = PASSWORD_LENGTHS.last - PASSWORD_LENGTHS.first - 1,
            modifier = Modifier.fillMaxWidth().testTag("generate-length"),
        )
        Toggle(R.string.generate_symbols, options.symbols, "generate-symbols") { onChange(options.copy(symbols = it)) }
        Toggle(R.string.generate_numbers, options.numbers, "generate-numbers") { onChange(options.copy(numbers = it)) }
        Toggle(R.string.generate_uppercase, options.uppercaseLetters, "generate-uppercase") { onChange(options.copy(uppercaseLetters = it)) }
        Toggle(R.string.generate_lowercase, options.lowercaseLetters, "generate-lowercase") { onChange(options.copy(lowercaseLetters = it)) }
        Toggle(R.string.generate_spaces, options.spaces, "generate-spaces") { onChange(options.copy(spaces = it)) }
        Toggle(R.string.generate_exclude_similar, options.excludeSimilarCharacters, "generate-exclude-similar") {
            onChange(options.copy(excludeSimilarCharacters = it))
        }
        FilledTonalButton(onClick = onGenerate, modifier = Modifier.testTag("generate")) { Text(stringResource(R.string.action_generate)) }
    }
}

/** One option of the password generator: its label and a switch, toggled together as one control. */
@Composable
private fun Toggle(label: Int, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
) {
    Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    Switch(checked = checked, onCheckedChange = null)
}

/** The entries the store file and this phone changed differently, by kind, with the ways on. */
@Composable
fun ConflictsScreen(
    label: String,
    conflicts: List<FileConflict>,
    problem: String?,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    onBack: () -> Unit,
) = Page(title = label, onBack = onBack) {
    Hero(stringResource(R.string.conflicts_title), stringResource(R.string.conflicts_explanation))
    if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
    Card(Modifier.fillMaxWidth()) {
        conflicts.forEachIndexed { index, conflict ->
            if (index > 0) HorizontalDivider()
            ListItem(headlineContent = { Text(stringResource(conflictText(conflict.kind), conflict.name)) })
        }
    }
    OutlinedButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_retry)) }
    Button(
        onClick = onDiscard,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.action_discard)) }
}

@Composable
private fun ValueCard(title: Int, shown: Shown, tag: String, buttons: @Composable () -> Unit) =
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle(stringResource(title))
            val modifier = Modifier.testTag(tag)
            when (shown) {
                Shown.Hidden -> Text(stringResource(R.string.entry_hidden), modifier, style = MaterialTheme.typography.titleLarge)
                is Shown.Value -> Text(shown.text, modifier, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                is Shown.Message -> Text(shown.text, modifier, style = MaterialTheme.typography.bodyMedium)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
        }
    }

/**
 * A one-time code counting down from [remainingSeconds], which calls
 * [onExpired] once the code is no longer valid. Each fetch passes a new
 * [generation], so a fetch that returns the same code restarts the count.
 */
@Composable
fun countdown(code: String, remainingSeconds: Long, generation: Int, onExpired: () -> Unit): String {
    var left by remember(generation) { mutableIntStateOf(remainingSeconds.toInt().coerceAtLeast(1)) }
    LaunchedEffect(generation) {
        while (left > 0) {
            delay(1_000)
            left--
        }
        onExpired()
    }
    return stringResource(R.string.entry_code, code.chunked(3).joinToString(" "), left)
}

@Composable
fun FailedScreen(message: String, action: String, onAction: () -> Unit, onReset: (() -> Unit)? = null) = Page(title = null) {
    Hero(stringResource(R.string.error_title))
    Notice(message, Tone.ERROR, Icons.Filled.Warning)
    Button(onClick = onAction, modifier = Modifier.fillMaxWidth()) { Text(action) }
    if (onReset != null) ResetButton(onReset)
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
)

/** A notice with a single button that acknowledges it. */
@Composable
fun NoticeDialog(title: String, text: String, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("notice-ok")) { Text(stringResource(android.R.string.ok)) } },
)

@Composable
fun FillMessageScreen(text: String, onCancel: () -> Unit) = Page(title = null) {
    Hero(stringResource(R.string.fill_title), text)
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(android.R.string.cancel)) }
}

@Composable
fun FillPickerScreen(
    request: String,
    offline: Boolean,
    notice: String? = null,
    matches: List<FillMatch>,
    lookalikes: List<String>,
    onChoose: (FillMatch) -> Unit,
    onCancel: () -> Unit,
) = Page(title = stringResource(R.string.fill_title), onBack = onCancel) {
    Text(request, style = MaterialTheme.typography.titleMedium)
    if (offline) Notice(stringResource(R.string.offline_notice), Tone.WARNING, Icons.Filled.Warning)
    if (notice != null) Notice(notice, Tone.WARNING, Icons.Filled.Warning)
    if (matches.isEmpty()) {
        if (lookalikes.isNotEmpty()) {
            Notice(stringResource(R.string.fill_lookalikes, lookalikes.joinToString(", ")), Tone.ERROR, Icons.Filled.Warning)
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.fill_no_matches), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        Card(Modifier.fillMaxWidth()) {
            matches.forEachIndexed { index, match ->
                if (index > 0) HorizontalDivider()
                ListItem(
                    headlineContent = { Text(match.name) },
                    supportingContent = { Text(matchDetail(match)) },
                    leadingContent = { Monogram(match.name.substringAfterLast('/')) },
                    modifier = Modifier.clickable { onChoose(match) },
                )
            }
        }
    }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(android.R.string.cancel)) }
}

private const val APP_URL_PREFIX = "androidapp://"

@Composable
fun SaveMessageScreen(text: String, onCancel: () -> Unit) = Page(title = null) {
    Hero(stringResource(R.string.save_title), text)
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(android.R.string.cancel)) }
}

/**
 * Where a login from autofill goes: the store file, chosen among
 * `stores`, and the secret's name; the username and the address show
 * what the secret will hold. The password stays hidden.
 */
@Composable
fun SaveScreen(
    stores: List<StoreView>,
    store: String,
    name: String,
    username: String,
    url: String,
    problem: String?,
    onChoose: (String) -> Unit,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
    certificates: List<String> = emptyList(),
) = Page(title = stringResource(R.string.save_title), onBack = onCancel) {
    var nameValue by remember(name) { mutableStateOf(name) }
    if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
    val app = url.removePrefix(APP_URL_PREFIX).takeIf { it != url }
    val target = if (app != null) stringResource(R.string.fill_for_app, app) else stringResource(R.string.fill_for_site, url)
    Text(target, style = MaterialTheme.typography.titleMedium)
    ListItem(
        headlineContent = { Text(username.ifEmpty { stringResource(R.string.save_no_username) }, modifier = Modifier.testTag("save-username")) },
        overlineContent = { Text(stringResource(R.string.save_username)) },
        leadingContent = { Icon(Icons.Filled.Person, contentDescription = null) },
    )
    for (certificate in certificates) {
        ListItem(
            headlineContent = {
                Text(certificate, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("save-certificate"))
            },
            overlineContent = { Text(stringResource(R.string.save_certificate)) },
            leadingContent = { Icon(Icons.Filled.Lock, contentDescription = null) },
        )
    }
    OutlinedTextField(
        value = nameValue,
        onValueChange = { nameValue = it },
        label = { Text(stringResource(R.string.edit_name)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().testTag("save-name"),
    )
    SectionTitle(stringResource(R.string.save_store))
    Card(Modifier.fillMaxWidth()) {
        stores.forEachIndexed { index, open ->
            if (index > 0) HorizontalDivider()
            ListItem(
                headlineContent = { Text(open.label) },
                leadingContent = { RadioButton(selected = open.id == store, onClick = null) },
                modifier = Modifier.selectable(selected = open.id == store, role = Role.RadioButton) { onChoose(open.id) },
            )
        }
    }
    Button(
        onClick = { onSave(nameValue) },
        enabled = nameValue.isNotBlank(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.action_save)) }
    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(android.R.string.cancel)) }
}
