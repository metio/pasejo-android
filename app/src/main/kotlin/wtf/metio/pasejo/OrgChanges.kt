// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.ProposalView

/** What became of a change of the organization. */
sealed interface ChangeResult {
    /** The request runs. */
    data object Running : ChangeResult

    /** The log holds the change; [followUp] is `null` when the server did not say what is left to do. */
    data class Recorded(val followUp: FollowUp?) : ChangeResult

    /** The change waits for a second admin. */
    data object Proposed : ChangeResult

    /** The organization differs from the one the change was confirmed for, so nothing was signed. */
    data object Stale : ChangeResult

    /** No answer proved what became of the change, and nothing read since says whether it was made. */
    data object Unknown : ChangeResult

    /** The organization shows that the change was not made, and no refusal says why. */
    data object NotMade : ChangeResult

    /** The change was refused or never sent, for [reason]. */
    data class Failed(val reason: Phrase) : ChangeResult
}

/**
 * The last change of the organization and what became of it. Only memory
 * holds it, outside any screen, so a lock, Back or a recreated activity
 * leaves the answer to a running request; its texts are worded where it is
 * shown.
 */
data class OrgChangeReport(
    val review: ChangeReview,
    val result: ChangeResult,
    /** The proposals that waited before the change was sent, which are not this change. */
    val proposals: Set<String> = emptySet(),
    /**
     * The refusal that answered the change. It does not prove that nothing
     * was recorded: the core reports a proxy's error page as a refusal too.
     */
    val refusal: Phrase? = null,
) {
    /** Whether the change may or may not have been made, so no other one is offered. */
    val open: Boolean get() = result == ChangeResult.Running || result == ChangeResult.Unknown
}

/** The kind the core gives a proposal that changes a member's role. */
const val ROLE_PROPOSAL = "member.role"

/** Whether `org` is as `change` leaves it. */
fun reached(change: OrgChange, org: Organization): Boolean = when (change) {
    is OrgChange.SetRole -> org.members.firstOrNull { it.user == change.user }?.role == change.role.role()
    is OrgChange.CreateTeam -> org.teams.any { it.name == change.name }
    is OrgChange.SetTeamMember -> org.teams.firstOrNull { it.team == change.team }?.let { (change.user in it.memberIds) == change.member } == true
    is OrgChange.DeleteTeam -> org.teams.none { it.team == change.team }
    else -> false
}

/**
 * Settles a change whose request failed after it may have been sent, from
 * the organization `org` read since: `device` is this phone, and
 * `proposals` are the changes that wait now, or `null` when the server did
 * not list them. A recorded change comes without its follow-up.
 */
fun resolve(report: OrgChangeReport, org: Organization, device: String, proposals: List<ProposalView>?): ChangeResult = when {
    reached(report.review.change, org) -> ChangeResult.Recorded(null)
    report.review.needsSecondAdmin && proposals == null -> ChangeResult.Unknown
    report.review.needsSecondAdmin && proposals.orEmpty().any { it.kind == ROLE_PROPOSAL && it.author == device && it.proposal !in report.proposals } ->
        ChangeResult.Proposed
    report.refusal != null -> ChangeResult.Failed(report.refusal)
    else -> ChangeResult.NotMade
}

/**
 * Why a change of the organization failed. The log's own rules and the
 * server both refuse as [MobileException.Refused], so its text names
 * neither.
 */
fun changeErrorText(error: Throwable): Phrase {
    if (error is MobileException.Refused) return Phrase(R.string.change_refused, listOf(error.reason))
    val (text, args) = errorText(error)
    return Phrase(text, args)
}

/** Whether `error` says that the change was refused, as opposed to an answer that never arrived or did not verify. */
fun refuses(error: Throwable): Boolean = when (error) {
    is MobileException.Refused, is MobileException.Admin, is MobileException.Policy, is MobileException.Plan,
    is MobileException.Invalid, is MobileException.NotSignedIn, is MobileException.NotFound, is MobileException.Locked,
    is MobileException.Key, is MobileException.ServerOutdated,
    -> true
    else -> false
}
