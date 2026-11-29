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
import wtf.metio.pasejo.git.GitException
import wtf.metio.pasejo.git.GitStoresInterface
import wtf.metio.pasejo.git.SshKeys
import wtf.metio.pasejo.git.SyncOutcome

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
 * it, and the document's [name] as its provider reported it. A store in a
 * git repository has no document; its [git] settings say where it lives.
 */
data class StoreFile(val id: String, val uri: String, val label: String, val name: String = label, val git: GitSettings? = null)

/** The store files the person added, kept across restarts. */
interface StoreFileList {
    fun all(): List<StoreFile>
    fun add(file: StoreFile)
    fun remove(id: String)
    fun clear()

    /** Replaces the file `id` with what `change` makes of it, keeping its place; an unknown id changes nothing. */
    fun update(id: String, change: (StoreFile) -> StoreFile)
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

    /** A git-backed store saved the edits on the phone; they wait for the repository to be reachable. */
    data object Pending : SaveResult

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

    /**
     * The code of the entry's last advance, once its save is written; the
     * core refuses while the save waits, and when a merge wrote another
     * device's higher counter.
     */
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
 * `documents`, and the stores in git repositories, fetched and pushed
 * through `git` with each store's deploy key from `deployKeys`; all are
 * opened in the core. A file that fails to open is remembered with its
 * error until the next lock and does not keep the others closed. `waiting`
 * hears of every save that waits for the repository, so a background job
 * can push it, and `repositoriesChanged` of every store in a repository
 * listed or removed.
 */
class FileSource(
    private val core: FileStoresInterface,
    private val list: StoreFileList,
    private val documents: StoreDocuments,
    private val git: GitStoresInterface? = null,
    private val deployKeys: DeployKeys? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val waiting: () -> Unit = {},
    private val repositoriesChanged: () -> Unit = {},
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

    /** Opens `file`; for a store in a repository, returns whether the host was reached. */
    private fun openOne(file: StoreFile, identity: KeyAgreement): Boolean {
        val settings = file.git
        val reached = if (settings == null) {
            core.open(file.id, file.label, documents.read(file.uri), identity)
            false
        } else {
            openRepository(file, settings, identity)
        }
        synchronized(failures) { failures.remove(file.id) }
        return reached
    }

    /**
     * Fetches the store's repository and opens the file at its head. A
     * commit an earlier save could not push opens as that save, still
     * pending, and is pushed at once where the host can be reached.
     */
    private fun openRepository(file: StoreFile, settings: GitSettings, identity: KeyAgreement): Boolean {
        val head = connected(file.id) { git().open(file.id, settings.remote(), keys(file.id, settings.hostKey)) }
        val unpushed = head.unpushed
        if (unpushed == null) {
            core.open(file.id, file.label, head.bytes, identity)
        } else {
            core.restore(file.id, file.label, unpushed.parent, unpushed.bytes, identity)
        }
        record(file.id, reached = !head.offline, waiting = unpushed != null)
        if (unpushed != null && !head.offline) {
            try {
                save(file.id, identity)
            } catch (_: Exception) {
                // The save stays pending and the store says so; the next
                // save or background job tries again.
            }
        }
        return !head.offline
    }

    /**
     * Opens the store of a repository the person set up and lists it once
     * it opened, so a repository this phone cannot read is never kept.
     */
    fun addRepository(file: StoreFile, identity: KeyAgreement) {
        val reached = openOne(file, identity)
        list.add(if (reached) file.copy(git = file.git?.copy(lastSync = clock())) else file)
        repositoriesChanged()
    }

    /** The deploy key of `store` and the pinned host key; the seed is the caller's to overwrite. */
    private fun keys(store: String, hostKey: String) =
        SshKeys(requireNotNull(deployKeys) { "no deploy keys" }.seed(store), hostKey)

    private fun git(): GitStoresInterface = requireNotNull(git) { "no git repositories" }

    /** Runs a call that reaches the host of `store`, noting a host key other than the pinned one. */
    private fun <T> connected(store: String, call: () -> T): T = try {
        call()
    } catch (error: GitException.HostKeyMismatch) {
        list.update(store) { it.copy(git = it.git?.copy(presented = error.presented)) }
        throw error
    }

    /** Notes that `store` reached its repository just now, or not, and whether a save waits for it. */
    private fun record(store: String, reached: Boolean, waiting: Boolean? = null) = list.update(store) { file ->
        val settings = file.git ?: return@update file
        file.copy(
            git = settings.copy(
                lastSync = if (reached) clock() else settings.lastSync,
                waiting = waiting ?: settings.waiting,
            ),
        )
    }

    private fun file(store: String): StoreFile = list.all().firstOrNull { it.id == store } ?: throw MobileException.NotFound()

    /** The git settings of `store`, which only a store in a repository has. */
    fun repository(store: String): GitSettings? = list.all().firstOrNull { it.id == store }?.git

    /**
     * Saves the edits of `store`, pushes them and then reads the file at
     * the repository's new head, so changes other devices pushed show.
     * Only a store in a repository syncs.
     */
    fun sync(store: String, identity: KeyAgreement): SaveResult {
        val result = save(store, identity)
        if (result == SaveResult.Saved) {
            val bytes = connected(store) { git().pull(store) }
            core.refresh(store, bytes, identity)
            record(store, reached = true)
        }
        return result
    }

    /**
     * Takes the key the host presented instead of the pinned one as the
     * host's key, confirmed now, and connects again with it. A store that
     * is open keeps its edits; one that is not opens.
     */
    fun trustPresentedKey(store: String, identity: KeyAgreement) {
        list.update(store) { file ->
            val settings = file.git ?: return@update file
            val presented = settings.presented ?: return@update file
            file.copy(git = settings.copy(hostKey = presented, hostKeyConfirmed = clock(), presented = null))
        }
        val file = file(store)
        val settings = file.git ?: return
        if (core.stores().any { it.id == store }) {
            connected(store) { git().open(store, settings.remote(), keys(store, settings.hostKey)) }
        } else {
            openOne(file, identity)
        }
    }

    /**
     * Pushes the waiting saves of every store in a repository and fetches
     * its branch, without the device's key: an open store saves edits whose
     * file did not move on, and a closed one pushes the commit an earlier
     * save left. A merge needs the key and waits for the next save or
     * unlock. Stores whose host presented another key are skipped. Returns
     * whether a host could not be reached, so the job runs again.
     */
    fun syncInBackground(): Boolean {
        var unreachable = false
        val open = core.stores().map { it.id }.toSet()
        for (file in list.all()) {
            val settings = file.git ?: continue
            if (settings.presented != null) continue
            try {
                if (file.id in open) {
                    val outcome = connected(file.id) { git().save(file.id, FileStoreMerge(core, file.id, null)) }
                    connected(file.id) { git().pull(file.id) }
                    record(file.id, reached = true, waiting = outcome == SyncOutcome.PENDING)
                } else {
                    unreachable = pushClosed(file, settings) || unreachable
                }
            } catch (_: GitException.Unreachable) {
                unreachable = true
            } catch (_: Exception) {
                // The store says what failed at its next foreground sync.
            }
        }
        return unreachable
    }

    /** Fetches a store that is not open and pushes the commit an earlier save left; `true` when the host is unreachable. */
    private fun pushClosed(file: StoreFile, settings: GitSettings): Boolean {
        val head = connected(file.id) { git().open(file.id, settings.remote(), keys(file.id, settings.hostKey)) }
        try {
            val unpushed = head.unpushed
            if (head.offline) return true
            val outcome = unpushed?.let { git().save(file.id, WaitingCommit(it.bytes)) }
            record(file.id, reached = outcome != SyncOutcome.PENDING, waiting = outcome != null && outcome != SyncOutcome.PUSHED)
            return outcome == SyncOutcome.PENDING
        } finally {
            git().close(file.id)
        }
    }

    /**
     * Closes `store`, drops it from the list and gives up the access to its
     * document. The document stays where it is, unless `delete` asks to
     * delete it too; then it is deleted first, and a refused delete leaves
     * the store open and listed. Edits that were not written are lost.
     */
    fun remove(store: String, delete: Boolean = false) {
        val file = file(store)
        if (file.git != null) return removeRepository(file)
        if (delete) documents.delete(file.uri)
        core.close(store)
        synchronized(failures) { failures.remove(store) }
        list.remove(store)
        documents.release(file.uri)
    }

    /**
     * Forgets a store in a repository: its local repository, with a commit
     * that was never pushed, then its deploy key. The repository on the
     * host stays as it is.
     */
    private fun removeRepository(file: StoreFile) {
        git().remove(file.id)
        deployKeys?.delete(file.id)
        core.close(file.id)
        synchronized(failures) { failures.remove(file.id) }
        list.remove(file.id)
        repositoriesChanged()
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
        val file = file(store)
        if (file.git != null) return saveRepository(store, identity)
        val uri = file.uri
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

    /**
     * Commits and pushes the edits of a store in a repository. The core
     * takes the bytes as written only once the host accepted the push; a
     * host that cannot be reached leaves the commit on the phone, pending.
     */
    private fun saveRepository(store: String, identity: KeyAgreement?): SaveResult {
        val merge = FileStoreMerge(core, store, identity)
        val outcome = try {
            connected(store) { git().save(store, merge) }
        } catch (error: GitException) {
            throw merge.failure ?: error
        }
        return when (outcome) {
            SyncOutcome.UNCHANGED -> SaveResult.Saved.also { record(store, reached = true, waiting = false) }
            SyncOutcome.PUSHED -> SaveResult.Saved.also { record(store, reached = true, waiting = false) }
            SyncOutcome.PENDING -> SaveResult.Pending.also {
                record(store, reached = false, waiting = true)
                waiting()
            }
            SyncOutcome.NEEDS_IDENTITY -> SaveResult.NeedsIdentity
            SyncOutcome.CONFLICTS -> SaveResult.Conflicts(merge.conflicts)
            SyncOutcome.UNWRITABLE -> SaveResult.Unwritable(merge.unwritable.orEmpty())
        }
    }

    /**
     * Opens `store` again, dropping the edits that were not written. A store
     * in a repository also drops a commit that waits for a push, by fetching
     * the repository anew.
     */
    override fun reopen(store: String, identity: KeyAgreement) {
        val file = file(store)
        if (file.git != null) git().remove(store)
        openOne(file, identity)
        if (file.git != null) record(store, reached = false, waiting = false)
    }

    fun lock() {
        core.lock()
        git?.lock()
        synchronized(failures) { failures.clear() }
    }

    /**
     * Closes the files and forgets the list, with the local repositories
     * and deploy keys of the stores in repositories; the documents and the
     * repositories on their hosts stay where they are.
     */
    fun forget() {
        val repositories = list.all().filter { it.git != null }
        lock()
        for (file in repositories) {
            runCatching { git?.remove(file.id) }
            deployKeys?.delete(file.id)
        }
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
    /** The store's git settings, for a store in a repository. */
    val git: GitSettings? = null,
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
        val open = files.stores().map {
            ListedStore(it.label, it, file = true, fileId = it.id, unsaved = files.edited(it.id), git = files.repository(it.id))
        }
        val failed = files.failed().map {
            ListedStore(it.file.label, null, file = true, problem = it.error, fileId = it.file.id, git = files.repository(it.file.id))
        }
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
