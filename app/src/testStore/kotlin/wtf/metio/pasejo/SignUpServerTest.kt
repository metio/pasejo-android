// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRefusal
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.maxFoundingNote
import wtf.metio.pasejo.hosted.SignUpModel
import wtf.metio.pasejo.hosted.SignUpUi

/**
 * The sign-up's model against a real pasejo server and the real core: the
 * passkey lands in the app's passkeys store, the account is created only
 * once the store file holds it, and the organization is founded with the
 * phone as its first device.
 */
class SignUpServerTest {
    companion object {
        private val OTHER_CERTIFICATE = "another app's signing certificate".toByteArray()

        private lateinit var provider: OidcProvider

        /** Accepts passkey sign-ups from the app and lets every account found an organization. */
        private lateinit var open: LocalServer

        /** Lists another app's origin only. */
        private lateinit var otherApp: LocalServer

        /** Accepts the app's sign-ups but lets no account found an organization. */
        private lateinit var noFounding: LocalServer

        /** Takes no passkeys, so its sign-in leads straight to the identity provider, and lets every account found an organization. */
        private lateinit var browser: LocalServer

        private fun binary() = File(requireNotNull(System.getProperty("pasejo.server")) { "pasejo.server is not set" })

        private fun passkeys(certificate: ByteArray) =
            "[passkeys]\nenabled = true\nregistration = \"anyone\"\napp_origins = [\"${appOriginOf(certificate)}\"]\n"

        @BeforeClass
        @JvmStatic
        fun start() {
            provider = OidcProvider()
            open = LocalServer(binary(), provider, passkeys(CERTIFICATE) + "[orgs]\ncreation = \"anyone\"\n")
            otherApp = LocalServer(binary(), provider, passkeys(OTHER_CERTIFICATE))
            noFounding = LocalServer(binary(), provider, passkeys(CERTIFICATE) + "[orgs]\ncreation = \"nobody\"\n")
            browser = LocalServer(binary(), provider, "[orgs]\ncreation = \"anyone\"\n")
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            if (::open.isInitialized) open.close()
            if (::otherApp.isInitialized) otherApp.close()
            if (::noFounding.isInitialized) noFounding.close()
            if (::browser.isInitialized) browser.close()
            if (::provider.isInitialized) provider.close()
        }
    }

    private fun signUp(server: LocalServer, certificate: ByteArray = CERTIFICATE): Pair<SignUpPhone, SignUpModel> {
        val phone = SignUpPhone(server.url).apply { this.certificate = certificate }
        val model = SignUpModel(phone)
        model.render()
        model.choose(server.url, "Alice")
        assertEquals(listOf("passkeys.age"), phone.documentsAsked)
        model.documentCreated("content://passkeys", "passkeys.age")
        return phone to model
    }

    private fun storePasskeys(phone: SignUpPhone) = phone.vault.files.passkeys().flatMap { it.second }

    @Test
    fun aPhoneSignsUpWithAPasskeyItKeepsAndFoundsItsOrganization() {
        val (phone, model) = signUp(open)
        val codes = model.ui as SignUpUi.RecoveryCodes
        assertEquals(10, codes.codes.size)
        assertFalse(codes.lost)
        val file = phone.list.all().single()
        assertEquals(SignUpModel.PASSKEYS, file.label)
        // The file the app wrote holds the passkey, for the server's host.
        val written = FileStores()
        written.open("check", "check", phone.docs.bytes.getValue("content://passkeys"), phone.identity)
        assertEquals(listOf("127.0.0.1"), written.passkeys("check").map { it.rpId })
        val device = requireNotNull(phone.device)
        assertTrue(device.signedIn())
        assertNull(device.pendingPasskeySignUp())

        model.codesKept()
        assertTrue(model.ui is SignUpUi.Found)
        model.found("acme")
        assertEquals(SignUpUi.Done("acme", SignUpModel.PASSKEYS), model.ui)
        assertNotNull(device.organization())
        assertEquals(1, phone.locks)

        // After the session ends, the stored passkey signs the device in again.
        device.signOut()
        phone.vault.files.open(Identities(phone.identity), phone.vault.files.fetch())
        val passkey = accountPasskeys(device.serverUrl(), phone.vault.files.passkeys()).single()
        device.signInWithPasskey(phone.passkeyClient(verified = true), phone.vault.files.passkeyStores, passkey.store, passkey.name)
        assertTrue(device.signedIn())
    }

    /** Keeps a passkey for `server` as `name` in the passkeys store, which no account holds. */
    private fun unknownPasskey(phone: SignUpPhone, server: LocalServer, name: String) {
        val file = phone.vault.files.listed().single()
        val abandoned = Device.create(server.url, "phone", softwareSigner(), phone.identity, emptyList())
        val saved = phone.vault.files.savePasskey(file.id, { stores, current ->
            abandoned.beginPasskeySignUp(phone.passkeyClient(true), "Alice", stores, file.id, name, current, null).save
        }, persist = {})
        assertEquals(SaveResult.Saved, saved)
    }

    /** Signs `phone` in with `candidates` as the main screen does; the outcome and the names tried. */
    private fun signIn(phone: SignUpPhone, candidates: List<StoredPasskey>): Pair<Boolean, List<String>> {
        val device = requireNotNull(phone.device)
        val tried = mutableListOf<String>()
        return signInWithStored(candidates) {
            tried += it.name
            device.signInWithPasskey(phone.passkeyClient(verified = true), phone.vault.files.passkeyStores, it.store, it.name)
        } to tried
    }

    @Test
    fun aPasskeyTheServerDoesNotKnowHandsOverToTheAccountsOwn() {
        val (phone, _) = signUp(open)
        unknownPasskey(phone, open, "removed")
        val device = requireNotNull(phone.device)
        device.signOut()
        val candidates = accountPasskeys(device.serverUrl(), phone.vault.files.passkeys())
        val removed = candidates.single { it.name == "removed" }
        val own = candidates.single { it.name != "removed" }
        assertEquals("the server names a passkey after its account", own.userName, removed.userName)

        assertEquals(false to listOf("removed"), signIn(phone, listOf(removed)))
        assertFalse(device.signedIn())
        assertEquals(true to listOf("removed", own.name), signIn(phone, listOf(removed, own)))
        assertTrue(device.signedIn())
    }

    @Test
    fun aServerWithoutPasskeysRefusesTheCeremonyAndSaysThatItTakesNone() {
        val (phone, _) = signUp(open)
        LocalServer(binary(), provider, "").use { off ->
            val device = phone.create(off.url)
            val candidates = accountPasskeys(off.url, phone.vault.files.passkeys())
            assertEquals(1, candidates.size)
            val refused = runCatching { signIn(phone, candidates) }.exceptionOrNull()
            assertTrue("$refused", refused is MobileException.Refused)
            assertFalse(device.connect(null).passkeys)
        }
    }

    @Test
    fun lostRecoveryCodesLeadToTheAccountPageAndBackToTheFounding() {
        val phone = SignUpPhone(open.url)
        val device = phone.create(open.url)
        val file = StoreFile("file-passkeys", "content://passkeys", SignUpModel.PASSKEYS, "passkeys.age")
        phone.vault.files.create(file, "phone", phone.identity)
        val saved = phone.vault.files.savePasskey(file.id, { stores, current ->
            device.beginPasskeySignUp(phone.passkeyClient(true), "Alice", stores, file.id, "127.0.0.1", current, null).save
        }, persist = phone::save)
        assertEquals(SaveResult.Saved, saved)
        // The account is created, and the app ends before the answer arrives.
        val before = requireNotNull(phone.saved)
        device.finishPasskeySignUp(phone.vault.files.passkeyStores)
        phone.device = Device.restore(before, phone.signer, emptyList())

        val model = SignUpModel(phone)
        model.render()
        assertTrue("${model.ui}", model.ui is SignUpUi.Pending)
        model.finish()
        val lost = SignUpUi.RecoveryCodes(emptyList(), lost = true)
        assertEquals(lost, model.ui)

        phone.browseError = android.content.ActivityNotFoundException()
        model.openAccountPage()
        assertEquals(lost.copy(problem = "text ${R.string.error_no_browser} []"), model.ui)
        phone.browseError = null
        model.openAccountPage()
        assertEquals(listOf("${open.url}/auth/account"), phone.browsed)
        model.resumed()
        assertEquals("back from the browser the step is still there", lost, model.ui)
        model.codesKept()
        assertTrue("${model.ui}", model.ui is SignUpUi.Found)
    }

    @Test
    fun aServerThatDoesNotListTheAppCreatesNoAccountAndThePasskeyLeavesTheStore() {
        val (phone, model) = signUp(otherApp)
        val explain = model.ui as SignUpUi.Explain
        assertTrue(explain.problem.orEmpty(), explain.problem.orEmpty().startsWith("text ${R.string.passkey_not_accepted}") ||
            explain.problem.orEmpty().startsWith("text ${R.string.passkey_unconfirmed}"))
        assertNull("the device of a failed sign-up is forgotten", phone.device)
        // The store file stays, without the orphaned passkey.
        phone.vault.files.open(Identities(phone.identity), phone.vault.files.fetch())
        assertEquals(emptyList<String>(), storePasskeys(phone).map { it.name })
    }

    @Test
    fun aRefusedFoundingKeepsTheAccountSignedInForALaterTry() {
        val (phone, model) = signUp(noFounding)
        model.codesKept()
        model.found("acme")
        val found = model.ui as SignUpUi.Found
        assertTrue(found.problem.orEmpty(), found.problem.orEmpty().startsWith("text ${R.string.error_refused}"))
        val device = requireNotNull(phone.device)
        assertTrue(device.signedIn())
        assertNull(device.organization())
        assertNull(device.pendingFounding())
    }

    @Test
    fun aSelfHostedServerThatLetsNoAccountFoundOffersNoRequest() {
        val (_, model) = signUp(noFounding)
        model.codesKept()
        val found = model.ui as SignUpUi.Found
        assertEquals(Founding(mayFound = false, request = null, inviteOnly = false, mayRequest = false), found.founding)
        model.requestAccess()
        assertTrue(model.ui.toString(), model.ui is SignUpUi.Found)
    }

    @Test
    fun aRefusedAccountRequestsEarlyAccessFromTheHostedServiceAndFollowsItsRequest() {
        LocalServer(binary(), provider, "[orgs]\ncreation = \"nobody\"\n").use { server -> HostedFront(server.url).use { front ->
            val phone = SignUpPhone(front.url)
            val device = phone.create(front.url)
            provider.subject = "dora"
            val callback = server.followToCallback(device.startSignIn(MainActivity.REDIRECT))
            device.finishSignIn(requireNotNull(callback.location) { "no redirect to the app: $callback" })
            val model = SignUpModel(phone)
            model.render()
            var found = model.ui as SignUpUi.Found
            assertEquals(Founding(mayFound = false, request = FoundingRequestState.NONE, inviteOnly = true, mayRequest = true), found.founding)

            model.requestAccess()
            val request = model.ui as SignUpUi.Request
            assertEquals(maxFoundingNote().toInt(), request.maxNote)
            // The core refuses a note the service would refuse before sending it.
            model.sendRequest("x".repeat(request.maxNote + 1))
            val refused = model.ui as SignUpUi.Request
            assertEquals("text ${R.string.founding_note_too_long} [${request.maxNote}]", refused.problem)
            assertEquals(emptyList<String?>(), front.notes)

            model.sendRequest("  a team of five  ")
            found = model.ui as SignUpUi.Found
            assertEquals(FoundingRequestState.PENDING, found.founding?.request)
            assertFalse(requireNotNull(found.founding).mayRequest)
            assertEquals(listOf<String?>("a team of five"), front.notes)

            // The operator declines; back in the app, the state is read again.
            front.decide(grant = false)
            model.resumed()
            found = model.ui as SignUpUi.Found
            assertEquals(FoundingRequestState.DECLINED, found.founding?.request)
            assertTrue(requireNotNull(found.founding).mayRequest)

            // A sign-up opened again offers another request after the refusal.
            val again = SignUpModel(phone)
            again.render()
            again.requestAccess()
            assertTrue(again.ui.toString(), again.ui is SignUpUi.Request)
            again.sendRequest("")
            assertEquals(FoundingRequestState.PENDING, (again.ui as SignUpUi.Found).founding?.request)
            assertEquals(listOf("a team of five", null), front.notes)

            front.decide(grant = true)
            again.resumed()
            found = again.ui as SignUpUi.Found
            assertEquals(Founding(mayFound = true, request = FoundingRequestState.GRANTED, inviteOnly = true, mayRequest = false), found.founding)
        } }
    }

    @Test
    fun aSignUpTheAppEndedInTheMiddleOfFinishesAfterARestore() {
        val phone = SignUpPhone(open.url)
        val device = phone.create(open.url)
        assertTrue(device.connect(null).passkeys)
        val file = StoreFile("file-passkeys", "content://passkeys", SignUpModel.PASSKEYS, "passkeys.age")
        phone.vault.files.create(file, "phone", phone.identity)
        val saved = phone.vault.files.savePasskey(file.id, { stores, current ->
            device.beginPasskeySignUp(phone.passkeyClient(true), "Alice", stores, file.id, "127.0.0.1", current, null).save
        }, persist = phone::save)
        assertEquals(SaveResult.Saved, saved)
        // The server lists ML-DSA-87 (COSE -50) first. The kept state holds the registration, which names the algorithm.
        val registration = JSONObject(JSONObject(requireNotNull(phone.saved)).getJSONObject("sign_up").getString("credential"))
        assertEquals(-50, registration.getJSONObject("response").getInt("publicKeyAlgorithm"))

        // The app ends: a new process restores the device from the kept state, with the file as written.
        val restarted = SignUpPhone(open.url, phone.identity, phone.signer)
        restarted.list.add(file)
        restarted.docs.bytes.putAll(phone.docs.bytes)
        restarted.device = Device.restore(requireNotNull(phone.saved), phone.signer, emptyList())
        val model = SignUpModel(restarted)
        model.render()
        assertTrue(model.ui is SignUpUi.Pending)
        model.finish()
        val codes = model.ui as? SignUpUi.RecoveryCodes ?: throw AssertionError(model.ui.toString())
        assertEquals(10, codes.codes.size)
        val signedUp = requireNotNull(restarted.device)
        assertTrue(signedUp.signedIn())

        // The ML-DSA-87 passkey in the file signs the device in again after the session ended.
        signedUp.signOut()
        assertFalse(signedUp.signedIn())
        restarted.vault.files.open(Identities(restarted.identity), restarted.vault.files.fetch())
        assertEquals(registration.getString("id"), storePasskeys(restarted).single().credentialId)
        val passkey = accountPasskeys(signedUp.serverUrl(), restarted.vault.files.passkeys()).single()
        signedUp.signInWithPasskey(restarted.passkeyClient(verified = true), restarted.vault.files.passkeyStores, passkey.store, passkey.name)
        assertTrue(signedUp.signedIn())
    }

    @Test
    fun aSaveThatIsNotWrittenStartsNoSignUp() {
        val phone = SignUpPhone(open.url)
        val device = phone.create(open.url)
        val file = StoreFile("file-passkeys", "content://passkeys", SignUpModel.PASSKEYS, "passkeys.age")
        phone.vault.files.create(file, "phone", phone.identity)
        // Another device wrote the file meanwhile: without the key, the save needs it and writes nothing.
        val other = FileStores()
        other.open("other", "other", phone.docs.bytes.getValue(file.uri), phone.identity)
        other.setSecret("other", "mail", "hunter2")
        phone.docs.bytes[file.uri] = (other.save("other", phone.docs.bytes.getValue(file.uri), null) as SaveOutcome.Write).bytes
        val saved = phone.vault.files.savePasskey(file.id, { stores, current ->
            device.beginPasskeySignUp(phone.passkeyClient(true), "Alice", stores, file.id, "127.0.0.1", current, null).save
        }, persist = phone::save)
        assertEquals(SaveResult.NeedsIdentity, saved)
        assertNull(phone.saved)
        assertNull(device.pendingPasskeySignUp())
    }

    /** Signs `device` in at the identity provider as `subject`. */
    private fun signInAs(device: DeviceInterface, subject: String) {
        provider.subject = subject
        val callback = browser.followToCallback(device.startSignIn(MainActivity.REDIRECT))
        device.finishSignIn(requireNotNull(callback.location) { "no redirect to the app: $callback" })
    }

    /** A phone whose account `subject` has no organization yet, which reaches the server through `proxy`. */
    private fun withoutOrganization(proxy: TamperingProxy, subject: String): Pair<SignUpPhone, SignUpModel> {
        val phone = SignUpPhone(proxy.url)
        signInAs(phone.create(proxy.url), subject)
        phone.save()
        return phone to SignUpModel(phone).apply { render() }
    }

    /** The app ends and starts again with the state it saved last. */
    private fun restarted(phone: SignUpPhone): Pair<SignUpPhone, SignUpModel> {
        val next = SignUpPhone(phone.defaultServer, phone.identity, phone.signer)
        next.saved = phone.saved
        next.device = Device.restore(requireNotNull(phone.saved), phone.signer, emptyList())
        return next to SignUpModel(next).apply { render() }
    }

    private fun waits(problem: Throwable?, phone: SignUpPhone) = SignUpUi.FoundingWaits("acme", problem?.let(phone::describe))

    private val done = SignUpUi.Done("acme", SignUpModel.PASSKEYS)

    @Test
    fun aFoundingSavedBeforeItsRequestFinishesAfterARestore() = TamperingProxy(browser).use { proxy ->
        val (phone, _) = withoutOrganization(proxy, "erin")
        assertEquals("acme", requireNotNull(phone.device).beginFounding("acme"))
        phone.save()
        val (next, model) = restarted(phone)
        assertEquals(waits(null, next), model.ui)
        model.finishFounding()
        assertEquals(done, model.ui)
        assertEquals(listOf(201), proxy.foundings)
        assertNull("the finished founding is saved", Device.restore(requireNotNull(next.saved), next.signer, emptyList()).pendingFounding())
    }

    @Test
    fun aFoundingWhoseAnswerIsLostFoundsOneOrganization() = TamperingProxy(browser).use { proxy ->
        val (phone, model) = withoutOrganization(proxy, "frank")
        proxy.dropFounding = true
        model.found("acme")
        val waiting = model.ui as SignUpUi.FoundingWaits
        assertEquals("acme", waiting.name)
        assertTrue(waiting.problem.orEmpty(), waiting.problem.orEmpty().startsWith("text ${R.string.error_network} "))
        assertEquals(0, phone.locks)
        val (_, again) = restarted(phone)
        assertTrue("${again.ui}", again.ui is SignUpUi.FoundingWaits)
        again.finishFounding()
        assertEquals(done, again.ui)
        assertEquals(listOf(201), proxy.foundings)
    }

    @Test
    fun anAppThatEndsAfterTheRequestTakesTheOrganizationItFounded() = TamperingProxy(browser).use { proxy ->
        val (phone, model) = withoutOrganization(proxy, "grace")
        // The app ends before it saves the answer, so the state from before the request is the last one.
        proxy.founded = { phone.saves += IOException("the app ended") }
        model.found("acme")
        val founded = requireNotNull(requireNotNull(phone.device).organization())
        proxy.founded = {}
        val (next, again) = restarted(phone)
        assertEquals(waits(null, next), again.ui)
        again.finishFounding()
        assertEquals(done, again.ui)
        assertEquals(founded, requireNotNull(next.device).organization())
        assertEquals(listOf(201), proxy.foundings)
    }

    @Test
    fun aFoundingThatCannotBeSavedIsNotSent() = TamperingProxy(browser).use { proxy ->
        val (phone, model) = withoutOrganization(proxy, "heidi")
        val full = IOException("disk full")
        phone.saves += full
        model.found("acme")
        assertEquals(waits(full, phone), model.ui)
        assertEquals(emptyList<Int>(), proxy.foundings)
        model.finishFounding()
        assertEquals(done, model.ui)
        assertEquals(listOf(201), proxy.foundings)
    }

    @Test
    fun aFoundingWaitsForTheAccountThatBeganIt() = TamperingProxy(browser).use { proxy ->
        val (phone, model) = withoutOrganization(proxy, "ivan")
        val device = requireNotNull(phone.device)
        phone.saves += IOException("disk full")
        model.found("acme")
        device.signOut()
        model.finishFounding()
        assertEquals(waits(MobileException.NotSignedIn(), phone), model.ui)
        signInAs(device, "judy")
        model.finishFounding()
        assertEquals(waits(MobileException.Founding(FoundingRefusal.OTHER_ACCOUNT), phone), model.ui)
        assertEquals(emptyList<Int>(), proxy.foundings)
        signInAs(device, "ivan")
        model.finishFounding()
        assertEquals(done, model.ui)
        assertEquals(listOf(201), proxy.foundings)
    }

    @Test
    fun aNameThatIsTooLongReturnsToTheForm() = TamperingProxy(browser).use { proxy ->
        val (phone, model) = withoutOrganization(proxy, "mallory")
        val name = "x".repeat(201)
        model.found(name)
        val found = model.ui as SignUpUi.Found
        assertEquals(name, found.name)
        assertEquals("text ${R.string.invalid_organization_name} []", found.problem)
        assertNull(requireNotNull(phone.device).pendingFounding())
        assertEquals(emptyList<Int>(), proxy.foundings)
    }
}
