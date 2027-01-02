// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.maxFoundingNote

/** An organization this phone joins without asking the person, by where its values come from. */
sealed interface JoinTarget {
    val org: String
    val fingerprint: String

    /** The organization the device pinned, for a device the server no longer knows. */
    data class Pinned(override val org: String, override val fingerprint: String) : JoinTarget

    /** The managed configuration names both values, so the person can change neither. */
    data class Managed(override val org: String, override val fingerprint: String) : JoinTarget

    /** The values of the set-up, where the managed configuration may have filled one. */
    data class SetUp(override val org: String, override val fingerprint: String) : JoinTarget
}

/**
 * The organization to join by itself, or `null` when the person has to
 * choose one. A pinned one rules out every other source, since the core
 * joins no second organization.
 */
fun joinTarget(pinned: JoinTarget.Pinned?, managed: ManagedConfig, setup: SetupValues): JoinTarget? {
    if (pinned != null) return pinned
    val org = managed.organization ?: setup.org
    val fingerprint = managed.genesisHash ?: setup.genesis
    return when {
        org.isEmpty() || fingerprint.isEmpty() -> null
        managed.organization != null && managed.genesisHash != null -> JoinTarget.Managed(org, fingerprint)
        else -> JoinTarget.SetUp(org, fingerprint)
    }
}

/** What the join form holds. The token is a secret, so the text of a draft leaves it out. */
data class JoinDraft(val org: String = "", val fingerprint: String = "", val token: String = "") {
    override fun toString() = "JoinDraft(org=$org, fingerprint=$fingerprint, token=${if (token.isEmpty()) "none" else "…"})"
}

/** What became of an invitation the join form sent and no longer holds. */
enum class SpentToken {
    /** The server knows no such open invitation. */
    UNUSABLE,

    /** It was for another organization, and is used up. */
    OTHER_ORGANIZATION,

    /** The join failed without saying whether the server took it. */
    UNKNOWN,
}

/**
 * How far the person got in giving a signed-in phone an organization. It
 * lives in memory alone, in [AppSession], so it outlives a rotation and
 * never reaches the phone's storage with the token of a draft.
 */
sealed interface MembershipStep {
    /** Nothing is open: a known organization is joined by itself, and store files are in front without one. */
    data object Closed : MembershipStep

    /** The organization pinned or managed did not take the join, which runs again only when asked. */
    data class JoinFailed(val error: Throwable) : MembershipStep

    /** Founding or joining; [problem] says why the last founding did not finish. */
    data class Choosing(val problem: String? = null) : MembershipStep

    /** The name of the organization to found. */
    data class Naming(val name: String = "", val problem: String? = null) : MembershipStep

    /** A request to the server's operator to let the account found one. */
    data class Requesting(val note: String = "", val problem: String? = null) : MembershipStep

    /**
     * The organization to join. [problem] says why the last join failed,
     * [spent] what became of the token it sent, and [pasteProblem] why a
     * pasted text was not taken.
     */
    data class Joining(
        val draft: JoinDraft = JoinDraft(),
        val problem: String? = null,
        val spent: SpentToken? = null,
        val pasteProblem: String? = null,
    ) : MembershipStep

    /** The join form enrolled the phone, which waits for an admin; [invited] says whether it was given an invitation, which the core redeems unless the person is a member already. */
    data class Joined(val invited: Boolean) : MembershipStep
}

/** What the main screen does for a signed-in device without an organization. */
sealed interface MembershipView {
    data class Join(val target: JoinTarget) : MembershipView
    data class Show(val route: Route) : MembershipView

    /** The store files are in front. */
    data object Files : MembershipView
}

/**
 * Founds the organization `prepare` begins, or names when it waits
 * already, and answers its name. Runs inside a request.
 *
 * The device state is saved before the request, so an app that ends after
 * it finishes the same founding at the next start instead of founding a
 * second organization; a save that fails sends nothing. The phone may be in
 * its organization although the save after the answer failed, which is no
 * failed founding.
 */
fun Platform.settleFounding(device: DeviceInterface, prepare: () -> String): String {
    val name = prepare()
    save()
    runCatching { persisting { device.finishFounding() } }.onFailure { if (device.organization() == null) throw it }
    return name
}

/**
 * Gives a signed-in phone its organization: joins the one that is known,
 * and otherwise lets the person found or join one. [env] holds the step;
 * [shown] is the route in front, `show` draws another, and `joined` runs
 * once the phone has an organization.
 */
class Membership(
    private val env: MainEnvironment,
    private val shown: () -> Route,
    private val show: (Route) -> Unit,
    private val render: () -> Unit,
    private val joined: () -> Unit,
) {
    private enum class Asking { RUNNING, ANSWERED, STALE }

    /** What the server said about the account of [device] founding an organization: `null` while it said nothing. */
    private data class Answer(val device: DeviceInterface, val asking: Asking, val founding: Founding? = null)

    private var answer: Answer? = null
    private var step: MembershipStep by env::membership

    /** Why the join of the pinned or managed organization failed. */
    val joinError: Throwable? get() = (step as? MembershipStep.JoinFailed)?.error

    private fun listsFiles() = env.vault.files.listed().isNotEmpty()

    /** What to do for `device`, which is signed in and has no organization the server knows it in. */
    fun view(device: DeviceInterface): MembershipView {
        val pinned = device.organization()?.let { JoinTarget.Pinned(it, device.genesis().orEmpty()) }
        // The core joins nothing while a founding waits, so it comes before every organization to join.
        val waits = if (pinned == null) device.pendingFounding() else null
        val managed = env.managed
        val target = if (waits == null) joinTarget(pinned, managed, env.setup) else null
        val files = listsFiles()
        val current = settled(step, target, waits != null, managed, files, answer?.takeIf { it.device === device }?.founding)
        step = current
        val url = device.serverUrl()
        return when (current) {
            MembershipStep.Closed, is MembershipStep.Joined -> if (target != null) MembershipView.Join(target) else MembershipView.Files
            is MembershipStep.JoinFailed -> MembershipView.Files
            is MembershipStep.Choosing -> MembershipView.Show(choice(device, url, waits, current, files))
            is MembershipStep.Naming -> MembershipView.Show(Route.FoundOrganization(current.name, current.problem, serverDecides = answer?.founding?.mayFound == null))
            is MembershipStep.Requesting -> MembershipView.Show(Route.RequestFounding(current.note, maxFoundingNote().toInt(), current.problem))
            is MembershipStep.Joining -> MembershipView.Show(
                Route.JoinOrganization(
                    url,
                    current.draft,
                    orgManaged = managed.organization != null,
                    fingerprintManaged = managed.genesisHash != null,
                    current.problem,
                    current.spent,
                    current.pasteProblem,
                    cancellable = files || !managed.namesOrganization,
                ),
            )
        }
    }

    private fun choice(device: DeviceInterface, url: String, waits: String?, current: MembershipStep.Choosing, files: Boolean): Route.Choice {
        val known = answer?.takeIf { it.device === device && waits == null }
        return Route.Choice(
            url,
            known?.founding,
            asking = waits == null && (known == null || (known.asking == Asking.RUNNING && known.founding == null)),
            waits,
            current.problem,
            cancellable = files,
        )
    }

    /** The step that `step` comes to, given what is known of the phone's organization by now. */
    private fun settled(step: MembershipStep, target: JoinTarget?, waits: Boolean, managed: ManagedConfig, files: Boolean, founding: Founding?): MembershipStep {
        val idle = step is MembershipStep.Closed || step is MembershipStep.JoinFailed || step is MembershipStep.Joined
        return when {
            // Nothing is left to choose. Without store files to show, a join that failed runs again.
            target is JoinTarget.Pinned || target is JoinTarget.Managed -> if (step is MembershipStep.JoinFailed && files) step else MembershipStep.Closed
            waits -> if (step is MembershipStep.Choosing) step else if (idle && files) MembershipStep.Closed else MembershipStep.Choosing()
            idle && (target != null || files) -> MembershipStep.Closed
            // The managed configuration names one of the two, which rules out founding.
            managed.namesOrganization -> joining(step as? MembershipStep.Joining ?: MembershipStep.Joining(), managed)
            idle -> MembershipStep.Choosing()
            step is MembershipStep.Naming && founding?.mayFound == false -> MembershipStep.Choosing(step.problem)
            step is MembershipStep.Requesting && founding?.mayRequest == false -> MembershipStep.Choosing(step.problem)
            else -> step
        }
    }

    /** The form with the managed values in place. */
    private fun joining(step: MembershipStep.Joining, managed: ManagedConfig): MembershipStep.Joining {
        val draft = step.draft
        return step.copy(draft = draft.copy(org = managed.organization ?: draft.org, fingerprint = managed.genesisHash ?: draft.fingerprint))
    }

    /** Asks the server whether the account may found an organization, once the route that needs the answer is drawn. */
    fun asked(route: Route) {
        val device = env.device ?: return
        val needed = (route is Route.Choice && route.pendingFounding == null) || route is Route.FoundOrganization || route is Route.RequestFounding
        val known = answer?.takeIf { it.device === device }
        if (!needed || (known != null && known.asking != Asking.STALE)) return
        answer = Answer(device, Asking.RUNNING, known?.founding)
        env.background({ device.founding() }) { result ->
            // A server that cannot say leaves the founding to its answer.
            if (answer?.device === device) answer = Answer(device, Asking.ANSWERED, result.getOrNull())
            render()
        }
    }

    /** The operator may have decided a request while the app was away. */
    fun resumed() {
        answer = answer?.takeUnless { it.asking == Asking.RUNNING }?.copy(asking = Asking.STALE) ?: answer
    }

    /** The phone has an organization, so nothing is left to choose. What the join form said about the wait for an admin stays. */
    fun belongs() {
        if (step !is MembershipStep.Joined) step = MembershipStep.Closed
        answer = null
    }

    /** The server device is another one or gone. */
    fun forget() {
        step = MembershipStep.Closed
        answer = null
    }

    /** The person signed in, which opens the choice unless an organization to join is known. */
    fun signedIn() {
        val current = step
        val values = JoinDraft(env.managed.organization ?: env.setup.org, env.managed.genesisHash ?: env.setup.genesis)
        val known = joinTarget(null, env.managed, env.setup) != null
        step = when {
            // The set-up's values did not fail the join for being wrong if the session ended.
            current is MembershipStep.Joining && known && current.draft == values && current.spent == null -> MembershipStep.Closed
            current is MembershipStep.Joining -> current.copy(problem = null)
            current is MembershipStep.Closed && known -> current
            current is MembershipStep.JoinFailed || current is MembershipStep.Joined -> current
            else -> MembershipStep.Choosing()
        }
    }

    /** What the phone waits for after the join form enrolled it. */
    val waiting: Int?
        get() = (step as? MembershipStep.Joined)?.let { if (it.invited) R.string.locked_invited else R.string.locked_not_invited }

    /** The organization lists the phone as active, so it waits for nobody. */
    fun active() {
        step = MembershipStep.Closed
    }

    fun openChoice() = open(MembershipStep.Choosing())
    fun openFounding() = open(MembershipStep.Naming())
    fun openRequest() = open(MembershipStep.Requesting())

    /** Opens the join form with what the set-up holds. */
    fun openJoin() = open(MembershipStep.Joining(JoinDraft(env.setup.org, env.setup.genesis)))

    /**
     * Whether a request rules out the next action. The question whether the
     * account may found does not, since joining depends on no answer to it.
     */
    private val blocked: Boolean get() = env.requests.busy && (answer?.asking != Asking.RUNNING || shown() is Route.Busy)

    private fun open(next: MembershipStep) = move { next }

    private fun move(next: (MembershipStep) -> MembershipStep) {
        if (blocked) return
        step = next(step)
        // The step is drawn from the device, which the running question holds until its answer.
        if (env.requests.busy) show(Route.Busy(env.text(R.string.founding_checking)))
        render()
    }

    /** Joins again after [joinError]. */
    fun retry() {
        step = MembershipStep.Closed
        render()
    }

    /**
     * Leaves a step for the choice, and the choice for the store files.
     * Values of the set-up go with the form that held them, or they would be
     * joined by themselves again.
     */
    fun back() = move { current ->
        if (current is MembershipStep.Joining) env.setup = env.setup.copy(org = "", genesis = "")
        if (current is MembershipStep.Choosing || env.managed.namesOrganization) MembershipStep.Closed else MembershipStep.Choosing()
    }

    /** Founds the organization `name` with this phone as its first device. */
    fun found(name: String) {
        if (blocked || name.isBlank()) return
        settle(name.trim()) { it.beginFounding(name.trim()) }
    }

    /** Finishes the founding kept in the device state, whose answer was lost or whose request was never sent. */
    fun finishFounding() {
        if (env.requests.busy) return
        val waits = env.device?.pendingFounding() ?: return render()
        settle(waits) { waits }
    }

    private fun settle(name: String, prepare: (DeviceInterface) -> String) {
        val device = env.device ?: return render()
        show(Route.Busy(env.text(R.string.sign_up_founding)))
        // The step that follows a failure depends on the device, which only a request reads while another may run.
        env.background({ runCatching { env.settleFounding(device) { prepare(device) } } to device.pendingFounding() }) { result ->
            result.onFailure { failedFounding(name, it, waits = true) }
            result.onSuccess { (founded, waits) ->
                founded.onFailure { failedFounding(name, it, waits != null) }
                founded.onSuccess {
                    step = MembershipStep.Closed
                    joined()
                }
            }
        }
    }

    private fun failedFounding(name: String, error: Throwable, waits: Boolean) {
        val again = (error as? MobileException.Invalid)?.reason == InvalidReason.ORGANIZATION_NAME ||
            (error as? MobileException.Founding)?.refusal == FoundingRefusal.CLOCK_SET_BACK
        step = if (again && !waits) MembershipStep.Naming(name, env.describe(error)) else MembershipStep.Choosing(env.describe(error))
        // The refusal may come with a request for early access to offer.
        resumed()
        render()
    }

    /** Asks the operator to let the account found organizations; the core refuses a note the server would refuse. */
    fun sendRequest(note: String) {
        if (blocked) return
        val device = env.device ?: return render()
        show(Route.Busy(env.text(R.string.founding_requesting)))
        env.background({ device.requestFounding(note.trim().ifEmpty { null }) }) { result ->
            step = result.fold({ MembershipStep.Choosing() }, { MembershipStep.Requesting(note, env.describe(it)) })
            resumed()
            render()
        }
    }

    /** The join form in front and its step, which change without reading the device. */
    private fun form(change: (Route.JoinOrganization, MembershipStep.Joining) -> MembershipStep.Joining) {
        val route = shown() as? Route.JoinOrganization ?: return
        val current = step as? MembershipStep.Joining ?: return
        val next = change(route, current)
        step = next
        show(route.copy(draft = next.draft, problem = next.problem, spent = next.spent, pasteProblem = next.pasteProblem))
    }

    fun edit(draft: JoinDraft) = form { _, current -> current.copy(draft = draft) }

    /**
     * Fills the form from a pasted invitation and answers whether `text` is
     * done with. One for another server is, and nothing of it stays, since
     * its token must not reach this server.
     */
    fun paste(text: String): Boolean {
        var done = false
        form { route, current ->
            val managed = env.managed
            fun refused(problem: String?) = current.copy(pasteProblem = problem)
            when (val pasted = parseInvitation(text)) {
                PastedInvitation.Incomplete -> refused(if (text.isBlank()) null else env.text(R.string.paste_incomplete))
                PastedInvitation.Ambiguous -> refused(env.text(R.string.paste_ambiguous))
                is PastedInvitation.Found -> {
                    done = true
                    when {
                        !sameOrigin(pasted.server, route.server) -> refused(env.text(R.string.paste_other_server, pasted.server, route.server))
                        managed.organization != null && managed.organization != pasted.org -> refused(env.text(R.string.paste_other_organization))
                        else -> MembershipStep.Joining(JoinDraft(pasted.org, managed.genesisHash ?: pasted.fingerprint, pasted.token.orEmpty()))
                    }
                }
            }
        }
        return done
    }

    /** Joins what the form holds, redeeming its invitation if it has one. */
    fun send() {
        (step as? MembershipStep.Joining)?.let { send(it.draft) }
    }

    /** Joins without the invitation the form sent before. */
    fun sendWithoutInvitation() {
        (step as? MembershipStep.Joining)?.let { send(it.draft.copy(token = "")) }
    }

    /**
     * The token leaves the form before it is sent and comes back only after
     * a failure the core raises before it redeems one: the server spends a
     * token once, whatever becomes of the answer.
     */
    private fun send(draft: JoinDraft) {
        if (blocked || draft.org.isBlank() || draft.fingerprint.isBlank()) return
        val device = env.device ?: return render()
        val token = draft.token.trim()
        step = MembershipStep.Joining(draft.copy(token = ""))
        joining(device, draft.org.trim(), draft.fingerprint.trim(), token) { result ->
            val error = result.exceptionOrNull()
            step = if (error == null) MembershipStep.Joined(invited = token.isNotEmpty()) else failedJoin(draft, error)
            if (error == null) joined() else render()
        }
    }

    private fun failedJoin(draft: JoinDraft, error: Throwable): MembershipStep.Joining {
        val problem = env.describe(error)
        if (draft.token.isBlank() || beforeRedeeming(error)) return MembershipStep.Joining(draft, problem)
        val spent = when ((error as? MobileException.Invalid)?.reason) {
            InvalidReason.INVITATION_UNUSABLE -> SpentToken.UNUSABLE
            InvalidReason.INVITATION_FOR_OTHER_ORGANIZATION -> SpentToken.OTHER_ORGANIZATION
            else -> SpentToken.UNKNOWN
        }
        return MembershipStep.Joining(draft.copy(token = ""), problem, spent)
    }

    /** Whether the core raises `error` only before it sends a token. */
    private fun beforeRedeeming(error: Throwable) = when (error) {
        is MobileException.Invalid -> error.reason in BEFORE_REDEEMING
        is MobileException.Founding -> true
        else -> false
    }

    /**
     * Joins `target`, which nobody chose on this screen. Values of the
     * set-up that fail open the form to correct them; a pinned or managed
     * organization names its failure beside the store files, or fills the
     * screen without any, whose Retry joins again.
     */
    fun join(device: DeviceInterface, target: JoinTarget) = joining(device, target.org, target.fingerprint, token = "") { result ->
        val error = result.exceptionOrNull()
        when {
            error == null -> {
                step = MembershipStep.Closed
                joined()
            }
            target is JoinTarget.SetUp -> {
                step = MembershipStep.Joining(JoinDraft(target.org, target.fingerprint), env.describe(error))
                render()
            }
            listsFiles() -> {
                step = MembershipStep.JoinFailed(error)
                render()
            }
            else -> show(Route.Failed(env.describe(error)))
        }
    }

    private fun joining(device: DeviceInterface, org: String, fingerprint: String, token: String, done: (Result<Unit>) -> Unit) {
        show(Route.Busy(env.text(R.string.join_running)))
        env.background({
            env.persisting { if (token.isEmpty()) device.join(org, fingerprint) else device.joinWithInvitation(org, fingerprint, token) }
            Unit
        }, done)
    }

    private companion object {
        val BEFORE_REDEEMING = setOf(
            InvalidReason.NOT_AN_IDENTIFIER,
            InvalidReason.NOT_A_FINGERPRINT,
            InvalidReason.FINGERPRINT_MISMATCH,
            InvalidReason.OTHER_ORGANIZATION,
        )
    }
}

/** Whether the managed configuration names an organization, in whole or in part. */
private val ManagedConfig.namesOrganization: Boolean get() = organization != null || genesisHash != null
