// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.MobileException

/** What every screen needs from the app and the platform to read the stores. */
interface Platform {
    /** The requests that run in the whole app; finishing one may call the screen's redraw. */
    val requests: InFlight
    val device: DeviceInterface?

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
    fun authenticate(done: (Result<() -> KeyAgreement>) -> Unit)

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
 * Authenticates, opens `file` and lists it once it opened. When the stores
 * were closed, the same authentication opens every other store too, so the
 * new file never stands alone in an unlock period.
 */
fun Platform.addStoreFile(file: StoreFile, done: (Result<Unit>) -> Unit) =
    prepared({ closedStores() + vault.files.fetch(listOf(file)) }, done) { identity, fetched ->
        val open = unlocked()
        vault.files.add(file, identity, fetched)
        if (!open) vault.open(identity, fetched)
    }

/**
 * Authenticates, creates the store of `file` with this phone as its only
 * recipient, named `deviceName`, writes it to the new document and lists
 * it. The new store is open at once, and when the stores were closed the
 * same authentication opens every other store too.
 */
fun Platform.createStoreFile(file: StoreFile, deviceName: String, done: (Result<Unit>) -> Unit) =
    prepared({ closedStores() }, done) { identity, fetched ->
        val open = unlocked()
        vault.files.create(file, deviceName, identity)
        if (!open) vault.open(identity, fetched)
    }

/**
 * Authenticates, opens the store of the repository set up in `file` and
 * lists it once it opened. When the stores were closed, the same
 * authentication opens every other store too.
 */
fun Platform.addRepository(file: StoreFile, done: (Result<Unit>) -> Unit) =
    prepared({ closedStores() + vault.files.fetch(listOf(file)) }, done) { identity, fetched ->
        val open = unlocked()
        vault.files.addRepository(file, identity, fetched)
        if (!open) vault.open(identity, fetched)
    }

/**
 * Connects with the key the host of `store` presented, then authenticates,
 * pins that key and opens the store with it. When the stores were closed,
 * the same authentication opens every other store too.
 */
fun Platform.trustHostKey(store: String, done: (Result<Unit>) -> Unit) {
    val presented = vault.files.presentedKey(store) ?: return done(Result.success(Unit))
    prepared({ closedStores(except = store) + vault.files.fetchTrusting(store, presented) }, done) { identity, fetched ->
        val open = unlocked()
        vault.files.trustPresentedKey(store, presented, identity, fetched)
        if (!open) vault.open(identity, fetched)
    }
}

/**
 * Reads what opening needs through [withIdentityAfter], then runs `open`
 * with the identity and starts the unlock period.
 */
private fun <F> Platform.prepared(fetch: () -> F, done: (Result<Unit>) -> Unit, open: (KeyAgreement, F) -> Unit) =
    withIdentityAfter(fetch, { identity, read ->
        open(identity, read)
        save()
    }) { result ->
        result.onSuccess { opened() }
        done(result)
    }

/**
 * Runs `fetch` as one request, which reaches git hosts with keys that need
 * no authentication, then authenticates and runs `work` with what it read
 * as another, so a slow host never spends a hardware key's short window.
 * A lock while either ran wins, since a lock closes the fetched
 * repositories and the stores.
 */
fun <F, T> Platform.withIdentityAfter(fetch: () -> F, work: (KeyAgreement, F) -> T, done: (Result<T>) -> Unit) {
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
fun <T> Platform.withIdentity(work: (KeyAgreement) -> T, done: (Result<T>) -> Unit) = authenticate { authenticated ->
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
