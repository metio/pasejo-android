// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditLaneTest {
    private val executor = ArrayDeque<Runnable>()
    private val main = ArrayDeque<Runnable>()
    private val events = mutableListOf<String>()
    private var saveError: Exception? = null
    private val lane = AuditLane(executor::addLast, main::addLast) {
        events += "save"
        saveError?.let { throw it }
    }
    private var answer: Result<Int>? = null

    private fun run(work: () -> Int) {
        lane.run({
            events += "work"
            work()
        }) {
            events += "done"
            answer = it
        }
    }

    @Test
    fun theWorkRunsOnTheExecutorAndTheAnswerOnTheMainThread() {
        run { 1 }
        assertTrue(events.isEmpty())
        executor.removeFirst().run()
        assertEquals(listOf("work", "save"), events)
        assertEquals(null, answer)
        main.removeFirst().run()
        assertEquals(Result.success(1), answer)
    }

    @Test
    fun theScreenInFrontHearsOfAnAnswerOnceItIsKept() {
        lane.answered = { events += "answered" }
        run { 1 }
        executor.removeFirst().run()
        main.removeFirst().run()
        assertEquals(listOf("work", "save", "done", "answered"), events)
    }

    @Test
    fun aFailureIsSavedTooAndHidesAFailingSave() {
        val error = IllegalStateException("altered")
        saveError = java.io.IOException("disk full")
        run { throw error }
        executor.removeFirst().run()
        main.removeFirst().run()
        assertEquals(listOf("work", "save", "done"), events)
        assertSame(error, answer?.exceptionOrNull())
        assertSame(saveError, error.suppressed.single())
    }

    @Test
    fun aFailingSaveAfterASuccessIsReported() {
        saveError = java.io.IOException("disk full")
        run { 1 }
        executor.removeFirst().run()
        main.removeFirst().run()
        assertSame(saveError, answer?.exceptionOrNull())
    }
}
