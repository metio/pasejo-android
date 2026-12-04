// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import java.io.File
import java.security.GeneralSecurityException
import java.security.Key
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.KeyEncapsulation
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.generateMlkemSeed
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.hybridSigner
import wtf.metio.pasejo.core.pqRecipient
import wtf.metio.pasejo.core.recipient
import wtf.metio.pasejo.core.softwareAgreement
import wtf.metio.pasejo.core.softwareSigner
import wtf.metio.pasejo.core.softwareXwing
import wtf.metio.pasejo.core.splitXwing

/** Where the device keys live. */
enum class Tier {
    /**
     * The Ed25519 signing key and the X25519 half of the age identity are
     * generated and used inside KeyMint; the post-quantum halves, which
     * KeyMint cannot hold, are sealed under KeyMint keys.
     */
    HARDWARE,

    /** The keys are generated in memory and sealed under KeyMint keys. */
    SEALED,
}

/** A key store that keeps keys in software, which the app refuses. */
class InsecureKeyStoreException(message: String) : GeneralSecurityException(message)

/** The phone has no secure lock screen, which the age identity needs. */
class NoScreenLockException : GeneralSecurityException("the phone has no secure lock screen")

/**
 * The device's signing key and age identity in Android's key store. The
 * signing key is hybrid, Ed25519 plus ML-DSA-65, and the age identity is
 * post-quantum, an X-Wing key (ML-KEM-768 plus X25519). Keys created before
 * the post-quantum halves existed stay as they are: their signing key gains
 * its ML-DSA half through [ensureHybridSigning], and their X25519 identity
 * stays classic, since store keys and files are encrypted to its recipient.
 * Every key must report a trusted execution environment or StrongBox; keys
 * are excluded from backup, so a new phone is a new device.
 */
class DeviceKeys(
    private val dir: File,
    /** Prefix of every key store alias; keys under different prefixes never touch each other. */
    aliasPrefix: String,
    private val requireAuthentication: Boolean = true,
    private val requireHardware: Boolean = true,
) {
    private val store: KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
    val signingAlias = "$aliasPrefix.signing"
    val agreementAlias = "$aliasPrefix.agreement"
    val sealSigningAlias = "$aliasPrefix.seal.signing"
    val sealAgreementAlias = "$aliasPrefix.seal.agreement"
    val sealMlDsaAlias = "$aliasPrefix.seal.mldsa"
    val sealIdentityAlias = "$aliasPrefix.seal.identity"
    val allAliases = listOf(signingAlias, agreementAlias, sealSigningAlias, sealAgreementAlias, sealMlDsaAlias, sealIdentityAlias)
    private val tierFile = File(dir, "tier")
    private val agreementPublicFile = File(dir, "agreement.pub")
    private val sealedSigningFile = File(dir, "signing.sealed")
    private val sealedAgreementFile = File(dir, "agreement.sealed")
    private val sealedMlDsaFile = File(dir, "mldsa.sealed")
    private val xwingPublicFile = File(dir, "xwing.pub")
    private val sealedIdentityFile = File(dir, "identity.sealed")
    private val allFiles = listOf(
        tierFile, agreementPublicFile, sealedSigningFile, sealedAgreementFile,
        sealedMlDsaFile, xwingPublicFile, sealedIdentityFile,
    )

    val tier: Tier?
        get() = tierFile.takeIf(File::exists)?.readText()?.let { runCatching { Tier.valueOf(it) }.getOrNull() }

    /** Whether the age identity is post-quantum; keys created before it are classic X25519. */
    val postQuantum: Boolean
        get() = xwingPublicFile.exists()

    /** Whether the signing key has its ML-DSA-65 half. */
    val hybridSigning: Boolean
        get() = sealedMlDsaFile.exists()

    /**
     * Creates the hybrid signing key and the post-quantum age identity in
     * `tier`, refusing a key store without secure hardware. The identity's
     * seed is sealed under a key that needs an authentication for every
     * use, sealing included, so `authenticate` asks the person once: with
     * the cipher to authenticate for in the sealed tier, with `null` for
     * the hardware tier's window; it returns the cipher the authentication
     * unlocked. Off the main thread only, since it waits for the person.
     */
    fun create(tier: Tier, authenticate: (Cipher?) -> Cipher?) {
        destroy()
        dir.mkdirs()
        try {
            when (tier) {
                Tier.HARDWARE -> createHardware(authenticate)
                Tier.SEALED -> createSealed(authenticate)
            }
            createMlDsa()
            if (requireHardware) requireSecureHardware(aliases(tier))
            tierFile.writeText(tier.name)
        } catch (error: Exception) {
            destroy()
            throw error
        }
    }

    /**
     * Adds the ML-DSA-65 half to a signing key created without one. The
     * Ed25519 half stays, so the device keeps its identity and the core
     * records the new half with `upgradeSigning`.
     */
    fun ensureHybridSigning() {
        if (tier == null || hybridSigning) return
        try {
            createMlDsa()
            if (requireHardware) requireSecureHardware(listOf(sealMlDsaAlias))
        } catch (error: Exception) {
            if (store.containsAlias(sealMlDsaAlias)) store.deleteEntry(sealMlDsaAlias)
            sealedMlDsaFile.delete()
            throw error
        }
    }

    /** Deletes every key and sealed blob. */
    fun destroy() {
        for (alias in allAliases) {
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
        allFiles.forEach(File::delete)
    }

    /**
     * The signing key, usable without authentication: hybrid once the
     * ML-DSA-65 half exists, Ed25519 alone before.
     */
    fun signer(): DeviceSigner {
        val ed25519 = ed25519Signer()
        if (!hybridSigning) return ed25519
        val seed = unsealGcm(secretKey(sealMlDsaAlias), sealedMlDsaFile.readBytes())
        return try {
            hybridSigner(ed25519, seed)
        } finally {
            seed.fill(0)
        }
    }

    private fun ed25519Signer(): DeviceSigner = when (tier) {
        Tier.HARDWARE -> KeyStoreSigner(privateKey(signingAlias), keyStorePublicKey(signingAlias))
        Tier.SEALED -> {
            val seed = unsealGcm(secretKey(sealSigningAlias), sealedSigningFile.readBytes())
            try {
                softwareSigner(seed)
            } finally {
                seed.fill(0)
            }
        }
        null -> throw IllegalStateException("no device keys")
    }

    /**
     * The raw X25519 public key in KeyMint, the half of the hardware tier's
     * age identity that a key attestation names, or the whole identity of
     * classic keys.
     */
    fun agreementPublicKey(): ByteArray = when (tier) {
        Tier.HARDWARE -> keyStorePublicKey(agreementAlias)
        Tier.SEALED -> if (postQuantum) throw IllegalStateException("the sealed tier's age identity has no X25519 key of its own") else agreementPublicFile.readBytes()
        null -> throw IllegalStateException("no device keys")
    }

    /** The age recipient store keys and files are encrypted to: `age1pq1…`, or `age1…` for classic keys. */
    fun recipient(): String = if (postQuantum) pqRecipient(xwingPublicFile.readBytes()) else recipient(agreementPublicKey())

    /**
     * An identity that carries only the recipient, for enrolling a device,
     * which needs no authentication; it opens nothing.
     */
    fun enrollmentIdentity(): DecryptionIdentity = if (postQuantum) {
        DecryptionIdentity.postQuantum(PublicXWing(xwingPublicFile.readBytes()))
    } else {
        DecryptionIdentity.classic(PublicAgreement(agreementPublicKey()))
    }

    /**
     * The cipher the person authenticates for in the sealed tier, passed to
     * `BiometricPrompt` as its crypto object. The hardware tier
     * authenticates for a time window instead and returns `null`.
     */
    fun unsealCipher(): Cipher? = when (tier) {
        Tier.SEALED -> if (postQuantum) {
            gcmDecryptCipher(secretKey(sealIdentityAlias), sealedIdentityFile.readBytes())
        } else {
            Cipher.getInstance(RSA_OAEP).apply { init(Cipher.DECRYPT_MODE, privateKey(sealAgreementAlias), OAEP) }
        }
        else -> null
    }

    /**
     * The age identity, after the person authenticated (with `cipher` in
     * the sealed tier). The hardware tier's ML-KEM seed opens only within
     * the authentication window, so this runs right after the prompt.
     */
    fun identity(cipher: Cipher?): DecryptionIdentity = when (tier) {
        Tier.HARDWARE -> {
            val agreement = KeyStoreAgreement(privateKey(agreementAlias), agreementPublicKey())
            if (postQuantum) {
                val seed = authenticated { unsealGcm(secretKey(sealIdentityAlias), sealedIdentityFile.readBytes()) }
                try {
                    DecryptionIdentity.postQuantum(splitXwing(agreement, seed))
                } finally {
                    seed.fill(0)
                }
            } else {
                DecryptionIdentity.classic(agreement)
            }
        }
        Tier.SEALED -> {
            val unsealer = requireNotNull(cipher) { "the sealed tier needs the authenticated cipher" }
            val secret = if (postQuantum) {
                val sealed = sealedIdentityFile.readBytes()
                unsealer.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
            } else {
                unsealer.doFinal(sealedAgreementFile.readBytes())
            }
            try {
                if (postQuantum) DecryptionIdentity.postQuantum(softwareXwing(secret)) else DecryptionIdentity.classic(softwareAgreement(secret))
            } finally {
                secret.fill(0)
            }
        }
        null -> throw IllegalStateException("no device keys")
    }

    /** The security level of every key, for display and for tests. */
    fun securityLevels(): Map<String, Int> {
        val current = tier ?: return emptyMap()
        return aliases(current).associateWith { securityLevel(store.getKey(it, null)) }
    }

    /** The aliases of the keys `tier` holds now. */
    private fun aliases(tier: Tier) = when (tier) {
        Tier.HARDWARE -> listOf(signingAlias, agreementAlias, sealIdentityAlias, sealMlDsaAlias)
        Tier.SEALED -> listOf(sealSigningAlias, sealAgreementAlias, sealIdentityAlias, sealMlDsaAlias)
    }.filter(store::containsAlias)

    private fun createHardware(authenticate: (Cipher?) -> Cipher?) {
        generateAttested(
            "EC",
            KeyGenParameterSpec.Builder(signingAlias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("ed25519"))
                .setDigests(KeyProperties.DIGEST_NONE)
                .unlockedDeviceRequired(),
        )
        generateAttested(
            "XDH",
            KeyGenParameterSpec.Builder(agreementAlias, KeyProperties.PURPOSE_AGREE_KEY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("x25519"))
                .authenticated(AUTHENTICATION_WINDOW_SECONDS),
        )
        // The ML-KEM seed is sealed under an AES key that opens for the
        // same window as the X25519 key.
        val sealing = generateIdentitySealingKey(AUTHENTICATION_WINDOW_SECONDS)
        val seed = generateMlkemSeed()
        try {
            xwingPublicFile.writeBytes(splitXwing(KeyStoreAgreement(privateKey(agreementAlias), keyStorePublicKey(agreementAlias)), seed.copyOf()).publicKey())
            if (requireAuthentication) authenticate(null)
            sealedIdentityFile.writeBytes(authenticated { sealGcm(sealing, seed) })
        } finally {
            seed.fill(0)
        }
    }

    /**
     * Generates a key with an attestation, which an organization may require
     * at enrollment, and without one on a key store that cannot attest.
     */
    private fun generateAttested(algorithm: String, spec: KeyGenParameterSpec.Builder) {
        try {
            generatePair(algorithm, spec.setAttestationChallenge(ATTESTATION_CHALLENGE))
        } catch (error: java.security.ProviderException) {
            generatePair(algorithm, spec.setAttestationChallenge(null))
        }
    }

    /**
     * The attestation chains of the signing and agreement keys, leaf first,
     * or `null` when the keys are sealed or the key store did not attest
     * them.
     */
    fun attestation(): Pair<List<ByteArray>, List<ByteArray>>? {
        if (tier != Tier.HARDWARE) return null
        val chain = { alias: String ->
            store.getCertificateChain(alias)?.takeIf { it.size > 1 }?.map { it.encoded }
        }
        val signing = chain(signingAlias) ?: return null
        val agreement = chain(agreementAlias) ?: return null
        return signing to agreement
    }

    private fun createSealed(authenticate: (Cipher?) -> Cipher?) {
        val sealing = generateSecretKey(
            KeyGenParameterSpec.Builder(sealSigningAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .unlockedDeviceRequired(),
        )
        val seed = generateSecret()
        try {
            sealedSigningFile.writeBytes(sealGcm(sealing, seed))
        } finally {
            seed.fill(0)
        }
        // The age identity's X-Wing seed is sealed under an AES key that
        // needs an authentication bound to each use.
        val identitySealing = generateIdentitySealingKey(0)
        val xwingSeed = generateSecret()
        try {
            xwingPublicFile.writeBytes(softwareXwing(xwingSeed.copyOf()).publicKey())
            val sealer = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, identitySealing) }
            val unlocked = if (requireAuthentication) requireNotNull(authenticate(sealer)) { "no authenticated cipher" } else sealer
            sealedIdentityFile.writeBytes(unlocked.iv + unlocked.doFinal(xwingSeed))
        } finally {
            xwingSeed.fill(0)
        }
    }

    /**
     * The ML-DSA-65 seed of the signing key, sealed under an AES key of its
     * own that, like the Ed25519 key, signs without an authentication.
     */
    private fun createMlDsa() {
        val sealing = generateSecretKey(
            KeyGenParameterSpec.Builder(sealMlDsaAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .unlockedDeviceRequired(),
        )
        val seed = generateSecret()
        try {
            sealedMlDsaFile.writeBytes(sealGcm(sealing, seed))
        } finally {
            seed.fill(0)
        }
    }

    /**
     * The AES-256 key the age identity's seed is sealed under. It opens for
     * `seconds` after an authentication, or for one use bound to the prompt
     * when 0.
     */
    private fun generateIdentitySealingKey(seconds: Int): SecretKey = generateSecretKey(
        KeyGenParameterSpec.Builder(sealIdentityAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .authenticated(seconds),
    )

    private fun <T> authenticated(work: () -> T): T = try {
        work()
    } catch (_: UserNotAuthenticatedException) {
        throw MobileException.Key("authentication required")
    }

    private fun KeyGenParameterSpec.Builder.unlockedDeviceRequired() = apply {
        // The flag misbehaves on Android 12 to 14: keys become unusable
        // without a secure lock screen and are deleted when it is removed.
        if (Build.VERSION.SDK_INT >= 35) setUnlockedDeviceRequired(true)
    }

    private fun KeyGenParameterSpec.Builder.authenticated(seconds: Int) = apply {
        if (requireAuthentication) {
            setUserAuthenticationRequired(true)
            setUserAuthenticationParameters(
                seconds,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
            setInvalidatedByBiometricEnrollment(true)
        }
    }

    private fun generatePair(algorithm: String, spec: KeyGenParameterSpec.Builder) {
        val generator = KeyPairGenerator.getInstance(algorithm, ANDROID_KEY_STORE)
        generator.initialize(spec.build())
        generator.generateKeyPair()
    }

    private fun generateSecretKey(spec: KeyGenParameterSpec.Builder): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        return preferStrongBox { inStrongBox ->
            generator.init(spec.setIsStrongBoxBacked(inStrongBox).build())
            generator.generateKey()
        }
    }

    private fun requireSecureHardware(aliases: List<String>) {
        for (alias in aliases) {
            val level = securityLevel(store.getKey(alias, null))
            if (level != KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT &&
                level != KeyProperties.SECURITY_LEVEL_STRONGBOX
            ) {
                throw InsecureKeyStoreException("the key store keeps $alias in software (security level $level)")
            }
        }
    }

    private fun privateKey(alias: String) = store.getKey(alias, null) as PrivateKey

    /** The raw public key of a Curve25519 key in KeyMint. */
    private fun keyStorePublicKey(alias: String) = Spki.raw(store.getCertificate(alias).publicKey.encoded)

    private fun secretKey(alias: String) = store.getKey(alias, null) as SecretKey

    companion object {
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        /** The aliases of the app's own keys. Tests use another prefix, since they share the app's key store. */
        const val APP_ALIAS_PREFIX = "pasejo"

        /** How long one authentication opens the hardware tier's age identity. */
        const val AUTHENTICATION_WINDOW_SECONDS = 15

        /**
         * The challenge attested keys carry. The server checks that an
         * attestation names the device's own keys, so a fixed challenge
         * suffices.
         */
        private val ATTESTATION_CHALLENGE = "pasejo device keys".toByteArray()

        private const val RSA_OAEP = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        private val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
        private const val GCM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12

        /** The tier this phone supports: Curve25519 in KeyMint needs KeyMint 2. */
        fun supportedTier(hasHardwareKeystore200: Boolean): Tier =
            if (hasHardwareKeystore200) Tier.HARDWARE else Tier.SEALED

        fun securityLevel(key: Key): Int {
            val info = when (key) {
                is SecretKey -> SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEY_STORE)
                    .getKeySpec(key, KeyInfo::class.java) as KeyInfo
                // Curve25519 keys report EdDSA or XDH, which the key store's
                // key factory does not answer to; its EC factory reads them.
                else -> KeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE)
                    .takeIf { key.algorithm != KeyProperties.KEY_ALGORITHM_RSA }
                    ?.getKeySpec(key, KeyInfo::class.java)
                    ?: KeyFactory.getInstance(key.algorithm, ANDROID_KEY_STORE).getKeySpec(key, KeyInfo::class.java)
            }
            return info.securityLevel
        }

        /** IV and ciphertext under an AES-GCM key of the key store. */
        fun sealGcm(key: SecretKey, plain: ByteArray): ByteArray {
            val cipher = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
            return cipher.iv + cipher.doFinal(plain)
        }

        fun unsealGcm(key: SecretKey, sealed: ByteArray): ByteArray =
            gcmDecryptCipher(key, sealed).doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)

        /** The cipher that opens `sealed`, which carries its IV in front. */
        fun gcmDecryptCipher(key: SecretKey, sealed: ByteArray): Cipher {
            require(sealed.size > IV_BYTES) { "sealed data is truncated" }
            return Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV_BYTES)) }
        }
    }
}

/**
 * Runs `generate` in StrongBox and, when StrongBox refuses the key, in the
 * trusted execution environment. StrongBox needs to support only some
 * algorithms and sizes, and phones report a refusal as any of these
 * exceptions; the security-level check after generation still refuses
 * software keys.
 */
fun <T> preferStrongBox(generate: (inStrongBox: Boolean) -> T): T = try {
    generate(true)
} catch (_: StrongBoxUnavailableException) {
    generate(false)
} catch (_: java.security.ProviderException) {
    generate(false)
} catch (_: GeneralSecurityException) {
    generate(false)
}

/** Signs inside KeyMint. */
class KeyStoreSigner(private val key: PrivateKey, private val public: ByteArray) : DeviceSigner {
    override fun publicKey(): ByteArray = public.copyOf()

    override fun sign(message: ByteArray): ByteArray = try {
        Signature.getInstance("Ed25519").run {
            initSign(key)
            update(message)
            sign()
        }
    } catch (error: GeneralSecurityException) {
        throw MobileException.Key(error.message ?: error.javaClass.simpleName)
    }

    // KeyMint holds no ML-DSA key; hybridSigner adds the sealed half.
    override fun mlDsaPublicKey(): ByteArray? = null

    override fun signMlDsa(message: ByteArray): ByteArray = throw MobileException.Key("the key has no ML-DSA half")
}

/** Agrees inside KeyMint; only the shared secret leaves it. */
class KeyStoreAgreement(private val key: PrivateKey, private val public: ByteArray) : KeyAgreement {
    override fun publicKey(): ByteArray = public.copyOf()

    override fun agree(share: ByteArray): ByteArray = try {
        val peer = KeyFactory.getInstance("XDH").generatePublic(X509EncodedKeySpec(Spki.x25519(share)))
        javax.crypto.KeyAgreement.getInstance("XDH", DeviceKeys.ANDROID_KEY_STORE).run {
            init(key)
            doPhase(peer, true)
            generateSecret()
        }
    } catch (_: UserNotAuthenticatedException) {
        throw MobileException.Key("authentication required")
    } catch (error: GeneralSecurityException) {
        throw MobileException.Key(error.message ?: error.javaClass.simpleName)
    }
}

/**
 * The public half of an X-Wing key alone, which names the recipient a
 * device enrolls with; it decapsulates nothing.
 */
class PublicXWing(private val public: ByteArray) : KeyEncapsulation {
    override fun publicKey(): ByteArray = public.copyOf()

    override fun decapsulate(ciphertext: ByteArray): ByteArray = throw MobileException.Key("the enrollment identity opens nothing")
}

/** The public half of an X25519 key alone; see [PublicXWing]. */
class PublicAgreement(private val public: ByteArray) : KeyAgreement {
    override fun publicKey(): ByteArray = public.copyOf()

    override fun agree(share: ByteArray): ByteArray = throw MobileException.Key("the enrollment identity opens nothing")
}
