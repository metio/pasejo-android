// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

/** Runs through routes.qnt that MainModelTest also takes, so the model is held to the app's known behaviour. */
module routes_test {
  import routes.* from "./routes"

  pure val fresh: S = {
    adding: false, creating: false, migrating: false, repositoryOpen: false, repositoryEditing: false,
    connecting: false, syncStore: false, phoneOpen: false, orgOpen: false, settingsOpen: false, settingsStep: "", teamOpen: false, approval: "",
    admin: "", isAdmin: true,
    store: "", entry: false, recipientsOpen: false,
    conflicts: false, recipientDraft: false, draft: "",
    device: "none", membership: "", files: Set(), period: false, deviceOpen: false, filesOpen: false,
    managedServer: false, allowCopy: true, pending: false,
    secrets: Map("server" -> 2, "file" -> 1, "repo" -> 1),
    serverReadOnly: false,
    imports: 0, exports: 0, teams: 1, pendingDevices: 0,
    transfer: "", fileEdited: false,
  }

  action start(state: S): bool = begin(state)

  action does(a: str): bool = all {
    assert(offered(route, s).union(events(s)).contains(a)),
    show(act(a, s), a),
  }

  /** A fresh installation welcomes, and the set-up it connects to goes back to it. */
  run connectingGoesBackTest =
    start(fresh)
      .then(all { assert(route == "Welcome"), does("connect") })
      .then(all { assert(route == "SetupCancellable"), does("back") })
      .then(all { assert(route == "Welcome"), unchanged_all })

  /** A managed server fixes the set-up, which offers no way back. */
  run managedSetupHasNoBackTest =
    start(fresh.with("managedServer", true))
      .then(all { assert(route == "Setup"), assert(not(navigable(route))), unchanged_all })

  /** A file created from the welcome screen opens on its entries, and back lists it. */
  run aCreatedFileOpensOnItsEntriesTest =
    start(fresh)
      .then(does("newFile"))
      .then(all { assert(route == "CreateFile"), does("createFile") })
      .then(all { assert(route == "Entries"), assert(s.store == "file"), does("back") })
      .then(all { assert(route == "Stores"), unchanged_all })

  /** Moving from Google creates a store file, opens the import once it exists, and back lists the file. */
  run movingFromGoogleOpensTheImportTest =
    start(fresh)
      .then(does("migrate"))
      .then(all { assert(route == "CreateFile"), assert(s.imports == 0), does("createFile") })
      .then(all { assert(route == "Entries"), assert(s.imports == 1), does("back") })
      .then(all { assert(route == "Stores"), does("importCsv") })
      .then(all { assert(route == "Stores"), assert(s.imports == 2), unchanged_all })

  /** Leaving the move and creating a store file later opens no import. */
  run leavingTheMoveOpensNoImportTest =
    start(fresh)
      .then(does("migrate"))
      .then(does("back"))
      .then(all { assert(route == "Welcome"), does("newFile") })
      .then(does("createFile"))
      .then(all { assert(route == "Entries"), assert(s.imports == 0), unchanged_all })

  /** Conflicts go back to the form, which still holds the typed value. */
  run conflictsGoBackToTheFormTest =
    start(fresh.with("files", Set("file")).with("period", true).with("filesOpen", true))
      .then(does("openFile"))
      .then(does("openEntry"))
      .then(does("editSecret"))
      .then(does("saveConflicting"))
      .then(all { assert(route == "Conflicts"), does("back") })
      .then(all { assert(route == "EditSecret"), does("back") })
      .then(all { assert(route == "Entry"), unchanged_all })

  /** A lock forgets the form, and the next unlock shows the entry. */
  run aLockForgetsTheFormTest =
    start(fresh.with("files", Set("file")).with("period", true).with("filesOpen", true))
      .then(does("openFile"))
      .then(does("openEntry"))
      .then(does("editSecret"))
      .then(does("lock"))
      .then(all { assert(route == "FilesLocked"), assert(s.draft == ""), does("unlock") })
      .then(all { assert(route == "Entry"), unchanged_all })

  /** A policy that forbids copying drops a stored secret's form for its entry. */
  run forbiddingCopyDropsTheFormTest =
    start(fresh.with("files", Set("file")).with("period", true).with("filesOpen", true))
      .then(does("openFile"))
      .then(does("openEntry"))
      .then(does("editSecret"))
      .then(does("forbidCopy"))
      .then(all { assert(route == "Entry"), assert(s.draft == ""), unchanged_all })

  /** A device whose session ended keeps its store files reachable beside the sign-in. */
  run anEndedSessionKeepsTheFilesTest =
    start(fresh.with("device", "joined").with("files", Set("file")).with("period", true).with("deviceOpen", true).with("filesOpen", true))
      .then(all { assert(route == "Stores"), does("sessionEnds") })
      .then(all { assert(route == "Stores"), assert(opened(s) == Set("file")), does("signIn") })
      .then(all { assert(route == "Locked"), unchanged_all })

  /** The deploy key step goes back to the form while editing, then closes. */
  run editingTheRepositoryGoesBackToTheKeyTest =
    start(fresh)
      .then(does("addRepository"))
      .then(all { assert(route == "AddRepositoryForm"), does("submitRepository") })
      .then(all { assert(route == "AddRepositoryKey"), does("editRepository") })
      .then(all { assert(route == "AddRepositoryForm"), does("back") })
      .then(all { assert(route == "AddRepositoryKey"), does("back") })
      .then(all { assert(route == "Welcome"), assert(s.pending), unchanged_all })

  /** The server's store keeps the form after a concurrent change and after a refusal by the server. */
  run serverEditsKeepTheFormAfterARefusalTest =
    start(fresh.with("device", "joined").with("period", true).with("deviceOpen", true))
      .then(does("openServer"))
      .then(does("openEntry"))
      .then(does("editSecret"))
      .then(does("saveConcurrent"))
      .then(all { assert(route == "EditSecret"), assert(s.draft == "edit"), does("saveRekeyed") })
      .then(all { assert(route == "EditSecret"), does("saveRefused") })
      .then(all { assert(route == "EditSecret"), assert(s.draft == "edit"), unchanged_all })

  /** A store without a writer grant offers no edits from the start, a lost grant closes the form, and a lock keeps the grant as the log has it. */
  run serverEditsFollowTheWriterGrantTest =
    start(fresh.with("device", "joined").with("period", true).with("deviceOpen", true).with("serverReadOnly", true))
      .then(does("openServer"))
      .then(all { assert(route == "Entries"), assert(not(offered(route, s).contains("addSecret"))), does("openEntry") })
      .then(all { assert(route == "Entry"), assert(not(offered(route, s).contains("editSecret"))), does("grantGiven") })
      .then(all { assert(offered(route, s).contains("editSecret")), does("editSecret") })
      .then(all { assert(route == "EditSecret"), does("grantRevoked") })
      .then(all { assert(route == "Entry"), assert(s.draft == ""), does("lock") })
      .then(does("unlock"))
      .then(all { assert(route == "Entry"), assert(not(offered(route, s).contains("editSecret"))), unchanged_all })

  /** The organization screen opens from the stores, goes back to them and comes back after a lock. */
  run organizationGoesBackTest =
    start(fresh.with("device", "joined").with("period", true).with("deviceOpen", true))
      .then(all { assert(route == "Stores"), does("openOrg") })
      .then(all { assert(route == "Organization"), does("refreshOrg") })
      .then(all { assert(route == "Organization"), does("lock") })
      .then(all { assert(route == "Locked"), does("unlock") })
      .then(all { assert(route == "Organization"), does("back") })
      .then(all { assert(route == "Stores"), assert(not(s.orgOpen)), unchanged_all })

  /** An ended session closes the organization screen and leads to the store files. */
  run organizationClosesWithTheSessionTest =
    start(fresh.with("device", "joined").with("files", Set("file")).with("period", true).with("deviceOpen", true).with("filesOpen", true))
      .then(does("openOrg"))
      .then(all { assert(route == "Organization"), does("sessionEnds") })
      .then(all { assert(route == "Stores"), assert(not(s.orgOpen)), assert(not(offered(route, s).contains("openOrg"))), unchanged_all })

  /** A settings change goes through its review, a refusal keeps it, and once recorded nothing is left to change. */
  run settingsGoThroughTheirReviewTest =
    start(fresh.with("device", "joined").with("period", true).with("deviceOpen", true))
      .then(does("openOrg"))
      .then(does("openSettings"))
      .then(all { assert(route == "OrganizationSettings"), assert(not(offered(route, s).contains("reviewSettings"))), does("editSettings") })
      .then(does("reviewSettings"))
      .then(all { assert(route == "SettingsReview"), does("back") })
      .then(all { assert(route == "OrganizationSettings"), assert(s.settingsStep == "draft"), does("reviewSettings") })
      .then(does("settingsRefused"))
      .then(all { assert(route == "OrganizationSettings"), assert(s.settingsStep == "draft"), does("reviewSettings") })
      .then(does("settingsRecorded"))
      .then(all { assert(route == "OrganizationSettings"), assert(s.settingsStep == ""), does("back") })
      .then(all { assert(route == "Organization"), unchanged_all })

  /** A lock drops the review and the change, and the next unlock comes back to the settings. */
  run aLockDropsTheSettingsChangeTest =
    start(fresh.with("device", "joined").with("period", true).with("deviceOpen", true))
      .then(does("openOrg"))
      .then(does("openSettings"))
      .then(does("editSettings"))
      .then(does("reviewSettings"))
      .then(does("lock"))
      .then(all { assert(route == "Locked"), assert(s.settingsStep == ""), does("unlock") })
      .then(all { assert(route == "OrganizationSettings"), assert(s.settingsStep == ""), unchanged_all })

  /** A team opens from the organization and goes back to it; a lock closes it, and deleting it leads back too. */
  run aTeamGoesBackToTheOrganizationTest =
    start(fresh.with("device", "joined").with("period", true).with("deviceOpen", true))
      .then(does("openOrg"))
      .then(does("openTeam"))
      .then(all { assert(route == "OrgTeam"), does("changeTeam") })
      .then(all { assert(route == "OrgTeam"), does("back") })
      .then(all { assert(route == "Organization"), does("openTeam") })
      .then(all { assert(route == "OrgTeam"), does("lock") })
      .then(all { assert(route == "Locked"), does("unlock") })
      .then(all { assert(route == "Organization"), does("openTeam") })
      .then(all { assert(route == "OrgTeam"), does("deleteTeam") })
      .then(all { assert(route == "Organization"), assert(not(offered(route, s).contains("openTeam"))), unchanged_all })

  pure val withPending: S = fresh.with("device", "joined").with("period", true).with("deviceOpen", true).with("pendingDevices", 2)

  /** A scan of another device's code keeps the approval open, and approving the right one returns to the stores. */
  run aPendingDeviceIsApprovedTest =
    start(withPending)
      .then(all { assert(route == "Stores"), does("openPending") })
      .then(all { assert(route == "ApproveDevice"), does("startScan") })
      .then(all { assert(s.approval == "scanning"), does("scanOther") })
      .then(all { assert(route == "ApproveDevice"), assert(s.approval == "typing"), does("approve") })
      .then(all { assert(route == "Stores"), assert(s.pendingDevices == 1), does("refuse") })
      .then(all { assert(route == "Stores"), assert(not(offered(route, s).contains("openPending"))), unchanged_all })

  /** A lock and the end of the session close the approval, and the next unlock shows the stores. */
  run aLockClosesTheApprovalTest =
    start(withPending)
      .then(does("openPending"))
      .then(does("startScan"))
      .then(does("lock"))
      .then(all { assert(route == "Locked"), assert(s.approval == ""), does("unlock") })
      .then(all { assert(route == "Stores"), does("openPending") })
      .then(does("sessionEnds"))
      .then(all { assert(route == "SignIn"), assert(s.approval == ""), unchanged_all })

  pure val administrator: S = fresh.with("device", "joined").with("period", true).with("deviceOpen", true)

  /** A secret shown once stays in front until it is kept. */
  run aSecretStaysUntilItIsKeptTest =
    start(administrator)
      .then(does("openOrg"))
      .then(does("openAdmin"))
      .then(all { assert(route == "Admin"), does("reveal") })
      .then(all { assert(route == "Revealed"), does("back") })
      .then(all { assert(route == "Revealed"), does("kept") })
      .then(all { assert(route == "Admin"), assert(s.admin == "list"), does("back") })
      .then(all { assert(route == "Organization"), unchanged_all })

  /** A lock drops the secret, and the section says so until the notice is dismissed. */
  run aLockDropsTheSecretTest =
    start(administrator)
      .then(does("openOrg"))
      .then(does("openAdmin"))
      .then(does("reveal"))
      .then(does("lock"))
      .then(all { assert(route == "Locked"), assert(s.admin == "lost"), does("unlock") })
      .then(all { assert(route == "Admin"), does("askAdmin") })
      .then(does("dismissAdmin"))
      .then(all { assert(s.admin == "lost"), does("dismissLost") })
      .then(all { assert(route == "Admin"), assert(s.admin == "list"), unchanged_all })

  /** A question closes on back, and the section leaves with the role. */
  run theSectionLeavesWithTheRoleTest =
    start(administrator)
      .then(does("openOrg"))
      .then(does("openAdmin"))
      .then(does("askAdmin"))
      .then(does("back"))
      .then(all { assert(route == "Admin"), does("roleLost") })
      .then(all { assert(route == "Organization"), assert(not(offered(route, s).contains("openAdmin"))), unchanged_all })

  action unchanged_all = all { s' = s, route' = route, lastAction' = lastAction, previous' = previous }

  pure val joinedWithFiles: S = fresh.with("device", "joined").with("files", Set("file", "repo"))
    .with("period", true).with("deviceOpen", true).with("filesOpen", true)

  /** A copy leaves the entry in front and adds one to the target. */
  run aCopyKeepsTheEntryTest =
    start(joinedWithFiles)
      .then(does("openServer"))
      .then(does("openEntry"))
      .then(does("openCopy"))
      .then(all { assert(route == "Transfer"), does("transferToFile") })
      .then(all { assert(route == "Entry"), assert(s.secrets.get("file") == 2), assert(s.secrets.get("server") == 2), unchanged_all })

  /** A move closes the entry, which its store no longer holds. */
  run aMoveClosesTheEntryTest =
    start(joinedWithFiles)
      .then(does("openFile"))
      .then(does("openEntry"))
      .then(does("openMove"))
      .then(does("transferToRepo"))
      .then(all { assert(route == "Entries"), assert(s.secrets.get("file") == 0), assert(s.secrets.get("repo") == 2), unchanged_all })

  /** A lost writer grant closes a move out of the server's store and leaves a copy open. */
  run aLostGrantClosesAMoveTest =
    start(joinedWithFiles)
      .then(does("openServer"))
      .then(does("openEntry"))
      .then(does("openMove"))
      .then(does("grantRevoked"))
      .then(all { assert(route == "Entry"), assert(not(offered(route, s).contains("openMove"))), does("openCopy") })
      .then(all { assert(route == "Transfer"), does("lock") })
      .then(all { assert(route == "Locked"), assert(s.transfer == ""), unchanged_all })

  /** A transfer whose only target takes no writes any more closes. */
  run aTransferWithoutTargetsClosesTest =
    start(joinedWithFiles.with("files", Set("file")))
      .then(does("openFile"))
      .then(does("openEntry"))
      .then(does("openCopy"))
      .then(all { assert(route == "Transfer"), does("grantRevoked") })
      .then(all { assert(route == "Entry"), assert(not(offered(route, s).contains("openCopy"))), unchanged_all })

  /** A device that signed in without an organization joins one by hand, and the next unlock opens its stores. */
  run joiningByHandLeadsToTheLockedScreenTest =
    start(fresh.with("device", "signedOut"))
      .then(all { assert(route == "SignIn"), does("signInUnjoined") })
      .then(all { assert(route == "Choice"), does("openJoin") })
      .then(all { assert(route == "JoinOrganization"), does("back") })
      .then(all { assert(route == "Choice"), does("openJoin") })
      .then(does("joinByHand"))
      .then(all { assert(route == "Locked"), does("unlock") })
      .then(all { assert(route == "Stores"), unchanged_all })

  /** With store files listed, the choice opens from them and leads back to them. */
  run theChoiceLeadsBackToTheStoreFilesTest =
    start(fresh.with("device", "unjoined").with("files", Set("file")))
      .then(all { assert(route == "FilesLocked"), does("openChoice") })
      .then(all { assert(route == "ChoiceCancellable"), does("openFounding") })
      .then(all { assert(route == "FoundOrganization"), does("back") })
      .then(all { assert(route == "ChoiceCancellable"), does("back") })
      .then(all { assert(route == "FilesLocked"), unchanged_all })
}
