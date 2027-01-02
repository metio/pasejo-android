// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneOffset
import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.ReviewDecision

/** The access reviews this phone's user sees, and the way to open one for those who may. */
@Composable
fun ReviewsScreen(
    board: ReviewBoard?,
    loading: Boolean,
    problem: String?,
    onRefresh: () -> Unit,
    onShow: (String) -> Unit,
    onStart: () -> Unit,
    onBack: () -> Unit,
) = Page(
    title = stringResource(R.string.reviews_title),
    onBack = onBack,
    actions = { RefreshAction(loading, onRefresh, tag = "reviews-refresh") },
) {
    LoadState(board != null, loading, problem, onRefresh, reading = R.string.reviews_reading)
    if (board == null) return@Page
    if (board.openable.isNotEmpty()) {
        Button(onClick = onStart, enabled = !loading, modifier = Modifier.fillMaxWidth().testTag("reviews-open")) {
            Text(stringResource(R.string.reviews_open_action))
        }
    }
    if (board.reviews.isEmpty()) {
        Text(stringResource(R.string.reviews_none), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("reviews-none"))
    } else {
        Card(Modifier.fillMaxWidth()) {
            board.reviews.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                ListItem(
                    headlineContent = { Text(row.storeLabel) },
                    supportingContent = {
                        Column {
                            StoreNote(row)
                            DueNote(row)
                            Text(stringResource(R.string.review_progress, row.decided, row.total))
                            if (row.waitingForYou > 0) {
                                Text(
                                    stringResource(R.string.review_waiting, row.waitingForYou),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("review-waiting"),
                                )
                            }
                        }
                    },
                    leadingContent = { Monogram(row.storeLabel) },
                    modifier = Modifier.clickable(enabled = !loading) { onShow(row.review) }.testTag("review-${row.review}"),
                )
            }
        }
    }
    ReviewNote(stringResource(R.string.reviews_visibility_note))
}

/** Why a store shows its short ID instead of its label. */
@Composable
private fun StoreNote(row: ReviewRow) = when {
    row.storeGone -> Text(stringResource(R.string.review_store_gone))
    !row.storeOpen -> Text(stringResource(R.string.organization_store_unopened))
    else -> {}
}

@Composable
private fun DueNote(row: ReviewRow) = when (row.state) {
    ReviewState.COMPLETE -> Text(stringResource(R.string.review_complete))
    ReviewState.OPEN -> Text(stringResource(R.string.review_due, dueDay(row.due)))
    ReviewState.OVERDUE -> Text(
        stringResource(R.string.review_overdue, dueDay(row.due)),
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("review-overdue"),
    )
}

/** One access review with its grants; a reviewer keeps or revokes each one that is not their own access. */
@Composable
fun ReviewScreen(
    row: ReviewRow,
    problem: String?,
    notice: String?,
    sending: Boolean,
    onDecide: (GrantHolder, ReviewDecision) -> Unit,
    onBack: () -> Unit,
) = Page(title = row.storeLabel, onBack = onBack) {
    if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
    if (notice != null) Notice(notice)
    Column {
        StoreNote(row)
        DueNote(row)
        Text(stringResource(R.string.review_created, row.createdBy, dateTime(row.created)))
        Text(stringResource(R.string.review_reviewers, row.reviewers.joinToString(", ")))
    }
    if (!row.youReview) ReviewNote(stringResource(R.string.review_not_reviewer))
    if (row.items.isEmpty()) {
        Text(stringResource(R.string.organization_store_no_grants))
        return@Page
    }
    Card(Modifier.fillMaxWidth()) {
        row.items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider()
            ReviewItem(item, explainOwn = row.youReview, enabled = !sending, onDecide)
        }
    }
}

@Composable
private fun ReviewItem(item: ReviewItemRow, explainOwn: Boolean, enabled: Boolean, onDecide: (GrantHolder, ReviewDecision) -> Unit) =
    ListItem(
        headlineContent = { Text(if (item.team) stringResource(R.string.organization_grant_team, item.name) else item.name) },
        overlineContent = { Text(stringResource(storeRoleText(item.role))) },
        supportingContent = {
            Column {
                Text(stringResource(decisionText(item.decision)))
                item.decidedBy?.let { Text(stringResource(R.string.review_decided_by, it)) }
                when {
                    item.gone -> Text(stringResource(R.string.review_grant_gone))
                    item.revokePending -> Text(stringResource(R.string.review_revoke_pending_item), modifier = Modifier.testTag("review-revoke-pending"))
                }
                if (explainOwn && item.yours && !item.gone) Text(stringResource(R.string.review_yours), modifier = Modifier.testTag("review-yours"))
                if (item.decidable) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DecisionChip(item, ReviewDecision.KEEP, "decide-keep", enabled, onDecide)
                        DecisionChip(item, ReviewDecision.REVOKE, "decide-revoke", enabled, onDecide)
                    }
                }
            }
        },
        modifier = Modifier.testTag("review-item-${item.key}"),
    )

@Composable
private fun DecisionChip(item: ReviewItemRow, decision: ReviewDecision, tag: String, enabled: Boolean, onDecide: (GrantHolder, ReviewDecision) -> Unit) =
    FilterChip(
        selected = item.decision == decision,
        onClick = { onDecide(item.holder, decision) },
        label = { Text(stringResource(decisionText(decision))) },
        enabled = enabled,
        modifier = Modifier.testTag("$tag-${item.key}"),
    )

private fun decisionText(decision: ReviewDecision?): Int = when (decision) {
    ReviewDecision.KEEP -> R.string.review_keep
    ReviewDecision.REVOKE -> R.string.review_revoke
    null -> R.string.review_pending
}

/**
 * Opens a review of every grant a store has: the store, the reviewers and
 * the last day for decisions. [now] decides which days are still ahead.
 */
@Composable
fun OpenReviewScreen(
    stores: List<StoreChoice>,
    reviewers: List<ReviewerChoice>,
    draft: ReviewDraft,
    problem: String?,
    sending: Boolean,
    onStore: (String) -> Unit,
    onReviewer: (String) -> Unit,
    onDay: (Long) -> Unit,
    onSubmit: () -> Unit,
    onBack: () -> Unit,
    now: Long = System.currentTimeMillis(),
) = Page(title = stringResource(R.string.reviews_open_action), onBack = onBack) {
    SectionTitle(stringResource(R.string.review_open_store))
    Card(Modifier.fillMaxWidth().selectableGroup()) {
        stores.forEach { store ->
            ListItem(
                headlineContent = { Text(store.label) },
                supportingContent = if (store.open) null else ({ Text(stringResource(R.string.organization_store_unopened)) }),
                leadingContent = { RadioButton(selected = draft.store == store.store, onClick = null, enabled = !sending) },
                modifier = Modifier
                    .selectable(draft.store == store.store, enabled = !sending, role = Role.RadioButton) { onStore(store.store) }
                    .testTag("open-store-${store.store}"),
            )
        }
    }
    SectionTitle(stringResource(R.string.review_open_reviewers))
    ReviewNote(stringResource(R.string.review_open_own_access_note))
    Card(Modifier.fillMaxWidth()) {
        reviewers.forEach { reviewer ->
            ListItem(
                headlineContent = { Text(reviewer.name) },
                supportingContent = {
                    Column {
                        if (reviewer.email.isNotEmpty() && reviewer.email != reviewer.name) Text(reviewer.email)
                        if (reviewer.you) Text(stringResource(R.string.organization_you), color = MaterialTheme.colorScheme.primary)
                    }
                },
                leadingContent = { Checkbox(checked = reviewer.user in draft.reviewers, onCheckedChange = null, enabled = !sending) },
                modifier = Modifier
                    .toggleable(reviewer.user in draft.reviewers, enabled = !sending, role = Role.Checkbox) { onReviewer(reviewer.user) }
                    .testTag("open-reviewer-${reviewer.user}"),
            )
        }
    }
    SectionTitle(stringResource(R.string.review_open_due))
    var choosing by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { choosing = true }, enabled = !sending, modifier = Modifier.fillMaxWidth().testTag("open-due")) {
        Text(draft.day?.let { stringResource(R.string.review_due, dueDay(dueOf(it))) } ?: stringResource(R.string.review_open_pick_day))
    }
    if (choosing) DueDialog(draft.day, utcDayOf(now), onDay) { choosing = false }
    if (problem != null) Notice(problem, Tone.ERROR, Icons.Filled.Warning)
    if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
    val missing = reviewDraftProblem(draft, now)
    if (missing != null) ReviewNote(stringResource(missing))
    Button(onClick = onSubmit, enabled = !sending && missing == null, modifier = Modifier.fillMaxWidth().testTag("open-submit")) {
        Text(stringResource(R.string.reviews_open_action))
    }
}

/** Chooses a day from `today` on; the picker counts its days from midnight in UTC, as review due times do. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DueDialog(day: Long?, today: Long, onDay: (Long) -> Unit, onClose: () -> Unit) {
    val firstYear = Instant.ofEpochMilli(today).atZone(ZoneOffset.UTC).year
    val state = rememberDatePickerState(
        initialSelectedDateMillis = day?.takeIf { it >= today },
        initialDisplayedMonthMillis = day?.takeIf { it >= today } ?: today,
        yearRange = firstYear..firstYear + 10,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today
            override fun isSelectableYear(year: Int) = year >= firstYear
        },
    )
    DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = {
            TextButton(
                onClick = {
                    state.selectedDateMillis?.let(onDay)
                    onClose()
                },
                enabled = state.selectedDateMillis != null,
                modifier = Modifier.testTag("open-due-confirm"),
            ) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.cancel)) } },
    ) {
        // A small screen or a large font leaves no room for a whole month.
        DatePicker(state, Modifier.verticalScroll(rememberScrollState()).testTag("open-due-picker"))
    }
}

@Composable
private fun ReviewNote(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
