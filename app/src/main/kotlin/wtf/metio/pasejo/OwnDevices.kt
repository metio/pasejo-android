// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.ApprovalLink
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PendingDevice
import wtf.metio.pasejo.core.parseApprovalLink

/**
 * Another device of this phone's person that waits for approval, requested
 * at [requested] in milliseconds since the epoch. With [automatic] the
 * organization approves it without anybody comparing its keys.
 */
data class PendingRow(val device: String, val label: String, val requested: Long, val automatic: Boolean)

fun PendingDevice.row() = PendingRow(device, label, requested.toLong(), automatic)

/** Where the approval of one device stands. */
sealed interface ApprovalStep {
    /** The person types the code; [problem] says why the last attempt approved nothing. */
    data class Typing(val problem: String? = null) : ApprovalStep

    /** The camera looks for the new device's QR code. */
    data object Scanning : ApprovalStep

    /** The person authenticates for the approval. */
    data object Confirming : ApprovalStep

    /** The decision is on its way to the server. */
    data object Sending : ApprovalStep
}

/** What a scanned text says about the device the person chose to approve. */
sealed interface ScanCheck {
    data object Matches : ScanCheck
    data object OtherDevice : ScanCheck
    data object OtherOrganization : ScanCheck
    data object NotALink : ScanCheck
}

/** The approval link `text` holds, or `null` for any other QR code. */
fun approvalLinkOf(text: String): ApprovalLink? = try {
    parseApprovalLink(text)
} catch (_: MobileException.Admin) {
    null
}

/**
 * Whether `link` names the organization `org` and the chosen `device`. It
 * says nothing about the keys, which the core compares with the link.
 */
fun checkScan(link: ApprovalLink?, org: String?, device: String): ScanCheck = when {
    link == null -> ScanCheck.NotALink
    link.org != org -> ScanCheck.OtherOrganization
    link.device != device -> ScanCheck.OtherDevice
    else -> ScanCheck.Matches
}

/**
 * The person's other pending devices as the server last listed them, and
 * when to ask it again: after a lock, once [INTERVAL] passed, or when
 * [expire] says that the list may be outdated. A list belongs to the unlock
 * it was asked in, which the count of locks names.
 */
class PendingDevices(private val now: () -> Long) {
    private sealed interface State {
        data object Unasked : State
        data class Asking(val locks: Int, val before: List<PendingRow>) : State
        data class Answered(val locks: Int, val rows: List<PendingRow>, val at: Long) : State
        data class Expired(val locks: Int, val rows: List<PendingRow>) : State
    }

    private var state: State = State.Unasked

    /** What to show after the `locks`th lock; a list being asked for again stays until the answer arrives. */
    fun rows(locks: Int): List<PendingRow> = when (val state = state) {
        State.Unasked -> emptyList()
        is State.Asking -> state.before.takeIf { state.locks == locks }
        is State.Answered -> state.rows.takeIf { state.locks == locks }
        is State.Expired -> state.rows.takeIf { state.locks == locks }
    }.orEmpty()

    /** Whether the server is to be asked after the `locks`th lock. */
    fun due(locks: Int): Boolean = when (val state = state) {
        State.Unasked, is State.Expired -> true
        is State.Asking -> state.locks != locks
        is State.Answered -> state.locks != locks || now() - state.at >= INTERVAL
    }

    fun asking(locks: Int) {
        state = State.Asking(locks, rows(locks))
    }

    /** Takes the answer to the question asked after the `locks`th lock; a question given up since gets none. */
    fun answered(locks: Int, rows: List<PendingRow>) {
        if ((state as? State.Asking)?.locks == locks) state = State.Answered(locks, rows, now())
    }

    /** Asks again at the next chance, showing the list without `settled` until then; a question under way is recent enough. */
    fun expire(locks: Int, settled: String? = null) {
        if (state !is State.Asking) state = State.Expired(locks, rows(locks).filter { it.device != settled })
    }

    fun forget() {
        state = State.Unasked
    }

    companion object {
        /** The least milliseconds between two questions within one unlock. */
        const val INTERVAL = 60_000L
    }
}
