// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface

/** When the opened store keys must be dropped. */
class UnlockClock(private val now: () -> Long = System::currentTimeMillis) {
    @Volatile
    private var until = 0L

    fun unlock(seconds: Int) {
        until = now() + seconds * 1000L
    }

    fun lock() {
        until = 0L
    }

    /** Ends a running period after `seconds` at the latest; a shorter one stays. */
    fun shorten(seconds: Int) {
        until = minOf(until, now() + seconds * 1000L)
    }

    /** Whether the unlock period still runs. */
    fun open(): Boolean = now() < until

    fun remainingMillis(): Long = (until - now()).coerceAtLeast(0)
}

/**
 * Whether the stores are open: never once the period ended. The store
 * files follow the period alone. The server's stores also need the
 * device's session, so a device whose session ended is locked here while
 * the store files stay open. Neither the device nor the files are asked
 * once the period ended, so the answer needs no core lock then.
 */
fun storesOpen(period: Boolean, device: DeviceInterface?, files: () -> Boolean = { false }): Boolean {
    if (!period) return false
    return deviceOpen(device) || files()
}

/** Whether the server's stores are open; locks a device whose session ended. */
private fun deviceOpen(device: DeviceInterface?): Boolean {
    if (device == null) return false
    if (device.signedIn()) return device.unlocked()
    if (device.unlocked()) device.lock()
    return false
}
