// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.attestationReport
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.recipient
import wtf.metio.pasejo.core.softwareAgreement

/**
 * Runs on a phone or emulator without a lock screen, so the keys are
 * created without the authentication requirement the app sets. Emulators
 * keep keys in software, so only [everyKeyIsInSecureHardware] and
 * [softwareKeysAreRefused] require or refuse secure hardware.
 */
@RunWith(AndroidJUnit4::class)
class DeviceKeysTest {
    private lateinit var dir: File
    private lateinit var keys: DeviceKeys

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        dir = File(context.noBackupFilesDir, "test-keys").apply { deleteRecursively() }
        keys = DeviceKeys(dir, TEST_ALIAS_PREFIX, requireAuthentication = false, requireHardware = false)
    }

    @After
    fun tearDown() {
        keys.destroy()
        dir.deleteRecursively()
    }

    private fun secure(level: Int) =
        level == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT || level == KeyProperties.SECURITY_LEVEL_STRONGBOX

    @Test
    fun hardwareKeysCarryAnAttestationTheCoreVerifies() {
        keys.create(Tier.HARDWARE)
        assumeTrue("the key store keeps keys in software", keys.securityLevels().values.all(::secure))
        val (signing, agreement) = requireNotNull(keys.attestation()) { "the key store attested no chain" }
        val report = attestationReport(signing, agreement, (System.currentTimeMillis() / 1000).toULong())
        assertNull(report.problem, report.problem)
        assertTrue(report.security, report.security in setOf("trusted_environment", "strong_box"))
        assertNotNull(report.bootState)
        assertArrayEquals(Spki.raw(certificate(signing[0]).publicKey.encoded), keys.signer().publicKey())
        assertArrayEquals(Spki.raw(certificate(agreement[0]).publicKey.encoded), keys.agreementPublicKey())
    }

    @Test
    fun sealedKeysCarryNoAttestation() {
        keys.create(Tier.SEALED)
        assertNull(keys.attestation())
    }

    private fun certificate(der: ByteArray) =
        java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(der.inputStream()) as java.security.cert.X509Certificate

    @Test
    fun everyKeyIsInSecureHardware() {
        val strict = DeviceKeys(dir, TEST_ALIAS_PREFIX, requireAuthentication = false)
        for (tier in Tier.entries) {
            try {
                strict.create(tier)
            } catch (error: InsecureKeyStoreException) {
                org.junit.Assume.assumeNoException(error)
            }
            for ((alias, level) in strict.securityLevels()) {
                assertTrue("$alias has security level $level", secure(level))
            }
        }
    }

    @Test
    fun softwareKeysAreRefused() {
        keys.create(Tier.SEALED)
        org.junit.Assume.assumeFalse(keys.securityLevels().values.all(::secure))
        val strict = DeviceKeys(dir, TEST_ALIAS_PREFIX, requireAuthentication = false)
        for (tier in Tier.entries) {
            try {
                strict.create(tier)
                fail("$tier keys in software were accepted")
            } catch (_: InsecureKeyStoreException) {
            }
            assertNull(strict.tier)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun hardwareKeysSignForADevice() {
        keys.create(Tier.HARDWARE)
        assertEquals(Tier.HARDWARE, keys.tier)
        val signer = keys.signer()
        assertEquals(32, signer.publicKey().size)
        Device.create("https://pasejo.example", "phone", signer, keys.agreementPublicKey(), emptyList())
    }

    @Test
    fun hardwareAgreementMatchesSoftwareAgreement() {
        keys.create(Tier.HARDWARE)
        val peerSecret = generateSecret()
        val peer = softwareAgreement(peerSecret)
        val agreement = keys.agreement(keys.unsealCipher())
        val inside = agreement.agree(peer.publicKey())
        val outside = peer.agree(keys.agreementPublicKey())
        assertArrayEquals(outside, inside)
    }

    /** Whether this phone's StrongBox makes an RSA-3072 decryption key. */
    private fun strongBoxTakesRsa3072(): Boolean {
        val alias = "pasejo.test.strongbox"
        val generator = java.security.KeyPairGenerator.getInstance("RSA", "AndroidKeyStore")
        return try {
            generator.initialize(
                android.security.keystore.KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(3072)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .setIsStrongBoxBacked(true)
                    .build(),
            )
            generator.generateKeyPair()
            true
        } catch (_: Exception) {
            false
        } finally {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    @Test
    fun sealingKeysLiveInStrongBoxWhereItTakesThem() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(
            "the phone has no StrongBox",
            context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_STRONGBOX_KEYSTORE),
        )
        val rsa = strongBoxTakesRsa3072()
        keys.create(Tier.SEALED)
        val levels = keys.securityLevels()
        assertEquals(KeyProperties.SECURITY_LEVEL_STRONGBOX, levels[keys.sealSigningAlias])
        val expected = if (rsa) KeyProperties.SECURITY_LEVEL_STRONGBOX else KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT
        assertEquals("StrongBox takes RSA-3072: $rsa", expected, levels[keys.sealAgreementAlias])
    }

    @Test
    fun sealedKeysSurviveANewInstance() {
        keys.create(Tier.SEALED)
        val first = keys.signer().publicKey()
        val reopened = DeviceKeys(dir, TEST_ALIAS_PREFIX, requireAuthentication = false)
        assertEquals(Tier.SEALED, reopened.tier)
        assertArrayEquals(first, reopened.signer().publicKey())
        Device.create("https://pasejo.example", "phone", reopened.signer(), reopened.agreementPublicKey(), emptyList())
    }

    @Test
    fun sealedAgreementOpensToTheAdvertisedKey() {
        keys.create(Tier.SEALED)
        val cipher = keys.unsealCipher()
        assertNotNull(cipher)
        val agreement = keys.agreement(cipher)
        assertArrayEquals(keys.agreementPublicKey(), agreement.publicKey())
        val peer = softwareAgreement(generateSecret())
        assertArrayEquals(peer.agree(keys.agreementPublicKey()), agreement.agree(peer.publicKey()))
    }

    @Test
    fun theRecipientIsAnAgeRecipient() {
        keys.create(Tier.SEALED)
        assertTrue(recipient(keys.agreementPublicKey()).startsWith("age1"))
    }

    @Test
    fun theSealedTierKeepsNoSecretInTheClear() {
        keys.create(Tier.SEALED)
        val secretFiles = dir.listFiles().orEmpty().filter { it.name.endsWith(".sealed") }
        assertEquals(2, secretFiles.size)
        // A sealed seed carries a 12-byte IV and a 16-byte tag around the
        // 32 secret bytes; an RSA-OAEP block is 384 bytes.
        assertEquals(60, File(dir, "signing.sealed").length())
        assertEquals(384, File(dir, "agreement.sealed").length())
    }

    @Test
    fun theSealedTierNeedsTheAuthenticatedCipher() {
        keys.create(Tier.SEALED)
        try {
            keys.agreement(null)
            fail("the sealed tier opened without a cipher")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aTamperedSealedSeedFails() {
        keys.create(Tier.SEALED)
        val file = File(dir, "signing.sealed")
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        try {
            keys.signer()
            fail("a tampered seed unsealed")
        } catch (_: javax.crypto.AEADBadTagException) {
        }
    }

    @Test
    fun testKeysLeaveTheAppsKeysAlone() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val app = DeviceKeys(File(dir, "app-view"), DeviceKeys.APP_ALIAS_PREFIX)
        val appAliases = listOf(app.signingAlias, app.agreementAlias, app.sealSigningAlias, app.sealAgreementAlias)
        fun snapshot() = appAliases.associateWith { store.getCertificate(it)?.encoded?.toList() }
        val before = snapshot()
        keys.create(Tier.HARDWARE)
        assertEquals(before, snapshot())
        keys.create(Tier.SEALED)
        assertEquals(before, snapshot())
        keys.destroy()
        assertEquals(before, snapshot())
    }

    @Test
    fun destroyRemovesEveryKey() {
        keys.create(Tier.HARDWARE)
        keys.destroy()
        assertNull(keys.tier)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        for (alias in listOf(keys.signingAlias, keys.agreementAlias, keys.sealSigningAlias, keys.sealAgreementAlias)) {
            assertFalse(alias, store.containsAlias(alias))
        }
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aSignerWithoutKeysFails() {
        try {
            keys.signer()
            fail("signed without keys")
        } catch (_: IllegalStateException) {
        }
    }
}
