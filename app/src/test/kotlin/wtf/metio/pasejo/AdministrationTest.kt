// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import java.net.URI
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import wtf.metio.pasejo.core.InvitationState
import wtf.metio.pasejo.core.InvitationToken
import wtf.metio.pasejo.core.InvitationView
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PlanRefusal
import wtf.metio.pasejo.core.UserName

/** The administration's phases, the secrets its desk lets go of, and the text that passes an invitation on. */
class AdministrationTest {
    private val section = AdminSection.INVITATIONS
    private val revoke = AdminAction.RevokeInvitation("i1")
    private val lost = LostSecret(SecretKind.INVITATION, "i1")
    private val message = AdminMessage("text", Tone.INFO)
    private fun secret(id: String = "i1") = ShownSecret(SecretKind.INVITATION, byteArrayOf(1, 2, 3), id, copyAllowed = true)

    private val listing = AdminPhase.Listing(section, lost, message)
    private val confirming = AdminPhase.Confirming(section, revoke, lost)
    private val sending = AdminPhase.Sending(section, revoke, locks = 4, lost = lost)
    private val shown = secret()
    private val revealed = AdminPhase.Revealed(section, shown)
    private val phases = listOf(AdminPhase.Closed, listing, confirming, sending, revealed)

    @Test
    fun everyListedEventLeadsToItsPhase() {
        val created = secret("i2")
        val done = AdminAnswer.Done(message)
        val refused = AdminAnswer.Refused(message)
        val table: List<Triple<AdminPhase, AdminEvent, AdminPhase>> = listOf(
            Triple(AdminPhase.Closed, AdminEvent.Open(section), AdminPhase.Listing(section)),
            Triple(listing, AdminEvent.Ask(revoke, 4), confirming),
            Triple(listing, AdminEvent.Ask(AdminAction.CreateInvitation, 4), AdminPhase.Sending(section, AdminAction.CreateInvitation, 4, lost)),
            Triple(listing, AdminEvent.DismissLost, AdminPhase.Listing(section, null, message)),
            Triple(listing, AdminEvent.Back, AdminPhase.Closed),
            Triple(listing, AdminEvent.RoleLost, AdminPhase.Closed),
            Triple(listing, AdminEvent.Unavailable, AdminPhase.Listing(section, lost)),
            Triple(AdminPhase.Listing(section), AdminEvent.Unavailable, AdminPhase.Closed),
            Triple(confirming, AdminEvent.Confirm(4), sending),
            Triple(confirming, AdminEvent.Dismiss, AdminPhase.Listing(section, lost)),
            Triple(confirming, AdminEvent.Back, AdminPhase.Listing(section, lost)),
            Triple(confirming, AdminEvent.Locked, AdminPhase.Listing(section, lost)),
            Triple(confirming, AdminEvent.Unavailable, AdminPhase.Listing(section, lost)),
            Triple(confirming.copy(lost = null), AdminEvent.Unavailable, AdminPhase.Closed),
            Triple(confirming, AdminEvent.RoleLost, AdminPhase.Closed),
            Triple(sending, AdminEvent.Answered(AdminAnswer.Secret(created), 4), AdminPhase.Revealed(section, created)),
            Triple(sending, AdminEvent.Answered(AdminAnswer.Secret(created), 5), AdminPhase.Listing(section, LostSecret(SecretKind.INVITATION, "i2"))),
            Triple(sending, AdminEvent.Answered(done, 4), AdminPhase.Listing(section, null, message)),
            Triple(sending.copy(action = AdminAction.RevokeInvitation("other")), AdminEvent.Answered(done, 4), listing),
            Triple(sending, AdminEvent.Answered(refused, 5), listing),
            Triple(revealed, AdminEvent.Kept, AdminPhase.Listing(section)),
            Triple(revealed, AdminEvent.Locked, AdminPhase.Listing(section, lost)),
            Triple(revealed, AdminEvent.Unavailable, AdminPhase.Listing(section, lost)),
        )
        for ((before, event, after) in table) assertEquals("$before on $event", after, step(before, event).comparable(after))

        val events = listOf(
            AdminEvent.Open(AdminSection.SCIM), AdminEvent.Ask(revoke, 4), AdminEvent.Ask(AdminAction.CreateInvitation, 4), AdminEvent.Dismiss,
            AdminEvent.Confirm(4), AdminEvent.Answered(done, 4), AdminEvent.Answered(refused, 4), AdminEvent.Kept, AdminEvent.DismissLost,
            AdminEvent.Back, AdminEvent.Locked, AdminEvent.RoleLost, AdminEvent.Unavailable,
        )
        for (phase in phases) {
            assertEquals(AdminPhase.Closed, step(phase, AdminEvent.Forgotten))
            val answered = table.filter { it.first == phase }.map { it.second::class } + if (phase == AdminPhase.Closed) listOf(AdminEvent.Open::class) else emptyList()
            for (event in events.filter { it::class !in answered }) assertSame("$phase on $event", phase, step(phase, event))
        }
    }

    /** Phases compare by their secret's identity already; this keeps the message of a failure readable. */
    private fun AdminPhase.comparable(other: AdminPhase) = also { assertEquals(other::class, it::class) }

    @Test
    fun rotatingOrRemovingTheWebhookSettlesItsLostSecret() {
        val lost = LostSecret(SecretKind.WEBHOOK_SECRET, "")
        for (action in listOf(AdminAction.RotateWebhook, AdminAction.RemoveWebhook)) {
            val sending = AdminPhase.Sending(AdminSection.WEBHOOK, action, 0, lost)
            assertEquals(AdminPhase.Listing(AdminSection.WEBHOOK), step(sending, AdminEvent.Answered(AdminAnswer.Done(), 0)))
        }
        val scim = AdminPhase.Sending(AdminSection.SCIM, AdminAction.RevokeScimToken("t"), 0, LostSecret(SecretKind.SCIM_TOKEN, "t"))
        assertEquals(AdminPhase.Listing(AdminSection.SCIM), step(scim, AdminEvent.Answered(AdminAnswer.Done(), 0)))
    }

    private var locks = 0

    private fun reveal(secret: ShownSecret) = AdminDesk { locks }.apply {
        send(AdminEvent.Open(section))
        send { AdminEvent.Ask(AdminAction.CreateInvitation, it) }
        send { AdminEvent.Answered(AdminAnswer.Secret(secret), it) }
    }

    @Test
    fun theDeskZeroesEverySecretItLetsGoOf() {
        val zeros = ByteArray(3)
        for (event in listOf(AdminEvent.Kept, AdminEvent.Locked, AdminEvent.Unavailable, AdminEvent.Forgotten)) {
            val secret = secret()
            reveal(secret).send(event)
            assertArrayEquals("$event", zeros, secret.bytes)
        }
        for (event in listOf(AdminEvent.Back, AdminEvent.RoleLost, AdminEvent.Dismiss)) {
            val secret = secret()
            val desk = reveal(secret)
            desk.send(event)
            assertArrayEquals("$event", byteArrayOf(1, 2, 3), secret.bytes)
            assertTrue(desk.phase is AdminPhase.Revealed)
        }
    }

    @Test
    fun anAnswerNobodyWaitsForIsZeroed() {
        val late = secret()
        val desk = AdminDesk { locks }
        desk.send(AdminEvent.Open(section))
        desk.send { AdminEvent.Ask(AdminAction.CreateInvitation, it) }
        locks++
        desk.send(AdminEvent.Locked)
        desk.send { AdminEvent.Answered(AdminAnswer.Secret(late), it) }
        assertArrayEquals(ByteArray(3), late.bytes)
        assertEquals(AdminPhase.Listing(section, lost), desk.phase)

        val untaken = secret()
        desk.send(AdminEvent.Forgotten)
        desk.send { AdminEvent.Answered(AdminAnswer.Secret(untaken), it) }
        assertArrayEquals(ByteArray(3), untaken.bytes)
        assertEquals(AdminPhase.Closed, desk.phase)
    }

    @Test
    fun aSecretPrintsItsKindAlone() = assertEquals("Revealed(section=INVITATIONS, secret=ShownSecret(INVITATION))", revealed.toString())

    @Test
    fun anInvitationNamesItsPeople() {
        fun view(by: UserName, usedBy: UserName?) = InvitationView("i", by, 1u, 2u, usedBy?.let { 3uL }, usedBy, InvitationState.USED)
        val rows = invitationRows(
            listOf(
                view(UserName("user-alice", "Alice", "a@example.com"), UserName("user-bob", "", "b@example.com")),
                view(UserName("0123456789abcdef", "", ""), null),
            ),
        )
        assertEquals(InvitationRow("i", InvitationState.USED, "Alice", 1, 2, "b@example.com", 3), rows[0])
        assertEquals(shortId("0123456789abcdef"), rows[1].createdBy)
        assertNull(rows[1].usedBy)
        assertNull(rows[1].used)
    }

    @Test
    fun aWebhookNeedsAnHttpsAddressWithAHost() {
        for (url in listOf("https://example.com/hook", " HTTPS://example.com:8443 ")) assertNull(url, webhookUrlProblem(url))
        for (url in listOf("", "example.com", "http://example.com", "https://", "https:///path", "https://exa mple.com")) {
            assertEquals(url, R.string.webhook_url_invalid, webhookUrlProblem(url))
        }
    }

    @Test
    fun aRefusalIsWordedForItsAction() {
        fun plan(refusal: PlanRefusal) = adminActionRefusal(AdminAction.CreateInvitation, MobileException.Plan(refusal))
        assertEquals(R.string.invitation_plan_limit, plan(PlanRefusal.LIMIT))
        assertEquals(R.string.invitation_plan_lapsed, plan(PlanRefusal.LAPSED))
        assertEquals(R.string.invitation_plan_lapsed, plan(PlanRefusal.LAPSED_LIMIT))
        assertEquals(R.string.invitation_revoke_gone, adminActionRefusal(revoke, MobileException.NotFound()))
        assertEquals(R.string.scim_revoke_gone, adminActionRefusal(AdminAction.RevokeScimToken("t"), MobileException.NotFound()))
        assertEquals(R.string.webhook_url_refused, adminActionRefusal(AdminAction.SetWebhook("u"), MobileException.Refused("no")))
        assertEquals(R.string.webhook_gone, adminActionRefusal(AdminAction.RotateWebhook, MobileException.NotFound()))
        assertEquals(R.string.webhook_gone, adminActionRefusal(AdminAction.RemoveWebhook, MobileException.NotFound()))
    }

    @Test
    fun anyOtherErrorHasNoTextOfItsOwn() {
        val network = MobileException.Network("down")
        val refused = MobileException.Refused("no")
        val gone = MobileException.NotFound()
        val others = mapOf(
            AdminAction.CreateInvitation to listOf(network, refused, gone),
            AdminAction.CreateScimToken to listOf(network, refused, gone),
            AdminAction.SetWebhook("u") to listOf(network, gone),
            revoke to listOf(network, refused),
            AdminAction.RevokeScimToken("t") to listOf(network, refused),
            AdminAction.RotateWebhook to listOf(network, refused),
            AdminAction.RemoveWebhook to listOf(network, refused),
        )
        for ((action, errors) in others) for (error in errors) assertNull("$action on $error", adminActionRefusal(action, error))
    }

    private val token = "pasejo-invite-" + "-_".repeat(21) + "x"
    private val server = "https://pasejo.example:8443"
    private val invitation = InvitationToken("i1", token.encodeToByteArray(), 700u, ORG_ID, GENESIS, FINGERPRINT)

    private fun strings(dir: String): Map<String, String> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$dir/strings.xml")).getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.replace("\\'", "'") }
    }

    private fun share(dir: String, org: String = "Acme"): String {
        val strings = strings(dir)
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        return invitationShareText(invitation, server, org, "Jan 9, 2027, 10:00 AM") { id, args -> strings.getValue(names.getValue(id)).format(*args) }
    }

    @Test
    fun theSharedTextHoldsWhatTheCommandLinePrints() = assertEquals(
        """
        You are invited to Acme on pasejo. The invitation works once, until Jan 9, 2027, 10:00 AM. An admin then adds you.

        Server: $server
        Organization identifier: $ORG_ID
        Organization fingerprint: $GENESIS
        Fingerprint to compare: $FINGERPRINT
        Invitation: $token

        With an account on this server, open the link or run the command:
        $server/console/#invitation=$token
        pasejo org join $server $ORG_ID --fingerprint "$FINGERPRINT" --invitation $token

        Without an account, sign up with this link, which uses the invitation up:
        $server/auth/signup?invitation=$token
        Then open the console or run the command:
        $server/console/
        pasejo org join $server $ORG_ID --fingerprint "$FINGERPRINT"
        """.trimIndent(),
        share("values"),
    )

    private data class Parsed(val server: String, val org: String, val genesis: String, val token: String)

    /** Reads a shared text by the shape of its values alone, as the phone that joins does; `null` when a value is missing or ambiguous. */
    private fun parse(text: String): Parsed? {
        var rest = text.replace(Regex("\\s+"), " ")
        fun cut(pattern: String): Set<String> {
            val regex = Regex(pattern)
            val found = regex.findAll(rest).map { it.value }.toSet()
            rest = regex.replace(rest, " ")
            return found
        }
        val tokens = cut("pasejo-invite-[A-Za-z0-9_-]{43}(?![A-Za-z0-9_-])")
        val servers = cut("https://[^\\s\"]+").map { URI(it.substringBefore('#').substringBefore('?')) }
            .map { it.scheme + "://" + it.host + if (it.port < 0) "" else ":${it.port}" }.toSet()
        val words = Regex("[A-Za-z0-9_-]+").findAll(rest).map { it.value }.toSet()
        val orgs = words.filter { it.matches(Regex("[0-9a-f]{32}")) }
        val hashes = words.filter { it.length == 43 }
        val fingerprints = Regex("(?<![0-9a-f])[0-9a-f]{8}(?: [0-9a-f]{8}){4}(?![0-9a-f])").findAll(rest).map { it.value }.toSet()
        val genesis = hashes.singleOrNull() ?: return null
        val bytes = Base64.getUrlDecoder().decode(genesis).take(20).joinToString("") { "%02x".format(it) }.chunked(8).joinToString(" ")
        if (fingerprints != setOf(bytes)) return null
        return Parsed(servers.singleOrNull() ?: return null, orgs.singleOrNull() ?: return null, genesis, tokens.singleOrNull() ?: return null)
    }

    @Test
    fun theSharedTextParsesInEveryLanguage() {
        for (dir in listOf("values", "values-de", "values-es", "values-fr", "values-it", "values-ja", "values-ko", "values-zh")) {
            val expected = Parsed(server, ORG_ID, GENESIS, token)
            assertEquals(dir, expected, parse(share(dir)))
            assertEquals("$dir on one line", expected, parse(share(dir).replace("\n", " ")))
            assertFalse(dir, strings(dir).getValue("invitation_share_server").contains("://"))
        }
    }

    @Test
    fun anOrganizationNamedLikeAValueMakesTheTextAmbiguous() {
        assertNull(parse(share("values", org = "https://evil.example")))
        assertNull(parse(share("values", org = "0b".repeat(16))))
    }
}
