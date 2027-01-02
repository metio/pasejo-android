// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import wtf.metio.pasejo.core.InvitationToken

/** Where the organization to join comes from, and what a pasted text holds of an invitation. */
class MembershipTest {
    private val body = "Ab-_".repeat(10) + "xyz"
    private val token = "pasejo-invite-$body"
    private val server = "https://pasejo.example"
    private val whole = PastedInvitation.Found(server, ORG_ID, GENESIS, token)

    private fun setup(org: String = "", genesis: String = "") = SetupValues(server, org, genesis, "")

    @Test
    fun aPinnedOrganizationRulesOutEveryOther() {
        val pinned = JoinTarget.Pinned("pinned", "hash")
        assertEquals(pinned, joinTarget(pinned, ManagedConfig(organization = "company", genesisHash = "other"), setup("acme", "genesis")))
    }

    @Test
    fun aManagedOrganizationWithItsFingerprintIsJoined() {
        val managed = ManagedConfig(organization = "company", genesisHash = "hash")
        assertEquals(JoinTarget.Managed("company", "hash"), joinTarget(null, managed, setup("acme", "genesis")))
    }

    @Test
    fun halfAManagedOrganizationNeedsTheOtherHalfFromTheSetUp() {
        val organization = ManagedConfig(organization = "company")
        val fingerprint = ManagedConfig(genesisHash = "hash")
        assertNull(joinTarget(null, organization, setup()))
        assertNull(joinTarget(null, fingerprint, setup()))
        assertEquals(JoinTarget.SetUp("company", "genesis"), joinTarget(null, organization, setup(genesis = "genesis")))
        assertEquals(JoinTarget.SetUp("acme", "hash"), joinTarget(null, fingerprint, setup(org = "acme")))
    }

    @Test
    fun theSetUpIsJoinedOnlyWithBothValues() {
        assertEquals(JoinTarget.SetUp("acme", "genesis"), joinTarget(null, ManagedConfig(), setup("acme", "genesis")))
        assertNull(joinTarget(null, ManagedConfig(), setup(org = "acme")))
        assertNull(joinTarget(null, ManagedConfig(), setup(genesis = "genesis")))
        assertNull(joinTarget(null, ManagedConfig(), setup()))
    }

    private fun strings(folder: String): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml"))
        val nodes = document.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent }
    }

    /** The invitation the app shares, worded from the resources in `folder`. */
    private fun shared(folder: String, server: String = this.server): String {
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        val strings = strings(folder)
        val invitation = InvitationToken("i1", token.toByteArray(), 700u, ORG_ID, GENESIS, FINGERPRINT)
        return invitationShareText(invitation, server, "Acme", "1 January 2030") { id, args -> strings.getValue(names.getValue(id)).format(*args) }
    }

    @Test
    fun theTextTheAppSharesIsReadInEveryLanguage() {
        val folders = listOf("values") + listOf("de", "es", "fr", "it", "ja", "ko", "zh").map { "values-$it" }
        for (folder in folders) assertEquals(folder, whole, parseInvitation(shared(folder)))
    }

    @Test
    fun aMessengerThatWrapsTheTextChangesNothing() {
        val text = shared("values-ja").replace(" ", "\u00a0\n\u3000").replace("\n", "\r\n\t")
        assertEquals(whole, parseInvitation(text))
    }

    @Test
    fun whatTheCommandLinePrintsIsRead() {
        val join = "pasejo org join $server $ORG_ID --fingerprint \"$FINGERPRINT\""
        val usage = "Pass the token on with the fingerprint $FINGERPRINT. Someone with an account opens $server/console/#invitation=TOKEN " +
            "or runs: $join --invitation TOKEN. Someone new signs up at $server/auth/signup?invitation=TOKEN, which uses the token up, " +
            "then opens the organization in the console at $server/console/ or runs: $join"
        assertEquals(PastedInvitation.Found(server, ORG_ID, FINGERPRINT, token), parseInvitation("$token\n$usage"))
        assertEquals(PastedInvitation.Found(server, ORG_ID, FINGERPRINT, null), parseInvitation(usage))
    }

    /** The first line of `pasejo org invitation create`, which names the invitation by an identifier of its own. */
    private val created = listOf(
        "Created invitation %s, valid until %s. Its token is printed below once and cannot be shown again.",
        "Einladung %s erstellt, gültig bis %s. Ihr Token wird unten einmal ausgegeben und kann nicht erneut angezeigt werden.",
        "Se creó la invitación %s, válida hasta %s. Su token se muestra abajo una sola vez y no se puede volver a mostrar.",
        "Invitation %s créée, valable jusqu'au %s. Son jeton est affiché ci-dessous une seule fois et ne pourra plus être affiché.",
        "Invito %s creato, valido fino al %s. Il suo token viene mostrato qui sotto una sola volta e non potrà essere mostrato di nuovo.",
        "招待 %s を作成しました。有効期限は %s です。トークンは下に一度だけ表示され、再表示できません。",
        "초대 %s를 만들었습니다. %s까지 유효합니다. 토큰은 아래에 한 번만 표시되며 다시 표시할 수 없습니다.",
        "已创建邀请 %s，有效期至 %s。其令牌仅在下方显示一次，之后无法再次显示。",
    ).map { it.format("1c".repeat(16), "2027-01-09T12:30:00Z") }

    @Test
    fun theIdentifierOfTheInvitationIsNoOrganization() {
        for (line in created) {
            val command = "pasejo org join $server $ORG_ID --fingerprint \"$FINGERPRINT\" --invitation TOKEN"
            val found = PastedInvitation.Found(server, ORG_ID, FINGERPRINT, token)
            assertEquals(line, found, parseInvitation("$line\n$command\n$token"))
            assertEquals(line, found, parseInvitation("$token\n$line\n$command".replace(" ", "\n")))
            assertEquals(line, PastedInvitation.Incomplete, parseInvitation("$line $server $FINGERPRINT"))
            assertEquals(line, PastedInvitation.Ambiguous, parseInvitation("$line\n$command\n${"0b".repeat(16)}"))
        }
    }

    @Test
    fun aTokenIsNoFingerprintAlthoughItsBodyLooksLikeOne() {
        assertEquals(43, body.length)
        assertEquals(PastedInvitation.Incomplete, parseInvitation("$server $ORG_ID $token"))
        assertEquals(PastedInvitation.Found(server, ORG_ID, body, null), parseInvitation("$server $ORG_ID $body"))
    }

    @Test
    fun textThatNamesTwoOfAKindIsAmbiguous() {
        val other = mapOf(
            "organization" to "0b".repeat(16),
            "server" to "https://other.example",
            "token" to "pasejo-invite-" + "B".repeat(43),
            "fingerprint" to "B".repeat(43),
            "printed fingerprint" to "00000000 00000000 00000000 00000000 00000000",
        )
        for ((kind, value) in other) assertEquals(kind, PastedInvitation.Ambiguous, parseInvitation(shared("values") + "\n" + value))
    }

    @Test
    fun aPrintedFingerprintThatContradictsTheWholeOneIsAmbiguous() {
        assertEquals(PastedInvitation.Ambiguous, parseInvitation("$server $ORG_ID $GENESIS ${FINGERPRINT.replace("fbf0", "0000")}"))
        assertEquals(whole.copy(token = null), parseInvitation("$server $ORG_ID $GENESIS $FINGERPRINT"))
    }

    @Test
    fun anythingLessThanAnInvitationIsIncomplete() {
        val uuid = "0a0a0a0a-0a0a-0a0a-0a0a-0a0a0a0a0a0a"
        for (text in listOf("", " ", "hello", server, "$server $uuid $GENESIS", "http://pasejo.example $ORG_ID $GENESIS", "$ORG_ID $GENESIS", "$server $ORG_ID")) {
            assertEquals(text, PastedInvitation.Incomplete, parseInvitation(text))
        }
    }

    @Test
    fun aServerIsItsSchemeHostAndPort() {
        assertTrue(sameOrigin("https://Pasejo.Example", "https://pasejo.example:443/console/"))
        assertTrue(sameOrigin("http://localhost:80", "http://localhost/"))
        assertFalse(sameOrigin("https://pasejo.example", "https://pasejo.example.org"))
        assertFalse(sameOrigin("https://pasejo.example", "https://pasejo.example:8443"))
        assertFalse(sameOrigin("https://pasejo.example", "http://pasejo.example"))
        assertFalse(sameOrigin("no url", "no url"))
    }

    @Test
    fun aUrlInASentenceEndsWithIt() {
        assertEquals(whole.copy(token = null), parseInvitation("Server: $server. ($server/console/), $ORG_ID, $GENESIS"))
    }

    @Test
    fun noTextOfADraftOrAnInvitationHoldsTheToken() {
        assertFalse(JoinDraft("acme", "genesis", token).toString().contains(body))
        assertFalse(whole.toString().contains(body))
        val step = MembershipStep.Joining(JoinDraft("acme", "genesis", token))
        assertFalse("$step".contains(body))
    }
}
