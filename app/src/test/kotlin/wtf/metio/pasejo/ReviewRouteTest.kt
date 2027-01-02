// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.ReviewDecision

/** Opening, reading and leaving the access reviews, deciding in one and opening another. */
class ReviewRouteTest {
    private val device = FakeDevice()
    private val env = FakeEnvironment(device).apply { time = 600 }
    private val model = MainModel(env).also { env.redraw = it::render }
    private val bob = GrantHolder.User("user-bob")

    private val list get() = model.ui.route as Route.Reviews
    private val shown get() = model.ui.route as Route.Review
    private val form get() = model.ui.route as Route.OpenReview

    private fun organization() {
        model.render()
        env.finishAll()
        model.openOrganization()
        env.finishAll()
    }

    private fun reviews() {
        organization()
        model.openReviews()
        env.finishAll()
    }

    private fun filled() {
        reviews()
        model.startReview()
        model.chooseReviewStore("s1")
        model.toggleReviewer("user-bob")
        model.chooseReviewDay(0)
    }

    @Test
    fun openingLoadsOnceInsideARequestAndSavesTheState() {
        organization()
        val saves = env.saves
        model.openReviews()
        assertEquals(Route.Reviews(null, loading = true, problem = null), model.ui.route)
        assertEquals(0, device.reviewLoads)
        env.finishAll()
        assertEquals(1, device.reviewLoads)
        assertTrue(device.outsideCalls.none { it == "reviews" || it == "adminView" })
        assertEquals(saves + 1, env.saves)
        assertEquals(reviewBoardOf(listOf(reviewView()), orgView(), mapOf(teamStore.id to teamStore.label), "device-1", 600), list.board)
        assertTrue(model.ui.navigable)
        model.render()
        assertTrue(env.queue.isEmpty())
    }

    @Test
    fun theReviewsOpenOnlyFromTheOrganization() {
        model.render()
        env.finishAll()
        model.openReviews()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun refreshKeepsTheListWhileLoadingAndAFailureIsNotRetried() {
        reviews()
        val first = list.board
        device.reviewsError = MobileException.Network("down")
        model.refreshReviews()
        assertEquals(Route.Reviews(first, loading = true, problem = null), model.ui.route)
        env.finishAll()
        assertEquals(first, list.board)
        assertNotNull(list.problem)
        model.render()
        assertTrue(env.queue.isEmpty())

        device.reviewsError = null
        device.reviewViews = emptyList()
        model.refreshReviews()
        env.finishAll()
        assertEquals(3, device.reviewLoads)
        assertNull(list.problem)
        assertTrue(list.board!!.reviews.isEmpty())
    }

    @Test
    fun backLeadsFromAReviewAndTheFormToTheListAndOnToTheOrganization() {
        reviews()
        model.showReview("review-1")
        assertEquals("review-1", shown.row.review)
        model.back()
        assertTrue(model.ui.route is Route.Reviews)
        model.startReview()
        assertTrue(model.ui.route is Route.OpenReview)
        model.back()
        assertTrue(model.ui.route is Route.Reviews)
        model.back()
        assertTrue(model.ui.route is Route.Organization)
        assertTrue((model.ui.route as Route.Organization).controls)
        assertEquals(1, device.reviewLoads)
        model.back()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun theFormNeedsAStoreTheUserMayReview() {
        device.adminView = orgView().copy(stores = emptyList())
        reviews()
        model.startReview()
        assertTrue(model.ui.route is Route.Reviews)
    }

    @Test
    fun theOnlyStoreComesChosen() {
        device.adminView = orgView().run { copy(stores = stores.take(1)) }
        reviews()
        model.startReview()
        assertEquals(ReviewDraft(store = "s1"), form.draft)
    }

    @Test
    fun anUnfinishedDraftSendsNothing() {
        reviews()
        model.startReview()
        model.submitReview()
        env.finishAll()
        assertTrue(device.openedReviews.isEmpty())
        assertEquals(env.text(R.string.review_problem_store), form.problem)
        model.chooseReviewStore("s1")
        assertNull(form.problem)
    }

    @Test
    fun aReviewerIsChosenAndLeftOut() {
        filled()
        assertEquals(setOf("user-bob"), form.draft.reviewers)
        model.toggleReviewer("user-bob")
        assertTrue(form.draft.reviewers.isEmpty())
    }

    @Test
    fun anOpenedReviewShowsAndJoinsTheList() {
        filled()
        model.submitReview()
        assertTrue(form.sending)
        model.submitReview()
        env.finishAll()
        assertEquals(listOf(Triple("s1", listOf("user-bob"), dueOf(0).toULong())), device.openedReviews)
        assertEquals("review-2", shown.row.review)
        assertEquals(env.text(R.string.review_opened), shown.notice)
        assertTrue(device.outsideCalls.none { it == "openReview" })
        model.back()
        assertEquals(setOf("review-1", "review-2"), list.board!!.reviews.map { it.review }.toSet())
        assertEquals(1, device.reviewLoads)
    }

    @Test
    fun aRefusedReviewKeepsTheDraft() {
        filled()
        val draft = form.draft
        device.reviewRefusal = MobileException.Refused("no")
        model.submitReview()
        env.finishAll()
        assertEquals(draft, form.draft)
        assertFalse(form.sending)
        assertEquals(env.text(R.string.review_open_refused, "no"), form.problem)
    }

    @Test
    fun aLostAnswerSaysThatTheReviewMayBeOpen() {
        filled()
        val lost = MobileException.Network("down")
        device.reviewRefusal = lost
        model.submitReview()
        env.finishAll()
        assertEquals(env.text(R.string.review_maybe_opened, env.describe(lost)), form.problem)
    }

    @Test
    fun aReviewOpenedDuringALockIsNotOfferedForOpeningAgain() {
        filled()
        model.submitReview()
        env.lock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Locked)
        model.unlock()
        env.finishAll()
        assertEquals("review-2", shown.row.review)
        assertEquals(1, device.openedReviews.size)
    }

    @Test
    fun goingBackWhileAReviewOpensEndsOnTheList() {
        filled()
        model.submitReview()
        model.back()
        env.finishAll()
        assertEquals(2, list.board!!.reviews.size)
    }

    @Test
    fun aDecisionReplacesTheReviewAndARevokeSaysThatTheGrantStays() {
        reviews()
        model.showReview("review-1")
        model.decide("review-1", bob, ReviewDecision.REVOKE)
        assertTrue(shown.sending)
        env.finishAll()
        assertEquals(listOf(Triple<String, GrantHolder, ReviewDecision>("review-1", bob, ReviewDecision.REVOKE)), device.decisions)
        assertEquals(env.text(R.string.review_revoke_pending), shown.notice)
        assertTrue(shown.row.items.last().revokePending)
        assertTrue(device.outsideCalls.none { it == "decideReview" })

        model.decide("review-1", bob, ReviewDecision.KEEP)
        env.finishAll()
        assertNull(shown.notice)
        assertEquals(ReviewDecision.KEEP, shown.row.items.last().decision)
        assertEquals(1, device.reviewLoads)
    }

    @Test
    fun noDecisionIsSentForOnesOwnGrantOrTheChoiceThatStandsAlready() {
        reviews()
        model.showReview("review-1")
        model.decide("review-1", GrantHolder.Team("team-ops"), ReviewDecision.KEEP)
        model.decide("review-1", bob, ReviewDecision.KEEP)
        env.finishAll()
        model.decide("review-1", bob, ReviewDecision.KEEP)
        env.finishAll()
        assertEquals(1, device.decisions.size)
    }

    @Test
    fun aFailedDecisionSaysWhyAndChangesNothing() {
        reviews()
        model.showReview("review-1")
        val before = shown.row
        device.reviewRefusal = MobileException.NotFound()
        model.decide("review-1", bob, ReviewDecision.KEEP)
        env.finishAll()
        assertEquals(env.text(R.string.review_gone), shown.problem)
        device.reviewRefusal = MobileException.Refused("own access")
        model.decide("review-1", bob, ReviewDecision.KEEP)
        env.finishAll()
        assertEquals(env.text(R.string.review_decide_refused, "own access"), shown.problem)
        assertEquals(before, shown.row)
    }

    @Test
    fun aLockDropsTheReviewsAndTheNextUnlockReadsThemAfresh() {
        reviews()
        model.showReview("review-1")
        env.lock()
        model.render()
        assertTrue(model.ui.route is Route.Locked)
        env.finishAll()
        model.unlock()
        while (model.ui.route is Route.Locked) env.finish()
        assertEquals(Route.Reviews(null, loading = true, problem = null), model.ui.route)
        env.finishAll()
        assertEquals("review-1", shown.row.review)
        assertEquals(2, device.reviewLoads)
    }

    @Test
    fun aResultFromBeforeALockNeverShows() {
        organization()
        model.openReviews()
        env.lock()
        device.unlocked = true
        env.opened()
        env.finish()
        assertEquals(Route.Reviews(null, loading = true, problem = null), model.ui.route)
        env.finishAll()
        assertEquals(2, device.reviewLoads)
    }

    @Test
    fun aReviewTheServerNoLongerListsLeadsBackToTheList() {
        reviews()
        model.showReview("review-1")
        env.lock()
        model.render()
        env.finishAll()
        device.reviewViews = emptyList()
        model.unlock()
        env.finishAll()
        assertTrue(model.ui.route is Route.Reviews)
        model.back()
        env.finishAll()
        assertTrue(model.ui.route is Route.Organization)
    }

    @Test
    fun theFormSurvivesALock() {
        filled()
        val draft = form.draft
        env.lock()
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        assertEquals(draft, form.draft)
    }

    @Test
    fun theSessionEndingLeadsToTheStoresScreen() {
        val device = FakeDevice()
        val env = FakeEnvironment(device, StoreFile("file-1", "content://personal", "Personal"))
        env.documents["content://personal"] = "mail=pw"
        env.periodOpen = false
        device.unlocked = false
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        model.unlock()
        env.finishAll()
        model.openOrganization()
        env.finishAll()
        model.openReviews()
        env.finishAll()
        assertTrue(model.ui.route is Route.Reviews)
        device.signedIn = false
        model.render()
        assertTrue(model.ui.route is Route.Stores)
    }

    @Test
    fun resetClosesTheReviews() {
        reviews()
        model.reset()
        env.finishAll()
        env.device = FakeDevice()
        model.render()
        env.finishAll()
        assertTrue(model.ui.route is Route.Stores)
    }
}
