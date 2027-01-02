// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import wtf.metio.pasejo.core.OrgChange

/** What a lock and a forgotten server do to the state no screen owns. */
class AppSessionTest {
    private val session = AppSession()
    private val secret = ShownSecret(SecretKind.SCIM_TOKEN, byteArrayOf(1, 2, 3), "t", copyAllowed = true)
    private val lost = AdminPhase.Listing(AdminSection.SCIM, LostSecret(SecretKind.SCIM_TOKEN, "t"))

    private fun ask() {
        session.adminDesk.send(AdminEvent.Open(AdminSection.SCIM))
        session.adminDesk.send { AdminEvent.Ask(AdminAction.CreateScimToken, it) }
    }

    private fun answer() = session.adminDesk.send { AdminEvent.Answered(AdminAnswer.Secret(secret), it) }

    @Test
    fun aLockIsCountedAndTakesTheSecretButNotTheReport() {
        session.orgReport = OrgChangeReport(ChangeReview(OrgChange.CreateTeam("Dev"), team = "Dev"), ChangeResult.Running)
        ask()
        answer()
        session.locked()
        assertEquals(1, session.locks)
        assertArrayEquals(ByteArray(3), secret.bytes)
        assertEquals(lost, session.adminDesk.phase)
        assertNotNull(session.orgReport)
    }

    @Test
    fun anAnswerBehindALockIsLost() {
        ask()
        session.locked()
        answer()
        assertArrayEquals(ByteArray(3), secret.bytes)
        assertEquals(lost, session.adminDesk.phase)
    }

    @Test
    fun aForgottenServerLeavesNothing() {
        session.orgReport = OrgChangeReport(ChangeReview(OrgChange.CreateTeam("Dev"), team = "Dev"), ChangeResult.Running)
        ask()
        answer()
        session.forgotten()
        assertArrayEquals(ByteArray(3), secret.bytes)
        assertEquals(AdminPhase.Closed, session.adminDesk.phase)
        assertNull(session.orgReport)
    }
}
