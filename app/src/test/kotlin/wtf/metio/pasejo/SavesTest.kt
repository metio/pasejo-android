// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.AppRequest
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.SaveOutcome

class SavesTest {
    private val cert = "ab".repeat(32)
    private val spelled = List(32) { "AB" }.joinToString(":")
    private val chrome = Caller("com.android.chrome", listOf("CD"), "Bank.Example ", "https")
    private val app = Caller("com.example.mail", listOf(cert), null, null)

    @Test
    fun aSiteIsNamedAndAddressedByItsDomain() {
        val draft = Saves.draft(chrome, browser = true, username = " me ", password = "pw")
        assertEquals(SaveDraft("bank.example", "me", "pw", "https://bank.example", emptyList()), draft)
        assertEquals("pw\nusername: me\nurl: https://bank.example", Saves.text(draft!!))
    }

    @Test
    fun aSiteOnPlainTextIsSavedForHttpAndAnUnreportedSchemeForHttps() {
        for (scheme in listOf("http", "HTTP", "ftp")) {
            val draft = Saves.draft(chrome.copy(webScheme = scheme), browser = true, username = "me", password = "pw")
            assertEquals("http://bank.example", draft?.url)
            assertEquals(FillRequest(listOf("bank.example"), "http", null), Saves.request(draft!!))
        }
        for (scheme in listOf(null, "", "https")) {
            val draft = Saves.draft(chrome.copy(webScheme = scheme), browser = true, username = "me", password = "pw")
            assertEquals("https://bank.example", draft?.url)
            assertEquals(FillRequest(listOf("bank.example"), "https", null), Saves.request(draft!!))
        }
    }

    @Test
    fun anAppIsNamedByItsPackageAndPinnedToItsCertificate() {
        val draft = Saves.draft(app, browser = false, username = "me", password = "pw")
        assertEquals(SaveDraft("com.example.mail", "me", "pw", "androidapp://com.example.mail", listOf(spelled)), draft)
        assertEquals("pw\nusername: me\nurl: androidapp://com.example.mail\nandroid-cert: $spelled", Saves.text(draft!!))
    }

    @Test
    fun aDomainFromAnAppThatIsNoListedBrowserIsIgnored() {
        val draft = Saves.draft(app.copy(webDomain = "bank.example"), browser = false, username = null, password = "pw")
        assertEquals("androidapp://com.example.mail", draft?.url)
    }

    @Test
    fun aBrowserWithoutADomainHasNothingToSave() {
        assertNull(Saves.draft(chrome.copy(webDomain = " "), browser = true, username = "me", password = "pw"))
    }

    @Test
    fun anAppWithoutCertificatesHasNothingToSave() {
        assertNull(Saves.draft(app.copy(certificates = emptyList()), browser = false, username = "me", password = "pw"))
    }

    @Test
    fun aLoginWithoutAPasswordHasNothingToSave() {
        assertNull(Saves.draft(chrome, browser = true, username = "me", password = null))
        assertNull(Saves.draft(chrome, browser = true, username = "me", password = ""))
    }

    @Test
    fun aPasswordOfSeveralLinesIsNotSaved() {
        val typed = "pw\nurl: https://evil.example"
        assertNull(Saves.draft(chrome, true, "me", typed))
    }

    @Test
    fun aUsernameKeepsItsFirstLineOnly() {
        assertEquals("me", Saves.draft(chrome, browser = true, username = "me\nurl: https://evil.example", password = "pw")?.username)
    }

    @Test
    fun aLoginWithoutUsernameHasNoUsernameField() {
        val draft = Saves.draft(chrome, browser = true, username = "", password = "pw")!!
        assertEquals("pw\nurl: https://bank.example", Saves.text(draft))
    }

    @Test
    fun anAppSignedTwiceIsPinnedToBothCertificates() {
        val draft = Saves.draft(app.copy(certificates = listOf(cert, cert.uppercase(), "cd".repeat(32))), browser = false, username = "", password = "pw")!!
        assertEquals(2, draft.certificates.size)
    }

    @Test
    fun theDraftDoesNotPrintItsPassword() {
        val typed = "hunter2"
        assertFalse(Saves.draft(chrome, true, "me", typed).toString().contains(typed))
    }

    @Test
    fun aChangedPasswordKeepsTheOtherLines() {
        val draft = Saves.draft(chrome, browser = true, username = "new", password = "pw2")!!
        val existing = "pw1\nuser: old\nurl: https://bank.example\nnotes: keep me\n\n"
        assertEquals("pw2\nuser: new\nurl: https://bank.example\nnotes: keep me", Saves.merged(existing, draft))
    }

    @Test
    fun aMergedSecretGainsTheMissingFields() {
        val draft = Saves.draft(app, browser = false, username = "me", password = "pw2")!!
        assertEquals(
            "pw2\nsite: https://other.example\nusername: me\nurl: androidapp://com.example.mail\nandroid-cert: $spelled",
            Saves.merged("pw1\nsite: https://other.example", draft),
        )
    }

    @Test
    fun aPinnedCertificateInAnotherSpellingIsNotAddedAgain() {
        val draft = Saves.draft(app, browser = false, username = "", password = "pw2")!!
        val existing = "pw1\nurl: androidapp://com.example.mail\nandroid-cert: $cert"
        assertEquals("pw2\nurl: androidapp://com.example.mail\nandroid-cert: $cert", Saves.merged(existing, draft))
    }

    @Test
    fun aLoginWithoutUsernameKeepsTheStoredOne() {
        val draft = Saves.draft(chrome, browser = true, username = "", password = "pw2")!!
        assertEquals("pw2\nemail: me@bank.example\nurl: https://bank.example", Saves.merged("pw1\nemail: me@bank.example", draft))
    }

    @Test
    fun aPendingSaveIsHandedOutOnceAndOnlyForItsToken() {
        val pending = PendingSaves()
        val draft = Saves.draft(chrome, browser = true, username = "me", password = "pw")!!
        val token = pending.put(draft)
        assertNull(pending.take("other"))
        assertNull(pending.take(null))
        assertEquals(draft, pending.take(token))
        assertNull(pending.take(token))
    }

    @Test
    fun aNewerSaveReplacesTheWaitingOne() {
        val pending = PendingSaves()
        val first = pending.put(Saves.draft(chrome, browser = true, username = "a", password = "pw")!!)
        val second = pending.put(Saves.draft(chrome, browser = true, username = "b", password = "pw")!!)
        assertNull(pending.take(first))
        assertEquals("b", pending.take(second)?.username)
    }

    /** Writes `text` as secret `name` into a new store file of the core built for this computer. */
    private fun store(name: String, text: String): FileStores {
        val core = FileStores()
        val identity = pqIdentity()
        val created = core.create("s", "Saved", "test", identity)
        core.setSecret("s", name, text)
        val written = core.save("s", created, identity) as SaveOutcome.Write
        core.committed("s", written.bytes)
        return core
    }

    @Test
    fun theCoreFillsASavedSiteWithItsCodeHost() {
        val draft = Saves.draft(chrome, browser = true, username = "me", password = "pw")!!
        val core = store(draft.name, Saves.text(draft))
        val request = FillRequest(listOf("bank.example"), "https", null)
        val found = core.query(request, null)
        assertEquals(listOf("bank.example"), found.matches.map { it.name })
        assertTrue(found.matches.single().exact)
        val credential = core.fill(request, "s", "bank.example")
        assertEquals("me", credential.username)
        assertEquals("pw", String(credential.password))
    }

    @Test
    fun theCoreRefusesASiteSavedForHttpsOnAPlainTextPage() {
        val draft = Saves.draft(chrome, browser = true, username = "me", password = "pw")!!
        val core = store(draft.name, Saves.text(draft))
        val plain = Requests.build(chrome.copy(webScheme = "http"), browser = true) { true }!!
        assertEquals(emptyList<String>(), core.query(plain, null).matches.map { it.name })
        assertThrows(MobileException.NotFound::class.java) { core.fill(plain, "s", "bank.example") }
        val unknown = Requests.build(chrome.copy(webScheme = null), browser = true) { true }!!
        assertEquals(listOf("bank.example"), core.query(unknown, null).matches.map { it.name })
        assertEquals("pw", String(core.fill(unknown, "s", "bank.example").password))
    }

    @Test
    fun theCoreFillsASiteSavedOnPlainTextOnBothSchemes() {
        val plainChrome = chrome.copy(webScheme = "http")
        val draft = Saves.draft(plainChrome, browser = true, username = "me", password = "pw")!!
        val core = store(draft.name, Saves.text(draft))
        for (caller in listOf(plainChrome, chrome)) {
            val request = Requests.build(caller, browser = true) { true }!!
            assertEquals(listOf("bank.example"), core.query(request, null).matches.map { it.name })
            assertEquals("pw", String(core.fill(request, "s", "bank.example").password))
        }
    }

    @Test
    fun theCoreFillsASavedAppOnlyWithItsCertificate() {
        val draft = Saves.draft(app, browser = false, username = "me", password = "pw")!!
        val core = store(draft.name, Saves.text(draft))
        val signed = FillRequest(emptyList(), null, AppRequest("com.example.mail", listOf(cert)))
        assertEquals(listOf("com.example.mail"), core.query(signed, null).matches.map { it.name })
        assertEquals("pw", String(core.fill(signed, "s", "com.example.mail").password))
        val other = FillRequest(emptyList(), null, AppRequest("com.example.mail", listOf("cd".repeat(32))))
        assertEquals(emptyList<String>(), core.query(other, null).matches.map { it.name })
    }
}
