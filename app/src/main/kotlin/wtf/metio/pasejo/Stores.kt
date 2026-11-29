// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DomainVerifier
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FileRecipient
import wtf.metio.pasejo.core.FileStoresInterface
import wtf.metio.pasejo.core.FillCredential
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.QueryResult
import wtf.metio.pasejo.core.SaveOutcome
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

/**
 * A store file the person added: the document it lives in, what to call
 * it, and the document's [name] as its provider reported it.
 */
data class StoreFile(val id: String, val uri: String, val label: String, val name: String = label)

/** The store files the person added, kept across restarts. */
interface StoreFileList {
    fun all(): List<StoreFile>
    fun add(file: StoreFile)
    fun remove(id: String)
    fun clear()
}

/** The documents that hold the store files, addressed by URI. */
interface StoreDocuments {
    fun read(uri: String): ByteArray

    /** Replaces the document's content with `bytes`. */
    fun write(uri: String, bytes: ByteArray)

    /** Gives up the lasting access to the document; the document stays. */
    fun release(uri: String)

    /** Deletes the document for good; fails when its provider refuses. */
    fun delete(uri: String)
}

/** What saving one store's edits to its document came to. */
sealed interface SaveResult {
    /** The document holds every edit, or there was none. */
    data object Saved : SaveResult

    /** The document changed since the store was read; saving again needs the device's key to merge. */
    data object NeedsIdentity : SaveResult

    /** The document and this phone changed these entries differently; nothing was written. */
    data class Conflicts(val conflicts: List<FileConflict>) : SaveResult

    /** The store lists a recipient this phone cannot encrypt to; nothing was written. */
    data class Unwritable(val recipient: String) : SaveResult
}

/**
 * Editing the stores of a source that can write them. Edits change the
 * store in memory and [save] writes them. While the bytes of a save are
 * not written, the core refuses further edits of that store.
 */
interface StoreEditor {
    /** The first recipient of `store` this phone cannot encrypt to, or `null` when the store is writable. */
    fun unwritable(store: String): String?

    /** Whether `store` holds edits that are not written yet. */
    fun edited(store: String): Boolean

    /** Whether the one-time password `name` counts codes (HOTP) instead of time. */
    fun hotpEntry(store: String, name: String): Boolean

    /** The recipients of `store`, in the store's order. */
    fun recipients(store: String): List<FileRecipient>

    /** Adds a recipient the next save encrypts to; the core refuses keys this phone cannot encrypt to. */
    fun addRecipient(store: String, name: String, publicKey: String)

    /** Removes a recipient from later saves; the core keeps this phone's own recipient. */
    fun removeRecipient(store: String, publicKey: String)
    fun setSecret(store: String, name: String, value: String)
    fun removeSecret(store: String, name: String)
    fun renameSecret(store: String, from: String, to: String)

    /** Advances the HOTP entry's counter as an edit; its code is held back until a save of the counter is written. */
    fun advanceHotp(store: String, name: String)

    /** The code of the last advance, once a save holding its counter is written. */
    fun hotpCode(store: String, name: String): String

    /** Writes the edits of `store` to its document; `identity` lets the core merge a document that changed. */
    fun save(store: String, identity: KeyAgreement?): SaveResult

    /** Opens `store` again from its document's current bytes, dropping the edits that were not written. */
    fun reopen(store: String, identity: KeyAgreement)
}

/** A store file that did not open during the last unlock. */
data class FailedFile(val file: StoreFile, val error: Throwable)

/**
 * The store files: the listed documents, read and written through
 * `documents` and opened in the core. A file that fails to open is
 * remembered with its error until the next lock and does not keep the
 * others closed.
 */
class FileSource(
    private val core: FileStoresInterface,
    private val list: StoreFileList,
    private val documents: StoreDocuments,
) : StoreSource, StoreEditor {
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

    /**
     * Creates an empty store encrypted to this phone alone, named
     * `deviceName` among its recipients, writes it to the new document of
     * `file` and lists it. A write that fails closes the store again, so
     * nothing is listed or open.
     */
    fun create(file: StoreFile, deviceName: String, identity: KeyAgreement) {
        val bytes = core.create(file.id, file.label, deviceName, identity)
        try {
            documents.write(file.uri, bytes)
        } catch (error: Exception) {
            core.close(file.id)
            throw error
        }
        list.add(file)
    }

    /**
     * Gives up a document created for a store that was never listed: it is
     * deleted where its provider allows, and its access released. The
     * document holds at most the new, empty store, so nothing is lost.
     */
    fun abandon(uri: String) {
        try {
            documents.delete(uri)
        } catch (_: Exception) {
            // A provider that refuses keeps an empty or partial document,
            // which no store lists.
        }
        documents.release(uri)
    }

    private fun openOne(file: StoreFile, identity: KeyAgreement) {
        core.open(file.id, file.label, documents.read(file.uri), identity)
        synchronized(failures) { failures.remove(file.id) }
    }

    private fun file(store: String): StoreFile = list.all().firstOrNull { it.id == store } ?: throw MobileException.NotFound()

    /**
     * Closes `store`, drops it from the list and gives up the access to its
     * document. The document stays where it is, unless `delete` asks to
     * delete it too; then it is deleted first, and a refused delete leaves
     * the store open and listed. Edits that were not written are lost.
     */
    fun remove(store: String, delete: Boolean = false) {
        val file = file(store)
        if (delete) documents.delete(file.uri)
        core.close(store)
        synchronized(failures) { failures.remove(store) }
        list.remove(store)
        documents.release(file.uri)
    }

    override fun unwritable(store: String) = core.unwritable(store)
    override fun edited(store: String) = core.edited(store)

    override fun hotpEntry(store: String, name: String) = core.isHotp(store, name)
    override fun recipients(store: String) = core.recipients(store)
    override fun addRecipient(store: String, name: String, publicKey: String) = core.addRecipient(store, name, publicKey)
    override fun removeRecipient(store: String, publicKey: String) = core.removeRecipient(store, publicKey)

    override fun setSecret(store: String, name: String, value: String) = core.setSecret(store, name, value)
    override fun removeSecret(store: String, name: String) = core.removeSecret(store, name)
    override fun renameSecret(store: String, from: String, to: String) = core.renameSecret(store, from, to)
    override fun advanceHotp(store: String, name: String) = core.advanceHotp(store, name)
    override fun hotpCode(store: String, name: String) = core.hotpCode(store, name)

    /**
     * Reads the document, lets the core encrypt or merge the edits, and
     * writes what it returns. The core takes the written bytes as its new
     * base only once [FileStoresInterface.committed] reports them, so a
     * write that fails leaves the edits pending for the next save.
     */
    override fun save(store: String, identity: KeyAgreement?): SaveResult {
        val uri = file(store).uri
        return when (val outcome = core.save(store, documents.read(uri), identity)) {
            SaveOutcome.Unchanged -> SaveResult.Saved
            is SaveOutcome.Write -> {
                documents.write(uri, outcome.bytes)
                core.committed(store, outcome.bytes)
                SaveResult.Saved
            }
            SaveOutcome.NeedsIdentity -> SaveResult.NeedsIdentity
            is SaveOutcome.Conflicts -> SaveResult.Conflicts(outcome.conflicts)
            is SaveOutcome.Unwritable -> SaveResult.Unwritable(outcome.recipient)
        }
    }

    override fun reopen(store: String, identity: KeyAgreement) = openOne(file(store), identity)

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

/**
 * One row of the stores screen: an open store, or a file that did not open
 * and why. A store file carries its [fileId] and whether it holds edits
 * that are not written yet.
 */
data class ListedStore(
    val label: String,
    val view: StoreView?,
    val file: Boolean,
    val problem: Throwable? = null,
    val fileId: String? = null,
    val unsaved: Boolean = false,
)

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

    /** The editor of `store`, or `null` for a store no editable source lists, such as a server's. */
    fun editor(store: String): StoreEditor? = files.takeIf { source -> source.stores().any { it.id == store } }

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
        val open = files.stores().map { ListedStore(it.label, it, file = true, fileId = it.id, unsaved = files.edited(it.id)) }
        val failed = files.failed().map { ListedStore(it.file.label, null, file = true, problem = it.error, fileId = it.file.id) }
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
