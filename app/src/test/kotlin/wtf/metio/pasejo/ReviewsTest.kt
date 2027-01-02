// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.GrantView
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgAdminView
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.ReviewDecision
import wtf.metio.pasejo.core.ReviewItemView
import wtf.metio.pasejo.core.ReviewView
import wtf.metio.pasejo.core.StoreGrants
import wtf.metio.pasejo.core.StoreRoleKind
import wtf.metio.pasejo.core.UserName

/** What the access reviews' screens make of the core's views, and what they offer this phone's user. */
class ReviewsTest {
    private val bob = GrantHolder.User("user-bob")
    private val ops = GrantHolder.Team("team-ops")

    private fun board(vararg reviews: ReviewView, view: OrgAdminView = orgView(), labels: Map<String, String> = mapOf("s1" to "Team"), self: String = "device-1", now: Long = 600) =
        reviewBoardOf(reviews.toList(), view, labels, self, now)

    private fun item(holder: GrantHolder, decision: ReviewDecision? = null, name: String = "") =
        ReviewItemView(holder, name, StoreRoleKind.READER, decision, decision?.let { ALICE })

    /** The organization with Alice as a plain member and the grants of `s1` replaced by `grants`. */
    private fun asMember(vararg grants: GrantView) = orgView().run {
        copy(
            members = members.map { if (it.user == "user-alice") it.copy(role = OrgRole.MEMBER) else it },
            stores = listOf(StoreGrants("s1", 1u, grants.toList()), StoreGrants("s2", null, emptyList())),
        )
    }

    @Test
    fun aReviewerDecidesOnOthersGrantsAndNeverOnTheirOwn() {
        val alice = GrantHolder.User("user-alice")
        val view = orgView().run { copy(stores = listOf(StoreGrants("s1", 1u, listOf(ops, alice, bob).map { GrantView(it, StoreRoleKind.READER, null) }))) }
        val row = board(reviewView(items = listOf(item(ops), item(alice), item(bob))), view = view).reviews.single()
        assertTrue(row.youReview)
        assertEquals(listOf(true, true, false), row.items.map { it.yours })
        assertEquals(listOf(false, false, true), row.items.map { it.decidable })
        assertEquals(1, row.waitingForYou)
    }

    @Test
    fun nobodyButANamedReviewerDecides() {
        val row = board(reviewView(reviewers = listOf(BOB))).reviews.single()
        assertFalse(row.youReview)
        assertTrue(row.items.none { it.decidable })
        assertEquals(0, row.waitingForYou)
    }

    @Test
    fun aPhoneTheOrganizationDoesNotListDecidesAndOpensNothing() {
        val board = board(reviewView(), self = "device-unknown")
        assertNull(board.you)
        assertTrue(board.reviews.single().items.none { it.decidable })
        assertTrue(board.openable.isEmpty())
    }

    @Test
    fun aDecidedGrantStaysDecidableUntilItIsGone() {
        val items = listOf(item(bob, ReviewDecision.REVOKE), item(ops, ReviewDecision.KEEP))
        val pending = board(reviewView(items = items)).reviews.single()
        assertEquals(2, pending.decided)
        assertEquals(0, pending.waitingForYou)
        assertTrue(pending.items.first().decidable)
        assertTrue(pending.items.first().revokePending)
        assertEquals("Alice", pending.items.first().decidedBy)
        assertFalse(pending.items.last().revokePending)

        val revoked = orgView().run { copy(stores = stores.map { store -> store.copy(grants = store.grants.filter { it.holder != bob }) }) }
        val gone = board(reviewView(items = items), view = revoked).reviews.single().items.first()
        assertTrue(gone.gone)
        assertFalse(gone.decidable)
        assertFalse(gone.revokePending)
    }

    @Test
    fun aDeletedStoreLeavesNothingToDecide() {
        val row = board(reviewView(store = "store-deleted-1", items = listOf(item(bob)))).reviews.single()
        assertTrue(row.storeGone)
        assertEquals("store-de", row.storeLabel)
        assertFalse(row.items.single().decidable)
    }

    @Test
    fun aReviewIsOverdueFromItsDueTimeUnlessItIsComplete() {
        fun state(review: ReviewView, now: Long) = board(review, now = now).reviews.single().state
        val complete = reviewView(items = listOf(item(bob, ReviewDecision.KEEP)))
        assertEquals(ReviewState.OPEN, state(reviewView(), 1_999))
        assertEquals(ReviewState.OVERDUE, state(reviewView(), 2_000))
        assertEquals(ReviewState.COMPLETE, state(complete, 2_000))
        assertTrue(board(reviewView(), now = 9_000).reviews.single().items.last().decidable)
    }

    @Test
    fun unfinishedReviewsComeFirstByDueTimeThenCompleteOnesNewestFirst() {
        val done = listOf(item(bob, ReviewDecision.KEEP))
        val board = board(
            reviewView("old", created = 1u, items = done),
            reviewView("late", due = 9_000u),
            reviewView("new", created = 2u, items = done),
            reviewView("overdue", due = 10u),
        )
        assertEquals(listOf("overdue", "late", "new", "old"), board.reviews.map { it.review })
    }

    @Test
    fun namesFallBackToEmailAndShortId() {
        val nameless = UserName("user-nameless-1", "", "")
        val row = board(
            reviewView(reviewers = listOf(ALICE, BOB, nameless), items = listOf(item(bob), item(ops, name = "Ops"))),
            labels = emptyMap(),
        ).reviews.single()
        assertEquals(listOf("Alice", "bob@example.com", "user-nam"), row.reviewers)
        assertEquals("bob@example.com", row.createdBy)
        assertEquals(listOf("user-bob", "Ops"), row.items.map { it.name })
        assertEquals(listOf(false, true), row.items.map { it.team })
        assertEquals("s1", row.storeLabel)
        assertFalse(row.storeOpen)
        assertFalse(row.storeGone)
    }

    @Test
    fun anAdminOpensReviewsOfEveryStore() {
        assertEquals(listOf(StoreChoice("s1", "Team", true), StoreChoice("s2", "s2", false)), board().openable)
    }

    @Test
    fun aStoreAdminOpensReviewsOfTheirStoresOnly() {
        fun openable(vararg grants: GrantView) = board(view = asMember(*grants)).openable.map { it.store }
        val alice = GrantHolder.User("user-alice")
        assertEquals(listOf("s1"), openable(GrantView(alice, StoreRoleKind.ADMIN, null)))
        assertEquals(listOf("s1"), openable(GrantView(ops, StoreRoleKind.ADMIN, 601u)))
        assertEquals(emptyList<String>(), openable(GrantView(ops, StoreRoleKind.ADMIN, 600u)))
        assertEquals(emptyList<String>(), openable(GrantView(alice, StoreRoleKind.WRITER, null), GrantView(bob, StoreRoleKind.ADMIN, null)))
    }

    @Test
    fun peopleReviewAndMachinesDoNot() {
        val view = orgView().run { copy(members = members.map { if (it.user == "user-bob") it.copy(machine = true) else it }) }
        assertEquals(listOf(ReviewerChoice("user-alice", "Alice", "alice@example.com", you = true)), board(view = view).reviewers)
        assertEquals(listOf("user-alice", "user-bob"), board().reviewers.map { it.user })
    }

    @Test
    fun aDraftLosesWhatTheOrganizationNoLongerOffers() {
        val draft = ReviewDraft("s1", setOf("user-alice", "user-gone"), 0)
        assertEquals(ReviewDraft("s1", setOf("user-alice"), 0), draft.within(board()))
        assertEquals(ReviewDraft(null, setOf("user-alice"), 0), draft.copy(store = "s3").within(board()))
    }

    @Test
    fun aReviewEndsAtTheNextMidnightInUtc() {
        // The values the command line computes for 1970-01-01 and 2026-11-16.
        assertEquals(86_400_000, dueOf(0))
        assertEquals(1_794_873_600_000, dueOf(1_794_787_200_000))
        assertEquals(dueDay(dueOf(0)), dueDay(1))
    }

    @Test
    fun aDraftNeedsAStoreAReviewerAndADayFromTodayOn() {
        val now = 1_794_787_200_000 + 3_600_000
        val today = utcDayOf(now)
        assertEquals(1_794_787_200_000, today)
        val draft = ReviewDraft("s1", setOf("user-bob"), today)
        assertNull(reviewDraftProblem(draft, now))
        assertEquals(R.string.review_problem_store, reviewDraftProblem(ReviewDraft(), now))
        assertEquals(R.string.review_problem_reviewer, reviewDraftProblem(draft.copy(reviewers = emptySet()), now))
        assertEquals(R.string.review_problem_day, reviewDraftProblem(draft.copy(day = null), now))
        assertEquals(R.string.review_problem_day, reviewDraftProblem(draft.copy(day = today - 1), now))
    }

    @Test
    fun aRefusalNamesItsOperation() {
        val refused = MobileException.Refused("no")
        assertEquals(Phrase(R.string.review_open_refused, listOf("no")), reviewErrorText(R.string.review_open_refused, refused))
        assertEquals(Phrase(R.string.review_gone), reviewErrorText(R.string.review_decide_refused, MobileException.NotFound()))
        assertNull(reviewErrorText(R.string.review_open_refused, MobileException.Network("down")))
    }
}
