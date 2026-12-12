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
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.EcdsaSigner
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.attestationReport
import wtf.metio.pasejo.core.generateSecret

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
        // The server compares the attested leaf with the composite key's P-384 half, its last 97 bytes.
        assertArrayEquals(Spki.p384Point(certificate(signing[0]).publicKey.encoded), keys.signer().publicKey().copyOfRange(ML_DSA_87_PUBLIC_KEY_BYTES, COMPOSITE_PUBLIC_KEY_BYTES))
        assertArrayEquals(Spki.raw(certificate(agreement[0]).publicKey.encoded), keys.agreementPublicKey())
    }

    @Test
    fun theP384KeyLivesInTheTrustedExecutionEnvironmentEvenWithStrongBox() {
        keys.create(Tier.HARDWARE) { it }
        val levels = keys.securityLevels()
        assumeTrue("the key store keeps keys in software", levels.values.all(::secure))
        // StrongBox holds no P-384 key, so the key is never offered to it.
        assertEquals(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, levels[keys.signingAlias])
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
        assertEquals(COMPOSITE_PUBLIC_KEY_BYTES, signer.publicKey().size)
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getCertificate(keys.signingAlias).publicKey
        assertEquals(384, (key as java.security.interfaces.ECPublicKey).params.curve.field.fieldSize)
        // Creating a device makes one composite signature and verifies it.
        Device.create("https://pasejo.example", "phone", signer, keys.enrollmentIdentity(), emptyList())
    }

    /** A P-384 half whose public key is `honest`'s and whose signatures come from `signs`, changed when `corrupt`. */
    private class Lying(private val honest: EcdsaSigner, private val signs: EcdsaSigner, private val corrupt: Boolean) : EcdsaSigner {
        override fun publicKey() = honest.publicKey()
        override fun sign(message: ByteArray) = signs.sign(message).also { if (corrupt) it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
    }

    @Test
    fun aKeyMintSignatureThatDoesNotVerifyIsRefused() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun keyMint(alias: String) = KeyStoreEcdsaSigner(store.getKey(alias, null) as java.security.PrivateKey, Spki.p384Point(store.getCertificate(alias).publicKey.encoded))
        keys.create(Tier.HARDWARE) { it }
        val honest = keyMint(keys.signingAlias)
        val other = DeviceKeys(File(dir, "other"), "$TEST_ALIAS_PREFIX.other", requireAuthentication = false, requireHardware = false)
        try {
            other.create(Tier.HARDWARE) { it }
            for ((lie, ecdsa) in mapOf(
                "a corrupted signature" to Lying(honest, honest, corrupt = true),
                "another KeyMint key's signature" to Lying(honest, keyMint(other.signingAlias), corrupt = false),
            )) {
                try {
                    Device.create("https://pasejo.example", "phone", DeviceSigner(ecdsa, generateSecret()), keys.enrollmentIdentity(), emptyList())
                    fail("$lie was accepted")
                } catch (_: MobileException.Key) {
                }
            }
            // The control: KeyMint's own signatures verify.
            Device.create("https://pasejo.example", "phone", DeviceSigner(honest, generateSecret()), keys.enrollmentIdentity(), emptyList())
        } finally {
            other.destroy()
        }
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
        assertEquals(setOf("tier", "signing.algorithm", "mldsa.sealed", "identity.sealed", "xwing.pub"), dir.list().orEmpty().toSet())
        assertEquals(DeviceKeys.COMPOSITE, File(dir, "signing.algorithm").readText())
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
    fun anEd25519SigningKeyIsReplacedAndTheAgeIdentityStays() {
        for (tier in Tier.entries) {
            keys.createClassic(tier)
            keys.moveToPostQuantum(keepPrevious = false) { it }
            val recipient = keys.recipient()
            assertTrue("$tier", keys.legacySigning)
            assertTrue("$tier", keys.signingReplacementDue)
            try {
                keys.signer()
                fail("$tier signed with an Ed25519 key")
            } catch (_: IllegalStateException) {
            }
            keys.replaceSigningKey()
            assertFalse("$tier", keys.legacySigning)
            assertFalse("$tier", keys.signingReplacementDue)
            assertEquals("$tier", recipient, keys.recipient())
            assertEquals("$tier", COMPOSITE_PUBLIC_KEY_BYTES, keys.signer().publicKey().size)
            Device.create("https://pasejo.example", "phone", keys.signer(), keys.enrollmentIdentity(), emptyList())
            assertTrue("$tier", opensWhatTheRecipientReceives(keys.identity(keys.unsealCipher())))
            keys.destroy()
        }
    }

    @Test
    fun aHybridSigningKeyWithoutTheCompositeMarkIsReplaced() {
        for (tier in Tier.entries) {
            keys.create(tier) { it }
            val before = keys.signer().publicKey()
            // Keys made before composite signatures carry no algorithm.
            File(dir, "signing.algorithm").delete()
            assertTrue("$tier", keys.legacySigning)
            keys.replaceSigningKey()
            assertFalse("$tier", keys.legacySigning)
            assertFalse("$tier", before.contentEquals(keys.signer().publicKey()))
            keys.destroy()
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
        // A sealed secret carries a 12-byte IV and a 16-byte tag around the
        // 48-byte P-384 scalar or the 32-byte seeds.
        assertEquals(76, File(dir, "signing.sealed").length())
        for (name in listOf("mldsa.sealed", "identity.sealed")) {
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
            keys.replaceSigningKey()
            assertFalse("$tier", keys.signingReplacementDue)
            val first = keys.signer().publicKey()
            keys.identities(keys.unsealCipher()) { it }
            assertTrue("$tier", keys.signingReplacementDue)
            keys.replaceSigningKey()
            assertFalse("$tier", keys.signingReplacementDue)
            assertFalse("$tier", first.contentEquals(keys.signer().publicKey()))
            Device.create("https://pasejo.example", "phone", keys.signer(), keys.enrollmentIdentity(), emptyList())
            keys.enrolled()
            assertFalse("$tier", keys.signingReplacementDue)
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

    /** Whether `identity` opens a store file encrypted to `recipient`. */
    private fun opensWhatItReceives(identity: DecryptionIdentity, recipient: String = identity.recipient()): Boolean {
        val stores = FileStores()
        val bytes = stores.create("probe", "Probe", "phone", keys.enrollmentIdentity())
        stores.addRecipient("probe", "files", recipient)
        val written = (stores.save("probe", bytes, null) as wtf.metio.pasejo.core.SaveOutcome.Write).bytes
        return FileKeyRotation.opensWith(written, identity)
    }

    private fun aliasesWithPrefix(): List<String> =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList().filter { it.startsWith("$TEST_ALIAS_PREFIX.files.") }

    @Test
    fun aRotationStartsAtAnUnlockOnlyWhenAskedOrDue() {
        for (tier in Tier.entries) {
            keys.create(tier) { it }
            val unlocked = keys.identities(keys.unsealCipher(), rotate = { it })
            assertNull("$tier: new keys are not due", unlocked.rotating)
            assertNull("$tier", keys.fileKeys.rotation)
            keys.fileKeys.request()
            // Autofill's unlock never starts one.
            assertNull("$tier", keys.identities(keys.unsealCipher()).rotating)
            val started = keys.identities(keys.unsealCipher(), rotate = { it })
            val rotating = requireNotNull(started.rotating) { "$tier started no rotation" }
            assertTrue("$tier", rotating.postQuantumProtected())
            val rotation = requireNotNull(keys.fileKeys.rotation)
            assertEquals("$tier", Rotation(RotationPhase.ADDING, 1, rotating.recipient(), 0, keys.recipient()), rotation)
            assertFalse("$tier", keys.fileKeys.requested)
            assertTrue("$tier", opensWhatItReceives(rotating))
            // Every later unlock opens the new key too, and starts nothing more.
            val later = keys.identities(keys.unsealCipher(), rotate = { fail("rotated twice"); it })
            assertEquals("$tier", rotating.recipient(), later.rotating?.recipient())
            assertTrue("$tier", opensWhatItReceives(requireNotNull(later.rotating)))
            assertEquals("$tier: files stay on the device identity until the rotation ends", keys.recipient(), keys.fileRecipient())
            keys.destroy()
        }
    }

    @Test
    fun theSealedTierAsksOnceMoreForTheStoreFileKeyAtEveryUnlock() {
        keys.create(Tier.SEALED) { it }
        keys.fileKeys.request()
        var seals = 0
        var unseals = 0
        val started = keys.identities(keys.unsealCipher(), unseal = { unseals++; it }, rotate = { seals++; it })
        assertEquals("the new key is sealed under its own key, which asks once", 1, seals)
        assertEquals("the new key is open already", 0, unseals)
        val rotation = requireNotNull(keys.fileKeys.rotation)
        // While the rotation runs, its new key asks once more.
        keys.identities(keys.unsealCipher(), unseal = { unseals++; it })
        assertEquals(1, unseals)
        keys.fileKeys.promote(rotation)
        keys.retireFileKey(rotation.oldGeneration)
        keys.fileKeys.finished()
        assertEquals(requireNotNull(started.rotating).recipient(), keys.fileRecipient())
        unseals = 0
        val after = keys.identities(keys.unsealCipher(), unseal = { unseals++; it })
        assertEquals("one prompt for the device identity, which the caller made, and one for the store-file key", 1, unseals)
        assertEquals(keys.fileRecipient(), after.files?.recipient())
        assertEquals(keys.recipient(), after.current.recipient())
        assertTrue(keys.fileRecipient() != keys.recipient())
        assertTrue(opensWhatItReceives(after.fileIdentity))
        // The seed is sealed alone: a 12-byte IV, the 32-byte seed and a 16-byte tag.
        assertEquals(60, File(dir, "files-1.sealed").length())
    }

    @Test
    fun theHardwareTierOpensTheStoreFileKeyWithoutAnotherPrompt() {
        keys.create(Tier.HARDWARE) { it }
        keys.fileKeys.request()
        val started = keys.identities(keys.unsealCipher(), unseal = { fail("asked for the store-file key"); it }, rotate = { fail("asked to seal"); it })
        val rotation = requireNotNull(keys.fileKeys.rotation)
        keys.fileKeys.promote(rotation)
        keys.fileKeys.finished()
        val after = keys.identities(keys.unsealCipher(), unseal = { fail("asked for the store-file key"); it })
        assertEquals(started.rotating?.recipient(), after.files?.recipient())
        assertTrue(opensWhatItReceives(after.fileIdentity))
        assertEquals(setOf("$TEST_ALIAS_PREFIX.files.1.agreement", "$TEST_ALIAS_PREFIX.files.1.seal"), aliasesWithPrefix().toSet())
    }

    @Test
    fun aCancelledSealStartsNoRotationAndTheUnlockGoesOn() {
        keys.create(Tier.SEALED) { it }
        keys.fileKeys.request()
        val unlocked = keys.identities(keys.unsealCipher(), rotate = { throw SecurityException("cancelled") })
        assertNull(unlocked.rotating)
        assertEquals(keys.recipient(), unlocked.current.recipient())
        assertNull(keys.fileKeys.rotation)
        assertTrue("the request waits for the next unlock", keys.fileKeys.requested)
        assertTrue(aliasesWithPrefix().isEmpty())
        assertFalse(File(dir, "files-1.pub").exists())
        assertFalse(File(dir, "files-1.sealed").exists())
    }

    @Test
    fun retiringAndDestroyingDeleteTheStoreFileKeys() {
        keys.create(Tier.HARDWARE) { it }
        keys.fileKeys.request()
        keys.identities(keys.unsealCipher(), rotate = { it })
        assertEquals(2, aliasesWithPrefix().size)
        keys.retireFileKey(0)
        assertEquals("the device identity is not a store-file key", 2, aliasesWithPrefix().size)
        keys.retireFileKey(1)
        assertTrue(aliasesWithPrefix().isEmpty())
        keys.fileKeys.clear()
        keys.fileKeys.request()
        keys.identities(keys.unsealCipher(), rotate = { it })
        keys.destroy()
        assertTrue(aliasesWithPrefix().isEmpty())
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    private companion object {
        const val ML_DSA_87_PUBLIC_KEY_BYTES = 2592

        /** The ML-DSA-87 public key followed by the 97-byte P-384 point. */
        const val COMPOSITE_PUBLIC_KEY_BYTES = 2689
    }
}
