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
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.attestationReport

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
        keys.create(Tier.HARDWARE) { it }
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
        keys.create(Tier.SEALED) { it }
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
                strict.create(tier) { it }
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
        keys.create(Tier.SEALED) { it }
        org.junit.Assume.assumeFalse(keys.securityLevels().values.all(::secure))
        val strict = DeviceKeys(dir, TEST_ALIAS_PREFIX, requireAuthentication = false)
        for (tier in Tier.entries) {
            try {
                strict.create(tier) { it }
                fail("$tier keys in software were accepted")
            } catch (_: InsecureKeyStoreException) {
            }
            assertNull(strict.tier)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun hardwareKeysSignForADevice() {
        keys.create(Tier.HARDWARE) { it }
        assertEquals(Tier.HARDWARE, keys.tier)
        val signer = keys.signer()
        assertEquals(32, signer.publicKey().size)
        assertEquals(ML_DSA_65_PUBLIC_KEY_BYTES, signer.mlDsaPublicKey()?.size)
        Device.create("https://pasejo.example", "phone", signer, keys.enrollmentIdentity(), emptyList())
    }

    /** Whether `identity` opens a store file encrypted to the recipient the keys advertise. */
    private fun opensWhatTheRecipientReceives(identity: DecryptionIdentity): Boolean {
        val bytes = FileStores().create("probe", "Probe", "phone", keys.enrollmentIdentity())
        return FileStores().open("probe", "Probe", bytes, identity).label == "Probe"
    }

    @Test
    fun theHardwareIdentityIsPostQuantumAndOpensWhatItsRecipientReceives() {
        keys.create(Tier.HARDWARE) { it }
        assertTrue(keys.postQuantum)
        val identity = keys.identity(keys.unsealCipher())
        assertTrue(identity.postQuantumProtected())
        assertEquals(keys.recipient(), identity.recipient())
        assertTrue(opensWhatTheRecipientReceives(identity))
    }

    @Test
    fun theHardwareTierSealsOnlyThePostQuantumHalves() {
        keys.create(Tier.HARDWARE) { it }
        assertEquals(setOf("tier", "mldsa.sealed", "identity.sealed", "xwing.pub"), dir.list().orEmpty().toSet())
        // AES-GCM adds a 12-byte IV and a 16-byte tag to the 32-byte
        // ML-DSA seed and the 64-byte ML-KEM seed.
        assertEquals(60, File(dir, "mldsa.sealed").length())
        assertEquals(92, File(dir, "identity.sealed").length())
        assertEquals(1216, File(dir, "xwing.pub").length())
        assertEquals(
            setOf(keys.signingAlias, keys.agreementAlias, keys.sealIdentityAlias, keys.sealMlDsaAlias),
            keys.securityLevels().keys,
        )
    }

    @Test
    fun aSigningKeyWithoutItsMlDsaHalfGainsOneAndKeepsItsEd25519Key() {
        for (tier in Tier.entries) {
            keys.create(tier) { it }
            val ed25519 = keys.signer().publicKey()
            // Keys made before hybrid signing: no ML-DSA seed and no key sealing one.
            File(dir, "mldsa.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(keys.sealMlDsaAlias)
            assertFalse(keys.hybridSigning)
            assertNull(keys.signer().mlDsaPublicKey())
            val classic = Device.create("https://pasejo.example", "phone", keys.signer(), keys.enrollmentIdentity(), emptyList())
            keys.ensureHybridSigning()
            assertTrue(keys.hybridSigning)
            val hybrid = keys.signer()
            assertArrayEquals(ed25519, hybrid.publicKey())
            assertEquals(ML_DSA_65_PUBLIC_KEY_BYTES, hybrid.mlDsaPublicKey()?.size)
            val restored = Device.restore(classic.state(), hybrid, emptyList())
            assertTrue("$tier", restored.signingUpgradePending())
            keys.ensureHybridSigning()
            assertArrayEquals(hybrid.mlDsaPublicKey(), keys.signer().mlDsaPublicKey())
        }
    }

    @Test
    fun sealingKeysLiveInStrongBoxWhereItTakesThem() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(
            "the phone has no StrongBox",
            context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_STRONGBOX_KEYSTORE),
        )
        keys.create(Tier.SEALED) { it }
        val levels = keys.securityLevels()
        for (alias in listOf(keys.sealSigningAlias, keys.sealMlDsaAlias, keys.sealIdentityAlias)) {
            assertEquals(alias, KeyProperties.SECURITY_LEVEL_STRONGBOX, levels[alias])
        }
    }

    @Test
    fun sealedKeysSurviveANewInstance() {
        keys.create(Tier.SEALED) { it }
        val first = keys.signer().publicKey()
        val reopened = DeviceKeys(dir, TEST_ALIAS_PREFIX, requireAuthentication = false)
        assertEquals(Tier.SEALED, reopened.tier)
        assertArrayEquals(first, reopened.signer().publicKey())
        assertArrayEquals(keys.signer().mlDsaPublicKey(), reopened.signer().mlDsaPublicKey())
        Device.create("https://pasejo.example", "phone", reopened.signer(), reopened.enrollmentIdentity(), emptyList())
    }

    @Test
    fun theSealedIdentityIsPostQuantumAndOpensWhatItsRecipientReceives() {
        keys.create(Tier.SEALED) { it }
        val cipher = keys.unsealCipher()
        assertNotNull(cipher)
        val identity = keys.identity(cipher)
        assertTrue(identity.postQuantumProtected())
        assertEquals(keys.recipient(), identity.recipient())
        assertTrue(opensWhatTheRecipientReceives(identity))
    }

    @Test
    fun theRecipientIsAPostQuantumAgeRecipient() {
        for (tier in Tier.entries) {
            keys.create(tier) { it }
            assertTrue("$tier", keys.recipient().startsWith("age1pq1"))
            assertEquals(keys.recipient(), keys.enrollmentIdentity().recipient())
        }
    }

    @Test
    fun theSealedTierKeepsNoSecretInTheClear() {
        keys.create(Tier.SEALED) { it }
        val secretFiles = dir.listFiles().orEmpty().filter { it.name.endsWith(".sealed") }
        assertEquals(setOf("signing.sealed", "mldsa.sealed", "identity.sealed"), secretFiles.map { it.name }.toSet())
        // A sealed seed carries a 12-byte IV and a 16-byte tag around the
        // 32 secret bytes.
        for (name in listOf("signing.sealed", "mldsa.sealed", "identity.sealed")) {
            assertEquals(name, 60, File(dir, name).length())
        }
    }

    @Test
    fun theSealedTierNeedsTheAuthenticatedCipher() {
        keys.create(Tier.SEALED) { it }
        try {
            keys.identity(null)
            fail("the sealed tier opened without a cipher")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun aTamperedSealedSeedFails() {
        keys.create(Tier.SEALED) { it }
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
        fun snapshot() = app.allAliases.associateWith { store.getCertificate(it)?.encoded?.toList() ?: store.containsAlias(it) }
        val before = snapshot()
        keys.create(Tier.HARDWARE) { it }
        assertEquals(before, snapshot())
        keys.create(Tier.SEALED) { it }
        assertEquals(before, snapshot())
        keys.destroy()
        assertEquals(before, snapshot())
    }

    @Test
    fun destroyRemovesEveryKey() {
        keys.create(Tier.HARDWARE) { it }
        keys.destroy()
        assertNull(keys.tier)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        for (alias in keys.allAliases) {
            assertFalse(alias, store.containsAlias(alias))
        }
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aTamperedMlDsaSeedFails() {
        keys.create(Tier.HARDWARE) { it }
        val file = File(dir, "mldsa.sealed")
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
    fun classicKeysMoveToPostQuantumAtAnUnlockAndKeepTheirClassicIdentity() {
        for (tier in Tier.entries) {
            keys.createClassic(tier)
            assertTrue("$tier", keys.classic)
            val classic = keys.recipient()
            assertFalse("$tier", classic.startsWith("age1pq1"))
            val file = FileStores().create("probe", "Probe", "phone", keys.enrollmentIdentity())
            val moved = keys.identities(keys.unsealCipher()) { it }
            assertTrue("$tier", keys.postQuantum)
            assertTrue("$tier", moved.current.postQuantumProtected())
            assertEquals(keys.recipient(), moved.current.recipient())
            assertEquals(classic, moved.previous?.recipient())
            assertEquals(classic, keys.previousRecipient())
            assertEquals("Probe", FileStores().open("probe", "Probe", file, moved.forRecipient(classic)).label)
            assertTrue("$tier", opensWhatTheRecipientReceives(moved.current))
            // Every later unlock opens both identities with one cipher.
            val later = keys.identities(keys.unsealCipher()) { fail("moved twice"); it }
            assertEquals(keys.recipient(), later.current.recipient())
            assertEquals("Probe", FileStores().open("probe", "Probe", file, later.forRecipient(classic)).label)
            keys.destroy()
        }
    }

    @Test
    fun theSealedTierSealsItsClassicSecretWithTheXWingSeedAndDropsTheRsaKey() {
        keys.createClassic(Tier.SEALED)
        assertTrue(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(keys.sealAgreementAlias))
        keys.identities(keys.unsealCipher()) { it }
        assertFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(keys.sealAgreementAlias))
        assertEquals(setOf("tier", "signing.sealed", "identity.sealed", "xwing.pub", "previous.pub"), dir.list().orEmpty().toSet())
        // The 32-byte X-Wing seed and the 32-byte X25519 secret, with a
        // 12-byte IV and a 16-byte tag.
        assertEquals(92, File(dir, "identity.sealed").length())
    }

    @Test
    fun anUnlockWithoutMoveLeavesClassicKeysAlone() {
        for (tier in Tier.entries) {
            keys.createClassic(tier)
            val identities = keys.identities(keys.unsealCipher())
            assertTrue("$tier", keys.classic)
            assertNull(identities.previous)
            assertEquals(keys.recipient(), identities.current.recipient())
            keys.destroy()
        }
    }

    @Test
    fun aMoveBeforeASetUpKeepsTheClassicIdentityOnlyWhenAsked() {
        for (tier in Tier.entries) {
            for (keep in listOf(true, false)) {
                keys.createClassic(tier)
                val classic = keys.recipient()
                keys.moveToPostQuantum(keep) { it }
                assertTrue("$tier $keep", keys.postQuantum)
                assertEquals("$tier $keep", if (keep) classic else null, keys.previousRecipient())
                val identities = keys.identities(keys.unsealCipher())
                assertEquals("$tier $keep", if (keep) classic else null, identities.previous?.recipient())
                assertTrue("$tier $keep", opensWhatTheRecipientReceives(identities.current))
                if (tier == Tier.SEALED) assertEquals(if (keep) 92 else 60, File(dir, "identity.sealed").length())
                keys.destroy()
            }
        }
    }

    @Test
    fun aPreviousIdentityNothingNeedsIsDropped() {
        for (tier in Tier.entries) {
            keys.createClassic(tier)
            keys.identities(keys.unsealCipher()) { it }
            val recipient = keys.recipient()
            keys.retirePrevious()
            if (tier == Tier.SEALED) {
                assertTrue(keys.retireDue)
                // Autofill's unlock asks nothing and keeps the identity.
                assertNotNull(keys.identities(keys.unsealCipher()).previous)
                // Without the authentication requirement the seal asks
                // nothing; BiometricTest covers the prompt on a phone.
                val identities = keys.identities(keys.unsealCipher()) { it }
                assertNull(identities.previous)
                assertEquals(60, File(dir, "identity.sealed").length())
            }
            assertNull("$tier", keys.previousRecipient())
            assertFalse("$tier", keys.retireDue)
            val later = keys.identities(keys.unsealCipher()) { it }
            assertNull("$tier", later.previous)
            assertEquals("$tier", recipient, later.current.recipient())
            assertTrue("$tier", opensWhatTheRecipientReceives(later.current))
            keys.destroy()
        }
    }

    @Test
    fun postQuantumKeysDoNotMoveAgain() {
        keys.create(Tier.SEALED) { it }
        val recipient = keys.recipient()
        keys.moveToPostQuantum(true) { fail("moved post-quantum keys"); it }
        assertEquals(recipient, keys.recipient())
        assertNull(keys.previousRecipient())
    }

    @Test
    fun theSigningKeyIsReplacedWhenTheRecipientChangedSinceTheLastDevice() {
        for (tier in Tier.entries) {
            keys.createClassic(tier)
            assertFalse("$tier", keys.signingReplacementDue)
            val ed25519 = keys.signer().publicKey()
            keys.identities(keys.unsealCipher()) { it }
            assertTrue("$tier", keys.signingReplacementDue)
            keys.replaceSigningKey()
            assertFalse("$tier", keys.signingReplacementDue)
            assertTrue("$tier", keys.hybridSigning)
            assertFalse("$tier", ed25519.contentEquals(keys.signer().publicKey()))
            Device.create("https://pasejo.example", "phone", keys.signer(), keys.enrollmentIdentity(), emptyList())
            keys.enrolled()
            assertFalse("$tier", keys.signingReplacementDue)
            keys.requireNewSigningKey()
            assertTrue("$tier", keys.newSigningKeyRequired)
            assertTrue("$tier", keys.signingReplacementDue)
            keys.replaceSigningKey()
            assertFalse("$tier", keys.newSigningKeyRequired)
            keys.destroy()
        }
    }

    @Test
    fun aSignerWithoutKeysFails() {
        try {
            keys.signer()
            fail("signed without keys")
        } catch (_: IllegalStateException) {
        }
    }

    private companion object {
        const val ML_DSA_65_PUBLIC_KEY_BYTES = 1952
    }
}
