// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.PasskeyOffer

/** The provider's ceremonies against a store file in the core built for this computer. */
class PasskeyModelTest {
    private companion object {
        // COSE algorithm identifiers.
        const val ES256 = -7
        const val ML_DSA_65 = -49
        const val ML_DSA_87 = -50
    }

    private val identity = pqIdentity()
    private val file = StoreFile("personal", "content://personal", "Personal")
    private val rp = "example.com"
    private val appOrigin = appOriginOf("app certificate".toByteArray())
    private val app = Requester.App("com.example.app", listOf("AB:CD"), appOrigin)

    private class Documents : StoreDocuments {
        val bytes = HashMap<String, ByteArray>()
        override fun read(uri: String) = bytes[uri] ?: throw java.io.FileNotFoundException(uri)
        override fun write(uri: String, bytes: ByteArray) {
            this.bytes[uri] = bytes
        }
        override fun release(uri: String) = Unit
        override fun delete(uri: String) {
            bytes.remove(uri)
        }
    }

    /** The provider's screen over a real core; requests run at once. */
    private inner class Env : PasskeyEnvironment {
        val documents = Documents()
        val files = FileSource(FileStores(), FakeStoreFileList(), documents)
        override val vault = Vault({ null }, files)
        override val requests = InFlight()
        override val device: DeviceInterface? = null
        override val restoreError: Throwable? = null
        override var locks = 0
        var periodOpen = true
        var authentications = 0
        var verifications = 0
        var verification: Result<Unit> = Result.success(Unit)

        /** Which relying parties name the app in their Digital Asset Links. */
        val links = mutableSetOf(rp)
        var entries: List<Pair<PasskeyOffer, Int>>? = null
        var assertion: String? = null
        var registration: String? = null
        var failure: Pair<PasskeyFailure, String>? = null

        override fun unlocked() = storesOpen(periodOpen, null, vault.files::unlocked)
        override fun lock() {
            periodOpen = false
            locks++
            vault.lock()
        }
        override fun save() = Unit
        override fun text(id: Int, vararg args: Any) = "text $id ${args.toList()}"
        override fun describe(error: Throwable) = errorText(error).let { (text, args) -> text(text, *args.toTypedArray()) }
        override fun authenticate(done: (Result<() -> Identities>) -> Unit) {
            authentications++
            done(Result.success { Identities(identity) })
        }
        override fun opened() {
            periodOpen = true
        }
        override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) = done(runCatching(work))
        override fun verify(subtitle: Int, done: (Result<Unit>) -> Unit) {
            verifications++
            done(verification)
        }
        override fun linked(rpId: String, requester: Requester.App) = rpId in links
        override fun answerEntries(offers: List<Pair<PasskeyOffer, Int>>) {
            entries = offers
        }
        override fun answerGet(json: String) {
            assertion = json
        }
        override fun answerCreate(json: String) {
            registration = json
        }
        override fun fail(failure: PasskeyFailure, text: String) {
            this.failure = failure to text
        }
    }

    private fun env(): Env = Env().apply {
        files.create(file, "Pixel", identity)
    }

    private fun options(user: String = "alice", exclude: List<String> = emptyList(), algorithms: List<Int> = listOf(ES256)) = JSONObject()
        .put("rp", JSONObject().put("id", rp).put("name", "Example"))
        .put("user", JSONObject().put("id", b64(user.toByteArray())).put("name", user).put("displayName", user.replaceFirstChar(Char::uppercase)))
        .put("challenge", b64("registration challenge".toByteArray()))
        .put("pubKeyCredParams", org.json.JSONArray(algorithms.map { JSONObject().put("type", "public-key").put("alg", it) }))
        .put("excludeCredentials", org.json.JSONArray(exclude.map { JSONObject().put("type", "public-key").put("id", it) }))
        .toString()

    private fun request(challenge: String = "sign-in challenge") =
        JSONObject().put("rpId", rp).put("challenge", b64(challenge.toByteArray())).put("userVerification", "required").toString()

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun unb64(text: String) = Base64.getUrlDecoder().decode(text)
    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun run(env: Env, task: PasskeyTask): PasskeyModel = PasskeyModel(env, task).also { it.start() }

    /** Creates a passkey for `user` as the app, for a relying party listing `algorithms`, and answers its registration. */
    private fun register(env: Env, user: String = "alice", algorithms: List<Int> = listOf(ES256)): JSONObject {
        run(env, PasskeyTask.Create(null, options(user, algorithms = algorithms), app))
        return JSONObject(requireNotNull(env.registration) { "no registration: ${env.failure}" })
    }

    private fun flags(authenticatorData: ByteArray) = authenticatorData[32].toInt() and 0xff

    private fun verifies(publicKey: ByteArray, authenticatorData: ByteArray, clientDataHash: ByteArray, signature: ByteArray, algorithm: Int = ES256): Boolean {
        val (keys, signatures) = when (algorithm) {
            ML_DSA_87 -> "ML-DSA-87" to "ML-DSA-87"
            ML_DSA_65 -> "ML-DSA-65" to "ML-DSA-65"
            else -> "EC" to "SHA256withECDSA"
        }
        val key = KeyFactory.getInstance(keys).generatePublic(X509EncodedKeySpec(publicKey))
        return Signature.getInstance(signatures).run {
            initVerify(key)
            update(authenticatorData + clientDataHash)
            verify(signature)
        }
    }

    @Test
    fun anAppRegistersAPasskeyThatTheStoreFileHoldsWithUserVerification() {
        val env = env()
        val registration = register(env)
        val response = registration.getJSONObject("response")
        val clientData = JSONObject(String(unb64(response.getString("clientDataJSON"))))
        assertEquals("webauthn.create", clientData.getString("type"))
        assertEquals(appOrigin, clientData.getString("origin"))
        assertEquals(b64("registration challenge".toByteArray()), clientData.getString("challenge"))
        val authenticatorData = unb64(response.getString("authenticatorData"))
        assertTrue(sha256(rp.toByteArray()).contentEquals(authenticatorData.copyOfRange(0, 32)))
        assertEquals(0x04, flags(authenticatorData) and 0x04)
        assertEquals(1, env.verifications)

        val reader = FileStores()
        reader.open(file.id, file.label, env.documents.bytes.getValue(file.uri), identity)
        val stored = reader.passkeys(file.id).single()
        assertEquals(rp, stored.name)
        assertEquals("alice", stored.userName)
    }

    @Test
    fun anAppSignsInWithTheRegisteredPasskeyOverClientDataWithItsOrigin() {
        val env = env()
        val registered = register(env)
        val publicKey = unb64(registered.getJSONObject("response").getString("publicKey"))
        run(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = app))

        val assertion = JSONObject(requireNotNull(env.assertion) { "no assertion: ${env.failure}" })
        assertEquals(registered.getString("id"), assertion.getString("id"))
        val response = assertion.getJSONObject("response")
        val clientDataJson = unb64(response.getString("clientDataJSON"))
        val clientData = JSONObject(String(clientDataJson))
        assertEquals("webauthn.get", clientData.getString("type"))
        assertEquals(appOrigin, clientData.getString("origin"))
        val authenticatorData = unb64(response.getString("authenticatorData"))
        assertEquals(0x05, flags(authenticatorData) and 0x05)
        assertTrue(verifies(publicKey, authenticatorData, sha256(clientDataJson), unb64(response.getString("signature"))))
        assertEquals("alice", String(unb64(response.getString("userHandle"))))
        assertEquals(2, env.verifications)
    }

    /** Registers with a relying party listing `algorithms`, expects a passkey of the first one, and signs in with it. */
    private fun registersAndSignsInWithTheFirstOf(vararg algorithms: Int) {
        val env = env()
        val registered = register(env, algorithms = algorithms.toList()).getJSONObject("response")
        val algorithm = algorithms.first()
        assertEquals(algorithm, registered.getInt("publicKeyAlgorithm"))
        run(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = app))

        val response = JSONObject(requireNotNull(env.assertion) { "no assertion: ${env.failure}" }).getJSONObject("response")
        assertTrue(
            verifies(
                unb64(registered.getString("publicKey")),
                unb64(response.getString("authenticatorData")),
                sha256(unb64(response.getString("clientDataJSON"))),
                unb64(response.getString("signature")),
                algorithm,
            ),
        )
    }

    @Test
    fun aRelyingPartyThatPrefersMlDsa87GetsSuchAPasskey() = registersAndSignsInWithTheFirstOf(ML_DSA_87, ML_DSA_65, ES256)

    @Test
    fun aRelyingPartyThatPrefersMlDsa65GetsSuchAPasskey() = registersAndSignsInWithTheFirstOf(ML_DSA_65, ML_DSA_87, ES256)

    @Test
    fun aRelyingPartyThatPrefersEs256GetsSuchAPasskey() = registersAndSignsInWithTheFirstOf(ES256, ML_DSA_87)

    @Test
    fun aBrowserSignsInOverTheHashOfTheClientDataItBuilt() {
        val env = env()
        val publicKey = unb64(register(env).getJSONObject("response").getString("publicKey"))
        val hash = sha256("client data the browser built".toByteArray())
        val browser = Requester.Browser("com.android.chrome", "https://$rp", hash)
        run(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = browser))

        val response = JSONObject(requireNotNull(env.assertion) { "no assertion: ${env.failure}" }).getJSONObject("response")
        val authenticatorData = unb64(response.getString("authenticatorData"))
        assertTrue(verifies(publicKey, authenticatorData, hash, unb64(response.getString("signature"))))
    }

    @Test
    fun aBrowserPageOfAnotherSiteIsRefusedThePasskey() {
        val env = env()
        register(env)
        val browser = Requester.Browser("com.android.chrome", "https://evil.example", ByteArray(32))
        run(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = browser))
        assertNull(env.assertion)
        val model = PasskeyModel(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = browser))
        model.start()
        val ui = model.ui as PasskeyUi.Message
        assertEquals(env.text(R.string.passkey_origin_mismatch), ui.text)
        model.close()
        assertEquals(PasskeyFailure.UNKNOWN, env.failure?.first)
    }

    @Test
    fun aBrowserWithoutAClientDataHashIsNotAnswered() {
        val env = env()
        register(env)
        val browser = Requester.Browser("com.android.chrome", "https://$rp", null)
        val model = run(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = browser))
        assertEquals(PasskeyUi.Message(env.text(R.string.provider_no_hash), PasskeyFailure.UNKNOWN), model.ui)
        assertEquals(1, env.verifications)
    }

    @Test
    fun anAppTheRelyingPartyDoesNotLinkGetsNoPasskeyAndNoPrompt() {
        val env = env()
        register(env)
        env.links.clear()
        val model = run(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = app))
        assertEquals(PasskeyUi.Message(env.text(R.string.provider_app_unverified, rp), PasskeyFailure.NO_CREDENTIAL), model.ui)
        assertNull(env.assertion)
        assertEquals(1, env.verifications)
        val created = run(env, PasskeyTask.Create(null, options("bob"), app))
        assertTrue(created.ui is PasskeyUi.Message)
        assertNull(env.registration?.takeIf { it.contains("bob") })
    }

    @Test
    fun aLoginThatAsksForConfirmationSignsOnlyOnceConfirmed() {
        val env = env()
        register(env)
        val model = run(env, PasskeyTask.Get(file.id, rp, confirm = true, request = request(), requester = app))
        assertEquals(PasskeyUi.Confirm(rp, rp), model.ui)
        assertNull(env.assertion)
        model.confirm()
        assertNotNull(env.assertion)
    }

    @Test
    fun aCancelledPromptSignsNothingAndReportsTheCancellation() {
        val env = env()
        register(env)
        env.verification = Result.failure(SecurityException("cancelled"))
        run(env, PasskeyTask.Get(file.id, rp, confirm = false, request = request(), requester = app))
        assertNull(env.assertion)
        assertEquals(PasskeyFailure.CANCELLED, env.failure?.first)
    }

    @Test
    fun aSecondAccountGetsItsOwnNameAndAnExcludedOneIsRefused() {
        val env = env()
        val alice = register(env)
        register(env, "bob")
        val reader = FileStores()
        reader.open(file.id, file.label, env.documents.bytes.getValue(file.uri), identity)
        assertEquals(setOf(rp, "$rp (bob)"), reader.passkeys(file.id).map { it.name }.toSet())

        env.registration = null
        val model = run(env, PasskeyTask.Create(null, options("carol", exclude = listOf(alice.getString("id"))), app))
        model.close()
        assertNull(env.registration)
        assertEquals(PasskeyFailure.EXCLUDED, env.failure?.first)
    }

    /** What the caller learns of `task`, which the core refuses. */
    private fun refusal(env: Env, task: PasskeyTask): PasskeyFailure? {
        env.failure = null
        run(env, task).close()
        return env.failure?.first
    }

    @Test
    fun refusedInputsOfTheRandomFunctionReachTheCallerAsTheErrorsWebAuthnNames() {
        val env = env()
        val id = register(env).getString("id")
        env.registration = null
        fun prf(options: String, vararg credentials: String) = JSONObject(options).put(
            "extensions",
            JSONObject().put("prf", JSONObject().put("evalByCredential", JSONObject(credentials.associateWith { JSONObject().put("first", "AQ") }))),
        )
        fun get(request: JSONObject) = PasskeyTask.Get(file.id, rp, confirm = false, request = request.toString(), requester = app)

        assertEquals(PasskeyFailure.NOT_SUPPORTED, refusal(env, PasskeyTask.Create(null, prf(options("bob"), id).toString(), app)))
        assertNull(env.registration)
        assertEquals(PasskeyFailure.NOT_SUPPORTED, refusal(env, get(prf(request(), id))))
        val allowed = org.json.JSONArray().put(JSONObject().put("type", "public-key").put("id", id))
        assertEquals(PasskeyFailure.SYNTAX, refusal(env, get(prf(request(), b64("another".toByteArray())).put("allowCredentials", allowed))))
        assertNull(env.assertion)
    }

    @Test
    fun closedStoresOpenWithOneAuthenticationAndAnswerTheBeginPhase() {
        val env = env()
        val registered = register(env)
        env.lock()
        assertFalse(env.unlocked())
        val queries = listOf(
            PasskeyQuery(PasskeyRequest("other.example", emptyList()), app),
            PasskeyQuery(PasskeyRequest(rp, emptyList()), app),
        )
        run(env, PasskeyTask.Unlock(queries))
        assertEquals(1, env.authentications)
        val (offer, index) = requireNotNull(env.entries).single()
        assertEquals(1, index)
        assertEquals(file.id, offer.store)
        assertEquals(rp, offer.name)
        assertEquals(registered.getString("id"), offer.credentialId)
        assertEquals("alice", offer.userName)
    }

    @Test
    fun withSeveralStoresThePersonPicksOne() {
        val env = env()
        val work = StoreFile("work", "content://work", "Work")
        env.files.create(work, "Pixel", identity)
        val model = run(env, PasskeyTask.Create(null, options(), app))
        val stores = model.ui as PasskeyUi.Stores
        assertEquals(setOf(file.id, work.id), stores.stores.map { it.id }.toSet())
        model.choose(work.id)
        assertNotNull(env.registration)
        val reader = FileStores()
        reader.open(work.id, work.label, env.documents.bytes.getValue(work.uri), identity)
        assertEquals(listOf(rp), reader.passkeys(work.id).map { it.name })
    }
}
