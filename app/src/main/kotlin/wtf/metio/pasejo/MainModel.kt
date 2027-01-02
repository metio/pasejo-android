// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.util.UUID
import wtf.metio.pasejo.core.AdminRefusal
import wtf.metio.pasejo.core.ChangeOutcome
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgAdminView
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.PasswordOptions
import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.ProposalView
import wtf.metio.pasejo.core.ReviewDecision
import wtf.metio.pasejo.core.ReviewView
import wtf.metio.pasejo.core.SettingsChange
import wtf.metio.pasejo.core.SettingsNotice
import wtf.metio.pasejo.core.ServerInfo
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.TransferRefusal
import wtf.metio.pasejo.core.WriteRefusal
import wtf.metio.pasejo.git.GitException

/**
 * What a store allows on this phone. A store file is edited in memory and
 * saved, and has recipients; a server's store takes each change as a
 * commit of its own and has neither.
 */
sealed interface Edits {
    /** Whether the person may add, change, rename and remove secrets. */
    val writable: Boolean get() = false

    /** Whether the store is a file with recipients and saves that can be retried. */
    val file: Boolean get() = false

    /** Nothing beyond reading. */
    data object None : Edits

    /** A store file that lists [recipient], which this phone cannot encrypt to. */
    data class ReadOnly(val recipient: String) : Edits {
        override val file get() = true
    }

    /** A store file this phone writes. */
    data object Allowed : Edits {
        override val writable get() = true
        override val file get() = true
    }

    /** A server's store whose changes are commits. */
    data object Commits : Edits {
        override val writable get() = true
    }

    /** A server's store open from the offline copy, which writes need the server for. */
    data object Offline : Edits

    /** A server's store whose writes the core refuses: the person holds no writer grant. */
    data object NoGrant : Edits

    /** A server's store whose writes the organization refuses from releases older than [minimum]. */
    data class Outdated(val minimum: String) : Edits
}

/**
 * What a server's store allows: nothing while the stores are open from the
 * offline copy or while the core's view says the store takes no writes,
 * and commits otherwise. A store the core refuses writes to is [Edits.Outdated]
 * when the organization requires a newer release, which `outdated` names,
 * and [Edits.NoGrant] otherwise.
 */
fun serverEdits(offline: Boolean, writable: Boolean, outdated: String? = null): Edits = when {
    offline -> Edits.Offline
    writable -> Edits.Commits
    outdated != null -> Edits.Outdated(outdated)
    else -> Edits.NoGrant
}

/** What the activity shows; each screen gets everything it needs from here. */
sealed interface Route {
    data class Busy(val text: String) : Route
    data class Failed(val message: String) : Route
    data class RestoreFailed(val reason: String) : Route

    /** The first screen without a server device or a store file: either way in. */
    data object Welcome : Route

    /** Creating a store file: the label typed so far and why the last attempt created nothing. */
    data class CreateFile(val label: String, val problem: String?) : Route

    /** Adding a store file: this phone's recipient, the command that adds it, and why the last file did not open. */
    data class AddFile(val recipient: String, val command: String, val problem: String?) : Route

    /**
     * Adding a store from a git repository at [step]: what was typed, the
     * deploy key once created with its [keyFingerprint], the host key's
     * [hostFingerprint] once fetched, and why the last step failed.
     */
    data class AddRepository(
        val step: RepositoryStep,
        val label: String,
        val url: String,
        val branch: String,
        val path: String,
        val publicKey: String? = null,
        val keyFingerprint: String? = null,
        val hostFingerprint: String? = null,
        val problem: RepositoryProblem? = null,
    ) : Route

    /**
     * The Sync section of the store [store] in a git repository: where it
     * lives and how it syncs. [open] says whether the store is open, which
     * syncing needs.
     */
    data class Sync(val store: String, val label: String, val sync: SyncInfo, val open: Boolean, val problem: String? = null) : Route

    /** Set-up of a server device; [cancellable] when the person chose it and may go back. */
    data class Setup(
        val server: SetupField,
        val org: SetupField,
        val genesis: SetupField,
        val checkpoint: SetupField,
        val tier: Tier,
        val cancellable: Boolean = false,
    ) : Route
    data class SignIn(val server: String) : Route

    /** The server took none of the passkeys stored on this phone; the sign-in goes on at its page in the browser. */
    data class BrowserSignIn(val server: String) : Route

    /**
     * A server account this phone signed up for that waits for the
     * sign-up: its passkey is saved and the account not created yet
     * ([pending]), or the account has no organization yet. The sign-up
     * continues it. On a server that founds by invitation, [request] is
     * where the account's request for early access stands, and
     * [mayRequest] says that the server offers one.
     */
    data class Account(
        val server: String,
        val pending: Boolean,
        val request: FoundingRequestState? = null,
        val mayRequest: Boolean = false,
    ) : Route
    /** Locked with a server device; [code] and [link] are what an approver types or scans while it waits. */
    data class Locked(val fingerprint: String, val code: String, val link: String, val command: String, val tier: Tier?) : Route

    /**
     * Locked with only store files to open: there is no server device,
     * its session ended, which [signIn] says, or its join failed, which
     * [join] says with the reason in [deviceProblem]; the files open
     * without it.
     */
    data class FilesLocked(val tier: Tier?, val signIn: Boolean = false, val deviceProblem: String? = null, val join: Boolean = false) : Route
    data class Stores(
        val stores: List<StoreRow>,
        val offline: Boolean,
        /** Why the server device's stores did not open while store files did. */
        val deviceProblem: String?,
        /** What the screen asks of the person so pasejo fills logins, if anything. */
        val autofill: AutofillStep?,
        val unlockChoices: List<Int>,
        val unlockSeconds: Int,
        /** Whether a server device can still be set up. */
        val canConnect: Boolean,
        /** Why the last save, removal or refusal from this screen failed. */
        val problem: String? = null,
        /** Whether the server device's session ended, so the screen offers to sign in again. */
        val signIn: Boolean = false,
        /** Whether the saved server device could not be restored, so the screen offers to try again. */
        val restoreFailed: Boolean = false,
        /** Whether the server device's join failed, so the screen offers to try it again. */
        val join: Boolean = false,
        /** The oldest release the organization allows, while this release is older. */
        val outdated: String? = null,
        /** What still keeps this phone's previous, classic key in use after its move to post-quantum keys. */
        val keyMove: List<String> = emptyList(),
        /** Whether the organization screen can open: the server device is signed in, joined and its stores are open. */
        val organization: Boolean = false,
        /** The last change of the organization, until the person dismisses it. */
        val report: OrgChangeReport? = null,
        /** The person's other devices that wait for approval. */
        val pending: List<PendingRow> = emptyList(),
        /** What became of the last pending device the person decided about. */
        val approvalNotice: String? = null,
    ) : Route

    /** The approval of a pending device of the person, with what they [typed]; [canScan] says whether the phone has a camera. */
    data class ApproveDevice(
        val device: String,
        val label: String,
        val requested: Long,
        val typed: String,
        val step: ApprovalStep,
        val canScan: Boolean,
    ) : Route
    /** The entries of a store; a store in a git repository says whether a save [waiting] for the repository. */
    data class Entries(
        val store: StoreView,
        val edits: Edits = Edits.None,
        val saveProblem: String? = null,
        val repository: Boolean = false,
        val waiting: Boolean = false,
        /** What the last copy or move came to, until the next action. */
        val transferred: String? = null,
    ) : Route
    data class Entry(
        val store: StoreView,
        val name: String,
        val allowCopy: Boolean,
        val edits: Edits = Edits.None,
        /** Whether the entry's one-time password counts codes, so the next code is an edit to save. */
        val hotp: Boolean = false,
        val saveProblem: String? = null,
        val waiting: Boolean = false,
        /** Whether another open store may take a copy of the entry, or the entry itself. */
        val copyTo: Boolean = false,
        val moveTo: Boolean = false,
        /** What the last copy or move came to, until the next action. */
        val transferred: String? = null,
    ) : Route

    /**
     * Copying or moving the [kinds] of entry [name] to [newName] of the
     * [chosen] one of [targets]. Once [check] ran, the screen shows what it
     * found and asks to go on; [problem] says why the last attempt did not.
     */
    data class Transfer(
        val store: StoreView,
        val name: String,
        val mode: TransferMode,
        val kinds: Set<TransferEntry>,
        val newName: String,
        val targets: List<TransferTarget>,
        val chosen: String?,
        val check: TransferCheck? = null,
        val problem: String? = null,
    ) : Route

    /**
     * Adding a secret ([new]) or changing the value of secret [name]. The
     * password generator starts from [defaults]; [generateProblem] says why
     * the last options generated nothing.
     */
    data class EditSecret(
        val store: StoreView,
        val name: String,
        val value: String,
        val new: Boolean,
        val defaults: PasswordOptions,
        val saveProblem: String? = null,
        val generateProblem: String? = null,
        /** Whether the value may be copied out of the form; a policy forbidding copying turns it off. */
        val allowCopy: Boolean = true,
    ) : Route

    /** The recipients of a store file and the [command] that adds the store to the command line on a computer. */
    data class Recipients(
        val store: StoreView,
        val recipients: List<RecipientRow>,
        val edits: Edits,
        val command: String,
        val saveProblem: String? = null,
    ) : Route

    /**
     * This phone as a recipient: its age [recipient], its [deviceName]
     * among a store's recipients and the [command] that adds it to a store
     * on a computer, and the [repositories] it syncs with their deploy
     * keys, and whether pasejo fills logins through [autofill]. Without
     * keys there is no recipient and no command.
     * [rotation] says how far a replacement of the key got. [accountPage]
     * is the page of the person's account on the server, `null` while the
     * server has not said that it has one.
     */
    data class ThisPhone(
        val recipient: String?,
        val deviceName: String,
        val command: String?,
        val repositories: List<RepositoryRow>,
        val autofill: AutofillStatus,
        val rotation: String? = null,
        val accountPage: String? = null,
    ) : Route

    /**
     * The organization of the server device: [org] as the last load left
     * it, `null` before the first one; [loading] while a load or a change
     * runs, and [problem] says why the last load failed. [controls] says
     * whether roles and teams can be changed now, and [report] what became
     * of the last change. Its settings change on [OrganizationSettings].
     */
    data class Organization(
        val org: wtf.metio.pasejo.Organization?,
        val loading: Boolean,
        val problem: String?,
        val controls: Boolean = false,
        val report: OrgChangeReport? = null,
    ) : Route

    /**
     * One [team] of the organization [org], on top of its screen, with the
     * [candidates] to add; the rest is as for [Organization].
     */
    data class OrgTeam(
        val org: wtf.metio.pasejo.Organization,
        val team: wtf.metio.pasejo.OrgTeam,
        val candidates: List<OrgMember>,
        val loading: Boolean,
        val problem: String?,
        val controls: Boolean,
        val report: OrgChangeReport?,
    ) : Route

    /**
     * The settings of [org] with what an admin changed in [draft], the
     * changes [waiting] for a second admin (`null` for anybody but an
     * admin, whom the server lists none) and the [policies] in force on
     * this phone. [outcome] says what became of the last change.
     */
    data class OrganizationSettings(
        val org: wtf.metio.pasejo.Organization?,
        val waiting: WaitingChanges?,
        val draft: SettingsDraft,
        val policies: PoliciesInForce?,
        val loading: Boolean,
        val problem: String?,
        val outcome: SettingsOutcome?,
    ) : Route

    /**
     * The access reviews on top of the organization screen: [board] as the
     * last load left it, `null` before the first one; [loading] while a
     * load runs, and [problem] says why the last one failed.
     */
    data class Reviews(val board: ReviewBoard?, val loading: Boolean, val problem: String?) : Route

    /**
     * One access review. [problem] says why the last decision was not
     * taken and [notice] what the last action came to; [sending] while the
     * server takes a decision.
     */
    data class Review(val row: ReviewRow, val problem: String?, val notice: String?, val sending: Boolean = false) : Route

    /**
     * Opening a review of one of [stores] with what was chosen so far in
     * [draft]; [problem] says why the last attempt opened none, and
     * [sending] while one runs.
     */
    data class OpenReview(
        val stores: List<StoreChoice>,
        val reviewers: List<ReviewerChoice>,
        val draft: ReviewDraft,
        val problem: String?,
        val sending: Boolean = false,
    ) : Route

    /** A settings change to confirm; [sending] while the organization takes it. */
    data class SettingsReview(val review: wtf.metio.pasejo.SettingsReview, val sending: Boolean) : Route

    /** Adding a recipient to a store file: what was typed and why the core refused it. */
    data class AddRecipient(val store: StoreView, val name: String, val publicKey: String, val problem: String? = null) : Route

    /** Entries the store file and this phone changed differently; the edits stay unsaved. */
    data class Conflicts(val store: StoreView, val conflicts: List<FileConflict>, val problem: String? = null) : Route
}

/**
 * Whether a person can sign in to the server from this app. The app's
 * sign-in opens the server's page in the browser, which signs in at the
 * identity provider or with a passkey, whichever the server offers.
 */
val ServerInfo.signsIn: Boolean get() = oidc || passkeys

/** A server that offers people neither an identity provider nor passkeys, so the app cannot sign in to it. */
class NoSignInException(val server: String) : Exception()

/** The steps of adding a store from a git repository. */
enum class RepositoryStep {
    /** Where the store lives: the repository, its branch and the file's path. */
    FORM,

    /** The deploy key to add to the repository, then Connect. */
    DEPLOY_KEY,

    /** The host key to compare with the one the git host publishes. */
    HOST_KEY,
}

/** Why a step failed and what it [concern]s, so the screen says it next to that. */
data class RepositoryProblem(val concern: Concern, val text: String)

/** A store in a git repository on the "This phone" screen: its deploy key's short fingerprint. */
data class RepositoryRow(val store: String, val label: String, val fingerprint: String)

/**
 * How a store in a git repository syncs: its location, the last time it
 * reached the repository and whether a save waits for it, its deploy key,
 * and the pinned host key with the time the person confirmed it. A host
 * that presented another key has [presentedFingerprint]; syncing stops
 * until the person confirms that key.
 */
data class SyncInfo(
    val url: String,
    val branch: String,
    val path: String,
    val lastSync: Long?,
    val waiting: Boolean,
    val publicKey: String,
    val keyFingerprint: String,
    val hostFingerprint: String,
    val hostKeyConfirmed: Long,
    val presentedFingerprint: String? = null,
    /** The key whose fingerprint is [presentedFingerprint], which trusting pins. */
    val presentedKey: String? = null,
) {
    companion object {
        fun of(settings: GitSettings) = SyncInfo(
            url = settings.url,
            branch = settings.branch,
            path = settings.path,
            lastSync = settings.lastSync,
            waiting = settings.waiting,
            publicKey = settings.publicKey,
            keyFingerprint = KeyFingerprints.short(settings.publicKey),
            hostFingerprint = KeyFingerprints.ssh(settings.hostKey),
            hostKeyConfirmed = settings.hostKeyConfirmed,
            presentedFingerprint = settings.presented?.let(KeyFingerprints::ssh),
            presentedKey = settings.presented,
        )
    }
}

/**
 * The sentences that warn what removing this device deletes. The store
 * files stay where they are, but the keys they are encrypted to go, so
 * listed files are named as unreadable on this phone afterwards.
 */
fun resetMessage(device: Boolean, files: Boolean): List<Int> = when {
    !device && files -> listOf(R.string.reset_message_files, R.string.reset_message_files_unreadable)
    !device -> listOf(R.string.reset_message_files)
    files -> listOf(R.string.reset_message, R.string.reset_message_files_kept, R.string.reset_message_files_unreadable)
    else -> listOf(R.string.reset_message)
}

/** Everything the main screen shows at one moment. */
data class MainUi(
    val route: Route = Route.Busy(""),
    val lockStatus: LockStatus? = null,
    val value: Shown = Shown.Hidden,
    val code: Shown = Shown.Hidden,
    val liveCode: OtpCode? = null,
    /** Changes with every code fetched, so a countdown restarts even for an equal code. */
    val codeGeneration: Int = 0,
    /** A notice the person acknowledges once, over whatever screen is shown; see [MainModel.dismissNotice]. */
    val notice: String? = null,
) {
    val navigable: Boolean
        get() = route is Route.Entries || route is Route.Entry || route is Route.EditSecret || route is Route.Conflicts ||
            route is Route.AddFile || route is Route.CreateFile || route is Route.Recipients || route is Route.AddRecipient ||
            route is Route.Transfer || route is Route.BrowserSignIn || route is Route.ThisPhone || route is Route.Organization || route is Route.OrgTeam ||
            route is Route.OrganizationSettings || route is Route.SettingsReview ||
            route is Route.Reviews || route is Route.Review || route is Route.OpenReview ||
            route is Route.AddRepository || route is Route.Sync || route is Route.ApproveDevice ||
            (route as? Route.Setup)?.cancellable == true
}

/** What the main screen needs from the app and the platform. */
interface MainEnvironment : Platform {
    /** Tries the saved device again, setting or clearing [restoreError]. */
    fun restore()
    val managed: ManagedConfig

    /** The policy in force on the server device as the last request left it; `null` without a device. */
    val policy: PolicyView?
    val keyTier: Tier?
    val supportedTier: Tier

    /**
     * Whether the saved server device was forgotten because its signing key
     * predates composite signatures, until the person acknowledged it.
     */
    val serverReset: Boolean
    fun dismissServerReset()
    var chosenUnlockSeconds: Int
    var setup: SetupValues
    fun unlockSeconds(): Int
    fun reset()

    /** Forgets the server device and keeps the keys. */
    fun forgetServer()
    fun create(server: String): DeviceInterface

    /** Creates the device keys unless they exist. */
    fun ensureKeys()

    /** This phone's age recipient; needs the keys. */
    fun recipient(): String

    /** Asks the next authentication of this screen to replace the store-file key; see [FileKeyRotation]. */
    fun requestKeyRotation()

    /** The name this phone gets as a recipient. */
    val deviceName: String

    /** Whether the phone has a camera to scan with. */
    val hasCamera: Boolean

    /**
     * Asks the person where to create a new document, suggesting `name`.
     * The choice reaches [MainModel.documentCreated], a cancelled picker
     * [MainModel.documentCancelled].
     */
    fun createDocument(name: String)

    /** The phone's autofill settings as last read; Chrome's half is refreshed whenever the app returns to the front. */
    fun autofill(): AutofillReading

    /** Opens the import of a Google Password Manager export into a store file. */
    fun startImport()

    /** Whether this build signs up for a server account from the phone; see [startSignUp]. */
    val signUpAvailable: Boolean

    /**
     * Opens the sign-up for a server account, which keeps its passkey in a
     * store file; with `request`, at the request for early access.
     */
    fun startSignUp(request: Boolean = false)

    /**
     * Asks the person to authenticate, with `subtitle` saying for what,
     * without opening anything. A closed prompt fails with
     * [AuthenticationCancelled], and a screen that is gone gets no answer.
     */
    fun confirm(subtitle: Int, done: (Result<Unit>) -> Unit)

    /** The last change of the organization; it outlives the screens, and a new or forgotten device clears it. */
    var orgReport: OrgChangeReport?

    /**
     * Asks the server of [device] about itself without counting among
     * [requests], so no screen waits for the answer; `done` gets it on the
     * main thread. Reads the device, so it is called while no request runs.
     */
    fun askServer(done: (Result<ServerInfo>) -> Unit)

    /**
     * Signs `device` in with `passkey` of an open store file, as this app
     * and for a person who just authenticated. Reaches the server.
     */
    fun signInWithPasskey(device: DeviceInterface, passkey: StoredPasskey)

    /** Opens the export of a store file in Google Password Manager's format. */
    fun startExport()

    /** Copies `value` to the clipboard and clears it after `seconds`. */
    fun copy(value: String, seconds: Int)

    /** Opens `url` in a browser tab; fails when the phone has no browser. */
    fun browse(url: String)

    /** The defaults of the password generator, which the command line's `secret generate` shares. */
    fun passwordDefaults(): PasswordOptions

    /** One password following `options`; options the core refuses throw [MobileException.Password]. */
    fun generatePassword(options: PasswordOptions): String

    /** The seeds of the stores' deploy keys. */
    val deployKeys: DeployKeys

    /** The store being added from a git repository, kept across restarts. */
    val pendingRepositories: PendingRepositories

    /** The key the host of `url` presents, in OpenSSH form; nothing is authenticated or sent. */
    fun sshHostKey(url: String): String

    /** The OpenSSH public key of the Ed25519 `seed`, with `comment`. */
    fun sshPublicKey(seed: ByteArray, comment: String): String

    /** The time now, in milliseconds since the epoch. */
    fun now(): Long
}

/**
 * The main screen's state and actions. Device calls take the core's lock,
 * which a running request holds, so the device is read on the main thread
 * only while no request of the app runs; a redraw asked for meanwhile runs
 * once the last one finished.
 */
class MainModel(private val env: MainEnvironment, private val changed: (MainUi) -> Unit = {}) {
    var ui = MainUi()
        private set(value) {
            field = value.copy(notice = if (env.serverReset) env.text(R.string.server_reset_notice) else null)
            changed(field)
        }

    /** Acknowledges the notice [MainUi.notice] shows, which then stays away. */
    fun dismissNotice() {
        env.dismissServerReset()
        ui = ui
    }

    private var store: StoreView? = null
    private var entry: String? = null
    private var adding = false
    private var addProblem: String? = null
    private var recipient: String? = null
    private var connecting = false
    private var creating = false
    private var createLabel = ""
    private var createProblem: String? = null

    /** Whether the store file being created is for an import from Google Password Manager, which opens once it exists. */
    private var migrating = false
    private var recipientsOpen = false
    private var phoneOpen = false

    /** Whether the organization screen is open; like [phoneOpen] it survives a lock. */
    private var orgOpen = false

    /**
     * The organization as the load after the [locks]th lock left it, with
     * the changes [waiting] for a second admin, which only an admin is
     * told, and whether the stores were open from the [offline] copy then.
     * Only memory holds it, and only while the stores are open.
     */
    private data class LoadedOrganization(
        val locks: Int,
        val org: Organization?,
        val problem: String?,
        val waiting: WaitingChanges? = null,
        val offline: Boolean = false,
    )

    private var organization: LoadedOrganization? = null

    /** Whether the organization's settings are open on top of its screen; survives a lock as [orgOpen] does. */
    private var settingsOpen = false

    /**
     * What an admin does with the settings: the values they chose, the
     * change under [review], whether it is being sent, and what became of
     * the last one. It belongs to the unlock after the [locks]th lock and
     * goes with the next one.
     */
    private data class SettingsEditing(
        val locks: Int,
        val draft: SettingsDraft = SettingsDraft(),
        val review: SettingsReview? = null,
        val sending: Boolean = false,
        val outcome: SettingsOutcome? = null,
    )

    private var settingsEditing: SettingsEditing? = null

    /** The ID of the team open on top of the organization screen; unlike [orgOpen] it leaves with a lock. */
    private var teamOpen: String? = null

    /** Which screen of the access reviews is in front of the organization screen, with what it holds. */
    private sealed interface ReviewPlace {
        data object Listed : ReviewPlace

        /** One review, with what the last action on it came to. */
        data class Shown(val review: String, val notice: String? = null, val problem: String? = null) : ReviewPlace

        /** The form that opens a review, and why the last attempt opened none. */
        data class Opening(val draft: ReviewDraft = ReviewDraft(), val problem: String? = null) : ReviewPlace
    }

    /** The access reviews' screen, `null` while none is open; like [orgOpen] it survives a lock, and it holds only IDs and a day. */
    private var reviewPlace: ReviewPlace? = null

    /** What one request read for the access reviews, kept as the core gave it so that a single answer can replace its review. */
    private data class ReviewReading(val reviews: List<ReviewView>, val view: OrgAdminView, val labels: Map<String, String>, val self: String)

    /** The access reviews as the load after the [locks]th lock left them; only memory holds them, and only while the stores are open. */
    private data class LoadedReviews(val locks: Int, val reading: ReviewReading?, val problem: String?)

    private var reviews: LoadedReviews? = null

    /** Why the device's last join failed while store files were listed; the join runs again only when asked. */
    private var joinProblem: Throwable? = null

    /**
     * Whether the server answered that it knows no enrollment of this
     * device although the device pinned an organization, as for a state
     * whose join never enrolled it. No admin can approve such a device, so
     * it joins again in place of showing the approval screen.
     */
    private var unenrolled = false

    /**
     * Whether the server took none of the stored passkeys, until the person
     * goes on in the browser or back. It is kept as state, since a redraw
     * asked for during the authentication follows the answer at once.
     */
    private var passkeyRefused = false

    private enum class Asking { RUNNING, FAILED, ANSWERED }

    /**
     * Whether the server of [device] has an account page, as asked after the
     * [locks]th lock: its [url] once the server answered that it has one.
     */
    private data class AccountPage(val device: DeviceInterface, val locks: Int, val asking: Asking, val url: String? = null)

    private var accountPage: AccountPage? = null

    /**
     * The approval of the pending device [row] by the phone's device
     * [owner]. It belongs to the unlock after the [locks]th lock and goes
     * with the next one.
     */
    private data class Approval(
        val owner: DeviceInterface,
        val locks: Int,
        val row: PendingRow,
        val typed: String = "",
        val step: ApprovalStep = ApprovalStep.Typing(),
    )

    private var approval: Approval? = null
    private val pendingDevices = PendingDevices(env::now)

    /** The pending devices a decision is on its way for. */
    private val deciding = mutableSetOf<String>()

    /** What became of the last decision about a pending device, for the stores screen alone. */
    private sealed interface Decided {
        data class Done(val notice: String) : Decided
        data class Failed(val problem: String) : Decided
    }

    private var decided: Decided? = null

    /** What the repository form holds while no deploy key exists, or while the person edits it. */
    private data class RepositoryDraft(val label: String, val url: String, val branch: String, val path: String)

    private var repositoryOpen = false
    private var repositoryEditing = false
    private var repositoryDraft: RepositoryDraft? = null
    private var repositoryProblem: RepositoryProblem? = null

    /** The store whose Sync section is open, and why its last sync failed. */
    private var syncStore: String? = null
    private var syncProblem: String? = null

    /** The recipient being added to the open store: what was typed and why the core refused it. */
    private data class RecipientDraft(val name: String, val publicKey: String, val problem: String?)

    private var recipientDraft: RecipientDraft? = null

    /**
     * The secret being added or changed in the open store: its original
     * name (`null` for a new one), name and value, and why the last
     * generated password failed.
     */
    private data class Draft(val original: String?, val name: String, val value: String, val generateProblem: String? = null)

    private var draft: Draft? = null

    /**
     * The copy or move being prepared for the open entry: the name typed
     * and the store chosen so far, what the last check found, and what an
     * attempt that stopped halfway left in which store.
     */
    private data class Transfer(
        val mode: TransferMode,
        val newName: String,
        val chosen: String?,
        val check: TransferCheck? = null,
        val halfway: String? = null,
    )

    private var transfer: Transfer? = null
    private val transfers get() = EntryTransfer(env.vault)

    /** What the last copy or move came to, shown with the entry or its store until the next action. */
    private var transferred: String? = null

    /** Whether the last render dropped a loaded draft because the managed policy forbids copying. */
    private var editRefused = false

    /**
     * What the server said about the account of [Route.Account] founding an
     * organization, for the device it was asked of; the answer is `null`
     * while it runs or when it failed.
     */
    private var founding: Pair<DeviceInterface, Founding?>? = null
    private var foundingToAsk: DeviceInterface? = null
    private var conflicts: List<FileConflict>? = null
    private var saveProblem: String? = null

    /** Whether a request runs, during which the device must not be read here. */
    val working: Boolean get() = env.requests.busy

    /** Draws the screen the app's state calls for, hiding every shown value. */
    fun render() {
        if (working) {
            env.requests.redrawLater()
            return
        }
        // The organization leaves memory with the lock.
        if (!env.unlocked()) {
            organization = null
            settingsEditing = null
            teamOpen = null
            approval = null
            decided = null
            reviews = null
            (reviewPlace as? ReviewPlace.Shown)?.let { reviewPlace = ReviewPlace.Shown(it.review) }
        }
        val device = env.device
        val error = env.restoreError
        // A store whose host changed its key opens only after the person
        // confirms the new key, which its Sync section offers while every
        // other store is still locked.
        val lockedSync = syncStore?.takeIf { !env.unlocked() }?.let(::syncRoute)
        val route = when {
            // Store files open without the server device, so a failed
            // restore leaves them reachable and is named beside them.
            error != null && env.vault.files.listed().isEmpty() -> Route.RestoreFailed(env.describe(error))
            adding -> return addFileRoute()
            creating -> Route.CreateFile(createLabel, createProblem)
            repositoryOpen -> repositoryRoute()
            lockedSync != null -> lockedSync
            device == null -> withoutDevice()
            awaitsSignUp(device) -> accountRoute(device)
            !device.signedIn() -> signedOut(device)
            !joined(device) && (env.vault.files.listed().isEmpty() || joinProblem == null) -> return join(device)
            !joined(device) -> notJoined(device)
            !env.unlocked() -> return locked(device)
            else -> openRoute(device)
        }
        val refused = editRefused
        editRefused = false
        ui = MainUi(route = route, value = if (refused) Shown.Message(env.text(R.string.edit_copy_forbidden)) else Shown.Hidden)
        // Asked only once the route is drawn, since the answer draws again.
        foundingToAsk?.let(::askFounding)
        if (route is Route.Stores) askPending()
    }

    /** The open approval, which closes with the unlock it was opened in and once its device cannot ask the server. */
    private fun approvalRoute(device: DeviceInterface?): Route.ApproveDevice? {
        val current = approval?.takeIf { it.locks == env.locks && it.owner === device && inOrganization(device) }
        approval = current
        return current?.run { Route.ApproveDevice(row.device, row.label, row.requested, typed, step, env.hasCamera) }
    }

    /** Whether the server can be asked about the organization: the device is signed in, joined and its stores are open. */
    private fun inOrganization(device: DeviceInterface?) = device != null && device.signedIn() && joined(device) && device.unlocked()

    /**
     * Asks the server for the person's other pending devices when that is
     * due. A failed answer lists none and is no error on the screen.
     */
    private fun askPending() {
        val device = env.device
        val locks = env.locks
        if (device == null || !inOrganization(device) || env.vault.offline() || !pendingDevices.due(locks)) return
        pendingDevices.asking(locks)
        // ownPendingDevices saves the log it fetched into the device state.
        work({ env.persisting { device.ownPendingDevices().map { it.row() } } }) { result ->
            pendingDevices.answered(locks, result.getOrDefault(emptyList()))
            // Any other screen may show a value that a redraw hides.
            if (ui.route is Route.Stores) render()
        }
    }

    private fun askFounding(device: DeviceInterface) {
        foundingToAsk = null
        founding = device to null
        work({ device.founding() }) { result ->
            if (founding?.first === device) founding = device to result.getOrNull()
            render()
        }
    }

    private fun joined(device: DeviceInterface) = !unenrolled && device.organization() != null

    /**
     * Whether the device came from a sign-up that is not over: its passkey
     * waits for the account, or the account it signed in has no
     * organization and nothing names one to join. Only a build with the
     * sign-up creates such a device.
     */
    private fun awaitsSignUp(device: DeviceInterface): Boolean = env.signUpAvailable && (
        device.pendingPasskeySignUp() != null ||
            (device.signedIn() && device.organization() == null && env.managed.organization == null && env.setup.org.isEmpty())
        )

    /** Opens the sign-up, which continues a sign-up the device waits on. */
    fun signUp() {
        if (working) return
        // The sign-up may found the organization or send a request, so the
        // server is asked again on return.
        founding = null
        env.startSignUp()
    }

    /** Opens the sign-up at the request for early access. */
    fun requestEarlyAccess() {
        if (working) return
        founding = null
        env.startSignUp(request = true)
    }

    /**
     * The account of a sign-up that is not over, with what the server says
     * about its founding once asked. The device is asked once per sign-up
     * visit; a failed answer leaves the route as it is without one.
     */
    private fun accountRoute(device: DeviceInterface): Route {
        val pending = device.pendingPasskeySignUp() != null
        val known = founding?.takeIf { it.first === device }
        if (known == null && !pending && device.signedIn()) foundingToAsk = device
        val answer = known?.second?.takeIf { it.mayFound == false }
        return Route.Account(device.serverUrl(), pending, answer?.request, answer?.mayRequest == true)
    }

    private fun withoutDevice(): Route {
        val files = env.vault.files.listed()
        return when {
            connecting || (files.isEmpty() && env.managed.serverUrl != null) -> setupRoute(cancellable = connecting)
            files.isEmpty() -> Route.Welcome
            !env.unlocked() -> Route.FilesLocked(env.keyTier).also { forgetEdits() }
            else -> openRoute(null)
        }
    }

    /**
     * A device whose session ended, such as 12 hours after the sign-in. The
     * store files open without the server, so they stay reachable and the
     * sign-in is offered beside them.
     */
    private fun signedOut(device: DeviceInterface): Route = when {
        passkeyRefused -> Route.BrowserSignIn(device.serverUrl()).also { if (!env.unlocked()) forgetEdits() }
        // A form of the server's store leaves with the session, as with a lock.
        env.vault.files.listed().isEmpty() -> Route.SignIn(device.serverUrl()).also { forgetEdits() }
        !env.unlocked() -> Route.FilesLocked(env.keyTier, signIn = true).also { forgetEdits() }
        else -> openRoute(device)
    }

    /**
     * A device whose join failed while store files are listed, as for a
     * mistyped organization. The store files open without the server, so
     * they stay reachable and the failure is named beside them, with a
     * way to try the join again.
     */
    private fun notJoined(device: DeviceInterface): Route = when {
        !env.unlocked() -> Route.FilesLocked(env.keyTier, deviceProblem = joinProblem?.let(env::describe), join = true).also { forgetEdits() }
        else -> openRoute(device)
    }

    private fun openRoute(device: DeviceInterface?): Route {
        syncStore?.let { id -> syncRoute(id)?.let { return it } }
        if (phoneOpen) return phoneRoute()
        if (orgOpen) orgRoute(device)?.let { return it }
        approvalRoute(device)?.let { return it }
        val chosen = store ?: return storesRoute(device)
        // The store as it is now, since edits change its names; a store that
        // closed meanwhile, such as a removed file, leads back to the list.
        val open = env.vault.stores().firstOrNull { it.id == chosen.id }
        if (open == null) {
            store = null
            entry = null
            recipientsOpen = false
            forgetEdits()
            return storesRoute(device)
        }
        store = open
        val editor = env.vault.editor(open.id)
        val edits = env.vault.edits(open.id)
        conflicts?.let { return Route.Conflicts(open, it, saveProblem) }
        recipientDraft?.let { return Route.AddRecipient(open, it.name, it.publicKey, it.problem) }
        // The edit field lets its value be copied, so a stored secret leaves
        // it as soon as a policy forbidding copying arrives, whether the
        // form is open or its value is still being read.
        if (draft?.original != null && !env.managed.allowCopy) {
            draft = null
            saveProblem = null
            editRefused = true
        }
        // A store whose view stops taking writes, such as a store file whose
        // merge brought in a recipient this phone cannot encrypt to, closes
        // its form; the store's notice says why.
        if (draft != null && !edits.writable) {
            draft = null
            saveProblem = null
        }
        draft?.let {
            return Route.EditSecret(open, it.name, it.value, new = it.original == null, env.passwordDefaults(), saveProblem, it.generateProblem, env.managed.allowCopy)
        }
        if (recipientsOpen && editor != null) return recipientsRoute(open, editor, edits)
        val name = entry?.takeIf { it in open.secrets || it in open.otp }
        entry = name
        val repository = env.vault.files.repository(open.id)
        val waiting = repository?.waiting == true
        transferRoute(open, name, edits)?.let { return it }
        if (name == null) return Route.Entries(open, edits, saveProblem, repository = repository != null, waiting = waiting, transferred = transferred)
        val hotp = editor != null && edits == Edits.Allowed && name in open.otp && editor.hotpEntry(open.id, name)
        // The organization's clipboard policy governs the server's stores;
        // a store file, which has an editor, follows the managed configuration alone.
        val allowCopy = env.managed.allowCopy && (editor != null || env.policy?.clipboardAllowed != false)
        val copyTo = transfers.targets(open, name, TransferMode.COPY).isNotEmpty()
        return Route.Entry(open, name, allowCopy, edits, hotp, saveProblem, waiting, copyTo, moveTo = copyTo && edits.writable, transferred)
    }

    /**
     * The screen that copies or moves the entry `name` of `open`. It closes
     * once the entry is gone, no other store can take it, or a move's
     * source takes no writes; what an attempt left halfway stays shown. A
     * chosen store that can no longer be chosen leaves the choice open.
     */
    private fun transferRoute(open: StoreView, name: String?, edits: Edits): Route.Transfer? {
        val current = transfer ?: return null
        val targets = name?.let { transfers.targets(open, it, current.mode) }.orEmpty()
        if (name == null || targets.isEmpty() || (current.mode == TransferMode.MOVE && !edits.writable)) {
            transfer = null
            transferred = transferred ?: current.halfway
            return null
        }
        val kept = if (targets.any { it.store.id == current.chosen && it.refusal == null }) current else current.copy(chosen = null, check = null)
        transfer = kept
        return Route.Transfer(open, name, kept.mode, open.kinds(name), kept.newName, targets, kept.chosen, kept.check, kept.halfway ?: saveProblem)
    }

    /**
     * The organization screen, or its settings, a team or the access reviews on top of it, while
     * the server device can answer for them: signed in, joined and with its
     * stores open; otherwise they close and `null` leads to the stores
     * screen. Without a load since the last lock it starts one, a request of
     * its own, and shows what the previous load left meanwhile. A failed
     * load is not retried until asked.
     */
    private fun orgRoute(device: DeviceInterface?): Route? {
        if (device == null || !inOrganization(device)) {
            closeOrganization()
            return null
        }
        if (reviewPlace != null) return reviewsRoute(device)
        if (settingsEditing?.locks != env.locks) settingsEditing = null
        val known = organization
        if (known != null && known.locks == env.locks) return shownOrganization(known, loading = false)
        // A team belongs to the period it was opened in; a refresh keeps it.
        if (known?.locks != REFRESHING) teamOpen = null
        val before = env.locks
        val unsettled = env.orgReport?.takeIf { it.result == ChangeResult.Unknown }
        // administer saves the log it fetched into the device state.
        work({
            env.persisting {
                val reading = readOrganization(device)
                reading to unsettled?.let { settle(device, it, reading) }
            }
        }) { result ->
            result.onSuccess { (_, settled) -> if (settled != null && env.device === device && env.orgReport === unsettled) env.orgReport = settled }
            if (!orgOpen || env.locks != before) return@work render()
            organization = loaded(before, result.map { it.first })
            result.onSuccess { (reading, _) -> settingsEditing = settingsEditing?.let { read(it, reading.org) } }
            render()
        }
        return shownOrganization(known, loading = true)
    }

    /**
     * The organization as one request read it, with this phone's ID and the
     * changes waiting for a second admin: a failure says why they are not
     * known, and `null` that they were not asked for.
     */
    private class OrganizationReading(val org: Organization, val device: String, val offline: Boolean, val proposals: Result<List<ProposalView>>?) {
        /** The waiting changes as the settings name them, for an admin only. */
        val waiting: WaitingChanges?
            get() = proposals?.takeIf { org.admin }?.fold({ waitingChanges(it, org) }, { WaitingChanges(unknown = true) })
    }

    /**
     * Reads the organization, and with `proposals` or for an admin also the
     * changes waiting for a second admin. The organization shows without
     * them, so their failure is part of the answer.
     */
    private fun readOrganization(device: DeviceInterface, proposals: Boolean = false): OrganizationReading {
        val self = device.deviceId()
        val org = organizationOf(device.adminView(), device.stores().associate { it.id to it.label }, self, env.now())
        val waiting = if (org.admin || proposals) runCatching { device.proposals() } else null
        return OrganizationReading(org.copy(waitingProposals = waiting?.getOrNull()?.size), self, device.offline(), waiting)
    }

    /** What the screen holds after a load at the `locks`th lock; a failed one keeps what it showed before. */
    private fun loaded(locks: Int, reading: Result<OrganizationReading>): LoadedOrganization = reading.fold(
        { LoadedOrganization(locks, it.org, null, it.waiting, it.offline) },
        { LoadedOrganization(locks, organization?.org, env.describe(it), organization?.waiting) },
    )

    /** The screen in front of the organization's four, over what the last load left; it forgets a team that cannot be changed there any more. */
    private fun shownOrganization(known: LoadedOrganization?, loading: Boolean): Route {
        val org = known?.org
        val problem = known?.problem.takeUnless { loading }
        if (settingsOpen) return shownSettings(known, loading, problem)
        val controls = !loading && controls()
        val team = org?.takeIf { it.admin }?.teams?.firstOrNull { it.team == teamOpen }
        if (org == null || team == null) {
            teamOpen = null
            return Route.Organization(org, loading, problem, controls, env.orgReport)
        }
        return Route.OrgTeam(org, team, org.candidatesFor(team), loading, problem, controls, env.orgReport)
    }

    /**
     * The editing once `org` was read: a value the organization has by now
     * is no change any more, and somebody who is no admin any more has
     * nothing to change.
     */
    private fun read(editing: SettingsEditing, org: Organization): SettingsEditing =
        if (!org.admin && editing.draft != SettingsDraft()) {
            noLongerAdmin()
        } else {
            editing.copy(draft = editing.draft.over(org.settings))
        }

    private fun noLongerAdmin() =
        SettingsEditing(env.locks, outcome = SettingsOutcome(env.text(R.string.settings_no_longer_admin), Tone.WARNING))

    private fun shownSettings(known: LoadedOrganization?, loading: Boolean, problem: String?): Route {
        val editing = settingsEditing
        editing?.review?.let { return Route.SettingsReview(it, editing.sending) }
        return Route.OrganizationSettings(
            org = known?.org,
            waiting = known?.waiting,
            draft = editing?.draft ?: SettingsDraft(),
            policies = env.policy?.let { policiesOf(it, env.managed, known?.org?.settings?.offlineReads) },
            loading = loading,
            problem = problem,
            // The values an outcome speaks of arrive with the load.
            outcome = editing?.outcome.takeUnless { loading },
        )
    }

    /**
     * Whether an admin can change roles and teams on the screen: it was
     * read since the last lock, from the server, and no earlier change is
     * still running or unsettled.
     */
    private fun controls(): Boolean {
        val known = organization ?: return false
        return orgOpen && !settingsOpen && reviewPlace == null && known.locks == env.locks && known.problem == null && !known.offline && known.org?.admin == true && env.orgReport?.open != true
    }

    private fun closeOrganization() {
        orgOpen = false
        settingsOpen = false
        settingsEditing = null
        teamOpen = null
        organization = null
        reviewPlace = null
        reviews = null
    }

    /**
     * The access reviews' screen in front. Without a load since the last
     * lock it starts one, as [orgRoute] does for the organization; a failed
     * one is not retried until asked.
     */
    private fun reviewsRoute(device: DeviceInterface): Route {
        val known = reviews
        if (known != null && known.locks == env.locks) return shownReviews(known, loading = false)
        val before = env.locks
        // administer saves the log it fetched into the device state.
        work({
            env.persisting {
                ReviewReading(device.reviews(), device.adminView(), device.stores().associate { it.id to it.label }, device.deviceId())
            }
        }) { result ->
            if (reviewPlace == null || env.locks != before) return@work render()
            reviews = result.fold({ LoadedReviews(before, it, null) }, { LoadedReviews(before, reviews?.reading, env.describe(it)) })
            render()
        }
        return shownReviews(known, loading = true)
    }

    /**
     * The screen for [reviewPlace] over what the last load left. A review
     * the server no longer lists, and the form once no store is left to
     * open a review of, lead back to the list. Neither takes a choice while
     * the reviews load.
     */
    private fun shownReviews(known: LoadedReviews?, loading: Boolean): Route {
        val board = known?.reading?.let { reviewBoardOf(it.reviews, it.view, it.labels, it.self, env.now()) }
        when (val place = reviewPlace) {
            is ReviewPlace.Shown -> board?.reviews?.firstOrNull { it.review == place.review }
                ?.let { return Route.Review(it, place.problem, place.notice, sending = loading) }
            is ReviewPlace.Opening -> if (board != null && board.openable.isNotEmpty()) {
                return Route.OpenReview(board.openable, board.reviewers, place.draft.within(board), place.problem, sending = loading)
            }
            ReviewPlace.Listed, null -> {}
        }
        if (!loading) reviewPlace = ReviewPlace.Listed
        return Route.Reviews(board, loading, known?.problem.takeUnless { loading })
    }

    /** What `change` does to the organization on the screen, or `null` when it cannot be made there. */
    fun review(change: OrgChange): ChangeReview? =
        organization?.org?.takeIf { !working && controls() }?.let { reviewOf(it, change, env.now()) }

    /**
     * Makes the change the person confirmed as `review`. The device key
     * signs without asking while the stores are open, so every change but
     * an empty team, which gives nobody access, authenticates first.
     */
    fun changeOrg(review: ChangeReview) {
        if (!review.possible) return
        val subtitle = R.string.change_confirm_subtitle.takeIf { review.change !is OrgChange.CreateTeam }
        val team = teamOpen
        signed({ controls() && teamOpen == team }, review, subtitle) { device -> make(device, review) }
    }

    /**
     * Authenticates with `subtitle`, or not at all without one, and runs
     * `task`, which signs a change, as one request. Nothing is signed when
     * the stores locked, another request started or `target` left the
     * screen meanwhile. A closed prompt leaves everything as it was. The
     * answer reaches [MainEnvironment.orgReport] whatever became of the
     * screen; the organization read with it only the screen it was made on.
     */
    private fun signed(target: () -> Boolean, review: ChangeReview, subtitle: Int?, task: (DeviceInterface) -> Made) {
        if (working || !target()) return
        val before = env.locks
        val send = send@{
            val device = env.device
            if (working || env.locks != before || !env.unlocked() || device == null || !target()) return@send
            env.orgReport = OrgChangeReport(review, ChangeResult.Running)
            ui = MainUi(route = shownOrganization(organization, loading = true))
            work({
                var made: Made? = null
                try {
                    env.persisting { task(device).also { made = it } }
                } catch (error: Exception) {
                    // Only the save failed: what became of the change is known.
                    made ?: throw error
                }
            }) { result ->
                if (env.device === device) {
                    env.orgReport = result.fold({ it.report }, { OrgChangeReport(review, ChangeResult.Unknown) })
                }
                if (orgOpen && env.locks == before) organization = result.fold({ loaded(before, it.reading) }, { loaded(before, Result.failure(it)) })
                // The screen in front may belong to an activity created since.
                env.requests.redrawLater()
            }
        }
        if (subtitle == null) return send()
        env.confirm(subtitle) { answer ->
            answer.onSuccess { send() }
            answer.onFailure {
                if (it is AuthenticationCancelled || env.locks != before) return@onFailure
                env.orgReport = OrgChangeReport(review, ChangeResult.Failed(changeErrorText(it)))
                render()
            }
        }
    }

    /** What a request made of a change, and the organization it read last. */
    private class Made(val report: OrgChangeReport, val reading: Result<OrganizationReading>)

    /**
     * Makes a change inside a request. The organization is read again right
     * before signing, and nothing is signed when it gives the change other
     * consequences than the person confirmed: the log would, for one, admit
     * a removed person again who is given a role. It is read once more
     * after the change, whatever the answer was.
     */
    private fun make(device: DeviceInterface, review: ChangeReview): Made {
        fun failed(error: Throwable, reading: Result<OrganizationReading>) =
            Made(OrgChangeReport(review, ChangeResult.Failed(changeErrorText(error))), reading)
        val now = runCatching { readOrganization(device, proposals = review.needsSecondAdmin) }
        val current = now.getOrElse { return failed(it, now) }
        if (!current.org.admin || reviewOf(current.org, review.change, env.now()) != review) {
            return Made(OrgChangeReport(review, ChangeResult.Stale), now)
        }
        // Without the proposals that wait already, a lost answer could not be told from an older proposal.
        val waiting = current.proposals.takeIf { review.needsSecondAdmin }?.getOrElse { return failed(it, now) }.orEmpty()
        val outcome = runCatching { device.administerOrg(review.change) }
        val after = runCatching { readOrganization(device, proposals = review.needsSecondAdmin && outcome.isFailure) }
        val report = outcome.fold(
            {
                OrgChangeReport(
                    review,
                    when (it) {
                        ChangeOutcome.Recorded -> ChangeResult.Recorded(after.getOrNull()?.let { reading -> followUp(device, reading, review) })
                        is ChangeOutcome.Proposed -> ChangeResult.Proposed
                    },
                )
            },
            {
                val refusal = changeErrorText(it).takeIf { _ -> refuses(it) }
                val unsettled = OrgChangeReport(review, ChangeResult.Unknown, waiting.map { proposal -> proposal.proposal }.toSet(), refusal)
                after.fold({ reading -> settle(device, unsettled, reading) }, { unsettled })
            },
        )
        return Made(report, after)
    }

    /**
     * What `reading` says about a change whose answer was lost; runs inside
     * a request. A proposal is looked for even when the viewer is no admin
     * any more.
     */
    private fun settle(device: DeviceInterface, report: OrgChangeReport, reading: OrganizationReading): OrgChangeReport {
        val proposals = if (report.review.needsSecondAdmin) (reading.proposals ?: runCatching { device.proposals() }).getOrNull() else null
        val result = resolve(report, reading.org, reading.device, proposals)
        return report.copy(result = if (result is ChangeResult.Recorded) ChangeResult.Recorded(followUp(device, reading, report.review)) else result)
    }

    /** What is left to do after a recorded change, or `null` when the server does not say. */
    private fun followUp(device: DeviceInterface, reading: OrganizationReading, review: ChangeReview): FollowUp? =
        runCatching { followUp(device.pendingActions(), reading.org, review.change, env.now()) }.getOrNull()

    /** Puts the last change away; one that is not settled stays, since no other may follow it before. */
    fun dismissReport() {
        if (env.orgReport?.open == true) return
        env.orgReport = null
        render()
    }

    /** Opens the team with the ID `team`, which only an admin changes. */
    fun openTeam(team: String) {
        if (working || !controls()) return
        teamOpen = team
        render()
    }

    /** The Sync section of store `id`, or `null` once the store is no longer listed. */
    private fun syncRoute(id: String): Route.Sync? {
        val file = env.vault.files.listed().firstOrNull { it.id == id }
        val settings = file?.git
        if (file == null || settings == null) {
            syncStore = null
            syncProblem = null
            return null
        }
        return Route.Sync(id, file.label, SyncInfo.of(settings), open = env.vault.stores().any { it.id == id }, syncProblem)
    }

    /** The step of adding a repository that the kept state and the last answer call for. */
    private fun repositoryRoute(): Route.AddRepository {
        val pending = env.pendingRepositories.load()
        val problem = repositoryProblem
        if (pending == null || repositoryEditing) {
            val typed = repositoryDraft
                ?: pending?.let { RepositoryDraft(it.label, it.url, it.branch, it.path) }
                ?: RepositoryDraft("", "", DEFAULT_BRANCH, "")
            return Route.AddRepository(
                RepositoryStep.FORM,
                typed.label,
                typed.url,
                typed.branch,
                typed.path,
                publicKey = pending?.publicKey,
                keyFingerprint = pending?.publicKey?.let(KeyFingerprints::short),
                problem = problem,
            )
        }
        val confirming = pending.hostKey != null && pending.hostKeyConfirmed == null
        return Route.AddRepository(
            if (confirming) RepositoryStep.HOST_KEY else RepositoryStep.DEPLOY_KEY,
            pending.label,
            pending.url,
            pending.branch,
            pending.path,
            publicKey = pending.publicKey,
            keyFingerprint = KeyFingerprints.short(pending.publicKey),
            hostFingerprint = pending.hostKey?.let(KeyFingerprints::ssh),
            problem = problem,
        )
    }

    /**
     * The recipients of `open`; only other recipients of a writable store
     * can be removed. The command names the store's document, which is
     * the file the person copies to the computer.
     */
    private fun recipientsRoute(open: StoreView, editor: StoreEditor, edits: Edits): Route.Recipients {
        val file = env.vault.files.listed().firstOrNull { it.id == open.id }
        return Route.Recipients(
            store = open,
            recipients = editor.recipients(open.id).map {
                RecipientRow(it.name, it.publicKey, it.device, it.supported, removable = !it.device && edits == Edits.Allowed)
            },
            edits = edits,
            command = storeAddCommand(file?.name ?: open.label, file?.label ?: open.label),
            saveProblem = saveProblem,
        )
    }

    /**
     * The account page of the server, once the server said that it has one.
     * It is asked once per unlock beside the requests, so the screen neither
     * waits for the answer nor holds back what the person does meanwhile.
     */
    private fun accountPage(): String? {
        val device = env.device ?: return null
        val known = accountPage?.takeIf { it.device === device }
        if (known?.asking == Asking.RUNNING) return null
        if (known?.locks == env.locks) return known.url
        val url = accountPageUrl(device.serverUrl())
        val asked = AccountPage(device, env.locks, Asking.RUNNING)
        accountPage = asked
        env.askServer { result ->
            // The device this answers for may be gone.
            if (accountPage !== asked) return@askServer
            accountPage = result.fold(
                { asked.copy(asking = Asking.ANSWERED, url = url.takeIf { _ -> it.passkeys }) },
                { asked.copy(asking = Asking.FAILED) },
            )
            // Any other screen may show a value that a redraw hides.
            if (ui.route is Route.ThisPhone) render()
        }
        return null
    }

    /** Opens the page of the person's account in the browser. */
    fun openAccountPage() {
        val url = (ui.route as? Route.ThisPhone)?.accountPage ?: return
        runCatching { env.browse(url) }.onFailure(::failed)
    }

    /** This phone's screen; reading the recipient from the key store is a request of its own. */
    private fun phoneRoute(): Route {
        // Asked first, since it reads the device, which the recipient's request holds.
        val page = accountPage()
        val name = env.deviceName
        val repositories = env.vault.files.listed().mapNotNull { file ->
            file.git?.let { RepositoryRow(file.id, file.label, KeyFingerprints.short(it.publicKey)) }
        }
        val autofill = autofillStatus(env.autofill())
        if (env.keyTier == null) return Route.ThisPhone(null, name, null, repositories, autofill, accountPage = page)
        val known = recipient
        if (known != null) {
            return Route.ThisPhone(known, name, recipientCommand(known, name), repositories, autofill, rotationNotice(env.vault.keyRotation), page)
        }
        work({ env.recipient() }) { result ->
            result.fold(
                {
                    recipient = it
                    render()
                },
                {
                    phoneOpen = false
                    failed(it)
                },
            )
        }
        return Route.Busy(env.text(R.string.this_phone_reading))
    }

    private fun storesRoute(device: DeviceInterface?): Route.Stores {
        val vault = env.vault
        val signIn = device != null && !device.signedIn()
        val restoreError = env.restoreError
        return Route.Stores(
            stores = vault.listed().map {
                StoreRow(
                    it.label,
                    it.view,
                    it.file,
                    it.problem?.let(env::describe),
                    fileId = it.fileId,
                    unsaved = it.unsaved,
                    repository = it.git != null,
                    waiting = it.git?.waiting == true,
                    hostKeyChanged = it.git?.presented != null,
                )
            },
            offline = vault.offline(),
            deviceProblem = joinProblem?.let(env::describe) ?: env.deviceProblem(),
            autofill = autofillStatus(env.autofill()).step,
            unlockChoices = env.managed.unlockChoices(env.policy?.unlockMaxSeconds?.toInt()),
            unlockSeconds = env.unlockSeconds(),
            // A new device would replace the saved one that failed to restore.
            canConnect = device == null && restoreError == null,
            problem = saveProblem ?: (decided as? Decided.Failed)?.problem,
            signIn = signIn,
            restoreFailed = restoreError != null,
            join = joinProblem != null,
            outdated = env.policy?.takeIf { it.outdated }?.minClientVersion,
            keyMove = keyMoveNotices(vault.keyMove) + listOfNotNull(rotationNotice(vault.keyRotation)),
            organization = inOrganization(device),
            report = env.orgReport,
            pending = if (inOrganization(device)) pendingDevices.rows(env.locks) else emptyList(),
            approvalNotice = (decided as? Decided.Done)?.notice,
        )
    }

    /**
     * The notices of a key move that is not done: the store files other
     * classic recipients keep on this phone's previous key, named with
     * those recipients, and server stores waiting for an admin.
     */
    private fun keyMoveNotices(move: KeyMove?): List<String> {
        if (move == null) return emptyList()
        val blocked = move.blocked.takeIf { it.isNotEmpty() }?.joinToString("; ") { store ->
            "${store.label} (${store.recipients.joinToString(", ")})"
        }
        return listOfNotNull(
            blocked?.let { env.text(R.string.keys_move_blocked, it) },
            env.text(R.string.keys_move_server_waiting).takeIf { move.serverWaiting },
        )
    }

    /** What the last run of the store-file key rotation came to, in words; `null` when none ran. */
    private fun rotationNotice(status: RotationStatus?): String? = when {
        status == null -> null
        status.done -> env.text(R.string.keys_rotation_done)
        status.problem != null -> env.describe(status.problem)
        else -> env.text(R.string.keys_rotation_waiting, status.waiting.joinToString(", "))
    }

    /**
     * Replaces the store-file key: asks the next authentication to start a
     * rotation, then authenticates and runs it, opening the stores first
     * when they are closed. The recipient shown is read again afterwards,
     * since a rotation that finished changed it.
     */
    fun rotateKey() {
        if (working) return
        busy(R.string.keys_rotating)
        work({ env.requestKeyRotation() }) { requested ->
            requested.onFailure { return@work failed(it) }
            env.rotateStoreFiles { result ->
                recipient = null
                result.onFailure(::failed)
                result.onSuccess { render() }
            }
        }
    }

    /** Drops the draft, the transfer, the conflicts and the last save problem; the core forgets unsaved edits on its own when it locks. */
    private fun forgetEdits() {
        draft = null
        recipientDraft = null
        conflicts = null
        saveProblem = null
        transfer = null
        transferred = null
    }

    /** The add-file screen, once the keys exist; creating them is a request of its own. */
    private fun addFileRoute() {
        val known = recipient
        if (known != null) {
            ui = MainUi(route = Route.AddFile(known, recipientCommand(known, env.deviceName), addProblem))
            return
        }
        busy(R.string.add_file_keys)
        work({
            env.ensureKeys()
            env.recipient()
        }) { result ->
            result.onSuccess {
                recipient = it
                render()
            }
            result.onFailure {
                adding = false
                failed(it)
            }
        }
    }

    /** Hides shown values and codes, as when the screen goes out of sight. */
    fun hide() {
        ui = ui.copy(value = Shown.Hidden, code = Shown.Hidden, liveCode = null)
    }

    fun back() {
        when {
            ui.route is Route.BrowserSignIn -> passkeyRefused = false
            adding -> {
                adding = false
                addProblem = null
            }
            creating -> {
                creating = false
                createProblem = null
                migrating = false
            }
            repositoryOpen && repositoryEditing && env.pendingRepositories.load() != null -> {
                repositoryEditing = false
                repositoryDraft = null
                repositoryProblem = null
            }
            repositoryOpen -> closeRepositorySetUp()
            connecting -> connecting = false
            syncStore != null -> {
                syncStore = null
                syncProblem = null
            }
            phoneOpen -> phoneOpen = false
            // A change on its way is answered on the review.
            settingsEditing?.sending == true -> return
            settingsEditing?.review != null -> settingsEditing = settingsEditing?.copy(review = null)
            settingsOpen -> {
                settingsOpen = false
                settingsEditing = null
            }
            teamOpen != null -> teamOpen = null
            reviewPlace == ReviewPlace.Listed -> {
                reviewPlace = null
                reviews = null
            }
            reviewPlace != null -> reviewPlace = ReviewPlace.Listed
            orgOpen -> closeOrganization()
            // An approval on its way is answered on its screen.
            approval?.step == ApprovalStep.Sending -> return
            approval != null -> approval = null
            conflicts != null -> conflicts = null
            transfer != null -> transfer = null
            recipientDraft != null -> recipientDraft = null
            draft != null -> draft = null
            recipientsOpen -> recipientsOpen = false
            entry != null -> entry = null
            else -> store = null
        }
        transferred = null
        saveProblem = null
        render()
    }

    /** Opens the approval of a listed pending device; one the organization approves by itself needs none. */
    fun openPending(device: String) {
        val owner = env.device ?: return
        val listed = (ui.route as? Route.Stores)?.pending ?: return
        val row = listed.firstOrNull { it.device == device && !it.automatic && it.device !in deciding } ?: return
        approval = Approval(owner, env.locks, row)
        decided = null
        saveProblem = null
        render()
    }

    /** Keeps what the person typed of the new device's code; typing puts the last problem away. */
    fun typeApproval(text: String) {
        approving<ApprovalStep.Typing> { it.copy(typed = text, step = ApprovalStep.Typing()) }
    }

    fun startScan() {
        if (env.hasCamera) approving<ApprovalStep.Typing> { it.copy(step = ApprovalStep.Scanning) }
    }

    fun stopScan() {
        approving<ApprovalStep.Scanning> { it.copy(step = ApprovalStep.Typing()) }
    }

    /** The person did not allow the camera, or none opens. */
    fun cameraUnavailable() {
        val unavailable = ApprovalStep.Typing(env.text(R.string.scan_camera_denied))
        when (approval?.step) {
            is ApprovalStep.Typing -> approving<ApprovalStep.Typing> { it.copy(step = unavailable) }
            ApprovalStep.Scanning -> approving<ApprovalStep.Scanning> { it.copy(step = unavailable) }
            ApprovalStep.Confirming, ApprovalStep.Sending, null -> Unit
        }
    }

    /** Changes the open approval while it stands at the step `S`, and returns what it became. */
    private inline fun <reified S : ApprovalStep> approving(change: (Approval) -> Approval): Approval? {
        val changed = change(approval?.takeIf { it.step is S } ?: return null)
        approval = changed
        val shown = ui.route as? Route.ApproveDevice
        // Drawn at once, since a typed letter must not wait for a request; after a lock the route closes instead.
        if (shown != null && env.locks == changed.locks) ui = ui.copy(route = shown.copy(typed = changed.typed, step = changed.step)) else render()
        return changed
    }

    /**
     * Takes the text of a QR code the camera read and says whether the
     * camera is done: a link of the chosen device asks the person to
     * authenticate for the approval, and one of another device or
     * organization approves nothing.
     */
    fun scanned(text: String): Boolean {
        val current = approval?.takeIf { it.step == ApprovalStep.Scanning } ?: return true
        // The device must not be read while a request holds it; the next frame tries again.
        if (working) return false
        val problem = when (checkScan(approvalLinkOf(text), current.owner.organization(), current.row.device)) {
            ScanCheck.NotALink -> return false
            ScanCheck.Matches -> null
            ScanCheck.OtherDevice -> R.string.scan_other_device
            ScanCheck.OtherOrganization -> R.string.scan_other_organization
        }
        if (problem == null) {
            approve(approving<ApprovalStep.Scanning> { it.copy(step = ApprovalStep.Confirming) }, text)
        } else {
            approving<ApprovalStep.Scanning> { it.copy(step = ApprovalStep.Typing(env.text(problem))) }
        }
        return true
    }

    /** Approves the device whose code or fingerprint the person typed. */
    fun approveTyped() {
        val typed = approval?.typed?.takeIf { it.isNotBlank() } ?: return
        approve(approving<ApprovalStep.Typing> { it.copy(step = ApprovalStep.Confirming) }, typed)
    }

    /**
     * Authenticates, since the device key signs without asking while the
     * stores are open and the approved device gets lasting access, and has
     * the core compare `proof` with the keys the server lists for the
     * device and sign its approval. Nothing is signed when the approval the
     * prompt was opened for is no longer the one in front: after a lock,
     * Back or another device in the app.
     */
    private fun approve(confirming: Approval?, proof: String) {
        if (confirming?.step != ApprovalStep.Confirming) return
        env.confirm(R.string.approve_confirm_subtitle) { answer ->
            if (approval !== confirming || env.locks != confirming.locks || env.device !== confirming.owner) return@confirm
            answer.onFailure { error ->
                val problem = if (error is AuthenticationCancelled) null else env.describe(error)
                approving<ApprovalStep.Confirming> { it.copy(step = ApprovalStep.Typing(problem)) }
            }
            answer.onSuccess {
                approving<ApprovalStep.Confirming> { it.copy(step = ApprovalStep.Sending) }
                decide(confirming.owner, confirming.row.device) { device ->
                    when (device.administerOrg(OrgChange.ApproveDevice(confirming.row.device, proof))) {
                        ChangeOutcome.Recorded -> R.string.approved_notice
                        is ChangeOutcome.Proposed -> R.string.approval_proposed
                    }
                }
            }
        }
    }

    /**
     * Refuses a pending device the person does not recognize, from the
     * stores screen or from its approval. It gives nobody access, so it
     * asks for no authentication.
     */
    fun refuse(device: String) {
        val owner = env.device ?: return
        if (device in deciding) return
        if (approval != null) approving<ApprovalStep.Typing> { it.copy(step = ApprovalStep.Sending) } ?: return
        decide(owner, device) {
            it.refuseDevice(device)
            R.string.refused_notice
        }
    }

    /**
     * Runs `task`, which decides about the pending device `pending` and
     * answers with the notice of its success, as a request that waits for
     * the ones before it. Nothing is decided once the stores locked. The
     * stores screen shows what became of it, and the approval screen the
     * failure of a decision made there. A lock while it runs wins: the
     * answer is dropped, and the next unlock reads the list afresh.
     */
    private fun decide(owner: DeviceInterface, pending: String, task: (DeviceInterface) -> Int) {
        val locks = env.locks
        val sending = approval
        deciding += pending
        decided = null
        saveProblem = null
        work({
            if (env.locks != locks || !owner.unlocked()) throw MobileException.Locked()
            var notice: Int? = null
            try {
                env.persisting { task(owner).also { notice = it } }
            } catch (error: Exception) {
                // Only the save failed: the server took the decision.
                notice ?: throw error
            }
        }) { result ->
            deciding -= pending
            if (env.locks != locks || env.device !== owner) return@work render()
            pendingDevices.expire(locks, settled = pending.takeIf { result.isSuccess })
            val open = sending != null && approval === sending
            result.onSuccess {
                if (open) approval = null
                // The failure of another decision stays until it was seen.
                if (decided !is Decided.Failed) decided = Decided.Done(env.text(it))
            }
            result.onFailure {
                if (open) approval = sending?.copy(step = ApprovalStep.Typing(env.describe(it))) else decided = Decided.Failed(env.describe(it))
            }
            // Any other screen may show a value that a redraw hides.
            if (ui.route is Route.Stores || ui.route is Route.ApproveDevice) render()
        }
    }

    /** Leaves the welcome or the stores screen for the set-up of a server device. */
    fun connect() {
        connecting = true
        render()
    }

    /** Opens the screen that shows this phone as a recipient, and asks a server that did not answer again. */
    fun openPhone() {
        if (accountPage?.asking == Asking.FAILED) accountPage = null
        phoneOpen = true
        render()
    }

    /** Opens the organization screen, which reads the organization afresh. */
    fun openOrganization() {
        closeOrganization()
        orgOpen = true
        render()
    }

    /** Reads the organization again, keeping what the screen shows until the answer arrives. */
    fun refreshOrganization() {
        if (working || !orgOpen || settingsEditing?.review != null) return
        organization = organization?.copy(locks = REFRESHING)
        settingsEditing = settingsEditing?.copy(outcome = null)
        render()
    }

    /**
     * Opens the organization's settings, which reads the organization again
     * together with the changes waiting for a second admin.
     */
    fun openSettings() {
        if (working || !orgOpen) return
        settingsOpen = true
        settingsEditing = null
        organization = organization?.copy(locks = REFRESHING)
        render()
    }

    /** Opens the access reviews, which reads them afresh. */
    fun openReviews() {
        if (working || !orgOpen) return
        reviewPlace = ReviewPlace.Listed
        reviews = null
        render()
    }

    /** Reads the access reviews again, keeping what the list shows until the answer arrives. */
    fun refreshReviews() {
        if (working || reviewPlace != ReviewPlace.Listed) return
        readReviewsAgain()
        render()
    }

    /** Has the next render read the access reviews, which keep what they show until the answer arrives. */
    private fun readReviewsAgain() {
        reviews = reviews?.copy(locks = REFRESHING)
    }

    fun showReview(review: String) {
        if (working || reviewPlace != ReviewPlace.Listed) return
        reviewPlace = ReviewPlace.Shown(review)
        render()
    }

    /** Opens the form for a review where the person may open one; the only store there is comes chosen. */
    fun startReview() {
        if (working) return
        val stores = (ui.route as? Route.Reviews)?.board?.openable.orEmpty()
        if (stores.isEmpty()) return
        reviewPlace = ReviewPlace.Opening(ReviewDraft(store = stores.singleOrNull()?.store))
        render()
    }

    fun chooseReviewStore(store: String) = editReview { it.copy(store = store) }

    fun toggleReviewer(user: String) = editReview { it.copy(reviewers = if (user in it.reviewers) it.reviewers - user else it.reviewers + user) }

    /** Takes the last day for decisions, as the start of that day in UTC. */
    fun chooseReviewDay(utcMillis: Long) = editReview { it.copy(day = utcMillis) }

    private fun editReview(change: (ReviewDraft) -> ReviewDraft) {
        val place = reviewPlace as? ReviewPlace.Opening ?: return
        if (working) return
        reviewPlace = ReviewPlace.Opening(change(place.draft))
        render()
    }

    /**
     * Opens the review and shows it. The server offers no way to close a
     * review, so an attempt whose answer was lost says that the review may
     * be open all the same. Unless the server refused, the list is read
     * again: it lacks the new review or the grants made since it was read.
     */
    fun submitReview() {
        if (working) return
        val place = reviewPlace as? ReviewPlace.Opening ?: return
        val device = env.device ?: return
        val shown = ui.route as? Route.OpenReview ?: return
        val (store, chosen, day) = shown.draft
        val missing = reviewDraftProblem(shown.draft, env.now())
        if (missing != null || store == null || day == null) {
            reviewPlace = place.copy(problem = missing?.let { env.text(it) })
            return render()
        }
        val reviewers = shown.reviewers.map { it.user }.filter { it in chosen }
        val before = env.locks
        ui = MainUi(route = shown.copy(problem = null, sending = true))
        work({ env.persisting { device.openReview(store, reviewers, dueOf(day).toULong()) } }) { result ->
            result.onSuccess { replaceReview(before, it) }
            if (result.exceptionOrNull()?.let(::refuses) != true) readReviewsAgain()
            // Going back meanwhile gave the form up. A lock did not, and the form would open a second review.
            if (reviewPlace === place) {
                reviewPlace = result.fold(
                    { ReviewPlace.Shown(it.review, notice = env.text(R.string.review_opened)) },
                    {
                        val problem = describeReview(R.string.review_open_refused, it)
                        place.copy(problem = if (refuses(it)) problem else env.text(R.string.review_maybe_opened, problem))
                    },
                )
            }
            render()
        }
    }

    /**
     * Records the person's decision on the grant of `holder`. A revoke
     * leaves the grant in place until an admin runs the pending actions,
     * which the notice says. An answer that was lost leaves open what the
     * server recorded, so the reviews are read again, and while that fails
     * the decision on the screen can be sent once more.
     */
    fun decide(review: String, holder: GrantHolder, decision: ReviewDecision) {
        if (working) return
        val place = (reviewPlace as? ReviewPlace.Shown)?.takeIf { it.review == review } ?: return
        val device = env.device ?: return
        val shown = ui.route as? Route.Review ?: return
        val item = shown.row.items.firstOrNull { it.holder == holder } ?: return
        if (!item.decidable || (item.decision == decision && reviews?.problem == null)) return
        val before = env.locks
        ui = MainUi(route = shown.copy(problem = null, notice = null, sending = true))
        work({ env.persisting { device.decideReview(review, holder, decision) } }) { result ->
            result.onSuccess { replaceReview(before, it) }.onFailure { if (!refuses(it)) readReviewsAgain() }
            if (reviewPlace === place) {
                reviewPlace = result.fold(
                    { ReviewPlace.Shown(review, notice = if (decision == ReviewDecision.REVOKE) env.text(R.string.review_revoke_pending) else null) },
                    { ReviewPlace.Shown(review, problem = describeReview(R.string.review_decide_refused, it)) },
                )
            }
            render()
        }
    }

    /** Puts the server's answer in place of the review it is about, unless a lock since the `locks`th dropped the list. */
    private fun replaceReview(locks: Int, answer: ReviewView) {
        val known = reviews?.takeIf { it.locks == locks } ?: return
        val reading = known.reading ?: return
        val others = reading.reviews.filter { it.review != answer.review }
        val opened = others.size == reading.reviews.size
        reviews = known.copy(reading = reading.copy(reviews = others + answer, view = if (opened) reading.view.withGrantsOf(answer) else reading.view))
    }

    private fun describeReview(refused: Int, error: Throwable): String {
        val text = reviewErrorText(refused, error) ?: return env.describe(error)
        return env.text(text.text, *text.args.toTypedArray())
    }

    /** The organization as the settings screen shows it to an admin who may change something now, or `null`. */
    private fun editableOrganization(): Organization? =
        organization?.takeIf { settingsOpen && !working && it.locks == env.locks && settingsEditing?.review == null }?.org?.takeIf { it.admin }

    /** Takes the values the admin chose; nothing leaves the phone before [confirmSettings]. */
    fun editSettings(draft: SettingsDraft) {
        val org = editableOrganization() ?: return
        settingsEditing = SettingsEditing(env.locks, draft.over(org.settings))
        render()
    }

    /** What one request read for a review. */
    private class ReadReview(val reading: OrganizationReading, val change: SettingsChange, val notices: List<SettingsNotice>)

    /**
     * Opens the review of the chosen values. The old values, the waiting
     * changes and the warnings are read for it, so the admin confirms
     * against the organization as it is now.
     */
    fun reviewSettings() {
        val shown = editableOrganization() ?: return
        val device = env.device ?: return
        val editing = settingsEditing ?: return
        if (editing.draft.changeFrom(shown.settings).empty) return
        val before = env.locks
        ui = MainUi(route = shownOrganization(organization, loading = true))
        work({
            env.persisting {
                val reading = readOrganization(device)
                val org = reading.org
                val change = editing.draft.changeFrom(org.settings)
                ReadReview(reading, change, if (org.admin && !change.empty) device.settingsNotices(change) else emptyList())
            }
        }) { result ->
            // Going back or a lock meanwhile gave the review up.
            if (settingsEditing !== editing || env.locks != before) return@work render()
            settingsEditing = result.fold(
                { read ->
                    val (org, change) = read.reading.org to read.change
                    organization = loaded(before, Result.success(read.reading))
                    when {
                        !org.admin -> noLongerAdmin()
                        change.empty -> SettingsEditing(before, outcome = unchanged())
                        else -> editing.copy(
                            review = SettingsReview(org.settings, change, read.notices, read.reading.waiting ?: WaitingChanges(unknown = true), org.signingAdmins.size, org.classicRecovery),
                            outcome = null,
                        )
                    }
                },
                { editing.copy(outcome = SettingsOutcome(env.describe(it), Tone.ERROR)) },
            )
            render()
        }
    }

    private fun unchanged() = SettingsOutcome(env.text(R.string.admin_unchanged), Tone.INFO)

    /**
     * Sends the reviewed change once the person authenticated for it, since
     * the device key signs without asking while the stores are open. An
     * answer for a review that a lock ended meanwhile sends nothing.
     */
    fun confirmSettings() {
        if (working) return
        val editing = settingsEditing ?: return
        val review = editing.review?.takeUnless { it.blocked } ?: return
        env.confirm(R.string.settings_confirm_subtitle) { authenticated ->
            if (authenticated.isSuccess && settingsEditing === editing && editing.locks == env.locks) sendSettings(editing, review)
        }
    }

    /**
     * Makes the change, then drops the organization that was read before
     * it, so the next screen reads what the change left. A request that
     * failed may still have reached the server.
     */
    private fun sendSettings(editing: SettingsEditing, review: SettingsReview) {
        val device = env.device ?: return
        val sending = editing.copy(sending = true)
        settingsEditing = sending
        ui = MainUi(route = Route.SettingsReview(review, sending = true))
        work({ env.persisting { device.administerOrg(OrgChange.ChangeSettings(review.change)) } }) { result ->
            organization = null
            // A lock meanwhile dropped the change with the screen, whose next load shows what became of it.
            if (settingsEditing === sending && sending.locks == env.locks) settingsEditing = result.fold(::answered) { changeFailed(editing, it) }
            render()
        }
    }

    private fun answered(outcome: ChangeOutcome) = SettingsEditing(
        env.locks,
        outcome = when (outcome) {
            ChangeOutcome.Recorded -> SettingsOutcome(env.text(R.string.settings_recorded), Tone.INFO)
            is ChangeOutcome.Proposed -> SettingsOutcome(env.text(R.string.settings_proposed), Tone.WARNING)
        },
    )

    /** Keeps what the admin chose, except when the organization already has it. */
    private fun changeFailed(editing: SettingsEditing, error: Throwable): SettingsEditing {
        if ((error as? MobileException.Admin)?.refusal == AdminRefusal.Unchanged) return SettingsEditing(env.locks, outcome = unchanged())
        val text = env.describe(error)
        return editing.copy(
            review = null,
            outcome = SettingsOutcome(if (error is MobileException.Network) env.text(R.string.settings_maybe_recorded, text) else text, Tone.ERROR),
        )
    }

    /** Opens the screen that adds a store file. */
    fun addFile() {
        adding = true
        addProblem = null
        render()
    }

    /** The listed store file that reads the document at `uri`. */
    private fun listedAt(uri: String) = env.vault.files.listed().firstOrNull { it.git == null && it.uri == uri }

    /**
     * Opens and lists the document the person chose. A file that does not
     * open keeps the screen with the reason; one not encrypted to this
     * phone says how to add the phone as a recipient. A document listed
     * already is shown as its store instead, since one document listed
     * twice would open as two stores that save over each other.
     */
    fun fileChosen(uri: String, label: String) {
        if (working) return
        val listed = listedAt(uri)
        if (listed != null) {
            adding = false
            addProblem = null
            store = env.vault.stores().firstOrNull { it.id == listed.id }
            entry = null
            recipientsOpen = false
            forgetEdits()
            return render()
        }
        val file = StoreFile("file-${UUID.randomUUID()}", uri, label)
        busy(R.string.add_file_opening)
        env.addStoreFile(file) { result ->
            result.onSuccess {
                adding = false
                addProblem = null
            }
            result.onFailure { error ->
                addProblem = if (error is MobileException.NotARecipient) env.text(R.string.add_file_not_recipient) else env.describe(error)
                // A document that did not open is not listed, so the
                // lasting access the picker granted is given up.
                val files = env.vault.files
                work({ files.release(uri) }) { render() }
            }
            result.onSuccess { render() }
        }
    }

    /**
     * Opens the screen that adds a store from a git repository, at the step
     * a kept set-up reached, so a deploy key the person already added to
     * the repository stays in use.
     */
    fun addRepository() {
        repositoryOpen = true
        repositoryEditing = false
        repositoryDraft = null
        repositoryProblem = null
        render()
    }

    /** Opens the repository form again, keeping the deploy key. */
    fun editRepository() {
        repositoryEditing = true
        repositoryProblem = null
        render()
    }

    /**
     * Takes the repository form: the core checks the URL's form, then the
     * phone creates the store's deploy key unless the set-up has one, and
     * keeps the set-up. Reaching the host is checked on Connect, so a phone
     * without network can still prepare the key.
     */
    fun submitRepository(label: String, url: String, branch: String, path: String) {
        if (working) return
        val typed = RepositoryDraft(label.trim(), url.trim(), branch.trim(), path.trim().removePrefix("/"))
        if (listOf(typed.label, typed.url, typed.branch, typed.path).any { it.isEmpty() }) return
        repositoryDraft = typed
        repositoryProblem = null
        busy(R.string.repository_preparing)
        work({
            env.ensureKeys()
            try {
                env.sshHostKey(typed.url)
            } catch (error: GitException.RemoteInvalid) {
                throw error
            } catch (_: GitException) {
                // An unreachable host is reported when the person connects.
            }
            val pending = env.pendingRepositories.load()
            env.pendingRepositories.save(
                if (pending == null) {
                    newRepository(typed)
                } else {
                    val sameHost = pending.url == typed.url
                    pending.copy(
                        label = typed.label,
                        url = typed.url,
                        branch = typed.branch,
                        path = typed.path,
                        hostKey = pending.hostKey.takeIf { sameHost },
                        hostKeyConfirmed = pending.hostKeyConfirmed.takeIf { sameHost },
                    )
                },
            )
        }) { result ->
            result.onSuccess {
                repositoryEditing = false
                repositoryDraft = null
            }
            result.onFailure { repositoryProblem = repositoryProblem(it) }
            render()
        }
    }

    /** A set-up with a new deploy key, whose seed is overwritten once its public half is known. */
    private fun newRepository(typed: RepositoryDraft): PendingRepository {
        val id = "git-${UUID.randomUUID()}"
        val seed = env.deployKeys.create(id)
        val publicKey = try {
            env.sshPublicKey(seed, deployKeyComment(env.deviceName, typed.label))
        } catch (error: Exception) {
            env.deployKeys.delete(id)
            throw error
        } finally {
            seed.fill(0)
        }
        return PendingRepository(id, typed.label, typed.url, typed.branch, typed.path, publicKey)
    }

    /**
     * Connects to the repository: a host key the person confirmed opens the
     * store at once; otherwise the host's key is fetched for the person to
     * compare, and nothing is trusted before they confirm it.
     */
    fun connectRepository() {
        if (working) return
        val pending = env.pendingRepositories.load() ?: return render()
        if (pending.hostKey != null && pending.hostKeyConfirmed != null) return openRepository(pending)
        repositoryProblem = null
        busy(R.string.repository_connecting)
        work({ env.sshHostKey(pending.url) }) { result ->
            result.onSuccess { env.pendingRepositories.save(pending.copy(hostKey = it, hostKeyConfirmed = null)) }
            result.onFailure { repositoryProblem = repositoryProblem(it) }
            render()
        }
    }

    /** The person compared the host key and it matches: it is pinned, and the store opens. */
    fun confirmHostKey() {
        if (working) return
        val pending = env.pendingRepositories.load() ?: return render()
        if (pending.hostKey == null) return render()
        val pinned = pending.copy(hostKeyConfirmed = env.now())
        env.pendingRepositories.save(pinned)
        openRepository(pinned)
    }

    /** The host key does not match the published one: it is dropped and nothing connects. */
    fun rejectHostKey() {
        val pending = env.pendingRepositories.load() ?: return render()
        env.pendingRepositories.save(pending.copy(hostKey = null, hostKeyConfirmed = null))
        repositoryProblem = RepositoryProblem(Concern.HOST_KEY, env.text(R.string.repository_host_key_rejected))
        render()
    }

    /**
     * Gives up the set-up with its deploy key, which the repository then
     * no longer needs, and its local repository, unless its store got
     * listed, as when a lock while the store opened is what failed the
     * set-up; that store keeps both.
     */
    fun cancelRepository() {
        if (working) return
        val files = env.vault.files
        work({
            env.pendingRepositories.load()?.let { files.abandonRepository(it.id) }
            env.pendingRepositories.clear()
        }) {
            closeRepositorySetUp()
            render()
        }
    }

    /** Leaves the screen that adds a repository, forgetting what it showed; a kept set-up stays. */
    private fun closeRepositorySetUp() {
        repositoryOpen = false
        repositoryEditing = false
        repositoryDraft = null
        repositoryProblem = null
    }

    /**
     * Opens the store of a set-up whose host key is pinned and lists it,
     * after an authentication, then shows its entries. A failure goes back
     * to the step it concerns: the form for the URL, branch or path, the
     * deploy key when the host refused it, and the host key when the host
     * presented another one.
     */
    private fun openRepository(pending: PendingRepository) {
        val hostKey = pending.hostKey ?: return render()
        val confirmed = pending.hostKeyConfirmed ?: return render()
        val settings = GitSettings(pending.url, pending.branch, pending.path, pending.publicKey, hostKey, confirmed)
        val file = StoreFile(pending.id, "", pending.label, pending.path.substringAfterLast('/'), settings)
        repositoryProblem = null
        busy(R.string.repository_opening)
        env.addRepository(file) { result ->
            result.onSuccess {
                env.pendingRepositories.clear()
                closeRepositorySetUp()
                store = env.vault.stores().firstOrNull { it.id == file.id }
                entry = null
                recipientsOpen = false
                forgetEdits()
            }
            result.onFailure { error ->
                if (env.vault.files.listed().any { it.id == file.id }) {
                    // A lock while the store opened fails the request after
                    // the store got listed; the set-up is done then, and the
                    // store opens with the next unlock.
                    env.pendingRepositories.clear()
                    closeRepositorySetUp()
                } else {
                    val problem = repositoryProblem(error)
                    repositoryProblem = problem
                    when {
                        error is GitException.HostKeyMismatch ->
                            env.pendingRepositories.save(pending.copy(hostKey = error.presented, hostKeyConfirmed = null))
                        problem.concern in FORM_CONCERNS -> repositoryEditing = true
                    }
                }
            }
            render()
        }
    }

    private fun repositoryProblem(error: Throwable): RepositoryProblem {
        val text = if (error is MobileException.NotARecipient) env.text(R.string.add_file_not_recipient) else env.describe(error)
        return RepositoryProblem(concernOf(error), text)
    }

    /** Opens the Sync section of the open store, which only a store in a repository has. */
    fun openSync() {
        val open = store ?: return
        openSync(open.id)
    }

    /** Opens the Sync section of store `id`, also of one that did not open. */
    fun openSync(id: String) {
        if (env.vault.files.repository(id) == null) return
        transferred = null
        syncStore = id
        syncProblem = null
        render()
    }

    /**
     * Fetches the branch of the open Sync section's store, then, after an
     * authentication, merges and reads it with the device's key and pushes.
     * A branch that moved on after the fetch waits for the next sync.
     */
    fun syncNow() {
        val id = syncStore ?: return
        if (working) return
        busy(R.string.syncing)
        env.withIdentitiesAfter({ env.vault.files.pullForSync(id) }, { identities, pulled -> env.vault.files.sync(id, identities, pulled) }) { result ->
            syncProblem = null
            result.onSuccess { outcome ->
                when (outcome) {
                    is SaveResult.Conflicts -> {
                        syncStore = null
                        store = env.vault.stores().firstOrNull { it.id == id }
                        entry = null
                        conflicts = outcome.conflicts
                    }
                    is SaveResult.Unwritable -> syncProblem = env.text(R.string.store_read_only, outcome.recipient)
                    SaveResult.NeedsIdentity -> syncProblem = env.text(R.string.sync_moved_on)
                    SaveResult.Saved, SaveResult.Pending -> Unit
                }
            }
            result.onFailure { syncProblem = env.describe(it) }
            render()
        }
    }

    /**
     * Takes `shown`, the key the host presented instead of the pinned one,
     * which the person compared with the host's published key and
     * confirmed, and connects with it. A host that presents yet another key
     * by now pins nothing, and the section shows that key's fingerprint.
     */
    fun trustHostKey(shown: String) {
        val id = syncStore ?: return
        if (working) return
        busy(R.string.repository_connecting)
        env.trustHostKey(id, shown) { result ->
            syncProblem = result.exceptionOrNull()?.let(env::describe)
            render()
        }
    }

    /**
     * Moves from Google Password Manager on a phone without stores: creates
     * the store file the import goes into, then opens the import.
     */
    fun migrate() {
        newFile()
        migrating = true
    }

    /** Opens the import of a Google Password Manager export. */
    fun importCsv() = env.startImport()

    /** Opens the export of a store file for Google Password Manager. */
    fun exportCsv() = env.startExport()

    /** Opens the screen that creates a new store file. */
    fun newFile() {
        migrating = false
        creating = true
        createLabel = ""
        createProblem = null
        render()
    }

    /**
     * Creates the device keys unless they exist, then asks where to create
     * the store file, suggesting `label` plus `.age` as its name.
     */
    fun chooseLocation(label: String) {
        val name = label.trim()
        if (working || name.isEmpty()) return
        createLabel = name
        createProblem = null
        busy(R.string.add_file_keys)
        work({ env.ensureKeys() }) { result ->
            result.onFailure { createProblem = env.describe(it) }
            render()
            if (result.isSuccess) env.createDocument("$name.age")
        }
    }

    /** The picker closed without a document; nothing changes. */
    fun documentCancelled() = render()

    /**
     * Creates the store in the document the picker created, named
     * `fileName`, and lists it, after an authentication: the store's only
     * recipient is this phone. The new store opens at once on its entries.
     * A store that was not created or not written lists nothing and gives
     * up the new document. A document a listed store file reads, which the
     * picker returns when the person confirms overwriting it, is refused
     * and left as it is: an empty store written over it would replace that
     * store's secrets and list one document twice.
     */
    fun documentCreated(uri: String, fileName: String) {
        // A recreated screen has lost the label; the file name stands in.
        val label = createLabel.ifEmpty { fileName.removeSuffix(".age") }
        val listed = listedAt(uri)
        if (listed != null) {
            creating = true
            createLabel = label
            createProblem = env.text(R.string.create_file_listed, listed.label)
            return render()
        }
        val file = StoreFile("file-${UUID.randomUUID()}", uri, label, fileName)
        busy(R.string.create_file_creating)
        env.createStoreFile(file, env.deviceName) { result ->
            result.onSuccess {
                creating = false
                createLabel = ""
                createProblem = null
                store = env.vault.stores().firstOrNull { it.id == file.id }
                entry = null
                forgetEdits()
                recipientsOpen = false
                render()
                if (migrating) {
                    migrating = false
                    env.startImport()
                }
            }
            result.onFailure { error -> createFailed(file, label, error) }
        }
    }

    /**
     * Shows why the created document cannot be kept, such as a provider
     * that grants no lasting access, and gives it up unless a listed store
     * file reads it.
     */
    fun createRefused(uri: String, error: Throwable) {
        creating = true
        createProblem = env.describe(error)
        work({ env.vault.files.abandon(uri) }) { render() }
    }

    /**
     * Keeps the create screen with the reason, and gives up the new
     * document unless a listed store file reads it, as when the store got
     * listed and a lock while the request ran is the failure.
     */
    private fun createFailed(file: StoreFile, label: String, error: Throwable) {
        creating = true
        createLabel = label
        createProblem = env.describe(error)
        val files = env.vault.files
        work({ files.abandon(file.uri) }) { render() }
    }

    fun openStore(open: StoreView) {
        store = open
        decided = null
        recipientsOpen = false
        transfer = null
        transferred = null
        saveProblem = null
        render()
    }

    fun openEntry(name: String) {
        entry = name
        transfer = null
        transferred = null
        saveProblem = null
        render()
    }

    /** Opens the screen that copies or moves the open entry to another store; an only choice is made already. */
    fun openTransfer(mode: TransferMode) {
        val open = store ?: return
        val name = entry ?: return
        if (working) return
        if (!env.unlocked()) return render()
        val only = transfers.targets(open, name, mode).filter { it.refusal == null }.singleOrNull()
        transfer = Transfer(mode, name, only?.store?.id)
        transferred = null
        saveProblem = null
        render()
    }

    /** Takes the store `id` as the target, keeping the name typed so far; the transfer needs a new check. */
    fun chooseTarget(id: String, newName: String) {
        if (working) return
        transfer = transfer?.copy(newName = newName, chosen = id, check = null)
        saveProblem = null
        render()
    }

    /** The transfer the screen shows, to `newName` of the chosen store. */
    private fun transferJob(newName: String): TransferJob? {
        val shown = ui.route as? Route.Transfer ?: return null
        return TransferJob(shown.store.id, shown.name, shown.chosen ?: return null, newName, shown.mode, shown.kinds)
    }

    /** Checks the transfer to `newName` of the chosen store; the screen then shows what the person has to know. */
    fun checkTransfer(newName: String) {
        if (working) return
        if (!env.unlocked()) return render()
        val job = transferJob(newName.trim()) ?: return
        transfer = transfer?.copy(newName = job.newName, check = null, halfway = null)
        saveProblem = null
        busy(R.string.transfer_checking)
        work({ env.persisting { transfers.check(job, env::describe) } }) { result ->
            result.onSuccess { transfer = transfer?.copy(check = it) }
            result.onFailure { saveProblem = env.describe(it) }
            render()
        }
    }

    /**
     * Copies or moves the entry as the last check found it. With `replace`
     * the person confirmed that what the target holds under the name is
     * lost; without it such a transfer does not run.
     */
    fun runTransfer(replace: Boolean) {
        if (working) return
        if (!env.unlocked()) return render()
        val check = transfer?.check ?: return
        if (check.replaces && !replace) return
        val job = transferJob(check.newName)?.copy(kinds = check.kinds, overwrite = if (replace) check.taken else emptySet()) ?: return
        val source = store ?: return
        val target = env.vault.stores().firstOrNull { it.id == job.target } ?: return render()
        transfer = transfer?.copy(halfway = null)
        saveProblem = null
        busy(if (job.mode == TransferMode.COPY) R.string.transfer_copying else R.string.transfer_moving)
        when {
            check.again && !replace -> moveAgain(job, source, target)
            env.vault.editor(job.target) != null -> intoFile(job, source, target)
            else -> intoServer(job, source, target)
        }
    }

    /** Writes `job` into a store file, saves that, and then finishes a move. */
    private fun intoFile(job: TransferJob, source: StoreView, target: StoreView) {
        work({ env.persisting { transfers.intoFile(job) } }) { result ->
            val write = result.getOrElse { return@work transferFailed(target, it) }
            val kept = {
                transfer = null
                store = env.vault.stores().firstOrNull { it.id == target.id } ?: target
                entry = null
                val text = env.text(R.string.transfer_source_keeps, source.label, job.name).takeIf { job.mode == TransferMode.MOVE }
                saveProblem = listOfNotNull(saveProblem, text).joinToString(" ").ifEmpty { null }
            }
            saveStore(target, kept) {
                when {
                    write.failure != null -> transferFailed(target, write.failure, env.text(R.string.transfer_nothing))
                    job.mode == TransferMode.COPY -> transferDone(job, target)
                    else -> work({ env.persisting { transfers.finish(job, write.pending) } }) { moveFinished(job, source, target, it) }
                }
            }
        }
    }

    /**
     * Finishes a move whose target holds the entry already. Its file is
     * read before the authentication, whose key decrypts it.
     */
    private fun moveAgain(job: TransferJob, source: StoreView, target: StoreView) {
        val files = env.vault.files
        env.withIdentitiesAfter(
            { files.reread(job.target) },
            { identities, read -> env.persisting { transfers.again(job, identities, read) } },
        ) { moveFinished(job, source, target, it) }
    }

    /**
     * Follows the end of a move into a store file. Whatever the source gave
     * up is saved there; a source that kept something stays open with what
     * is where.
     */
    private fun moveFinished(job: TransferJob, source: StoreView, target: StoreView, result: Result<MoveFinish>) {
        when (val finish = result.getOrElse { return transferFailed(target, it, inBoth(job, source, target)) }) {
            MoveFinish.Waiting -> transferStopped(env.text(R.string.transfer_waiting, job.newName, target.label, source.label))
            MoveFinish.OneFile -> transferStopped(env.text(R.string.transfer_one_file, source.label, target.label, job.name))
            MoveFinish.Differs -> {
                transfer = transfer?.let { it.copy(check = it.check?.copy(again = false, differs = true)) }
                render()
            }
            is MoveFinish.Removed -> leaveSource(job, source, target, finish.removed) {
                if (finish.failure == null) transferDone(job, target) else transferStopped(leftBehind(job, source, target, finish.removed))
            }
        }
    }

    /** Commits `job` to a server's store; a refusal keeps the screen, saying what is in which store. */
    private fun intoServer(job: TransferJob, source: StoreView, target: StoreView) {
        work({ env.persisting { transfers.intoServer(job) } }) { result ->
            val write = result.getOrElse { return@work transferFailed(target, it) }
            leaveSource(job, source, target, write.removed) {
                when {
                    write.failure == null -> transferDone(job, target)
                    write.written != job.kinds ->
                        transferFailed(target, write.failure, env.text(R.string.transfer_secret_only, source.label))
                    else -> transferFailed(target, write.failure, leftBehind(job, source, target, write.removed))
                }
            }
        }
    }

    /** Saves a source that is a store file and gave up `removed`, then goes on with `left`. */
    private fun leaveSource(job: TransferJob, source: StoreView, target: StoreView, removed: Set<TransferEntry>, left: () -> Unit) {
        if (removed.isEmpty() || env.vault.editor(source.id) == null) return left()
        saveStore(source, {
            transfer = null
            saveProblem = listOfNotNull(saveProblem, inBoth(job, source, target)).joinToString(" ")
        }, left)
    }

    /** Which kind a move that stopped after taking `removed` out of the source left there. */
    private fun leftBehind(job: TransferJob, source: StoreView, target: StoreView, removed: Set<TransferEntry>): String =
        if (removed.isEmpty()) inBoth(job, source, target) else env.text(R.string.transfer_secret_left, target.label, source.label)

    private fun inBoth(job: TransferJob, source: StoreView, target: StoreView): String =
        env.text(R.string.transfer_in_both, job.name, source.label, target.label)

    /** Closes the transfer that went through: a copied entry stays open, a moved one leaves its store's list in front. */
    private fun transferDone(job: TransferJob, target: StoreView) {
        val text = if (job.mode == TransferMode.COPY) R.string.transfer_copied else R.string.transfer_moved
        if (job.mode == TransferMode.MOVE) entry = null
        val done = env.text(text, job.newName, target.label)
        transferStopped(if (env.vault.files.waiting(target.id)) "$done ${env.text(R.string.sync_waiting)}" else done)
    }

    /** Closes the transfer and says what it came to. */
    private fun transferStopped(text: String) {
        transfer = null
        transferred = text
        render()
    }

    /**
     * Keeps the transfer open after `error` with its check dropped, since
     * the stores changed or were read anew; `halfway` says what the attempt
     * left in which store. A server's store that refused the write is
     * followed up as after any other commit.
     */
    private fun transferFailed(target: StoreView, error: Throwable, halfway: String? = null) {
        val refused = error is MobileException.Write || (error as? MobileException.Transfer)?.refusal is TransferRefusal.SourceKept
        // Those errors say that nothing was saved, or repeat what is where.
        val left = if (halfway == null || refused) halfway else "$halfway ${env.describe(error)}"
        transfer = transfer?.copy(check = null, halfway = left)
        when ((error as? MobileException.Write)?.refusal) {
            is WriteRefusal.ConcurrentChange, WriteRefusal.Rekeyed, WriteRefusal.Offline -> commitFailed(target, error)
            else -> {
                saveProblem = env.describe(error)
                render()
            }
        }
    }

    /** Saves the edits of `store` as a request of its own; `unsaved` runs before the screen that a save ending without them draws. */
    private fun saveStore(store: StoreView, unsaved: () -> Unit, saved: () -> Unit) =
        work({ editorOf(store).save(store.id, null) }) { result ->
            result.fold({ saving(store, Unit, it, authenticated = false, { saved() }, unsaved) }, { saveFailed(it, unsaved) })
        }

    /** Takes the notice of the last transfer off the screen, as the next action does. */
    private fun clearTransferred() {
        if (transferred == null) return
        transferred = null
        when (val route = ui.route) {
            is Route.Entry -> ui = ui.copy(route = route.copy(transferred = null))
            is Route.Entries -> ui = ui.copy(route = route.copy(transferred = null))
            else -> Unit
        }
    }

    /** Opens the recipients of the open store, which only a store file has. */
    fun openRecipients() {
        val open = store ?: return
        if (env.vault.editor(open.id) == null) return
        transferred = null
        recipientsOpen = true
        saveProblem = null
        render()
    }

    /** Opens the form that adds a recipient to the open store. */
    fun addRecipient() {
        if (store == null || !recipientsOpen) return
        recipientDraft = RecipientDraft("", "", null)
        saveProblem = null
        render()
    }

    /**
     * Adds the form's recipient and saves the store. A key the core refuses
     * shows the form again with what was typed and the core's reason; a
     * save that does not write leaves the recipients screen saying why.
     */
    fun saveRecipient(name: String, publicKey: String) {
        val open = store ?: return
        if (working || recipientDraft == null) return
        val typed = RecipientDraft(name, publicKey, null)
        recipientDraft = null
        change(open, { it.addRecipient(open.id, name.trim(), publicKey.trim()) }, refused = { error ->
            recipientDraft = typed.copy(problem = env.describe(error))
            render()
        }) { render() }
    }

    /** Removes the recipient `publicKey` from later saves of `store` and saves it. */
    fun removeRecipient(store: StoreView, publicKey: String) = change(store, { it.removeRecipient(store.id, publicKey) }) { render() }

    /** Opens the form for a new secret in the open store. */
    fun addSecret() {
        val open = store ?: return
        if (!writable(open)) return render()
        transferred = null
        draft = Draft(null, "", "")
        saveProblem = null
        render()
    }

    /**
     * Opens the form that changes the value of secret `name`, filled with
     * its current value. The form's field offers copying its text, so
     * while the managed configuration forbids copying, editing is refused
     * and the entry says why. The value is read again for every edit: a
     * server's store writes on the index its last read fetched, and an
     * older read, or an autofill query since, would let the edit replace
     * a change another device made in between.
     */
    fun editSecret(store: StoreView, name: String) {
        if (!writable(store)) return render()
        if (!env.managed.allowCopy) {
            ui = ui.copy(value = Shown.Message(env.text(R.string.edit_copy_forbidden)))
            return
        }
        editAllowed(store, name)
    }

    private fun editAllowed(store: StoreView, name: String) = read({ it.reveal(store.id, name) }) { result ->
        result.onSuccess {
            draft = Draft(name, name, it)
            saveProblem = null
            render()
        }
        result.onFailure { ui = ui.copy(value = Shown.Message(env.describe(it))) }
    }

    /**
     * Saves the form's secret and opens its entry. A new secret never
     * replaces one of the same name. The draft keeps what was typed, so a
     * save that fails shows the form again with it.
     */
    fun saveSecret(name: String, value: String) {
        val open = store ?: return
        val current = draft ?: return
        if (working) return
        val target = current.original ?: name.trim()
        draft = current.copy(name = target, value = value, generateProblem = null)
        if (current.original == null && taken(open, target)) return
        val saved = {
            draft = null
            entry = target
            render()
        }
        val writer = env.vault.writer(open.id)
        if (writer != null) commit(open, { writer.setSecret(open.id, target, value) }, saved) else change(open, { it.setSecret(open.id, target, value) }) { saved() }
    }

    /**
     * Replaces the first line of `value`, the password, with a password
     * following `options` and keeps every other line and the typed `name`.
     * Options the core refuses keep what was typed and say why.
     */
    fun generatePassword(name: String, value: String, options: PasswordOptions) {
        val current = draft ?: return
        draft = try {
            current.copy(name = name, value = withPassword(value, env.generatePassword(options)), generateProblem = null)
        } catch (error: MobileException) {
            current.copy(name = name, value = value, generateProblem = env.describe(error))
        }
        render()
    }

    /**
     * Renames secret `from` to `to`. A one-time password of the same name
     * keeps its name in either kind of store, since neither core moves it;
     * the rename dialog says so before the person confirms.
     */
    fun renameSecret(store: StoreView, from: String, to: String) {
        val target = to.trim()
        if (working || target == from || taken(store, target)) return
        if (!writable(store)) return render()
        val renamed = {
            entry = target
            render()
        }
        val writer = env.vault.writer(store.id)
        if (writer != null) commit(store, { writer.renameSecret(store.id, from, target) }, renamed) else change(store, { it.renameSecret(store.id, from, target) }) { renamed() }
    }

    fun removeSecret(store: StoreView, name: String) {
        if (!writable(store)) return render()
        val removed = {
            entry = null
            render()
        }
        val writer = env.vault.writer(store.id)
        if (writer != null) commit(store, { writer.removeSecret(store.id, name) }, removed) else change(store, { it.removeSecret(store.id, name) }) { removed() }
    }

    /**
     * Advances the HOTP counter and saves it, then asks the core for the
     * code, which it releases only once the document or the repository
     * holds the advanced counter; a code whose counter was not written
     * could be handed out twice. A save that waits for the repository, or a
     * merge that wrote another device's higher counter, shows no code and
     * says why.
     */
    fun nextHotp(store: StoreView, name: String) {
        if (env.vault.edits(store.id) != Edits.Allowed) return render()
        change(store, { it.advanceHotp(store.id, name) }) { hotpAdvanced(store, name) }
    }

    private fun hotpAdvanced(store: StoreView, name: String) {
        work({ editorOf(store).hotpCode(store.id, name) }) { result ->
            render()
            if ((ui.route as? Route.Entry)?.name == name) {
                ui = ui.copy(code = result.fold({ Shown.Value(it) }, { Shown.Message(env.describe(it)) }), liveCode = null)
            }
        }
    }

    /** Saves the unsaved edits of `store` again. */
    fun retrySave(store: StoreView) = change(store, {}) { render() }

    /**
     * Drops the unsaved edits of `store` by opening it again from its
     * document. The core keeps the decrypted store but not the device's key,
     * so reading the document again needs an authentication.
     */
    fun discardEdits(store: StoreView) {
        if (working) return
        busy(R.string.add_file_opening)
        val editor = try {
            editorOf(store)
        } catch (error: MobileException) {
            saveProblem = env.describe(error)
            return render()
        }
        env.withIdentitiesAfter({ editor.reread(store.id) }, { identities, read -> editor.reopen(store.id, identities, read) }) { result ->
            result.onSuccess { forgetEdits() }
            result.onFailure { saveProblem = env.describe(it) }
            render()
        }
    }

    /**
     * Forgets the store file of `row` and gives up the access to its
     * document, which stays unless `delete` asks to delete it too. A delete
     * the provider refuses keeps the store listed and says why.
     */
    fun removeFile(row: StoreRow, delete: Boolean = false) {
        val id = row.fileId ?: return
        if (working) return
        work({ env.vault.files.remove(id, delete) }) { result ->
            saveProblem = result.exceptionOrNull()?.let(env::describe)
            render()
        }
    }

    /** Whether `name` is already a secret of `store`, saying so on the screen when it is. */
    private fun taken(store: StoreView, name: String): Boolean {
        val names = env.vault.stores().firstOrNull { it.id == store.id }?.secrets ?: store.secrets
        if (name !in names) return false
        saveProblem = env.text(R.string.edit_name_taken, name)
        render()
        return true
    }

    /** Whether the person may change the secrets of `store` now, as [Vault.edits] says. */
    private fun writable(store: StoreView): Boolean = env.vault.edits(store.id).writable

    private fun editorOf(store: StoreView): StoreEditor = env.vault.editor(store.id) ?: throw MobileException.NotFound()

    /**
     * Applies `edit` to `store` and saves it as one request, then hands the
     * edit's result to `saved` once the document holds it. A save that
     * does not write keeps the edits unsaved and says why.
     */
    private fun <T> change(
        store: StoreView,
        edit: (StoreEditor) -> T,
        refused: (MobileException.File) -> Unit = ::entriesRefused,
        saved: (T) -> Unit,
    ) {
        if (working) return
        if (!env.unlocked()) return render()
        transferred = null
        busy(R.string.saving)
        work({
            val editor = editorOf(store)
            val value = try {
                edit(editor)
            } catch (error: MobileException.File) {
                throw Refused(error)
            }
            value to editor.save(store.id, null)
        }) { result ->
            result.fold(
                { (value, outcome) -> saving(store, value, outcome, authenticated = false, saved) },
                { error -> if (error is Refused) refused(error.reason) else saveFailed(error) },
            )
        }
    }

    /**
     * Runs `write` on a server's store as one request and calls `written`
     * once the server holds it; the device state is saved either way, since
     * a write moves the store's pin and the offline copy.
     */
    private fun commit(store: StoreView, write: () -> Unit, written: () -> Unit) {
        if (working) return
        if (!env.unlocked()) return render()
        transferred = null
        busy(R.string.saving)
        work({ env.persisting(write) }) { result ->
            result.fold({
                saveProblem = null
                written()
            }, { commitFailed(store, it) })
        }
    }

    /**
     * Follows a write to a server's store that did not happen. A change
     * another device made to the same entry is read again, so the person
     * sees it and the next write builds on it; rotated keys need the stores
     * opened again; the offline copy stops the edits, which the store's
     * notice explains. Anything else, a refusal by the server for a grant
     * the verified log still shows included, keeps the form with what was
     * typed and says why.
     */
    private fun commitFailed(store: StoreView, error: Throwable) {
        when (val refusal = (error as? MobileException.Write)?.refusal) {
            is WriteRefusal.ConcurrentChange -> reload(store, refusal.name, error)
            WriteRefusal.Rekeyed -> reopen()
            WriteRefusal.Offline -> {
                draft = null
                saveProblem = null
                render()
            }
            else -> saveFailed(error)
        }
    }

    /**
     * Reads `name` again after another device changed it, which moves the
     * store's index to the server's. A form editing that secret then shows
     * its current value, and closes when the secret was removed; what the
     * person typed is not written, and the screen says so.
     */
    private fun reload(store: StoreView, name: String, error: Throwable) {
        busy(R.string.saving)
        work({ env.persisting { runCatching { env.vault.reveal(store.id, name) } } }) { result ->
            val current = draft
            val fresh = result.getOrNull()?.getOrNull()
            saveProblem = if (current?.original == name && fresh != null) {
                draft = current.copy(value = fresh, generateProblem = null)
                env.text(R.string.edit_reloaded, name)
            } else {
                if (current?.original == name) draft = null
                env.describe(error)
            }
            render()
        }
    }

    /** Opens the server device's stores again under their rotated keys, keeping the form. */
    private fun reopen() {
        busy(R.string.add_file_opening)
        env.reopenDevice { result ->
            saveProblem = result.fold({ env.text(R.string.write_reopened) }, { env.text(R.string.save_failed, env.describe(it)) })
            render()
        }
    }

    /** The core refused an edit before anything was saved. */
    private class Refused(val reason: MobileException.File) : Exception(reason)

    /**
     * Follows one save's outcome: a file that changed meanwhile needs the
     * device's key for the merge, so the person authenticates and the save
     * runs again with it. The document is read, or a repository's branch
     * fetched, before the authentication, and a repository pushes only
     * after the merge, as Sync does, so no provider or git call waits
     * inside a hardware key's short window. A save that ends without the
     * document holding the edits runs `unsaved` before it draws the screen.
     */
    private fun <T> saving(store: StoreView, value: T, outcome: SaveResult, authenticated: Boolean, saved: (T) -> Unit, unsaved: () -> Unit = {}) {
        when (outcome) {
            SaveResult.Saved, SaveResult.Pending -> {
                conflicts = null
                saveProblem = null
                saved(value)
            }
            SaveResult.NeedsIdentity -> {
                if (authenticated) {
                    saveProblem = env.text(R.string.sync_moved_on)
                    unsaved()
                    return render()
                }
                busy(R.string.saving)
                val merged: (Result<SaveResult>) -> Unit = { result ->
                    result.fold({ saving(store, value, it, authenticated = true, saved, unsaved) }, { saveFailed(it, unsaved) })
                }
                env.withIdentitiesAfter({ editorOf(store).reread(store.id) }, { identities, read -> editorOf(store).save(store.id, identities, read) }, merged)
            }
            is SaveResult.Conflicts -> {
                if (this.store?.id != store.id) {
                    this.store = store
                    entry = null
                }
                conflicts = outcome.conflicts
                saveProblem = null
                unsaved()
                render()
            }
            is SaveResult.Unwritable -> {
                saveProblem = env.text(R.string.store_read_only, outcome.recipient)
                unsaved()
                render()
            }
        }
    }

    /**
     * Follows an edit of a store file that the core refused. A store that
     * lists a recipient this phone cannot encrypt to takes no edits of its
     * entries, so the form closes and the store's notice names the
     * recipient; anything else keeps the form and says why.
     */
    private fun entriesRefused(error: MobileException.File) {
        if (error.refusal != FileRefusal.READ_ONLY) return saveFailed(error)
        draft = null
        saveProblem = null
        render()
    }

    private fun saveFailed(error: Throwable, unsaved: () -> Unit = {}) {
        saveProblem = env.text(R.string.save_failed, env.describe(error))
        unsaved()
        render()
    }

    fun chooseUnlock(seconds: Int) {
        env.chosenUnlockSeconds = seconds
        render()
    }

    fun lock() {
        env.lock()
        render()
    }

    /** Shows why the chosen document cannot be kept, such as a provider that grants no lasting access. */
    fun fileRefused(error: Throwable) {
        addProblem = env.describe(error)
        render()
    }

    fun reset() = work({ env.reset() }) {
        passkeyRefused = false
        accountPage = null
        joinProblem = null
        unenrolled = false
        adding = false
        addProblem = null
        creating = false
        createProblem = null
        migrating = false
        recipientsOpen = false
        phoneOpen = false
        recipient = null
        closeOrganization()
        env.orgReport = null
        connecting = false
        repositoryOpen = false
        repositoryEditing = false
        repositoryDraft = null
        repositoryProblem = null
        syncStore = null
        syncProblem = null
        store = null
        entry = null
        pendingDevices.forget()
        render()
    }

    fun retryRestore() = work({ env.restore() }) {
        deviceArrived()
        render()
    }

    /**
     * Forgets a server device whose join or restore failed, keeping the
     * keys and the store files, so a new set-up can replace it.
     */
    fun forgetServer() = work({ env.forgetServer() }) { result ->
        result.onFailure(::failed)
        passkeyRefused = false
        accountPage = null
        joinProblem = null
        unenrolled = false
        env.orgReport = null
        connecting = false
        pendingDevices.forget()
        render()
    }

    /** Runs the join of the device again, after one that failed while store files were listed. */
    fun retryJoin() {
        if (working) return
        joinProblem = null
        render()
    }

    /**
     * Locks the store files open while a server device came into the app,
     * by a set-up, a sign-in, a restore or a join, so the next unlock
     * opens them and the device's stores with one authentication; the
     * running period would otherwise list the files alone and offer no
     * unlock for the server's stores.
     */
    private fun deviceArrived() {
        if (env.device != null && env.unlocked()) env.lock()
    }

    /**
     * Draws the screen as it comes to the front. A restore that failed is
     * tried again first, since the key store refuses while the phone is
     * locked, as when a background sync started the app. Another device of
     * the person may have asked to join meanwhile, so their list is read
     * again.
     */
    fun resume() {
        pendingDevices.expire(env.locks)
        if (env.restoreError != null && !working) retryRestore() else render()
    }

    /** Asks the server again whether this phone is approved. */
    fun checkAgain() = render()

    fun create(values: SetupValues) {
        env.setup = values
        busy(R.string.setup_creating)
        // The device is saved only once its server checked out, and a failed
        // set-up is undone inside the request, so neither depends on this
        // screen still being there when it finishes.
        work({
            try {
                val info = env.create(values.server).connect(values.checkpoint.ifEmpty { null })
                if (!info.signsIn) throw NoSignInException(values.server)
                env.save()
            } catch (error: Exception) {
                env.forgetServer()
                throw error
            }
        }) { result ->
            result.onFailure(::failed)
            result.onSuccess {
                connecting = false
                passkeyRefused = false
                joinProblem = null
                deviceArrived()
                render()
            }
        }
    }

    /** Signs in with a passkey of an open store file for the device's server, or in the browser without one. */
    fun signIn() {
        if (working) return
        val device = env.device ?: return
        val candidates = accountPasskeys(device.serverUrl(), env.vault.files.passkeys())
        if (candidates.isEmpty()) signInInBrowser() else signInWithPasskey(device, candidates)
    }

    /** Goes on in the browser after the server took none of the stored passkeys. */
    fun continueInBrowser() {
        if (working) return
        passkeyRefused = false
        signInInBrowser()
    }

    /**
     * Opens the server's sign-in page. The server is asked first whether it
     * still offers a sign-in, since its operator may have turned off the one
     * the device was set up with. The pending sign-in is part of the saved
     * state, so it is saved before the browser comes to the front, where the
     * system may end the app.
     */
    private fun signInInBrowser() {
        val device = env.device ?: return
        work({
            env.persisting {
                if (!device.connect(null).signsIn) throw NoSignInException(device.serverUrl())
                device.startSignIn(MainActivity.REDIRECT)
            }
        }) { result ->
            result.mapCatching(env::browse).onFailure(::failed)
        }
    }

    /**
     * Signs in with one of `candidates`, which open store files keep for
     * the device's server, without a browser. The core signs the assertion
     * as this app; the authentication before it verifies the person, which
     * the server requires. When the server takes none of them, the screen
     * says so and offers the browser.
     */
    private fun signInWithPasskey(device: DeviceInterface, candidates: List<StoredPasskey>) {
        busy(R.string.sign_in_finishing)
        env.withIdentities({ env.persisting { signedInWithStored(device, candidates) } }) { result ->
            result.onFailure(::failed)
            result.onSuccess { signedIn ->
                passkeyRefused = !signedIn
                if (signedIn) deviceArrived()
                render()
            }
        }
    }

    /**
     * Whether one of `candidates` signed `device` in. A refused ceremony
     * counts as no sign-in only when the server says that it takes no
     * passkeys any more; otherwise the refusal stays the failure.
     */
    private fun signedInWithStored(device: DeviceInterface, candidates: List<StoredPasskey>): Boolean = try {
        signInWithStored(candidates) { env.signInWithPasskey(device, it) }
    } catch (refused: MobileException.Refused) {
        if (runCatching { device.connect(null).passkeys }.getOrDefault(true)) throw refused
        false
    }

    /**
     * Finishes the sign-in that `redirect` answers. A redirect while no
     * sign-in is in progress, such as one the browser delivers again or
     * another app sends, leaves the screen as it was.
     */
    fun finishSignIn(redirect: String) {
        val device = env.device ?: return
        busy(R.string.sign_in_finishing)
        work({ env.persisting { device.finishSignIn(redirect) } }) { result ->
            result.onFailure { error ->
                if (error is MobileException.Invalid && error.reason == InvalidReason.NO_SIGN_IN) render() else failed(error)
            }
            result.onSuccess {
                passkeyRefused = false
                deviceArrived()
                render()
            }
        }
    }

    fun unlock() {
        if (working) return
        env.unlockStores { result ->
            // A rotation the unlock finished changed the recipient.
            recipient = null
            result.onFailure { error ->
                val changed = env.vault.files.failed().firstOrNull { it.error === error && error is GitException.HostKeyMismatch }
                if (changed != null) openSync(changed.file.id) else failed(error)
            }
            result.onSuccess { render() }
        }
    }

    fun reveal(store: StoreView, name: String) = read({ it.reveal(store.id, name) }) { result ->
        ui = ui.copy(value = result.fold({ Shown.Value(it) }, { Shown.Message(env.describe(it)) }))
    }

    fun copyPassword(store: StoreView, name: String) = read({ copying(it, store) { it.reveal(store.id, name).lineSequence().first() } }) { result ->
        result.onSuccess { env.copy(it.value, it.seconds) }
        ui = ui.copy(value = copied(result))
    }

    fun showCode(store: StoreView, name: String) = read({ it.totp(store.id, name) }) { result ->
        ui = result.fold(
            { ui.copy(liveCode = it, code = Shown.Hidden, codeGeneration = ui.codeGeneration + 1) },
            { ui.copy(liveCode = null, code = Shown.Message(env.describe(it))) },
        )
    }

    /** Fetches the next code once the shown one expired, while the entry stays open. */
    fun nextCode() {
        val current = ui.route as? Route.Entry ?: return
        if (working) {
            // The expired code must not stay; the person asks for a new one.
            ui = ui.copy(liveCode = null, code = Shown.Hidden)
            return
        }
        showCode(current.store, current.name)
    }

    fun copyCode(store: StoreView, name: String) = read({ copying(it, store) { it.totp(store.id, name).code } }) { result ->
        result.onSuccess { env.copy(it.value, it.seconds) }
        ui = ui.copy(liveCode = null, code = copied(result))
    }

    /** A value to copy and the seconds after which the clipboard is cleared. */
    private class Copy(val value: String, val seconds: Int)

    /**
     * Asks the source of `store` whether copying is allowed before reading
     * the value with `read`, so a refused copy reads nothing; the clear
     * delay is the managed configuration's, capped by the source's policy.
     */
    private fun copying(source: StoreSource, store: StoreView, read: () -> String): Copy {
        val seconds = source.copying(store.id, env.managed.clipboardSeconds())
        return Copy(read(), seconds)
    }

    private fun copied(result: Result<Copy>): Shown = result.fold(
        { Shown.Message(env.text(R.string.entry_copied, it.seconds)) },
        { Shown.Message(env.describe(it)) },
    )

    /**
     * Reads from the open stores and hands the result to `shown`, unless the
     * entry was left meanwhile; renders the locked screen instead when the
     * stores closed.
     */
    private fun <T> read(task: (StoreSource) -> T, shown: (Result<T>) -> Unit) {
        if (working) return
        if (!env.unlocked()) return render()
        clearTransferred()
        val route = ui.route
        val stores = env.vault
        work({ env.persisting { task(stores) } }) { result ->
            if (ui.route == route) shown(result)
        }
    }

    private fun setupRoute(cancellable: Boolean): Route.Setup {
        val managed = env.managed
        val saved = env.setup
        fun field(policy: String?, value: String) = SetupField(policy ?: value, policy != null)
        return Route.Setup(
            server = field(managed.serverUrl, saved.server),
            org = field(managed.organization, saved.org),
            genesis = field(managed.genesisHash, saved.genesis),
            checkpoint = field(managed.checkpointKey, saved.checkpoint),
            tier = env.supportedTier,
            cancellable = cancellable,
        )
    }

    /**
     * Joins the organization of the set-up. A failure while store files
     * are listed is kept and named beside them; without files it fills the
     * screen, whose Retry joins again.
     */
    private fun join(device: DeviceInterface) {
        val org = env.managed.organization ?: env.setup.org
        val genesis = env.managed.genesisHash ?: env.setup.genesis
        busy(R.string.join_running)
        work({ env.persisting { device.join(org, genesis) } }) { result ->
            result.onFailure { error ->
                if (env.vault.files.listed().isEmpty()) return@work failed(error)
                joinProblem = error
                render()
            }
            result.onSuccess {
                joinProblem = null
                unenrolled = false
                deviceArrived()
                render()
            }
        }
    }

    private fun locked(device: DeviceInterface) {
        forgetEdits()
        // Store files open whatever the device's approval says.
        val files = env.vault.files.listed().isNotEmpty()
        val fingerprint = device.fingerprint()
        val id = device.deviceId()
        val org = device.organization()
        val code = approvalCode(fingerprint)
        val route = Route.Locked(fingerprint, code, approvalLink(org.orEmpty(), id, fingerprint), approveCommand(id, code, org), env.keyTier)
        ui = MainUi(route = route)
        work({ env.persisting { device.enrollment() to device.refresh() } }) { result ->
            if (ui.route != route) return@work
            if (result.exceptionOrNull() is MobileException.NotFound) {
                unenrolled = true
                return@work render()
            }
            val status = result.fold(
                { (enrollment, org) ->
                    when {
                        org.active -> LockStatus(env.text(R.string.locked_active, org.name), canUnlock = true)
                        enrollment.pending -> LockStatus(env.text(R.string.locked_pending, org.name), canUnlock = false, approval = true)
                        else -> LockStatus(env.text(R.string.locked_inactive, org.name), canUnlock = false, Tone.WARNING, approval = true)
                    }
                },
                // Without the server, unlocking opens the offline copy where
                // the organization allows one; the core decides. Whether the
                // device still needs an approval is unknown, so the screen
                // keeps showing how to give one.
                { error ->
                    val offline = error is MobileException.Network
                    LockStatus(env.describe(error), canUnlock = offline, if (offline) Tone.WARNING else Tone.ERROR, approval = true)
                },
            )
            ui = ui.copy(lockStatus = if (files) status.copy(canUnlock = true) else status)
        }
    }

    private fun busy(text: Int) {
        ui = MainUi(route = Route.Busy(env.text(text)))
    }

    private fun failed(error: Throwable) {
        ui = MainUi(route = Route.Failed(env.describe(error)))
    }

    private fun <T> work(task: () -> T, done: (Result<T>) -> Unit) = env.background(task, done)

    companion object {
        /** The branch a new repository set-up starts with. */
        const val DEFAULT_BRANCH = "main"

        /** The lock count of an organization that is to be read again, which no lock has. */
        private const val REFRESHING = -1

        /** What the repository form shows next to its fields. */
        private val FORM_CONCERNS = setOf(Concern.URL, Concern.BRANCH, Concern.PATH)
    }
}
