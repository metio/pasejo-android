// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.PendingAction
import wtf.metio.pasejo.core.RoleChoice
import wtf.metio.pasejo.core.StoreRoleKind

/** The person a change concerns, with the names the server gives them. */
data class ReviewedPerson(val user: String, val name: String, val email: String, val you: Boolean)

/** A role on a store, named by its label or short ID. */
data class StoreAccess(val store: String, val label: String, val role: StoreRoleKind)

/** Who can co-sign a change that needs a second admin. */
enum class CoSigner {
    /** The change needs no second signature. */
    NOT_NEEDED,

    /** Somebody other than the person the change concerns. */
    ANOTHER,

    /** Only the person the change concerns. */
    ONLY_THE_PERSON,

    /** Nobody. The log would take the change as a proposal that nobody can complete. */
    NOBODY,
}

/** What gaining or losing a role does to the keys of the stores' entry names, which admins and auditors read everywhere. */
enum class NameKeys { UNCHANGED, GAINED, LOST }

/**
 * What a [change] of roles or teams does to the organization it was
 * reviewed against. Two reviews of one change are equal only while the
 * organization gives the change the same consequences, which is how a
 * change confirmed on an outdated screen is found out before it is signed.
 */
data class ChangeReview(
    val change: OrgChange,
    /** The person whose role or membership changes; `null` for a change of a whole team. */
    val person: ReviewedPerson? = null,
    /** The name of the team the change concerns. */
    val team: String? = null,
    /** The role the person has, for a change of roles. */
    val from: OrgRole? = null,
    /** The role the person gets; `null` when they leave the organization. */
    val to: OrgRole? = null,
    val nameKeys: NameKeys = NameKeys.UNCHANGED,
    /** The roles on stores that the team's grants give, which the change gives or takes. */
    val access: List<StoreAccess> = emptyList(),
    /** The labels of the stores that lose their last admin. */
    val withoutAdmin: List<String> = emptyList(),
    /** The labels of the stores that lose the last person with a device their keys may go to. */
    val withoutAccess: List<String> = emptyList(),
    /** Whether a recovery recipient still opens the stores of [withoutAccess]. */
    val recovery: Boolean = false,
    /** Whether the log's record of the person as a machine ends with their removal. */
    val dropsRecord: Boolean = false,
    val coSigner: CoSigner = CoSigner.NOT_NEEDED,
) {
    /** Whether the change waits for a second admin before it takes effect. */
    val needsSecondAdmin: Boolean get() = coSigner != CoSigner.NOT_NEEDED

    /** Whether the change can take effect at all. */
    val possible: Boolean get() = coSigner != CoSigner.NOBODY

    /** Whether the viewer gives up the admin role and with it the controls of this phone. */
    val losesControls: Boolean get() = person?.you == true && from == OrgRole.ADMIN && to != OrgRole.ADMIN
}

/** The role of the log that `choice` stands for; `null` for a removal. */
fun RoleChoice.role(): OrgRole? = when (this) {
    RoleChoice.ADMIN -> OrgRole.ADMIN
    RoleChoice.APPROVER -> OrgRole.APPROVER
    RoleChoice.AUDITOR -> OrgRole.AUDITOR
    RoleChoice.MEMBER -> OrgRole.MEMBER
    RoleChoice.REMOVE -> null
}

/**
 * The roles the viewer may give `member`, without the one held already,
 * which the log would record as a new entry. The viewer lowers their own
 * role only while another admin can sign, and the log refuses a recorded
 * machine every role but member.
 */
fun Organization.rolesFor(member: OrgMember): List<RoleChoice> {
    if (member.you && signingAdmins.none { it != member.user }) return emptyList()
    if (recorded(member)) return emptyList()
    return RoleChoice.entries.filter { it != RoleChoice.REMOVE && it.role() != member.role }
}

/** Whether the log records `member` as a machine. */
private fun Organization.recorded(member: OrgMember) = workloads.any { it.user == member.user }

/** The people who can be added to `team`: everybody who is not in it, since the log would record a second membership. */
fun Organization.candidatesFor(team: OrgTeam): List<OrgMember> = members.filter { it.user !in team.memberIds }

/**
 * What `change` does to `org`, with grants expiring against `now`; `null`
 * when it does nothing sensible there: the person or the team is gone, the
 * person has the role or the membership already, the team's name is taken,
 * the viewer removes themselves, or it is no change of roles and teams.
 */
fun reviewOf(org: Organization, change: OrgChange, now: Long): ChangeReview? = when (change) {
    is OrgChange.SetRole -> org.members.firstOrNull { it.user == change.user }?.let { roleReview(org, change, it, now) }
    is OrgChange.CreateTeam -> ChangeReview(change, team = change.name).takeIf { teamNameProblem(change.name, org.teams) == null }
    is OrgChange.SetTeamMember -> org.teams.firstOrNull { it.team == change.team }?.let { team ->
        org.members.firstOrNull { it.user == change.user }?.let { memberReview(org, change, team, it, now) }
    }
    is OrgChange.DeleteTeam -> org.teams.firstOrNull { it.team == change.team }?.let { team ->
        ChangeReview(change, team = team.name, access = org.accessOf(team.team, now)).losing(org, org.without(team), now)
    }
    else -> null
}

private fun roleReview(org: Organization, change: OrgChange.SetRole, member: OrgMember, now: Long): ChangeReview? {
    val to = change.role.role()
    if (to == member.role || (to == null && member.you)) return null
    val readsNames = { role: OrgRole? -> role == OrgRole.ADMIN || role == OrgRole.AUDITOR }
    val others = org.signingAdmins - org.members.filter { it.you }.map { it.user }.toSet()
    val review = ChangeReview(
        change,
        person = member.reviewed(),
        from = member.role,
        to = to,
        nameKeys = when {
            to == null || readsNames(to) == readsNames(member.role) -> NameKeys.UNCHANGED
            readsNames(to) -> NameKeys.GAINED
            else -> NameKeys.LOST
        },
        coSigner = when {
            !org.settings.twoAdmin || (to != OrgRole.ADMIN && member.role != OrgRole.ADMIN) -> CoSigner.NOT_NEEDED
            others.isEmpty() -> CoSigner.NOBODY
            (others - member.user).isEmpty() -> CoSigner.ONLY_THE_PERSON
            else -> CoSigner.ANOTHER
        },
        dropsRecord = to == null && org.recorded(member),
    )
    return if (to == null) review.losing(org, org.without(member), now) else review
}

private fun memberReview(org: Organization, change: OrgChange.SetTeamMember, team: OrgTeam, member: OrgMember, now: Long): ChangeReview? {
    if (change.member == (member.user in team.memberIds)) return null
    val review = ChangeReview(change, person = member.reviewed(), team = team.name, access = org.accessOf(team.team, now))
    return if (change.member) review else review.losing(org, org.without(member, team), now)
}

private fun OrgMember.reviewed() = ReviewedPerson(user, name, email, you)

private fun OrgGrant.holds(now: Long) = expires == null || expires > now

/** The roles on stores that the grants of the team `team` give at `now`. */
private fun Organization.accessOf(team: String, now: Long) = stores.flatMap { store ->
    store.grants.filter { it.team && it.id == team && it.holds(now) }.map { StoreAccess(store.store, store.label, it.role) }
}

private fun Organization.without(member: OrgMember) = copy(
    members = members - member,
    devices = devices.filter { it.user != member.user },
    teams = teams.map { it.copy(memberIds = it.memberIds - member.user) },
    stores = stores.map { store -> store.copy(grants = store.grants.filter { it.team || it.id != member.user }) },
)

private fun Organization.without(member: OrgMember, team: OrgTeam) =
    copy(teams = teams.map { if (it.team == team.team) it.copy(memberIds = it.memberIds - member.user) else it })

private fun Organization.without(team: OrgTeam) = copy(
    teams = teams - team,
    stores = stores.map { store -> store.copy(grants = store.grants.filter { !it.team || it.id != team.team }) },
)

/** The members holding a grant on `store` at `now` that `counts`, by a grant of their own or of a team they are in. */
private fun Organization.holders(store: OrgStore, now: Long, counts: (OrgGrant) -> Boolean = { true }): Set<String> {
    val known = members.map { it.user }.toSet()
    return store.grants.filter { it.holds(now) && counts(it) }.flatMap { grant ->
        if (grant.team) teams.firstOrNull { it.team == grant.id }?.memberIds.orEmpty() else listOf(grant.id)
    }.filter { it in known }.toSet()
}

/** Whether somebody may administer `store` at `now`, and so give it new keys. */
private fun Organization.administered(store: OrgStore, now: Long) = holders(store, now) { it.role == StoreRoleKind.ADMIN }.isNotEmpty()

/** Whether the keys of `store` may go to an active device of somebody with a grant. */
private fun Organization.reachable(store: OrgStore, now: Long): Boolean {
    val holders = holders(store, now)
    return devices.any { it.user in holders && (it.postQuantum || !settings.pqWrappings) }
}

/** The review with the stores that lose their last admin or their last reader between `before` and `after`. */
private fun ChangeReview.losing(before: Organization, after: Organization, now: Long): ChangeReview {
    val pairs = before.stores.zip(after.stores)
    return copy(
        withoutAdmin = pairs.filter { (old, new) -> before.administered(old, now) && !after.administered(new, now) }.map { it.first.label },
        withoutAccess = pairs.filter { (old, new) -> before.reachable(old, now) && !after.reachable(new, now) }.map { it.first.label },
        recovery = before.recovery,
    )
}

/** The most bytes the log takes for a team's name. */
private const val MAX_TEAM_NAME = 200

/** Why the log or the core would refuse a team called `name` beside `teams`, or `null` when they take it. */
fun teamNameProblem(name: String, teams: List<OrgTeam>): Int? = when {
    name.isBlank() -> R.string.team_name_blank
    name.toByteArray().size > MAX_TEAM_NAME -> R.string.team_name_long
    name.any { it.isISOControl() } -> R.string.team_name_control
    teams.any { it.name.asciiLowercase() == name.asciiLowercase() } -> R.string.team_name_taken
    else -> null
}

/** The core compares names without the case of ASCII letters alone, so `Ä` and `ä` differ. */
private fun String.asciiLowercase() = map { if (it in 'A'..'Z') it + ('a' - 'A') else it }.joinToString("")

/** What the server's pending actions leave to do after a recorded change; every store is named by its label. */
data class FollowUp(
    /** Whether the company directory still lists the removed person, so running the actions admits them again. */
    val returns: Boolean = false,
    /** Whether the company directory manages the team the change concerns. */
    val directoryTeam: Boolean = false,
    /** The stores that wait for new keys from one of their admins. */
    val newKeys: List<String> = emptyList(),
    /** The stores whose keys wait to be handed to a device. */
    val handOut: List<String> = emptyList(),
    /** The stores that wait for new keys and have no admin who could make them. */
    val withoutAdmin: List<String> = emptyList(),
    /** Whether the list names every store; the server shortens it for anybody but an admin. */
    val complete: Boolean = true,
)

/** Reads the follow-up of `change` from `actions`, over the organization as the change left it at `now`. */
fun followUp(actions: List<PendingAction>, org: Organization, change: OrgChange, now: Long): FollowUp {
    val removed = (change as? OrgChange.SetRole)?.takeIf { it.role == RoleChoice.REMOVE }?.user
    val team = when (change) {
        is OrgChange.SetTeamMember -> change.team
        is OrgChange.DeleteTeam -> change.team
        else -> null
    }
    val stores = org.stores.associateBy { it.store }
    fun label(store: String) = stores[store]?.label ?: shortId(store)
    val rotating = actions.filterIsInstance<PendingAction.RotateEpoch>().map { it.store }.distinct()
    val (administered, orphaned) = rotating.partition { store -> stores[store]?.let { org.administered(it, now) } ?: true }
    return FollowUp(
        returns = removed != null && actions.any { it is PendingAction.JoinMember && it.user == removed },
        directoryTeam = team != null && actions.any { it is PendingAction.SyncTeam && it.team == team },
        newKeys = administered.map(::label),
        handOut = actions.filterIsInstance<PendingAction.WrapKeys>().map { it.store }.distinct().filter { it !in rotating }.map(::label),
        withoutAdmin = orphaned.map(::label),
        complete = org.admin,
    )
}
