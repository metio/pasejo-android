// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.AuditEventView
import wtf.metio.pasejo.core.AuditPageView
import wtf.metio.pasejo.core.AuditRefusal
import wtf.metio.pasejo.core.AuditVerification
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OfflineReadPeriod

/** The two audit trails the phone reads: the organization's and the signed-in account's own. */
enum class AuditTab { ORGANIZATION, ACCOUNT }

/** How an event ended. Only the two outcomes every reader meets are translated; [Other] stays as the server wrote it. */
sealed interface AuditOutcome {
    data object Ok : AuditOutcome
    data object Denied : AuditOutcome
    data class Other(val text: String) : AuditOutcome
}

/**
 * One event of a trail. [actor] is `null` for what the server did itself,
 * [time] is in milliseconds since the epoch, and [action] and [detail]
 * stay as the server wrote them.
 */
data class AuditRow(
    val seq: Long,
    val time: Long,
    val actor: String?,
    val device: String?,
    val action: String,
    val outcome: AuditOutcome,
    val store: String?,
    val detail: String?,
)

/** When the organization allowed offline reads; [until] is `null` while it still does. */
data class OfflinePeriod(val from: Long, val until: Long?)

/**
 * What a verification covered: the [events] and [checkpoints] it checked,
 * the [cosignatures] on the organization's trail alone, the last verified
 * event [lastSeq], and the event [anchoredSeq] that the audit tree head
 * [tree] vouches for.
 */
data class AuditSummary(
    val events: Long,
    val checkpoints: Long,
    val cosignatures: Long?,
    val lastSeq: Long?,
    val tree: Long?,
    val anchoredSeq: Long?,
)

/** Why the phone is shown no trail. */
enum class AuditUnavailable { NOT_OFFERED, NOT_PERMITTED }

/** Which events to read: those after [since], put behind the ones shown when they [append]. */
data class AuditRead(val since: Long, val append: Boolean = false) {
    companion object {
        /** The oldest events the server keeps. */
        val FIRST = AuditRead(0)
    }
}

/** The events read so far, where the next page starts ([next], `null` at the end), and the organization's offline-read periods. */
data class AuditEvents(val rows: List<AuditRow>, val next: Long?, val periods: List<OfflinePeriod>)

/** How far reading a trail got. A read that runs or failed keeps the events shown before it. */
sealed interface AuditPages {
    val events: AuditEvents? get() = null

    /** Nothing was read since the stores opened. */
    data object Unread : AuditPages

    /** A read runs. Its identity tells the answer it waits for from the one of a read that was given up. */
    class Reading(override val events: AuditEvents?) : AuditPages
    data class Read(override val events: AuditEvents) : AuditPages

    /** The last read, [read], failed for the reason [problem]. */
    data class Failed(override val events: AuditEvents?, val read: AuditRead, val problem: String) : AuditPages
    data class Unavailable(val why: AuditUnavailable) : AuditPages
}

/**
 * What is known about a trail holding together, as a whole and never about
 * single events. It outlives the screen and its language, so a problem is
 * worded where it is shown.
 */
sealed interface AuditCheck {
    data object NotRun : AuditCheck

    /**
     * A verification runs after the state [before]. Its identity tells the
     * answer it waits for from the one of a verification that was given up.
     */
    class Running(val before: AuditCheck) : AuditCheck
    data class Verified(val summary: AuditSummary) : AuditCheck

    /** The verification ended without an answer about the trail, as in an outage. */
    data class Interrupted(val problem: Phrase) : AuditCheck

    /** The trail failed verification, so its events cannot be trusted. */
    data class Untrusted(val problem: Phrase) : AuditCheck
}

/** The failed verification that still stands: only a later one that succeeds takes it back. */
val AuditCheck.distrust: AuditCheck.Untrusted?
    get() = when (this) {
        is AuditCheck.Untrusted -> this
        is AuditCheck.Running -> before as? AuditCheck.Untrusted
        else -> null
    }

/** What the verifications of the trails of [device] said; a check names nobody, so it stays while the stores are locked. */
data class AuditChecks(val device: DeviceInterface, private val checks: Map<AuditTab, AuditCheck> = emptyMap()) {
    fun of(tab: AuditTab): AuditCheck = checks[tab] ?: AuditCheck.NotRun
    fun with(tab: AuditTab, check: AuditCheck) = copy(checks = checks + (tab to check))
}

/** One trail on the audit screen: the events read and what the last verification said. */
data class AuditChain(val pages: AuditPages = AuditPages.Unread, val check: AuditCheck = AuditCheck.NotRun) {
    /** Whether the trail can be verified now. */
    val verifiable: Boolean get() = check !is AuditCheck.Running && pages !is AuditPages.Unavailable

    /** The read of the newest events, once a verification said where the trail ends. */
    val newest: AuditRead?
        get() = (check as? AuditCheck.Verified)?.summary?.lastSeq?.let { AuditRead((it - AUDIT_PAGE).coerceAtLeast(0)) }

    /** The trail once the read [reading] of `read` answered; an answer nobody waits for any more changes nothing. */
    fun answered(reading: AuditPages.Reading, read: AuditRead, answer: Result<AuditEvents>, describe: (Throwable) -> String): AuditChain {
        if (pages !== reading) return this
        val before = reading.events
        return copy(
            pages = answer.fold(
                {
                    AuditPages.Read(
                        when {
                            before == null || read == AuditRead.FIRST -> it
                            read.append -> it.copy(rows = before.rows + it.rows, periods = before.periods)
                            else -> it.copy(periods = before.periods)
                        },
                    )
                },
                { error -> unavailable(error)?.let(AuditPages::Unavailable) ?: AuditPages.Failed(before, read, describe(error)) },
            ),
        )
    }

    /** The trail once the verification [running] answered with `answer`. */
    fun verified(running: AuditCheck.Running, answer: Result<AuditSummary>, phrase: (Throwable) -> Phrase): AuditChain {
        if (check !== running) return this
        return answer.fold(
            { copy(check = AuditCheck.Verified(it)) },
            { error ->
                val refused = unavailable(error)
                when {
                    error is MobileException.AuditFailed -> copy(check = AuditCheck.Untrusted(phrase(error)))
                    refused != null -> AuditChain(AuditPages.Unavailable(refused), running.distrust ?: AuditCheck.NotRun)
                    // Worded also behind a standing failure, since wording an unexpected error logs it.
                    else -> copy(check = phrase(error).let { running.distrust ?: AuditCheck.Interrupted(it) })
                }
            },
        )
    }
}

/** How many events one page reads. */
const val AUDIT_PAGE = 100L

private fun unavailable(error: Throwable): AuditUnavailable? = when ((error as? MobileException.Audit)?.refusal) {
    AuditRefusal.NOT_PERMITTED -> AuditUnavailable.NOT_PERMITTED
    AuditRefusal.NOT_OFFERED -> AuditUnavailable.NOT_OFFERED
    null -> null
}

/** Shapes `event` for the screen; `labels` maps the IDs of the stores this phone opened to their labels. */
fun auditRowOf(event: AuditEventView, labels: Map<String, String>): AuditRow = AuditRow(
    seq = event.seq.toLong(),
    time = event.time.millis(),
    actor = event.actorName?.ifEmpty { null } ?: event.actorUser?.let(::shortId),
    device = event.actorDevice?.let(::shortId),
    action = event.action,
    outcome = when (event.outcome) {
        "ok" -> AuditOutcome.Ok
        "denied" -> AuditOutcome.Denied
        else -> AuditOutcome.Other(event.outcome)
    },
    store = event.store?.let { labels[it] ?: shortId(it) },
    detail = event.detail,
)

fun offlinePeriodOf(period: OfflineReadPeriod) = OfflinePeriod(period.from.millis(), period.until?.millis())

/** Shapes `verification`; devices co-sign the organization's checkpoints alone, so an account's summary names no co-signatures. */
fun auditSummaryOf(verification: AuditVerification, tab: AuditTab) = AuditSummary(
    events = verification.events.toLong(),
    checkpoints = verification.checkpoints.toLong(),
    cosignatures = verification.cosignatures.toLong().takeIf { tab == AuditTab.ORGANIZATION },
    lastSeq = verification.lastSeq?.toLong(),
    tree = verification.tree?.toLong(),
    anchoredSeq = verification.anchoredSeq?.toLong(),
)

/**
 * Reads one page of the trail of `tab` from the server, which records the
 * read in the trail itself. The organization's offline-read periods, which
 * may change the device state, are read with the first page and with any
 * page while no events are `shown`, so events never stand without them.
 */
fun DeviceInterface.readAudit(tab: AuditTab, read: AuditRead, shown: AuditEvents?): AuditEvents {
    val since = read.since.toULong()
    val limit = AUDIT_PAGE.toUInt()
    val periods = if (tab == AuditTab.ORGANIZATION && (shown == null || read == AuditRead.FIRST)) offlineReadPeriods().map(::offlinePeriodOf) else emptyList()
    val page: AuditPageView = when (tab) {
        AuditTab.ORGANIZATION -> orgAuditPage(since, limit)
        AuditTab.ACCOUNT -> accountAuditPage(since, limit)
    }
    val labels = stores().associate { it.id to it.label }
    return AuditEvents(page.events.map { auditRowOf(it, labels) }, page.next?.toLong(), periods)
}

/** Verifies the trail of `tab` from where the last verification ended. */
fun DeviceInterface.verifyAudit(tab: AuditTab): AuditSummary = auditSummaryOf(
    when (tab) {
        AuditTab.ORGANIZATION -> verifyOrgAudit()
        AuditTab.ACCOUNT -> verifyAccountAudit()
    },
    tab,
)
