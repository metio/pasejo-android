// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.MobileException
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

    private fun accountWithoutOrganization(founding: Founding): Triple<MainModel, FakeEnvironment, FakeDevice> {
        val device = FakeDevice().apply {
            organization = null
            this.founding = founding
        }
        val (model, env) = model(device, signUp = true)
        env.setup = SetupValues("https://pasejo.example", "", "", "")
        return Triple(model, env, device)
    }

    @Test
    fun anAccountTheServerInvitesShowsItsRequestAndOpensTheRequest() {
        val (model, env, device) = accountWithoutOrganization(
            Founding(mayFound = false, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true),
        )
        model.render()
        // The route is drawn before the server answers.
        assertEquals(Route.Account("https://pasejo.example", pending = false), model.ui.route)
        env.finishAll()
        assertEquals(
            Route.Account("https://pasejo.example", pending = false, request = FoundingRequestState.NONE, mayRequest = true),
            model.ui.route,
        )
        model.requestEarlyAccess()
        assertEquals(1, env.requestsStarted)
        // Back from the sign-up, the server is asked again.
        model.render()
        env.finishAll()
        assertEquals(2, device.foundingAsked)
    }

    @Test
    fun aWaitingRequestIsShownWithoutOfferingAnother() {
        val (model, env, _) = accountWithoutOrganization(
            Founding(mayFound = false, request = FoundingRequestState.PENDING, inviteOnly = true, mayRequest = false),
        )
        model.render()
        env.finishAll()
        assertEquals(
            Route.Account("https://pasejo.example", pending = false, request = FoundingRequestState.PENDING),
            model.ui.route,
        )
    }

    @Test
    fun anAccountThatMayFoundOrAServerThatCannotSayShowsNoRequest() {
        val (model, env, device) = accountWithoutOrganization(
            Founding(mayFound = true, request = FoundingRequestState.GRANTED, inviteOnly = true, mayRequest = false),
        )
        model.render()
        env.finishAll()
        assertEquals(Route.Account("https://pasejo.example", pending = false), model.ui.route)

        device.founding = Founding(mayFound = false, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true)
        device.foundingError = MobileException.Network("offline")
        model.signUp()
        model.render()
        env.finishAll()
        model.render()
        env.finishAll()
        assertEquals(Route.Account("https://pasejo.example", pending = false), model.ui.route)
        // A failed answer is not asked again on every redraw.
        assertEquals(2, device.foundingAsked)
    }

    @Test
    fun theAccountPasskeyIsTheOneForTheServersHostOrADomainAboveIt() {
        val passkeys = listOf(
            "work" to listOf(FilePasskey("github", "github.com", "me", "Me", "AQ")),
            "passkeys" to listOf(FilePasskey("other", "pasejo.example", "me", "Me", "AQ"), FilePasskey("account", "app.pasejo.org", "me", "Me", "AQ")),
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
