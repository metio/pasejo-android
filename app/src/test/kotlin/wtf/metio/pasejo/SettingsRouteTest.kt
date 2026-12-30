// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AdminRefusal
import wtf.metio.pasejo.core.ChangeOutcome
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.PolicyDenial
import wtf.metio.pasejo.core.PolicyReason
import wtf.metio.pasejo.core.PolicySource
import wtf.metio.pasejo.core.ProposalView
import wtf.metio.pasejo.core.SettingsChange
import wtf.metio.pasejo.core.SettingsNotice

/** Reading the organization's settings, and changing them through a review and an authentication. */
class SettingsRouteTest {
    private val device = FakeDevice()
    private val env = FakeEnvironment(device)
    private val model = MainModel(env)
    private val joining = SettingsDraft(autoJoin = true)

    /** The settings screen, loaded, once `prepare` set the organization up. */
    private fun open(prepare: () -> Unit = {}) {
        prepare()
        env.redraw = model::render
        env.time = 600
        model.render()
        env.finishAll()
        model.openOrganization()
        env.finishAll()
        model.openSettings()
        env.finishAll()
    }

    private fun settings() = model.ui.route as Route.OrganizationSettings
    private fun review() = model.ui.route as Route.SettingsReview

    private fun reviewed(draft: SettingsDraft = joining) {
        model.editSettings(draft)
        model.reviewSettings()
        env.finishAll()
    }

    /** Bob's role replaces Alice's, so this phone's user is no admin any more. */
    private fun demote() {
        device.adminView = device.adminView.copy(members = device.adminView.members.map { it.copy(role = OrgRole.MEMBER) })
    }

    @Test
    fun openingReadsTheOrganizationAgainWithTheWaitingChanges() {
        env.redraw = model::render
        model.render()
        model.openOrganization()
        env.finishAll()
        assertEquals(0, device.proposalsAsked)
        val saves = env.saves
        device.waiting = listOf(ProposalView("p1", "org.settings", "device-1", "Pixel", 50u))
        env.policy = device.policy
        model.openSettings()
        assertTrue(settings().loading)
        env.finishAll()
        assertEquals(2, device.adminViews)
        assertEquals(1, device.proposalsAsked)
        assertEquals(saves + 1, env.saves)
        assertTrue(device.outsideCalls.isEmpty())
        val shown = settings()
        assertFalse(shown.loading)
        assertEquals(orgView().settings, shown.org?.settings)
        assertEquals(WaitingChanges(WaitingChange("Alice", 50), total = 1), shown.waiting)
        assertEquals(policiesOf(device.policy, env.managed, offlineReads = true), shown.policies)
        assertTrue(model.ui.navigable)
        model.back()
        assertTrue(model.ui.route is Route.Organization)
        assertTrue(env.queue.isEmpty())
    }

    @Test
    fun anybodyButAnAdminOnlyReads() {
        open(::demote)
        assertFalse(requireNotNull(settings().org).admin)
        model.editSettings(joining)
        model.reviewSettings()
        model.confirmSettings()
        env.finishAll()
        assertEquals(SettingsDraft(), settings().draft)
        assertNull(settings().waiting)
        assertEquals(0, device.proposalsAsked)
        assertEquals(0, env.confirmations)
        assertTrue(device.settingsChanges.isEmpty())
    }

    @Test
    fun theSettingsShowWithoutTheWaitingChanges() {
        open { device.proposalsError = MobileException.Network("down") }
        assertNotNull(settings().org)
        assertNull(settings().problem)
        assertEquals(WaitingChanges(unknown = true), settings().waiting)
        reviewed()
        assertTrue(review().review.waiting.unknown)
    }

    @Test
    fun nothingIsSentWithoutAReviewAndAnAuthentication() {
        open()
        model.reviewSettings()
        assertTrue(env.queue.isEmpty())
        model.confirmSettings()
        assertEquals(0, env.confirmations)
        model.editSettings(joining)
        model.confirmSettings()
        assertEquals(0, env.confirmations)

        env.confirmation = Result.failure(SecurityException("cancelled"))
        device.notices = listOf(SettingsNotice.AutomaticApproval)
        model.reviewSettings()
        env.finishAll()
        val shown = review()
        assertEquals(SettingsChange(autoJoin = true), shown.review.change)
        assertEquals(device.notices, shown.review.notices)
        assertEquals(listOf(SettingsChange(autoJoin = true)), device.noticesAsked)
        model.confirmSettings()
        assertEquals(1, env.confirmations)
        assertEquals(shown, model.ui.route)
        assertTrue(env.queue.isEmpty())
        assertTrue(device.settingsChanges.isEmpty())
    }

    @Test
    fun aValueMovedBackLeavesNothingToReview() {
        open()
        model.editSettings(joining)
        model.editSettings(settings().draft.copy(autoJoin = false))
        assertEquals(SettingsDraft(), settings().draft)
        model.reviewSettings()
        assertTrue(env.queue.isEmpty())
    }

    @Test
    fun backKeepsTheDraftOnTheReviewAndDropsItOnTheSettings() {
        open()
        reviewed()
        assertTrue(model.ui.navigable)
        model.back()
        assertEquals(joining, settings().draft)
        model.back()
        assertTrue(model.ui.route is Route.Organization)
        model.openSettings()
        env.finishAll()
        assertEquals(SettingsDraft(), settings().draft)
    }

    @Test
    fun goingBackWhileTheReviewIsReadGivesItUp() {
        open()
        model.editSettings(joining)
        model.reviewSettings()
        model.back()
        env.finishAll()
        assertTrue(model.ui.route is Route.Organization)
        // Nothing of the review is left for the next step back to close.
        model.back()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun theReviewShowsWhatAnotherAdminChangedMeanwhile() {
        open()
        model.editSettings(joining)
        device.adminView = orgView().copy(settings = orgView().settings.copy(twoAdmin = true, offlineReads = false))
        model.reviewSettings()
        env.finishAll()
        val shown = review().review
        assertTrue(shown.needsSecondAdmin)
        assertTrue(shown.nobodyToCosign)
        assertEquals(device.adminView.settings, shown.current)
        assertEquals(SettingsChange(autoJoin = true), shown.change)
    }

    @Test
    fun aReviewWithNothingLeftToChangeComesBackAndSaysSo() {
        open()
        model.editSettings(joining)
        device.adminView = orgView().copy(settings = orgView().settings.copy(autoJoin = true))
        model.reviewSettings()
        env.finishAll()
        assertEquals(SettingsDraft(), settings().draft)
        assertEquals(SettingsOutcome(env.text(R.string.admin_unchanged), Tone.INFO), settings().outcome)
        assertEquals(true, settings().org?.settings?.autoJoin)
        assertTrue(device.noticesAsked.isEmpty())
    }

    @Test
    fun aReviewBySomebodyWhoIsNoAdminAnyMoreComesBackAndSaysSo() {
        open()
        model.editSettings(joining)
        demote()
        model.reviewSettings()
        env.finishAll()
        assertEquals(SettingsDraft(), settings().draft)
        assertEquals(SettingsOutcome(env.text(R.string.settings_no_longer_admin), Tone.WARNING), settings().outcome)
    }

    @Test
    fun aReviewThatCannotBeReadKeepsTheDraft() {
        open()
        model.editSettings(joining)
        device.adminViewError = MobileException.Network("down")
        model.reviewSettings()
        env.finishAll()
        assertEquals(joining, settings().draft)
        assertEquals(SettingsOutcome(env.describe(MobileException.Network("down")), Tone.ERROR), settings().outcome)
    }

    @Test
    fun aBlockedChangeIsNotSent() {
        open { device.adminView = orgView().copy(recovery = "age1classic", settings = orgView().settings.copy(pqWrappings = false)) }
        reviewed(SettingsDraft(pqWrappings = true))
        assertTrue(review().review.blocked)
        model.confirmSettings()
        assertEquals(0, env.confirmations)
        assertTrue(device.settingsChanges.isEmpty())
    }

    /** Confirms a reviewed change and returns the settings after the one reading that follows the answer. */
    private fun answered(prepare: () -> Unit): Route.OrganizationSettings {
        open()
        reviewed()
        prepare()
        val read = device.adminViews
        val saves = env.saves
        val shown = review()
        model.confirmSettings()
        assertEquals(shown.copy(sending = true), model.ui.route)
        // The answer comes back on the review, so leaving waits for it.
        model.back()
        assertEquals(shown.copy(sending = true), model.ui.route)
        env.finish()
        // The outcome waits for the values it speaks of.
        assertEquals(Triple(null, true, null), settings().run { Triple(org, loading, outcome) })
        env.finishAll()
        assertEquals(read + 1, device.adminViews)
        assertEquals(saves + 2, env.saves)
        assertEquals(listOf(SettingsChange(autoJoin = true)), device.settingsChanges)
        assertTrue(device.outsideCalls.isEmpty())
        return settings()
    }

    @Test
    fun aRecordedChangeShowsItsNewValues() {
        val shown = answered {}
        assertEquals(true, shown.org?.settings?.autoJoin)
        assertEquals(SettingsDraft(), shown.draft)
        assertEquals(SettingsOutcome(env.text(R.string.settings_recorded), Tone.INFO), shown.outcome)
        model.refreshOrganization()
        env.finishAll()
        assertNull(settings().outcome)
    }

    @Test
    fun aProposedChangeShowsTheOldValuesAndThatItWaits() {
        val shown = answered {
            device.changeOutcome = ChangeOutcome.Proposed("p1")
            device.onAdminister = { device.waiting = listOf(ProposalView("p1", "org.settings", "device-1", "Pixel", 50u)) }
        }
        assertEquals(false, shown.org?.settings?.autoJoin)
        assertEquals(SettingsDraft(), shown.draft)
        assertEquals(SettingsOutcome(env.text(R.string.settings_proposed), Tone.WARNING), shown.outcome)
        assertEquals(WaitingChange("Alice", 50), shown.waiting?.settings)
    }

    @Test
    fun anUnchangedOrganizationDropsTheDraft() {
        val shown = answered { device.administerError = MobileException.Admin(AdminRefusal.Unchanged) }
        assertEquals(SettingsDraft(), shown.draft)
        assertEquals(SettingsOutcome(env.text(R.string.admin_unchanged), Tone.INFO), shown.outcome)
    }

    private fun kept(error: Throwable, text: String = env.describe(error)) {
        val shown = answered { device.administerError = error }
        assertEquals(joining, shown.draft)
        assertEquals(SettingsOutcome(text, Tone.ERROR), shown.outcome)
    }

    @Test
    fun aRefusalKeepsTheDraft() = kept(MobileException.Refused("no"))

    @Test
    fun aPolicyRefusalKeepsTheDraftAndNamesThePolicy() =
        kept(MobileException.Policy(PolicyDenial("min_client_version", PolicyReason.Outdated("2027.1.1"), PolicySource.OPERATOR)))

    @Test
    fun anUnexpectedErrorKeepsTheDraft() = kept(IllegalStateException("odd"))

    @Test
    fun aLostConnectionSaysThatTheChangeMayBeRecorded() {
        val error = MobileException.Network("down")
        kept(error, env.text(R.string.settings_maybe_recorded, env.describe(error)))
    }

    @Test
    fun aChangeRecordedBeforeTheConnectionBrokeIsNoDraftAnyMore() {
        val shown = answered {
            device.administerError = MobileException.Network("down")
            device.onAdminister = { device.adminView = orgView().copy(settings = orgView().settings.copy(autoJoin = true)) }
        }
        assertEquals(true, shown.org?.settings?.autoJoin)
        assertEquals(SettingsDraft(), shown.draft)
    }

    @Test
    fun aRefusalOfSomebodyWhoIsNoAdminAnyMoreSaysThat() {
        val shown = answered {
            device.administerError = MobileException.Refused("the author may not make this change")
            device.onAdminister = ::demote
        }
        assertEquals(SettingsDraft(), shown.draft)
        assertEquals(SettingsOutcome(env.text(R.string.settings_no_longer_admin), Tone.WARNING), shown.outcome)
    }

    @Test
    fun valuesFromBeforeAChangeNeverShowAfterIt() {
        val shown = answered { device.onAdminister = { device.adminViewError = MobileException.Network("down") } }
        assertNull(shown.org)
        assertNotNull(shown.problem)
        assertEquals(SettingsOutcome(env.text(R.string.settings_recorded), Tone.INFO), shown.outcome)
    }

    /** Locks, unlocks and checks that the settings come back read again, with nothing of the change. */
    private fun comesBackEmpty() {
        val read = device.adminViews
        assertTrue(model.ui.route is Route.Locked)
        model.unlock()
        env.finishAll()
        assertEquals(read + 1, device.adminViews)
        assertEquals(SettingsDraft(), settings().draft)
        assertNull(settings().outcome)
        assertNotNull(settings().org)
    }

    private fun lock() {
        env.lock()
        model.render()
        env.finishAll()
    }

    @Test
    fun aLockDropsTheDraft() {
        open()
        model.editSettings(joining)
        lock()
        comesBackEmpty()
    }

    @Test
    fun aLockDropsTheReview() {
        open()
        reviewed()
        lock()
        comesBackEmpty()
    }

    @Test
    fun aLockWhileTheReviewIsReadDropsIt() {
        open()
        model.editSettings(joining)
        model.reviewSettings()
        lock()
        comesBackEmpty()
    }

    @Test
    fun anAuthenticationThatOutlastsTheUnlockSendsNothing() {
        open()
        reviewed()
        env.confirmation = null
        model.confirmSettings()
        // Another screen opens the stores again before this one draws itself.
        env.lock()
        device.unlocked = true
        env.opened()
        env.prompts.removeFirst()(Result.success(Unit))
        env.finishAll()
        assertTrue(device.settingsChanges.isEmpty())
        model.render()
        env.finishAll()
        assertEquals(SettingsDraft(), settings().draft)
    }

    @Test
    fun onlyTheFirstOfTwoAuthenticationsSends() {
        open()
        reviewed()
        env.confirmation = null
        model.confirmSettings()
        model.confirmSettings()
        env.prompts.removeFirst()(Result.success(Unit))
        env.prompts.removeFirst()(Result.success(Unit))
        env.finishAll()
        assertEquals(1, device.settingsChanges.size)
    }

    @Test
    fun aLockWhileTheChangeIsSentDropsItsAnswer() {
        open()
        reviewed()
        model.confirmSettings()
        lock()
        assertEquals(1, device.settingsChanges.size)
        comesBackEmpty()
        assertEquals(true, settings().org?.settings?.autoJoin)
    }

    @Test
    fun anAnswerFromBeforeALockNeverShowsAfterTheStoresOpenedAgain() {
        open()
        reviewed()
        model.confirmSettings()
        env.lock()
        device.unlocked = true
        env.opened()
        env.finishAll()
        assertNull(settings().outcome)
        assertEquals(true, settings().org?.settings?.autoJoin)
    }

    @Test
    fun theSessionEndingClosesTheSettings() {
        open()
        model.editSettings(joining)
        env.fileList.add(StoreFile("file-1", "content://personal", "Personal"))
        env.documents["content://personal"] = "mail=pw"
        device.signedIn = false
        model.render()
        model.unlock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
        device.signedIn = true
        device.unlocked = true
        model.openOrganization()
        env.finishAll()
        assertTrue(model.ui.route is Route.Organization)
    }
}
