// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.MobileException

/** What every screen needs from the app and the platform to read the stores. */
interface Platform {
    /** The requests that run in the whole app; finishing one may call the screen's redraw. */
    val requests: InFlight
    val device: DeviceInterface?

    /**
     * Why the saved server device could not be restored, if it could not;
     * [device] is `null` then, and the store files open without it.
     */
    val restoreError: Throwable?

    /** Every store of this phone, from the device and the store files. */
    val vault: Vault

    /** How often the stores were locked so far. */
    val locks: Int
    fun unlocked(): Boolean
    fun lock()
    fun save()
    fun text(id: Int, vararg args: Any): String
    fun describe(error: Throwable): String

    /** Asks the person to authenticate and hands back the age identity, to be opened off the main thread. */
    fun authenticate(done: (Result<() -> DecryptionIdentity>) -> Unit)

    /** Starts the unlock period after the stores opened. */
    fun opened()

    /** Runs `work` off the main thread as one of [requests] and hands its result to `done` on it. */
    fun <T> background(work: () -> T, done: (Result<T>) -> Unit)
}

/**
 * Authenticates, opens every store as one request and starts the unlock
 * period. A lock while the request ran, such as the screen turning off,
 * wins: the stores close again and the unlock fails.
 */
fun Platform.unlockStores(done: (Result<Unit>) -> Unit) = prepared({ vault.fetch() }, done) { identity, fetched -> vault.open(identity, fetched) }

/**
 * Authenticates and opens the server device's stores again, keeping the
 * store files and the unlock period as they are: a store whose keys
 * rotated since the unlock takes writes only under its new keys, which
 * only a new unlock opens.
 */
fun Platform.reopenDevice(done: (Result<Unit>) -> Unit) = withIdentity({ identity ->
    val device = device ?: throw MobileException.NotSignedIn()
    persisting { device.unlock(identity) }
    Unit
}, done)

/** Authenticates, opens `file` and lists it once it opened; see [joining]. */
fun Platform.addStoreFile(file: StoreFile, done: (Result<Unit>) -> Unit) =
    joining({ vault.files.fetch(listOf(file)) }, done) { identity, fetched -> vault.files.add(file, identity, fetched) }

/**
 * Authenticates, creates the store of `file` with this phone as its only
 * recipient, named `deviceName`, writes it to the new document and lists
 * it. The new store is open at once; see [joining].
 */
fun Platform.createStoreFile(file: StoreFile, deviceName: String, done: (Result<Unit>) -> Unit) =
    joining({ Fetched.NOTHING }, done) { identity, _ -> vault.files.create(file, deviceName, identity) }

/** Authenticates, opens the store of the repository set up in `file` and lists it once it opened; see [joining]. */
fun Platform.addRepository(file: StoreFile, done: (Result<Unit>) -> Unit) =
    joining({ vault.files.fetch(listOf(file)) }, done) { identity, fetched -> vault.files.addRepository(file, identity, fetched) }

/**
 * Connects trusting `shown`, the key the host of `store` presented instead
 * of the pinned one as the person saw and confirmed it, then
 * authenticates, pins that key and opens the store with it; see
 * [joining]. A host that presents another key by now fails the connection
 * and nothing is pinned; the store records the key it presented instead.
 * A trust that does not finish leaves no repository trusting `shown`.
 * A store whose host presents the pinned key again needs nothing.
 */
fun Platform.trustHostKey(store: String, shown: String, done: (Result<Unit>) -> Unit) {
    if (vault.files.presentedKey(store) == null) return done(Result.success(Unit))
    joining({ vault.files.fetchTrusting(store, shown) }, { result ->
        if (result.isSuccess) return@joining done(result)
        background({ vault.files.untrust(store) }) { done(result) }
    }, except = store) { identity, fetched ->
        vault.files.trustPresentedKey(store, shown, identity, fetched)
    }
}

/**
 * Reads with `fetch`, then authenticates and runs `work` through
 * [prepared]. When the stores were closed, the same authentication opens
 * every other store too, except the store `except` that `fetch` reads
 * itself, so a store added or trusted now never stands alone in an
 * unlock period.
 */
private fun Platform.joining(fetch: () -> Fetched, done: (Result<Unit>) -> Unit, except: String? = null, work: (DecryptionIdentity, Fetched) -> Unit) =
    prepared({ closedStores(except) + fetch() }, done) { identity, fetched ->
        val open = unlocked()
        work(identity, fetched)
        if (!open) vault.open(identity, fetched)
    }

/**
 * Reads what opening needs through [withIdentityAfter], then runs `open`
 * with the identity and starts the unlock period.
 */
private fun <F> Platform.prepared(fetch: () -> F, done: (Result<Unit>) -> Unit, open: (DecryptionIdentity, F) -> Unit) =
    withIdentityAfter(fetch, { identity, read -> persisting { open(identity, read) } }) { result ->
        result.onSuccess { opened() }
        done(result)
    }

/**
 * Runs `work` and saves the device state whatever its outcome. The core
 * changes the state before some failures, as when an unlock fetches a log
 * that removed this device and clears its offline copy before it refuses,
 * so a save only after success would bring the old state back at the next
 * start. A failing save is reported, behind the failure of `work` if both
 * fail.
 */
fun <T> Platform.persisting(work: () -> T): T {
    val outcome = runCatching(work)
    try {
        save()
    } catch (error: Exception) {
        val failure = outcome.exceptionOrNull() ?: throw error
        failure.addSuppressed(error)
        throw failure
    }
    return outcome.getOrThrow()
}

/**
 * Why the server's stores are missing from the open ones, in words: a
 * session that ended, a saved device that could not be restored, or a
 * device whose unlock failed while store files opened. Reads the device,
 * so it runs inside a request or while none runs.
 */
fun Platform.deviceProblem(): String? {
    val device = device
    val error = if (device != null && !device.signedIn()) MobileException.NotSignedIn() else restoreError ?: vault.deviceError
    return error?.let(::describe)
}

/**
 * Runs `fetch` as one request, which reaches git hosts with keys that need
 * no authentication, then authenticates and runs `work` with what it read
 * as another, so a slow host never spends a hardware key's short window.
 * A lock while either ran wins, since a lock closes the fetched
 * repositories and the stores.
 */
fun <F, T> Platform.withIdentityAfter(fetch: () -> F, work: (DecryptionIdentity, F) -> T, done: (Result<T>) -> Unit) {
    val before = locks
    background(fetch) { fetched ->
        fetched.fold(
            { read ->
                withIdentity({ identity ->
                    if (locks != before) throw MobileException.Locked()
                    work(identity, read)
                }, done)
            },
            { error -> done(Result.failure(error)) },
        )
    }
}

/** What opening the other stores needs when they are closed, so the same authentication opens them too. */
private fun Platform.closedStores(except: String? = null): Fetched =
    if (unlocked()) Fetched.NOTHING else vault.files.fetch(vault.files.listed().filter { it.id != except })

/**
 * Authenticates and runs `work` with the age identity as one request. A
 * lock while the request ran wins: the stores close again, since `work`
 * may have opened one, and the result is `Locked`.
 */
fun <T> Platform.withIdentity(work: (DecryptionIdentity) -> T, done: (Result<T>) -> Unit) = authenticate { authenticated ->
    authenticated.fold(
        { identity ->
            val before = locks
            background({ work(identity()) }) { result ->
                if (result.isSuccess && locks != before) {
                    lock()
                    return@background done(Result.failure(MobileException.Locked()))
                }
                done(result)
            }
        },
        { error -> done(Result.failure(error)) },
    )
}
