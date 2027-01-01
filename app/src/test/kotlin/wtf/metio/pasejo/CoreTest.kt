// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.json.JSONObject
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.EcdsaSigner
import wtf.metio.pasejo.core.InvalidReason
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyRefusal
import wtf.metio.pasejo.core.PasswordRefusal
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.generatePassword
import wtf.metio.pasejo.core.generateEcdsaScalar
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.packageDomains
import wtf.metio.pasejo.core.passwordDefaults
import wtf.metio.pasejo.core.pqRecipient
import wtf.metio.pasejo.core.recipient
import wtf.metio.pasejo.core.softwareAgreement
import wtf.metio.pasejo.core.softwareEcdsaSigner
import wtf.metio.pasejo.core.softwareXwing
import wtf.metio.pasejo.core.verifyAppDomain

/** The bindings against the core built for this computer. */
class CoreTest {
    private val server = "https://pasejo.example"

    private fun device(signer: DeviceSigner = softwareSigner()) =
        Device.create(server, "test", signer, pqIdentity(), emptyList())

    @Test
    fun anOrganizationForbiddingFileStoresStopsStoreFilesThroughTheSource() {
        val core = wtf.metio.pasejo.core.FileStores()
        val source = FileSource(core, FakeStoreFileList(), FakeDocuments())
        val identity = pqIdentity()
        source.setPolicy(device().policy().copy(fileStoresAllowed = false))
        try {
            core.create("work", "Work", "test", identity)
            fail("created a store file under a policy forbidding them")
        } catch (error: MobileException.Policy) {
            assertEquals("file_stores_allowed", error.denial.key)
        }
        source.setPolicy(null)
        core.create("work", "Work", "test", identity)
    }

    @Test
    fun aPasskeyForTheRandomFunctionIsEnabledAndRefusesInputsNamingCredentials() {
        val core = wtf.metio.pasejo.core.FileStores()
        val identity = pqIdentity()
        val bytes = core.create("work", "Work", "test", identity)
        val caller = requireNotNull(Passkeys.caller(Requester.App("com.example.app", listOf("AB:CD"), appOriginOf("certificate".toByteArray()))))
        fun options(prf: String) =
            """{"rp":{"id":"example.com"},"user":{"id":"YWxpY2U","name":"alice"},"challenge":"Yw","pubKeyCredParams":[{"type":"public-key","alg":-7}],"extensions":{"prf":$prf}}"""
        try {
            core.createPasskey("work", "refused", options("""{"evalByCredential":{"BQ":{"first":"AQ"}}}"""), caller, true, bytes, null)
            fail("created a passkey with inputs for other credentials")
        } catch (error: MobileException.Passkey) {
            assertEquals(PasskeyRefusal.PRF_NOT_SUPPORTED, error.refusal)
        }
        val saved = core.createPasskey("work", "example.com", options("{}"), caller, true, bytes, null) as SaveOutcome.Write
        core.committed("work", saved.bytes)
        val results = JSONObject(core.passkeyRegistration("work", "example.com")).getJSONObject("clientExtensionResults")
        assertTrue(results.getJSONObject("prf").getBoolean("enabled"))
    }

    @Test
    fun agreementsMeet() {
        val alice = softwareAgreement(generateSecret())
        val bob = softwareAgreement(generateSecret())
        assertArrayEquals(alice.agree(bob.publicKey()), bob.agree(alice.publicKey()))
    }

    @Test
    fun secretsAreFresh() {
        assertEquals(32, generateSecret().size)
        assertFalse(generateSecret().contentEquals(generateSecret()))
    }

    @Test
    fun recipientsAreAgeRecipients() {
        assertTrue(recipient(softwareAgreement(generateSecret()).publicKey()).startsWith("age1"))
    }

    @Test
    fun passwordsFollowTheSharedDefaults() {
        val defaults = passwordDefaults()
        assertEquals(25u, defaults.length)
        assertTrue(defaults.strict)
        val password = String(generatePassword(defaults))
        assertEquals(25, password.length)
        assertFalse(password.any { it in "iI1loO0\"'`|" })
        assertEquals(9, String(generatePassword(defaults.copy(length = 9u, symbols = true))).length)
    }

    @Test
    fun refusedPasswordOptionsNameTheirRule() {
        val none = passwordDefaults().copy(numbers = false, lowercaseLetters = false, uppercaseLetters = false)
        try {
            generatePassword(none)
            fail("generated a password without a kind of character")
        } catch (error: MobileException.Password) {
            assertEquals(PasswordRefusal.NO_CHARACTER_KINDS, error.refusal)
        }
        try {
            generatePassword(passwordDefaults().copy(length = 2u))
            fail("generated a strict password shorter than its kinds")
        } catch (error: MobileException.Password) {
            assertEquals(PasswordRefusal.LENGTH_TOO_SHORT, error.refusal)
        }
    }

    @Test(expected = MobileException.Key::class)
    fun shortKeysAreRefused() {
        softwareAgreement(ByteArray(31))
    }

    @Test
    fun packageNamesSpellDomains() {
        assertEquals(listOf("example.com"), packageDomains("com.example.mail"))
        assertEquals(listOf("example.co.uk"), packageDomains("uk.co.example.app"))
        assertEquals(emptyList<String>(), packageDomains("app"))
    }

    @Test
    fun onlyHttpsServersAreAccepted() {
        for (url in listOf("http://pasejo.example", "pasejo.example", "ftp://pasejo.example")) {
            try {
                Device.create(url, "test", softwareSigner(), pqIdentity(), emptyList())
                fail("$url was accepted")
            } catch (_: MobileException.Invalid) {
            }
        }
    }

    /** A P-384 key of the JVM's provider, signing as KeyMint does: `SHA384withECDSA`, DER-encoded. */
    private fun jcaEcdsa(): KeyStoreEcdsaSigner {
        val pair = java.security.KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp384r1"))
        }.generateKeyPair()
        return KeyStoreEcdsaSigner(pair.private, Spki.p384Point(pair.public.encoded))
    }

    @Test
    fun theKeyStoreSignerSignsTheP384HalfOfACompositeKey() {
        val ecdsa = jcaEcdsa()
        val signer = DeviceSigner(ecdsa, generateSecret())
        // mldsaPK (2592 bytes) followed by the platform's uncompressed point.
        assertEquals(2689, signer.publicKey().size)
        assertArrayEquals(ecdsa.publicKey(), signer.publicKey().copyOfRange(2592, 2689))
        // Creating a device makes one composite signature and verifies it.
        device(signer)
    }

    /** A P-384 half that answers with a signature its public key does not verify. */
    private class Lying(private val honest: EcdsaSigner, private val signs: EcdsaSigner = honest, private val corrupt: Boolean = false) : EcdsaSigner {
        override fun publicKey() = honest.publicKey()
        override fun sign(message: ByteArray) = signs.sign(message).also { if (corrupt) it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
    }

    @Test
    fun aP384HalfThatDoesNotVerifyIsRefused() {
        for (honest in listOf(jcaEcdsa(), softwareEcdsaSigner(generateEcdsaScalar()))) {
            val lies = mapOf(
                "a corrupted signature" to Lying(honest, corrupt = true),
                "another key's signature" to Lying(honest, signs = jcaEcdsa()),
                "a signature of nothing" to object : EcdsaSigner {
                    override fun publicKey() = honest.publicKey()
                    override fun sign(message: ByteArray) = ByteArray(0)
                },
            )
            for ((lie, ecdsa) in lies) {
                try {
                    device(DeviceSigner(ecdsa, generateSecret()))
                    fail("$lie was accepted")
                } catch (_: MobileException.Key) {
                }
            }
            // The control: the same key, signing honestly, creates a device.
            device(DeviceSigner(honest, generateSecret()))
        }
    }

    @Test
    fun aP384HalfThatIsNotAnUncompressedPointIsRefused() {
        val point = jcaEcdsa().publicKey()
        val compressed = byteArrayOf((2 + (point[96].toInt() and 1)).toByte()) + point.copyOfRange(1, 49)
        for (bad in listOf(ByteArray(0), point.copyOf(96), compressed, ByteArray(97) { 4 })) {
            val ecdsa = object : EcdsaSigner {
                override fun publicKey() = bad
                override fun sign(message: ByteArray) = throw MobileException.Key("no")
            }
            try {
                DeviceSigner(ecdsa, generateSecret())
                fail("a point of ${bad.size} bytes was accepted")
            } catch (_: MobileException.Key) {
            }
        }
        for (seed in listOf(ByteArray(31), ByteArray(33))) {
            try {
                DeviceSigner(jcaEcdsa(), seed)
                fail("an ML-DSA seed of ${seed.size} bytes was accepted")
            } catch (_: MobileException.Key) {
            }
        }
    }

    @Test
    fun aStateRestoresOnlyWithBothHalvesOfItsSigner() {
        val scalar = generateEcdsaScalar()
        val seed = generateSecret()
        val created = device(softwareSigner(scalar.copyOf(), seed.copyOf()))
        val restored = Device.restore(created.state(), softwareSigner(scalar.copyOf(), seed.copyOf()), emptyList())
        assertEquals(created.deviceId(), restored.deviceId())
        assertEquals(created.fingerprint(), restored.fingerprint())
        for (other in listOf(softwareSigner(generateEcdsaScalar(), seed.copyOf()), softwareSigner(scalar.copyOf(), generateSecret()))) {
            try {
                Device.restore(created.state(), other, emptyList())
                fail("another signer restored the device")
            } catch (_: MobileException.Key) {
            }
        }
    }

    @Test
    fun aStateOfTheFormatBeforeCompositeSignaturesIsRefused() {
        val scalar = generateEcdsaScalar()
        val seed = generateSecret()
        val state = device(softwareSigner(scalar.copyOf(), seed.copyOf())).state()
        val older = org.json.JSONObject(state).put("version", 1).toString()
        try {
            Device.restore(older, softwareSigner(scalar, seed), emptyList())
            fail("a version 1 state was restored")
        } catch (error: MobileException.Invalid) {
            assertEquals(InvalidReason.UNSUPPORTED_STATE, error.reason)
        }
    }

    @Test
    fun theEnrollmentIdentityNamesTheRecipientAndOpensNothing() {
        val key = softwareXwing(generateSecret())
        val enrollment = DecryptionIdentity.postQuantum(PublicXWing(key.publicKey()))
        assertEquals(pqRecipient(key.publicKey()), enrollment.recipient())
        assertTrue(enrollment.recipient().startsWith("age1pq1"))
        assertTrue(enrollment.postQuantumProtected())
        val created = Device.create(server, "test", softwareSigner(), enrollment, emptyList())
        assertTrue(created.state().contains(enrollment.recipient()))
        try {
            PublicXWing(key.publicKey()).decapsulate(ByteArray(1120))
            fail("the enrollment identity decapsulated")
        } catch (_: MobileException.Key) {
        }
    }

    @Test
    fun theStateCarriesNoPrivateKey() {
        val scalar = generateEcdsaScalar()
        val seed = generateSecret()
        val state = device(softwareSigner(scalar.copyOf(), seed.copyOf())).state()
        for (secret in listOf(scalar, seed)) {
            for (encoder in listOf(java.util.Base64.getEncoder(), java.util.Base64.getUrlEncoder())) {
                val encoded = encoder.encodeToString(secret)
                assertFalse(state.contains(encoded))
                assertFalse(state.contains(encoded.trimEnd('=')))
            }
        }
    }

    @Test
    fun eachDeviceIsNew() {
        assertNotEquals(device().deviceId(), device().deviceId())
    }

    @Test
    fun aNewDeviceIsSignedOutAndLocked() {
        val created = device()
        assertFalse(created.signedIn())
        assertFalse(created.unlocked())
        assertEquals(emptyList<Any>(), created.stores())
        try {
            created.enrollment()
            fail("a device without organization reported an enrollment")
        } catch (_: MobileException) {
        }
    }

    @Test
    fun theSignInGoesToTheServer() {
        val url = device().startSignIn(MainActivity.REDIRECT)
        assertTrue(url, url.startsWith("$server/"))
        assertTrue(url, url.contains("challenge="))
    }

    @Test
    fun aForeignRedirectFinishesNoSignIn() {
        val created = device()
        try {
            created.finishSignIn("${MainActivity.REDIRECT}?code=x&state=y")
            fail("finished a sign-in that never started")
        } catch (_: MobileException.Invalid) {
        }
    }

    @Test
    fun appDomainsMustBeHostNames() {
        for (domain in listOf("", "example.com/evil", "user@example.com", "exa mple.com")) {
            try {
                verifyAppDomain(domain, "com.example", listOf("AB".repeat(32)))
                fail("$domain was accepted")
            } catch (_: MobileException.Invalid) {
            }
        }
    }

    /**
     * The sealed tier's restore hands the core only the signing key: the age
     * identity stays sealed to a key that needs an authentication per use. A
     * restored device holds no store keys and opens nothing until an unlock
     * passes it the age identity, so a restore while the phone is locked
     * leaves no key material open.
     */
    @Test
    fun aRestoredSealedDeviceOpensNothingWithoutTheAgeIdentity() {
        val scalar = generateEcdsaScalar()
        val seed = generateSecret()
        val created = Device.create("https://pasejo.example", "test", softwareSigner(scalar.copyOf(), seed.copyOf()), pqIdentity(), emptyList())
        val restored = Device.restore(created.state(), softwareSigner(scalar, seed), emptyList())
        assertEquals(false, restored.unlocked())
        assertEquals(emptyList<Any>(), restored.stores())
        val refused = runCatching { restored.reveal("s1", "mail") }.exceptionOrNull()
        assertTrue("a read without an unlock is refused, got $refused", refused is MobileException)
        val foreign = runCatching { Device.restore(created.state(), softwareSigner(), emptyList()) }.exceptionOrNull()
        assertTrue("another signing key restores nothing, got $foreign", foreign is MobileException.Key)
    }
}
