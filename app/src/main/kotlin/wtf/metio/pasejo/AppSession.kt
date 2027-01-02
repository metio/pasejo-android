// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.util.concurrent.atomic.AtomicInteger

/**
 * What the app keeps of the organization beyond any screen, and how often
 * the stores were locked. [PasejoApp] tells it of every lock and of a
 * forgotten server, also while no screen is there to draw.
 */
class AppSession {
    private val lockCount = AtomicInteger()

    /** An unlock or a request that saw this change while it ran was overtaken by a lock. */
    val locks: Int get() = lockCount.get()

    /**
     * The last change of the organization, kept here because its request
     * outlives a lock, Back and the activity that started it.
     */
    @Volatile
    var orgReport: OrgChangeReport? = null

    /** The organization's administration, kept here for the same reasons; the lock takes its secrets. */
    val adminDesk = AdminDesk(::locks)

    /**
     * How far the person got in giving the phone an organization, kept here
     * because it holds what they typed, which a rotation must not lose and
     * no storage may hold.
     */
    @Volatile
    var membership: MembershipStep = MembershipStep.Closed

    /** The stores lock. */
    fun locked() {
        // Counted first, so that an answer arriving in between is already behind the lock.
        lockCount.incrementAndGet()
        adminDesk.send(AdminEvent.Locked)
    }

    /** The server device is gone, and everything said about its organization with it. */
    fun forgotten() {
        orgReport = null
        membership = MembershipStep.Closed
        adminDesk.send(AdminEvent.Forgotten)
    }
}
