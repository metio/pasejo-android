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

/**
 * The seeds of the stores' deploy keys, each sealed under one AES-GCM key
 * of Android's key store in a file of `dir`, which the caller places in
 * the no-backup directory.
 *
 * The sealing key needs no user authentication and no unlocked phone, so
 * a background job pushes waiting saves while nobody is at the phone.
 * That trade-off is bounded by what a deploy key can do: it writes to its
 * one repository the age-encrypted store file and nothing else, and never
 * decrypts anything; the age identity that reads the stores keeps its own
 * authentication requirement. StrongBox holds the sealing key where the
 * phone has one, otherwise the trusted execution environment does.
 */
class KeyStoreDeployKeys(
    private val dir: File,
    /** Prefix of the key store alias; keys under different prefixes never touch each other. */
    aliasPrefix: String,
) : DeployKeys {
    private val store: KeyStore = KeyStore.getInstance(DeviceKeys.ANDROID_KEY_STORE).apply { load(null) }
    val sealAlias = "$aliasPrefix.deploy"
    private val random = SecureRandom()

    @Synchronized
    override fun create(store: String): ByteArray {
        dir.mkdirs()
        val seed = ByteArray(SEED_BYTES).also(random::nextBytes)
        val sealed = DeviceKeys.sealGcm(sealingKey(), seed)
        val target = file(store)
        val temporary = File(dir, "${target.name}.tmp")
        temporary.writeBytes(sealed)
        check(temporary.renameTo(target)) { "cannot keep the deploy key" }
        return seed
    }

    @Synchronized
    override fun seed(store: String): ByteArray {
        val key = this.store.getKey(sealAlias, null) as? SecretKey ?: throw IllegalStateException("no deploy keys")
        return DeviceKeys.unsealGcm(key, file(store).readBytes())
    }

    @Synchronized
    override fun delete(store: String) {
        file(store).delete()
    }

    /** Deletes every seed and the sealing key. */
    @Synchronized
    fun destroy() {
        dir.listFiles().orEmpty().forEach(File::delete)
        if (store.containsAlias(sealAlias)) store.deleteEntry(sealAlias)
    }

    /** The file of `store`'s seed, named by a hash so any store id is a safe file name. */
    private fun file(store: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(store.toByteArray())
        return File(dir, digest.take(16).joinToString("") { "%02x".format(it) } + ".sealed")
    }

    private fun sealingKey(): SecretKey {
        (store.getKey(sealAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, DeviceKeys.ANDROID_KEY_STORE)
        val spec = KeyGenParameterSpec.Builder(sealAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        return preferStrongBox { inStrongBox ->
            generator.init(spec.setIsStrongBoxBacked(inStrongBox).build())
            generator.generateKey()
        }
    }

    companion object {
        const val SEED_BYTES = 32
    }
}
