// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DomainVerifier
import wtf.metio.pasejo.core.FileStoresInterface
import wtf.metio.pasejo.core.FillCredential
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.QueryResult
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TotpCode

/**
 * What the screens and autofill read from one source of stores: the
 * server device, or the store files. Store ids are unique across sources.
 */
interface StoreSource {
    fun unlocked(): Boolean
    fun stores(): List<StoreView>
    fun reveal(store: String, name: String): String
    fun totp(store: String, name: String): TotpCode
    fun query(request: FillRequest, verifier: DomainVerifier?): QueryResult
    fun fill(request: FillRequest, store: String, name: String): FillCredential
}

/** The stores of the server device. */
class DeviceSource(private val device: DeviceInterface) : StoreSource {
    override fun unlocked() = device.unlocked()
    override fun stores() = device.stores()
    override fun reveal(store: String, name: String) = device.reveal(store, name)
    override fun totp(store: String, name: String) = device.totp(store, name)
    override fun query(request: FillRequest, verifier: DomainVerifier?) = device.query(request, verifier)
    override fun fill(request: FillRequest, store: String, name: String) = device.fill(request, store, name)
}

/**
 * Several sources read as one: lists and queries cover every open source,
 * and a read goes to the source that lists the store.
 */
class Stores(private val sources: () -> List<StoreSource>) : StoreSource {
    private fun open() = sources().filter { it.unlocked() }

    private fun owner(store: String): StoreSource =
        open().firstOrNull { source -> source.stores().any { it.id == store } } ?: throw MobileException.NotFound()

    override fun unlocked() = sources().any { it.unlocked() }
    override fun stores() = open().flatMap { it.stores() }
    override fun reveal(store: String, name: String) = owner(store).reveal(store, name)
    override fun totp(store: String, name: String) = owner(store).totp(store, name)
    override fun fill(request: FillRequest, store: String, name: String) = owner(store).fill(request, store, name)
    override fun query(request: FillRequest, verifier: DomainVerifier?) =
        mergeResults(request, open().map { it.query(request, verifier) })
}

/**
 * The results of one request to several sources as one: matches ordered as
 * the core orders them, best score first, look-alikes only when nothing
 * matched, and the request with every domain a source verified, which a
 * fill passes on.
 */
fun mergeResults(request: FillRequest, results: List<QueryResult>): QueryResult {
    val matches = results.flatMap { it.matches }
        .sortedWith(compareByDescending<FillMatch> { it.score }.thenBy { it.name })
    val lookalikes = if (matches.isEmpty()) results.flatMap { it.lookalikes }.distinct().sorted() else emptyList()
    val domains = (request.domains + results.flatMap { it.request.domains }).distinct()
    return QueryResult(matches, lookalikes, request.copy(domains = domains))
}

/** A store file the person added: the document it lives in and what to call it. */
data class StoreFile(val id: String, val uri: String, val label: String)

/** The store files the person added, kept across restarts. */
interface StoreFileList {
    fun all(): List<StoreFile>
    fun add(file: StoreFile)
    fun clear()
}

/** A store file that did not open during the last unlock. */
data class FailedFile(val file: StoreFile, val error: Throwable)

/**
 * The store files: the listed documents, read through `read` and opened in
 * the core. A file that fails to open is remembered with its error until
 * the next lock and does not keep the others closed.
 */
class FileSource(
    private val core: FileStoresInterface,
    private val list: StoreFileList,
    private val read: (uri: String) -> ByteArray,
) : StoreSource {
    private val failures = LinkedHashMap<String, FailedFile>()

    fun listed(): List<StoreFile> = list.all()

    fun failed(): List<FailedFile> = synchronized(failures) { failures.values.toList() }

    /** Opens every listed file that is not open yet, recording each failure. */
    fun open(identity: KeyAgreement) {
        val open = core.stores().map { it.id }.toSet()
        for (file in list.all()) {
            if (file.id in open) continue
            try {
                openOne(file, identity)
            } catch (error: Exception) {
                synchronized(failures) { failures[file.id] = FailedFile(file, error) }
            }
        }
    }

    /** Opens `file` and lists it only once it opened, so a file this phone cannot read is never kept. */
    fun add(file: StoreFile, identity: KeyAgreement) {
        openOne(file, identity)
        list.add(file)
    }

    private fun openOne(file: StoreFile, identity: KeyAgreement) {
        core.open(file.id, file.label, read(file.uri), identity)
        synchronized(failures) { failures.remove(file.id) }
    }

    fun lock() {
        core.lock()
        synchronized(failures) { failures.clear() }
    }

    /** Closes the files and forgets the list; the documents stay where they are. */
    fun forget() {
        lock()
        list.clear()
    }

    override fun unlocked() = core.unlocked()
    override fun stores() = core.stores()
    override fun reveal(store: String, name: String) = core.reveal(store, name)
    override fun totp(store: String, name: String) = core.totp(store, name)
    override fun query(request: FillRequest, verifier: DomainVerifier?) = core.query(request, verifier)
    override fun fill(request: FillRequest, store: String, name: String) = core.fill(request, store, name)
}

/** One row of the stores screen: an open store, or a file that did not open and why. */
data class ListedStore(val label: String, val view: StoreView?, val file: Boolean, val problem: Throwable? = null)

/**
 * Every store of this phone, from the server device and the store files,
 * read as one [StoreSource]. One authentication opens them all.
 */
class Vault(private val device: () -> DeviceInterface?, val files: FileSource) :
    StoreSource by Stores({ listOfNotNull(device()?.let(::DeviceSource), files) }) {

    /** Why the server device's stores did not open while files did, until the next lock. */
    @Volatile
    var deviceError: Throwable? = null
        private set

    /** Whether the server device's stores are open from its offline copy. */
    fun offline(): Boolean = device()?.let { it.unlocked() && it.offline() } == true

    /**
     * Opens the store files, then the stores of a device that joined its
     * organization. Files open first because they need no network, while a
     * hardware key agrees only for a short window after authentication.
     * Fails only when nothing opened.
     */
    fun open(identity: KeyAgreement) {
        files.open(identity)
        deviceError = null
        val joined = device()?.takeIf { it.signedIn() && it.organization() != null }
        if (joined != null) {
            try {
                joined.unlock(identity)
            } catch (error: Exception) {
                if (!files.unlocked()) throw error
                deviceError = error
            }
        }
        if (!unlocked()) files.failed().firstOrNull()?.let { throw it.error }
    }

    /** The rows of the stores screen: the device's stores, the open files, then the files that failed. */
    fun listed(): List<ListedStore> {
        val remote = device()?.takeIf { it.unlocked() }?.stores().orEmpty().map { ListedStore(it.label, it, file = false) }
        val open = files.stores().map { ListedStore(it.label, it, file = true) }
        val failed = files.failed().map { ListedStore(it.file.label, null, file = true, problem = it.error) }
        return remote + open + failed
    }

    /** Closes the store files; the device locks itself on the app's locking thread. */
    fun lock() {
        files.lock()
        deviceError = null
    }

    fun forget() {
        files.forget()
        deviceError = null
    }
}
