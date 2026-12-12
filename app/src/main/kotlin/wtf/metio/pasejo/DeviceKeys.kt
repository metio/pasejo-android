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
import wtf.metio.pasejo.core.EcdsaSigner
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.KeyEncapsulation
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.generateEcdsaScalar
import wtf.metio.pasejo.core.generateMlkemSeed
import wtf.metio.pasejo.core.generateSecret
import wtf.metio.pasejo.core.pqRecipient
import wtf.metio.pasejo.core.recipient
import wtf.metio.pasejo.core.softwareAgreement
import wtf.metio.pasejo.core.softwareEcdsaSigner
import wtf.metio.pasejo.core.softwareXwing
import wtf.metio.pasejo.core.splitXwing

/** Where the device keys live. */
enum class Tier {
    /**
     * The ECDSA P-384 half of the signing key and the X25519 half of the age
     * identity are generated and used inside KeyMint's trusted execution
     * environment; the post-quantum halves, which KeyMint cannot hold, are
     * sealed under KeyMint keys. StrongBox holds no P-384 or Curve25519
     * key, so on phones with StrongBox these two keys live in the trusted
     * execution environment as well, and only the sealing keys use
     * StrongBox.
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
 * signing key is an RFC 10073 `id-MLDSA87-ECDSA-P384-SHA512` composite: an
 * ECDSA P-384 key and the seed of an ML-DSA-87 key, which the core joins.
 * The age identity is post-quantum, an X-Wing key (ML-KEM-768 plus X25519).
 * A signing key made before composite signatures, Ed25519 with or without
 * an ML-DSA-65 half, signs nothing any more: [legacySigning] reports it and
 * [replaceSigningKey] replaces it, keeping the age identity. Classic X25519
 * identities gain an X-Wing identity at the next unlock that allows it (see
 * [identities]) or at a new set-up (see [moveToPostQuantum]). The X25519
 * identity stays as the previous one while store keys or files are still
 * encrypted to its recipient.
 * Every key must report a trusted execution environment or StrongBox; keys
 * are excluded from backup, so a new phone is a new device.
 */
class DeviceKeys(
    private val dir: File,
    /** Prefix of every key store alias; keys under different prefixes never touch each other. */
    private val aliasPrefix: String,
    private val requireAuthentication: Boolean = true,
    private val requireHardware: Boolean = true,
) {
    /** Which store-file key is in use and the rotation in progress; see [FileKeyRotation]. */
    val fileKeys = FileKeyState(dir)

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

    /** The algorithm of the signing key, [COMPOSITE]; absent for keys made before composite signatures. */
    private val signingAlgorithmFile = File(dir, "signing.algorithm")

    /** The raw X25519 public key of the previous, classic identity, while it is kept. */
    private val previousPublicFile = File(dir, "previous.pub")

    /**
     * The age recipient of the last device created with the signing key, or
     * the recipient at the time a new signing key was made.
     */
    private val enrolledFile = File(dir, "enrolled")

    /** Present while the signing key has to be replaced before the next device is created. */
    private val replaceSigningFile = File(dir, "signing.replace")

    /**
     * Present while the sealed tier's previous identity, which nothing
     * needs any more, waits to be dropped at the next unlock that may ask
     * for an authentication; see [retirePrevious].
     */
    private val retireFile = File(dir, "previous.retire")
    private val allFiles = listOf(
        tierFile, agreementPublicFile, sealedSigningFile, sealedAgreementFile,
        sealedMlDsaFile, xwingPublicFile, sealedIdentityFile, previousPublicFile,
        enrolledFile, replaceSigningFile, retireFile, signingAlgorithmFile,
    )

    val tier: Tier?
        get() = tierFile.takeIf(File::exists)?.readText()?.let { runCatching { Tier.valueOf(it) }.getOrNull() }

    /** Whether the age identity is post-quantum; keys created before it are classic X25519. */
    val postQuantum: Boolean
        get() = xwingPublicFile.exists()

    /** Whether the keys exist and their age identity is still classic X25519 alone. */
    val classic: Boolean
        get() = tier != null && !postQuantum

    /**
     * The recipient of the previous, classic identity, which the X-Wing
     * identity replaced and which stays while store keys or files are
     * still encrypted to it; `null` when there is none.
     */
    fun previousRecipient(): String? = previousPublicFile.takeIf(File::exists)?.let { recipient(it.readBytes()) }

    /**
     * Drops the previous identity once nothing is encrypted to its
     * recipient any more. The hardware tier only stops using its X25519
     * key on its own, since that key stays as the X-Wing identity's
     * classic half. The sealed tier keeps the X25519 secret sealed with
     * the X-Wing seed, and sealing the seed alone needs an authentication,
     * so it marks the identity for the next unlock that moves keys.
     */
    fun retirePrevious() {
        if (!previousPublicFile.exists()) return
        when (tier) {
            Tier.HARDWARE -> previousPublicFile.delete()
            Tier.SEALED -> retireFile.writeText("")
            null -> Unit
        }
    }

    /** Whether the sealed tier's previous identity waits to be dropped; see [retirePrevious]. */
    val retireDue: Boolean
        get() = retireFile.exists() && previousPublicFile.exists()


    /** Whether the signing key is the composite one; see [legacySigning]. */
    val compositeSigning: Boolean
        get() = signingAlgorithmFile.takeIf(File::exists)?.readText() == COMPOSITE

    /**
     * Whether the keys exist and their signing key was made before
     * composite signatures. The core restores no device that names such a
     * key and signs with none, so it has to be replaced; see
     * [replaceSigningKey].
     */
    val legacySigning: Boolean
        get() = tier != null && !compositeSigning

    /**
     * Whether the signing key must be replaced before the next device is
     * created: it predates composite signatures, a replacement did not
     * finish, or the age recipient changed since the last device was
     * created. The server refuses to enroll a signing key that an active
     * device holds, and that device would keep its old recipient.
     */
    val signingReplacementDue: Boolean
        get() {
            if (replaceSigningFile.exists() || legacySigning) return true
            val enrolled = enrolledFile.takeIf(File::exists)?.readText() ?: previousRecipient()
            return enrolled != null && enrolled != recipient()
        }

    /** Records the recipient of the device just created with these keys. */
    fun enrolled() {
        enrolledFile.writeText(recipient())
    }

    /**
     * Replaces the signing key, both halves, with a new composite key; the
     * age identity stays. A device created afterwards is a new device to
     * the server. A mark stays until the new key exists, so a failure here
     * is retried before the next device. Signing needs no authentication,
     * so neither does this.
     */
    fun replaceSigningKey() {
        replaceSigningFile.writeText("")
        signingAlgorithmFile.delete()
        when (requireNotNull(tier) { "no device keys" }) {
            Tier.HARDWARE -> {
                if (store.containsAlias(signingAlias)) store.deleteEntry(signingAlias)
                generateSigningKey()
            }
            Tier.SEALED -> {
                if (store.containsAlias(sealSigningAlias)) store.deleteEntry(sealSigningAlias)
                sealedSigningFile.delete()
                createSealedSigning()
            }
        }
        if (store.containsAlias(sealMlDsaAlias)) store.deleteEntry(sealMlDsaAlias)
        sealedMlDsaFile.delete()
        createMlDsa()
        val tier = requireNotNull(tier)
        if (requireHardware) requireSecureHardware(listOf(if (tier == Tier.HARDWARE) signingAlias else sealSigningAlias, sealMlDsaAlias))
        signingAlgorithmFile.writeText(COMPOSITE)
        // No device holds the new key yet, so the next one needs no replacement.
        enrolled()
        replaceSigningFile.delete()
    }

    /**
     * Creates the composite signing key and the post-quantum age identity in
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
            signingAlgorithmFile.writeText(COMPOSITE)
            tierFile.writeText(tier.name)
        } catch (error: Exception) {
            destroy()
            throw error
        }
    }

    /** Deletes every key and sealed blob, the store-file keys included. */
    fun destroy() {
        for (alias in allAliases + fileKeyAliases()) {
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
        allFiles.forEach(File::delete)
        dir.listFiles { file -> file.name.startsWith(FILE_KEY_PREFIX) || file.name.startsWith("filekey.") }.orEmpty().forEach(File::delete)
        fileKeys.clear()
    }

    /**
     * The composite signing key, usable without authentication. The core
     * checks every signature of the P-384 half against its public key.
     * A key made before composite signatures has to be replaced first.
     */
    fun signer(): DeviceSigner {
        check(compositeSigning) { "the signing key predates composite signatures" }
        val ecdsa = ecdsaSigner()
        return wiping(unsealGcm(secretKey(sealMlDsaAlias), sealedMlDsaFile.readBytes())) { DeviceSigner(ecdsa, it) }
    }

    private fun ecdsaSigner(): EcdsaSigner = when (tier) {
        Tier.HARDWARE -> KeyStoreEcdsaSigner(privateKey(signingAlias), Spki.p384Point(store.getCertificate(signingAlias).publicKey.encoded))
        Tier.SEALED -> wiping(unsealGcm(secretKey(sealSigningAlias), sealedSigningFile.readBytes()), ::softwareEcdsaSigner)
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

    /** The current age identity after the person authenticated; see [identities]. */
    fun identity(cipher: Cipher?): DecryptionIdentity = identities(cipher).current

    /**
     * The age identities, after the person authenticated (with `cipher` in
     * the sealed tier). The hardware tier's ML-KEM seed opens only within
     * the authentication window, so this runs right after the prompt.
     *
     * Classic keys move to an X-Wing identity here when `move` is given,
     * keeping the X25519 identity as the previous one. The hardware tier
     * needs no further authentication, since the window is open; the
     * sealed tier asks once more through `move`, as key creation does,
     * since its new key needs an authentication to seal, and drops the
     * RSA key the X25519 secret was sealed under. A move that fails, as
     * when the person cancels, leaves the keys classic for the next try
     * and the unlock goes on with the classic identity. With `move`, a
     * previous identity marked by [retirePrevious] is dropped the same
     * way, with one more authentication to seal the X-Wing seed alone; a
     * failure keeps it for the next try. The identities carry `move`, so
     * the unlock moves the stores too.
     *
     * The store-file key opens beside the device's identity once a
     * rotation separated the two, and so does the new key of a rotation
     * in progress. The hardware tier opens both within the same window;
     * the sealed tier seals each under a key bound to one use, so `unseal`
     * asks the person once more for each. With `rotate`, a rotation that
     * is due or that the person asked for starts here, while the hardware
     * tier's window is open: the new key is made, the sealed tier asking
     * through `rotate` to seal it, and recorded; a failure, as when the
     * person cancels, leaves the rotation for the next unlock and the
     * unlock goes on. See [FileKeyRotation] for the rest.
     */
    fun identities(
        cipher: Cipher?,
        unseal: (Cipher?) -> Cipher? = { it },
        rotate: ((Cipher?) -> Cipher?)? = null,
        move: ((Cipher?) -> Cipher?)? = null,
    ): Identities = withFileKeys(deviceIdentities(cipher, move), unseal, rotate)

    private fun deviceIdentities(cipher: Cipher?, move: ((Cipher?) -> Cipher?)?): Identities = when (tier) {
        Tier.HARDWARE -> {
            val agreement = KeyStoreAgreement(privateKey(agreementAlias), keyStorePublicKey(agreementAlias))
            if (!postQuantum && move != null) moving { addMlkemSeed(keepPrevious = true) }
            if (postQuantum) {
                val seed = authenticated { unsealGcm(secretKey(sealIdentityAlias), sealedIdentityFile.readBytes()) }
                try {
                    Identities(
                        DecryptionIdentity.postQuantum(splitXwing(agreement, seed)),
                        DecryptionIdentity.classic(agreement).takeIf { previousPublicFile.exists() },
                        move = move != null,
                    )
                } finally {
                    seed.fill(0)
                }
            } else {
                Identities(DecryptionIdentity.classic(agreement))
            }
        }
        Tier.SEALED -> {
            val unsealer = requireNotNull(cipher) { "the sealed tier needs the authenticated cipher" }
            if (postQuantum) {
                val sealed = sealedIdentityFile.readBytes()
                val plain = unsealer.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
                try {
                    val retired = move != null && retireDue && plain.size > SEED_BYTES &&
                        moving { sealSeedAlone(plain.copyOfRange(0, SEED_BYTES), move) } != null
                    Identities(
                        DecryptionIdentity.postQuantum(wiping(plain.copyOfRange(0, SEED_BYTES), ::softwareXwing)),
                        if (plain.size > SEED_BYTES && !retired) DecryptionIdentity.classic(wiping(plain.copyOfRange(SEED_BYTES, plain.size), ::softwareAgreement)) else null,
                        move = move != null,
                    )
                } finally {
                    plain.fill(0)
                }
            } else {
                val secret = unsealer.doFinal(sealedAgreementFile.readBytes())
                try {
                    move?.let { authenticate -> moving { moveSealed(secret, authenticate) } }
                        ?: Identities(DecryptionIdentity.classic(wiping(secret.copyOf(), ::softwareAgreement)), move = move != null)
                } finally {
                    secret.fill(0)
                }
            }
        }
        null -> throw IllegalStateException("no device keys")
    }

    /**
     * The age recipient store files are encrypted to for this phone: the
     * store-file key's, or the device identity's until a rotation
     * separated the two.
     */
    fun fileRecipient(): String = fileKeys.generation.let { if (it == 0) recipient() else pqRecipient(filePublicFile(it).readBytes()) }

    /** When the keys were made, which starts the interval to the first rotation; `null` without keys. */
    private fun created(): Long? = tierFile.lastModified().takeIf { it > 0 }

    private fun fileAgreementAlias(generation: Int) = "$aliasPrefix.$FILE_KEY_ALIAS.$generation.agreement"
    private fun fileSealAlias(generation: Int) = "$aliasPrefix.$FILE_KEY_ALIAS.$generation.seal"
    private fun filePublicFile(generation: Int) = File(dir, "$FILE_KEY_PREFIX$generation.pub")
    private fun fileSealedFile(generation: Int) = File(dir, "$FILE_KEY_PREFIX$generation.sealed")

    /** The aliases of every store-file key in the key store. */
    private fun fileKeyAliases(): List<String> =
        store.aliases().toList().filter { it.startsWith("$aliasPrefix.$FILE_KEY_ALIAS.") }

    /**
     * Adds the store-file key and a rotation's new key to the device's
     * `identities`, and starts a rotation that is due when `rotate` is
     * given; see [identities].
     */
    private fun withFileKeys(identities: Identities, unseal: (Cipher?) -> Cipher?, rotate: ((Cipher?) -> Cipher?)?): Identities {
        val generation = fileKeys.generation
        val files = if (generation > 0) openFileKey(generation, unseal) else null
        val rotation = fileKeys.rotation
        val rotating = when {
            rotation == null -> rotate?.takeIf { postQuantum && fileKeys.due(created()) }?.let { seal ->
                startRotation(generation, files ?: identities.current, seal)
            }
            // A rotation that retires its old key made the new one the store-file key already.
            rotation.generation == generation -> files
            else -> openFileKey(rotation.generation, unseal)
        }
        return Identities(identities.current, identities.previous, identities.move, files, rotating)
    }

    /** Opens the store-file key of `generation`, asking through `unseal` in the sealed tier. */
    private fun openFileKey(generation: Int, unseal: (Cipher?) -> Cipher?): DecryptionIdentity = when (tier) {
        Tier.HARDWARE -> {
            val alias = fileAgreementAlias(generation)
            val agreement = KeyStoreAgreement(privateKey(alias), keyStorePublicKey(alias))
            val seed = authenticated { unsealGcm(secretKey(fileSealAlias(generation)), fileSealedFile(generation).readBytes()) }
            wiping(seed) { DecryptionIdentity.postQuantum(splitXwing(agreement, it.copyOf())) }
        }
        Tier.SEALED -> {
            val sealed = fileSealedFile(generation).readBytes()
            val unlocked = requireNotNull(unseal(gcmDecryptCipher(secretKey(fileSealAlias(generation)), sealed))) { "no authenticated cipher" }
            wiping(unlocked.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)) { DecryptionIdentity.postQuantum(softwareXwing(it.copyOf())) }
        }
        null -> throw IllegalStateException("no device keys")
    }

    /**
     * Makes the next store-file key and records the rotation to it from
     * `old`, the identity of generation `generation`. A key that could not
     * be made is deleted again and nothing is recorded.
     */
    private fun startRotation(generation: Int, old: DecryptionIdentity, seal: (Cipher?) -> Cipher?): DecryptionIdentity? {
        val next = generation + 1
        return try {
            retireFileKey(next)
            val identity = createFileKey(next, seal)
            fileKeys.started(Rotation(RotationPhase.ADDING, next, identity.recipient(), generation, old.recipient()))
            identity
        } catch (error: Exception) {
            runCatching { retireFileKey(next) }
            android.util.Log.w("pasejo", "the store-file key could not be rotated", error)
            null
        }
    }

    /**
     * Creates the store-file key of `generation`, an X-Wing key like the
     * device's identity: in the hardware tier an X25519 key in KeyMint and
     * an ML-KEM seed sealed under an AES key that opens for the same
     * window, within the window of the unlock's authentication; in the
     * sealed tier a seed sealed under an AES key of its own that needs an
     * authentication for every use, sealing included, which `seal` asks
     * for. The public key is written last.
     */
    private fun createFileKey(generation: Int, seal: (Cipher?) -> Cipher?): DecryptionIdentity {
        val agreementAlias = fileAgreementAlias(generation)
        val sealAlias = fileSealAlias(generation)
        val sealing = { seconds: Int ->
            generateSecretKey(
                KeyGenParameterSpec.Builder(sealAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .authenticated(seconds),
            )
        }
        return when (requireNotNull(tier) { "no device keys" }) {
            Tier.HARDWARE -> {
                generatePair(
                    "XDH",
                    KeyGenParameterSpec.Builder(agreementAlias, KeyProperties.PURPOSE_AGREE_KEY)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("x25519"))
                        .authenticated(AUTHENTICATION_WINDOW_SECONDS),
                )
                val key = sealing(AUTHENTICATION_WINDOW_SECONDS)
                wiping(generateMlkemSeed()) { seed ->
                    val xwing = splitXwing(KeyStoreAgreement(privateKey(agreementAlias), keyStorePublicKey(agreementAlias)), seed.copyOf())
                    fileSealedFile(generation).writeBytes(authenticated { sealGcm(key, seed) })
                    if (requireHardware) requireSecureHardware(listOf(agreementAlias, sealAlias))
                    filePublicFile(generation).writeBytes(xwing.publicKey())
                    DecryptionIdentity.postQuantum(xwing)
                }
            }
            Tier.SEALED -> {
                val key = sealing(0)
                wiping(generateSecret()) { seed ->
                    val xwing = softwareXwing(seed.copyOf())
                    val sealer = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
                    val unlocked = requireNotNull(seal(sealer)) { "no authenticated cipher" }
                    fileSealedFile(generation).writeBytes(unlocked.iv + unlocked.doFinal(seed))
                    if (requireHardware) requireSecureHardware(listOf(sealAlias))
                    filePublicFile(generation).writeBytes(xwing.publicKey())
                    DecryptionIdentity.postQuantum(xwing)
                }
            }
        }
    }

    /**
     * Deletes the store-file key of `generation`, once no store file is
     * encrypted to it. Generation 0 is the device's own identity, which
     * stays.
     */
    fun retireFileKey(generation: Int) {
        if (generation == 0) return
        for (alias in listOf(fileAgreementAlias(generation), fileSealAlias(generation))) {
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
        filePublicFile(generation).delete()
        fileSealedFile(generation).delete()
    }

    /**
     * Moves classic keys to an X-Wing identity outside an unlock, as before a
     * new device is created, asking the person through `authenticate`: once
     * in the hardware tier, and in the sealed tier once for the new key and,
     * when `keepPrevious`, once before it for the X25519 secret, which then
     * stays as the previous identity. Without `keepPrevious` the X25519
     * identity is dropped in the sealed tier; the hardware tier keeps its
     * X25519 key either way, as the X-Wing identity's classic half.
     */
    fun moveToPostQuantum(keepPrevious: Boolean, authenticate: (Cipher?) -> Cipher?) {
        if (!classic) return
        when (tier) {
            Tier.HARDWARE -> {
                if (requireAuthentication) authenticate(null)
                undoingMove { addMlkemSeed(keepPrevious) }
            }
            Tier.SEALED -> {
                val previous = if (keepPrevious) {
                    val cipher = requireNotNull(unsealCipher())
                    val unlocked = if (requireAuthentication) requireNotNull(authenticate(cipher)) { "no authenticated cipher" } else cipher
                    unlocked.doFinal(sealedAgreementFile.readBytes())
                } else {
                    null
                }
                try {
                    undoingMove {
                        sealXwing(previous, authenticate)
                        dropRsaSealing()
                    }
                } finally {
                    previous?.fill(0)
                }
            }
            null -> Unit
        }
    }

    /** Moves the sealed tier's classic keys during an unlock; see [identities]. */
    private fun moveSealed(secret: ByteArray, authenticate: (Cipher?) -> Cipher?): Identities = undoingMove {
        sealXwing(secret, authenticate).also { dropRsaSealing() }
    }

    /**
     * Creates the sealed tier's X-Wing identity: a new seed, sealed together
     * with the `previous` X25519 secret when there is one, under an AES key
     * that needs an authentication bound to each use, sealing included. The
     * X-Wing public key is written last, since its presence is what makes
     * the keys post-quantum.
     */
    private fun sealXwing(previous: ByteArray?, authenticate: (Cipher?) -> Cipher?): Identities {
        val sealing = generateIdentitySealingKey(0)
        val seed = generateSecret()
        val plain = if (previous == null) seed.copyOf() else seed + previous
        try {
            val xwing = softwareXwing(seed.copyOf())
            val sealer = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, sealing) }
            val unlocked = if (requireAuthentication) requireNotNull(authenticate(sealer)) { "no authenticated cipher" } else sealer
            sealedIdentityFile.writeBytes(unlocked.iv + unlocked.doFinal(plain))
            if (previous != null) previousPublicFile.writeBytes(agreementPublicFile.readBytes())
            if (requireHardware) requireSecureHardware(listOf(sealIdentityAlias))
            xwingPublicFile.writeBytes(xwing.publicKey())
            return Identities(
                DecryptionIdentity.postQuantum(xwing),
                previous?.let { DecryptionIdentity.classic(wiping(it.copyOf(), ::softwareAgreement)) },
            )
        } finally {
            seed.fill(0)
            plain.fill(0)
        }
    }

    /**
     * Seals the sealed tier's X-Wing `seed` alone under the key that sealed
     * it with the previous X25519 secret, which needs an authentication
     * for this use, and then forgets the previous identity. The new sealed
     * file replaces the old one in a single rename, so a failure at any
     * point leaves one of the two whole.
     */
    private fun sealSeedAlone(seed: ByteArray, authenticate: (Cipher?) -> Cipher?) = wiping(seed) {
        val sealer = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, secretKey(sealIdentityAlias)) }
        val unlocked = if (requireAuthentication) requireNotNull(authenticate(sealer)) { "no authenticated cipher" } else sealer
        val written = File(dir, "${sealedIdentityFile.name}.new")
        written.writeBytes(unlocked.iv + unlocked.doFinal(it))
        if (!written.renameTo(sealedIdentityFile)) {
            written.delete()
            throw java.io.IOException("the sealed identity could not be replaced")
        }
        previousPublicFile.delete()
        retireFile.delete()
    }

    /**
     * Deletes the RSA key the sealed tier's X25519 secret was sealed under,
     * and the secret sealed under it, once the secret is sealed with the
     * X-Wing seed or no longer needed.
     */
    private fun dropRsaSealing() {
        if (store.containsAlias(sealAgreementAlias)) store.deleteEntry(sealAgreementAlias)
        sealedAgreementFile.delete()
        agreementPublicFile.delete()
    }

    /**
     * Runs a move of classic keys and, when it fails, removes what it left,
     * so the keys stay classic and the move can run again.
     */
    private fun <T> undoingMove(work: () -> T): T = try {
        work()
    } catch (error: Exception) {
        if (!postQuantum) {
            if (store.containsAlias(sealIdentityAlias)) store.deleteEntry(sealIdentityAlias)
            sealedIdentityFile.delete()
            previousPublicFile.delete()
        }
        throw error
    }

    /** Runs a move during an unlock, where a failure leaves the keys classic and the unlock goes on. */
    private fun <T : Any> moving(work: () -> T): T? = try {
        undoingMove(work)
    } catch (error: Exception) {
        android.util.Log.w("pasejo", "the keys could not move to post-quantum", error)
        null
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

    /**
     * The P-384 half of the signing key, in KeyMint's trusted execution
     * environment: StrongBox holds P-256 keys only, so the key is never
     * offered to it. KeyMint hashes the composite message with SHA-384.
     */
    private fun generateSigningKey() = generateAttested(
        "EC",
        KeyGenParameterSpec.Builder(signingAlias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp384r1"))
            .setDigests(KeyProperties.DIGEST_SHA384)
            .setIsStrongBoxBacked(false)
            .unlockedDeviceRequired(),
    )

    private fun createHardware(authenticate: (Cipher?) -> Cipher?) {
        generateSigningKey()
        generateAgreementKey()
        if (requireAuthentication) authenticate(null)
        addMlkemSeed(keepPrevious = false)
    }

    /**
     * Gives the hardware tier's X25519 key in KeyMint its ML-KEM half, which
     * makes the two an X-Wing identity, within the authentication window.
     * The ML-KEM seed is sealed under an AES key that opens for the same
     * window as the X25519 key. The X25519 key alone stays usable as the
     * previous identity when `keepPrevious`. The X-Wing public key is
     * written last, since its presence is what makes the keys post-quantum.
     */
    private fun addMlkemSeed(keepPrevious: Boolean) {
        val sealing = generateIdentitySealingKey(AUTHENTICATION_WINDOW_SECONDS)
        val seed = generateMlkemSeed()
        try {
            val public = keyStorePublicKey(agreementAlias)
            val xwing = splitXwing(KeyStoreAgreement(privateKey(agreementAlias), public), seed.copyOf()).publicKey()
            sealedIdentityFile.writeBytes(authenticated { sealGcm(sealing, seed) })
            if (keepPrevious) previousPublicFile.writeBytes(public)
            if (requireHardware) requireSecureHardware(listOf(sealIdentityAlias))
            xwingPublicFile.writeBytes(xwing)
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
        createSealedSigning()
        sealXwing(null, authenticate)
    }

    /** The sealed tier's P-384 scalar, sealed under an AES key that, like the hardware tier's key, signs without an authentication. */
    private fun createSealedSigning() = sealSigningSecret(generateEcdsaScalar())

    private fun sealSigningSecret(secret: ByteArray) {
        val sealing = generateSecretKey(
            KeyGenParameterSpec.Builder(sealSigningAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .unlockedDeviceRequired(),
        )
        try {
            sealedSigningFile.writeBytes(sealGcm(sealing, secret))
        } finally {
            secret.fill(0)
        }
    }

    private fun generateAgreementKey() = generateAttested(
        "XDH",
        KeyGenParameterSpec.Builder(agreementAlias, KeyProperties.PURPOSE_AGREE_KEY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("x25519"))
            .authenticated(AUTHENTICATION_WINDOW_SECONDS),
    )

    /**
     * Creates keys as releases before the X-Wing identity did: an Ed25519
     * signing key (in KeyMint, or a sealed 32-byte seed) without an ML-DSA
     * half and a classic X25519 identity, whose secret the sealed tier seals
     * under an RSA-3072 key that needs an authentication per use. Only tests
     * create such keys, to exercise the move of the identity and the
     * replacement of the signing key; nothing signs with them.
     */
    fun createClassic(tier: Tier) {
        destroy()
        dir.mkdirs()
        when (tier) {
            Tier.HARDWARE -> {
                generatePair(
                    "EC",
                    KeyGenParameterSpec.Builder(signingAlias, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("ed25519"))
                        .setDigests(KeyProperties.DIGEST_NONE),
                )
                generateAgreementKey()
            }
            Tier.SEALED -> {
                sealSigningSecret(generateSecret())
                preferStrongBox { inStrongBox ->
                    generatePair(
                        "RSA",
                        KeyGenParameterSpec.Builder(sealAgreementAlias, KeyProperties.PURPOSE_DECRYPT)
                            .setKeySize(3072)
                            .setDigests(KeyProperties.DIGEST_SHA256)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                            .authenticated(0)
                            .setIsStrongBoxBacked(inStrongBox),
                    )
                }
                val secret = generateSecret()
                try {
                    agreementPublicFile.writeBytes(softwareAgreement(secret.copyOf()).publicKey())
                    val public = KeyFactory.getInstance("RSA")
                        .generatePublic(X509EncodedKeySpec(store.getCertificate(sealAgreementAlias).publicKey.encoded))
                    val sealer = Cipher.getInstance(RSA_OAEP).apply { init(Cipher.ENCRYPT_MODE, public, OAEP) }
                    sealedAgreementFile.writeBytes(sealer.doFinal(secret))
                } finally {
                    secret.fill(0)
                }
            }
        }
        tierFile.writeText(tier.name)
    }

    /**
     * The ML-DSA-87 seed of the signing key, sealed under an AES key of its
     * own that, like the P-384 key, signs without an authentication.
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

        /** The composite signature of the signing key, as the core names it. */
        const val COMPOSITE = "mldsa87-p384"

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

        /** The length of the sealed tier's X-Wing seed and of an X25519 secret. */
        private const val SEED_BYTES = 32

        /** The alias segment of the store-file keys. */
        private const val FILE_KEY_ALIAS = "files"

        /** The prefix of the store-file keys' files. */
        private const val FILE_KEY_PREFIX = "files-"

        /** Hands `secret` to `use`, which copies it, and wipes it afterwards. */
        private fun <T> wiping(secret: ByteArray, use: (ByteArray) -> T): T = try {
            use(secret)
        } finally {
            secret.fill(0)
        }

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

/**
 * Signs the composite's P-384 half inside KeyMint: `SHA384withECDSA` over
 * the message the core passes, returned DER-encoded. `point` is the key's
 * 97-byte uncompressed point.
 */
class KeyStoreEcdsaSigner(private val key: PrivateKey, private val point: ByteArray) : EcdsaSigner {
    override fun publicKey(): ByteArray = point.copyOf()

    override fun sign(message: ByteArray): ByteArray = try {
        Signature.getInstance("SHA384withECDSA").run {
            initSign(key)
            update(message)
            sign()
        }
    } catch (_: UserNotAuthenticatedException) {
        throw MobileException.Key("authentication required")
    } catch (error: GeneralSecurityException) {
        throw MobileException.Key(error.message ?: error.javaClass.simpleName)
    }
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
