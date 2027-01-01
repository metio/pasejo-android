// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.RoleChoice
import wtf.metio.pasejo.core.StoreRoleKind

/** The words for a role in the organization. */
fun roleText(role: OrgRole): Int = when (role) {
    OrgRole.ADMIN -> R.string.organization_role_admin
    OrgRole.APPROVER -> R.string.organization_role_approver
    OrgRole.AUDITOR -> R.string.organization_role_auditor
    OrgRole.MEMBER -> R.string.organization_role_member
}

/** The words for a role on a store. */
fun storeRoleText(role: StoreRoleKind): Int = when (role) {
    StoreRoleKind.READER -> R.string.organization_store_reader
    StoreRoleKind.WRITER -> R.string.organization_store_writer
    StoreRoleKind.ADMIN -> R.string.organization_store_admin
}

/** What the change of `review` is, naming whom or what it concerns. */
fun reviewTitle(review: ChangeReview): Phrase {
    val person = review.person?.name.orEmpty()
    val team = review.team.orEmpty()
    return when (val change = review.change) {
        is OrgChange.SetRole ->
            if (review.to == null) Phrase(R.string.change_remove_title, listOf(person)) else Phrase(R.string.change_role_title, listOf(person))
        is OrgChange.CreateTeam -> Phrase(R.string.change_create_title, listOf(team))
        is OrgChange.SetTeamMember -> Phrase(if (change.member) R.string.change_add_title else R.string.change_take_out_title, listOf(person, team))
        else -> Phrase(R.string.change_delete_title, listOf(team))
    }
}

/**
 * Everything the person reads before confirming `review`, a sentence each.
 * `waiting` is how many changes wait for a second admin, `null` while that
 * is unknown, and `twoAdmin` whether the organization has such changes.
 */
fun reviewSentences(review: ChangeReview, waiting: Int?, twoAdmin: Boolean): List<Phrase> = buildList {
    fun say(text: Int, vararg args: Any) = add(Phrase(text, args.toList()))
    val stores = review.access.map { Phrase(R.string.change_store_role, listOf(it.label, Phrase(storeRoleText(it.role)))) }
    when (val change = review.change) {
        is OrgChange.SetRole -> {
            val from = review.from
            val to = review.to
            if (to == null) {
                say(R.string.change_remove_effect)
                say(R.string.change_remove_devices)
                if (review.dropsRecord) say(R.string.change_remove_record)
                say(R.string.change_remove_directory)
            } else if (from != null) {
                say(R.string.change_role_from_to, Phrase(roleText(from)), Phrase(roleText(to)))
            }
            when (review.nameKeys) {
                NameKeys.GAINED -> say(R.string.change_names_gained)
                NameKeys.LOST -> say(R.string.change_names_lost)
                NameKeys.UNCHANGED -> Unit
            }
            if (review.losesControls) say(if (review.needsSecondAdmin) R.string.change_lose_controls_later else R.string.change_lose_controls)
        }
        is OrgChange.CreateTeam -> say(R.string.change_create_effect)
        is OrgChange.SetTeamMember -> if (change.member) {
            say(if (stores.isEmpty()) R.string.change_add_no_stores else R.string.change_add_stores)
            addAll(stores)
        } else {
            say(R.string.change_take_out_effect)
            if (stores.isNotEmpty()) say(R.string.change_take_out_stores)
            addAll(stores)
            say(R.string.change_take_out_directory)
        }
        else -> {
            say(if (stores.isEmpty()) R.string.change_delete_no_stores else R.string.change_delete_stores)
            addAll(stores)
            say(R.string.change_delete_directory)
        }
    }
    if (review.withoutAdmin.isNotEmpty()) say(R.string.change_without_admin, review.withoutAdmin.joinToString(", "))
    if (review.withoutAccess.isNotEmpty()) {
        say(R.string.change_without_access, review.withoutAccess.joinToString(", "))
        if (review.recovery) say(R.string.change_recovery)
    }
    when (review.coSigner) {
        CoSigner.NOT_NEEDED -> Unit
        CoSigner.ANOTHER -> say(R.string.change_cosign)
        CoSigner.ONLY_THE_PERSON -> {
            say(R.string.change_cosign)
            say(R.string.change_cosign_only)
        }
        CoSigner.NOBODY -> say(R.string.change_cosign_nobody)
    }
    when {
        waiting == null -> if (twoAdmin) say(R.string.change_may_end_waiting)
        waiting > 0 -> say(R.string.change_ends_waiting)
    }
}

/** What became of the change of `report` and what is left to do, a sentence each. */
fun reportSentences(report: OrgChangeReport): List<Phrase> = when (val result = report.result) {
    ChangeResult.Running -> listOf(Phrase(R.string.change_running))
    is ChangeResult.Recorded -> listOf(Phrase(R.string.change_recorded)) + followUpSentences(report.review, result.followUp)
    ChangeResult.Proposed -> listOf(Phrase(R.string.change_proposed))
    ChangeResult.Stale -> listOf(Phrase(R.string.change_stale))
    ChangeResult.Unknown -> listOf(Phrase(R.string.change_unknown))
    ChangeResult.NotMade -> listOf(Phrase(R.string.change_not_made))
    is ChangeResult.Failed -> listOf(result.reason)
}

private fun followUpSentences(review: ChangeReview, left: FollowUp?): List<Phrase> = buildList {
    fun say(text: Int, vararg args: Any) = add(Phrase(text, args.toList()))
    if (left == null) {
        say(R.string.change_left_unknown)
        return@buildList
    }
    if (left.returns) say(R.string.change_returns)
    if (left.directoryTeam) say(if (review.change is OrgChange.DeleteTeam) R.string.change_directory_deleted else R.string.change_directory_undoes)
    if (left.newKeys.isNotEmpty()) say(R.string.change_new_keys, left.newKeys.joinToString(", "))
    if (left.handOut.isNotEmpty()) say(R.string.change_hand_out, left.handOut.joinToString(", "))
    if (left.newKeys.isNotEmpty() || left.handOut.isNotEmpty()) say(R.string.change_run_actions)
    if (left.withoutAdmin.isNotEmpty()) say(R.string.change_orphaned, left.withoutAdmin.joinToString(", "))
    when {
        !left.complete -> say(R.string.change_left_hidden)
        left.newKeys.isEmpty() && left.handOut.isEmpty() && left.withoutAdmin.isEmpty() -> say(R.string.change_left_nothing)
    }
}

private fun toneOf(result: ChangeResult): Tone = when (result) {
    ChangeResult.Running -> Tone.INFO
    is ChangeResult.Recorded -> result.followUp.let { if (it == null || it.returns || it.directoryTeam || it.withoutAdmin.isNotEmpty()) Tone.WARNING else Tone.INFO }
    ChangeResult.Proposed, ChangeResult.Stale, ChangeResult.Unknown, ChangeResult.NotMade -> Tone.WARNING
    is ChangeResult.Failed -> Tone.ERROR
}

/** The last change of the organization and what became of it, until the person puts it away. */
@Composable
fun ChangeReport(report: OrgChangeReport, onDismiss: () -> Unit) {
    val (container, content) = toneColours(toneOf(report.result))
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier = Modifier.fillMaxWidth().testTag("org-report"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(worded(reviewTitle(report.review)), style = MaterialTheme.typography.titleSmall)
            reportSentences(report).forEach { Text(worded(it), style = MaterialTheme.typography.bodyMedium) }
            if (!report.open) {
                TextButton(
                    onClick = onDismiss,
                    colors = ButtonDefaults.textButtonColors(contentColor = content),
                    modifier = Modifier.testTag("org-report-dismiss"),
                ) { Text(stringResource(R.string.action_close)) }
            }
        }
    }
}

/** The background and the text colour of `tone`. */
@Composable
private fun toneColours(tone: Tone): Pair<Color, Color> {
    val colours = MaterialTheme.colorScheme
    return when (tone) {
        Tone.INFO -> colours.secondaryContainer to colours.onSecondaryContainer
        Tone.WARNING -> colours.tertiaryContainer to colours.onTertiaryContainer
        Tone.ERROR -> colours.errorContainer to colours.onErrorContainer
    }
}

/** `value` as text, a [Phrase] with its arguments worded first. */
@Composable
private fun worded(value: Any): String =
    if (value is Phrase) stringResource(value.text, *value.args.map { if (it is Phrase) worded(it) else it }.toTypedArray()) else value.toString()

/** Whether an admin can change anything about `member` from their row. */
fun Organization.changeable(member: OrgMember): Boolean = !member.you || rolesFor(member).isNotEmpty()

/**
 * Changes one member: the roles they do not hold and, for anybody but the
 * viewer, whose removal would deactivate this phone, their removal; then
 * the review of what was chosen. `onReview` answers `null` when the change
 * cannot be made any more, which closes the dialog.
 */
@Composable
fun MemberDialog(org: Organization, member: OrgMember, onReview: (OrgChange) -> ChangeReview?, onChange: (ChangeReview) -> Unit, onDismiss: () -> Unit) {
    var review by remember { mutableStateOf<ChangeReview?>(null) }
    val choose = { role: RoleChoice ->
        review = onReview(OrgChange.SetRole(member.user, role))
        if (review == null) onDismiss()
    }
    val chosen = review
    if (chosen != null) return ReviewDialog(chosen, org, onChange, onDismiss)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(member.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                org.rolesFor(member).forEach { choice ->
                    val role = choice.role() ?: return@forEach
                    Choice(stringResource(R.string.change_make, stringResource(roleText(role))), "org-role-${choice.name.lowercase()}") { choose(choice) }
                }
                if (!member.you) {
                    Choice(stringResource(R.string.change_remove), "org-remove", MaterialTheme.colorScheme.error) { choose(RoleChoice.REMOVE) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun Choice(text: String, tag: String, colour: Color = Color.Unspecified, note: String? = null, onClick: () -> Unit) = ListItem(
    headlineContent = { Text(text, color = colour) },
    supportingContent = if (note == null) null else ({ Text(note) }),
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    modifier = Modifier.clickable(onClick = onClick).testTag(tag),
)

/** What a change does, to confirm or to leave; one that can never take effect can only be left. */
@Composable
fun ReviewDialog(review: ChangeReview, org: Organization, onChange: (ChangeReview) -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(worded(reviewTitle(review))) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()).testTag("org-review"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The server gives the names, so the address stands beside them.
            review.person?.let { if (it.email.isNotEmpty() && it.email != it.name) Text(it.email, style = MaterialTheme.typography.titleSmall) }
            reviewSentences(review, org.waitingProposals, org.settings.twoAdmin).forEach { Text(worded(it)) }
        }
    },
    confirmButton = {
        TextButton(
            onClick = {
                onDismiss()
                onChange(review)
            },
            enabled = review.possible,
            modifier = Modifier.testTag("org-confirm"),
        ) { Text(stringResource(R.string.change_confirm)) }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
)

/** Names a new team, saying at once why a name cannot be taken. */
@Composable
fun NewTeamDialog(org: Organization, onReview: (OrgChange) -> ChangeReview?, onChange: (ChangeReview) -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    val name = typed.trim()
    val problem = teamNameProblem(name, org.teams)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.team_new)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(stringResource(R.string.team_name)) },
                    singleLine = true,
                    isError = problem != null && typed.isNotEmpty(),
                    supportingText = if (problem != null && typed.isNotEmpty()) ({ Text(stringResource(problem)) }) else null,
                    modifier = Modifier.fillMaxWidth().testTag("team-name"),
                )
                val change = ChangeReview(OrgChange.CreateTeam(name), team = name)
                reviewSentences(change, org.waitingProposals, org.settings.twoAdmin).forEach { Text(worded(it)) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onReview(OrgChange.CreateTeam(name))?.let(onChange)
                },
                enabled = problem == null,
                modifier = Modifier.testTag("team-create"),
            ) { Text(stringResource(R.string.team_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** One team: its members, whom an admin takes out, somebody to add, and the way to delete it. */
@Composable
fun OrgTeamScreen(
    route: Route.OrgTeam,
    onReview: (OrgChange) -> ChangeReview?,
    onChange: (ChangeReview) -> Unit,
    onRefresh: () -> Unit,
    onDismissReport: () -> Unit,
    onBack: () -> Unit,
) = Page(
    title = route.team.name,
    onBack = onBack,
    actions = {
        IconButton(onClick = onRefresh, enabled = !route.loading, modifier = Modifier.testTag("team-refresh")) {
            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.organization_refresh))
        }
    },
) {
    val team = route.team
    var adding by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<ChangeReview?>(null) }
    route.report?.let { ChangeReport(it, onDismissReport) }
    route.problem?.let { Notice(it, Tone.ERROR, Icons.Filled.Warning) }
    SectionTitle(stringResource(R.string.organization_members))
    if (team.members.isEmpty()) {
        Text(stringResource(R.string.organization_team_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        Card(Modifier.fillMaxWidth()) {
            team.memberIds.zip(team.members).forEachIndexed { index, (user, name) ->
                if (index > 0) HorizontalDivider()
                ListItem(
                    headlineContent = { Text(name) },
                    leadingContent = { Monogram(name) },
                    trailingContent = {
                        TextButton(
                            onClick = { review = onReview(OrgChange.SetTeamMember(team.team, user, member = false)) },
                            enabled = route.controls,
                            modifier = Modifier.testTag("team-take-out-$user"),
                        ) { Text(stringResource(R.string.team_take_out)) }
                    },
                    modifier = Modifier.testTag("team-member-$user"),
                )
            }
        }
    }
    OutlinedButton(
        onClick = { adding = true },
        enabled = route.controls && route.candidates.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().testTag("team-add"),
    ) { Text(stringResource(R.string.team_add)) }
    OutlinedButton(
        onClick = { review = onReview(OrgChange.DeleteTeam(team.team)) },
        enabled = route.controls,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth().testTag("team-delete"),
    ) { Text(stringResource(R.string.team_delete)) }
    if (!route.controls) return@Page
    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.team_add)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    route.candidates.forEach { member ->
                        Choice(member.name, "team-candidate-${member.user}", note = member.email.takeIf { it.isNotEmpty() && it != member.name }) {
                            adding = false
                            review = onReview(OrgChange.SetTeamMember(team.team, member.user, member = true))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { adding = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    review?.let { ReviewDialog(it, route.org, onChange) { review = null } }
}
