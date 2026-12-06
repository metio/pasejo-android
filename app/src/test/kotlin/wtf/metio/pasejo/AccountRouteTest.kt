// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.PendingPasskeySignUp

/**
 * The main screen hands a device whose sign-up is not over to the sign-up,
 * and only in a build that has it: without it, the screen routes as it
 * always did.
 */
class AccountRouteTest {
    private fun model(device: FakeDevice, signUp: Boolean): Pair<MainModel, FakeEnvironment> {
        val env = FakeEnvironment(device)
        env.signUpAvailable = signUp
        val model = MainModel(env)
        env.redraw = model::render
        return model to env
    }

    private val pending = PendingPasskeySignUp("file-passkeys", "app.pasejo.org", 1_000UL)

    @Test
    fun aSavedPasskeyWaitingForItsAccountContinuesInTheSignUp() {
        val device = FakeDevice().apply {
            signedIn = false
            organization = null
            pendingSignUp = pending
        }
        val (model, env) = model(device, signUp = true)
        model.render()
        assertEquals(Route.Account("https://pasejo.example", pending = true), model.ui.route)
        model.signUp()
        assertEquals(1, env.signUpsStarted)
    }

    @Test
    fun anAccountWithoutAnOrganizationContinuesInTheSignUp() {
        val device = FakeDevice().apply { organization = null }
        val (model, env) = model(device, signUp = true)
        env.setup = SetupValues("https://pasejo.example", "", "", "")
        model.render()
        assertEquals(Route.Account("https://pasejo.example", pending = false), model.ui.route)
    }

    @Test
    fun anOrganizationToJoinWinsOverTheSignUp() {
        val device = FakeDevice().apply { organization = null }
        val (model, _) = model(device, signUp = true)
        model.render()
        assertTrue(model.ui.route !is Route.Account)
    }

    @Test
    fun aBuildWithoutTheSignUpRoutesAsBefore() {
        val device = FakeDevice().apply {
            signedIn = false
            organization = null
            pendingSignUp = pending
        }
        val (model, env) = model(device, signUp = false)
        model.render()
        assertEquals(Route.SignIn("https://pasejo.example"), model.ui.route)
        model.signUp()
        assertEquals(1, env.signUpsStarted)
    }

    @Test
    fun theAccountPasskeyIsTheOneForTheServersHostOrADomainAboveIt() {
        val passkeys = listOf(
            "work" to listOf(FilePasskey("github", "github.com", "me")),
            "passkeys" to listOf(FilePasskey("other", "pasejo.example", "me"), FilePasskey("account", "app.pasejo.org", "me")),
        )
        assertEquals(StoredPasskey("passkeys", "account"), accountPasskey("https://app.pasejo.org", passkeys))
        assertEquals(StoredPasskey("passkeys", "other"), accountPasskey("https://app.pasejo.example", passkeys))
        assertEquals(null, accountPasskey("https://evilpasejo.example", passkeys))
        assertEquals(null, accountPasskey("not a url", passkeys))
    }

    @Test
    fun theAppOriginIsTheBase64UrlSha256OfTheSigningCertificate() {
        // The SHA-256 of "abc" from FIPS 180-2, as unpadded base64url.
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        assertEquals("android:apk-key-hash:$encoded", appOriginOf("abc".toByteArray()))
        assertEquals(43, encoded.length)
    }
}
