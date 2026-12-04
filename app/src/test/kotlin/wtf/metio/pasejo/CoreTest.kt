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
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasswordRefusal
import wtf.metio.pasejo.core.generatePassword
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.hybridSigner
import wtf.metio.pasejo.core.packageDomains
import wtf.metio.pasejo.core.passwordDefaults
import wtf.metio.pasejo.core.pqRecipient
import wtf.metio.pasejo.core.recipient
import wtf.metio.pasejo.core.softwareAgreement
import wtf.metio.pasejo.core.softwareSigner
import wtf.metio.pasejo.core.softwareXwing
import wtf.metio.pasejo.core.verifyAppDomain

/** The bindings against the core built for this computer. */
class CoreTest {
    private val server = "https://pasejo.example"

    private fun device(signer: DeviceSigner = softwareSigner(generateSecret())) =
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
        val password = generatePassword(defaults)
        assertEquals(25, password.length)
        assertFalse(password.any { it in "iI1loO0\"'`|" })
        assertTrue(generatePassword(defaults.copy(length = 9u, symbols = true)).length == 9)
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
                Device.create(url, "test", softwareSigner(generateSecret()), pqIdentity(), emptyList())
                fail("$url was accepted")
            } catch (_: MobileException.Invalid) {
            }
        }
    }

    @Test
    fun aSignerReturningInvalidSignaturesIsRefused() {
        val honest = softwareSigner(generateSecret())
        val lying = object : DeviceSigner {
            override fun publicKey() = honest.publicKey()
            override fun sign(message: ByteArray) = honest.sign(message).also { it[0] = (it[0].toInt() xor 1).toByte() }
            override fun mlDsaPublicKey() = honest.mlDsaPublicKey()
            override fun signMlDsa(message: ByteArray) = honest.signMlDsa(message)
        }
        try {
            device(lying)
            fail("a lying signer was accepted")
        } catch (_: MobileException.Key) {
        }
    }

    @Test
    fun aStateRestoresOnlyWithItsSigner() {
        val seed = generateSecret()
        val created = device(softwareSigner(seed.copyOf()))
        val restored = Device.restore(created.state(), softwareSigner(seed), emptyList())
        assertEquals(created.deviceId(), restored.deviceId())
        assertEquals(created.fingerprint(), restored.fingerprint())
        try {
            Device.restore(created.state(), softwareSigner(generateSecret()), emptyList())
            fail("another signer restored the device")
        } catch (_: MobileException) {
        }
    }

    @Test
    fun aHybridDeviceRestoresOnlyWithItsMlDsaHalf() {
        val seed = generateSecret()
        val mlDsa = generateSecret()
        val created = device(hybridSigner(softwareSigner(seed.copyOf()), mlDsa.copyOf()))
        assertFalse(created.signingUpgradePending())
        Device.restore(created.state(), hybridSigner(softwareSigner(seed.copyOf()), mlDsa), emptyList())
        for (other in listOf(softwareSigner(seed.copyOf()), hybridSigner(softwareSigner(seed.copyOf()), generateSecret()))) {
            try {
                Device.restore(created.state(), other, emptyList())
                fail("another signer restored the device")
            } catch (_: MobileException.Key) {
            }
        }
    }

    @Test
    fun aClassicDeviceTakesTheHybridSignerOnce() {
        val seed = generateSecret()
        val created = device(softwareSigner(seed.copyOf()))
        assertFalse(created.signingUpgradePending())
        val restored = Device.restore(created.state(), hybridSoftwareSigner(seed.copyOf()), emptyList())
        assertTrue(restored.signingUpgradePending())
        restored.upgradeSigning()
        assertFalse(restored.signingUpgradePending())
        try {
            Device.restore(restored.state(), softwareSigner(seed), emptyList())
            fail("the upgraded device restored without its ML-DSA half")
        } catch (_: MobileException.Key) {
        }
    }

    @Test
    fun theEnrollmentIdentityNamesTheRecipientAndOpensNothing() {
        val key = softwareXwing(generateSecret())
        val enrollment = DecryptionIdentity.postQuantum(PublicXWing(key.publicKey()))
        assertEquals(pqRecipient(key.publicKey()), enrollment.recipient())
        assertTrue(enrollment.recipient().startsWith("age1pq1"))
        assertTrue(enrollment.postQuantumProtected())
        val created = Device.create(server, "test", hybridSoftwareSigner(), enrollment, emptyList())
        assertTrue(created.state().contains(enrollment.recipient()))
        try {
            PublicXWing(key.publicKey()).decapsulate(ByteArray(1120))
            fail("the enrollment identity decapsulated")
        } catch (_: MobileException.Key) {
        }
    }

    @Test
    fun theStateCarriesNoPrivateKey() {
        val seed = generateSecret()
        val state = device(softwareSigner(seed.copyOf())).state()
        val encoded = java.util.Base64.getEncoder().encodeToString(seed)
        assertFalse(state.contains(encoded))
        assertFalse(state.contains(encoded.trimEnd('=')))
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
        val seed = generateSecret()
        val created = Device.create("https://pasejo.example", "test", softwareSigner(seed.copyOf()), pqIdentity(), emptyList())
        val restored = Device.restore(created.state(), softwareSigner(seed), emptyList())
        assertEquals(false, restored.unlocked())
        assertEquals(emptyList<Any>(), restored.stores())
        val refused = runCatching { restored.reveal("s1", "mail") }.exceptionOrNull()
        assertTrue("a read without an unlock is refused, got $refused", refused is MobileException)
        val foreign = runCatching { Device.restore(created.state(), softwareSigner(generateSecret()), emptyList()) }.exceptionOrNull()
        assertTrue("another signing key restores nothing, got $foreign", foreign is MobileException.Key)
    }
}
