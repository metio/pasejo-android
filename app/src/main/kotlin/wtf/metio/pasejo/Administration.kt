// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.net.URI
import java.net.URISyntaxException
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.InvitationState
import wtf.metio.pasejo.core.InvitationToken
import wtf.metio.pasejo.core.InvitationView
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PlanRefusal
import wtf.metio.pasejo.core.ScimTokenView
import wtf.metio.pasejo.core.UserName
import wtf.metio.pasejo.core.WebhookView

/** What an admin manages below the organization screen, each on a screen of its own. */
enum class AdminSection { INVITATIONS, SCIM, WEBHOOK }

/** What an admin does in a section. Those that [asks] take something away and are confirmed first. */
sealed interface AdminAction {
    val asks: Boolean get() = false

    data object CreateInvitation : AdminAction
    data object CreateScimToken : AdminAction
    data class SetWebhook(val url: String) : AdminAction
    data class RevokeInvitation(val id: String) : AdminAction {
        override val asks get() = true
    }
    data class RevokeScimToken(val id: String) : AdminAction {
        override val asks get() = true
    }
    data object RotateWebhook : AdminAction {
        override val asks get() = true
    }
    data object RemoveWebhook : AdminAction {
        override val asks get() = true
    }
}

enum class SecretKind { INVITATION, SCIM_TOKEN, WEBHOOK_SECRET }

/**
 * A token or secret the server answers only once, as UTF-8 [bytes] that
 * [AdminDesk] fills with zeros when it lets go of them. [id] names the
 * invitation or the SCIM token and is empty for the webhook, [expires] is
 * the end of an invitation, and [share] the text that passes one on.
 * Without [copyAllowed] the value may not leave the screen.
 */
class ShownSecret(
    val kind: SecretKind,
    val bytes: ByteArray,
    val id: String = "",
    val expires: Long? = null,
    val share: String? = null,
    val copyAllowed: Boolean,
) {
    /** Names the kind alone, so that logging a phase gives nothing away. */
    override fun toString() = "ShownSecret($kind)"
}

/** A secret that was dropped before the admin kept it; what it opens is still live. */
data class LostSecret(val kind: SecretKind, val id: String)

/** What became of the last action of a section, worded. */
data class AdminMessage(val text: String, val tone: Tone)

/** What the administration shows; [step] decides every change of it. */
sealed interface AdminPhase {
    data object Closed : AdminPhase
    data class Listing(val section: AdminSection, val lost: LostSecret? = null, val message: AdminMessage? = null) : AdminPhase
    data class Confirming(val section: AdminSection, val action: AdminAction, val lost: LostSecret? = null) : AdminPhase

    /** [action] is on its way since the [locks]th lock. */
    data class Sending(val section: AdminSection, val action: AdminAction, val locks: Int, val lost: LostSecret? = null) : AdminPhase
    data class Revealed(val section: AdminSection, val secret: ShownSecret) : AdminPhase
}

/** What the server made of an action. */
sealed interface AdminAnswer {
    data class Secret(val secret: ShownSecret) : AdminAnswer
    data class Done(val message: AdminMessage? = null) : AdminAnswer
    data class Refused(val message: AdminMessage) : AdminAnswer
}

/** What happens to the administration; `locks` counts the locks so far. */
sealed interface AdminEvent {
    data class Open(val section: AdminSection) : AdminEvent
    data class Ask(val action: AdminAction, val locks: Int) : AdminEvent
    data object Dismiss : AdminEvent
    data class Confirm(val locks: Int) : AdminEvent
    data class Answered(val answer: AdminAnswer, val locks: Int) : AdminEvent
    data object Kept : AdminEvent
    data object DismissLost : AdminEvent
    data object Back : AdminEvent
    data object Locked : AdminEvent

    /** The organization says that this phone's user is no admin any more. */
    data object RoleLost : AdminEvent

    /** The server device cannot answer: it is signed out or has not joined. */
    data object Unavailable : AdminEvent

    /** The server device is gone, and with it whatever was lost. */
    data object Forgotten : AdminEvent
}

/** The phase after [event]; one that the phase has no answer to leaves it as it is. */
fun step(phase: AdminPhase, event: AdminEvent): AdminPhase = if (event == AdminEvent.Forgotten) AdminPhase.Closed else when (phase) {
    AdminPhase.Closed -> if (event is AdminEvent.Open) AdminPhase.Listing(event.section) else phase
    is AdminPhase.Listing -> listing(phase, event)
    is AdminPhase.Confirming -> when (event) {
        is AdminEvent.Confirm -> AdminPhase.Sending(phase.section, phase.action, event.locks, phase.lost)
        AdminEvent.Dismiss, AdminEvent.Back, AdminEvent.Locked -> AdminPhase.Listing(phase.section, phase.lost)
        AdminEvent.Unavailable -> unavailable(phase.section, phase.lost)
        AdminEvent.RoleLost -> AdminPhase.Closed
        else -> phase
    }
    is AdminPhase.Sending -> if (event is AdminEvent.Answered) answered(phase, event) else phase
    is AdminPhase.Revealed -> when (event) {
        AdminEvent.Kept -> AdminPhase.Listing(phase.section)
        AdminEvent.Locked, AdminEvent.Unavailable -> AdminPhase.Listing(phase.section, phase.secret.lost())
        else -> phase
    }
}

private fun listing(phase: AdminPhase.Listing, event: AdminEvent): AdminPhase = when (event) {
    is AdminEvent.Ask ->
        if (event.action.asks) {
            AdminPhase.Confirming(phase.section, event.action, phase.lost)
        } else {
            AdminPhase.Sending(phase.section, event.action, event.locks, phase.lost)
        }
    AdminEvent.DismissLost -> phase.copy(lost = null)
    AdminEvent.Back, AdminEvent.RoleLost -> AdminPhase.Closed
    AdminEvent.Unavailable -> unavailable(phase.section, phase.lost)
    else -> phase
}

/** A section without the server closes, unless it still has to say what was lost. */
private fun unavailable(section: AdminSection, lost: LostSecret?): AdminPhase =
    if (lost == null) AdminPhase.Closed else AdminPhase.Listing(section, lost)

/** The phase once the server answered; a secret behind a lock is lost, since nobody may have seen it. */
private fun answered(phase: AdminPhase.Sending, event: AdminEvent.Answered): AdminPhase = when (val answer = event.answer) {
    is AdminAnswer.Secret ->
        if (event.locks == phase.locks) AdminPhase.Revealed(phase.section, answer.secret) else AdminPhase.Listing(phase.section, answer.secret.lost())
    is AdminAnswer.Done -> AdminPhase.Listing(phase.section, phase.lost.takeUnless { settles(phase.action, it) }, answer.message)
    is AdminAnswer.Refused -> AdminPhase.Listing(phase.section, phase.lost, answer.message)
}

private fun ShownSecret.lost() = LostSecret(kind, id)

/** Whether `action` ends what the [lost] secret opens. */
private fun settles(action: AdminAction, lost: LostSecret?): Boolean = when (action) {
    is AdminAction.RevokeInvitation -> lost == LostSecret(SecretKind.INVITATION, action.id)
    is AdminAction.RevokeScimToken -> lost == LostSecret(SecretKind.SCIM_TOKEN, action.id)
    AdminAction.RotateWebhook, AdminAction.RemoveWebhook -> lost?.kind == SecretKind.WEBHOOK_SECRET
    else -> false
}

/**
 * Holds the one phase of the administration for the whole app, since a
 * secret shown once outlives the activity that asked for it and has to go
 * with a lock that no screen sees. Every secret the next phase does not
 * hold is filled with zeros, one that arrives too late included. [locks]
 * counts the locks so far and is read together with the phase, so an
 * answer cannot slip past a lock that happens at the same moment.
 */
class AdminDesk(private val locks: () -> Int) {
    @Volatile
    var phase: AdminPhase = AdminPhase.Closed
        private set

    fun send(event: AdminEvent) = send { event }

    /** Sends the event that `event` makes of the locks so far. */
    @Synchronized
    fun send(event: (locks: Int) -> AdminEvent) {
        val sent = event(locks())
        val before = phase
        val after = step(before, sent)
        phase = after
        val held = (after as? AdminPhase.Revealed)?.secret
        listOfNotNull((before as? AdminPhase.Revealed)?.secret, ((sent as? AdminEvent.Answered)?.answer as? AdminAnswer.Secret)?.secret)
            .filter { it !== held }
            .forEach { it.bytes.fill(0) }
    }
}

/** An invitation as its row shows it, every person by name. */
data class InvitationRow(
    val id: String,
    val state: InvitationState,
    val createdBy: String,
    val created: Long,
    val expires: Long,
    val usedBy: String?,
    val used: Long?,
)

fun invitationRows(invitations: List<InvitationView>): List<InvitationRow> = invitations.map {
    InvitationRow(
        id = it.invitation,
        state = it.state,
        createdBy = it.createdBy.shown(),
        created = it.created.millis(),
        expires = it.expires.millis(),
        usedBy = it.usedBy?.shown(),
        used = it.used?.millis(),
    )
}

private fun UserName.shown() = name.ifEmpty { email.ifEmpty { shortId(user) } }

/**
 * The text that passes an invitation on. Its reader goes by the shape of
 * each value and never by a label, so no label may hold a URL, and links
 * and commands stay as the command line prints them. Signing up spends the
 * token, so the command after it goes without.
 */
fun invitationShareText(invitation: InvitationToken, serverUrl: String, orgName: String, expires: String, text: (Int, Array<out Any>) -> String): String {
    fun worded(id: Int, vararg args: Any) = text(id, args)
    val token = invitation.token.decodeToString()
    val join = "pasejo org join $serverUrl ${invitation.org} --fingerprint \"${invitation.fingerprint}\""
    return listOf(
        worded(R.string.invitation_share, orgName, expires),
        "",
        "${worded(R.string.invitation_share_server)}: $serverUrl",
        "${worded(R.string.setup_org)}: ${invitation.org}",
        "${worded(R.string.setup_genesis)}: ${invitation.genesis}",
        "${worded(R.string.invitation_share_fingerprint)}: ${invitation.fingerprint}",
        "${worded(R.string.invitation_share_token)}: $token",
        "",
        worded(R.string.invitation_share_account),
        "$serverUrl/console/#invitation=$token",
        "$join --invitation $token",
        "",
        worded(R.string.invitation_share_signup),
        "$serverUrl/auth/signup?invitation=$token",
        worded(R.string.invitation_share_signed_up),
        "$serverUrl/console/",
        join,
    ).joinToString("\n")
}

/** Why `url` cannot be a webhook's, or `null`; the server checks further, such as whether the host is public. */
fun webhookUrlProblem(url: String): Int? {
    val parsed = try {
        URI(url.trim())
    } catch (_: URISyntaxException) {
        null
    }
    val fits = parsed?.scheme.equals("https", ignoreCase = true) && !parsed?.host.isNullOrEmpty()
    return if (fits) null else R.string.webhook_url_invalid
}

/** The text of a refusal that means more for `action` than for any other request, or `null`. */
fun adminActionRefusal(action: AdminAction, error: Throwable): Int? = when (action) {
    AdminAction.CreateInvitation -> when ((error as? MobileException.Plan)?.refusal) {
        PlanRefusal.LIMIT -> R.string.invitation_plan_limit
        PlanRefusal.LAPSED, PlanRefusal.LAPSED_LIMIT -> R.string.invitation_plan_lapsed
        else -> null
    }
    is AdminAction.RevokeInvitation -> R.string.invitation_revoke_gone.takeIf { error is MobileException.NotFound }
    is AdminAction.RevokeScimToken -> R.string.scim_revoke_gone.takeIf { error is MobileException.NotFound }
    is AdminAction.SetWebhook -> R.string.webhook_url_refused.takeIf { error is MobileException.Refused }
    AdminAction.RotateWebhook, AdminAction.RemoveWebhook -> R.string.webhook_gone.takeIf { error is MobileException.NotFound }
    AdminAction.CreateScimToken -> null
}

/** What a section lists. */
sealed interface AdminContent {
    data class Invitations(val rows: List<InvitationRow>) : AdminContent
    data class ScimTokens(val rows: List<ScimTokenView>) : AdminContent
    data class Webhook(val webhook: WebhookView?) : AdminContent
}

/**
 * The administration's screens over [MainEnvironment.adminDesk]: what the
 * open section lists, and the requests behind it. `refused` is called when
 * the server refused one, since the person may be no admin any more.
 */
class Administration(private val env: MainEnvironment, private val render: () -> Unit, private val refused: () -> Unit) {
    /** What [section] listed after the [locks]th lock, and why the last load failed. Only memory holds it, and only while the stores are open. */
    private data class Loaded(val section: AdminSection, val locks: Int, val content: AdminContent?, val problem: String?)

    private var loaded: Loaded? = null
    private val desk get() = env.adminDesk

    fun forget() {
        loaded = null
    }

    /** Lists the open section again with the next render, which keeps what it shows until the answer arrives. */
    fun refresh() {
        loaded = loaded?.copy(locks = STALE)
    }

    /** The screen of a secret shown once, or `null`; it needs nothing from the server. */
    fun revealedRoute(): Route? = (desk.phase as? AdminPhase.Revealed)?.secret?.let {
        Route.Revealed(it.kind, it.bytes.decodeToString(), it.id, it.expires, it.share, it.copyAllowed)
    }

    /**
     * The open section, or `null` without one. Unless `waiting` for another
     * request, a section not listed since the last lock is listed now.
     */
    fun sectionRoute(device: DeviceInterface, waiting: Boolean): Route? {
        val section = openSection() ?: return null
        val known = loaded?.takeIf { it.section == section }
        val fresh = known?.locks == env.locks
        if (!fresh && !waiting) load(device, section)
        return route(known, loading = waiting || !fresh)
    }

    /** The open section while an action of it is on its way. */
    fun sendingRoute(): Route? = openSection()?.let { section -> route(loaded?.takeIf { it.section == section }, loading = true) }

    private fun openSection(): AdminSection? = when (val phase = desk.phase) {
        is AdminPhase.Listing -> phase.section
        is AdminPhase.Confirming -> phase.section
        is AdminPhase.Sending -> phase.section
        is AdminPhase.Revealed, AdminPhase.Closed -> null
    }

    private fun route(known: Loaded?, loading: Boolean): Route? {
        val problem = known?.problem.takeUnless { loading }
        val phase = desk.phase
        val lost = when (phase) {
            is AdminPhase.Listing -> phase.lost
            is AdminPhase.Confirming -> phase.lost
            is AdminPhase.Sending -> phase.lost
            is AdminPhase.Revealed, AdminPhase.Closed -> null
        }
        val message = (phase as? AdminPhase.Listing)?.message
        val confirm = (phase as? AdminPhase.Confirming)?.action
        return when (openSection()) {
            AdminSection.INVITATIONS -> Route.Invitations((known?.content as? AdminContent.Invitations)?.rows, loading, problem, message, lost, confirm)
            AdminSection.SCIM -> Route.ScimTokens((known?.content as? AdminContent.ScimTokens)?.rows, loading, problem, message, lost, confirm)
            AdminSection.WEBHOOK -> Route.Webhook(known?.content as? AdminContent.Webhook, loading, problem, message, lost, confirm)
            null -> null
        }
    }

    private fun load(device: DeviceInterface, section: AdminSection) {
        val before = env.locks
        // administer saves the log it fetched into the device state.
        env.background({ env.persisting { read(device, section) } }) { result ->
            if (openSection() != section || env.locks != before || env.device !== device) return@background render()
            val earlier = loaded?.takeIf { it.section == section }?.content
            loaded = result.fold({ Loaded(section, before, it, null) }, { Loaded(section, before, earlier, env.describe(it)) })
            if (result.exceptionOrNull() is MobileException.Refused) refused()
            render()
        }
    }

    private fun read(device: DeviceInterface, section: AdminSection): AdminContent = when (section) {
        AdminSection.INVITATIONS -> AdminContent.Invitations(invitationRows(device.invitations()))
        AdminSection.SCIM -> AdminContent.ScimTokens(device.scimTokens())
        AdminSection.WEBHOOK -> AdminContent.Webhook(device.webhook())
    }

    /**
     * Sends the action of [AdminPhase.Sending], for the organization named
     * `orgName`. The answer reaches the desk whatever became of the screen,
     * and the section is listed again after it: a request that failed may
     * still have reached the server.
     */
    fun send(device: DeviceInterface, orgName: String) {
        val action = (desk.phase as? AdminPhase.Sending)?.action ?: return
        env.background({
            var answer: AdminAnswer? = null
            try {
                env.persisting { perform(device, action, orgName).also { answer = it } }
            } catch (error: Exception) {
                // Only the save failed: what the server answered is known, and it answers a secret once.
                answer ?: throw error
            }
        }) { result ->
            val answer = result.getOrElse { error ->
                AdminAnswer.Refused(AdminMessage(adminActionRefusal(action, error)?.let { env.text(it) } ?: env.describe(error), Tone.ERROR))
            }
            if (env.device === device) {
                desk.send { AdminEvent.Answered(answer, it) }
            } else {
                (answer as? AdminAnswer.Secret)?.secret?.bytes?.fill(0)
            }
            refresh()
            if (result.exceptionOrNull() is MobileException.Refused) refused()
            // The screen in front may belong to an activity created since.
            env.requests.redrawLater()
        }
    }

    private fun perform(device: DeviceInterface, action: AdminAction, orgName: String): AdminAnswer = when (action) {
        AdminAction.CreateInvitation -> invited(device, device.createInvitation(), orgName)
        AdminAction.CreateScimToken -> device.createScimToken().let { secret(device, SecretKind.SCIM_TOKEN, it.token, it.tokenId) }
        is AdminAction.SetWebhook -> device.setWebhook(action.url.trim()).secret
            ?.let { secret(device, SecretKind.WEBHOOK_SECRET, it) }
            ?: AdminAnswer.Done(AdminMessage(env.text(R.string.webhook_saved), Tone.INFO))
        is AdminAction.RevokeInvitation -> AdminAnswer.Done().also { device.revokeInvitation(action.id) }
        is AdminAction.RevokeScimToken -> AdminAnswer.Done().also { device.revokeScimToken(action.id) }
        AdminAction.RotateWebhook -> secret(device, SecretKind.WEBHOOK_SECRET, device.rotateWebhook())
        AdminAction.RemoveWebhook -> AdminAnswer.Done().also { device.removeWebhook() }
    }

    private fun invited(device: DeviceInterface, invitation: InvitationToken, orgName: String): AdminAnswer {
        val expires = invitation.expires.millis()
        val copyAllowed = copyAllowed(device)
        val share = if (copyAllowed) invitationShareText(invitation, device.serverUrl(), orgName, dateTime(expires)) { id, args -> env.text(id, *args) } else null
        return AdminAnswer.Secret(ShownSecret(SecretKind.INVITATION, invitation.token, invitation.invitation, expires, share, copyAllowed))
    }

    private fun secret(device: DeviceInterface, kind: SecretKind, bytes: ByteArray, id: String = "") =
        AdminAnswer.Secret(ShownSecret(kind, bytes, id, copyAllowed = copyAllowed(device)))

    private fun copyAllowed(device: DeviceInterface) = env.managed.allowCopy && runCatching { device.allowCopy() }.isSuccess

    private companion object {
        /** The lock count of a section that is to be listed again, which no lock has. */
        const val STALE = -1
    }
}
