// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Seals and unseals small secrets under one key. */
interface Sealer {
    fun seal(plain: ByteArray): ByteArray

    /** The plaintext of `sealed`; fails with [DeployKeyMissingException] when the sealing key is gone. */
    fun unseal(sealed: ByteArray): ByteArray

    /** Deletes the sealing key; nothing sealed under it unseals again. */
    fun destroy()
}

/**
 * The seeds of the stores' deploy keys, each sealed by `sealer` in a file
 * of `dir`, which the caller places in the no-backup directory.
 */
class SealedDeployKeys(private val dir: File, private val sealer: Sealer) : DeployKeys {
    private val random = SecureRandom()

    @Synchronized
    override fun create(store: String): ByteArray {
        dir.mkdirs()
        val seed = ByteArray(SEED_BYTES).also(random::nextBytes)
        atomicWrite(file(store), sealer.seal(seed))
        return seed
    }

    @Synchronized
    override fun seed(store: String): ByteArray {
        val file = file(store)
        if (!file.exists()) throw DeployKeyMissingException()
        return sealer.unseal(file.readBytes())
    }

    @Synchronized
    override fun delete(store: String) {
        file(store).delete()
    }

    /** Deletes every seed and the sealing key. */
    @Synchronized
    fun destroy() {
        dir.listFiles().orEmpty().forEach(File::delete)
        sealer.destroy()
    }

    /** The file of `store`'s seed, named by a hash so any store id is a safe file name. */
    private fun file(store: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(store.toByteArray())
        return File(dir, digest.take(16).joinToString("") { "%02x".format(it) } + ".sealed")
    }

    companion object {
        const val SEED_BYTES = 32
    }
}

/**
 * Seals under one AES-GCM key of Android's key store under `alias`,
 * created on the first seal.
 *
 * The key needs no user authentication and no unlocked phone, so a
 * background job pushes waiting saves while nobody is at the phone. That
 * trade-off is bounded by what a deploy key can do: it writes to its one
 * repository the age-encrypted store file and nothing else, and never
 * decrypts anything; the age identity that reads the stores keeps its own
 * authentication requirement. StrongBox holds the key where the phone has
 * one, otherwise the trusted execution environment does.
 */
class KeyStoreSealer(val alias: String) : Sealer {
    private val store: KeyStore = KeyStore.getInstance(DeviceKeys.ANDROID_KEY_STORE).apply { load(null) }

    @Synchronized
    override fun seal(plain: ByteArray): ByteArray = DeviceKeys.sealGcm(sealingKey(), plain)

    @Synchronized
    override fun unseal(sealed: ByteArray): ByteArray {
        val key = store.getKey(alias, null) as? SecretKey ?: throw DeployKeyMissingException()
        return DeviceKeys.unsealGcm(key, sealed)
    }

    @Synchronized
    override fun destroy() {
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }

    private fun sealingKey(): SecretKey {
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, DeviceKeys.ANDROID_KEY_STORE)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        return preferStrongBox { inStrongBox ->
            generator.init(spec.setIsStrongBoxBacked(inStrongBox).build())
            generator.generateKey()
        }
    }

    companion object {
        /** The alias of the deploy keys' sealing key under `aliasPrefix`; keys under different prefixes never touch each other. */
        fun deployKeys(aliasPrefix: String) = KeyStoreSealer("$aliasPrefix.deploy")
    }
}
