// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.text.DateFormat
import java.util.Date
import java.util.TimeZone
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.GrantView
import wtf.metio.pasejo.core.OrgAdminView
import wtf.metio.pasejo.core.ReviewDecision
import wtf.metio.pasejo.core.ReviewItemView
import wtf.metio.pasejo.core.ReviewView
import wtf.metio.pasejo.core.StoreRoleKind
import wtf.metio.pasejo.core.UserName

/** The access reviews the server shows this phone's user, and what a review they open may name. */
data class ReviewBoard(
    val reviews: List<ReviewRow>,
    /** The stores the user may open a review of, which is none for most people. */
    val openable: List<StoreChoice>,
    val reviewers: List<ReviewerChoice>,
    /** The ID of this phone's user, or `null` while the organization lists no such device. */
    val you: String?,
)

/** How far a review got. The server takes decisions after the due time too, so an overdue review stays open to them. */
enum class ReviewState { OPEN, OVERDUE, COMPLETE }

/**
 * A review with every ID resolved to a name. [storeLabel] is the store's
 * short ID while the phone holds no keys to it ([storeOpen] false), and
 * [storeGone] marks a store the organization no longer lists. [youReview]
 * says that this phone's user is one of its [reviewers]. Times are in
 * milliseconds since the epoch.
 */
data class ReviewRow(
    val review: String,
    val store: String,
    val storeLabel: String,
    val storeOpen: Boolean,
    val storeGone: Boolean,
    val reviewers: List<String>,
    val youReview: Boolean,
    val due: Long,
    val created: Long,
    val createdBy: String,
    val state: ReviewState,
    val items: List<ReviewItemRow>,
) {
    val decided: Int get() = items.count { it.decision != null }
    val total: Int get() = items.size

    /** How many grants still need a decision this phone's user may make. */
    val waitingForYou: Int get() = items.count { it.decidable && it.decision == null }
}

/**
 * A grant under review. Nobody decides on [yours], a grant the user holds
 * alone or through a team, and nothing is left to decide on one that is
 * [gone] from the store. A decided grant stays [decidable], since the
 * server lets a later decision replace an earlier one.
 */
data class ReviewItemRow(
    val holder: GrantHolder,
    /** The ID of the user or team holding the grant. */
    val key: String,
    val name: String,
    val team: Boolean,
    val role: StoreRoleKind,
    val decision: ReviewDecision?,
    val decidedBy: String?,
    val yours: Boolean,
    val gone: Boolean,
    val decidable: Boolean,
) {
    /** Whether the grant was revoked here while the store still has it. */
    val revokePending: Boolean get() = decision == ReviewDecision.REVOKE && !gone
}

data class StoreChoice(val store: String, val label: String, val open: Boolean)

data class ReviewerChoice(val user: String, val name: String, val email: String, val you: Boolean)

/** What a review to open holds so far; [day] is the start in UTC of the last day for decisions. */
data class ReviewDraft(val store: String? = null, val reviewers: Set<String> = emptySet(), val day: Long? = null) {
    /** The draft without what `board` no longer offers. */
    fun within(board: ReviewBoard): ReviewDraft = copy(
        store = store?.takeIf { id -> board.openable.any { it.store == id } },
        reviewers = reviewers.filter { id -> board.reviewers.any { it.user == id } }.toSet(),
    )
}

private const val DAY = 86_400_000L

/** The start in UTC of the day `now` falls on. */
fun utcDayOf(now: Long): Long = Math.floorDiv(now, DAY) * DAY

/** When a review ends whose last day is `utcDay`: at the next midnight in UTC, as the command line has it. */
fun dueOf(utcDay: Long): Long = utcDay + DAY

/** The last day before `due`, in UTC, as the person's locale writes a date. */
fun dueDay(due: Long): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(due - 1))

/** What is missing before `draft` can be opened at `now`, the first thing only; `null` when nothing is. */
fun reviewDraftProblem(draft: ReviewDraft, now: Long): Int? = when {
    draft.store == null -> R.string.review_problem_store
    draft.reviewers.isEmpty() -> R.string.review_problem_reviewer
    draft.day == null || draft.day < utcDayOf(now) -> R.string.review_problem_day
    else -> null
}

private fun UserName.shown(): String = name.ifEmpty { email }.ifEmpty { shortId(user) }

private val GrantHolder.id: String
    get() = when (this) {
        is GrantHolder.User -> user
        is GrantHolder.Team -> team
    }

/**
 * Shapes the reviews for their screens, the unfinished ones by due time and
 * then the complete ones, newest first. What the user may do mirrors the
 * server's rules, so the screens offer nothing it refuses. The arguments
 * besides `reviews` are those of [organizationOf].
 */
fun reviewBoardOf(reviews: List<ReviewView>, view: OrgAdminView, labels: Map<String, String>, self: String, now: Long): ReviewBoard {
    val org = organizationOf(view, labels, self, now)
    val you = org.members.firstOrNull { it.you }?.user
    val yourTeams = org.teams.filter { it.you }.map { it.team }.toSet()
    val stores = org.stores.associateBy { it.store }

    fun item(review: ReviewView, item: ReviewItemView, youReview: Boolean): ReviewItemRow {
        val team = item.holder is GrantHolder.Team
        val id = item.holder.id
        val store = stores[review.store]
        val yours = if (team) id in yourTeams else id == you
        val gone = store != null && store.grants.none { it.id == id && it.team == team }
        return ReviewItemRow(
            holder = item.holder,
            key = id,
            name = item.holderName.ifEmpty { shortId(id) },
            team = team,
            role = item.role,
            decision = item.decision,
            decidedBy = item.decidedBy?.shown(),
            yours = yours,
            gone = gone || store == null,
            decidable = youReview && !yours && !gone && store != null,
        )
    }

    fun row(review: ReviewView): ReviewRow {
        val youReview = you != null && review.reviewers.any { it.user == you }
        val due = review.due.millis()
        return ReviewRow(
            review = review.review,
            store = review.store,
            storeLabel = labels[review.store] ?: shortId(review.store),
            storeOpen = review.store in labels,
            storeGone = review.store !in stores,
            reviewers = review.reviewers.map { it.shown() },
            youReview = youReview,
            due = due,
            created = review.created.millis(),
            createdBy = review.createdBy.shown(),
            state = when {
                review.complete -> ReviewState.COMPLETE
                due <= now -> ReviewState.OVERDUE
                else -> ReviewState.OPEN
            },
            items = review.items.map { item(review, it, youReview) },
        )
    }

    val (complete, unfinished) = reviews.map(::row).partition { it.state == ReviewState.COMPLETE }
    return ReviewBoard(
        reviews = unfinished.sortedBy { it.due } + complete.sortedByDescending { it.created },
        openable = org.stores
            .filter { store -> org.admin || store.grants.any { it.you && !it.expired && it.role == StoreRoleKind.ADMIN } }
            .map { StoreChoice(it.store, it.label, it.open) },
        reviewers = org.members.filter { !it.machine }.map { ReviewerChoice(it.user, it.name, it.email, it.you) },
        you = you,
    )
}

/**
 * The organization with the grants `opened` lists and this view lacks. The
 * server lists every grant of the store in a review it has just opened, so
 * these were made after the view was read.
 */
fun OrgAdminView.withGrantsOf(opened: ReviewView): OrgAdminView = copy(
    stores = stores.map { store ->
        if (store.store != opened.store) return@map store
        val known = store.grants.map { it.holder }.toSet()
        store.copy(grants = store.grants + opened.items.filter { it.holder !in known }.map { GrantView(it.holder, it.role, null) })
    },
)
