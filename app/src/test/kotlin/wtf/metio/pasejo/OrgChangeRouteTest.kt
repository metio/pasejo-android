// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.ChangeOutcome
import wtf.metio.pasejo.core.MemberView
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.PendingAction
import wtf.metio.pasejo.core.ProposalView
import wtf.metio.pasejo.core.RoleChoice

/** Changing roles and teams from the organization's screens: who may, what is signed, and where the answer goes. */
class OrgChangeRouteTest {
    private val promote = OrgChange.SetRole("user-bob", RoleChoice.APPROVER)
    private val remove = OrgChange.SetRole("user-bob", RoleChoice.REMOVE)
    private val create = OrgChange.CreateTeam("Dev")
    private val add = OrgChange.SetTeamMember("team-ops", "user-bob", member = true)
    private val delete = OrgChange.DeleteTeam("team-ops")

    private class Screen(val model: MainModel, val env: FakeEnvironment, val device: FakeDevice) {
        val org get() = model.ui.route as Route.Organization
        val team get() = model.ui.route as Route.OrgTeam
        val result get() = env.orgReport?.result

        fun change(change: OrgChange) {
            model.changeOrg(requireNotNull(model.review(change)) { "$change cannot be made" })
        }
    }

    /** The organization screen of Alice's phone, read once. */
    private fun screen(prepare: FakeDevice.() -> Unit = {}): Screen {
        val device = FakeDevice().apply(prepare)
        val env = FakeEnvironment(device)
        env.time = 600
        val model = MainModel(env)
        env.redraw = model::render
        model.openOrganization()
        env.finishAll()
        return Screen(model, env, device)
    }

    private fun twoAdmins(device: FakeDevice) {
        val view = orgView()
        device.adminView = view.copy(
            settings = view.settings.copy(twoAdmin = true),
            members = view.members.map { it.copy(role = OrgRole.ADMIN) },
            devices = view.devices.map { it.copy(paper = false) },
        )
    }

    @Test
    fun onlyAnAdminOnlineWithAFreshLoadSeesControls() {
        assertTrue(screen().org.controls)
        val member = screen { adminView = orgView().let { it.copy(members = it.members.map { member -> member.copy(role = OrgRole.MEMBER) }) } }
        assertFalse(member.org.controls)
        assertNull(member.model.review(promote))
        assertFalse(screen { offline = true }.org.controls)
        val failing = screen()
        failing.device.adminViewError = MobileException.Network("down")
        failing.model.refreshOrganization()
        assertFalse("while loading", failing.org.controls)
        failing.env.finishAll()
        assertNotNull(failing.org.org)
        assertFalse("after a failed load", failing.org.controls)
        failing.model.openTeam("team-ops")
        assertTrue(failing.model.ui.route is Route.Organization)
    }

    @Test
    fun theWaitingChangesAreAskedForByAdminsAndMayStayUnknown() {
        val waiting = listOf(ProposalView("p", "org.settings", "device-2", "", 1u))
        assertEquals(1, screen { this.waiting = waiting }.org.org?.waitingProposals)
        val failing = screen { proposalsError = MobileException.Network("down") }
        assertNull(failing.org.org?.waitingProposals)
        assertNull(failing.org.problem)
        assertTrue(failing.org.controls)
    }

    @Test
    fun aChangeIsAuthenticatedSentOnceInsideARequestAndSaved() {
        val screen = screen()
        val saves = screen.env.saves
        screen.change(promote)
        assertEquals(1, screen.env.confirmations)
        assertEquals(ChangeResult.Running, screen.org.report?.result)
        assertFalse(screen.org.controls)
        assertTrue(screen.org.loading)
        assertEquals(emptyList<OrgChange>(), screen.device.orgChanges)
        screen.env.finishAll()
        assertEquals(listOf<OrgChange>(promote), screen.device.orgChanges)
        assertEquals(emptyList<String>(), screen.device.outsideCalls.filter { it in setOf("adminView", "administerOrg", "pendingActions", "proposals", "offline") })
        assertEquals(saves + 1, screen.env.saves)
        assertEquals(ChangeResult.Recorded(FollowUp()), screen.org.report?.result)
        assertEquals(OrgRole.APPROVER, screen.org.org?.members?.last()?.role)
        assertTrue(screen.org.controls)
        assertTrue("the change read the organization already", screen.env.queue.isEmpty())
    }

    @Test
    fun onlyAnEmptyTeamIsCreatedWithoutAnAuthentication() {
        val created = screen()
        created.change(create)
        created.env.finishAll()
        assertEquals(0, created.env.confirmations)
        assertTrue(created.org.org!!.teams.any { it.name == "Dev" })
        for (change in listOf(promote, remove, add, delete)) {
            val screen = screen()
            screen.change(change)
            screen.env.finishAll()
            assertEquals("$change", 1, screen.env.confirmations)
            assertEquals(listOf(change), screen.device.orgChanges)
        }
    }

    @Test
    fun aClosedPromptLeavesEverythingAndAFailedOneSaysSo() {
        val screen = screen()
        screen.env.confirmation = Result.failure(AuthenticationCancelled("cancelled"))
        screen.change(promote)
        assertTrue(screen.env.queue.isEmpty())
        assertNull(screen.env.orgReport)
        assertTrue(screen.org.controls)
        screen.env.confirmation = Result.failure(SecurityException("locked out"))
        screen.change(promote)
        assertTrue(screen.env.queue.isEmpty())
        assertEquals(ChangeResult.Failed(Phrase(R.string.error_unexpected)), screen.org.report?.result)
        assertEquals(emptyList<OrgChange>(), screen.device.orgChanges)
    }

    @Test
    fun anAnswerForAScreenThatChangedSignsNothing() {
        /** Opens the prompt for `change`, runs `meanwhile`, authenticates and returns what was sent. */
        fun sent(change: OrgChange, open: Screen.() -> Unit = {}, meanwhile: Screen.() -> Unit): List<OrgChange> {
            val screen = screen()
            screen.open()
            screen.env.confirmation = null
            screen.change(change)
            screen.meanwhile()
            screen.env.prompts.removeFirst()(Result.success(Unit))
            screen.env.finishAll()
            return screen.device.orgChanges
        }
        assertEquals("nothing happened", listOf<OrgChange>(promote), sent(promote) {})
        assertEquals("a lock", emptyList<OrgChange>(), sent(promote) { env.lock() })
        assertEquals("a lock and another screen's unlock", emptyList<OrgChange>(), sent(promote) {
            env.lock()
            device.unlocked = true
            env.opened()
        })
        assertEquals("the screen left", emptyList<OrgChange>(), sent(promote) { model.back() })
        assertEquals("the team left", emptyList<OrgChange>(), sent(delete, { model.openTeam("team-ops") }) { model.back() })
        assertEquals("another request", emptyList<OrgChange>(), sent(promote) { model.refreshOrganization() })
    }

    @Test
    fun aChangeConfirmedOnAnOutdatedScreenIsNotSigned() {
        /** Confirms `change` after the organization became `view` elsewhere. */
        fun outdated(change: OrgChange, prepare: FakeDevice.() -> Unit = {}, elsewhere: FakeDevice.() -> Unit): Screen {
            val screen = screen(prepare)
            screen.device.elsewhere()
            screen.change(change)
            screen.env.finishAll()
            assertEquals(emptyList<OrgChange>(), screen.device.orgChanges)
            assertEquals(ChangeResult.Stale, screen.result)
            return screen
        }
        // A role given to somebody removed meanwhile would admit them again.
        val gone = outdated(promote) { adminView = adminView.with(remove) }
        assertEquals(listOf("user-alice"), gone.org.org?.members?.map { it.user })
        outdated(promote) { adminView = adminView.with(OrgChange.SetRole("user-bob", RoleChoice.AUDITOR)) }
        outdated(delete) { adminView = adminView.copy(stores = emptyList()) }
        outdated(create) { adminView = adminView.with(create) }
        outdated(promote) { adminView = adminView.with(OrgChange.SetRole("user-alice", RoleChoice.MEMBER)) }
        outdated(remove, ::twoAdmins) { adminView = adminView.copy(members = adminView.members + MemberView("user-carol", OrgRole.ADMIN, "", "", false, emptyList(), emptyList(), null), devices = adminView.devices + adminView.devices.last().copy(device = "device-9", user = "user-carol")) }
    }

    @Test
    fun aWaitingChangeThatAppearsMeanwhileDoesNotStopTheChange() {
        val screen = screen()
        screen.device.waiting = listOf(ProposalView("p", "org.settings", "device-2", "", 1u))
        screen.change(promote)
        screen.env.finishAll()
        assertTrue(screen.result is ChangeResult.Recorded)
    }

    @Test
    fun aChangeNobodyCanCoSignIsNeverSent() {
        val screen = screen { adminView = orgView().let { it.copy(settings = it.settings.copy(twoAdmin = true)) } }
        screen.change(OrgChange.SetRole("user-bob", RoleChoice.ADMIN))
        screen.env.finishAll()
        assertEquals(0, screen.env.confirmations)
        assertEquals(emptyList<OrgChange>(), screen.device.orgChanges)
    }

    @Test
    fun aSecondAdminsChangeIsProposed() {
        val screen = screen(::twoAdmins)
        screen.device.changeOutcome = ChangeOutcome.Proposed("p-new")
        screen.change(remove)
        screen.env.finishAll()
        assertEquals(ChangeResult.Proposed, screen.result)
        assertEquals(2, screen.org.org?.members?.size)
        assertEquals(1, screen.org.org?.waitingProposals)
    }

    @Test
    fun withoutTheListOfProposalsNoProposalIsMade() {
        val screen = screen(::twoAdmins)
        screen.device.proposalsError = MobileException.Network("down")
        screen.change(remove)
        screen.env.finishAll()
        assertEquals(emptyList<OrgChange>(), screen.device.orgChanges)
        assertTrue(screen.result is ChangeResult.Failed)
    }

    @Test
    fun theAnswerSurvivesALockBackAndANewActivity() {
        val locked = screen()
        locked.device.onAdminister = { locked.env.lock() }
        locked.change(promote)
        locked.env.finishAll()
        assertTrue(locked.model.ui.route is Route.Locked)
        locked.model.unlock()
        locked.env.finishAll()
        assertTrue(locked.org.report?.result is ChangeResult.Recorded)

        val left = screen()
        left.change(promote)
        left.model.back()
        left.env.finishAll()
        assertTrue((left.model.ui.route as Route.Stores).report?.result is ChangeResult.Recorded)

        val recreated = screen()
        recreated.change(promote)
        val next = MainModel(recreated.env)
        recreated.env.redraw = next::render
        next.render()
        recreated.env.finishAll()
        assertTrue((next.ui.route as Route.Stores).report?.result is ChangeResult.Recorded)
        assertEquals(1, recreated.device.orgChanges.size)
    }

    @Test
    fun aLostAnswerIsSettledFromTheOrganization() {
        val lost = MobileException.Network("lost")
        val recorded = screen { administerError = lost; answerLost = true }
        recorded.change(promote)
        recorded.env.finishAll()
        assertEquals(ChangeResult.Recorded(FollowUp()), recorded.result)

        val notMade = screen { administerError = lost }
        notMade.change(promote)
        notMade.env.finishAll()
        assertEquals(ChangeResult.NotMade, notMade.result)
        assertTrue(notMade.org.controls)

        val proposed = screen(::twoAdmins)
        proposed.device.waiting = listOf(ProposalView("p-old", "member.role", "device-1", "", 1u))
        proposed.device.changeOutcome = ChangeOutcome.Proposed("p-new")
        proposed.device.administerError = lost
        proposed.device.answerLost = true
        proposed.change(remove)
        proposed.env.finishAll()
        assertEquals(ChangeResult.Proposed, proposed.result)
        for (screen in listOf(recorded, notMade, proposed)) assertEquals(1, screen.device.orgChanges.size)
    }

    @Test
    fun anUnsettledChangeHidesTheControlsUntilALoadSettlesIt() {
        val screen = screen()
        screen.device.administerError = MobileException.Network("lost")
        screen.device.answerLost = true
        screen.device.onAdminister = { screen.device.adminViewError = MobileException.Network("down") }
        screen.change(promote)
        screen.env.finishAll()
        assertEquals(ChangeResult.Unknown, screen.org.report?.result)
        assertFalse(screen.org.controls)
        screen.model.dismissReport()
        assertEquals("it cannot be put away", ChangeResult.Unknown, screen.result)

        screen.device.adminViewError = null
        screen.device.actions = listOf(PendingAction.WrapKeys("s1", 1u, listOf("device-1")))
        screen.model.refreshOrganization()
        screen.env.finishAll()
        assertEquals(ChangeResult.Recorded(FollowUp(handOut = listOf("Team"))), screen.org.report?.result)
        assertTrue(screen.org.controls)
        assertEquals(1, screen.device.orgChanges.size)
        screen.model.dismissReport()
        assertNull(screen.org.report)
    }

    @Test
    fun aRefusalGivesTheReasonAndReadsTheOrganizationAgain() {
        val screen = screen { administerError = MobileException.Refused("last admin") }
        val views = screen.device.adminViews
        screen.change(promote)
        screen.env.finishAll()
        assertEquals(ChangeResult.Failed(Phrase(R.string.change_refused, listOf("last admin"))), screen.org.report?.result)
        assertEquals("before and after the change", views + 2, screen.device.adminViews)
    }

    @Test
    fun aRefusalStaysUnknownUntilALoadSettlesIt() {
        val reason = ChangeResult.Failed(Phrase(R.string.change_refused, listOf("502 Bad Gateway")))
        for (made in listOf(true, false)) {
            val screen = screen { administerError = MobileException.Refused("502 Bad Gateway"); answerLost = made }
            screen.device.onAdminister = { screen.device.adminViewError = MobileException.Network("down") }
            screen.change(remove)
            screen.env.finishAll()
            assertEquals(ChangeResult.Unknown, screen.result)
            assertFalse(screen.org.controls)

            screen.device.adminViewError = null
            screen.device.actions = listOf(PendingAction.WrapKeys("s1", 1u, listOf("device-1")))
            screen.model.refreshOrganization()
            screen.env.finishAll()
            assertEquals(if (made) ChangeResult.Recorded(FollowUp(handOut = listOf("Team"))) else reason, screen.org.report?.result)
            assertTrue(screen.org.controls)
            assertEquals(1, screen.device.orgChanges.size)
        }
    }

    @Test
    fun aRefusalThatNeedsASecondAdminStaysUnknownWithoutTheProposals() {
        val reason = ChangeResult.Failed(Phrase(R.string.change_refused, listOf("504 Gateway Timeout")))
        for (made in listOf(true, false)) {
            val screen = screen(::twoAdmins)
            screen.device.changeOutcome = ChangeOutcome.Proposed("p-new")
            screen.device.administerError = MobileException.Refused("504 Gateway Timeout")
            screen.device.answerLost = made
            screen.device.onAdminister = { screen.device.proposalsError = MobileException.Network("down") }
            screen.change(remove)
            screen.env.finishAll()
            assertEquals(ChangeResult.Unknown, screen.result)
            assertFalse(screen.org.controls)

            screen.device.proposalsError = null
            screen.model.refreshOrganization()
            screen.env.finishAll()
            assertEquals(if (made) ChangeResult.Proposed else reason, screen.result)
            assertEquals(1, screen.device.orgChanges.size)
        }
    }

    @Test
    fun aFollowUpTheServerDoesNotGiveIsUnknownAndTheChangeRecorded() {
        val screen = screen { actionsError = MobileException.Network("down") }
        screen.change(remove)
        screen.env.finishAll()
        assertEquals(ChangeResult.Recorded(null), screen.org.report?.result)
    }

    @Test
    fun loweringTheOwnRoleTakesTheControlsAway() {
        val screen = screen { twoAdmins(this); adminView = adminView.copy(settings = adminView.settings.copy(twoAdmin = false)) }
        screen.change(OrgChange.SetRole("user-alice", RoleChoice.MEMBER))
        screen.env.finishAll()
        assertFalse(screen.org.controls)
        assertEquals(ChangeResult.Recorded(FollowUp(complete = false)), screen.org.report?.result)
    }

    @Test
    fun aTeamOpensOnTopOfTheOrganizationAndLeavesWithALockOrItsEnd() {
        val screen = screen()
        screen.model.openTeam("team-ops")
        assertEquals("Ops", screen.team.team.name)
        assertEquals(listOf("user-bob"), screen.team.candidates.map { it.user })
        assertTrue(screen.model.ui.navigable)
        screen.change(add)
        assertTrue("a change keeps the team in front", screen.team.loading)
        screen.env.finishAll()
        assertEquals(listOf("user-alice", "user-bob"), screen.team.team.memberIds)
        screen.model.refreshOrganization()
        screen.env.finishAll()
        assertEquals("Ops", screen.team.team.name)
        screen.model.back()
        assertTrue(screen.org.controls)

        screen.model.openTeam("team-ops")
        screen.env.lock()
        screen.model.render()
        screen.env.finishAll()
        screen.model.unlock()
        screen.env.finishAll()
        assertNotNull("the lock closed the team", screen.org.org)

        screen.model.openTeam("team-ops")
        screen.change(delete)
        screen.env.finishAll()
        assertEquals(emptyList<OrgTeam>(), screen.org.org?.teams)
    }

    @Test
    fun theSettingsTakeNoChangeOfRolesAndTeams() {
        val screen = screen()
        val review = requireNotNull(screen.model.review(promote))
        screen.env.confirmation = null
        screen.model.changeOrg(review)
        screen.model.openSettings()
        screen.env.finishAll()
        assertTrue(screen.model.ui.route is Route.OrganizationSettings)
        assertNull(screen.model.review(promote))
        screen.model.openTeam("team-ops")
        screen.model.changeOrg(review)
        screen.env.prompts.removeFirst()(Result.success(Unit))
        screen.env.finishAll()
        assertEquals(emptyList<OrgChange>(), screen.device.orgChanges)
        assertTrue(screen.model.ui.route is Route.OrganizationSettings)
        screen.model.back()
        assertTrue(screen.org.controls)
        assertTrue("the prompt answered on the settings is spent", screen.env.prompts.isEmpty())
    }

    @Test
    fun aTeamDeletedElsewhereLeadsBackToTheOrganization() {
        val screen = screen()
        screen.model.openTeam("team-ops")
        screen.device.adminView = screen.device.adminView.with(delete)
        screen.model.refreshOrganization()
        screen.env.finishAll()
        assertEquals(emptyList<OrgTeam>(), screen.org.org?.teams)
    }

    @Test
    fun aResetAndAForgottenServerDropTheReport() {
        for (drop in listOf(MainModel::reset, MainModel::forgetServer)) {
            val screen = screen()
            screen.change(promote)
            screen.env.finishAll()
            assertNotNull(screen.env.orgReport)
            drop(screen.model)
            screen.env.finishAll()
            assertNull(screen.env.orgReport)
        }
    }
}
