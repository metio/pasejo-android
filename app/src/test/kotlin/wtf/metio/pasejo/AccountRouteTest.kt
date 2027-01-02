// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyRefusal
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

    private val waits = Route.Account("https://pasejo.example", pending = false, founding = "acme")

    @Test
    fun aFoundingThatWaitsIsNamedWithoutAskingWhetherTheAccountMayFound() {
        val (model, env, device) = accountWithoutOrganization(
            Founding(mayFound = false, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true),
        )
        device.waitingFounding = "acme"
        model.render()
        env.finishAll()
        assertEquals(waits, model.ui.route)
        assertEquals(0, device.foundingAsked)
    }

    @Test
    fun aFoundingThatWaitsComesBeforeAManagedOrSetUpOrganization() {
        for (managed in listOf(true, false)) {
            val device = FakeDevice().apply {
                organization = null
                waitingFounding = "acme"
            }
            val (model, env) = model(device, signUp = true)
            if (managed) {
                env.managed = ManagedConfig(serverUrl = "https://pasejo.example", organization = "company", genesisHash = "genesis")
                env.setup = SetupValues("https://pasejo.example", "", "", "")
            }
            model.render()
            env.finishAll()
            assertEquals("managed: $managed", waits, model.ui.route)
            assertEquals("managed: $managed", 0, device.joins)
        }
    }

    @Test
    fun withoutTheSignUpAFoundingThatWaitsIsNamedBesideTheStoreFiles() {
        val device = FakeDevice().apply {
            organization = null
            waitingFounding = "acme"
        }
        val env = FakeEnvironment(device, StoreFile("file-1", "content://1", "private", "private.age"))
        val model = MainModel(env)
        env.redraw = model::render
        model.render()
        env.finishAll()
        val stores = model.ui.route as Route.Stores
        assertTrue(stores.join)
        assertEquals(env.describe(MobileException.Founding(FoundingRefusal.WAITING)), stores.deviceProblem)
    }

    @Test
    fun theAccountPageLiesBelowTheServersUrl() {
        assertEquals("https://pasejo.example/auth/account", accountPageUrl("https://pasejo.example"))
        assertEquals("https://example.org/pasejo/auth/account", accountPageUrl("https://example.org/pasejo/"))
    }

    private fun passkey(name: String, rpId: String, user: String = "me") = FilePasskey(name, rpId, user, user, "AQ", algorithm = -7, postQuantum = false)

    @Test
    fun theAccountPasskeysAreThoseOfTheServersHostThenOfDomainsAboveIt() {
        val passkeys = listOf(
            "work" to listOf(passkey("github", "github.com")),
            "passkeys" to listOf(passkey("other", "pasejo.example"), passkey("account", "app.pasejo.org")),
            "more" to listOf(passkey("parent", "pasejo.org"), passkey("second", "App.Pasejo.org", "you")),
        )
        fun names(server: String) = accountPasskeys(server, passkeys).map { it.store to it.name }
        assertEquals(listOf("passkeys" to "account", "more" to "second", "more" to "parent"), names("https://app.pasejo.org"))
        assertEquals(listOf(StoredPasskey("passkeys", "other", "pasejo.example", "me")), accountPasskeys("https://app.pasejo.example", passkeys))
        assertEquals(listOf("more" to "parent"), names("https://pasejo.org"))
        assertEquals(emptyList<Pair<String, String>>(), names("https://evilpasejo.example"))
        assertEquals(emptyList<Pair<String, String>>(), names("not a url"))
    }

    private val candidates = listOf(
        StoredPasskey("passkeys", "alice-1", "app.pasejo.org", "alice"),
        StoredPasskey("passkeys", "bob", "app.pasejo.org", "bob"),
        StoredPasskey("passkeys", "alice-2", "app.pasejo.org", "alice"),
        StoredPasskey("passkeys", "alice-3", "pasejo.org", "alice"),
    )

    /** Signs in with [candidates], refusing those of `refusals`; the outcome and the names tried. */
    private fun signIn(vararg refusals: Pair<String, PasskeyRefusal>): Pair<Boolean, List<String>> {
        val tried = mutableListOf<String>()
        val signedIn = signInWithStored(candidates) { passkey ->
            tried += passkey.name
            refusals.toMap()[passkey.name]?.let { throw MobileException.Passkey(it) }
        }
        return signedIn to tried
    }

    @Test
    fun theFirstPasskeyTheServerTakesSignsIn() {
        assertEquals(true to listOf("alice-1"), signIn())
    }

    @Test
    fun aRefusedPasskeyHandsOverToTheSameAccountsOnly() {
        assertEquals(true to listOf("alice-1", "alice-2"), signIn("alice-1" to PasskeyRefusal.NOT_ACCEPTED))
        assertEquals(
            false to listOf("alice-1", "alice-2", "alice-3"),
            signIn(
                "alice-1" to PasskeyRefusal.NOT_ACCEPTED,
                "alice-2" to PasskeyRefusal.NOT_ACCEPTED,
                "alice-3" to PasskeyRefusal.OTHER_RELYING_PARTY,
            ),
        )
    }

    @Test
    fun aPasskeyOfAnotherRelyingPartyRulesOutThatPartysOthers() {
        assertEquals(true to listOf("alice-1", "alice-3"), signIn("alice-1" to PasskeyRefusal.OTHER_RELYING_PARTY))
        assertEquals(
            false to listOf("alice-1", "alice-3"),
            signIn("alice-1" to PasskeyRefusal.OTHER_RELYING_PARTY, "alice-3" to PasskeyRefusal.OTHER_RELYING_PARTY),
        )
    }

    @Test
    fun anyOtherFailureEndsTheTries() {
        val refused = runCatching { signIn("alice-1" to PasskeyRefusal.APP_ORIGIN) }.exceptionOrNull()
        assertEquals(PasskeyRefusal.APP_ORIGIN, (refused as MobileException.Passkey).refusal)
        var tried = 0
        val offline = runCatching {
            signInWithStored(candidates) {
                tried++
                throw MobileException.Network("offline")
            }
        }.exceptionOrNull()
        assertTrue("$offline", offline is MobileException.Network)
        assertEquals(1, tried)
    }

    @Test
    fun withoutCandidatesNothingSignsIn() {
        assertEquals(false, signInWithStored(emptyList()) { throw AssertionError("nothing to try") })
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
