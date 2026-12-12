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
 * moves the server device and the store files to the current identity
 * and runs the store-file key rotation; autofill only reads with both.
 * The store files have a key of their own, `files`, once a rotation
 * separated it from the device's identity, and `rotating` is the key a
 * rotation in progress moves them to.
 */
class Identities(
    val current: DecryptionIdentity,
    val previous: DecryptionIdentity? = null,
    val move: Boolean = false,
    val files: DecryptionIdentity? = null,
    val rotating: DecryptionIdentity? = null,
) {
    /** The identity new store files are encrypted to: the store-file key, or the device's identity before a rotation separated them. */
    val fileIdentity: DecryptionIdentity
        get() = files ?: current

    /** Every identity, in the order [attempt] tries them. */
    private val all: List<DecryptionIdentity>
        get() = listOfNotNull(fileIdentity, rotating, current, previous).distinct()

    /**
     * The identity that opens what is encrypted to `recipient`: the one
     * whose recipient it is, the store-file identity for anything else.
     */
    fun forRecipient(recipient: String?): DecryptionIdentity =
        all.firstOrNull { recipient != null && recipient == it.recipient() } ?: fileIdentity

    /**
     * Runs `work`, for a store file encrypted to any of the identities,
     * with each identity in turn until one succeeds: the store-file
     * identity, the key a rotation moves to, the device's current identity
     * and its previous one. A failure of all reports the last one's
     * failure, with the others suppressed.
     */
    fun <T> attempt(work: (DecryptionIdentity) -> T): T = firstOf(all, work)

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
            else -> firstOf(listOfNotNull(current, previous)) { device.unlock(it) }
        }
    }
}

/** The age recipient the device's organization wraps its store keys to, as the device's state names it. */
fun DeviceInterface.recipient(): String? = JSONObject(state()).optString("recipient").ifEmpty { null }

/** Runs `work` with each of `identities` until one succeeds; see [Identities.attempt]. */
private fun <T> firstOf(identities: List<DecryptionIdentity>, work: (DecryptionIdentity) -> T): T {
    val failures = mutableListOf<Exception>()
    for (identity in identities) {
        try {
            return work(identity)
        } catch (error: Exception) {
            failures += error
        }
    }
    val last = failures.removeAt(failures.lastIndex)
    failures.forEach(last::addSuppressed)
    throw last
}
