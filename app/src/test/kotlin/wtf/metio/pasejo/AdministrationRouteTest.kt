// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.PlanRefusal

/** The administration's screens: who reaches them, what they ask the server for, and what becomes of a secret shown once. */
class AdministrationRouteTest {
    private class Screen(val model: MainModel, val env: FakeEnvironment, val device: FakeDevice) {
        val route get() = model.ui.route
        val invitations get() = route as Route.Invitations
        val webhook get() = route as Route.Webhook
        val revealed get() = route as Route.Revealed
        val zeroed get() = device.answered.last().all { it == 0.toByte() }

        fun ask(action: AdminAction) {
            model.askAdmin(action)
            env.finishAll()
        }

        fun confirm(action: AdminAction) {
            model.askAdmin(action)
            model.confirmAdmin()
            env.finishAll()
        }

        fun unlock() {
            env.finishAll()
            model.unlock()
            env.finishAll()
        }
    }

    private fun screen(section: AdminSection? = AdminSection.INVITATIONS, prepare: FakeDevice.() -> Unit = {}): Screen {
        val device = FakeDevice().apply(prepare)
        val env = FakeEnvironment(device)
        val model = MainModel(env)
        env.redraw = model::render
        model.openOrganization()
        env.finishAll()
        if (section != null) {
            model.openAdmin(section)
            env.finishAll()
        }
        return Screen(model, env, device)
    }

    private fun demote(device: FakeDevice) {
        device.adminView = orgView().let { it.copy(members = it.members.map { member -> member.copy(role = OrgRole.MEMBER) }) }
    }

    @Test
    fun onlyAnAdminOpensASection() {
        val member = screen(prepare = ::demote)
        assertTrue(member.route is Route.Organization)
        assertEquals(emptyList<String>(), member.device.adminCalls)
        assertTrue(screen(AdminSection.INVITATIONS).route is Route.Invitations)
        assertTrue(screen(AdminSection.SCIM).route is Route.ScimTokens)
        assertTrue(screen(AdminSection.WEBHOOK).route is Route.Webhook)
    }

    @Test
    fun aSectionIsListedOnceInsideARequest() {
        val screen = screen()
        screen.model.render()
        screen.env.finishAll()
        assertEquals(listOf("invitations"), screen.device.adminCalls)
        assertEquals(emptyList<String>(), screen.device.outsideCalls)
        assertEquals(emptyList<InvitationRow>(), screen.invitations.rows)
        assertTrue(screen.model.ui.navigable)
        screen.model.back()
        assertTrue(screen.route is Route.Organization)
        screen.model.back()
        assertTrue(screen.route is Route.Stores)
    }

    @Test
    fun aFailedLoadKeepsTheRowsAndWaitsForTheAdmin() {
        val screen = screen()
        screen.ask(AdminAction.CreateInvitation)
        screen.model.kept()
        screen.env.finishAll()
        screen.device.adminError = MobileException.Network("down")
        screen.model.refreshAdmin()
        screen.env.finishAll()
        assertNotNull(screen.invitations.problem)
        assertEquals(1, screen.invitations.rows?.size)
        val calls = screen.device.adminCalls.size
        screen.model.render()
        screen.env.finishAll()
        assertEquals(calls, screen.device.adminCalls.size)
    }

    @Test
    fun aCreatedInvitationIsShownUntilItIsKept() {
        val screen = screen()
        val saves = screen.env.saves
        screen.ask(AdminAction.CreateInvitation)
        assertEquals(saves + 1, screen.env.saves)
        val revealed = screen.revealed
        assertEquals(screen.device.answered.single().decodeToString(), revealed.value)
        assertEquals("invitation-1" to 700L, revealed.id to revealed.expires)
        assertTrue(revealed.copyAllowed)
        assertEquals(emptyList<String>(), screen.device.outsideCalls)
        screen.model.back()
        screen.model.hide()
        screen.model.render()
        assertEquals(revealed, screen.route)
        screen.model.shareRevealed()
        assertEquals(listOf(revealed.share), screen.env.shared)
        assertTrue(revealed.share.orEmpty().contains("--fingerprint \"$FINGERPRINT\" --invitation ${revealed.value}"))
        screen.model.kept()
        screen.env.finishAll()
        assertTrue(screen.zeroed)
        assertEquals(listOf("invitation-1"), screen.invitations.rows?.map { it.id })
        assertNull(screen.invitations.lost)
    }

    @Test
    fun aNewActivityShowsTheSecretAgain() {
        val screen = screen()
        screen.ask(AdminAction.CreateInvitation)
        val next = MainModel(screen.env)
        screen.env.redraw = next::render
        next.render()
        assertEquals(screen.route, next.ui.route)
        next.kept()
        screen.env.finishAll()
        assertEquals(1, (next.ui.route as Route.Invitations).rows?.size)
    }

    @Test
    fun anAnswerReachesTheActivityThatCameMeanwhile() {
        val screen = screen()
        screen.model.askAdmin(AdminAction.CreateInvitation)
        val next = MainModel(screen.env)
        screen.env.redraw = next::render
        next.render()
        screen.env.finishAll()
        assertTrue(next.ui.route is Route.Revealed)
    }

    @Test
    fun aLockNobodySeesTakesTheSecretAndSaysSo() {
        val screen = screen()
        screen.ask(AdminAction.CreateInvitation)
        screen.env.lock()
        assertTrue(screen.zeroed)
        screen.model.render()
        assertTrue(screen.route is Route.Locked)
        screen.unlock()
        val lost = LostSecret(SecretKind.INVITATION, "invitation-1")
        assertEquals(lost, screen.invitations.lost)
        screen.confirm(AdminAction.RevokeInvitation("invitation-1"))
        assertNull(screen.invitations.lost)
        assertNull(screen.invitations.message)
    }

    @Test
    fun theLostNoticeCanBeDismissed() {
        val screen = screen(AdminSection.SCIM)
        screen.ask(AdminAction.CreateScimToken)
        screen.env.lock()
        screen.model.render()
        screen.unlock()
        assertEquals(LostSecret(SecretKind.SCIM_TOKEN, "scim-1"), (screen.route as Route.ScimTokens).lost)
        screen.model.dismissLost()
        assertNull((screen.route as Route.ScimTokens).lost)
    }

    @Test
    fun aLockDuringTheRequestLosesTheSecret() {
        val screen = screen()
        screen.device.onAdmin = { if (screen.env.locks == 0) screen.env.lock() }
        screen.ask(AdminAction.CreateInvitation)
        assertTrue(screen.zeroed)
        assertTrue(screen.route is Route.Locked)
        screen.device.onAdmin = {}
        screen.unlock()
        assertEquals("invitation-1", screen.invitations.lost?.id)
    }

    @Test
    fun anAnswerForAReplacedDeviceIsZeroedAndShownNowhere() {
        val screen = screen()
        screen.device.onAdmin = {
            screen.env.forgetServer()
            screen.env.device = FakeDevice()
        }
        screen.ask(AdminAction.CreateInvitation)
        assertTrue(screen.zeroed)
        assertEquals(AdminPhase.Closed, screen.env.adminDesk.phase)
        assertFalse(screen.route is Route.Revealed)
    }

    @Test
    fun theOrganizationShortensHowLongACopyStays() {
        val screen = screen(AdminSection.SCIM) { policy = policy.copy(clipboardClearSeconds = 7u) }
        screen.ask(AdminAction.CreateScimToken)
        screen.model.copyRevealed()
        assertEquals(listOf(7), screen.env.clearSeconds)
    }

    @Test
    fun aFailedSaveStillShowsTheSecret() {
        val device = FakeDevice()
        val env = object : FakeEnvironment(device) {
            var broken = false
            override fun save() = if (broken) throw java.io.IOException("full") else super.save()
        }
        val model = MainModel(env)
        env.redraw = model::render
        model.openOrganization()
        env.finishAll()
        model.openAdmin(AdminSection.INVITATIONS)
        env.finishAll()
        env.broken = true
        model.askAdmin(AdminAction.CreateInvitation)
        env.finishAll()
        assertTrue(model.ui.route is Route.Revealed)
    }

    @Test
    fun aLostAnswerListsTheSectionAgain() {
        val screen = screen()
        screen.device.onAdmin = { screen.device.adminAnswerLost = MobileException.Network("down").takeIf { screen.device.adminCalls.last() == "createInvitation" } }
        screen.ask(AdminAction.CreateInvitation)
        assertEquals(Tone.ERROR, screen.invitations.message?.tone)
        assertEquals(1, screen.invitations.rows?.size)
    }

    @Test
    fun anEndedSessionTakesTheSecretAndAResetTheNotice() {
        val screen = screen()
        screen.ask(AdminAction.CreateInvitation)
        screen.device.signedIn = false
        screen.model.render()
        assertTrue(screen.route is Route.SignIn)
        assertTrue(screen.zeroed)
        assertEquals("invitation-1", (screen.env.adminDesk.phase as AdminPhase.Listing).lost?.id)
        screen.model.reset()
        screen.env.finishAll()
        assertEquals(AdminPhase.Closed, screen.env.adminDesk.phase)
    }

    @Test
    fun withoutPermissionNothingLeavesTheScreen() {
        val managed = screen()
        managed.env.managed = ManagedConfig(allowCopy = false)
        managed.ask(AdminAction.CreateInvitation)
        val policy = screen { copyRefusal = MobileException.Refused("no") }
        policy.ask(AdminAction.CreateInvitation)
        for (screen in listOf(managed, policy)) {
            assertFalse(screen.revealed.copyAllowed)
            assertNull(screen.revealed.share)
            screen.model.copyRevealed()
            screen.model.shareRevealed()
            assertEquals(emptyList<String>(), screen.env.copied + screen.env.shared)
        }
        val changed = screen()
        changed.ask(AdminAction.CreateInvitation)
        changed.env.managed = ManagedConfig(allowCopy = false)
        changed.model.copyRevealed()
        changed.model.shareRevealed()
        assertEquals(emptyList<String>(), changed.env.copied + changed.env.shared)
    }

    @Test
    fun aCopyIsClearedAndOnlyAnInvitationIsShared() {
        for ((section, action) in listOf(AdminSection.SCIM to AdminAction.CreateScimToken, AdminSection.WEBHOOK to AdminAction.SetWebhook("https://example.com/hook"))) {
            val screen = screen(section)
            screen.ask(action)
            assertNull(screen.revealed.share)
            screen.model.shareRevealed()
            assertEquals(emptyList<String>(), screen.env.shared)
            screen.model.copyRevealed()
            assertEquals(listOf(screen.revealed.value), screen.env.copied)
            assertEquals(listOf(screen.env.managed.clipboardSeconds()), screen.env.clearSeconds)
        }
    }

    @Test
    fun aRefusedActionSaysWhy() {
        val screen = screen()
        screen.device.onAdmin = { screen.device.adminError = MobileException.Plan(PlanRefusal.LIMIT).takeIf { screen.device.adminCalls.last() == "createInvitation" } }
        screen.ask(AdminAction.CreateInvitation)
        assertEquals(AdminMessage(screen.env.text(R.string.invitation_plan_limit), Tone.ERROR), screen.invitations.message)
        screen.confirm(AdminAction.RevokeInvitation("gone"))
        assertEquals(screen.env.text(R.string.invitation_revoke_gone), screen.invitations.message?.text)
    }

    @Test
    fun theWebhookIsSetRotatedAndRemoved() {
        val screen = screen(AdminSection.WEBHOOK)
        screen.ask(AdminAction.SetWebhook("http://example.com"))
        assertEquals(screen.env.text(R.string.webhook_url_invalid), screen.webhook.message?.text)
        assertEquals(listOf("webhook"), screen.device.adminCalls)
        screen.ask(AdminAction.SetWebhook(" https://example.com/hook "))
        assertEquals(SecretKind.WEBHOOK_SECRET, screen.revealed.kind)
        screen.model.kept()
        screen.env.finishAll()
        assertEquals("https://example.com/hook", screen.webhook.content?.webhook?.url)
        screen.ask(AdminAction.SetWebhook("https://example.com/other"))
        assertEquals(screen.env.text(R.string.webhook_saved), screen.webhook.message?.text)
        screen.confirm(AdminAction.RotateWebhook)
        assertEquals(screen.device.answered.last().decodeToString(), screen.revealed.value)
        screen.model.kept()
        screen.env.finishAll()
        screen.confirm(AdminAction.RemoveWebhook)
        assertNotNull(screen.webhook.content)
        assertNull(screen.webhook.content?.webhook)
        screen.confirm(AdminAction.RotateWebhook)
        assertEquals(screen.env.text(R.string.webhook_gone), screen.webhook.message?.text)
    }

    @Test
    fun anAddressTheServerRefusesIsNamedAndNothingIsSet() {
        val screen = screen(AdminSection.WEBHOOK)
        screen.device.onAdmin = { screen.device.adminError = MobileException.Refused("bad").takeIf { screen.device.adminCalls.last() == "setWebhook" } }
        screen.ask(AdminAction.SetWebhook("https://10.0.0.1/"))
        assertEquals(screen.env.text(R.string.webhook_url_refused), screen.webhook.message?.text)
        assertNotNull(screen.webhook.content)
        assertNull(screen.webhook.content?.webhook)
    }

    @Test
    fun aServerWithoutTheseRoutesIsAskedOncePerOpening() {
        val screen = screen(section = null) { adminError = MobileException.Refused("unavailable") }
        screen.model.openAdmin(AdminSection.INVITATIONS)
        screen.env.finishAll()
        assertNotNull(screen.invitations.problem)
        screen.model.render()
        screen.env.finishAll()
        assertEquals(listOf("invitations"), screen.device.adminCalls)
    }

    @Test
    fun aQuestionAnsweredWithNoSendsNothing() {
        val screen = screen()
        val calls = screen.device.adminCalls.toList()
        screen.ask(AdminAction.RevokeInvitation("i"))
        assertEquals(AdminAction.RevokeInvitation("i"), screen.invitations.confirm)
        screen.model.dismissAdmin()
        assertNull(screen.invitations.confirm)
        screen.ask(AdminAction.RevokeInvitation("i"))
        screen.model.back()
        assertNull(screen.invitations.confirm)
        screen.model.confirmAdmin()
        screen.env.finishAll()
        assertEquals(calls, screen.device.adminCalls)
    }

    @Test
    fun aLostRoleClosesTheSection() {
        val screen = screen()
        demote(screen.device)
        screen.device.adminError = MobileException.Refused("admins only")
        screen.model.refreshAdmin()
        screen.env.finishAll()
        assertTrue(screen.route is Route.Organization)
        assertEquals(AdminPhase.Closed, screen.env.adminDesk.phase)
    }

    @Test
    fun aLostRoleLeavesTheSecretInFront() {
        val screen = screen()
        screen.ask(AdminAction.CreateInvitation)
        demote(screen.device)
        screen.model.render()
        assertTrue(screen.route is Route.Revealed)
        screen.env.lock()
        screen.model.render()
        screen.unlock()
        assertTrue(screen.route is Route.Organization)
    }

    @Test
    fun aLockDropsTheLists() {
        val screen = screen()
        screen.env.lock()
        screen.model.render()
        screen.unlock()
        assertEquals(listOf("invitations", "invitations"), screen.device.adminCalls)
    }
}
