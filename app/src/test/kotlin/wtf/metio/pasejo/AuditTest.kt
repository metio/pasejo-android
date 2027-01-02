// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import wtf.metio.pasejo.core.AuditFailure
import wtf.metio.pasejo.core.AuditRefusal
import wtf.metio.pasejo.core.AuditVerification
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OfflineReadPeriod

/** The shaping of audit events and what each answer makes of a trail. */
class AuditTest {
    private fun row(event: wtf.metio.pasejo.core.AuditEventView) = auditRowOf(event, mapOf("store-known-to-the-phone" to "team"))

    @Test
    fun theActorIsANameOrAShortIdOrNobody() {
        assertEquals("Ann", row(auditEvent(1u, actorName = "Ann")).actor)
        assertEquals("01234567", row(auditEvent(1u, actorUser = "0123456789abcdef", actorName = null)).actor)
        assertEquals("01234567", row(auditEvent(1u, actorUser = "0123456789abcdef", actorName = "")).actor)
        assertNull(row(auditEvent(1u, actorUser = null, actorName = null)).actor)
        assertEquals("89abcdef", row(auditEvent(1u, actorDevice = "89abcdef01234567")).device)
    }

    @Test
    fun onlyTheKnownOutcomesAreTranslated() {
        assertEquals(AuditOutcome.Ok, row(auditEvent(1u, outcome = "ok")).outcome)
        assertEquals(AuditOutcome.Denied, row(auditEvent(1u, outcome = "denied")).outcome)
        assertEquals(AuditOutcome.Other("error"), row(auditEvent(1u, outcome = "error")).outcome)
    }

    @Test
    fun theActionAndTheDetailStayAsTheServerWroteThem() {
        val shaped = row(auditEvent(1u, action = "denied", detail = "ok"))
        assertEquals("denied", shaped.action)
        assertEquals("ok", shaped.detail)
    }

    @Test
    fun aStoreHasItsLabelOrItsShortId() {
        assertEquals("team", row(auditEvent(1u, store = "store-known-to-the-phone")).store)
        assertEquals("fedcba98", row(auditEvent(1u, store = "fedcba9876543210")).store)
        assertNull(row(auditEvent(1u)).store)
    }

    @Test
    fun periodsAndSummariesConvert() {
        assertEquals(OfflinePeriod(5, null), offlinePeriodOf(OfflineReadPeriod(5u, null)))
        assertEquals(OfflinePeriod(5, 9), offlinePeriodOf(OfflineReadPeriod(5u, 9u)))
        val verification = AuditVerification(4u, 2u, 1u, 9u, 3u, 8u)
        assertEquals(AuditSummary(4, 2, 1, 9, 3, 8), auditSummaryOf(verification, AuditTab.ORGANIZATION))
        assertEquals(AuditSummary(4, 2, null, 9, 3, 8), auditSummaryOf(verification, AuditTab.ACCOUNT))
    }

    private val tampered = Result.failure<AuditSummary>(MobileException.AuditFailed(AuditFailure.CHAIN, "altered"))
    private val outage = Result.failure<AuditSummary>(MobileException.Network("down"))
    private val intact = Result.success(AuditSummary(1, 1, 0, 250, null, null))
    private val word = { error: Throwable -> error::class.simpleName.orEmpty() }

    private fun phrase(error: Throwable) = errorText(error).let { (text, args) -> Phrase(text, args) }

    private fun phrase(answer: Result<*>) = phrase(answer.exceptionOrNull()!!)

    /** The check after a verification that answered with `answer` over `chain`. */
    private fun verified(chain: AuditChain, answer: Result<AuditSummary>): AuditChain {
        val running = AuditCheck.Running(chain.check)
        return chain.copy(check = running).verified(running, answer, ::phrase)
    }

    @Test
    fun anOutageIsNoStatementAboutTheTrail() {
        val chain = verified(AuditChain(), outage)
        assertEquals(AuditCheck.Interrupted(phrase(outage)), chain.check)
        assertNull(chain.check.distrust)
    }

    @Test
    fun onlyASuccessTakesAFailedVerificationBack() {
        val untrusted = verified(AuditChain(), tampered)
        assertEquals(AuditCheck.Untrusted(phrase(tampered)), untrusted.check)
        assertEquals(untrusted.check, AuditCheck.Running(untrusted.check).distrust)
        assertEquals(untrusted.check, verified(untrusted, outage).check)
        val refused = verified(untrusted, Result.failure(MobileException.Audit(AuditRefusal.NOT_OFFERED)))
        assertEquals(AuditPages.Unavailable(AuditUnavailable.NOT_OFFERED), refused.pages)
        assertEquals(untrusted.check, refused.check)
        assertNull(verified(untrusted, intact).check.distrust)
    }

    @Test
    fun anAnswerNobodyWaitsForChangesNothing() {
        val waiting = AuditChain(AuditPages.Reading(null), AuditCheck.Running(AuditCheck.NotRun))
        assertSame(waiting, waiting.verified(AuditCheck.Running(AuditCheck.NotRun), intact, ::phrase))
        assertSame(waiting, waiting.answered(AuditPages.Reading(null), AuditRead.FIRST, Result.failure(MobileException.Network("down")), word))
    }

    @Test
    fun theNewestEventsStartAPageBeforeTheLastVerifiedOne() {
        assertEquals(AuditRead(150), verified(AuditChain(), intact).newest)
        assertEquals(AuditRead(0), verified(AuditChain(), Result.success(AuditSummary(1, 1, 0, 3, null, null))).newest)
        assertNull(AuditChain().newest)
    }
}
