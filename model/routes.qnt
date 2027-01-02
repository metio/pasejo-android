// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

/**
 * The screen routing of MainModel: the screen render() draws for the
 * model's flags and the app's state, what back() and the actions each
 * screen offers change, and what every reachable state keeps.
 *
 * Requests run to completion inside their action, as the replay finishes
 * every queued request before it compares, so Busy and Failed never show.
 * Stores are "server" (the server device's), "file" (a store file) and
 * "repo" (a store in a git repository); "" is none. A store file is edited
 * and saved; the server's store takes each change as a commit, and offers
 * none while the core's view of it says it takes no writes, which follows
 * the writer grant in the verified log. RouteModelReplayTest
 * replays the traces against MainModel and its fakes.
 */
module routes {
  type S = {
    // MainModel's own flags
    adding: bool,
    creating: bool,
    // the store file being created is for an import from Google Password Manager
    migrating: bool,
    repositoryOpen: bool,
    repositoryEditing: bool,
    connecting: bool,
    syncStore: bool,
    phoneOpen: bool,
    // the organization screen, which needs the server's stores open
    orgOpen: bool,
    // the organization's settings on top of its screen, and what an admin
    // does there: "" with nothing changed, "draft" or "review"
    settingsOpen: bool,
    settingsStep: str,
    // a team of the organization, on top of its screen; it leaves with a lock
    teamOpen: bool,
    // the approval of a pending device of the person, which leaves with a
    // lock: "" without one, "typing" or "scanning"
    approval: str,
    // the administration: "" while closed, "list" for a section, "lost" for
    // one that says a secret was dropped, "confirm" and "lostConfirm" for the
    // question on top of either, and
    // "revealed" for a secret shown once; it belongs to the app, not to a screen
    admin: str,
    // the log gives the person the admin role
    isAdmin: bool,
    store: str,
    entry: bool,
    recipientsOpen: bool,
    conflicts: bool,
    recipientDraft: bool,
    // "" without a draft, "new" for a new secret, "edit" for a stored one
    draft: str,
    // the app: "none", "signedOut", "unjoined" without an organization, or "joined"
    device: str,
    // how far the person got in giving the device an organization:
    // "" while the store files are in front, "choose", "found", "request" or "join"
    membership: str,
    files: Set[str],
    period: bool,
    deviceOpen: bool,
    filesOpen: bool,
    managedServer: bool,
    allowCopy: bool,
    pending: bool,
    // how many secrets each store holds
    secrets: str -> int,
    // the core's view of the server's store says it takes no writes: the
    // verified log gives the person no writer grant (StoreView.writable)
    serverReadOnly: bool,
    // how often the import and the export of Google's CSV were opened
    imports: int,
    exports: int,
    // "" without a transfer of the open entry, "copy" or "move"
    transfer: str,
    // the store file holds an edit that conflicted and was not saved
    fileEdited: bool,
    // how many teams the organization has
    teams: int,
    // how many other devices of the person wait for approval
    pendingDevices: int,
  }

  type Rendered = { s: S, route: str }

  pure val STORES = Set("server", "file", "repo")
  pure val MAX_SECRETS = 3

  pure val NAVIGABLE = Set(
    "Entries", "Entry", "EditSecret", "Conflicts", "AddFile", "CreateFile", "Recipients",
    "AddRecipient", "ThisPhone", "Organization", "OrgTeam", "OrganizationSettings", "SettingsReview",
    "Admin", "Revealed", "AddRepositoryForm", "AddRepositoryKey", "Sync", "SetupCancellable", "Transfer", "ApproveDevice",
    "ChoiceCancellable", "FoundOrganization", "RequestFounding", "JoinOrganization",
  )

  /** The screens that give a device its organization. */
  pure val MEMBERSHIP_ROUTES = Set("Choice", "ChoiceCancellable", "FoundOrganization", "RequestFounding", "JoinOrganization")

  /** Whether the screen shows a back arrow, as MainUi.navigable says. */
  pure def navigable(route: str): bool = NAVIGABLE.contains(route)

  /** The screens that belong to one store. */
  pure val STORE_ROUTES = Set("Entries", "Entry", "EditSecret", "Conflicts", "Recipients", "AddRecipient", "Transfer")

  /** env.unlocked(): the unlock period runs and the device's stores or the files are open. */
  pure def unlocked(s: S): bool = s.period and ((s.device == "joined" and s.deviceOpen) or s.filesOpen)

  /** The stores vault.stores() lists. */
  pure def opened(s: S): Set[str] =
    if (not(unlocked(s))) Set()
    else {
      val server = if (s.device == "joined" and s.deviceOpen) Set("server") else Set()
      val files = if (s.filesOpen) s.files else Set()
      server.union(files)
    }

  pure def editor(store: str): bool = store == "file" or store == "repo"

  /** Whether the store's secrets may be added, changed, renamed and removed: Edits.writable. */
  pure def writable(s: S, store: str): bool = editor(store) or (store == "server" and not(s.serverReadOnly))

  /** The stores EntryTransfer.targets lists for an entry of the open store, one with unsaved edits included. */
  pure def targets(s: S): Set[str] = opened(s).filter(store => store != s.store and writable(s, store))

  pure def forgetEdits(s: S): S =
    s.with("draft", "").with("recipientDraft", false).with("conflicts", false).with("settingsStep", "").with("transfer", "")

  /** closeOrganization(): the organization screen leaves with its settings and its team. */
  pure def closeOrganization(s: S): S = s.with("orgOpen", false).with("settingsOpen", false).with("settingsStep", "").with("teamOpen", false)

  /** Whether the administration asks before an action. */
  pure def asking(admin: str): bool = admin == "confirm" or admin == "lostConfirm"

  /** The section below a question; any other phase is its own. */
  pure def unasked(admin: str): str = if (admin == "confirm") "list" else if (admin == "lostConfirm") "lost" else admin

  /** The administration without its secret or its question, which a lock takes. */
  pure def adminLocked(s: S): S =
    s.with("admin", if (s.admin == "revealed") "lost" else unasked(s.admin))

  /** The administration once the server cannot answer: only the word that a secret was dropped stays. */
  pure def adminUnavailable(s: S): S = {
    val locked = adminLocked(s)
    if (locked.admin == "list") locked.with("admin", "") else locked
  }

  pure def lockAll(s0: S): S = {
    val s = adminLocked(s0)
    s.with("period", false).with("deviceOpen", false).with("filesOpen", false).with("teamOpen", false).with("approval", "")
  }

  /** deviceArrived(): a device that came into the app locks the open files, so one unlock opens both. */
  pure def arrived(s: S): S = if (s.device != "none" and unlocked(s)) lockAll(s) else s

  // ---------------------------------------------------------------- render

  pure def repositoryRoute(s: S): str =
    if (not(s.pending) or s.repositoryEditing) "AddRepositoryForm" else "AddRepositoryKey"

  pure def openRoute(s0: S): Rendered =
    if (s0.syncStore and s0.files.contains("repo")) { s: s0, route: "Sync" }
    else {
      // syncRoute forgets a Sync section whose store is no longer listed, and
      // orgRoute and approvalRoute close their screens once the server cannot answer for them
      val s1 = s0.with("syncStore", false)
      val serves = s1.device == "joined" and opened(s1).contains("server")
      val s =
        if (s1.phoneOpen) s1
        else if (not(serves)) closeOrganization(adminUnavailable(s1)).with("approval", "")
        // the administration brings the organization back below it, and leaves with the role, but for a secret shown
        else if (s1.admin == "") s1
        else if (s1.isAdmin or s1.admin == "revealed") s1.with("orgOpen", true)
        else s1.with("orgOpen", true).with("admin", "")
      if (s.phoneOpen) { s: s, route: "ThisPhone" }
      else if (s.orgOpen and s.device == "joined" and opened(s).contains("server")) {
        s: s,
        route: if (s.admin == "revealed") "Revealed" else if (s.admin != "") "Admin" else if (s.teamOpen) "OrgTeam" else if (not(s.settingsOpen)) "Organization" else if (s.settingsStep == "review") "SettingsReview" else "OrganizationSettings",
      }
      else if (s.approval != "") { s: s, route: "ApproveDevice" }
      else if (s.store == "") { s: s, route: "Stores" }
      else if (not(opened(s).contains(s.store))) {
        s: forgetEdits(s.with("store", "").with("entry", false).with("recipientsOpen", false)),
        route: "Stores",
      }
      else if (s.conflicts) { s: s, route: "Conflicts" }
      else if (s.recipientDraft) { s: s, route: "AddRecipient" }
      else {
        // a stored secret's draft leaves as soon as copying is forbidden
        val s2 = if (s.draft == "edit" and not(s.allowCopy)) s.with("draft", "") else s
        if (s2.draft != "") { s: s2, route: "EditSecret" }
        else if (s2.recipientsOpen and editor(s2.store)) { s: s2, route: "Recipients" }
        // a transfer closes with its last target, and a move once its source takes no writes
        else if (s2.transfer != "" and targets(s2) != Set() and (s2.transfer == "copy" or writable(s2, s2.store))) { s: s2, route: "Transfer" }
        else if (s2.entry) { s: s2.with("transfer", ""), route: "Entry" }
        else { s: s2, route: "Entries" }
      }
    }

  pure def withoutDevice(s: S): Rendered =
    if (s.connecting or (s.files == Set() and s.managedServer)) {
      s: s,
      route: if (s.connecting) "SetupCancellable" else "Setup",
    }
    else if (s.files == Set()) { s: s, route: "Welcome" }
    else if (not(unlocked(s))) { s: forgetEdits(s), route: "FilesLocked" }
    else openRoute(s)

  pure def signedOut(s: S): Rendered =
    // a typed secret of the server's store leaves with the session
    if (s.files == Set()) { s: forgetEdits(s), route: "SignIn" }
    else if (not(unlocked(s))) { s: forgetEdits(s), route: "FilesLocked" }
    else openRoute(s)

  /** A signed-in device without an organization, whose set-up and managed configuration name none. */
  pure def unjoined(s0: S): Rendered = {
    // without store files to show, the choice is all there is
    val s = if (s0.membership == "" and s0.files == Set()) s0.with("membership", "choose") else s0
    if (s.membership != "") {
      s: if (unlocked(s)) s else forgetEdits(s),
      route: if (s.membership == "found") "FoundOrganization"
        else if (s.membership == "request") "RequestFounding"
        else if (s.membership == "join") "JoinOrganization"
        else if (s.files == Set()) "Choice" else "ChoiceCancellable",
    }
    else if (not(unlocked(s))) { s: forgetEdits(s), route: "FilesLocked" }
    else openRoute(s)
  }

  /** MainModel.render(). */
  pure def render(s0: S): Rendered = {
    // The locked Sync section is looked up before anything else, so it
    // forgets a store that is no longer listed whatever shows.
    val s1 = if (s0.syncStore and not(unlocked(s0)) and not(s0.files.contains("repo"))) s0.with("syncStore", false) else s0
    // The organization leaves memory with the stores, and the team with it.
    val s2 = if (unlocked(s1)) s1 else s1.with("teamOpen", false).with("approval", "")
    val s = if (s2.device == "joined") s2.with("membership", "") else adminUnavailable(s2)
    if (s.adding) { s: s, route: "AddFile" }
    else if (s.creating) { s: s, route: "CreateFile" }
    else if (s.repositoryOpen) { s: s, route: repositoryRoute(s) }
    else if (s.syncStore and not(unlocked(s))) { s: s, route: "Sync" }
    else if (s.device == "none") withoutDevice(s)
    else if (s.device == "signedOut") signedOut(s)
    else if (s.device == "unjoined") unjoined(s)
    else if (not(unlocked(s))) { s: forgetEdits(s), route: "Locked" }
    else openRoute(s)
  }

  // ---------------------------------------------------------------- actions

  /** MainModel.back(), before its render. */
  pure def back(s: S): S =
    if (s.adding) s.with("adding", false)
    else if (s.creating) s.with("creating", false).with("migrating", false)
    else if (s.repositoryOpen and s.repositoryEditing and s.pending) s.with("repositoryEditing", false)
    else if (s.repositoryOpen) s.with("repositoryOpen", false).with("repositoryEditing", false)
    else if (s.connecting) s.with("connecting", false)
    // a locked Sync section shows above the choice
    else if (s.device == "unjoined" and s.membership != "" and not(s.syncStore and not(unlocked(s))))
      s.with("membership", if (s.membership == "choose") "" else "choose")
    else if (s.syncStore) s.with("syncStore", false)
    else if (s.phoneOpen) s.with("phoneOpen", false)
    // a secret shown once leaves only by the word that it is kept
    else if (s.orgOpen and s.admin != "")
      s.with("admin", if (s.admin == "revealed") "revealed" else if (asking(s.admin)) unasked(s.admin) else "")
    else if (s.teamOpen) s.with("teamOpen", false)
    else if (s.settingsStep == "review") s.with("settingsStep", "draft")
    else if (s.settingsOpen) s.with("settingsOpen", false).with("settingsStep", "")
    else if (s.orgOpen) closeOrganization(s)
    else if (s.approval != "") s.with("approval", "")
    else if (s.conflicts) s.with("conflicts", false)
    else if (s.transfer != "") s.with("transfer", "")
    else if (s.recipientDraft) s.with("recipientDraft", false)
    else if (s.draft != "") s.with("draft", "")
    else if (s.recipientsOpen) s.with("recipientsOpen", false)
    else if (s.entry) s.with("entry", false)
    else s.with("store", "")

  /**
   * Platform.addStoreFile and createStoreFile: the file is listed and
   * open; while the stores were closed the same authentication opens
   * every store, and the unlock period starts.
   */
  pure def joining(s: S, file: str): S = {
    val wasOpen = unlocked(s)
    val listed = s.with("files", s.files.union(Set(file))).with("filesOpen", true).with("period", true)
    if (wasOpen) listed else listed.with("deviceOpen", s.device == "joined" or s.deviceOpen)
  }

  pure def openStore(s: S, store: str): S = s.with("store", store).with("recipientsOpen", false)

  pure def removed(s: S, file: str): S = {
    val files = s.files.exclude(Set(file))
    s.with("files", files).with("filesOpen", s.filesOpen and files != Set())
      .with("fileEdited", s.fileEdited and file != "file")
  }

  pure def count(s: S): int = s.secrets.get(s.store)

  pure def counted(s: S, delta: int): S = s.with("secrets", s.secrets.set(s.store, count(s) + delta))

  /** A save of the open store writes its earlier edits too. */
  pure def written(s: S): S = if (s.store == "file") s.with("fileEdited", false) else s

  /** The entry arrives in `target`; a move takes it from its store and leaves that store's list in front. */
  pure def transferred(s: S, target: str): S = {
    val arrived = s.with("secrets", s.secrets.set(target, s.secrets.get(target) + 1)).with("transfer", "")
    if (s.transfer == "move") counted(arrived, -1).with("entry", false) else arrived
  }

  /** The actions on the organization's screens, and the one that opens them. */
  pure val ORGANIZATION_ACTIONS = Set(
    "openOrg", "refreshOrg", "openSettings", "editSettings", "reviewSettings", "settingsRecorded",
    "settingsRefused", "openTeam", "changeMember", "changeTeam", "deleteTeam",
    "openAdmin", "askAdmin", "confirmAdmin", "dismissAdmin", "reveal", "kept", "dismissLost",
  )

  /** act() for ORGANIZATION_ACTIONS; quint cannot evaluate one chain over every action, since it nests too deep. */
  pure def organizationAct(a: str, s: S): S =
    if (a == "openOrg") closeOrganization(s).with("orgOpen", true)
    // reads the organization again, which changes no route
    else if (a == "refreshOrg") s
    else if (a == "openSettings") s.with("settingsOpen", true).with("settingsStep", "")
    else if (a == "editSettings") s.with("settingsStep", "draft")
    else if (a == "reviewSettings") s.with("settingsStep", "review")
    else if (a == "settingsRecorded") s.with("settingsStep", "")
    // the server or the log refused the change: what the admin chose stays
    else if (a == "settingsRefused") s.with("settingsStep", "draft")
    else if (a == "openTeam") s.with("teamOpen", true)
    // a role or a membership changes, which leaves the screen in front
    else if (a == "changeMember" or a == "changeTeam") s
    else if (a == "openAdmin" or a == "dismissLost" or a == "kept") s.with("admin", "list")
    else if (a == "askAdmin") s.with("admin", if (s.admin == "lost") "lostConfirm" else "confirm")
    // the revoke settles what was lost
    else if (a == "confirmAdmin") s.with("admin", "list")
    else if (a == "dismissAdmin") s.with("admin", unasked(s.admin))
    else if (a == "reveal") s.with("admin", "revealed")
    // deleteTeam
    else s.with("teamOpen", false).with("teams", s.teams - 1)

  /** The actions on the person's pending devices, from the stores screen and from the approval. */
  pure val APPROVAL_ACTIONS = Set("openPending", "startScan", "stopScan", "scanOther", "approvalRefused", "approve", "refuse")

  /** act() for APPROVAL_ACTIONS. */
  pure def approvalAct(a: str, s: S): S =
    if (a == "openPending") s.with("approval", "typing")
    else if (a == "startScan") s.with("approval", "scanning")
    // a code of another device, or one that does not match the keys, approves nothing and says so
    else if (Set("stopScan", "scanOther", "approvalRefused").contains(a)) s.with("approval", "typing")
    // approve and refuse: the device waits no longer
    else s.with("approval", "").with("pendingDevices", s.pendingDevices - 1)

  /** The actions of a signed-in device without an organization, and the sign-in that leads there. */
  pure val MEMBERSHIP_ACTIONS = Set(
    "signInUnjoined", "openChoice", "openFounding", "openRequest", "openJoin", "found", "joinByHand", "startOver",
  )

  /** act() for MEMBERSHIP_ACTIONS. */
  pure def membershipAct(a: str, s: S): S =
    // what the person typed into the join form outlives a session that ended
    if (a == "signInUnjoined")
      arrived(s.with("device", "unjoined").with("deviceOpen", false).with("membership", if (s.membership == "join") "join" else "choose"))
    else if (a == "openChoice") s.with("membership", "choose")
    else if (a == "openFounding") s.with("membership", "found")
    else if (a == "openRequest") s.with("membership", "request")
    else if (a == "openJoin") s.with("membership", "join")
    // forgetServer() locks the stores and keeps the files
    else if (a == "startOver") lockAll(s).with("device", "none").with("membership", "").with("connecting", false)
    // found and joinByHand: the device has its organization, whose stores the next unlock opens
    else arrived(s.with("device", "joined").with("membership", ""))

  /** What `a` changes before its render. */
  pure def act(a: str, s: S): S =
    if (a == "back") back(s)
    else if (a == "connect") s.with("connecting", true)
    else if (a == "addFile") s.with("adding", true)
    else if (a == "newFile") s.with("creating", true).with("migrating", false)
    else if (a == "migrate") s.with("creating", true).with("migrating", true)
    else if (a == "importCsv") s.with("imports", s.imports + 1)
    else if (a == "exportCsv") s.with("exports", s.exports + 1)
    else if (a == "addRepository") s.with("repositoryOpen", true).with("repositoryEditing", false)
    else if (a == "chooseFile") {
      // a document listed already is shown as its store
      if (s.files.contains("file"))
        forgetEdits(s.with("adding", false)
          .with("store", if (opened(s).contains("file")) "file" else "")
          .with("entry", false)
          .with("recipientsOpen", false))
      else joining(s, "file").with("adding", false)
    }
    else if (a == "createFile")
      forgetEdits(joining(s, "file")
        .with("creating", false)
        .with("migrating", false)
        .with("imports", if (s.migrating) s.imports + 1 else s.imports)
        .with("store", "file")
        .with("entry", false)
        .with("recipientsOpen", false)
        .with("secrets", s.secrets.set("file", 0)))
    else if (a == "submitRepository") s.with("pending", true).with("repositoryEditing", false)
    else if (a == "editRepository") s.with("repositoryEditing", true)
    else if (a == "cancelRepository") s.with("pending", false).with("repositoryOpen", false).with("repositoryEditing", false)
    else if (a == "unlock")
      s.with("period", true).with("deviceOpen", s.device == "joined").with("filesOpen", s.files != Set())
    else if (a == "create") arrived(s.with("device", "joined").with("deviceOpen", true).with("connecting", false).with("membership", ""))
    else if (a == "signIn") arrived(s.with("device", "joined"))
    else if (a == "reset")
      // reset() keeps the draft, the recipient draft and the conflicts;
      // the locked screen it is offered on forgot them already
      s.with("adding", false).with("creating", false).with("migrating", false).with("repositoryOpen", false).with("repositoryEditing", false)
        .with("connecting", false).with("syncStore", false).with("phoneOpen", false).with("orgOpen", false).with("settingsOpen", false).with("settingsStep", "").with("teamOpen", false).with("approval", "")
        .with("admin", "").with("isAdmin", true).with("store", "")
        .with("entry", false).with("recipientsOpen", false)
        .with("device", "none").with("membership", "").with("files", Set()).with("filesOpen", false).with("deviceOpen", false)
        .with("pending", false)
    else if (a == "lock") lockAll(s)
    else if (a == "openServer") openStore(s, "server")
    else if (a == "openFile") openStore(s, "file")
    else if (a == "openRepo") openStore(s, "repo")
    else if (a == "openPhone") s.with("phoneOpen", true)
    else if (ORGANIZATION_ACTIONS.contains(a)) organizationAct(a, s)
    else if (APPROVAL_ACTIONS.contains(a)) approvalAct(a, s)
    else if (MEMBERSHIP_ACTIONS.contains(a)) membershipAct(a, s)
    else if (a == "openSync") s.with("syncStore", true)
    else if (a == "removeFile") removed(s, "file")
    else if (a == "removeRepo") removed(s, "repo")
    else if (a == "openEntry") s.with("entry", true)
    else if (a == "addSecret") s.with("draft", "new")
    else if (a == "openRecipients") s.with("recipientsOpen", true)
    else if (a == "addRecipient") s.with("recipientDraft", true)
    else if (a == "saveRecipient") written(s).with("recipientDraft", false)
    else if (a == "saveSecret") {
      val saved = if (s.draft == "new") counted(s, 1) else s
      written(saved).with("draft", "").with("entry", true)
    }
    else if (a == "saveConflicting") s.with("conflicts", true).with("fileEdited", true)
    // another device changed the entry: the form shows it again, nothing is written
    else if (a == "saveConcurrent") s
    // the store's keys rotated: the device opens again and the form stays
    else if (a == "saveRekeyed") s
    // the server refused the write although the verified log shows a grant: the form stays and says why
    else if (a == "saveRefused") s
    else if (a == "resolve") written(s).with("conflicts", false)
    else if (a == "discard") forgetEdits(written(s))
    else if (a == "editSecret") (if (s.allowCopy) s.with("draft", "edit") else s)
    else if (a == "renameSecret") written(s)
    else if (a == "removeSecret") counted(written(s), -1).with("entry", false)
    else if (a == "openCopy") s.with("transfer", "copy")
    else if (a == "openMove") s.with("transfer", "move")
    else if (a == "transferToServer") transferred(s, "server")
    else if (a == "transferToFile") transferred(s, "file")
    else if (a == "transferToRepo") transferred(s, "repo")
    // the environment
    else if (a == "sessionEnds") s.with("device", "signedOut").with("deviceOpen", s.deviceOpen and not(s.period))
    else if (a == "forbidCopy") s.with("allowCopy", false)
    else if (a == "permitCopy") s.with("allowCopy", true)
    // a fetched log takes the writer grant away, which closes a form of the server's store, or gives it back
    else if (a == "grantRevoked") s.with("serverReadOnly", true).with("draft", if (s.store == "server") "" else s.draft)
    else if (a == "grantGiven") s.with("serverReadOnly", false)
    // another admin takes the role away, which the organization says when it is read again, or gives it back
    else if (a == "roleLost") s.with("isAdmin", false)
    else if (a == "roleGiven") s.with("isAdmin", true)
    else s

  pure def when(condition: bool, actions: Set[str]): Set[str] = if (condition) actions else Set()

  /** The actions the screen `route` offers, as MainActivity wires them, besides back. */
  pure def screenActions(route: str, s: S): Set[str] =
    if (route == "Welcome") Set("connect", "addFile", "newFile", "addRepository", "migrate")
    else if (route == "AddFile") Set("chooseFile")
    else if (route == "CreateFile") when(not(s.files.contains("file")), Set("createFile"))
    else if (route == "AddRepositoryForm") Set("submitRepository").union(when(s.pending, Set("cancelRepository")))
    else if (route == "AddRepositoryKey") Set("editRepository", "cancelRepository")
    else if (route == "FilesLocked") Set("unlock")
      .union(when(s.device == "signedOut", Set("signIn", "signInUnjoined"))).union(when(s.device == "unjoined", Set("openChoice")))
    else if (route == "Choice") Set("openFounding", "openRequest", "openJoin", "startOver")
    else if (route == "ChoiceCancellable") Set("openFounding", "openRequest", "openJoin")
    else if (route == "FoundOrganization") Set("found")
    else if (route == "JoinOrganization") Set("joinByHand")
    else if (route == "Setup" or route == "SetupCancellable") Set("create")
    else if (route == "SignIn") Set("signIn", "signInUnjoined", "reset")
    else if (route == "Locked") Set("unlock", "reset")
    else if (route == "Stores") {
      val open = opened(s)
      Set("lock", "addFile", "newFile", "openPhone", "addRepository", "importCsv", "exportCsv")
        .union(when(open.contains("server"), Set("openServer")))
        .union(when(s.device == "joined" and open.contains("server"), Set("openOrg")))
        .union(when(s.device == "joined" and open.contains("server") and s.pendingDevices > 0, Set("openPending", "refuse")))
        .union(when(open.contains("file"), Set("openFile")))
        .union(when(open.contains("repo"), Set("openRepo")))
        .union(when(s.files.contains("repo") and not(open.contains("repo")), Set("openSync")))
        .union(when(s.files.contains("file"), Set("removeFile")))
        .union(when(s.files.contains("repo"), Set("removeRepo")))
        .union(when(s.device == "none", Set("connect")))
        .union(when(s.device == "signedOut", Set("signIn", "signInUnjoined")))
        .union(when(s.device == "unjoined", Set("openChoice")))
    }
    else if (route == "ThisPhone") when(s.files.contains("repo"), Set("openSync"))
    else if (route == "Organization") Set("refreshOrg", "openSettings", if (s.isAdmin) "roleLost" else "roleGiven")
      .union(when(s.isAdmin, Set("openAdmin", "changeMember"))).union(when(s.teams > 0 and s.isAdmin, Set("openTeam")))
    else if (route == "Admin")
      (if (asking(s.admin)) Set("confirmAdmin", "dismissAdmin") else Set("askAdmin", "reveal", "roleLost").union(when(s.admin == "lost", Set("dismissLost"))))
    else if (route == "Revealed") Set("kept")
    else if (route == "OrgTeam") Set("refreshOrg", "changeTeam", "deleteTeam")
    else if (route == "OrganizationSettings")
      Set("refreshOrg").union(when(s.isAdmin, Set("editSettings"))).union(when(s.settingsStep == "draft", Set("reviewSettings")))
    else if (route == "SettingsReview") Set("settingsRecorded", "settingsRefused")
    else if (route == "ApproveDevice")
      (if (s.approval == "scanning") Set("stopScan", "scanOther", "approve") else Set("startScan", "approvalRefused", "approve", "refuse"))
    else if (route == "Entries")
      when(count(s) > 0, Set("openEntry"))
        .union(when(writable(s, s.store) and count(s) < MAX_SECRETS, Set("addSecret")))
        .union(when(editor(s.store), Set("openRecipients")))
        .union(when(s.store == "repo", Set("openSync")))
    else if (route == "Recipients") Set("addRecipient")
    else if (route == "AddRecipient") Set("saveRecipient")
    else if (route == "EditSecret")
      Set("saveSecret")
        .union(when(s.draft == "edit" and s.store == "file", Set("saveConflicting")))
        .union(when(s.store == "server", Set("saveConcurrent", "saveRekeyed", "saveRefused")))
    else if (route == "Conflicts") Set("resolve", "discard")
    else if (route == "Entry")
      when(writable(s, s.store), Set("editSecret", "renameSecret", "removeSecret"))
        .union(when(targets(s) != Set(), Set("openCopy")))
        .union(when(targets(s) != Set() and writable(s, s.store), Set("openMove")))
    else if (route == "Transfer") {
      // the entry goes to a store that holds no unsaved edits, and moves only out of one
      val ready = targets(s).filter(store => s.secrets.get(store) < MAX_SECRETS and not(store == "file" and s.fileEdited))
      val leaves = s.transfer == "copy" or not(s.store == "file" and s.fileEdited)
      when(leaves and ready.contains("server"), Set("transferToServer"))
        .union(when(leaves and ready.contains("file"), Set("transferToFile")))
        .union(when(leaves and ready.contains("repo"), Set("transferToRepo")))
    }
    else Set()

  /** Everything the person can do on `route`. */
  pure def offered(route: str, s: S): Set[str] = screenActions(route, s).union(when(navigable(route), Set("back")))

  /** What can happen on any screen: the screen turns off, the session ends, the policy or the writer grant changes. */
  pure def events(s: S): Set[str] =
    Set("lock", if (s.allowCopy) "forbidCopy" else "permitCopy")
      .union(when(s.device == "unjoined", Set("sessionEnds")))
      .union(when(s.device == "joined", Set("sessionEnds", if (s.serverReadOnly) "grantGiven" else "grantRevoked")))

  // ---------------------------------------------------------------- the machine

  var s: S
  var route: str
  var lastAction: str
  var previous: str

  action show(state: S, name: str): bool = {
    // closing the files drops their unsaved edits
    val drawn = render(if (state.filesOpen) state else state.with("fileEdited", false))
    all {
      s' = drawn.s,
      route' = drawn.route,
      lastAction' = name,
      previous' = route,
    }
  }

  /** The first render of `state`. */
  action begin(state: S): bool = {
    val drawn = render(state)
    all { s' = drawn.s, route' = drawn.route, lastAction' = "init", previous' = "" }
  }

  action init = {
    nondet device = Set("none", "signedOut", "unjoined", "joined").oneOf()
    nondet files = Set(Set(), Set("file"), Set("repo"), Set("file", "repo")).oneOf()
    nondet period = Set(true, false).oneOf()
    nondet managedServer = Set(true, false).oneOf()
    nondet allowCopy = Set(true, false).oneOf()
    nondet serverReadOnly = Set(true, false).oneOf()
    nondet pendingDevices = Set(0, 2).oneOf()
    begin({
      adding: false, creating: false, migrating: false, repositoryOpen: false, repositoryEditing: false,
      connecting: false, syncStore: false, phoneOpen: false, orgOpen: false, settingsOpen: false, settingsStep: "", teamOpen: false, approval: "",
      admin: "", isAdmin: true,
      store: "", entry: false, recipientsOpen: false,
      conflicts: false, recipientDraft: false, draft: "",
      device: device, membership: "", files: files, period: period,
      deviceOpen: period and device == "joined",
      filesOpen: period and files != Set(),
      managedServer: managedServer, allowCopy: allowCopy, pending: false,
      secrets: Map("server" -> 2, "file" -> 1, "repo" -> 1),
      serverReadOnly: serverReadOnly,
      imports: 0, exports: 0, teams: 1, pendingDevices: pendingDevices,
      transfer: "", fileEdited: false,
    })
  }

  action step = {
    val choices = offered(route, s).union(events(s))
    nondet a = choices.oneOf()
    show(act(a, s), a)
  }

  // ---------------------------------------------------------------- properties

  /** Every screen with a back arrow leaves on back. */
  val backLeaves = (navigable(route) and route != "Revealed" and not(asking(s.admin))) implies render(back(s)).route != route

  /** Back leaves a secret shown once in front, and closes a question without leaving its section. */
  val backKeepsRevealed = and {
    route == "Revealed" implies render(back(s)).route == "Revealed",
    (route == "Admin" and asking(s.admin)) implies (render(back(s)).route == "Admin" and not(asking(back(s).admin))),
  }

  /** A secret shown once is in memory only while the stores are open. */
  val revealedNeedsUnlock = s.admin == "revealed" implies unlocked(s)

  /** A section of the administration shows only to an admin. */
  val adminNeedsAdminRole = route == "Admin" implies s.isAdmin

  /** Every screen offers a way to another screen, once its question is answered. */
  val noDeadEnd = asking(s.admin) or offered(route, s).exists(a => render(act(a, s)).route != route)

  /** While the stores are closed no typed secret, recipient, conflict, settings change or transfer stays in the model. */
  val noEditsWhileLocked = not(unlocked(s)) implies
    (s.draft == "" and not(s.recipientDraft) and not(s.conflicts) and s.settingsStep == "" and s.transfer == "")

  /** A stored secret's value is in the edit form only while copying is allowed. */
  val copyForbiddenHidesDrafts = (route == "EditSecret" and s.draft == "edit") implies s.allowCopy

  /** The stores screen is the top: nothing hidden comes back on the next open. */
  val storesIsTheTop = route == "Stores" implies all {
    s.store == "", not(s.entry), not(s.recipientsOpen), s.draft == "", not(s.conflicts), not(s.recipientDraft), s.transfer == "",
    not(s.adding), not(s.creating), not(s.repositoryOpen), not(s.syncStore), not(s.phoneOpen), not(s.orgOpen), not(s.connecting),
    not(s.settingsOpen), s.settingsStep == "", not(s.teamOpen), s.approval == "",
    s.device == "unjoined" implies s.membership == "",
    // what was lost waits for the server to come back
    s.admin == "" or (s.admin == "lost" and not(s.device == "joined" and opened(s).contains("server"))),
  }

  /** The server's store holds no draft while its view says it takes no writes. */
  val noServerDraftWithoutGrant = (s.store == "server" and s.serverReadOnly) implies s.draft == ""

  /** A store's screens show only an open store. */
  val storeScreensShowOpenStores = STORE_ROUTES.contains(route) implies opened(s).contains(s.store)

  /** The actions that open a screen on top of the one in front. */
  pure val OPENERS = Set(
    "connect", "addFile", "newFile", "migrate", "addRepository", "openServer", "openFile", "openRepo", "openPhone", "openOrg",
    "openTeam", "openSettings", "reviewSettings", "openSync", "openEntry", "addSecret", "openRecipients", "addRecipient", "editSecret",
    "openCopy", "openMove", "openPending", "openAdmin", "openChoice", "openFounding", "openRequest", "openJoin",
  )

  /** A screen the person opened shows a back arrow, and back returns to the screen they opened it from. */
  val backReturns = (OPENERS.contains(lastAction) and route != previous) implies
    (navigable(route) and render(back(s)).route == previous)

  /** The organization's screens show only while the server device is joined and its stores are open. */
  val organizationNeedsServer = Set("Organization", "OrgTeam", "OrganizationSettings", "SettingsReview", "Admin", "Revealed").contains(route) implies (s.device == "joined" and opened(s).contains("server"))

  /** No team is open while the stores are closed, or without the organization below it. */
  val noTeamWhileLocked = s.teamOpen implies (unlocked(s) and s.orgOpen)

  /** No typed approval and no camera stays while the stores are closed or the server cannot be asked. */
  val approvalNeedsServer = s.approval != "" implies (s.device == "joined" and opened(s).contains("server"))

  /** The import opens after the store file is created only while the move from Google is under way. */
  val migratingOnlyWhileCreating = s.migrating implies s.creating

  /** Only a device without an organization is asked to found or join one. */
  val choiceNeedsNoOrganization = MEMBERSHIP_ROUTES.contains(route) implies s.device == "unjoined"

  /** Back leads from every step of founding and joining to the store files, where there are any. */
  val filesReachableFromChoice = (MEMBERSHIP_ROUTES.contains(route) and s.files != Set()) implies {
    val first = render(back(s))
    not(MEMBERSHIP_ROUTES.contains(first.route)) or not(MEMBERSHIP_ROUTES.contains(render(back(first.s)).route))
  }

  val allInvariants = and {
    choiceNeedsNoOrganization,
    filesReachableFromChoice,
    migratingOnlyWhileCreating,
    backReturns,
    backLeaves,
    noDeadEnd,
    noEditsWhileLocked,
    copyForbiddenHidesDrafts,
    storesIsTheTop,
    storeScreensShowOpenStores,
    noServerDraftWithoutGrant,
    organizationNeedsServer,
    noTeamWhileLocked,
    approvalNeedsServer,
    backKeepsRevealed,
    revealedNeedsUnlock,
    adminNeedsAdminRole,
  }

  // ---------------------------------------------------------------- witnesses

  val conflictsShown = route == "Conflicts"
  val storedDraftShown = route == "EditSecret" and s.draft == "edit"
  val recipientDraftShown = route == "AddRecipient"
  val lockedSyncShown = route == "Sync" and not(unlocked(s))
  val setupCancellable = route == "SetupCancellable"
  val deployKeyShown = route == "AddRepositoryKey"
  val repositoryEntryShown = route == "Entry" and s.store == "repo"
  val signInShown = route == "SignIn"
  val filesLockedShown = route == "FilesLocked"
  val createdStoreShown = lastAction == "createFile" and route == "Entries"
  val phoneSyncShown = route == "Sync" and s.phoneOpen
  val migrationImported = lastAction == "createFile" and s.imports > 0
  val draftDroppedByPolicy = lastAction == "forbidCopy" and previous == "EditSecret" and route == "Entry"
  val serverDraftReloaded = lastAction == "saveConcurrent" and route == "EditSecret" and s.draft == "edit"
  val serverReadOnlyShown = route == "Entry" and s.store == "server" and s.serverReadOnly
  val serverDraftClosedByGrant = lastAction == "grantRevoked" and previous == "EditSecret" and route == "Entry"
  val serverSecretAdded = lastAction == "saveSecret" and route == "Entry" and s.store == "server" and count(s) == 3
  val organizationShown = route == "Organization"
  val choiceShown = route == "ChoiceCancellable"
  val joinedByHand = lastAction == "joinByHand" and route == "Locked"
  val deviceApproved = lastAction == "approve" and previous == "ApproveDevice" and route == "Stores"
  val approvalClosedByLock = lastAction == "lock" and previous == "ApproveDevice" and route == "Locked"
  val orgTeamShown = route == "OrgTeam"
  val secretKept = lastAction == "kept" and previous == "Revealed" and route == "Admin"
  val secretLostToLock = lastAction == "unlock" and route == "Admin" and s.admin == "lost"
  val transferShown = route == "Transfer"
  val movedIntoServer = lastAction == "transferToServer" and route == "Entries"
  val movedIntoRepo = lastAction == "transferToRepo" and route == "Entries"
  val organizationAfterUnlock = lastAction == "unlock" and route == "Organization"
  val settingsReviewed = lastAction == "settingsRecorded" and previous == "SettingsReview" and route == "OrganizationSettings"
  val settingsAfterUnlock = lastAction == "unlock" and route == "OrganizationSettings" and s.settingsStep == ""
}
