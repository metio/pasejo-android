// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AuditFailure
import wtf.metio.pasejo.core.AuditRefusal
import wtf.metio.pasejo.core.AuditVerification
import wtf.metio.pasejo.core.MobileException

/** Opening, paging, verifying and leaving the audit screen. */
class AuditRouteTest {
    private val personal = StoreFile("file-1", "content://personal", "Personal")
    private val device = FakeDevice()

    private fun environment(device: FakeDevice?, vararg files: StoreFile) = FakeEnvironment(device, *files).apply {
        files.forEach { documents[it.uri] = "mail=pw" }
        if (files.isNotEmpty()) lock()
    }

    private fun FakeEnvironment.model() = MainModel(this).also {
        redraw = it::render
        it.render()
        finishAll()
    }

    private val env = environment(device)
    private val model = env.model()

    private val shown get() = model.ui.route as Route.Audit
    private val rows get() = shown.chain.pages.events?.rows.orEmpty().map { it.seq }
    private val offered get() = (model.ui.route as Route.Stores).audit

    private fun open() {
        model.openAudit()
        env.finishAll()
    }

    private fun verify() {
        model.verifyAudit()
        env.finishVerifications()
        env.finishAll()
    }

    private val tampered = Result.failure<AuditVerification>(MobileException.AuditFailed(AuditFailure.CHAIN, "altered"))

    @Test
    fun theStoresScreenOffersTheTrailsOnlyOfASignedInAndJoinedDevice() {
        assertTrue(offered)
        for (other in listOf(null, FakeDevice().apply { signedIn = false }, FakeDevice().apply { organization = null; joinError = MobileException.NotFound() })) {
            val env = environment(other, personal)
            val model = env.model()
            model.unlock()
            env.finishAll()
            assertFalse("$other", (model.ui.route as Route.Stores).audit)
        }
    }

    @Test
    fun openingReadsThePeriodsAndTheFirstPageInOneRequestAndSavesTheState() {
        val saves = env.saves
        model.openAudit()
        assertTrue(shown.chain.pages is AuditPages.Reading)
        assertEquals(1, env.queue.size)
        env.finishAll()
        assertEquals(listOf(1L, 2L, 3L), rows)
        assertEquals(listOf(OfflinePeriod(100, 200)), shown.chain.pages.events?.periods)
        assertEquals(saves + 1, env.saves)
        assertTrue(device.outsideCalls.none { it == "auditPage" || it == "offlineReadPeriods" })
        assertTrue(model.ui.navigable)
        model.render()
        assertTrue(env.queue.isEmpty())
    }

    @Test
    fun showMoreAppendsTheNextPageUntilTheEnd() {
        device.trails[AuditTab.ORGANIZATION] = trail(150)
        open()
        assertEquals(100L, shown.chain.pages.events?.next)
        model.moreAudit()
        assertEquals(100, rows.size)
        env.finishAll()
        assertEquals((1L..150L).toList(), rows)
        assertNull(shown.chain.pages.events?.next)
        assertEquals(listOf(OfflinePeriod(100, 200)), shown.chain.pages.events?.periods)
        assertEquals(1, device.periodReads)
        model.moreAudit()
        assertTrue(env.queue.isEmpty())
        assertEquals(listOf(AuditTab.ORGANIZATION to 0L, AuditTab.ORGANIZATION to 100L), device.auditReads)
    }

    @Test
    fun theAccountsTrailIsReadOnceWhenItComesToTheFront() {
        open()
        model.selectAudit(AuditTab.ACCOUNT)
        env.finishAll()
        assertEquals(listOf(1L, 2L), rows)
        assertEquals(emptyList<OfflinePeriod>(), shown.chain.pages.events?.periods)
        model.selectAudit(AuditTab.ORGANIZATION)
        model.selectAudit(AuditTab.ACCOUNT)
        env.finishAll()
        assertEquals(listOf(AuditTab.ORGANIZATION to 0L, AuditTab.ACCOUNT to 0L), device.auditReads)
    }

    @Test
    fun theNewestEventsNeedAVerificationThatSaidWhereTheTrailEnds() {
        device.trails[AuditTab.ORGANIZATION] = trail(250)
        device.verifications[AuditTab.ORGANIZATION] = Result.success(AuditVerification(250u, 1u, 0u, 250u, null, null))
        open()
        model.newestAudit()
        assertTrue(env.queue.isEmpty())
        verify()
        model.newestAudit()
        env.finishAll()
        assertEquals((151L..250L).toList(), rows)
        assertEquals(listOf(OfflinePeriod(100, 200)), shown.chain.pages.events?.periods)
        model.refreshAudit()
        env.finishAll()
        assertEquals((1L..100L).toList(), rows)
    }

    @Test
    fun theOfflineReadPeriodsComeWithTheFirstEventsThatShow() {
        for (next in listOf(MainModel::newestAudit, MainModel::retryAudit)) {
            val device = FakeDevice().apply {
                trails[AuditTab.ORGANIZATION] = trail(250)
                verifications[AuditTab.ORGANIZATION] = Result.success(AuditVerification(250u, 1u, 0u, 250u, null, null))
                auditErrors[AuditTab.ORGANIZATION] = MobileException.Network("down")
            }
            val env = environment(device)
            val model = env.model()
            fun chain() = (model.ui.route as Route.Audit).chain
            model.openAudit()
            env.finishAll()
            assertNull(chain().pages.events)
            model.verifyAudit()
            env.finishVerifications()
            // The trail is longer than a page, so neither read starts at its first event.
            model.newestAudit()
            env.finishAll()
            assertEquals(AuditRead(150), (chain().pages as AuditPages.Failed).read)
            device.auditErrors.clear()
            next(model)
            env.finishAll()
            assertEquals(listOf(OfflinePeriod(100, 200)), chain().pages.events?.periods)
        }
    }

    @Test
    fun aServerWithoutTrailsSaysSoOnBothTabsAndOffersNoVerification() {
        AuditTab.entries.forEach { device.auditErrors[it] = MobileException.Audit(AuditRefusal.NOT_OFFERED) }
        open()
        for (tab in AuditTab.entries) {
            model.selectAudit(tab)
            env.finishAll()
            assertEquals(AuditPages.Unavailable(AuditUnavailable.NOT_OFFERED), shown.chain.pages)
            assertFalse(shown.chain.verifiable)
            model.verifyAudit()
        }
        assertTrue(env.verifications.isEmpty())
    }

    @Test
    fun aMemberWithoutARoleStillReadsTheirOwnTrail() {
        device.auditErrors[AuditTab.ORGANIZATION] = MobileException.Audit(AuditRefusal.NOT_PERMITTED)
        open()
        assertEquals(AuditPages.Unavailable(AuditUnavailable.NOT_PERMITTED), shown.chain.pages)
        model.selectAudit(AuditTab.ACCOUNT)
        env.finishAll()
        assertEquals(listOf(1L, 2L), rows)
    }

    @Test
    fun aFailedPageKeepsTheEventsAndIsRepeatedOnlyWhenAsked() {
        device.trails[AuditTab.ORGANIZATION] = trail(150)
        open()
        device.auditErrors[AuditTab.ORGANIZATION] = MobileException.Network("down")
        model.moreAudit()
        env.finishAll()
        assertEquals(AuditRead(100, append = true), (shown.chain.pages as AuditPages.Failed).read)
        assertEquals(100, rows.size)
        model.render()
        assertTrue(env.queue.isEmpty())
        device.auditErrors.clear()
        model.retryAudit()
        env.finishAll()
        assertEquals(150, rows.size)
    }

    @Test
    fun aVerificationHoldsUpNothing() {
        open()
        model.verifyAudit()
        assertTrue(shown.chain.check is AuditCheck.Running)
        assertFalse(model.working)
        model.verifyAudit()
        assertEquals(1, env.verifications.size)

        model.back()
        model.openStore(teamStore)
        assertTrue(model.ui.route is Route.Entries)
        model.reveal(teamStore, "mail")
        env.finishAll()
        val value = model.ui.value
        assertTrue(value is Shown.Value)
        val saves = env.saves
        env.finishVerifications()
        // The answer redraws no other screen, whose value would hide.
        assertEquals(value, model.ui.value)
        assertEquals(listOf(AuditTab.ORGANIZATION), device.verified)
        assertEquals(saves + 1, env.saves)
        assertEquals("{\"audit\":1}", env.saved)

        model.back()
        open()
        assertEquals(AuditCheck.Verified(AuditSummary(3, 1, 1, 3, 7, 2)), shown.chain.check)
    }

    @Test
    fun aVerificationStartsWhileAPageLoads() {
        model.openAudit()
        model.verifyAudit()
        assertTrue(shown.chain.check is AuditCheck.Running)
        env.finishVerifications()
        env.finishAll()
        assertTrue(shown.chain.check is AuditCheck.Verified)
        assertEquals(listOf(1L, 2L, 3L), rows)
    }

    @Test
    fun anUnexpectedErrorOfAVerificationReachesTheLog() {
        val error = IllegalStateException("broken")
        device.verifications[AuditTab.ORGANIZATION] = Result.failure(error)
        open()
        verify()
        assertEquals(AuditCheck.Interrupted(Phrase(R.string.error_unexpected)), shown.chain.check)
        assertEquals(listOf<Throwable>(error), env.phrased)
    }

    @Test
    fun aFailedVerificationStaysThroughAnOutageAndTheReturnToTheScreen() {
        device.verifications[AuditTab.ORGANIZATION] = tampered
        open()
        verify()
        val failed = shown.chain.check
        assertEquals(AuditCheck.Untrusted(Phrase(R.string.audit_failed, listOf(Phrase(R.string.audit_failed_chain)))), failed)
        device.verifications[AuditTab.ORGANIZATION] = Result.failure(MobileException.Network("down"))
        verify()
        assertEquals(failed, shown.chain.check)
        model.back()
        open()
        assertEquals(failed, shown.chain.check)
        assertEquals(AuditCheck.NotRun, shown.account.check)
    }

    /** The model of the activity that replaces the one of [model], with the audit screen opened again. */
    private fun recreated(): MainModel {
        val next = MainModel(env)
        model.leave()
        env.redraw = next::render
        next.render()
        env.finishAll()
        next.openAudit()
        env.finishAll()
        return next
    }

    private val MainModel.check get() = (ui.route as Route.Audit).chain.check

    @Test
    fun leavingTheScreenAndComingBackShowsTheVerificationStillRunning() {
        open()
        model.verifyAudit()
        model.back()
        open()
        assertTrue(shown.chain.check is AuditCheck.Running)
        assertFalse(shown.chain.verifiable)
        env.finishVerifications()
        env.finishAll()
        assertTrue(shown.chain.check is AuditCheck.Verified)
    }

    @Test
    fun aFailedVerificationOutlivesTheActivity() {
        device.verifications[AuditTab.ORGANIZATION] = tampered
        open()
        verify()
        val failed = shown.chain.check
        assertTrue(failed is AuditCheck.Untrusted)
        assertEquals(failed, recreated().check)
    }

    @Test
    fun aVerificationThatOutlivesTheActivityAnswersTheNextOne() {
        device.verifications[AuditTab.ORGANIZATION] = tampered
        open()
        model.verifyAudit()
        val next = recreated()
        assertTrue(next.check is AuditCheck.Running)
        next.verifyAudit()
        env.finishVerifications()
        env.finishAll()
        assertTrue(next.check is AuditCheck.Untrusted)
        assertEquals(listOf(AuditTab.ORGANIZATION), device.verified)
    }

    @Test
    fun aLockDropsTheEventsAndKeepsTheAnswerOfAVerification() {
        open()
        model.verifyAudit()
        model.lock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Locked)
        env.finishVerifications()
        assertTrue(model.ui.route is Route.Locked)
        model.unlock()
        while (model.ui.route is Route.Locked) env.finish()
        assertNull(shown.chain.pages.events)
        assertTrue(shown.chain.check is AuditCheck.Verified)
        env.finishAll()
        assertEquals(2, device.auditReads.size)
    }

    @Test
    fun aPageFromBeforeALockNeverShows() {
        model.openAudit()
        env.lock()
        device.unlocked = true
        env.opened()
        device.trails[AuditTab.ORGANIZATION] = trail(1)
        env.finish()
        assertNull(shown.chain.pages.events)
        env.finishAll()
        assertEquals(listOf(1L), rows)
        assertEquals(2, device.auditReads.size)
    }

    @Test
    fun anAnswerForAForgottenDeviceIsDropped() {
        open()
        model.verifyAudit()
        model.forgetServer()
        env.finishAll()
        env.device = FakeDevice()
        model.render()
        env.finishAll()
        open()
        env.finishVerifications()
        env.finishAll()
        assertEquals(AuditCheck.NotRun, shown.chain.check)
    }

    @Test
    fun theSessionEndingLeadsToTheStoresAndForgetsTheTrails() {
        val env = environment(device, personal)
        val model = env.model()
        model.unlock()
        env.finishAll()
        model.openAudit()
        env.finishAll()
        model.verifyAudit()
        device.signedIn = false
        model.render()
        assertTrue(model.ui.route is Route.Stores)
        device.signedIn = true
        env.finishVerifications()
        model.openAudit()
        env.finishAll()
        assertEquals(AuditCheck.NotRun, (model.ui.route as Route.Audit).chain.check)
    }

    @Test
    fun backAndResetLeaveTheScreen() {
        open()
        model.back()
        assertTrue(offered)
        open()
        assertEquals(2, device.auditReads.size)
        model.reset()
        env.finishAll()
        assertEquals(Route.Welcome, model.ui.route)
        env.device = FakeDevice()
        model.render()
        env.finishAll()
        assertNotNull(model.ui.route as? Route.Stores)
    }
}
