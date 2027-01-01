// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.Activity
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

/** The authentication prompt was closed without an answer: nobody was refused, and nothing went wrong. */
class AuthenticationCancelled(message: String) : SecurityException(message)

/**
 * Asks the person to authenticate for the age identity. The sealed tier
 * binds the prompt to the cipher that unseals the identity; the hardware
 * tier's key accepts agreements for a short window after any strong
 * authentication.
 */
object Unlocker {
    /**
     * Asks the person to authenticate and hands back the age identities,
     * which are to be opened off the main thread. With `move`, classic keys
     * move to post-quantum ones as they open (see [DeviceKeys.identities]):
     * the prompt says so, and the sealed tier asks once more to seal the
     * new key, or to drop a previous identity nothing needs any more. With
     * `move` a store-file key rotation that is due starts too, and the
     * sealed tier asks to seal the new key. The sealed tier asks once more
     * for the store-file key and for a rotation's new key, each sealed
     * under a key of its own; see [DeviceKeys.identities].
     */
    fun identities(activity: Activity, move: Boolean, done: (Result<() -> Identities>) -> Unit) {
        val keys = (activity.application as PasejoApp).keys
        val cipher = try {
            keys.unsealCipher()
        } catch (error: Exception) {
            return done(Result.failure(error))
        }
        val moving = move && keys.classic
        val seal = { sealer: Cipher? ->
            val description = if (keys.postQuantum) R.string.keys_retire_description else R.string.keys_move_seal_description
            waitForAuthentication(activity, sealer, R.string.keys_create_subtitle, description)
        }
        val unsealFiles = { unsealer: Cipher? ->
            waitForAuthentication(activity, unsealer, R.string.unlock_subtitle, R.string.keys_files_unseal_description)
        }
        val rotate = { sealer: Cipher? ->
            waitForAuthentication(activity, sealer, R.string.keys_create_subtitle, R.string.keys_rotate_seal_description)
        }
        authenticate(activity, cipher, description = R.string.keys_move_description.takeIf { moving }) { authenticated ->
            done(authenticated.map { unsealer -> { keys.identities(unsealer, unsealFiles, rotate.takeIf { move }, move = seal.takeIf { move }) } })
        }
    }

    /**
     * Asks the person to authenticate for the device keys being created,
     * whose age identity is sealed under a key that needs an
     * authentication to seal too, and waits for the answer. Runs off the
     * main thread, as key creation does.
     */
    fun authenticateForNewKeys(activity: Activity, cipher: Cipher?): Cipher? =
        waitForAuthentication(activity, cipher, R.string.keys_create_subtitle)

    /**
     * Shows the prompt over `activity` for `cipher` from a thread other than
     * the main one, and waits for the answer.
     */
    fun waitForAuthentication(activity: Activity, cipher: Cipher?, subtitle: Int, description: Int? = null): Cipher? {
        val answered = CountDownLatch(1)
        var outcome: Result<Cipher?> = Result.failure(SecurityException("nobody authenticated"))
        activity.mainExecutor.execute {
            authenticate(activity, cipher, subtitle, description) {
                outcome = it
                answered.countDown()
            }
        }
        if (!answered.await(PROMPT_MINUTES, TimeUnit.MINUTES)) throw SecurityException("nobody authenticated")
        return outcome.getOrThrow()
    }

    /**
     * Shows the system's authentication prompt, bound to `cipher` when there
     * is one, and hands back the cipher the authentication unlocked. A prompt
     * the person or the system closed fails with [AuthenticationCancelled].
     * The signal returned closes it.
     */
    fun authenticate(
        activity: Activity,
        cipher: Cipher?,
        subtitle: Int = R.string.unlock_subtitle,
        description: Int? = null,
        done: (Result<Cipher?>) -> Unit,
    ): CancellationSignal {
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle(activity.getString(R.string.unlock_title))
            .setSubtitle(activity.getString(subtitle))
            .apply { if (description != null) setDescription(activity.getString(description)) }
            .setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG or Authenticators.DEVICE_CREDENTIAL)
            .build()
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                done(Result.success(result.cryptoObject?.cipher))
            }

            override fun onAuthenticationError(code: Int, message: CharSequence) {
                val cancelled = code == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED || code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                done(Result.failure(if (cancelled) AuthenticationCancelled(message.toString()) else SecurityException(message.toString())))
            }
        }
        val cancel = CancellationSignal()
        if (cipher != null) {
            prompt.authenticate(BiometricPrompt.CryptoObject(cipher), cancel, activity.mainExecutor, callback)
        } else {
            prompt.authenticate(cancel, activity.mainExecutor, callback)
        }
        return cancel
    }

    /** How long key creation waits for the person to answer its prompt. */
    private const val PROMPT_MINUTES = 5L
}
