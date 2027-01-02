// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.util.concurrent.Executor

/**
 * Runs the verifications of audit trails beside the app's requests. A
 * first one fetches a whole trail, which may take minutes, so it neither
 * counts among [InFlight] nor holds the worker that unlocks, syncs and
 * fills. One verification runs at a time on `executor`; `post` hands an
 * answer to the main thread, and `save` keeps the device state.
 */
class AuditLane(private val executor: Executor, private val post: (Runnable) -> Unit, private val save: () -> Unit) {
    /**
     * Called on the main thread after each answer, so the screen in front
     * shows it also when the one that asked is gone.
     */
    var answered: (() -> Unit)? = null

    /**
     * Runs `work`, saves the device state whatever its outcome, since the
     * core keeps the log it fetched and the trust point it reached there,
     * and hands the result to `done` on the main thread.
     */
    fun <T> run(work: () -> T, done: (Result<T>) -> Unit) = executor.execute {
        val result = runCatching { saving(save, work) }
        post {
            done(result)
            answered?.invoke()
        }
    }
}
