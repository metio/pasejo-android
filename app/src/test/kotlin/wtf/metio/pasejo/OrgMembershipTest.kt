// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.DeviceView
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.GrantView
import wtf.metio.pasejo.core.MemberView
import wtf.metio.pasejo.core.OrgAdminView
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.PendingAction
import wtf.metio.pasejo.core.RoleChoice
import wtf.metio.pasejo.core.StoreGrants
import wtf.metio.pasejo.core.StoreRoleKind
import wtf.metio.pasejo.core.TeamView
import wtf.metio.pasejo.core.WorkloadView

/** What a change of roles and teams does, as the person reads it before and after. */
class OrgMembershipTest {
    private val now = 600L

    private fun member(user: String, role: OrgRole = OrgRole.MEMBER) =
        MemberView("user-$user", role, "$user@example.com", user, machine = false, devices = listOf("$user-1"), teams = emptyList(), workload = null)

    private fun device(user: String, postQuantum: Boolean = true, paper: Boolean = false) =
        DeviceView(if (user == "alice") "device-1" else "$user-1", "user-$user", "$user's", "AAAA", "digest-$user", postQuantum, paper, attestation = null)

    private fun own(user: String, role: StoreRoleKind, expires: ULong? = null) = GrantView(GrantHolder.User("user-$user"), role, expires)
    private fun team(role: StoreRoleKind, expires: ULong? = null) = GrantView(GrantHolder.Team("team-ops"), role, expires)

    /** Alice, an admin with this phone, and Bob, a member of Ops; `grants` are on the one store `s1`. */
    private fun view(
        vararg grants: GrantView,
        members: List<MemberView> = listOf(member("alice", OrgRole.ADMIN), member("bob")),
        devices: List<DeviceView> = listOf(device("alice"), device("bob")),
        ops: List<String> = listOf("user-bob"),
        twoAdmin: Boolean = false,
        pqWrappings: Boolean = false,
        recovery: String? = null,
    ): OrgAdminView = orgView().let {
        it.copy(
            settings = it.settings.copy(twoAdmin = twoAdmin, pqWrappings = pqWrappings),
            recovery = recovery,
            members = members,
            devices = devices,
            pending = emptyList(),
            teams = listOf(TeamView("team-ops", "Ops", ops)),
            stores = listOf(StoreGrants("s1", 1u, grants.toList())),
        )
    }

    private fun shaped(view: OrgAdminView) = organizationOf(view, mapOf("s1" to "Team"), "device-1", now)
    private fun review(view: OrgAdminView, change: OrgChange, at: Long = now) = reviewOf(shaped(view), change, at)
    private fun role(user: String, role: RoleChoice) = OrgChange.SetRole("user-$user", role)
    private fun texts(view: OrgAdminView, change: OrgChange, waiting: Int? = 0) =
        reviewSentences(requireNotNull(review(view, change)), waiting, view.settings.twoAdmin).map { it.text }

    private val remove = role("bob", RoleChoice.REMOVE)
    private val takeOut = OrgChange.SetTeamMember("team-ops", "user-bob", member = false)
    private val delete = OrgChange.DeleteTeam("team-ops")

    @Test
    fun aRoleChangeNamesBothRolesAndWhatHappensToTheNames() {
        val gained = review(view(), role("bob", RoleChoice.AUDITOR))!!
        assertEquals(OrgRole.MEMBER to OrgRole.AUDITOR, gained.from to gained.to)
        assertEquals("bob", gained.person?.name)
        assertEquals(listOf(R.string.change_role_from_to, R.string.change_names_gained), texts(view(), role("bob", RoleChoice.AUDITOR)))
        assertEquals(listOf(R.string.change_role_from_to), texts(view(), role("bob", RoleChoice.APPROVER)))
        val auditor = view(members = listOf(member("alice", OrgRole.ADMIN), member("bob", OrgRole.AUDITOR)))
        assertEquals(listOf(R.string.change_role_from_to, R.string.change_names_lost), texts(auditor, role("bob", RoleChoice.MEMBER)))
        assertEquals(listOf(R.string.change_role_from_to), texts(auditor, role("bob", RoleChoice.ADMIN)))
    }

    @Test
    fun loweringTheOwnRoleSaysWhatThisPhoneLoses() {
        val admins = listOf(member("alice", OrgRole.ADMIN), member("bob", OrgRole.ADMIN))
        assertTrue(R.string.change_lose_controls in texts(view(members = admins), role("alice", RoleChoice.MEMBER)))
        val two = texts(view(members = admins, twoAdmin = true), role("alice", RoleChoice.MEMBER))
        assertTrue(R.string.change_lose_controls_later in two && R.string.change_lose_controls !in two)
        assertFalse(R.string.change_lose_controls in texts(view(members = admins), role("bob", RoleChoice.MEMBER)))
    }

    @Test
    fun aChangeThatDoesNothingSensibleHasNoReview() {
        assertNull("the role held", review(view(), role("bob", RoleChoice.MEMBER)))
        assertNull("the viewer's removal", review(view(), role("alice", RoleChoice.REMOVE)))
        assertNull("nobody", review(view(), role("carol", RoleChoice.MEMBER)))
        assertNull("already in", review(view(), OrgChange.SetTeamMember("team-ops", "user-bob", member = true)))
        assertNull("not in", review(view(), OrgChange.SetTeamMember("team-ops", "user-alice", member = false)))
        assertNull("no team", review(view(), OrgChange.DeleteTeam("team-gone")))
        assertNull("a taken name", review(view(), OrgChange.CreateTeam("ops")))
        assertNotNull(review(view(), OrgChange.CreateTeam("Dev")))
        assertNull("another kind of change", review(view(), OrgChange.RevokeDevice("bob-1")))
    }

    @Test
    fun theRolesOfferedLeaveOutTheOneHeldAndTheLastAdminsOwn() {
        val org = shaped(view())
        assertEquals(listOf(RoleChoice.ADMIN, RoleChoice.APPROVER, RoleChoice.AUDITOR), org.rolesFor(org.members[1]))
        assertEquals(emptyList<RoleChoice>(), org.rolesFor(org.members[0]))
        assertFalse(org.changeable(org.members[0]))
        // An admin with only a paper key cannot take over.
        val admins = listOf(member("alice", OrgRole.ADMIN), member("bob", OrgRole.ADMIN))
        val paper = shaped(view(members = admins, devices = listOf(device("alice"), device("bob", paper = true))))
        assertFalse(paper.changeable(paper.members[0]))
        val two = shaped(view(members = admins))
        assertEquals(listOf(RoleChoice.APPROVER, RoleChoice.AUDITOR, RoleChoice.MEMBER), two.rolesFor(two.members[0]))
        assertEquals(listOf("user-alice"), org.candidatesFor(org.teams.single()).map { it.user })
    }

    @Test
    fun aRemovalSaysWhatEndsAndWhereItBelongs() {
        assertEquals(
            listOf(R.string.change_remove_effect, R.string.change_remove_devices, R.string.change_remove_directory),
            texts(view(own("alice", StoreRoleKind.ADMIN), own("bob", StoreRoleKind.READER)), remove),
        )
    }

    @Test
    fun aRecordedMachineGetsNoOtherRoleAndLosesItsRecordWithItsRemoval() {
        // The record may have lost its SPIFFE ID, and the server need not call the user a machine.
        val machine = member("bob", OrgRole.MEMBER).copy(workload = WorkloadView(null, emptyList(), boundSeq = null))
        val recorded = view(members = listOf(member("alice", OrgRole.ADMIN), machine))
        val org = shaped(recorded)
        assertEquals(emptyList<RoleChoice>(), org.rolesFor(org.members[1]))
        assertTrue(org.changeable(org.members[1]))
        assertTrue(R.string.change_remove_record in texts(recorded, remove))
    }

    @Test
    fun teamChangesListTheStoresAndRolesOfTheTeam() {
        val granted = view(team(StoreRoleKind.WRITER), own("alice", StoreRoleKind.ADMIN))
        val add = OrgChange.SetTeamMember("team-ops", "user-alice", member = true)
        assertEquals(listOf(StoreAccess("s1", "Team", StoreRoleKind.WRITER)), review(granted, add)?.access)
        assertEquals(listOf(R.string.change_add_stores, R.string.change_store_role), texts(granted, add))
        assertEquals(
            listOf(R.string.change_take_out_effect, R.string.change_take_out_stores, R.string.change_store_role, R.string.change_take_out_directory),
            texts(granted, takeOut),
        )
        assertEquals(listOf(R.string.change_delete_stores, R.string.change_store_role, R.string.change_delete_directory), texts(granted, delete))
        val expired = view(team(StoreRoleKind.WRITER, expires = 600u))
        assertEquals(listOf(R.string.change_add_no_stores), texts(expired, add))
        assertEquals(listOf(R.string.change_take_out_effect, R.string.change_take_out_directory), texts(expired, takeOut))
        assertEquals(listOf(R.string.change_delete_no_stores, R.string.change_delete_directory), texts(expired, delete))
        assertEquals(listOf(R.string.change_create_effect), texts(expired, OrgChange.CreateTeam("Dev")))
    }

    /** The stores without an admin and without access after `change`. */
    private fun lost(view: OrgAdminView, change: OrgChange, at: Long = now) = review(view, change, at)!!.let { it.withoutAdmin to it.withoutAccess }

    private val none = emptyList<String>()
    private val team = listOf("Team")

    @Test
    fun storesThatLoseTheirLastPeopleAreNamed() {
        val admin = StoreRoleKind.ADMIN
        assertEquals("own grant", team to team, lost(view(own("bob", admin)), remove))
        assertEquals("team grant", team to team, lost(view(team(admin)), remove))
        assertEquals("team grant, taken out", team to team, lost(view(team(admin)), takeOut))
        assertEquals("team grant, deleted", team to team, lost(view(team(admin)), delete))
        assertEquals("own grant beside the team's", none to none, lost(view(team(admin), own("bob", admin)), takeOut))
        assertEquals("both grants go with the person", team to team, lost(view(team(admin), own("bob", admin)), remove))
        assertEquals("another reader stays", team to none, lost(view(own("bob", admin), own("alice", StoreRoleKind.READER)), remove))
        assertEquals("another admin stays", none to none, lost(view(own("bob", admin), own("alice", admin)), remove))
        assertEquals("the team has another member", none to none, lost(view(team(admin), ops = listOf("user-bob", "user-alice")), remove))
        assertEquals("no admin before", none to team, lost(view(own("bob", StoreRoleKind.READER)), remove))
    }

    @Test
    fun grantsCountUntilTheyExpire() {
        val admin = StoreRoleKind.ADMIN
        val until = view(own("bob", admin), own("alice", admin, expires = 700u))
        assertEquals(none to none, lost(until, remove, at = 699))
        assertEquals("a grant that ends now", team to team, lost(until, remove, at = 700))
        assertEquals("an expired grant is no loss", none to none, lost(view(own("bob", admin, expires = 600u)), remove))
    }

    @Test
    fun onlyDevicesThatMayReceiveKeysGiveAccess() {
        val grants = arrayOf(own("bob", StoreRoleKind.READER), own("alice", StoreRoleKind.READER))
        val classic = listOf(device("alice", postQuantum = false), device("bob"))
        assertEquals(none to none, lost(view(*grants, devices = classic), remove))
        assertEquals(none to team, lost(view(*grants, devices = classic, pqWrappings = true), remove))
    }

    @Test
    fun aRecoveryRecipientIsNamedBesideStoresNobodyOpens() {
        val grant = own("bob", StoreRoleKind.READER)
        assertTrue(R.string.change_without_access in texts(view(grant), remove))
        assertFalse(R.string.change_recovery in texts(view(grant), remove))
        assertTrue(R.string.change_recovery in texts(view(grant, recovery = "age1x"), remove))
        assertFalse(R.string.change_recovery in texts(view(grant, own("alice", StoreRoleKind.READER), recovery = "age1x"), remove))
        assertTrue(R.string.change_without_admin in texts(view(own("bob", StoreRoleKind.ADMIN)), remove))
    }

    @Test
    fun theCoSignersAreCountedWithoutTheViewer() {
        val alice = member("alice", OrgRole.ADMIN)
        val bob = member("bob", OrgRole.ADMIN)
        val carol = member("carol", OrgRole.ADMIN)
        val phones = listOf(device("alice"), device("bob"), device("carol"))
        fun signer(change: OrgChange, vararg members: MemberView, devices: List<DeviceView> = phones, twoAdmin: Boolean = true) =
            review(view(members = members.toList(), devices = devices, twoAdmin = twoAdmin), change)!!.coSigner
        val lower = role("bob", RoleChoice.MEMBER)
        for (change in listOf(remove, lower)) {
            assertEquals(CoSigner.ANOTHER, signer(change, alice, bob, carol))
            assertEquals(CoSigner.ONLY_THE_PERSON, signer(change, alice, bob))
            assertEquals(CoSigner.NOBODY, signer(change, alice, bob, devices = listOf(device("alice"), device("bob", paper = true))))
            assertEquals(CoSigner.NOT_NEEDED, signer(change, alice, bob, twoAdmin = false))
        }
        assertEquals(CoSigner.NOBODY, signer(role("bob", RoleChoice.ADMIN), alice, member("bob")))
        assertEquals(CoSigner.ANOTHER, signer(role("bob", RoleChoice.ADMIN), alice, member("bob"), carol))
        assertEquals(CoSigner.ANOTHER, signer(role("alice", RoleChoice.MEMBER), alice, bob))
        assertEquals(CoSigner.NOT_NEEDED, signer(role("bob", RoleChoice.APPROVER), alice, member("bob")))
        assertEquals(CoSigner.NOT_NEEDED, signer(remove, alice, member("bob")))
        assertEquals(CoSigner.NOT_NEEDED, signer(delete, alice, bob))
        assertEquals(CoSigner.NOT_NEEDED, signer(takeOut, alice, bob))
    }

    @Test
    fun theDialogSaysWhoCoSignsAndWhatEndsAWaitingChange() {
        val admins = listOf(member("alice", OrgRole.ADMIN), member("bob", OrgRole.ADMIN))
        val two = view(members = admins, twoAdmin = true)
        val only = texts(two, remove)
        assertTrue(R.string.change_cosign in only && R.string.change_cosign_only in only)
        val another = texts(two, role("alice", RoleChoice.MEMBER))
        assertTrue(R.string.change_cosign in another && R.string.change_cosign_only !in another)
        val nobody = view(twoAdmin = true)
        assertTrue(R.string.change_cosign_nobody in texts(nobody, role("bob", RoleChoice.ADMIN)))
        assertFalse(review(nobody, role("bob", RoleChoice.ADMIN))!!.possible)

        assertFalse(R.string.change_ends_waiting in texts(two, delete, waiting = 0))
        assertTrue(R.string.change_ends_waiting in texts(two, delete, waiting = 1))
        assertTrue(R.string.change_may_end_waiting in texts(two, delete, waiting = null))
        assertFalse(R.string.change_may_end_waiting in texts(view(), delete, waiting = null))
        assertTrue(R.string.change_ends_waiting in texts(view(), delete, waiting = 1))
    }

    @Test
    fun aReviewDiffersOnceTheConsequencesDo() {
        val admin = StoreRoleKind.ADMIN
        val both = view(own("bob", admin), own("alice", admin))
        assertEquals(review(both, remove), review(both, remove))
        assertNotEquals(review(both, remove), review(view(own("bob", admin)), remove))
        assertNotEquals(review(both, role("bob", RoleChoice.ADMIN)), review(both.with(role("bob", RoleChoice.AUDITOR)), role("bob", RoleChoice.ADMIN)))
    }

    @Test
    fun aTeamNameFollowsTheLogsRules() {
        val teams = listOf(OrgTeam("t", "Ops", emptyList(), you = false, memberIds = emptyList()), OrgTeam("u", "Ärzte", emptyList(), you = false, memberIds = emptyList()))
        assertEquals(R.string.team_name_blank, teamNameProblem("  ", teams))
        assertNull(teamNameProblem("ä".repeat(100), teams))
        assertEquals(R.string.team_name_long, teamNameProblem("ä".repeat(100) + "a", teams))
        assertEquals(R.string.team_name_control, teamNameProblem("De\u0007v", teams))
        assertEquals(R.string.team_name_taken, teamNameProblem("ops", teams))
        // The core folds the case of ASCII letters alone.
        assertNull(teamNameProblem("ärzte", teams))
        assertNull(teamNameProblem("Dev", teams))
    }

    private fun left(change: OrgChange, vararg actions: PendingAction, view: OrgAdminView = view(own("alice", StoreRoleKind.ADMIN))) =
        followUp(actions.toList(), shaped(view), change, now)

    private fun said(change: OrgChange, left: FollowUp?): List<Int> =
        reportSentences(OrgChangeReport(ChangeReview(change), ChangeResult.Recorded(left))).map { it.text }

    @Test
    fun aRemovedPersonTheDirectoryBringsBackIsWarnedAbout() {
        assertTrue(left(remove, PendingAction.JoinMember("user-bob", "", "")).returns)
        assertFalse(left(remove, PendingAction.JoinMember("user-carol", "", "")).returns)
        assertFalse(left(role("bob", RoleChoice.ADMIN), PendingAction.JoinMember("user-bob", "", "")).returns)
        assertEquals(R.string.change_returns, said(remove, FollowUp(returns = true))[1])
    }

    @Test
    fun aTeamTheDirectoryManagesIsNamed() {
        fun sync(team: String) = PendingAction.SyncTeam(team, "Ops", true, emptyList(), emptyList())
        for (change in listOf(takeOut, delete)) {
            assertTrue(left(change, sync("team-ops")).directoryTeam)
            assertFalse(left(change, sync("team-dev")).directoryTeam)
        }
        assertTrue(R.string.change_directory_undoes in said(takeOut, FollowUp(directoryTeam = true)))
        assertTrue(R.string.change_directory_deleted in said(delete, FollowUp(directoryTeam = true)))
    }

    @Test
    fun theStoresThatWaitAreNamedByWhoCanHelp() {
        val rotate = PendingAction.RotateEpoch("s1", 1u)
        val wrap = PendingAction.WrapKeys("s1", 1u, listOf("alice-1"))
        assertEquals(FollowUp(newKeys = team), left(remove, rotate, wrap))
        assertEquals(FollowUp(handOut = team), left(remove, wrap, wrap))
        assertEquals(FollowUp(withoutAdmin = team), left(remove, rotate, view = view(own("alice", StoreRoleKind.READER))))
        assertEquals("a store the view lacks", FollowUp(newKeys = listOf("s9")), left(remove, PendingAction.RotateEpoch("s9", 1u)))
        assertEquals(listOf(R.string.change_recorded, R.string.change_new_keys, R.string.change_run_actions), said(remove, FollowUp(newKeys = team)))
        assertEquals(listOf(R.string.change_recorded, R.string.change_hand_out, R.string.change_run_actions), said(remove, FollowUp(handOut = team)))
        assertEquals(listOf(R.string.change_recorded, R.string.change_orphaned), said(remove, FollowUp(withoutAdmin = team)))
    }

    @Test
    fun anEmptyListProvesNothingToSomebodyWhoIsNoAdmin() {
        val lowered = view(members = listOf(member("alice"), member("bob", OrgRole.ADMIN)))
        assertEquals(FollowUp(), left(remove))
        assertEquals(FollowUp(complete = false), left(role("alice", RoleChoice.MEMBER), view = lowered))
        assertEquals(listOf(R.string.change_recorded, R.string.change_left_nothing), said(remove, FollowUp()))
        assertEquals(listOf(R.string.change_recorded, R.string.change_left_hidden), said(remove, FollowUp(complete = false)))
        assertEquals(listOf(R.string.change_recorded, R.string.change_left_unknown), said(remove, null))
    }
}
