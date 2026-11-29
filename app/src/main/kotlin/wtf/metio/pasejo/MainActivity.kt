// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.PasswordOptions

/**
 * The app's one activity: the way in (a server device or a store file),
 * set-up, sign-in, enrollment, unlock, then the stores, their entries and
 * one entry at a time. [MainModel] decides what it
 * shows; the activity supplies the platform.
 */
class MainActivity : ComponentActivity() {
    private val app get() = application as PasejoApp
    private var ui by mutableStateOf(MainUi())
    private var confirmingReset by mutableStateOf(false)
    private lateinit var model: MainModel

    // The picker grants access to the one document chosen; keeping it lets
    // the app read the document again at every unlock.
    private val chooseFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val label = try {
            Documents.keep(contentResolver, uri)
            Documents.name(contentResolver, uri)
        } catch (error: Exception) {
            return@registerForActivityResult model.fileRefused(error)
        }
        model.fileChosen(uri.toString(), label)
    }

    // The picker creates the document and grants access to it; keeping that
    // access lets the app write it now and read it at every unlock.
    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@registerForActivityResult model.documentCancelled()
        val name = try {
            Documents.keep(contentResolver, uri)
            Documents.name(contentResolver, uri)
        } catch (error: Exception) {
            return@registerForActivityResult model.createRefused(uri.toString(), error)
        }
        model.documentCreated(uri.toString(), name)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        secure()
        model = MainModel(Environment()) { ui = it }
        setContent { PasejoTheme { Content() } }
        handleRedirect(intent)
        model.render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleRedirect(intent)
    }

    override fun onResume() {
        super.onResume()
        app.onChange = model::render
        model.render()
    }

    override fun onPause() {
        super.onPause()
        app.onChange = null
        model.hide()
    }

    @Composable
    private fun Content() {
        val ui = ui
        BackHandler(enabled = ui.navigable) { model.back() }
        when (val current = ui.route) {
            is Route.Busy -> Busy(current.text)
            // A failure can come from values that never work, such as a
            // mistyped organization, so the way back to set-up stays open.
            is Route.Failed -> FailedScreen(current.message, stringResource(R.string.action_retry), model::render) {
                confirmingReset = true
            }
            is Route.RestoreFailed -> FailedScreen(
                stringResource(R.string.restore_failed, current.reason),
                stringResource(R.string.action_retry),
                onAction = model::retryRestore,
            ) { confirmingReset = true }
            Route.Welcome -> WelcomeScreen(
                onConnect = model::connect,
                onOpenFile = model::addFile,
                onCreateFile = model::newFile,
                onAddRepository = model::addRepository,
            )
            is Route.AddRepository -> AddRepositoryScreen(
                current,
                onSubmit = model::submitRepository,
                onEdit = model::editRepository,
                onConnect = model::connectRepository,
                onConfirm = model::confirmHostKey,
                onReject = model::rejectHostKey,
                onCancel = model::cancelRepository,
                onCopy = { Clipboard.copy(this, CLIP_LABEL, it) },
                onBack = model::back,
            )
            is Route.Sync -> SyncScreen(
                current,
                onSyncNow = model::syncNow,
                onTrust = model::trustHostKey,
                onCopy = { Clipboard.copy(this, CLIP_LABEL, it) },
                onBack = model::back,
            )
            is Route.CreateFile -> CreateFileScreen(current.label, current.problem, onChoose = model::chooseLocation, onBack = model::back)
            is Route.AddFile -> AddFileScreen(
                current.recipient,
                current.command,
                current.problem,
                onCopy = { Clipboard.copy(this, CLIP_LABEL, it) },
                onChoose = { chooseFile.launch(arrayOf("*/*")) },
                onBack = model::back,
            )
            is Route.FilesLocked -> FilesLockedScreen(current.tier, model::unlock) { confirmingReset = true }
            is Route.Setup -> SetupScreen(current.server, current.org, current.genesis, current.checkpoint, current.tier, model::create)
            is Route.SignIn -> SignInScreen(current.server, model::signIn) { confirmingReset = true }
            is Route.Locked -> LockedScreen(current.fingerprint, current.command, current.tier, ui.lockStatus, model::unlock) {
                confirmingReset = true
            }
            is Route.Stores -> StoresScreen(
                current.stores,
                current.offline,
                current.offerAutofill,
                current.unlockChoices,
                current.unlockSeconds,
                onChooseUnlock = model::chooseUnlock,
                onOpen = model::openStore,
                onAutofill = ::offerAutofill,
                onLock = model::lock,
                deviceProblem = current.deviceProblem,
                canConnect = current.canConnect,
                onAddFile = model::addFile,
                onConnect = model::connect,
                problem = current.problem,
                onRetry = model::retrySave,
                onRemove = model::removeFile,
                onCreateFile = model::newFile,
                onThisPhone = model::openPhone,
                onAddRepository = model::addRepository,
                onSync = model::openSync,
            )
            is Route.ThisPhone -> ThisPhoneScreen(
                current.recipient,
                current.deviceName,
                current.command,
                onCopy = { Clipboard.copy(this, CLIP_LABEL, it) },
                onBack = model::back,
                repositories = current.repositories,
                onRepository = model::openSync,
            )
            is Route.Entries -> EntriesScreen(
                current.store,
                onOpen = model::openEntry,
                onBack = model::back,
                edits = current.edits,
                saveProblem = current.saveProblem,
                onAdd = model::addSecret,
                onRetry = { model.retrySave(current.store) },
                onRecipients = model::openRecipients,
                repository = current.repository,
                waiting = current.waiting,
                onSync = model::openSync,
            )
            is Route.Recipients -> RecipientsScreen(
                current.store.label,
                current.recipients,
                current.edits,
                current.saveProblem,
                current.command,
                onCopy = { Clipboard.copy(this, CLIP_LABEL, it) },
                onAdd = model::addRecipient,
                onRemove = { model.removeRecipient(current.store, it.publicKey) },
                onRetry = { model.retrySave(current.store) },
                onBack = model::back,
            )
            is Route.AddRecipient -> AddRecipientScreen(
                current.name,
                current.publicKey,
                current.problem,
                onSave = model::saveRecipient,
                onBack = model::back,
            )
            is Route.EditSecret -> EditSecretScreen(
                current.name,
                current.value,
                current.new,
                current.defaults,
                current.saveProblem,
                onSave = model::saveSecret,
                onBack = model::back,
                generateProblem = current.generateProblem,
                onGenerate = model::generatePassword,
            )
            is Route.Conflicts -> ConflictsScreen(
                current.store.label,
                current.conflicts,
                current.problem,
                onRetry = { model.retrySave(current.store) },
                onDiscard = { model.discardEdits(current.store) },
                onBack = model::back,
            )
            is Route.Entry -> {
                val live = ui.liveCode
                EntryScreen(
                    name = current.name,
                    secret = current.name in current.store.secrets,
                    otp = current.name in current.store.otp,
                    allowCopy = current.allowCopy,
                    value = ui.value,
                    code = if (live == null) {
                        ui.code
                    } else {
                        Shown.Value(countdown(live.code, live.remainingSeconds.toLong(), ui.codeGeneration, model::nextCode))
                    },
                    onReveal = { model.reveal(current.store, current.name) },
                    onCopyPassword = { model.copyPassword(current.store, current.name) },
                    onShowCode = { model.showCode(current.store, current.name) },
                    onCopyCode = { model.copyCode(current.store, current.name) },
                    onBack = model::back,
                    edits = current.edits,
                    hotp = current.hotp,
                    saveProblem = current.saveProblem,
                    onNextCode = { model.nextHotp(current.store, current.name) },
                    onEdit = { model.editSecret(current.store, current.name) },
                    onRename = { model.renameSecret(current.store, current.name, it) },
                    onRemove = { model.removeSecret(current.store, current.name) },
                    onRetry = { model.retrySave(current.store) },
                    waiting = current.waiting,
                )
            }
        }
        if (confirmingReset) {
            ConfirmDialog(
                title = stringResource(R.string.reset_title),
                text = when {
                    app.device == null -> stringResource(R.string.reset_message_files)
                    app.vault.files.listed().isEmpty() -> stringResource(R.string.reset_message)
                    else -> stringResource(R.string.reset_message) + " " + stringResource(R.string.reset_message_files_kept)
                },
                confirm = stringResource(R.string.action_reset),
                onConfirm = {
                    confirmingReset = false
                    model.reset()
                },
                onDismiss = { confirmingReset = false },
            )
        }
    }

    private fun handleRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != REDIRECT_SCHEME) return
        setIntent(Intent(this, MainActivity::class.java))
        model.finishSignIn(data.toString())
    }

    private fun offerAutofill() = startActivity(
        Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(Uri.parse("package:$packageName")),
    )

    private inner class Environment : MainEnvironment {
        private val preferences get() = getSharedPreferences("setup", MODE_PRIVATE)

        override val requests: InFlight get() = app.requests
        override val device: DeviceInterface? get() = app.device
        override val vault: Vault get() = app.vault
        override val deviceName: String get() = Build.MODEL
        override fun createDocument(name: String) = createFile.launch(name)
        override fun ensureKeys() = app.ensureKeys()
        override fun recipient() = app.ageRecipient()
        override val locks: Int get() = app.locks
        override val restoreError: String? get() = app.restoreError
        override fun restore() = app.restore()
        override val managed: ManagedConfig get() = app.managed
        override val keyTier: Tier? get() = app.keys.tier
        override val supportedTier: Tier get() = app.supportedTier()
        override var chosenUnlockSeconds: Int
            get() = app.chosenUnlockSeconds
            set(seconds) {
                app.chosenUnlockSeconds = seconds
            }
        override var setup: SetupValues
            get() = preferences.run {
                SetupValues(
                    server = getString("server", null).orEmpty(),
                    org = getString("org", null).orEmpty(),
                    genesis = getString("genesis", null).orEmpty(),
                    checkpoint = getString("checkpoint", null).orEmpty(),
                )
            }
            set(values) {
                preferences.edit()
                    .putString("server", values.server)
                    .putString("org", values.org)
                    .putString("genesis", values.genesis)
                    .putString("checkpoint", values.checkpoint)
                    .apply()
            }

        override fun unlocked() = app.unlocked()
        override fun unlockSeconds() = app.unlockSeconds()
        override fun lock() = app.lock()
        override fun reset() = app.reset()
        override fun forgetServer() = app.forgetServer()
        override fun create(server: String): DeviceInterface = app.create(server)
        override fun save() = app.save()
        override fun opened() = app.opened(app.unlockSeconds())
        override fun copy(value: String) = Clipboard.copy(this@MainActivity, CLIP_LABEL, value)
        override fun text(id: Int, vararg args: Any) = getString(id, *args)
        override fun describe(error: Throwable) = this@MainActivity.describe(error)

        override fun autofillMissing(): Boolean {
            val autofill = getSystemService(AutofillManager::class.java)
            return autofill != null && autofill.isAutofillSupported && !autofill.hasEnabledAutofillServices()
        }

        override fun authenticate(done: (Result<() -> KeyAgreement>) -> Unit) = Unlocker.identity(this@MainActivity, done)

        // Results reach the model even after the activity is gone, so an
        // unlock that finishes after a rotation still starts its period.
        override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) = app.background(work, done)

        // A Custom Tab, or the browser where none supports it; the server
        // redirects to REDIRECT, which the browser hands back to this activity.
        override fun browse(url: String) = CustomTabsIntent.Builder().build().launchUrl(this@MainActivity, Uri.parse(url))

        override fun passwordDefaults() = wtf.metio.pasejo.core.passwordDefaults()
        override fun generatePassword(options: PasswordOptions) = wtf.metio.pasejo.core.generatePassword(options)

        override val deployKeys: DeployKeys get() = app.deployKeys
        override val pendingRepositories: PendingRepositories get() = app.pendingRepositories
        override fun sshHostKey(url: String) = wtf.metio.pasejo.git.sshHostKey(url)
        override fun sshPublicKey(seed: ByteArray, comment: String) = wtf.metio.pasejo.git.sshPublicKey(seed, comment)
        override fun now() = System.currentTimeMillis()
    }

    companion object {
        // The application id, so the release and the debug build each
        // receive only their own sign-ins.
        const val REDIRECT_SCHEME = BuildConfig.APPLICATION_ID
        const val REDIRECT = "$REDIRECT_SCHEME:/auth"
        private const val CLIP_LABEL = "pasejo"
    }
}
