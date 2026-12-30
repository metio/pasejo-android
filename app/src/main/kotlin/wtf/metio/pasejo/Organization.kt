// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.GrantHolder
import wtf.metio.pasejo.core.OrgAdminView
import wtf.metio.pasejo.core.OrgRole
import wtf.metio.pasejo.core.OrgSettings
import wtf.metio.pasejo.core.StoreRoleKind

/**
 * The organization as the organization screen shows it: every ID of the
 * core's [OrgAdminView] resolved to a name, with this phone and its user
 * marked. The view lists only active devices; revoked ones are absent.
 */
data class Organization(
    val name: String,
    val members: List<OrgMember>,
    val devices: List<OrgDevice>,
    /** The waiting devices the server lists to this phone, which may be only its own or none at all. */
    val pending: List<OrgPending>,
    val teams: List<OrgTeam>,
    val stores: List<OrgStore>,
    /** The organization's own settings, whatever a stricter policy makes of them on this phone. */
    val settings: OrgSettings,
    /** Whether this phone's user is an admin, who alone may change the settings. */
    val admin: Boolean,
    /**
     * How many admins can sign a change: those with an active device that is
     * no paper device. A change that needs a second admin needs two of them.
     */
    val signingAdmins: Int,
    /** Whether the recovery recipient is a classic key, with which the log refuses post-quantum wrappings. */
    val classicRecovery: Boolean,
)

/** A member with its display [name], its devices' labels and its teams' names; [you] marks this phone's user. */
data class OrgMember(
    val user: String,
    val name: String,
    val email: String,
    val role: OrgRole,
    val machine: Boolean,
    val you: Boolean,
    val devices: List<String>,
    val teams: List<String>,
)

/** An active device with its owner's display name and the fingerprint as the core formats it. */
data class OrgDevice(
    val device: String,
    val label: String,
    val owner: String,
    val fingerprint: String,
    val postQuantum: Boolean,
    val paper: Boolean,
    val thisPhone: Boolean,
)

/** A device waiting for approval, requested at [requested] in milliseconds since the epoch. */
data class OrgPending(
    val device: String,
    val label: String,
    val owner: String,
    val fingerprint: String,
    val requested: Long,
    val thisPhone: Boolean,
)

/** A team with its members' display names; [you] when this phone's user belongs to it. */
data class OrgTeam(val team: String, val name: String, val members: List<String>, val you: Boolean)

/** A store with its label, or its short ID while the phone holds no keys to it ([open] false). */
data class OrgStore(val store: String, val label: String, val open: Boolean, val grants: List<OrgGrant>)

/**
 * A grant on a store to a user or, with [team], a team, shown as [holder].
 * [expires] is the end in milliseconds since the epoch; the core lists
 * grants past it too, which [expired] marks.
 */
data class OrgGrant(
    /** The ID of the user or team holding the grant. */
    val id: String,
    val holder: String,
    val team: Boolean,
    val role: StoreRoleKind,
    val expires: Long?,
    val expired: Boolean,
    val you: Boolean,
)

/** The first characters of an ID, for a thing that has no name. */
fun shortId(id: String): String = id.take(8)

/** A core timestamp as the platform takes it; one beyond [Long] stays the latest time instead of turning negative. */
fun ULong.millis(): Long = coerceAtMost(Long.MAX_VALUE.toULong()).toLong()

/**
 * Shapes `view` for the screen. `labels` maps the IDs of the stores this
 * phone opened to their labels, `self` is this phone's device ID and `now`
 * the time grants expire against.
 */
fun organizationOf(view: OrgAdminView, labels: Map<String, String>, self: String, now: Long): Organization {
    val users = view.members.associateBy { it.user }
    fun userName(user: String): String = users[user]?.let { it.name.ifEmpty { it.email } }?.ifEmpty { null } ?: shortId(user)
    val deviceLabels = view.devices.associate { it.device to it.label.ifEmpty { shortId(it.device) } }
    val me = view.devices.firstOrNull { it.device == self }?.user ?: view.pending.firstOrNull { it.device == self }?.user
    val myTeams = view.teams.filter { me != null && me in it.members }.map { it.team }.toSet()
    val teamNames = view.teams.associate { it.team to it.name.ifEmpty { shortId(it.team) } }
    val admins = view.members.filter { it.role == OrgRole.ADMIN }.map { it.user }.toSet()
    return Organization(
        name = view.name,
        members = view.members.map {
            OrgMember(
                user = it.user,
                name = userName(it.user),
                email = it.email,
                role = it.role,
                machine = it.machine,
                you = it.user == me,
                devices = it.devices.map { device -> deviceLabels[device] ?: shortId(device) },
                teams = it.teams,
            )
        },
        devices = view.devices.map {
            OrgDevice(it.device, deviceLabels.getValue(it.device), userName(it.user), it.fingerprint, it.postQuantum, it.paper, it.device == self)
        },
        pending = view.pending.map {
            OrgPending(
                device = it.device,
                label = it.label.ifEmpty { shortId(it.device) },
                owner = it.name.ifEmpty { it.email }.ifEmpty { shortId(it.user) },
                fingerprint = it.fingerprint,
                requested = it.requested.millis(),
                thisPhone = it.device == self,
            )
        },
        teams = view.teams.map { OrgTeam(it.team, teamNames.getValue(it.team), it.members.map(::userName), it.team in myTeams) },
        stores = view.stores.map { store ->
            val label = labels[store.store]
            OrgStore(
                store = store.store,
                label = label ?: shortId(store.store),
                open = label != null,
                grants = store.grants.map { grant ->
                    val expires = grant.expires?.millis()
                    when (val holder = grant.holder) {
                        is GrantHolder.User -> OrgGrant(holder.user, userName(holder.user), false, grant.role, expires, expires != null && expires <= now, holder.user == me)
                        is GrantHolder.Team -> OrgGrant(
                            holder.team,
                            teamNames[holder.team] ?: shortId(holder.team),
                            true,
                            grant.role,
                            expires,
                            expires != null && expires <= now,
                            holder.team in myTeams,
                        )
                    }
                },
            )
        },
        settings = view.settings,
        admin = me != null && me in admins,
        signingAdmins = view.devices.filter { !it.paper && it.user in admins }.distinctBy { it.user }.size,
        classicRecovery = view.recovery?.let { !postQuantumRecipient(it) } == true,
    )
}

