// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.PasskeyCaller

class PasskeysTest {
    private val browser = Requester.Browser("com.android.chrome", "https://login.example.com", ByteArray(32) { 7 })
    private val app = Requester.App("com.example.app", listOf("AB:CD"), "android:apk-key-hash:q80")

    @Test
    fun aRequestNamesItsRelyingPartyAndAllowedCredentialsWithOrWithoutItsWrapper() {
        val bare = """{"rpId":"example.com","challenge":"Yw","allowCredentials":[{"type":"public-key","id":"AQ"},{"type":"public-key"}]}"""
        assertEquals(PasskeyRequest("example.com", listOf("AQ")), Passkeys.request(bare))
        assertEquals(PasskeyRequest("example.com", emptyList()), Passkeys.request("""{"publicKey":{"rpId":"example.com","challenge":"Yw"}}"""))
        assertNull(Passkeys.request("not json"))
    }

    @Test
    fun aBrowsersRequestWithoutRelyingPartyIsForThePagesHostAndAnAppsIsForNone() {
        val request = PasskeyRequest(null, emptyList())
        assertEquals("login.example.com", Passkeys.rpId(request, browser))
        assertNull(Passkeys.rpId(request, app))
        assertEquals("example.com", Passkeys.rpId(PasskeyRequest("example.com", emptyList()), app))
    }

    @Test
    fun creationOptionsNameTheRelyingPartyAndTheUser() {
        val options = """{"rp":{"id":"example.com","name":"Example"},"user":{"id":"BQ","name":"alice","displayName":"Alice"},"challenge":"Yw","pubKeyCredParams":[{"type":"public-key","alg":-7}]}"""
        assertEquals(PasskeyCreation("example.com", "alice"), Passkeys.creation(options))
        assertNull(Passkeys.creation("""{"user":{"id":"BQ","name":"alice"}}"""))
    }

    @Test
    fun aBrowserIsAnsweredOverItsHashAndAnAppOverClientDataTheCoreBuilds() {
        val signed = Passkeys.caller(browser) as PasskeyCaller.Browser
        assertEquals("https://login.example.com", signed.origin)
        assertArrayEquals(ByteArray(32) { 7 }, signed.clientDataHash)
        assertNull(Passkeys.caller(browser.copy(clientDataHash = null)))
        assertEquals(PasskeyCaller.App("android:apk-key-hash:q80"), Passkeys.caller(app))
        assertEquals("https://login.example.com", Passkeys.origin(browser))
        assertEquals("android:apk-key-hash:q80", Passkeys.origin(app))
    }

    @Test
    fun aNewPasskeyIsNamedForItsRelyingPartyThenItsUserThenANumber() {
        assertEquals("example.com", Passkeys.name("example.com", "alice", emptySet()))
        assertEquals("example.com (alice)", Passkeys.name("example.com", "alice", setOf("example.com")))
        assertEquals("example.com (2)", Passkeys.name("example.com", "alice", setOf("example.com", "example.com (alice)")))
        assertEquals("example.com (2)", Passkeys.name("example.com", " ", setOf("example.com")))
    }

    @Test
    fun theAllowlistListsEveryBrowserInGooglesFormat() {
        val json = JSONObject(Passkeys.allowlist(mapOf("org.example.browser" to listOf("A1B2C3"))))
        val app = json.getJSONArray("apps").getJSONObject(0)
        assertEquals("android", app.getString("type"))
        assertEquals("org.example.browser", app.getJSONObject("info").getString("package_name"))
        val signature = app.getJSONObject("info").getJSONArray("signatures").getJSONObject(0)
        assertEquals("A1:B2:C3", signature.getString("cert_fingerprint_sha256"))
        assertEquals("release", signature.getString("build"))

        val all = JSONObject(Passkeys.allowlist()).getJSONArray("apps")
        val packages = (0 until all.length()).map { all.getJSONObject(it).getJSONObject("info").getString("package_name") }
        assertTrue("app.vanadium.browser" in packages)
        assertTrue("com.android.chrome" in packages)
        assertEquals(packages.size, packages.toSet().size)
    }
}
