// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceInterface

/**
 * The age identities one authentication opened: the device's `current`
 * identity and, while store keys or files are still encrypted to the
 * classic X25519 recipient it replaced, that `previous` identity.
 */
class Identities(val current: DecryptionIdentity, val previous: DecryptionIdentity? = null) {
    /**
     * The identity store files open and save with: the previous one while
     * it exists, since the files stay encrypted to its recipient until they
     * are moved to the current one.
     */
    val files: DecryptionIdentity
        get() = previous ?: current

    /**
     * Opens the stores of `device` with the identity its keys are wrapped
     * to: the current one, and the previous one when the current one does
     * not open them, as for a device enrolled before the move. A failure of
     * both reports the previous identity's failure, with the current one's
     * suppressed.
     */
    fun unlock(device: DeviceInterface) {
        val failure = try {
            device.unlock(current)
            return
        } catch (error: Exception) {
            if (previous == null) throw error
            error
        }
        try {
            device.unlock(previous)
        } catch (error: Exception) {
            error.addSuppressed(failure)
            throw error
        }
    }
}
