// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileKeyStateTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var now = 0L
    private val state by lazy { FileKeyState(temp.root, { now }) }
    private val day = 24 * 60 * 60 * 1000L
    private val rotation = Rotation(RotationPhase.ADDING, 1, "age1pq1new", 0, "age1pq1old")

    @Test
    fun theFirstRotationIsDueAYearAfterTheKeysWereMade() {
        val created = 10 * day
        now = created + 364 * day
        assertFalse(state.due(created))
        now = created + 365 * day
        assertTrue(state.due(created))
        assertEquals(365L, ROTATION_INTERVAL_DAYS)
    }

    @Test
    fun withoutKeysNothingIsDue() {
        now = 1000 * day
        assertFalse(state.due(null))
    }

    @Test
    fun theNextRotationIsDueAYearAfterTheLastOneFinished() {
        now = 400 * day
        assertTrue(state.due(0))
        state.started(rotation)
        assertFalse("a rotation in progress is not started again", state.due(0))
        state.promote(rotation)
        state.finished()
        assertNull(state.rotation)
        assertEquals(1, state.generation)
        now += 364 * day
        assertFalse(state.due(0))
        now += day
        assertTrue(state.due(0))
    }

    @Test
    fun aRequestIsDueAtOnceAndAnsweredByTheStart() {
        now = 1
        assertFalse(state.due(0))
        state.request()
        assertTrue(state.requested)
        assertTrue(state.due(0))
        state.started(rotation)
        assertFalse(state.requested)
        assertFalse(state.due(0))
    }

    @Test
    fun theRotationSurvivesANewInstance() {
        val proven = rotation.copy(phase = RotationPhase.REMOVING, proven = setOf("a", "b"))
        state.save(proven)
        val again = FileKeyState(temp.root)
        assertEquals(proven, again.rotation)
        assertEquals(0, again.generation)
        // Replacing a file leaves no temporary file behind.
        assertEquals(setOf("filekey.rotation"), temp.root.list().orEmpty().toSet())
    }

    @Test
    fun clearForgetsEverything() {
        state.request()
        state.started(rotation)
        state.promote(rotation)
        state.finished()
        state.clear()
        assertTrue(temp.root.list().orEmpty().isEmpty())
        assertEquals(0, state.generation)
    }

    @Test
    fun identitiesOpenEachFileWithTheKeyItIsEncryptedTo() {
        val device = pqIdentity()
        val files = pqIdentity()
        val rotating = pqIdentity()
        val identities = Identities(device, files = files, rotating = rotating)
        assertSame(files, identities.fileIdentity)
        assertSame(rotating, identities.forRecipient(rotating.recipient()))
        assertSame(device, identities.forRecipient(device.recipient()))
        assertSame(files, identities.forRecipient("age1pq1someoneelse"))
        assertSame(device, Identities(device).fileIdentity)
        // The store-file key is tried first, then the new key, then the device's.
        val tried = mutableListOf<String>()
        val opened = identities.attempt { identity ->
            tried += identity.recipient()
            if (identity !== device) throw IllegalStateException("not this one")
            identity
        }
        assertSame(device, opened)
        assertEquals(listOf(files, rotating, device).map { it.recipient() }, tried)
    }
}
