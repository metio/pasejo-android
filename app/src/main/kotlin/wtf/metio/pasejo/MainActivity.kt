// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.booleanResource
import androidx.compose.ui.res.stringResource
import javax.crypto.Cipher
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.PasswordOptions
import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.ServerInfo
import wtf.metio.pasejo.core.TransferMode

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

    /** What the Chrome channels answered when the app last came to the front; read on the main thread only. */
    private var chrome: List<ChromeReading> = emptyList()

    /** The authentication prompt [confirm] shows, or showed last; closing one that was answered does nothing. */
    private var prompt: CancellationSignal? = null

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
        model.resume()
        readChrome()
    }

    /**
     * Asks the Chrome channels again, since the person may have changed
     * the setting while the app was in the background, and draws the
     * screen once they answered.
     */
    private fun readChrome() = AutofillSettings.readChrome(applicationContext) { readings ->
        if (!isDestroyed && readings != chrome) {
            chrome = readings
            model.render()
        }
    }

    private fun takeStep(step: AutofillStep) = when (step) {
        is AutofillStep.ChooseService -> AutofillSettings.chooseService(this)
        is AutofillStep.ChromeSettings -> AutofillSettings.openChrome(this, step.packageName)
    }

    override fun onPause() {
        super.onPause()
        app.onChange = null
        model.hide()
    }

    /**
     * Asks the person to authenticate for the change `subtitle` names. An
     * activity destroyed meanwhile closes the prompt and gives no answer, so
     * nothing is signed for a screen that is gone.
     */
    internal fun confirm(subtitle: Int, done: (Result<Unit>) -> Unit) {
        prompt = Unlocker.authenticate(this, cipher = null, subtitle = subtitle) { answer ->
            if (!isDestroyed) done(answer.map { })
        }
    }

    override fun onDestroy() {
        prompt?.cancel()
        super.onDestroy()
    }

    /** What the sections of the administration call, which is the same for each. */
    private val adminCalls by lazy {
        AdminCalls(
            onRefresh = model::refreshAdmin,
            onAsk = model::askAdmin,
            onConfirm = model::confirmAdmin,
            onDismiss = model::dismissAdmin,
            onDismissLost = model::dismissLost,
            onBack = model::back,
        )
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
                onMigrate = model::migrate,
                onSignUp = if (signUpAvailable) model::signUp else null,
            )
            is Route.Account -> AccountScreen(current.server, model::signUp, model::forgetServer)
            is Route.Choice -> ChoiceScreen(
                current,
                onFound = model::openFounding,
                onRequest = model::openFoundingRequest,
                onJoin = model::openJoin,
                onFinish = model::finishFounding,
                onStartOver = model::forgetServer,
                onBack = model::back,
            )
            is Route.FoundOrganization -> FoundOrganizationScreen(current, model::found, model::back)
            is Route.RequestFounding -> FoundingRequestScreen(current.note, current.maxNote, current.problem, model::sendFoundingRequest, model::back)
            is Route.JoinOrganization -> JoinOrganizationScreen(
                current,
                onEdit = model::editJoin,
                onPaste = model::pasteInvitation,
                onJoin = model::joinOrganization,
                onJoinWithout = model::joinWithoutInvitation,
                onStartOver = model::forgetServer,
                onBack = model::back,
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
            is Route.FilesLocked -> FilesLockedScreen(
                current.tier,
                model::unlock,
                onSignIn = if (current.signIn) model::signIn else null,
                deviceProblem = current.deviceProblem,
                onJoin = if (current.join) model::retryJoin else null,
                onForget = if (current.join || current.choose) model::forgetServer else null,
                onChoose = if (current.choose) model::openChoice else null,
            ) { confirmingReset = true }
            is Route.Setup -> SetupScreen(
                current.server,
                current.org,
                current.genesis,
                current.checkpoint,
                current.tier,
                onBack = if (current.cancellable) model::back else null,
                onContinue = model::create,
            )
            is Route.SignIn -> SignInScreen(current.server, model::signIn) { confirmingReset = true }
            is Route.BrowserSignIn -> BrowserSignInScreen(current.server, model::continueInBrowser, model::back)
            is Route.Locked -> LockedScreen(
                current.fingerprint,
                current.command,
                current.tier,
                ui.lockStatus,
                model::unlock,
                code = current.code,
                link = current.link,
                membership = current.membership,
                onCheckAgain = model::checkAgain,
            ) {
                confirmingReset = true
            }
            is Route.Stores -> StoresScreen(
                current.stores,
                current.offline,
                current.autofill,
                current.unlockChoices,
                current.unlockSeconds,
                onChooseUnlock = model::chooseUnlock,
                onOpen = model::openStore,
                onAutofill = ::takeStep,
                onLock = model::lock,
                deviceProblem = current.deviceProblem,
                outdated = current.outdated,
                keyMove = current.keyMove,
                canConnect = current.canConnect,
                onSignUp = if (signUpAvailable) model::signUp else null,
                onRetryRestore = if (current.restoreFailed) model::retryRestore else null,
                onRetryJoin = if (current.join) model::retryJoin else null,
                onForgetServer = if (current.join || current.choose || current.restoreFailed) model::forgetServer else null,
                onChoose = if (current.choose) model::openChoice else null,
                onSignIn = if (current.signIn) model::signIn else null,
                onAddFile = model::addFile,
                onConnect = model::connect,
                problem = current.problem,
                onRetry = model::retrySave,
                onRemove = model::removeFile,
                onCreateFile = model::newFile,
                onThisPhone = model::openPhone,
                onAddRepository = model::addRepository,
                onSync = model::openSync,
                onImport = model::importCsv,
                onExport = model::exportCsv,
                onOrganization = if (current.organization) model::openOrganization else null,
                report = current.report,
                onDismissReport = model::dismissReport,
                pending = current.pending,
                approvalNotice = current.approvalNotice,
                onApprovePending = model::openPending,
                onRefusePending = model::refuse,
            )
            is Route.ApproveDevice -> ApproveDeviceScreen(
                current,
                onType = model::typeApproval,
                onApprove = model::approveTyped,
                onRefuse = { model.refuse(current.device) },
                onScan = if (current.canScan) model::startScan else null,
                onStopScan = model::stopScan,
                onScanned = model::scanned,
                onCameraUnavailable = model::cameraUnavailable,
                onBack = model::back,
            )
            is Route.ThisPhone -> ThisPhoneScreen(
                current.recipient,
                current.deviceName,
                current.command,
                onCopy = { Clipboard.copy(this, CLIP_LABEL, it) },
                onBack = model::back,
                repositories = current.repositories,
                onRepository = model::openSync,
                autofill = current.autofill,
                onChooseService = { AutofillSettings.chooseService(this) },
                onChromeSettings = { AutofillSettings.openChrome(this, it) },
                onRotate = model::rotateKey,
                rotation = current.rotation,
                accountPage = current.accountPage,
                onAccountPage = model::openAccountPage,
                phonePasskeySignsIn = booleanResource(R.bool.credential_provider),
            )
            is Route.Organization -> OrganizationScreen(
                current.org,
                current.loading,
                current.problem,
                onRefresh = model::refreshOrganization,
                onBack = model::back,
                onSettings = model::openSettings,
                controls = current.controls,
                report = current.report,
                onReview = model::review,
                onChange = model::changeOrg,
                onTeam = model::openTeam,
                onDismissReport = model::dismissReport,
                onAdmin = model::openAdmin,
            )
            is Route.Invitations -> InvitationsScreen(current, adminCalls)
            is Route.ScimTokens -> ScimTokensScreen(current, adminCalls)
            is Route.Webhook -> WebhookScreen(current, adminCalls)
            is Route.Revealed -> RevealedScreen(
                current,
                onCopy = model::copyRevealed,
                onShare = model::shareRevealed,
                onKept = model::kept,
                onBack = model::back,
            )
            is Route.OrgTeam -> OrgTeamScreen(
                current,
                onReview = model::review,
                onChange = model::changeOrg,
                onRefresh = model::refreshOrganization,
                onDismissReport = model::dismissReport,
                onBack = model::back,
            )
            is Route.OrganizationSettings -> OrganizationSettingsScreen(
                current,
                onEdit = model::editSettings,
                onReview = model::reviewSettings,
                onRefresh = model::refreshOrganization,
                onBack = model::back,
            )
            is Route.SettingsReview -> SettingsReviewScreen(
                current.review,
                current.sending,
                onConfirm = model::confirmSettings,
                onBack = model::back,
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
                transferred = current.transferred,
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
                allowCopy = current.allowCopy,
                generateProblem = current.generateProblem,
                onGenerate = model::generatePassword,
            )
            is Route.Transfer -> TransferScreen(
                current,
                onChoose = model::chooseTarget,
                onCheck = model::checkTransfer,
                onRun = model::runTransfer,
                onBack = model::back,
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
                    transferred = current.transferred,
                    onCopyTo = { model.openTransfer(TransferMode.COPY) }.takeIf { current.copyTo },
                    onMoveTo = { model.openTransfer(TransferMode.MOVE) }.takeIf { current.moveTo },
                )
            }
        }
        ui.notice?.let { NoticeDialog(stringResource(R.string.server_reset_title), it, model::dismissNotice) }
        if (confirmingReset) {
            ConfirmDialog(
                title = stringResource(R.string.reset_title),
                text = resetMessage(device = app.device != null, files = app.vault.files.listed().isNotEmpty())
                    .map { stringResource(it) }
                    .joinToString(" "),
                confirm = stringResource(R.string.action_reset),
                onConfirm = {
                    confirmingReset = false
                    model.reset()
                },
                onDismiss = { confirmingReset = false },
            )
        }
    }

    /**
     * The sign-up's activity, named by its class so that this screen holds
     * no reference to it: a build that leaves the hosted package out
     * resolves nothing, and the sign-up is not offered.
     */
    private fun signUpIntent() = Intent().setClassName(this, SIGN_UP_ACTIVITY)

    /**
     * Whether this build has the sign-up and nothing rules it out: a
     * managed configuration that names a server keeps the phone on it.
     */
    private val signUpAvailable: Boolean
        get() = app.managed.serverUrl == null && packageManager.resolveActivity(signUpIntent(), 0) != null

    /** Hands a sign-in redirect to the model; one replayed from recents answers no sign-in in progress. */
    private fun handleRedirect(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (data.scheme != REDIRECT_SCHEME) return
        setIntent(Intent(this, MainActivity::class.java))
        model.finishSignIn(data.toString())
    }

    private inner class Environment : AppPlatform(this@MainActivity, moveKeys = true), MainEnvironment {
        private val preferences get() = getSharedPreferences("setup", MODE_PRIVATE)

        /** Key creation's one prompt, shown over this activity while the request waits for it. */
        private fun authenticateForNewKeys(cipher: Cipher?) = Unlocker.authenticateForNewKeys(this@MainActivity, cipher)

        override val deviceName: String get() = Build.MODEL
        override val hasCamera: Boolean get() = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        override val signUpAvailable: Boolean get() = this@MainActivity.signUpAvailable
        override fun startSignUp() = startActivity(signUpIntent())
        override fun signInWithPasskey(device: DeviceInterface, passkey: StoredPasskey) = device.signInWithPasskey(
            passkeyClient(appOrigin(this@MainActivity), verified = true),
            app.vault.files.passkeyStores,
            passkey.store,
            passkey.name,
        )
        override fun askServer(done: (Result<ServerInfo>) -> Unit) = app.askServer(done)
        override fun createDocument(name: String) = createFile.launch(name)
        override fun startImport() = startActivity(GoogleActivity.intent(this@MainActivity, GoogleActivity.MODE_IMPORT))
        override fun startExport() = startActivity(GoogleActivity.intent(this@MainActivity, GoogleActivity.MODE_EXPORT))
        override fun confirm(subtitle: Int, done: (Result<Unit>) -> Unit) = this@MainActivity.confirm(subtitle, done)
        override var orgReport: OrgChangeReport?
            get() = app.orgReport
            set(report) {
                app.orgReport = report
            }
        override val adminDesk get() = app.adminDesk
        override var membership: MembershipStep
            get() = app.membership
            set(step) {
                app.membership = step
            }
        override fun ensureKeys() = app.ensureKeys(::authenticateForNewKeys)
        override fun recipient() = app.ageRecipient()
        override fun requestKeyRotation() = app.keys.fileKeys.request()
        override fun restore() = app.restore()
        override val managed: ManagedConfig get() = app.managed
        override val policy: PolicyView? get() = app.policy
        override val keyTier: Tier? get() = app.keys.tier
        override val serverReset: Boolean get() = app.serverReset
        override fun dismissServerReset() = app.dismissServerReset()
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

        override fun unlockSeconds() = app.unlockSeconds()
        override fun reset() = app.reset()
        override fun forgetServer() = app.forgetServer()
        override fun create(server: String): DeviceInterface = app.create(server, ::authenticateForNewKeys)
        override fun copy(value: String, seconds: Int) = Clipboard.copy(this@MainActivity, CLIP_LABEL, value, seconds)

        override fun share(text: String, title: String) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            startActivity(Intent.createChooser(send, title))
        }

        override fun autofill() = AutofillSettings.service(this@MainActivity).copy(chrome = chrome)

        override fun passwordDefaults() = wtf.metio.pasejo.core.passwordDefaults()
        override fun generatePassword(options: PasswordOptions) = wtf.metio.pasejo.core.generatePassword(options).takeText()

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
        private const val SIGN_UP_ACTIVITY = "wtf.metio.pasejo.hosted.SignUpActivity"
    }
}
