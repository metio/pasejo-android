// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.Activity
import wtf.metio.pasejo.core.DeviceInterface

/**
 * The [Platform] of a screen of this app: the app's device, stores and
 * period, worded and authenticated through `activity`. With `moveKeys`,
 * an unlock moves classic keys to post-quantum ones; only the app's own
 * screen does, so autofill never asks for the extra authentication.
 */
open class AppPlatform(private val activity: Activity, private val moveKeys: Boolean = false) : Platform {
    protected val app get() = activity.application as PasejoApp

    override val requests: InFlight get() = app.requests
    override val device: DeviceInterface? get() = app.device
    override val restoreError: Throwable? get() = app.restoreError
    override val vault: Vault get() = app.vault
    override val locks: Int get() = app.locks
    override fun unlocked() = app.unlocked()
    override fun lock() = app.lock()
    override fun save() = app.save()
    override fun opened() = app.opened(app.unlockSeconds())
    override fun text(id: Int, vararg args: Any): String = activity.getString(id, *args)
    override fun describe(error: Throwable) = activity.describe(error)
    override fun authenticate(done: (Result<() -> Identities>) -> Unit) = Unlocker.identities(activity, moveKeys, done)

    /** Asks the person to authenticate, with `subtitle` saying for what, without opening the identities. */
    fun confirm(subtitle: Int, done: (Result<Unit>) -> Unit) =
        Unlocker.authenticate(activity, cipher = null, subtitle = subtitle) { done(it.map { }) }

    // Results reach the screen even after its activity is gone, so an
    // unlock that finishes after a rotation still starts its period.
    override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) = app.background(work, done)
}
