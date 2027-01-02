// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.DeviceApproval
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.OrgSettings
import wtf.metio.pasejo.core.ReviewDecision
import wtf.metio.pasejo.core.StoreRoleKind

/** The access reviews' screens: what a reviewer, an admin and everybody else can do on them. */
@RunWith(AndroidJUnit4::class)
class ReviewScreensUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private val bob = ReviewItemRow(
        GrantHolder.User("user-bob"), "user-bob", "Bob", team = false, StoreRoleKind.WRITER, decision = null, decidedBy = null, yours = false, gone = false, decidable = true,
    )
    private val ops = ReviewItemRow(
        GrantHolder.Team("team-ops"), "team-ops", "Ops", team = true, StoreRoleKind.READER, decision = null, decidedBy = null, yours = true, gone = false, decidable = false,
    )
    private val row = ReviewRow(
        "review-1", "s1", "Team", storeOpen = true, storeGone = false, reviewers = listOf("Alice"), youReview = true,
        due = DAY, created = 100, createdBy = "Bob", state = ReviewState.OPEN, items = listOf(ops, bob),
    )
    private val stores = listOf(StoreChoice("s1", "Team", open = true), StoreChoice("s2", "s2", open = false))
    private val reviewers = listOf(ReviewerChoice("user-alice", "Alice", "alice@example.com", you = true), ReviewerChoice("user-bob", "Bob", "", you = false))

    private fun list(board: ReviewBoard, onShow: (String) -> Unit = {}) = compose.setContent {
        PasejoTheme { ReviewsScreen(board, loading = false, problem = null, onRefresh = {}, onShow = onShow, onStart = {}, onBack = {}) }
    }

    @Test
    fun theListShowsWhatIsOverdueWaitingAndNotOpenOnThisPhone() {
        var opened: String? = null
        val overdue = row.copy(review = "review-2", storeLabel = "s2", storeOpen = false, state = ReviewState.OVERDUE, items = emptyList())
        list(ReviewBoard(listOf(overdue, row), stores, reviewers, "user-alice"), onShow = { opened = it })
        compose.onNodeWithTag("reviews-open").assertIsEnabled()
        compose.onNodeWithTag("review-overdue", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(text(R.string.organization_store_unopened), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("review-waiting", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(text(R.string.review_due, dueDay(DAY)), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("review-review-1").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("review-1", opened) }
    }

    @Test
    fun somebodyWithoutAStoreToReviewOpensNone() {
        list(ReviewBoard(emptyList(), emptyList(), reviewers, "user-bob"))
        compose.onNodeWithTag("reviews-none").assertIsDisplayed()
        compose.onNodeWithTag("reviews-open").assertDoesNotExist()
    }

    @Test
    fun aReviewerDecidesOnEveryGrantButTheirOwn() {
        var shown by mutableStateOf(row)
        var notice by mutableStateOf<String?>(null)
        val decided = mutableListOf<Pair<GrantHolder, ReviewDecision>>()
        compose.setContent {
            PasejoTheme {
                ReviewScreen(shown, problem = null, notice = notice, sending = false, onDecide = { holder, decision -> decided += holder to decision }, onBack = {})
            }
        }
        compose.onNodeWithTag("review-yours", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("decide-keep-team-ops").assertDoesNotExist()
        compose.onNodeWithTag("decide-keep-user-bob").performScrollTo().assertIsEnabled()
        compose.onNodeWithTag("decide-revoke-user-bob").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf(GrantHolder.User("user-bob") to ReviewDecision.REVOKE), decided.toList())
            shown = row.copy(items = listOf(ops, bob.copy(decision = ReviewDecision.REVOKE, decidedBy = "Alice")))
            notice = text(R.string.review_revoke_pending)
        }
        compose.onNodeWithText(text(R.string.review_revoke_pending)).assertExists()
        compose.onNodeWithTag("review-revoke-pending", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("decide-revoke-user-bob").assertIsSelected()
        compose.onNodeWithTag("decide-keep-user-bob").assertIsEnabled()
    }

    @Test
    fun nobodyElseDecides() {
        val seen = row.copy(youReview = false, items = listOf(ops, bob).map { it.copy(decidable = false) })
        compose.setContent { PasejoTheme { ReviewScreen(seen, problem = "refused", notice = null, sending = false, onDecide = { _, _ -> }, onBack = {}) } }
        compose.onNodeWithText("refused").assertExists()
        compose.onNodeWithText(text(R.string.review_not_reviewer)).assertExists()
        compose.onNodeWithTag("decide-keep-user-bob").assertDoesNotExist()
        compose.onNodeWithTag("review-yours", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aReviewOpensOnceStoreReviewerAndDayAreChosen() {
        var draft by mutableStateOf(ReviewDraft())
        var opened = 0
        val now = 1_794_787_200_000
        compose.setContent {
            PasejoTheme {
                OpenReviewScreen(
                    stores, reviewers, draft, problem = null, sending = false,
                    onStore = { draft = draft.copy(store = it) },
                    onReviewer = { draft = draft.copy(reviewers = draft.reviewers + it) },
                    onDay = { draft = draft.copy(day = it) },
                    onSubmit = { opened++ }, onBack = {}, now = now,
                )
            }
        }
        compose.onNodeWithTag("open-submit").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.review_problem_store)).assertExists()
        compose.onNodeWithTag("open-store-s2").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.review_problem_reviewer)).assertExists()
        compose.onNodeWithTag("open-reviewer-user-bob").performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.review_problem_day)).assertExists()
        compose.onNodeWithTag("open-due").performScrollTo().performClick()
        compose.onNodeWithTag("open-due-picker").assertExists()
        compose.onNodeWithTag("open-due-confirm").assertIsNotEnabled()
        compose.runOnIdle { draft = draft.copy(day = now) }
        compose.onNodeWithText(text(R.string.review_due, dueDay(dueOf(now)))).assertExists()
        compose.onNodeWithText(text(android.R.string.cancel)).performClick()
        compose.onNodeWithTag("open-submit").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
        assertEquals(ReviewDraft("s2", setOf("user-bob"), now), draft)
    }

    @Test
    fun everyMemberGetsFromTheOrganizationToTheReviews() {
        val organization = Organization(
            name = "Acme", members = emptyList(), devices = emptyList(), pending = emptyList(), trustDomains = emptyList(), workloads = emptyList(),
            teams = emptyList(), stores = emptyList(), settings = OrgSettings(DeviceApproval.MANUAL, twoAdmin = false, autoJoin = false, offlineReads = true, pqWrappings = false),
            role = null, recovery = false, classicRecovery = false, signingAdmins = emptySet(),
        )
        var opened = 0
        compose.setContent {
            PasejoTheme { OrganizationScreen(organization, loading = false, problem = null, onRefresh = {}, onSettings = {}, onBack = {}, onReviews = { opened++ }) }
        }
        compose.onNodeWithTag("organization-reviews").performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
