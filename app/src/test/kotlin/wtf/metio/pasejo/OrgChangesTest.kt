// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AdminRefusal
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgChange
import wtf.metio.pasejo.core.ProposalView
import wtf.metio.pasejo.core.RoleChoice

/** How a change whose answer was lost is settled from what the organization shows afterwards. */
class OrgChangesTest {
    private val changes = listOf(
        OrgChange.SetRole("user-bob", RoleChoice.AUDITOR),
        OrgChange.SetRole("user-bob", RoleChoice.REMOVE),
        OrgChange.CreateTeam("Dev"),
        OrgChange.SetTeamMember("team-ops", "user-bob", member = true),
        OrgChange.SetTeamMember("team-ops", "user-alice", member = false),
        OrgChange.DeleteTeam("team-ops"),
    )

    private fun org(view: wtf.metio.pasejo.core.OrgAdminView = orgView()) = organizationOf(view, emptyMap(), "device-1", 600)

    private fun report(change: OrgChange, coSigner: CoSigner = CoSigner.NOT_NEEDED, before: Set<String> = emptySet(), refusal: Phrase? = null) =
        OrgChangeReport(ChangeReview(change, coSigner = coSigner), ChangeResult.Unknown, before, refusal)

    private fun proposal(id: String, author: String = "device-1", kind: String = "member.role") = ProposalView(id, kind, author, "Pixel", 700u)

    @Test
    fun aChangeTheOrganizationShowsWasRecordedWhateverTheAnswerWas() {
        for (change in changes) {
            for (refusal in listOf(null, Phrase(R.string.admin_refused))) {
                assertEquals("$change", ChangeResult.Recorded(null), resolve(report(change, refusal = refusal), org(orgView().with(change)), "device-1", null))
            }
        }
    }

    @Test
    fun aChangeTheOrganizationDoesNotShowWasNotMade() {
        for (change in changes) {
            assertEquals("$change", ChangeResult.NotMade, resolve(report(change), org(), "device-1", null))
            val refusal = Phrase(R.string.admin_refused)
            assertEquals("$change", ChangeResult.Failed(refusal), resolve(report(change, refusal = refusal), org(), "device-1", null))
        }
        // A team that is gone took no member in or out.
        val gone = org(orgView().copy(teams = emptyList()))
        assertEquals(ChangeResult.NotMade, resolve(report(changes[4]), gone, "device-1", null))
    }

    @Test
    fun aProposalOfThisPhoneThatIsNewIsTheChange() {
        val waiting = report(changes[1], CoSigner.ANOTHER, before = setOf("p-old"))
        fun settled(vararg proposals: ProposalView) = resolve(waiting, org(), "device-1", proposals.toList())
        assertEquals(ChangeResult.Proposed, settled(proposal("p-old"), proposal("p-new")))
        assertEquals("one from before", ChangeResult.NotMade, settled(proposal("p-old")))
        assertEquals("another device's", ChangeResult.NotMade, settled(proposal("p-new", author = "device-2")))
        assertEquals("another kind", ChangeResult.NotMade, settled(proposal("p-new", kind = "org.settings")))
        assertEquals(ChangeResult.NotMade, settled())
    }

    @Test
    fun withoutTheProposalsTheChangeStaysUnknown() {
        val refusal = Phrase(R.string.admin_refused)
        assertEquals(ChangeResult.Unknown, resolve(report(changes[1], CoSigner.ANOTHER), org(), "device-1", null))
        assertEquals("a clear refusal", ChangeResult.Failed(refusal), resolve(report(changes[1], CoSigner.ANOTHER, refusal = refusal), org(), "device-1", null))
    }

    @Test
    fun aRefusalNamesNeitherTheServerNorTheLog() {
        assertEquals(Phrase(R.string.change_refused, listOf("last admin")), changeErrorText(MobileException.Refused("last admin")))
        assertEquals(Phrase(R.string.team_name_taken), changeErrorText(MobileException.Admin(AdminRefusal.TeamExists("Ops"))))
        assertTrue(refuses(MobileException.Refused("last admin")))
        assertFalse(refuses(MobileException.Network("down")))
        assertFalse(refuses(MobileException.Verification("a checkpoint")))
        assertFalse(refuses(IllegalStateException()))
    }

    @Test
    fun onlyARunningOrUnsettledChangeStaysOpen() {
        val open = listOf(ChangeResult.Running, ChangeResult.Unknown)
        val closed = listOf(ChangeResult.Recorded(null), ChangeResult.Proposed, ChangeResult.Stale, ChangeResult.NotMade, ChangeResult.Failed(Phrase(R.string.admin_refused)))
        for (result in open + closed) assertEquals("$result", result in open, report(changes[0]).copy(result = result).open)
    }
}
