// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import org.json.JSONObject
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceInterface

/**
 * The age identities one authentication opened: the device's `current`
 * identity and, while store keys or files are still encrypted to the
 * classic X25519 recipient it replaced, that `previous` identity. With
 * `move`, the authentication came from the app's own screen, whose unlock
 * moves the server device and the store files to the current identity;
 * autofill only reads with both.
 */
class Identities(val current: DecryptionIdentity, val previous: DecryptionIdentity? = null, val move: Boolean = false) {
    /**
     * The identity that opens what is encrypted to `recipient`: the
     * previous one for its recipient, the current one for anything else.
     */
    fun forRecipient(recipient: String?): DecryptionIdentity =
        previous?.takeIf { recipient != null && recipient == it.recipient() } ?: current

    /**
     * Runs `work` with the current identity and, when that fails and there
     * is a previous one, with the previous one, for something encrypted to
     * either. A failure of both reports the previous identity's failure,
     * with the current one's suppressed.
     */
    fun <T> attempt(work: (DecryptionIdentity) -> T): T {
        val failure = try {
            return work(current)
        } catch (error: Exception) {
            if (previous == null) throw error
            error
        }
        try {
            return work(previous)
        } catch (error: Exception) {
            error.addSuppressed(failure)
            throw error
        }
    }

    /**
     * Makes the current identity's recipient that of `device` while the
     * device still has the previous one, so its organization wraps store
     * keys to the current one from then on. Returns whether it changed.
     */
    fun moveDevice(device: DeviceInterface): Boolean {
        val previous = previous ?: return false
        if (device.recipient() != previous.recipient()) return false
        device.changeKeys(current)
        return true
    }

    /**
     * Opens the stores of `device`. A device whose recipient is the current
     * one opens stores whose keys are still wrapped to the previous one
     * with that, until an admin's client gives them new keys; a device that
     * still has the previous recipient opens with whichever identity works,
     * its offline copy included.
     */
    fun unlock(device: DeviceInterface) {
        when {
            previous == null -> device.unlock(current)
            device.recipient() == current.recipient() -> device.unlockMoving(current, previous)
            else -> attempt { device.unlock(it) }
        }
    }
}

/** The age recipient the device's organization wraps its store keys to, as the device's state names it. */
fun DeviceInterface.recipient(): String? = JSONObject(state()).optString("recipient").ifEmpty { null }
