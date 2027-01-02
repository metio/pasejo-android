// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.ArchiveExport
import wtf.metio.pasejo.core.ArchiveSink
import wtf.metio.pasejo.core.AuditPageView
import wtf.metio.pasejo.core.AuditVerification
import wtf.metio.pasejo.core.InvitationState
import wtf.metio.pasejo.core.InvitationToken
import wtf.metio.pasejo.core.InvitationView
import wtf.metio.pasejo.core.OfflineReadPeriod
import wtf.metio.pasejo.core.PurgeResult
import wtf.metio.pasejo.core.ReviewDecision
import wtf.metio.pasejo.core.ReviewView
import wtf.metio.pasejo.core.RotationView
import wtf.metio.pasejo.core.ScimToken
import wtf.metio.pasejo.core.ScimTokenView
import wtf.metio.pasejo.core.UserName
import wtf.metio.pasejo.core.WebhookSet
import wtf.metio.pasejo.core.WebhookView
import wtf.metio.pasejo.core.DeviceApproval
import wtf.metio.pasejo.core.DeviceView
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.GrantView
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.ActionOutcome
import wtf.metio.pasejo.core.ChangeOutcome
import wtf.metio.pasejo.core.MemberView
import wtf.metio.pasejo.core.OrgAdminView
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.OrgSettings
import wtf.metio.pasejo.core.PendingAction
import wtf.metio.pasejo.core.PendingDevice
import wtf.metio.pasejo.core.ProposalView
import wtf.metio.pasejo.core.SettingsChange
import wtf.metio.pasejo.core.SettingsNotice
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.CsvExport
import wtf.metio.pasejo.core.CsvImportOutcome
import wtf.metio.pasejo.core.CsvImportPreview
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.DeviceTier
import wtf.metio.pasejo.core.DomainVerifier
import wtf.metio.pasejo.core.Enrollment
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FileRecipient
import wtf.metio.pasejo.core.FileStoresInterface
import wtf.metio.pasejo.core.FillCredential
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.HotpFill
import wtf.metio.pasejo.core.ImportRefusal
import wtf.metio.pasejo.core.LeftOutEntry
import wtf.metio.pasejo.core.LeftOutReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgInfo
import wtf.metio.pasejo.core.PasswordOptions
import wtf.metio.pasejo.core.PasswordRefusal
import wtf.metio.pasejo.core.PinnedOpen
import wtf.metio.pasejo.core.PolicyDenial
import wtf.metio.pasejo.core.PolicyEntry
import wtf.metio.pasejo.core.PolicyReason
import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.QueryResult
import wtf.metio.pasejo.core.RecoveredStore
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.ServerInfo
import wtf.metio.pasejo.core.ServerStatus
import wtf.metio.pasejo.core.StoreChange
import wtf.metio.pasejo.core.StoreGrants
import wtf.metio.pasejo.core.StoreRoleKind
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TeamView
import wtf.metio.pasejo.core.TotpCode
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.PasskeyCaller
import wtf.metio.pasejo.core.PasskeyClient
import wtf.metio.pasejo.core.PasskeyOffer
import wtf.metio.pasejo.core.PasskeySignUp
import wtf.metio.pasejo.core.PasskeySignUpStart
import wtf.metio.pasejo.core.PendingMove
import wtf.metio.pasejo.core.PendingPasskeySignUp
import wtf.metio.pasejo.core.StoreRef
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.TransferOutcome
import wtf.metio.pasejo.core.TransferReaders
import wtf.metio.pasejo.core.TransferRefusal
import wtf.metio.pasejo.core.TransferRequest
import wtf.metio.pasejo.core.WorkloadNotice
import wtf.metio.pasejo.core.WriteRefusal
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.generateEcdsaScalar
import wtf.metio.pasejo.core.softwareEcdsaSigner
import wtf.metio.pasejo.core.softwareXwing
import wtf.metio.pasejo.git.GitException
import wtf.metio.pasejo.git.GitHead
import wtf.metio.pasejo.git.GitRemote
import wtf.metio.pasejo.git.GitStoresInterface
import wtf.metio.pasejo.git.MergeOutcome
import wtf.metio.pasejo.git.SshKeys
import wtf.metio.pasejo.git.StoreMerge
import wtf.metio.pasejo.git.SyncOutcome
import wtf.metio.pasejo.git.Unpushed

val teamStore = StoreView("s1", "Team", listOf("mail", "bank"), listOf("mail"), writable = true)

fun match(name: String, confirm: Boolean = false) =
    FillMatch(store = "s1", storeLabel = "Team", name = name, username = "me", url = null, exact = true, confirm = confirm, score = 1.0)

/**
 * An organization of two members: Alice, an admin with this phone
 * (`device-1`) in the team Ops, and Bob, a member whose second device
 * waits for approval. Ops reads the store `s1`, Bob's grant on it expired
 * at 500 ms.
 */
/** The fixed values of every invitation; the fingerprint is that of the genesis hash, which holds both characters base64url adds. */
val ORG_ID = "0a".repeat(16)
val GENESIS = "-_Aa" + "A".repeat(39)
const val FINGERPRINT = "fbf01a00 00000000 00000000 00000000 00000000"

fun orgView() = OrgAdminView(
    org = "org-1",
    name = "Acme",
    settings = OrgSettings(DeviceApproval.MANUAL, twoAdmin = false, autoJoin = false, offlineReads = true, pqWrappings = true),
    recovery = null,
    members = listOf(
        MemberView("user-alice", OrgRole.ADMIN, "alice@example.com", "Alice", machine = false, devices = listOf("device-1"), teams = listOf("Ops"), workload = null),
        MemberView("user-bob", OrgRole.MEMBER, "bob@example.com", "", machine = false, devices = listOf("device-2"), teams = emptyList(), workload = null),
    ),
    teams = listOf(TeamView("team-ops", "Ops", listOf("user-alice"))),
    devices = listOf(
        DeviceView("device-1", "user-alice", "Pixel", "AAAA BBBB", digest = "digest-1", postQuantum = true, paper = false, attestation = null),
        DeviceView("device-2", "user-bob", "", "CCCC DDDD", digest = "digest-2", postQuantum = false, paper = true, attestation = null),
    ),
    pending = listOf(PendingDevice("device-3", "user-bob", "bob@example.com", "", "Laptop", "EEEE FFFF", digest = "digest-3", approvalCode = "", member = true, requested = 700u, attestation = null, automatic = false)),
    stores = listOf(
        StoreGrants(
            "s1",
            1u,
            listOf(
                GrantView(GrantHolder.Team("team-ops"), StoreRoleKind.READER, null),
                GrantView(GrantHolder.User("user-bob"), StoreRoleKind.WRITER, 500u),
            ),
        ),
        StoreGrants("s2", null, emptyList()),
    ),
    trustDomains = emptyList(),
)

/** The organization as the log has it once `change` of a role or a team is recorded. */
fun OrgAdminView.with(change: OrgChange): OrgAdminView = when (change) {
    is OrgChange.SetRole -> {
        val role = change.role.role()
        when {
            role == null -> copy(
                members = members.filter { it.user != change.user },
                devices = devices.filter { it.user != change.user },
                teams = teams.map { it.copy(members = it.members - change.user) },
                stores = stores.map { store -> store.copy(grants = store.grants.filter { it.holder != GrantHolder.User(change.user) }) },
            )
            // The log admits somebody who is no member.
            members.none { it.user == change.user } ->
                copy(members = members + MemberView(change.user, role, "", "", machine = false, devices = emptyList(), teams = emptyList(), workload = null))
            else -> copy(members = members.map { if (it.user == change.user) it.copy(role = role) else it })
        }
    }
    is OrgChange.ChangeSettings -> copy(settings = settings.with(change.change))
    is OrgChange.CreateTeam -> copy(teams = teams + TeamView("team-${change.name}", change.name, emptyList()))
    is OrgChange.SetTeamMember ->
        copy(teams = teams.map { if (it.team != change.team) it else it.copy(members = if (change.member) it.members + change.user else it.members - change.user) })
    is OrgChange.DeleteTeam -> copy(
        teams = teams.filter { it.team != change.team },
        stores = stores.map { store -> store.copy(grants = store.grants.filter { it.holder != GrantHolder.Team(change.team) }) },
    )
    is OrgChange.ApproveDevice -> copy(pending = pending.filter { it.device != change.device })
    else -> unused()
}

/** A device of the phone's own person that waits for approval, as the server lists it. */
fun ownPending(device: String, label: String = "Laptop", requested: ULong = 700u, automatic: Boolean = false) = PendingDevice(
    device, "user-me", "me@example.com", "", label, FAKE_FINGERPRINT, digest = "digest-$device",
    approvalCode = approvalCode(FAKE_FINGERPRINT), member = true, requested = requested, attestation = null, automatic = automatic,
)

/** The device fingerprint of the core's test vector, whose approval code is [FAKE_CODE]. */
const val FAKE_FINGERPRINT = "352016a8 42187e6d 4960d597 e0d7afc9 092119bd"
const val FAKE_CODE = "6MG1-DA22-31Z6-TJB0"

/**
 * A device whose answers the tests set, and which records a call made
 * outside a request while a request holds the core's lock.
 */
class FakeDevice : DeviceInterface {
    var signedIn = true
    var organization: String? = "acme"
    var unlocked = true
    var held = false
    var insideRequest = false
    var connectError: Throwable? = null

    /** What the server says about itself; it signs people in at an identity provider. */
    var info = ServerInfo("1", "key", oidc = true, passkeys = false)
    var refreshError: Throwable? = null
    var unlockError: Throwable? = null

    /** Fails every join, as the server does for an organization it does not know. */
    var joinError: Throwable? = null
    var joins = 0

    /** The server's enrollment of this device; `null` while the server knows none. */
    var enrollment: Enrollment? = Enrollment(pending = false, active = true)

    /** Whether the refreshed organization counts this device as active. */
    var orgActive = true

    /** What [state] returns; a test changes it to stand for the core changing the device state. */
    var state = "{}"

    /** The identities unlocks were given, in order. */
    val unlockedWith = mutableListOf<DecryptionIdentity>()

    /** What an unlock with each of these identities throws, as for one its keys are not wrapped to. */
    val refusals = mutableMapOf<DecryptionIdentity, Throwable>()

    /** Runs when the device unlocks, before it opens its stores. */
    var onUnlock: () -> Unit = {}

    /** The current and previous identity of the last unlock while the device's keys move. */
    var unlockedMoving: Pair<DecryptionIdentity, DecryptionIdentity>? = null

    /** The recipients the device's keys changed to, in order; a change writes the recipient into [state]. */
    val changedTo = mutableListOf<String>()
    var changeKeysError: Throwable? = null

    /** What [keysMoved] answers: whether no store keeps keys wrapped to the recipient the last change replaced. */
    var keysMoved = true
    val outsideCalls = mutableListOf<String>()
    val secrets = mutableMapOf("mail" to "hunter2\nuser: me")

    /** The names [stores] lists, which writes change; a write keeps [secrets] in step. */
    val names = teamStore.secrets.toMutableList()

    /** The names of the one-time passwords [stores] lists. */
    val otp = teamStore.otp.toMutableList()

    /** Whether the stores are open from the offline copy. */
    var offline = false

    /** Whether the verified log gives the person a writer grant on the store, which its view reports. */
    var writable = true

    /** Refusals the next writes throw, one each, before they change anything. */
    val writeErrors = ArrayDeque<Throwable>()

    /** The writes in the order they happened, as `set:name`, `remove:name` and `rename:from>to`. */
    val writes = mutableListOf<String>()

    /** Runs before a write throws its refusal, standing for what another device changed meanwhile. */
    var beforeRefusal: () -> Unit = {}
    var matches = listOf(match("mail"))
    var credential = Credential("me", "hunter2", "123456", null)
    val fills = mutableListOf<String>()
    val queries = mutableListOf<FillRequest>()

    /** What [policy] returns; [allowCopy] refuses with [copyRefusal] while it is set. */
    var policy = PolicyView(null, true, null, true, true, false, "any", null, false, emptyList())
    var copyRefusal: Throwable? = null
    var tier: DeviceTier? = null
    var policyLayer = emptyList<PolicyEntry>()

    private fun call(name: String) {
        if (held && !insideRequest) outsideCalls += name
    }

    override fun connect(checkpointKey: String?): ServerInfo {
        call("connect")
        connectError?.let { throw it }
        return info
    }
    override fun deviceId() = "device-1".also { call("deviceId") }
    override fun enrollment(): Enrollment {
        call("enrollment")
        if (organization == null) throw MobileException.Invalid(InvalidReason.NOT_JOINED)
        return enrollment ?: throw MobileException.NotFound()
    }
    override fun fill(request: FillRequest, store: String, name: String): FillCredential {
        call("fill")
        check(unlocked) { "locked" }
        fills += name
        return credential.run { FillCredential(username, password.toByteArray(), totp?.toByteArray(), hotp) }
    }
    override fun fingerprint() = FAKE_FINGERPRINT.also { call("fingerprint") }
    override fun finishSignIn(redirect: String) = call("finishSignIn")
    /**
     * Joins as the core does: a device pinned to another organization, or
     * with a founding that waits, is refused, and the organization is
     * pinned only once the server knows the device, so a failed join leaves
     * the device as it was.
     */
    override fun join(org: String, genesis: String): Enrollment {
        call("join")
        joins++
        joined += Joined(org, genesis, null)
        return enroll(org, genesis)
    }

    /** What every join was given, in order; [joins] counts them. */
    data class Joined(val org: String, val genesis: String, val invitation: String?)
    val joined = mutableListOf<Joined>()
    private var pinned: String? = "genesis"

    private fun enroll(org: String, genesis: String): Enrollment {
        if (organization != null && organization != org) throw MobileException.Invalid(InvalidReason.OTHER_ORGANIZATION)
        if (waitingFounding != null) throw MobileException.Founding(FoundingRefusal.WAITING)
        joinError?.let { throw it }
        val enrolled = enrollment ?: Enrollment(pending = true, active = false)
        enrollment = enrolled
        organization = org
        pinned = genesis
        return enrolled
    }
    override fun lock() {
        call("lock")
        unlocked = false
    }
    override fun offline() = offline.also { call("offline") }
    override fun organization() = organization.also { call("organization") }
    override fun query(request: FillRequest, verifier: DomainVerifier?): QueryResult {
        call("query")
        queries += request
        return QueryResult(matches, emptyList(), request)
    }
    override fun refresh(): OrgInfo {
        call("refresh")
        refreshError?.let { throw it }
        return OrgInfo("acme", active = orgActive, offlineReads = false)
    }
    override fun reveal(store: String, name: String): ByteArray {
        call("reveal")
        if (name !in names) throw MobileException.NotFound()
        return (secrets[name] ?: "pw-$name").toByteArray()
    }
    override fun serverUrl() = "https://pasejo.example".also { call("serverUrl") }
    override fun signOut() = call("signOut")

    // The screens these fakes stand behind make none of these calls.
    override fun changeKeys(identity: DecryptionIdentity) {
        call("changeKeys")
        changeKeysError?.let { throw it }
        changedTo += identity.recipient()
        state = org.json.JSONObject(state).put("recipient", identity.recipient()).toString()
    }
    override fun keysMoved() = keysMoved.also { call("keysMoved") }
    override fun unlockWith(identity: DecryptionIdentity, previous: DecryptionIdentity?): List<StoreView> = unused()
    override fun unlockMoving(identity: DecryptionIdentity, previous: DecryptionIdentity): List<StoreView> {
        call("unlockMoving")
        unlockedMoving = identity to previous
        unlockError?.let { throw it }
        unlocked = true
        return stores()
    }
    /** The name of the founding that waits to be finished, which the device state holds. */
    var waitingFounding: String? = null

    /** What the next calls of [finishFounding] throw, in order; without one left the founding succeeds. */
    val finishErrors = ArrayDeque<Throwable>()
    override fun beginFounding(name: String): String {
        if (organization != null) throw MobileException.Invalid(InvalidReason.OTHER_ORGANIZATION)
        return waitingFounding ?: name.trim().also { waitingFounding = it }
    }
    override fun pendingFounding(): String? = waitingFounding

    /** As in the core, a refusal for good and a clock that was set back give the founding up, and any other failure keeps it. */
    override fun finishFounding(): OrgInfo {
        val name = waitingFounding ?: throw MobileException.Founding(FoundingRefusal.NO_FOUNDING)
        finishErrors.removeFirstOrNull()?.let { error ->
            val over = error is MobileException.Refused || error is MobileException.Plan || error is MobileException.Policy ||
                (error is MobileException.Founding && error.refusal == FoundingRefusal.CLOCK_SET_BACK)
            if (over) waitingFounding = null
            throw error
        }
        waitingFounding = null
        organization = "org-1"
        pinned = "founded"
        enrollment = Enrollment(pending = false, active = true)
        return OrgInfo(name, active = true, offlineReads = false)
    }

    /** What the server says about the account founding an organization; it does not say. */
    var founding = Founding(mayFound = null, request = null, inviteOnly = false, mayRequest = false)
    var foundingError: Throwable? = null
    var foundingAsked = 0
    override fun founding(): Founding {
        foundingAsked++
        foundingError?.let { throw it }
        return founding
    }

    /** The notes of the requests for early access, in order. */
    val requested = mutableListOf<String?>()
    var requestError: Throwable? = null
    override fun requestFounding(note: String?): FoundingRequestState {
        requestError?.let { throw it }
        requested += note
        founding = founding.copy(request = FoundingRequestState.PENDING, mayRequest = false)
        return FoundingRequestState.PENDING
    }
    override fun beginPasskeySignUp(
        client: PasskeyClient,
        displayName: String,
        passkeys: FileStores,
        store: String,
        name: String,
        current: ByteArray,
        identity: DecryptionIdentity?,
    ): PasskeySignUpStart = unused()
    /** The passkey sign-up the device state holds, as one the app ended in the middle of. */
    var pendingSignUp: PendingPasskeySignUp? = null
    override fun pendingPasskeySignUp(): PendingPasskeySignUp? = pendingSignUp
    override fun finishPasskeySignUp(passkeys: FileStores): PasskeySignUp = unused()
    override fun signInWithPasskey(client: PasskeyClient, passkeys: FileStores, store: String, name: String) = unused()
    override fun transfer(files: FileStores, request: TransferRequest): TransferOutcome = unused()
    override fun finishMove(files: FileStores, pending: PendingMove): TransferOutcome = unused()
    override fun transferReaders(files: FileStores, from: StoreRef, to: StoreRef): TransferReaders = unused()
    override fun signedIn() = signedIn.also { call("signedIn") }

    /** What [adminView] answers: the organization as the server and the log show it to this device. */
    var adminView = orgView()

    /** What [adminView] throws while it is set, as for a server that cannot be reached. */
    var adminViewError: Throwable? = null
    var adminViews = 0
    override fun adminView(): OrgAdminView {
        call("adminView")
        adminViews++
        adminViewError?.let { throw it }
        return adminView
    }

    /** The changes sent, in order; a recorded one shows in [adminView]. */
    val orgChanges = mutableListOf<OrgChange>()

    /** The settings changes among them, in order. */
    val settingsChanges get() = orgChanges.filterIsInstance<OrgChange.ChangeSettings>().map { it.change }

    /** What [administerOrg] answers. */
    var changeOutcome: ChangeOutcome = ChangeOutcome.Recorded

    /** What [administerOrg] throws while it is set: before it changes anything, or with [answerLost] afterwards. */
    var administerError: Throwable? = null
    var answerLost = false

    /** Runs before [administerOrg] answers, standing for what happens to the phone or the organization meanwhile. */
    var onAdminister: () -> Unit = {}
    override fun administerOrg(change: OrgChange): ChangeOutcome {
        call("administerOrg")
        orgChanges += change
        onAdminister()
        administerError?.takeIf { !answerLost }?.let { throw it }
        when (val outcome = changeOutcome) {
            ChangeOutcome.Recorded -> {
                adminView = adminView.with(change)
                if (change is OrgChange.ApproveDevice) pendingOwn.removeAll { it.device == change.device }
            }
            is ChangeOutcome.Proposed -> if (change is OrgChange.SetRole) waiting += ProposalView(outcome.proposal, "member.role", "device-1", "Pixel", 700u)
        }
        administerError?.let { throw it }
        return changeOutcome
    }

    /** The actions the server lists after a change; asking for them fails with [actionsError] while it is set. */
    var actions = emptyList<PendingAction>()
    var actionsError: Throwable? = null
    override fun pendingActions(): List<PendingAction> {
        call("pendingActions")
        actionsError?.let { throw it }
        return actions
    }

    /** The changes waiting for a second admin; asking for them fails with [proposalsError] while it is set. */
    var waiting = emptyList<ProposalView>()
    var proposalsError: Throwable? = null
    var proposalsAsked = 0
    override fun proposals(): List<ProposalView> {
        call("proposals")
        proposalsAsked++
        proposalsError?.let { throw it }
        return waiting
    }

    /** What [settingsNotices] answers, and the changes it was asked about, in order. */
    var notices = emptyList<SettingsNotice>()
    val noticesAsked = mutableListOf<SettingsChange>()
    override fun settingsNotices(change: SettingsChange): List<SettingsNotice> {
        call("settingsNotices")
        noticesAsked += change
        return notices
    }

    /** The person's other pending devices; asking for them fails with [pendingError] while it is set. */
    var pendingOwn = mutableListOf<PendingDevice>()
    var pendingError: Throwable? = null
    var pendingAsked = 0
    override fun ownPendingDevices(): List<PendingDevice> {
        call("ownPendingDevices")
        pendingAsked++
        pendingError?.let { throw it }
        return pendingOwn.toList()
    }

    /** The devices [refuseDevice] refused, in order; it fails with [refuseError] while that is set. */
    val refusedDevices = mutableListOf<String>()
    var refuseError: Throwable? = null
    override fun refuseDevice(device: String) {
        call("refuseDevice")
        refuseError?.let { throw it }
        refusedDevices += device
        pendingOwn.removeAll { it.device == device }
    }

    // No screen co-signs a proposal or runs the pending actions.
    override fun cosign(proposal: String) = unused()
    override fun runOrgActions(): List<ActionOutcome> = unused()

    // The core offers the calls below, and the app makes none of them.
    override fun accountAuditPage(since: ULong, limit: UInt): AuditPageView = unused()
    override fun changeKeysAttested(identity: DecryptionIdentity, agreementChain: List<ByteArray>) = unused()
    override fun classicKeyExchange(): String? = unused()

    /** The invitations, SCIM tokens and webhook the server holds, and how often each call for them was made. */
    val invitationList = mutableListOf<InvitationView>()
    val scimList = mutableListOf<ScimTokenView>()
    var hook: WebhookView? = null
    val adminCalls = mutableListOf<String>()

    /** Why the administration calls fail, and why they do once the server acted. */
    var adminError: Throwable? = null
    var adminAnswerLost: Throwable? = null

    /** What happens at the server while an administration call runs. */
    var onAdmin: () -> Unit = {}

    /** Every secret the server answered, to see what becomes of its bytes. */
    val answered = mutableListOf<ByteArray>()

    private fun <T> admin(name: String, work: () -> T): T {
        call(name)
        adminCalls += name
        onAdmin()
        adminError?.let { throw it }
        return work().also { adminAnswerLost?.let { throw it } }
    }

    private fun secret(prefix: String) = (prefix + "${answered.size}".repeat(43)).encodeToByteArray().also(answered::add)

    override fun createInvitation(): InvitationToken = admin("createInvitation") {
        val id = "invitation-${invitationList.size + 1}"
        invitationList += InvitationView(id, UserName("user-alice", "Alice", ""), 100u, 700u, null, null, InvitationState.OPEN)
        InvitationToken(id, secret("pasejo-invite-"), 700u, ORG_ID, GENESIS, FINGERPRINT)
    }
    override fun createScimToken(): ScimToken = admin("createScimToken") {
        val id = "scim-${scimList.size + 1}"
        scimList += ScimTokenView(id, 100u)
        ScimToken(id, secret("pasejo-scim-"))
    }
    override fun createStore(label: String): StoreView = unused()
    override fun decideReview(review: String, holder: GrantHolder, decision: ReviewDecision): ReviewView = unused()
    override fun emergencySignIn(userVerified: Boolean): ULong = unused()
    override fun genesis(): String? = pinned.takeIf { organization != null }
    override fun exportOrg(sink: ArchiveSink): ArchiveExport = unused()
    override fun invitations(): List<InvitationView> = admin("invitations") { invitationList.toList() }
    override fun joinWithInvitation(org: String, genesis: String, invitation: String): Enrollment {
        call("joinWithInvitation")
        joins++
        joined += Joined(org, genesis, invitation)
        return enroll(org, genesis)
    }
    override fun offlineReadPeriods(): List<OfflineReadPeriod> = unused()
    override fun openReview(store: String, reviewers: List<String>, due: ULong): ReviewView = unused()
    override fun orgAuditPage(since: ULong, limit: UInt): AuditPageView = unused()

    override fun purgeStore(store: String, identity: DecryptionIdentity?): PurgeResult = unused()

    override fun rekeyStore(store: String): ULong = unused()
    override fun removeWebhook() = admin("removeWebhook") {
        hook ?: throw MobileException.NotFound()
        hook = null
    }
    override fun requirePostQuantumTls(required: Boolean) = unused()
    override fun reviews(): List<ReviewView> = unused()
    override fun revokeInvitation(invitation: String) = admin("revokeInvitation") {
        val index = invitationList.indexOfFirst { it.invitation == invitation && it.state == InvitationState.OPEN }
        if (index < 0) throw MobileException.NotFound()
        invitationList[index] = invitationList[index].copy(state = InvitationState.REVOKED)
    }
    override fun revokeScimToken(tokenId: String) = admin("revokeScimToken") {
        if (!scimList.removeIf { it.tokenId == tokenId }) throw MobileException.NotFound()
    }
    override fun rotateWebhook(): ByteArray = admin("rotateWebhook") {
        hook = hook?.copy(rotated = 200u) ?: throw MobileException.NotFound()
        secret("")
    }
    override fun rotation(store: String, user: String): RotationView = unused()
    override fun runStoreActions(store: String?, identity: DecryptionIdentity?): List<ActionOutcome> = unused()
    override fun scimTokens(): List<ScimTokenView> = admin("scimTokens") { scimList.toList() }
    override fun setWebhook(url: String): WebhookSet = admin("setWebhook") {
        val created = hook == null
        hook = hook?.copy(url = url) ?: WebhookView(url, 100u, 100u)
        WebhookSet(url, if (created) secret("") else null)
    }
    override fun verifyAccountAudit(): AuditVerification = unused()
    override fun verifyOrgAudit(): AuditVerification = unused()
    override fun webhook(): WebhookView? = admin("webhook") { hook }
    override fun recoverOrg(identity: ByteArray): List<RecoveredStore> = unused()
    override fun workloadNotices(change: OrgChange): List<WorkloadNotice> = unused()
    override fun status(): ServerStatus = unused()
    override fun startSignIn(redirectUri: String) = "https://pasejo.example/auth".also { call("startSignIn") }
    override fun state() = state.also { call("state") }
    override fun stores() = listOf(teamStore.copy(secrets = names.toList(), otp = otp.toList(), writable = writable && !offline)).also { call("stores") }
    override fun totp(store: String, name: String) = TotpCode("123456".toByteArray(), 20u).also { call("totp") }
    override fun unlock(identity: DecryptionIdentity): List<StoreView> {
        call("unlock")
        unlockedWith += identity
        onUnlock()
        refusals[identity]?.let { throw it }
        unlockError?.let { throw it }
        unlocked = true
        return stores()
    }
    override fun unlocked() = unlocked.also { call("unlocked") }
    override fun declareTier(tier: DeviceTier) {
        call("declareTier")
        this.tier = tier
    }
    override fun attest(signingChain: List<ByteArray>, agreementChain: List<ByteArray>) {
        call("attest")
    }
    override fun setDevicePolicy(entries: List<PolicyEntry>) {
        call("setDevicePolicy")
        policyLayer = entries
    }
    override fun policy() = policy.also { call("policy") }
    override fun allowCopy() {
        call("allowCopy")
        copyRefusal?.let { throw it }
    }
    override fun clipboardSeconds(wanted: UInt): UInt {
        call("clipboardSeconds")
        return policy.clipboardClearSeconds?.let { minOf(it, wanted) } ?: wanted
    }

    /**
     * Refuses as the core does before a write: while locked, from the
     * offline copy, without a writer grant, or with a queued refusal, which
     * stands for the server's.
     */
    private fun writing(name: String) {
        call(name)
        if (!unlocked) throw MobileException.Locked()
        if (offline) throw MobileException.Write(WriteRefusal.Offline)
        if (!writable) throw MobileException.Write(WriteRefusal.ReadOnly)
        writeErrors.removeFirstOrNull()?.let {
            beforeRefusal()
            throw it
        }
    }
    override fun setSecret(store: String, name: String, value: String) {
        writing("setSecret")
        if (name.isBlank()) throw MobileException.Write(WriteRefusal.NameMissing)
        if (name !in names) names += name
        secrets[name] = value
        writes += "set:$name"
    }
    override fun removeSecret(store: String, name: String) {
        writing("removeSecret")
        if (name !in names) throw MobileException.NotFound()
        names -= name
        secrets -= name
        writes += "remove:$name"
    }
    override fun renameSecret(store: String, from: String, to: String) {
        writing("renameSecret")
        if (from !in names) throw MobileException.NotFound()
        if (to in names) throw MobileException.Write(WriteRefusal.NameTaken)
        names[names.indexOf(from)] = to
        secrets.remove(from)?.let { secrets[to] = it }
        writes += "rename:$from>$to"
    }

    /** The one-time password a transfer copies into the store, as one commit. */
    fun addOtp(name: String) {
        writing("transfer")
        if (name !in otp) otp += name
        writes += "otp:$name"
    }

    /** The removal of a one-time password a transfer moved away, as one commit. */
    fun removeOtp(name: String) {
        writing("transfer")
        otp -= name
        writes += "remove-otp:$name"
    }
}

/** A store file that lost its store key, as one somebody wrote from the public keys alone. */
val storeChange = StoreChange(emptyList(), emptyList(), storeKeyMissing = true, storeKeyReplaced = false, rolledBackFrom = null, rolledBackTo = null)

/** The recipient the fake core gives this phone. */
const val PHONE_KEY = "age1phone"

/**
 * The core's store files over documents whose bytes spell their entries:
 * `name=value` pairs separated by `;`, HOTP entries as `#name=counter`,
 * TOTP entries as `@name=secret` (a secret of `bad` refuses codes, as a
 * malformed one does), and recipients as `!name=key`; this phone's key is
 * [PHONE_KEY], and keys starting `age1plugin` cannot be encrypted to.
 * Documents in [refused] are not encrypted to this phone. Edits, saves and
 * commits follow the core's contract: a save of an unchanged document
 * writes, a changed one needs an identity and merges three ways against the
 * last document read or written (conflicting on the names in [conflicting],
 * and keeping the higher of two HOTP counters),
 * and edits wait while a save is not committed. A HOTP code is held from
 * its advance until the commit of a save that wrote its counter, and
 * dropped when the commit wrote another device's higher counter.
 */
class FakeFileStores(private val events: MutableList<String> = mutableListOf()) : FileStoresInterface {
    private class Open(
        val label: String,
        var base: String,
        val secrets: MutableMap<String, String>,
        val hotp: MutableMap<String, Int>,
        val totp: MutableMap<String, String>,
        val recipients: MutableList<Pair<String, String>>,
    ) {
        var edited = false
        var pending: String? = null
        val held = mutableMapOf<String, String>()
        val released = mutableMapOf<String, String>()
    }

    private val open = linkedMapOf<String, Open>()
    val refused = mutableSetOf<String>()
    var matches: (String) -> List<FillMatch> = { emptyList() }
    val fills = mutableListOf<Pair<String, String>>()
    var opens = 0

    /**
     * Whether a fill names the requested host exactly, so that it advances
     * the HOTP entry of the filled secret's name, as the core does.
     */
    var exactFills = true

    /** The recipient each store cannot be encrypted to, by store id. */
    val unwritable = mutableMapOf<String, String>()

    /** What a merge answers about a document the core no longer trusts; `null` while it trusts every one. */
    var storeChange: StoreChange? = null

    /** Entry names that conflict when a changed document is merged. */
    val conflicting = mutableListOf<FileConflict>()

    /** Whether each save received an identity, in order. */
    val saves = mutableListOf<Boolean>()
    val commits = mutableListOf<String>()

    /** Runs when a commit is reported, before the core takes the bytes as its base. */
    var onCommit: () -> Unit = {}

    /** The device names of the stores created, in order. */
    val created = mutableListOf<String>()

    private class Parsed(
        val secrets: MutableMap<String, String>,
        val hotp: MutableMap<String, Int>,
        val totp: MutableMap<String, String>,
        val recipients: MutableList<Pair<String, String>>,
    )

    private fun parse(text: String): Parsed {
        val pairs = text.split(';').filter { it.isNotEmpty() }.map { it.substringBefore('=') to it.substringAfter('=') }
        fun marked(mark: Char) = pairs.filter { it.first.startsWith(mark) }.map { it.first.drop(1) to it.second }
        return Parsed(
            secrets = pairs.filterNot { it.first.first() in "#@!" }.toMap().toMutableMap(),
            hotp = marked('#').associate { it.first to it.second.toInt() }.toMutableMap(),
            totp = marked('@').toMap().toMutableMap(),
            recipients = marked('!').toMutableList(),
        )
    }

    private fun text(
        store: Open,
        secrets: Map<String, String> = store.secrets,
        hotp: Map<String, Int> = store.hotp,
        recipients: List<Pair<String, String>> = store.recipients,
        totp: Map<String, String> = store.totp,
    ) =
        (recipients.map { "!${it.first}=${it.second};" } + secrets.map { "${it.key}=${it.value};" } +
            hotp.map { "#${it.key}=${it.value};" } + totp.map { "@${it.key}=${it.value};" }).joinToString("")

    private fun keep(id: String, label: String, text: String) {
        val parsed = parse(text)
        open[id] = Open(label, text, parsed.secrets, parsed.hotp, parsed.totp, parsed.recipients)
    }

    override fun open(id: String, label: String, bytes: ByteArray, identity: DecryptionIdentity): StoreView {
        events += "core.open:$id"
        opens++
        val text = String(bytes)
        if (text in refused) throw MobileException.NotARecipient()
        keep(id, label, text)
        return view(id)
    }
    override fun create(id: String, label: String, deviceName: String, identity: DecryptionIdentity): ByteArray {
        created += deviceName
        val text = "!$deviceName=$PHONE_KEY;"
        keep(id, label, text)
        return text.toByteArray()
    }
    override fun recipients(id: String) = file(id).recipients.map { (name, key) ->
        FileRecipient(name, key, device = key == PHONE_KEY, supported = !key.startsWith("age1plugin"))
    }
    override fun addRecipient(id: String, name: String, publicKey: String) {
        val key = publicKey.trim()
        if (!key.startsWith("age1") && !key.startsWith("ssh-")) throw MobileException.File(FileRefusal.NOT_A_KEY)
        if (key.startsWith("age1plugin")) throw MobileException.File(FileRefusal.RECIPIENT_UNSUPPORTED)
        if (name.isBlank()) throw MobileException.File(FileRefusal.NAME_MISSING)
        if (file(id).recipients.any { it.second == key }) throw MobileException.File(FileRefusal.RECIPIENT_LISTED)
        edit(id).recipients += name to key
    }
    override fun removeRecipient(id: String, publicKey: String) {
        if (publicKey == PHONE_KEY) throw MobileException.File(FileRefusal.DEVICE_RECIPIENT)
        if (file(id).recipients.none { it.second == publicKey }) throw MobileException.NotFound()
        edit(id).recipients.removeAll { it.second == publicKey }
    }
    override fun isHotp(id: String, name: String): Boolean {
        val store = file(id)
        if (name !in store.hotp && name !in store.totp) throw MobileException.NotFound()
        return name in store.hotp
    }
    private fun view(id: String) =
        open.getValue(id).let { StoreView(id, it.label, it.secrets.keys.toList(), it.hotp.keys.toList() + it.totp.keys, writable = id !in unwritable) }
    private fun file(id: String): Open {
        if (open.isEmpty()) throw MobileException.Locked()
        return open[id] ?: throw MobileException.NotFound()
    }
    private fun secret(id: String, name: String): String = file(id).secrets[name] ?: throw MobileException.NotFound()
    private fun edit(id: String): Open = file(id).also {
        if (it.pending != null) throw MobileException.File(FileRefusal.SAVE_NOT_WRITTEN)
        it.edited = true
    }

    /** The store for an edit of its entries, which the core refuses while it lists a recipient in [unwritable]. */
    private fun editEntries(id: String): Open {
        file(id)
        if (id in unwritable) throw MobileException.File(FileRefusal.READ_ONLY)
        return edit(id)
    }

    override fun lock() = open.clear()
    override fun setPolicy(organization: PolicyView?) {
        events += "setPolicy"
    }
    override fun moveDevice(id: String, identity: DecryptionIdentity) = unused()

    // The app keeps no pins, so no screen makes these calls.
    override fun openPinned(id: String, label: String, bytes: ByteArray, identity: DecryptionIdentity, pin: String?): PinnedOpen = unused()
    override fun acknowledge(id: String, label: String, bytes: ByteArray, identity: DecryptionIdentity): StoreView = unused()
    override fun pin(id: String): String? = unused()
    override fun restorePinned(id: String, label: String, base: ByteArray, written: ByteArray, identity: DecryptionIdentity, pin: String): StoreView = unused()

    override fun close(id: String) {
        open.remove(id)
    }
    override fun unlocked() = open.isNotEmpty()
    override fun stores() = open.keys.map(::view)
    override fun reveal(id: String, name: String) = secret(id, name).toByteArray()
    override fun totp(id: String, name: String): TotpCode {
        val store = file(id)
        if (name in store.hotp) throw MobileException.Invalid(InvalidReason.ONLY_TOTP)
        val secret = store.totp[name] ?: throw MobileException.NotFound()
        if (secret == "bad") throw MobileException.Invalid(InvalidReason.INVALID_ONE_TIME_PASSWORD)
        return TotpCode("654321".toByteArray(), 10u)
    }
    override fun query(request: FillRequest, verifier: DomainVerifier?) =
        QueryResult(open.keys.flatMap { matches(it) }, emptyList(), request)
    override fun fill(request: FillRequest, store: String, name: String): FillCredential {
        val value = secret(store, name)
        fills += store to name
        if (!exactFills || name !in file(store).hotp) return FillCredential("file-user", value.toByteArray(), null, null)
        val hotp = try {
            advanceHotp(store, name)
            HotpFill.Advanced
        } catch (refused: MobileException.File) {
            HotpFill.Refused(refused.refusal)
        }
        return FillCredential("file-user", value.toByteArray(), null, hotp)
    }
    override fun unwritable(id: String): String? = file(id).let { unwritable[id] }
    override fun edited(id: String) = file(id).edited
    // The screens these fakes stand behind make none of these calls.

    /** The passkeys each store file holds, by store. */
    val passkeys = mutableMapOf<String, List<FilePasskey>>()
    override fun passkeys(id: String): List<FilePasskey> = passkeys[id].orEmpty()
    override fun removePasskey(id: String, name: String) = unused()
    override fun passkeyStores(): List<StoreView> = unused()
    override fun queryPasskeys(rpId: String, origin: String, allowCredentials: List<String>): List<PasskeyOffer> = unused()
    override fun assertPasskey(store: String, name: String, request: String, caller: PasskeyCaller, userVerified: Boolean): String = unused()
    override fun createPasskey(store: String, name: String, options: String, caller: PasskeyCaller, userVerified: Boolean, current: ByteArray, identity: DecryptionIdentity?): SaveOutcome = unused()
    override fun passkeyRegistration(store: String, name: String): String = unused()
    override fun transfer(request: TransferRequest): TransferOutcome = unused()
    override fun finishMove(pending: PendingMove): TransferOutcome = unused()
    override fun transferReaders(from: StoreRef, to: StoreRef): TransferReaders = unused()

    override fun committed(id: String, bytes: ByteArray) {
        val store = file(id)
        val written = String(bytes)
        if (store.pending != written) throw MobileException.File(FileRefusal.NOT_LAST_SAVE)
        onCommit()
        val parsed = parse(written)
        store.held.filter { (name, _) -> store.hotp[name] == parsed.hotp[name] }.forEach { (name, code) -> store.released[name] = code }
        store.held.clear()
        store.secrets.clear()
        store.secrets.putAll(parsed.secrets)
        store.hotp.clear()
        store.hotp.putAll(parsed.hotp)
        store.totp.clear()
        store.totp.putAll(parsed.totp)
        store.base = written
        store.pending = null
        store.edited = false
        commits += id
    }
    override fun advanceHotp(id: String, name: String) {
        val counter = file(id).hotp[name] ?: throw MobileException.NotFound()
        val store = editEntries(id)
        store.hotp[name] = counter + 1
        store.released.remove(name)
        store.held[name] = "code-$counter"
    }
    override fun hotpCode(id: String, name: String): ByteArray {
        val store = file(id)
        store.released[name]?.let { return it.toByteArray() }
        if (name in store.held) throw MobileException.File(FileRefusal.HOTP_NOT_WRITTEN)
        throw MobileException.File(FileRefusal.HOTP_NOT_ADVANCED)
    }
    override fun pending(id: String): ByteArray? = file(id).pending?.toByteArray()
    override fun restore(id: String, label: String, base: ByteArray, written: ByteArray, identity: DecryptionIdentity): StoreView {
        events += "core.restore:$id"
        opens++
        keep(id, label, String(written))
        val store = open.getValue(id)
        store.base = String(base)
        store.pending = String(written)
        store.edited = true
        return view(id)
    }
    override fun refresh(id: String, current: ByteArray, identity: DecryptionIdentity): StoreView {
        events += "core.refresh:$id"
        val store = file(id)
        val text = String(current)
        if (!store.edited && store.pending == null && store.base != text) keep(id, store.label, text)
        return view(id)
    }
    override fun removeSecret(id: String, name: String) {
        secret(id, name)
        editEntries(id).secrets.remove(name)
    }
    override fun renameSecret(id: String, from: String, to: String) {
        val value = secret(id, from)
        if (to in file(id).secrets) throw MobileException.File(FileRefusal.NAME_TAKEN)
        editEntries(id).secrets.remove(from)
        file(id).secrets[to] = value
    }
    override fun save(id: String, current: ByteArray, identity: DecryptionIdentity?): SaveOutcome {
        events += if (identity == null) "core.save:$id" else "core.merge:$id"
        val store = file(id)
        saves += identity != null
        store.pending = null
        if (!store.edited) return SaveOutcome.Unchanged
        val text = String(current)
        val target = if (text == store.base) {
            text(store)
        } else {
            if (identity == null) return SaveOutcome.NeedsIdentity
            storeChange?.let { return SaveOutcome.StoreChanged(it) }
            if (conflicting.isNotEmpty()) return SaveOutcome.Conflicts(conflicting.toList())
            val base = parse(store.base)
            val theirs = parse(text)
            val counters = (theirs.hotp.keys + store.hotp.keys).associateWith { maxOf(theirs.hotp[it] ?: 0, store.hotp[it] ?: 0) }
            val recipients = merged(
                base.recipients.associate { it.second to it.first },
                theirs.recipients.associate { it.second to it.first },
                store.recipients.associate { it.second to it.first },
            ).map { (key, name) -> name to key }
            text(store, merged(base.secrets, theirs.secrets, store.secrets), counters, recipients, merged(base.totp, theirs.totp, store.totp))
        }
        unwritable[id]?.let { return SaveOutcome.Unwritable(it) }
        store.pending = target
        return SaveOutcome.Write(target.toByteArray())
    }
    override fun setSecret(id: String, name: String, value: String) {
        editEntries(id).secrets[name] = value
    }

    /** What a transfer reads of `kind` under `name`: the secret, or `#counter` or `@secret` of a one-time password. */
    fun entry(id: String, name: String, kind: TransferEntry): String? = file(id).let { entry(name, kind, it.secrets, it.hotp, it.totp) }

    /** [entry] in the store's document as last read or written. */
    fun saved(id: String, name: String, kind: TransferEntry): String? = parse(file(id).base).let { entry(name, kind, it.secrets, it.hotp, it.totp) }

    private fun entry(name: String, kind: TransferEntry, secrets: Map<String, String>, hotp: Map<String, Int>, totp: Map<String, String>): String? =
        if (kind == TransferEntry.SECRET) secrets[name] else hotp[name]?.let { "#$it" } ?: totp[name]?.let { "@$it" }

    /** Sets what [entry] returns; `null` removes the entry. */
    fun setEntry(id: String, name: String, kind: TransferEntry, value: String?) {
        val store = editEntries(id)
        if (kind == TransferEntry.SECRET) {
            if (value == null) store.secrets.remove(name) else store.secrets[name] = value
            return
        }
        store.hotp.remove(name)
        store.totp.remove(name)
        if (value?.startsWith('#') == true) store.hotp[name] = value.drop(1).toInt() else if (value != null) store.totp[name] = value.drop(1)
    }

    /**
     * A Google export in the fake's own text: `name=password;` pairs, of
     * which one without a password is left out; a text holding `not-csv`
     * does not read.
     */
    private fun googleEntries(csv: ByteArray): Pair<Map<String, String>, List<LeftOutEntry>> {
        val text = String(csv)
        if ("not-csv" in text) throw MobileException.Import(ImportRefusal.NotCsv("fake"))
        val pairs = text.split(';').filter { it.isNotEmpty() }.mapIndexed { index, pair -> index + 2 to (pair.substringBefore('=') to pair.substringAfter('=')) }
        val leftOut = pairs.filter { it.second.second.isEmpty() }.map { (line, pair) -> LeftOutEntry(line.toULong(), pair.first, LeftOutReason.MISSING_PASSWORD) }
        return pairs.filter { it.second.second.isNotEmpty() }.associate { it.second } to leftOut
    }

    /** The Google exports previewed and imported, as the store and whether secrets were replaced. */
    val googleImports = mutableListOf<Pair<String, Boolean>>()

    override fun previewGoogleCsv(id: String, csv: ByteArray): CsvImportPreview {
        val store = file(id)
        val (entries, leftOut) = googleEntries(csv)
        return CsvImportPreview(entries.keys.toList(), entries.keys.filter { it in store.secrets }, emptyList(), leftOut, 0u)
    }

    override fun importGoogleCsv(id: String, csv: ByteArray, replace: Boolean): CsvImportOutcome {
        val (entries, leftOut) = googleEntries(csv)
        val store = edit(id)
        val kept = if (replace) emptyList() else entries.keys.filter { it in store.secrets }
        val written = entries.filterKeys { it !in kept }
        store.secrets.putAll(written)
        googleImports += id to replace
        return CsvImportOutcome(written.keys.toList(), kept, leftOut)
    }

    override fun exportGoogleCsv(id: String): CsvExport {
        val store = file(id)
        if (exportForbidden) throw MobileException.Policy(PolicyDenial("export_allowed", PolicyReason.Forbidden, null))
        val csv = "name,url,username,password,note\n" + store.secrets.entries.joinToString("") { "${it.key},,,${it.value},\n" }
        return CsvExport(csv.toByteArray(), emptyList(), store.secrets.keys.toList(), store.hotp.keys.toList() + store.totp.keys)
    }

    /** Whether the organization's policy forbids exports. */
    var exportForbidden = false

    /**
     * The three-way merge of the core's store merge: an entry only one side
     * changed, added or removed since `base` takes that side; the names in
     * [conflicting] stand for entries both sides changed, so for any other
     * entry both changed this side wins.
     */
    private fun <V> merged(base: Map<String, V>, theirs: Map<String, V>, ours: Map<String, V>): Map<String, V> {
        val result = linkedMapOf<String, V>()
        for (name in theirs.keys + ours.keys) {
            val value = if (ours[name] == base[name]) theirs[name] else ours[name]
            if (value != null) result[name] = value
        }
        return result
    }
}

/**
 * The core's cross-store calls over a [FakeDevice] and [FakeFileStores], in
 * the order and with the refusals of the core: a transfer writes the target
 * first, a move into a server's store then removes the entry from the
 * source, and one into a store file waits for [finishMove], which compares
 * with the target's document as last read or written.
 */
class FakeTransfers(private val device: () -> DeviceInterface?, private val files: FakeFileStores) : EntryTransfers {
    /** What each next call throws, `null` for one that goes through. */
    val errors = ArrayDeque<Throwable?>()

    /** The transfers and finished moves in order, as `COPY SECRET`, `MOVE SECRET over` and `FINISH SECRET`. */
    val calls = mutableListOf<String>()

    /** What [readers] answers. */
    var readers: Result<TransferReaders> = Result.success(TransferReaders(emptyList(), differ = false))

    private fun server() = device() as? FakeDevice ?: throw MobileException.Transfer(TransferRefusal.NeedsDevice)

    private fun value(ref: StoreRef, name: String, kind: TransferEntry): String? = when (ref) {
        is StoreRef.File -> files.entry(ref.id, name, kind)
        is StoreRef.Server -> server().let { device ->
            if (kind == TransferEntry.SECRET) device.secrets[name] ?: "pw-$name".takeIf { name in device.names } else "@$name".takeIf { name in device.otp }
        }
    }

    private fun put(ref: StoreRef, name: String, kind: TransferEntry, value: String) = when (ref) {
        is StoreRef.File -> files.setEntry(ref.id, name, kind, value)
        is StoreRef.Server -> if (kind == TransferEntry.SECRET) server().setSecret(ref.id, name, value) else server().addOtp(name)
    }

    private fun remove(ref: StoreRef, name: String, kind: TransferEntry) = when (ref) {
        is StoreRef.File -> files.setEntry(ref.id, name, kind, null)
        is StoreRef.Server -> if (kind == TransferEntry.SECRET) server().removeSecret(ref.id, name) else server().removeOtp(name)
    }

    private fun edited(ref: StoreRef) = if (ref is StoreRef.File) listOf(ref.id) else emptyList()

    override fun transfer(request: TransferRequest): TransferOutcome {
        calls += "${request.mode} ${request.entry}" + if (request.overwrite) " over" else ""
        errors.removeFirstOrNull()?.let { throw it }
        if (request.from == request.to) throw MobileException.Transfer(TransferRefusal.SameStore)
        if (request.newName.isBlank()) throw MobileException.Transfer(TransferRefusal.NameMissing)
        if (request.from is StoreRef.Server && request.to is StoreRef.File && !server().policy.exportAllowed) {
            throw MobileException.Policy(PolicyDenial("export_allowed", PolicyReason.Forbidden, null))
        }
        val value = value(request.from, request.name, request.entry) ?: throw MobileException.NotFound()
        if (!request.overwrite && value(request.to, request.newName, request.entry) != null) throw MobileException.Transfer(TransferRefusal.TargetTaken)
        put(request.to, request.newName, request.entry, value)
        if (request.mode == TransferMode.COPY) return TransferOutcome.Done(edited(request.to))
        val to = request.to
        if (to is StoreRef.File) return TransferOutcome.SaveTarget(to.id, PendingMove(request.from, request.name, to.id, request.newName, request.entry))
        try {
            remove(request.from, request.name, request.entry)
        } catch (error: MobileException) {
            throw MobileException.Transfer(TransferRefusal.SourceKept(error.toString()))
        }
        return TransferOutcome.Done(edited(request.from))
    }

    override fun finishMove(pending: PendingMove): TransferOutcome {
        calls += "FINISH ${pending.entry}"
        errors.removeFirstOrNull()?.let { throw it }
        if (files.pending(pending.to) != null) throw MobileException.File(FileRefusal.SAVE_NOT_WRITTEN)
        val value = value(pending.from, pending.name, pending.entry) ?: throw MobileException.NotFound()
        if (files.saved(pending.to, pending.newName, pending.entry) != value) throw MobileException.Transfer(TransferRefusal.TargetNotSaved)
        remove(pending.from, pending.name, pending.entry)
        return TransferOutcome.Done(edited(pending.from))
    }

    override fun readers(from: StoreRef, to: StoreRef): TransferReaders = readers.getOrThrow()
}

/**
 * Documents in memory by URI; a missing one fails to read, as a deleted
 * document does. [writeError] fails every write, and [deleteRefused] makes
 * the provider refuse deletes.
 */
class FakeDocuments(val texts: MutableMap<String, String> = mutableMapOf()) : StoreDocuments {
    var writeError: Throwable? = null
    var deleteRefused = false
    val writes = mutableListOf<String>()
    val released = mutableListOf<String>()
    val deleted = mutableListOf<String>()

    /** Runs once after the next read, as another device writing the document right after it. */
    var afterRead: (() -> Unit)? = null

    override fun read(uri: String): ByteArray {
        val bytes = texts[uri]?.toByteArray() ?: throw java.io.FileNotFoundException(uri)
        afterRead?.also { afterRead = null }?.invoke()
        return bytes
    }
    override fun write(uri: String, bytes: ByteArray) {
        writeError?.let { throw it }
        texts[uri] = String(bytes)
        writes += uri
    }
    override fun release(uri: String) {
        released += uri
    }
    override fun delete(uri: String) {
        if (deleteRefused) throw DocumentNotDeletedException()
        texts.remove(uri)
        deleted += uri
    }
}

/** The list of store files, in memory. */
class FakeStoreFileList(vararg files: StoreFile) : StoreFileList {
    val files = files.toMutableList()
    override fun all() = files.toList()
    override fun add(file: StoreFile) {
        files.removeAll { it.id == file.id }
        files += file
    }
    override fun remove(id: String) {
        files.removeAll { it.id == id }
    }
    override fun clear() = files.clear()
    override fun update(id: String, change: (StoreFile) -> StoreFile) {
        val index = files.indexOfFirst { it.id == id }
        if (index >= 0) files[index] = change(files[index])
    }
}

/** The host key every fake git host presents unless a test changes it. */
const val HOST_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIHostKeyOfTheFakeGitHost"

/**
 * A git host with one repository: its branch, the store file at [path]
 * on it (`null` for none), the seeds it accepts as deploy keys, and the
 * key it presents. [racing] lists files other devices push just before
 * each of this device's pushes, which the host then rejects.
 */
class FakeGitHost(var bytes: String?, var hostKey: String = HOST_KEY) {
    var branch = "main"
    var path = "team.age"
    var offline = false
    val authorized = mutableListOf<List<Byte>>()
    val racing = ArrayDeque<String>()
    var pushes = 0

    fun authorize(seed: ByteArray) {
        authorized += seed.toList()
    }
}

/**
 * The git library over [FakeGitHost]s by URL, following its contract: a
 * repository's fetched head and unpushed commit outlive [close] and
 * [lock] and go with [remove]; a save fetches, pushes a ready unpushed
 * commit or commits what the merge returns, retries a rejected push, and
 * reports `committed` only after an accepted push. Files travel as
 * ISO-8859-1 text, which keeps every byte, so the core's binary store
 * files pass unchanged.
 */
class FakeGitStores(private val events: MutableList<String> = mutableListOf()) : GitStoresInterface {
    val hosts = mutableMapOf<String, FakeGitHost>()

    /** Runs just before each push the host accepts. */
    var beforePush: (String) -> Unit = {}

    /** Runs as each save starts, before it fetches. */
    var beforeSave: (String) -> Unit = {}

    private class Local(var fetched: String? = null, var unpushed: Pair<String, String>? = null)
    private class Repo(val host: FakeGitHost, val remote: GitRemote, val keys: SshKeys, val local: Local)

    private val locals = mutableMapOf<String, Local>()
    private val open = mutableMapOf<String, Repo>()
    val opens = mutableListOf<String>()
    val saves = mutableListOf<String>()

    /** Fetches; `false` when the host cannot be reached. */
    private fun fetch(repo: Repo): Boolean {
        val host = repo.host
        if (host.offline) return false
        if (host.hostKey != repo.keys.hostKey) throw GitException.HostKeyMismatch(host.hostKey)
        if (repo.keys.seed.toList() !in host.authorized) throw GitException.AuthenticationFailed()
        if (host.branch != repo.remote.branch) throw GitException.BranchMissing()
        if (host.path != repo.remote.path || host.bytes == null) throw GitException.FileMissing()
        repo.local.fetched = host.bytes
        return true
    }

    private fun unpushed(local: Local) = local.unpushed?.let { (parent, bytes) ->
        Unpushed(parent.toByteArray(Charsets.ISO_8859_1), bytes.toByteArray(Charsets.ISO_8859_1), onHead = parent == local.fetched)
    }

    override fun open(id: String, remote: GitRemote, keys: SshKeys): GitHead {
        if (!remote.url.contains(':')) throw GitException.RemoteInvalid()
        val host = hosts[remote.url] ?: throw GitException.RepositoryFailed()
        events += "git.open:$id"
        val repo = Repo(host, remote, SshKeys(keys.seed.copyOf(), keys.hostKey), locals.getOrPut(id) { Local() })
        val offline = !fetch(repo)
        val fetched = repo.local.fetched ?: throw GitException.Unreachable()
        open[id] = repo
        opens += id
        return GitHead(fetched.toByteArray(Charsets.ISO_8859_1), unpushed(repo.local), offline)
    }

    private fun repo(id: String): Repo {
        if (open.isEmpty()) throw GitException.Locked()
        return open[id] ?: throw GitException.NotFound()
    }

    override fun pull(id: String): ByteArray {
        events += "git.pull:$id"
        val repo = repo(id)
        if (!fetch(repo)) throw GitException.Unreachable()
        return requireNotNull(repo.local.fetched).toByteArray(Charsets.ISO_8859_1)
    }

    override fun save(id: String, merge: StoreMerge): SyncOutcome {
        events += "git.save:$id"
        beforeSave(id)
        val repo = repo(id)
        saves += id
        val local = repo.local
        var online = fetch(repo)
        repeat(4) {
            val ready = unpushed(local)?.takeIf { it.onHead && merge.pending()?.contentEquals(it.bytes) == true }
            val bytes = ready?.let { String(it.bytes, Charsets.ISO_8859_1) } ?: when (val outcome = merge.merge(requireNotNull(local.fetched).toByteArray(Charsets.ISO_8859_1))) {
                is MergeOutcome.Write -> String(outcome.bytes, Charsets.ISO_8859_1).also { local.unpushed = requireNotNull(local.fetched) to it }
                MergeOutcome.Unchanged -> return SyncOutcome.UNCHANGED
                MergeOutcome.NeedsIdentity -> return SyncOutcome.NEEDS_IDENTITY
                MergeOutcome.Conflicts -> return SyncOutcome.CONFLICTS
                MergeOutcome.Unwritable -> return SyncOutcome.UNWRITABLE
            }
            if (!online || repo.host.offline) return SyncOutcome.PENDING
            val race = repo.host.racing.removeFirstOrNull()
            if (race != null) {
                repo.host.bytes = race
                online = fetch(repo)
            } else {
                beforePush(id)
                events += "push:$id"
                repo.host.bytes = bytes
                repo.host.pushes++
                local.fetched = bytes
                local.unpushed = null
                merge.committed(bytes.toByteArray(Charsets.ISO_8859_1))
                return SyncOutcome.PUSHED
            }
        }
        throw GitException.PushRejected()
    }

    override fun pending(id: String) = repo(id).local.unpushed != null

    override fun close(id: String) {
        open.remove(id)
    }

    override fun lock() = open.clear()

    override fun remove(id: String) {
        open.remove(id)
        locals.remove(id)
    }

    /** Whether store `id` has a local repository. */
    fun kept(id: String) = id in locals

    /** Whether store `id` is open. */
    fun isOpen(id: String) = id in open
}

/** Deploy key seeds in memory: each new seed is 32 bytes of the next number. */
class FakeDeployKeys : DeployKeys {
    val seeds = mutableMapOf<String, ByteArray>()
    private var next: Byte = 1

    override fun create(store: String): ByteArray {
        val seed = ByteArray(32) { next }
        next++
        seeds[store] = seed.copyOf()
        return seed
    }

    override fun seed(store: String): ByteArray = seeds[store]?.copyOf() ?: throw DeployKeyMissingException()

    override fun delete(store: String) {
        seeds.remove(store)
    }
}

/** The kept repository set-up, in memory. */
class FakePendingRepositories : PendingRepositories {
    var pending: PendingRepository? = null
    override fun load() = pending
    override fun save(pending: PendingRepository) {
        this.pending = pending
    }
    override fun clear() {
        pending = null
    }
}

/** A post-quantum age identity in software, as the sealed tier makes one. */
fun pqIdentity(): DecryptionIdentity = DecryptionIdentity.postQuantum(softwareXwing(generateSecret()))

/** A call of the core that no screen under test makes. */
fun unused(): Nothing = throw UnsupportedOperationException("the screens never make this call")

/**
 * A composite signer in software, a P-384 `scalar` and an ML-DSA-87 `seed`,
 * as the sealed tier makes one. The core copies and wipes both arguments, so
 * callers that need them again pass copies.
 */
fun softwareSigner(scalar: ByteArray = generateEcdsaScalar(), seed: ByteArray = generateSecret()): DeviceSigner =
    DeviceSigner(softwareEcdsaSigner(scalar), seed)

/** An age identity the fake device never uses. */
val unusedIdentity: DecryptionIdentity by lazy { pqIdentity() }

/**
 * The app as the screens see it. Requests wait in a queue until the test
 * finishes them, as on the worker; the requests count is the real one.
 */
open class FakePlatform(override var device: DeviceInterface?, vararg files: StoreFile) : Platform {
    val fake get() = device as FakeDevice
    /** The authentications, the core's decryptions and merges, and the git calls, in the order they happened. */
    val events = mutableListOf<String>()
    val core = FakeFileStores(events)
    val fileList = FakeStoreFileList(*files)

    val docs = FakeDocuments()
    val git = FakeGitStores(events)
    val seeds = FakeDeployKeys()

    /** The time the clock shows. */
    var time = 1_000L

    /** How often a save waited for a repository. */
    var waits = 0

    /** The documents' text by URI; a missing one fails to read, as a deleted document does. */
    val documents get() = docs.texts
    val transfers = FakeTransfers({ device }, core)
    override val vault = Vault({ device }, FileSource(core, fileList, docs, git, seeds, { time }, { waits++ }), transfers = transfers)
    override val requests = InFlight()
    override var restoreError: Throwable? = null
    val queue = ArrayDeque<() -> Unit>()
    var authentication: Result<() -> DecryptionIdentity>? = Result.success { unusedIdentity }
    var authentications = 0
    var periodOpen = true
    var saves = 0

    /** The device state the last save persisted. */
    var saved: String? = null

    /** What PasejoApp keeps for the whole app and tells of a lock. */
    val session = AppSession()
    override val locks get() = session.locks

    /** Whether a request's work runs right now. */
    var inRequest = false

    /** What PasejoApp calls as onChange: the redraw of the screen in front. */
    var redraw: () -> Unit = {}

    override fun unlocked() = storesOpen(periodOpen, device, vault.files::unlocked)
    override fun lock() {
        periodOpen = false
        session.locked()
        device?.lock()
        vault.lock()
    }
    override fun save() {
        saves++
        saved = device?.state()
    }
    override fun text(id: Int, vararg args: Any) = "text $id ${args.toList()}"
    override fun describe(error: Throwable) = errorText(error).let { (text, args) -> text(text, *args.map(::worded).toTypedArray()) }
    private fun worded(arg: Any): Any = if (arg is Phrase) text(arg.text, *arg.args.map(::worded).toTypedArray()) else arg
    override fun authenticate(done: (Result<() -> Identities>) -> Unit) {
        events += "authenticate"
        authentications++
        done(requireNotNull(authentication).map { identity -> { Identities(identity(), previous?.invoke(), move) } })
    }

    /** The previous identity an authentication opens beside [authentication]'s, if any. */
    var previous: (() -> DecryptionIdentity)? = null

    /** Whether authentications come from the app's own screen, whose unlock moves keys. */
    var move = false
    override fun opened() {
        periodOpen = true
    }

    override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        requests.started()
        (device as? FakeDevice)?.held = true
        queue.addLast {
            val device = device as? FakeDevice
            device?.insideRequest = true
            inRequest = true
            val result = try {
                runCatching(work)
            } finally {
                device?.insideRequest = false
                inRequest = false
            }
            device?.held = queue.isNotEmpty()
            requests.finished({ done(result) }, redraw)
        }
    }

    /** Finishes the oldest running request. */
    fun finish() = queue.removeFirst()()

    fun finishAll() {
        while (queue.isNotEmpty()) finish()
    }
}

/** The main screen's environment over the shared fake app. */
open class FakeEnvironment(device: DeviceInterface?, vararg files: StoreFile) : FakePlatform(device, *files), MainEnvironment {
    val copied = mutableListOf<String>()
    var createError: Throwable? = null

    /** What the server of a device made by [create] says about itself. */
    var createInfo = FakeDevice().info
    var browseError: Throwable? = null
    val browsed = mutableListOf<String>()
    var resetInsideRequest: Boolean? = null

    var restoreFails = false
    var restores = 0

    /** The device a restore that succeeds brings back. */
    var restored: DeviceInterface? = null

    override fun restore() {
        restores++
        restoreError = if (restoreFails) java.security.KeyStoreException("key store refused") else null
        if (!restoreFails) restored?.let { device = it }
    }
    override var managed = ManagedConfig()
    override var policy: PolicyView? = null
    override var keyTier: Tier? = Tier.HARDWARE
    override var serverReset = false
    override fun dismissServerReset() {
        serverReset = false
    }
    override val supportedTier = Tier.HARDWARE
    override var chosenUnlockSeconds = 300
    override var setup = SetupValues("https://pasejo.example", "acme", "genesis", "")

    override fun unlockSeconds() = managed.unlockSeconds(chosenUnlockSeconds, policy?.unlockMaxSeconds?.toInt())
    var keysDeleted = false

    /**
     * The device [reset] or [forgetServer] dropped. The server keeps its
     * stores, so the next device [create] makes lists what this one left.
     */
    private var forgotten: FakeDevice? = null

    /** As PasejoApp forgets the organization of the set-up with the device. */
    private fun forgetOrganization() {
        session.forgotten()
        setup = setup.copy(org = "", genesis = "")
    }

    override fun reset() {
        keysDeleted = true
        forgetOrganization()
        forgotten = device as? FakeDevice ?: forgotten
        device = null
        vault.forget(pendingRepositories)
    }
    var keysEnsured = 0
    var keysError: Throwable? = null
    override fun ensureKeys() {
        keysError?.let { throw it }
        keysEnsured++
    }
    override fun recipient() = "age1phone"

    /** How often the screen asked for a store-file key rotation. */
    var rotationsRequested = 0
    override fun requestKeyRotation() {
        rotationsRequested++
    }
    override val deviceName = "Pixel 9a"
    override var hasCamera = true

    /** The names the document picker was asked to suggest, in order. */
    val documentRequests = mutableListOf<String>()
    override fun createDocument(name: String) {
        documentRequests += name
    }
    override fun forgetServer() {
        resetInsideRequest = inRequest
        forgetOrganization()
        forgotten = device as? FakeDevice ?: forgotten
        device = null
    }
    override fun browse(url: String) {
        browseError?.let { throw it }
        browsed += url
        savesBeforeBrowsing = saves
    }
    var savesBeforeBrowsing = -1
    /** Whether a device [create] makes holds a writer grant on its store. */
    var createWritable = true

    /** The devices that wait for approval beside a device made by [create]; the list is the device's own. */
    var createPending = mutableListOf<PendingDevice>()
    override fun create(server: String): DeviceInterface = FakeDevice().also {
        (device as? FakeDevice ?: forgotten)?.let { previous ->
            it.names.clear()
            it.names += previous.names
            it.secrets.clear()
            it.secrets += previous.secrets
            it.otp.clear()
            it.otp += previous.otp
        }
        it.connectError = createError
        it.info = createInfo
        it.writable = createWritable
        it.pendingOwn = createPending
        device = it
    }

    /** What [autofill] reports; pasejo is the service and no Chrome is installed unless a test says otherwise. */
    var autofillReading = AutofillReading(supported = true, active = true, another = false)
    override fun autofill() = autofillReading

    /** How often the import and the export of Google's CSV were opened. */
    var importsStarted = 0
    var exportsStarted = 0
    override fun startImport() {
        importsStarted++
    }
    override fun startExport() {
        exportsStarted++
    }

    /** Whether this build has the sign-up; off, as in a build without the hosted package. */
    override var signUpAvailable = false
    var signUpsStarted = 0
    override fun startSignUp() {
        signUpsStarted++
    }
    override var orgReport: OrgChangeReport? by session::orgReport
    override val adminDesk get() = session.adminDesk
    override var membership: MembershipStep by session::membership

    /** What was shared with another app, in order. */
    val shared = mutableListOf<String>()
    override fun share(text: String, title: String) {
        shared += text
    }

    /** What the person answers when asked to confirm; `null` leaves the prompt open in [prompts]. */
    var confirmation: Result<Unit>? = Result.success(Unit)
    val prompts = ArrayDeque<(Result<Unit>) -> Unit>()
    var confirmations = 0

    /** What the last authentication said it was for. */
    var confirmedFor: Int? = null
    override fun confirm(subtitle: Int, done: (Result<Unit>) -> Unit) {
        confirmations++
        confirmedFor = subtitle
        confirmation?.let(done) ?: prompts.addLast(done)
    }

    /** The questions to the server that wait for their answer, oldest first; they are no requests. */
    val serverQuestions = ArrayDeque<(Result<ServerInfo>) -> Unit>()
    override fun askServer(done: (Result<ServerInfo>) -> Unit) {
        fake.state()
        serverQuestions += done
    }

    /** Why the server refuses each passkey, by the passkey's name; one without a refusal signs in. */
    val passkeyRefusals = mutableMapOf<String, Throwable>()

    /** The names of the passkeys tried, in order. */
    val passkeysTried = mutableListOf<String>()
    override fun signInWithPasskey(device: DeviceInterface, passkey: StoredPasskey) {
        check(inRequest) { "a ceremony reaches the server" }
        passkeysTried += passkey.name
        passkeyRefusals[passkey.name]?.let { throw it }
        (device as FakeDevice).signedIn = true
    }

    /** The clear delay of each copy, in the order of [copied]. */
    val clearSeconds = mutableListOf<Int>()
    override fun copy(value: String, seconds: Int) {
        copied += value
        clearSeconds += seconds
    }

    override fun passwordDefaults() = PasswordOptions(
        length = 25u,
        numbers = true,
        lowercaseLetters = true,
        uppercaseLetters = true,
        symbols = false,
        spaces = false,
        excludeSimilarCharacters = true,
        strict = true,
    )

    override val pendingRepositories = FakePendingRepositories()
    override val deployKeys: DeployKeys get() = seeds

    /** The URLs whose host keys were fetched, in order. */
    val hostKeyFetches = mutableListOf<String>()

    /** The host key of the fake host at `url`, as the git library fetches it. */
    override fun sshHostKey(url: String): String {
        hostKeyFetches += url
        if (!url.contains(':')) throw GitException.RemoteInvalid()
        val host = git.hosts[url] ?: throw GitException.Unreachable()
        if (host.offline) throw GitException.Unreachable()
        return host.hostKey
    }

    /** An OpenSSH-shaped key whose data spells the seed's first byte. */
    override fun sshPublicKey(seed: ByteArray, comment: String) = "ssh-ed25519 AAAAseed${seed.first()} $comment"

    override fun now() = time

    /** The options of every generated password, in order. */
    val generated = mutableListOf<PasswordOptions>()

    /** A password of `length` letters `g`, refusing what the core refuses for a zero length or no kind. */
    override fun generatePassword(options: PasswordOptions): String {
        val kinds = listOf(options.numbers, options.lowercaseLetters, options.uppercaseLetters, options.symbols, options.spaces)
        if (options.length == 0u) throw MobileException.Password(PasswordRefusal.LENGTH_ZERO)
        if (kinds.none { it }) throw MobileException.Password(PasswordRefusal.NO_CHARACTER_KINDS)
        generated += options
        return "g".repeat(options.length.toInt())
    }
}
