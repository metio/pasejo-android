// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AdminRefusal
import wtf.metio.pasejo.core.Enrollment
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.RoleChoice
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.WriteRefusal

/**
 * Replays the traces of `model/routes.qnt` against [MainModel] and the
 * fakes: every step runs the trace's action, finishes every request, and
 * compares the screen, its back arrow, the store it shows and that store's
 * secrets with the model's state. The traces come from `model/traces`, or
 * from the directory `PASEJO_MODEL_TRACES` names, which CI fills with
 * fresh random runs.
 */
class RouteModelReplayTest {
    @Test
    fun theModelsTracesReplayAgainstMainModel() {
        val dir = System.getenv("PASEJO_MODEL_TRACES")?.let(::File) ?: File("../model/traces")
        val traces = dir.listFiles { file -> file.name.endsWith(".itf.json") }.orEmpty().sortedBy { it.name }
        assertTrue("no traces in ${dir.absolutePath}", traces.isNotEmpty())
        for (trace in traces) {
            Replay(trace.name, JSONObject(trace.readText()).getJSONArray("states")).run()
        }
    }
}

private const val DOCUMENT = "content://personal"
private const val REPOSITORY = "git-1"
private const val SERVER = "s1"
private const val ORGANIZATION = "5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a"

private class Replay(private val trace: String, private val states: JSONArray) {
    private val first = states.getJSONObject(0).getJSONObject("s")
    private val env = FakeEnvironment(
        when (first.getString("device")) {
            "none" -> null
            "signedOut" -> FakeDevice().apply { signedIn = false }
            "unjoined" -> FakeDevice().apply(::leave)
            else -> FakeDevice()
        },
    )
    private val model = MainModel(env)

    init {
        env.redraw = model::render
        if (first.getString("device") == "unjoined") env.setup = env.setup.copy(org = "", genesis = "")
        // The document exists whether it is listed or not, so choosing it lists it.
        env.documents[DOCUMENT] = "mail=pw;"
        val files = set(first.get("files"))
        if ("file" in files) env.fileList.add(StoreFile("file-1", DOCUMENT, "Personal"))
        if ("repo" in files) env.repositoryStore("mail=pw;", id = REPOSITORY)
        env.managed = ManagedConfig(
            serverUrl = "https://policy.example".takeIf { first.getBoolean("managedServer") },
            allowCopy = first.getBoolean("allowCopy"),
        )
        env.periodOpen = false
        // Traces written before the model followed the writer grant hold none and had it.
        env.createWritable = !first.optBoolean("serverReadOnly", false)
        (env.device as? FakeDevice)?.let {
            it.unlocked = false
            it.writable = env.createWritable
        }
        // Traces written before the model had pending devices hold no field, as if none waited.
        for (number in 1..counter(first, "pendingDevices")) env.createPending += ownPending("0$number".repeat(16))
        (env.device as? FakeDevice)?.pendingOwn = env.createPending
    }

    fun run() {
        if (first.getBoolean("period")) {
            model.unlock()
            env.finishAll()
        }
        model.render()
        env.finishAll()
        compare(0)
        for (index in 1 until states.length()) {
            perform(states.getJSONObject(index).getString("lastAction"), index)
            env.finishAll()
            compare(index)
        }
    }

    private val fake get() = env.device as FakeDevice

    /** The id of the listed store file in a document, which a chosen file names afresh. */
    private val fileId get() = env.vault.files.listed().first { it.git == null }.id

    private fun view(id: String): StoreView = env.vault.stores().first { it.id == id }

    private val shownStore: StoreView
        get() = when (val route = model.ui.route) {
            is Route.Entries -> route.store
            is Route.Entry -> route.store
            is Route.EditSecret -> route.store
            is Route.Conflicts -> route.store
            is Route.Recipients -> route.store
            is Route.AddRecipient -> route.store
            is Route.Transfer -> route.store
            else -> error("$trace: ${route::class.simpleName} shows no store")
        }

    private fun row(id: String) = (model.ui.route as Route.Stores).stores.first { it.fileId == id }

    private fun perform(action: String, index: Int) {
        when (action) {
            "back" -> model.back()
            "connect" -> model.connect()
            "addFile" -> model.addFile()
            "newFile" -> model.newFile()
            "migrate" -> model.migrate()
            "importCsv" -> model.importCsv()
            "exportCsv" -> model.exportCsv()
            "addRepository" -> model.addRepository()
            "chooseFile" -> model.fileChosen(DOCUMENT, "Personal")
            "createFile" -> {
                model.chooseLocation("Personal")
                env.finishAll()
                model.documentCreated(DOCUMENT, "Personal.age")
            }
            "submitRepository" -> model.submitRepository("New", "git@example.org:me/new.git", "main", "new.age")
            "editRepository" -> model.editRepository()
            "cancelRepository" -> model.cancelRepository()
            "unlock" -> model.unlock()
            "create" -> model.create(env.setup)
            "signIn", "signInUnjoined" -> {
                if (action == "signInUnjoined") {
                    leave(fake)
                    env.setup = env.setup.copy(org = "", genesis = "")
                } else if (fake.organization == null) {
                    fake.organization = ORGANIZATION
                    fake.enrollment = Enrollment(pending = false, active = true)
                }
                model.signIn()
                env.finishAll()
                fake.signedIn = true
                model.finishSignIn("${MainActivity.REDIRECT}?code=c&state=s")
            }
            "openChoice" -> model.openChoice()
            "openFounding" -> model.openFounding()
            "openRequest" -> model.openFoundingRequest()
            "openJoin" -> model.openJoin()
            "found" -> model.found("Acme")
            "joinByHand" -> {
                model.editJoin(JoinDraft(ORGANIZATION, GENESIS))
                model.joinOrganization()
            }
            "startOver" -> model.forgetServer()
            "reset" -> model.reset()
            "lock" -> model.lock()
            "openServer" -> model.openStore(view(SERVER))
            "openFile" -> model.openStore(view(fileId))
            "openRepo" -> model.openStore(view(REPOSITORY))
            "openPhone" -> model.openPhone()
            "openOrg" -> model.openOrganization()
            "refreshOrg" -> model.refreshOrganization()
            "openSettings" -> model.openSettings()
            "editSettings" -> {
                val shown = model.ui.route as Route.OrganizationSettings
                model.editSettings(SettingsDraft(autoJoin = !requireNotNull(shown.org).settings.autoJoin))
            }
            "reviewSettings" -> model.reviewSettings()
            "settingsRecorded" -> model.confirmSettings()
            "settingsRefused" -> {
                fake.administerError = MobileException.Refused("refused")
                model.confirmSettings()
                env.finishAll()
                fake.administerError = null
            }
            "openTeam" -> model.openTeam(fake.adminView.teams.first().team)
            "changeMember" -> {
                val bob = fake.adminView.members.first { it.user == "user-bob" }
                change(OrgChange.SetRole(bob.user, if (bob.role == OrgRole.MEMBER) RoleChoice.APPROVER else RoleChoice.MEMBER))
            }
            "changeTeam" -> {
                val team = (model.ui.route as Route.OrgTeam).team
                change(OrgChange.SetTeamMember(team.team, "user-bob", member = "user-bob" !in team.memberIds))
            }
            "openAdmin" -> model.openAdmin(AdminSection.INVITATIONS)
            "askAdmin" -> {
                // The open invitation an admin most wants to revoke is the one whose token was lost.
                val lost = (model.ui.route as Route.Invitations).lost?.id
                model.askAdmin(AdminAction.RevokeInvitation(lost ?: "invitation-1"))
            }
            "confirmAdmin" -> model.confirmAdmin()
            "dismissAdmin" -> model.dismissAdmin()
            "reveal" -> model.askAdmin(AdminAction.CreateInvitation)
            "kept" -> model.kept()
            "dismissLost" -> model.dismissLost()
            "roleLost", "roleGiven" -> {
                val role = if (action == "roleGiven") OrgRole.ADMIN else OrgRole.MEMBER
                fake.adminView = fake.adminView.copy(members = fake.adminView.members.map { if (it.user == "user-alice") it.copy(role = role) else it })
                if (model.ui.route is Route.Organization) {
                    model.refreshOrganization()
                } else {
                    // The server refuses the next list, which has the app look at the role again.
                    fake.adminError = MobileException.Refused("admins only")
                    model.refreshAdmin()
                    env.finishAll()
                    fake.adminError = null
                }
            }
            "deleteTeam" -> change(OrgChange.DeleteTeam((model.ui.route as Route.OrgTeam).team.team))
            "openPending" -> model.openPending(env.createPending.first().device)
            "startScan" -> {
                // The core reads only links whose organization is an identifier of the server.
                fake.organization = ORGANIZATION
                model.startScan()
            }
            "stopScan" -> model.stopScan()
            "scanOther" -> assertTrue("$trace: the camera goes on", model.scanned(approvalLink(ORGANIZATION, "0f".repeat(16), FAKE_FINGERPRINT)))
            "approve", "approvalRefused" -> {
                val shown = model.ui.route as Route.ApproveDevice
                if (action == "approvalRefused") fake.administerError = MobileException.Admin(AdminRefusal.FingerprintMismatch)
                if (shown.step == ApprovalStep.Scanning) {
                    assertTrue("$trace: the camera goes on", model.scanned(approvalLink(ORGANIZATION, shown.device, FAKE_FINGERPRINT)))
                } else {
                    model.typeApproval(FAKE_CODE)
                    model.approveTyped()
                }
                env.finishAll()
                fake.administerError = null
            }
            "refuse" -> model.refuse(env.createPending.first().device)
            "openSync" -> if (model.ui.route is Route.Entries) model.openSync() else model.openSync(REPOSITORY)
            "removeFile" -> model.removeFile(row(fileId))
            "removeRepo" -> model.removeFile(row(REPOSITORY))
            "openEntry" -> model.openEntry(shownStore.secrets.first())
            "addSecret" -> model.addSecret()
            "openRecipients" -> model.openRecipients()
            "addRecipient" -> model.addRecipient()
            "saveRecipient" -> model.saveRecipient("r$index", "age1r$index")
            "saveSecret" -> {
                val form = model.ui.route as Route.EditSecret
                model.saveSecret(if (form.new) "s$index" else form.name, "v$index")
            }
            "saveConflicting" -> {
                // Another device changed the document so that the merge conflicts.
                val form = model.ui.route as Route.EditSecret
                env.documents[DOCUMENT] = env.documents.getValue(DOCUMENT) + "!other$index=age1other$index;"
                env.core.conflicting += FileConflict("secret", form.name)
                model.saveSecret(form.name, "v$index")
                env.finishAll()
                env.core.conflicting.clear()
            }
            "saveConcurrent" -> {
                // Another device changed the secret, or created the new one's name, since the form opened.
                val form = model.ui.route as Route.EditSecret
                val name = if (form.new) "s$index" else form.name
                fake.writeErrors += MobileException.Write(WriteRefusal.ConcurrentChange(name))
                fake.beforeRefusal = { if (!form.new) fake.secrets[name] = "theirs$index" }
                model.saveSecret(name, "v$index")
                env.finishAll()
                fake.beforeRefusal = {}
            }
            "saveRekeyed", "saveRefused" -> {
                val form = model.ui.route as Route.EditSecret
                val refusal = if (action == "saveRekeyed") WriteRefusal.Rekeyed else WriteRefusal.ReadOnly
                fake.writeErrors += MobileException.Write(refusal)
                model.saveSecret(if (form.new) "s$index" else form.name, "v$index")
            }
            "resolve" -> model.retrySave(shownStore)
            "discard" -> model.discardEdits(shownStore)
            "editSecret" -> model.editSecret(shownStore, (model.ui.route as Route.Entry).name)
            "renameSecret" -> model.renameSecret(shownStore, (model.ui.route as Route.Entry).name, "n$index")
            "removeSecret" -> model.removeSecret(shownStore, (model.ui.route as Route.Entry).name)
            "openCopy" -> model.openTransfer(TransferMode.COPY)
            "openMove" -> model.openTransfer(TransferMode.MOVE)
            "transferToServer" -> transferTo(SERVER, index)
            "transferToFile" -> transferTo(fileId, index)
            "transferToRepo" -> transferTo(REPOSITORY, index)
            "sessionEnds" -> {
                fake.signedIn = false
                model.render()
            }
            "grantRevoked", "grantGiven" -> {
                env.createWritable = action == "grantGiven"
                fake.writable = env.createWritable
                model.render()
            }
            "forbidCopy", "permitCopy" -> {
                env.managed = env.managed.copy(allowCopy = action == "permitCopy")
                model.render()
            }
            else -> error("$trace: unknown action $action")
        }
    }

    /** Takes the store `id` as the target, checks and confirms; the name is new there, so nothing is replaced. */
    private fun transferTo(id: String, index: Int) {
        model.chooseTarget(id, "t$index")
        model.checkTransfer("t$index")
        env.finishAll()
        model.runTransfer(replace = false)
    }

    /** Confirms `change` as the dialog does; what became of it is the next screen's matter. */
    private fun change(change: OrgChange) {
        model.changeOrg(requireNotNull(model.review(change)) { "$trace: $change cannot be made" })
        env.finishAll()
        assertTrue("$trace: ${env.orgReport}", env.orgReport?.result is ChangeResult.Recorded)
    }

    private fun compare(index: Int) {
        val state = states.getJSONObject(index)
        val s = state.getJSONObject("s")
        val step = "$trace, state $index after ${state.getString("lastAction")}"
        val route = state.getString("route")
        assertEquals(step, route, routeName(model.ui.route))
        assertEquals("$step: back arrow", route in NAVIGABLE, model.ui.navigable)
        assertEquals("$step: imports", counter(s, "imports"), env.importsStarted)
        assertEquals("$step: exports", counter(s, "exports"), env.exportsStarted)
        // Traces written before the model had teams hold no field, as if none was open.
        assertEquals("$step: team", s.optBoolean("teamOpen", false), model.ui.route is Route.OrgTeam)
        // Traces written before the model had the administration hold no field, as if it was closed.
        assertEquals("$step: administration", s.optString("admin", ""), administration(env.adminDesk.phase))
        val store = s.getString("store")
        if (route == "OrganizationSettings") {
            val draft = (model.ui.route as Route.OrganizationSettings).draft
            assertEquals("$step: settings changed", s.optString("settingsStep") == "draft", draft != SettingsDraft())
        }
        if (route in STORE_ROUTES) {
            val shown = shownStore
            assertEquals("$step: store", store, kind(shown.id))
            assertEquals("$step: secrets", number(map(s.get("secrets")).getValue(store)), shown.secrets.size)
        }
        if (route == "ApproveDevice") {
            val approval = (model.ui.route as Route.ApproveDevice).step
            assertEquals("$step: camera", s.getString("approval") == "scanning", approval == ApprovalStep.Scanning)
        }
        if (route == "Stores") {
            val open = (model.ui.route as Route.Stores).stores.mapNotNull { it.view?.id }.map(::kind).toSet()
            assertEquals("$step: open stores", opened(s), open)
            val organization = s.getString("device") == "joined" && "server" in opened(s)
            assertEquals("$step: organization", organization, (model.ui.route as Route.Stores).organization)
            val pending = if (organization) counter(s, "pendingDevices") else 0
            assertEquals("$step: pending devices", pending, (model.ui.route as Route.Stores).pending.size)
        }
    }

    private fun kind(id: String) = when (id) {
        SERVER -> "server"
        REPOSITORY -> "repo"
        else -> "file"
    }

    /** The stores the model's state has open, as `opened` in routes.qnt says. */
    private fun opened(s: JSONObject): Set<String> {
        val device = s.getString("device") == "joined" && s.getBoolean("deviceOpen")
        val files = s.getBoolean("filesOpen")
        if (!s.getBoolean("period") || !(device || files)) return emptySet()
        return (if (device) setOf("server") else emptySet()) + (if (files) set(s.get("files")) else emptySet())
    }

    companion object {
        val NAVIGABLE = setOf(
            "Entries", "Entry", "EditSecret", "Conflicts", "AddFile", "CreateFile", "Recipients",
            "AddRecipient", "ThisPhone", "Organization", "OrgTeam", "OrganizationSettings", "SettingsReview",
            "Admin", "Revealed", "AddRepositoryForm", "AddRepositoryKey", "Sync", "SetupCancellable", "Transfer", "ApproveDevice",
            "ChoiceCancellable", "FoundOrganization", "RequestFounding", "JoinOrganization",
        )

        /** Takes the organization from `device`, whose account may create one and may ask for more. */
        fun leave(device: FakeDevice) {
            device.organization = null
            device.enrollment = null
            device.unlocked = false
            device.founding = Founding(mayFound = true, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true)
        }

        val STORE_ROUTES = setOf("Entries", "Entry", "EditSecret", "Conflicts", "Recipients", "AddRecipient", "Transfer")

        /** A phase as the model names it. */
        fun administration(phase: AdminPhase): String = when (phase) {
            AdminPhase.Closed -> ""
            is AdminPhase.Listing -> if (phase.lost == null) "list" else "lost"
            is AdminPhase.Confirming -> if (phase.lost == null) "confirm" else "lostConfirm"
            is AdminPhase.Sending -> "sending"
            is AdminPhase.Revealed -> "revealed"
        }

        fun routeName(route: Route): String = when (route) {
            is Route.Invitations -> "Admin"
            is Route.Choice -> if (route.cancellable) "ChoiceCancellable" else "Choice"
            is Route.Setup -> if (route.cancellable) "SetupCancellable" else "Setup"
            is Route.AddRepository -> if (route.step == RepositoryStep.FORM) "AddRepositoryForm" else "AddRepositoryKey"
            else -> route::class.simpleName.orEmpty()
        }

        /** An ITF set of strings. */
        fun set(value: Any): Set<String> {
            val items = (value as JSONObject).getJSONArray("#set")
            return (0 until items.length()).map(items::getString).toSet()
        }

        /** An ITF map, keyed by strings. */
        fun map(value: Any): Map<String, Any> {
            val pairs = (value as JSONObject).getJSONArray("#map")
            return (0 until pairs.length()).associate { pairs.getJSONArray(it).let { pair -> pair.getString(0) to pair.get(1) } }
        }

        /** An ITF integer. */
        fun number(value: Any): Int = (value as JSONObject).getString("#bigint").toInt()

        /** The counter `key` of a state; traces written before the model counted it hold none, which counts as 0. */
        fun counter(s: JSONObject, key: String): Int = if (s.has(key)) number(s.get(key)) else 0
    }
}
