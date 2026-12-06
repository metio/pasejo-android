// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import java.io.FileNotFoundException
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.Founding
import wtf.metio.pasejo.core.FoundingRequestState
import wtf.metio.pasejo.core.PasskeyClient
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.maxFoundingNote
import wtf.metio.pasejo.hosted.SignUpEnvironment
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
        private val CERTIFICATE = "the app's signing certificate".toByteArray()
        private val OTHER_CERTIFICATE = "another app's signing certificate".toByteArray()

        private lateinit var provider: OidcProvider

        /** Accepts passkey sign-ups from the app and lets every account found an organization. */
        private lateinit var open: LocalServer

        /** Lists another app's origin only. */
        private lateinit var otherApp: LocalServer

        /** Accepts the app's sign-ups but lets no account found an organization. */
        private lateinit var noFounding: LocalServer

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
        }

        @AfterClass
        @JvmStatic
        fun stop() {
            if (::open.isInitialized) open.close()
            if (::otherApp.isInitialized) otherApp.close()
            if (::noFounding.isInitialized) noFounding.close()
            if (::provider.isInitialized) provider.close()
        }
    }

    /** Documents as bytes, since a store file is binary. */
    private class Documents : StoreDocuments {
        val bytes = HashMap<String, ByteArray>()
        override fun read(uri: String) = bytes[uri] ?: throw FileNotFoundException(uri)
        override fun write(uri: String, bytes: ByteArray) {
            this.bytes[uri] = bytes
        }
        override fun release(uri: String) = Unit
        override fun delete(uri: String) {
            bytes.remove(uri)
        }
    }

    /** One phone: a real core and real keys, with requests that run at once. */
    private class Phone(
        override val defaultServer: String,
        val identity: DecryptionIdentity = pqIdentity(),
        val signer: DeviceSigner = softwareSigner(),
    ) : SignUpEnvironment {
        val core = FileStores()
        val list = FakeStoreFileList()
        val docs = Documents()
        override val vault = Vault({ device }, FileSource(core, list, docs))
        override var device: DeviceInterface? = null
        override val requests = InFlight()
        override val restoreError: Throwable? = null
        override var locks = 0
        var saved: String? = null
        val documentsAsked = mutableListOf<String>()
        var closed = false
        var period = false

        override fun unlocked() = storesOpen(period, device, vault.files::unlocked)
        override fun lock() {
            period = false
            locks++
            device?.lock()
            vault.lock()
        }
        override fun save() {
            saved = device?.state()
        }
        override fun text(id: Int, vararg args: Any) = "text $id ${args.toList()}"
        override fun describe(error: Throwable) = errorText(error).let { (text, args) -> text(text, *args.toTypedArray()) }
        override fun authenticate(done: (Result<() -> Identities>) -> Unit) = done(Result.success { Identities(identity) })
        override fun opened() {
            period = true
        }
        override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
            requests.started()
            val result = runCatching(work)
            requests.finished({ done(result) }) {}
        }

        override val deviceName = "phone"
        override fun ensureKeys() = Unit
        override fun create(server: String): DeviceInterface = Device.create(server, "phone", signer, identity, emptyList()).also { device = it }
        override fun forgetServer() {
            lock()
            runCatching { device?.signOut() }
            device = null
        }
        override fun createDocument(name: String) {
            documentsAsked += name
        }
        var certificate = CERTIFICATE
        override fun passkeyClient(verified: Boolean): PasskeyClient = passkeyClient(appOriginOf(certificate), verified)
        override fun copy(value: String, seconds: Int) = Unit
        override fun close() {
            closed = true
        }
    }

    private fun signUp(server: LocalServer, certificate: ByteArray = CERTIFICATE): Pair<Phone, SignUpModel> {
        val phone = Phone(server.url).apply { this.certificate = certificate }
        val model = SignUpModel(phone)
        model.render()
        model.choose(server.url, "Alice")
        assertEquals(listOf("passkeys.age"), phone.documentsAsked)
        model.documentCreated("content://passkeys", "passkeys.age")
        return phone to model
    }

    private fun storePasskeys(phone: Phone) = phone.vault.files.passkeys().flatMap { it.second }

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
        val passkey = requireNotNull(accountPasskey(device.serverUrl(), phone.vault.files.passkeys()))
        device.signInWithPasskey(phone.passkeyClient(verified = true), phone.vault.files.passkeyStores, passkey.store, passkey.name)
        assertTrue(device.signedIn())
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
            val phone = Phone(front.url)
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

            // Opened from the account screen, the sign-up starts at the request.
            val again = SignUpModel(phone, request = true)
            again.render()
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
        val phone = Phone(open.url)
        val device = phone.create(open.url)
        assertTrue(device.connect(null).passkeys)
        val file = StoreFile("file-passkeys", "content://passkeys", SignUpModel.PASSKEYS, "passkeys.age")
        phone.vault.files.create(file, "phone", phone.identity)
        val saved = phone.vault.files.savePasskey(file.id, { stores, current ->
            device.beginPasskeySignUp(phone.passkeyClient(true), "Alice", stores, file.id, "127.0.0.1", current, null).save
        }, persist = phone::save)
        assertEquals(SaveResult.Saved, saved)

        // The app ends: a new process restores the device from the kept state, with the file as written.
        val restarted = Phone(open.url, phone.identity, phone.signer)
        restarted.list.add(file)
        restarted.docs.bytes.putAll(phone.docs.bytes)
        restarted.device = Device.restore(requireNotNull(phone.saved), phone.signer, emptyList())
        val model = SignUpModel(restarted)
        model.render()
        assertTrue(model.ui is SignUpUi.Pending)
        model.finish()
        val codes = model.ui as? SignUpUi.RecoveryCodes ?: throw AssertionError(model.ui.toString())
        assertEquals(10, codes.codes.size)
        assertTrue(requireNotNull(restarted.device).signedIn())
    }

    @Test
    fun aSaveThatIsNotWrittenStartsNoSignUp() {
        val phone = Phone(open.url)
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
}
