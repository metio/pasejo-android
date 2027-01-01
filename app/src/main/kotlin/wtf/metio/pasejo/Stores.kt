// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.CsvExport
import wtf.metio.pasejo.core.CsvImportOutcome
import wtf.metio.pasejo.core.CsvImportPreview
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DomainVerifier
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FilePasskey
import wtf.metio.pasejo.core.FileRecipient
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.FileStoresInterface
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyCaller
import wtf.metio.pasejo.core.PasskeyOffer
import wtf.metio.pasejo.core.PendingMove
import wtf.metio.pasejo.core.QueryResult
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.StoreRef
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TransferOutcome
import wtf.metio.pasejo.core.TransferReaders
import wtf.metio.pasejo.core.TransferRequest
import wtf.metio.pasejo.git.GitException
import wtf.metio.pasejo.git.GitHead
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
    fun totp(store: String, name: String): OtpCode
    fun query(request: FillRequest, verifier: DomainVerifier?): QueryResult
    fun fill(request: FillRequest, store: String, name: String): Credential

    /**
     * Refuses copying a value of `store` to the clipboard where its
     * source's policy forbids it, and returns the seconds after which the
     * copied value is cleared: `wanted`, capped by that policy.
     */
    fun copying(store: String, wanted: Int): Int
}

/**
 * Writing the secrets of a server's stores. Each call is a commit of its
 * own, built on the store's index as the device last fetched it, so
 * nothing waits to be saved; the core refuses with
 * [MobileException.Write] or [MobileException.Plan].
 */
interface SecretWriter {
    fun setSecret(store: String, name: String, value: String)
    fun removeSecret(store: String, name: String)

    /** Moves the secret `from` to `to`; a one-time password of the same name keeps its name. */
    fun renameSecret(store: String, from: String, to: String)
}

/** The stores of the server device. */
class DeviceSource(private val device: DeviceInterface) : StoreSource, SecretWriter {
    override fun unlocked() = device.unlocked()
    override fun stores() = device.stores()
    override fun reveal(store: String, name: String) = device.reveal(store, name).takeText()
    override fun totp(store: String, name: String) = device.totp(store, name).taken()
    override fun query(request: FillRequest, verifier: DomainVerifier?) = device.query(request, verifier)
    override fun fill(request: FillRequest, store: String, name: String) = device.fill(request, store, name).taken()
    override fun copying(store: String, wanted: Int): Int {
        device.allowCopy()
        return device.clipboardSeconds(wanted.toUInt()).toInt()
    }
    override fun setSecret(store: String, name: String, value: String) = device.setSecret(store, name, value)
    override fun removeSecret(store: String, name: String) = device.removeSecret(store, name)
    override fun renameSecret(store: String, from: String, to: String) = device.renameSecret(store, from, to)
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
    override fun copying(store: String, wanted: Int) = owner(store).copying(store, wanted)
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

    /** What importing `csv`, an export of Google Password Manager, into `store` would add; nothing changes. */
    fun previewGoogleCsv(store: String, csv: ByteArray): CsvImportPreview

    /**
     * Adds the logins of `csv` to the edits of `store`, leaving out what
     * the store cannot hold; a secret of the same name is replaced when
     * `replace` is set and kept otherwise.
     */
    fun importGoogleCsv(store: String, csv: ByteArray, replace: Boolean): CsvImportOutcome

    /** `store` with its edits as Google Password Manager's CSV, in the clear. */
    fun exportGoogleCsv(store: String): CsvExport

    /** Writes the edits of `store` to its document; `identities` let the core merge a document that changed. */
    fun save(store: String, identities: Identities?): SaveResult

    /**
     * Merges the edits of `store` with `read`, its file as [reread] read it
     * before the authentication, and writes the result, so nothing is read
     * inside a hardware key's short window. A file that changed after that
     * read needs the key again, and the save answers [SaveResult.NeedsIdentity].
     */
    fun save(store: String, identities: Identities, read: Reread): SaveResult

    /**
     * Reads what [reopen] needs, before the authentication: the document's
     * current bytes, or a repository's branch as fetched now.
     */
    fun reread(store: String): Reread

    /** Opens `store` again from what [reread] read, dropping the edits that were not written. */
    fun reopen(store: String, identities: Identities, read: Reread)
}

/**
 * A commit of [store] that waits for a push, with the merge [FileSource.open]
 * did of it: the fetched branch and the bytes it wrote.
 */
class WaitingPush(val store: String, internal val merged: Pair<ByteArray, ByteArray>?)

/** A store's current file as [StoreEditor.reread] read it. */
class Reread(internal val bytes: ByteArray)

/** A file listed after the stores were read for an unlock; the next unlock opens it. */
class NotFetchedException : Exception()

/** An unlock found no store to open: no store file is listed and the server device has not joined. */
class NothingOpenedException : Exception()

/** A store file that did not open during the last unlock. */
data class FailedFile(val file: StoreFile, val error: Throwable)

/** A store file that stays on this phone's previous recipient, and the names of the classic recipients that keep it there. */
data class BlockedStore(val label: String, val recipients: List<String>)

/** What [FileSource.moveTo] did: the stores it could not move, and whether it wrote any store to the current recipient. */
data class FileMove(val blocked: List<BlockedStore>, val moved: Boolean)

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

    /**
     * The stores whose repository a fetch opened for an unlock, or for
     * adding or trusting a store, that has not opened them in the core yet.
     * That request opens them from the fetched head and pushes what waits,
     * so the background job leaves them alone until then.
     */
    private val fetchedRepositories = HashSet<String>()

    fun listed(): List<StoreFile> = list.all()

    /** Hands the policy in force to the core, which locks store files an organization forbids. */
    fun setPolicy(policy: PolicyView?) = core.setPolicy(policy)

    fun failed(): List<FailedFile> = synchronized(failures) { failures.values.toList() }

    /**
     * Reads what opening `files` needs, without the device's key: each
     * document's bytes and each repository's fetched head. Files open in
     * the core already are skipped. A failure is kept per file, and a host
     * that cannot be reached yields the head fetched last time, so reading
     * never fails as a whole. Fetching needs only the deploy keys, which
     * need no authentication, so it runs before the person authenticates.
     */
    fun fetch(files: List<StoreFile> = list.all()): Fetched {
        val open = core.stores().map { it.id }.toSet()
        return Fetched(files.filter { it.id !in open }.associate { file -> file.id to runCatching { read(file, file.git?.hostKey) } })
    }

    /** Fetches the repository of `store` trusting `hostKey`, open in the core or not. */
    fun fetchTrusting(store: String, hostKey: String): Fetched =
        Fetched(mapOf(store to runCatching { read(file(store), hostKey) }))

    private fun read(file: StoreFile, hostKey: String?): Fetched.Read {
        if (file.git == null) return Fetched.Read.Document(documents.read(file.uri))
        val head = openRepository(file, requireNotNull(hostKey))
        if (core.stores().none { it.id == file.id }) synchronized(fetchedRepositories) { fetchedRepositories += file.id }
        return Fetched.Read.Head(head)
    }

    /**
     * Opens every listed file that is not open yet from what [fetch] read,
     * recording each failure; a file `fetched` lacks is read now. Returns
     * the commits that wait for a push to a host that answered, for
     * [pushWaiting] once everything that needs the key is decrypted.
     */
    fun open(identities: Identities, fetched: Fetched): List<WaitingPush> {
        val open = core.stores().map { it.id }.toSet()
        val waiting = mutableListOf<WaitingPush>()
        for (file in list.all()) {
            if (file.id in open) continue
            try {
                decrypt(file, fetched.of(file), identities)?.let(waiting::add)
            } catch (error: Exception) {
                synchronized(failures) { failures[file.id] = FailedFile(file, error) }
            }
        }
        return waiting
    }

    /** Reads and opens every listed file, then pushes the waiting commits. */
    fun open(identities: Identities) = pushWaiting(open(identities, fetch()))

    /**
     * Pushes the commits that wait, without the device's key, so no
     * decryption follows a git call: a commit [open] merged with the
     * fetched branch pushes that merge, and a branch that moved on since
     * the fetch leaves the commit pending. A push that fails stays pending
     * and the store says so; the next save or background job tries again.
     */
    fun pushWaiting(pushes: List<WaitingPush>) {
        for (push in pushes) {
            try {
                saveRepository(push.store, FileStoreMerge(core, push.store, identity = null, merged = push.merged))
            } catch (_: Exception) {
            }
        }
    }

    /**
     * What [fetch] read for `file`. A file it did not read, listed after
     * it ran, is not read now: reading it could reach a git host inside a
     * hardware key's short window.
     */
    private fun Fetched.of(file: StoreFile): Fetched.Read = reads[file.id]?.getOrThrow() ?: throw NotFetchedException()

    /** Opens `file` and lists it only once it opened, so a file this phone cannot read is never kept. */
    fun add(file: StoreFile, identities: Identities, fetched: Fetched = fetch(listOf(file))) {
        decrypt(file, fetched.of(file), identities)
        list.add(file)
    }

    /**
     * Creates an empty store encrypted to this phone alone, named
     * `deviceName` among its recipients with the recipient of `identity`,
     * writes it to the new document of `file` and lists it. A failure
     * closes the store again, so nothing is listed or open.
     *
     * The core pins a store it creates and then refuses a file whose
     * recipients another client changed. The app keeps no pins and has no
     * screen to accept such a change, so the store is opened again without
     * one, as at every later unlock. That decrypts with `identity`, so it
     * runs before the write, close to the authentication.
     */
    fun create(file: StoreFile, deviceName: String, identity: DecryptionIdentity) {
        val bytes = core.create(file.id, file.label, deviceName, identity)
        try {
            core.open(file.id, file.label, bytes, identity)
            documents.write(file.uri, bytes)
        } catch (error: Exception) {
            core.close(file.id)
            throw error
        }
        list.add(file)
    }

    /**
     * The core's open store files, as the device's passkey ceremonies and
     * its transfers to and from a server's store take them; only the app's
     * own store files are the core's.
     */
    val passkeyStores: FileStores
        get() = core as? FileStores ?: throw IllegalStateException("the store files are not the core's")

    /** The passkeys of every open store file, by store; a store whose passkeys cannot be read is left out. */
    fun passkeys(): List<Pair<String, List<FilePasskey>>> =
        if (!core.unlocked()) emptyList() else core.stores().mapNotNull { store -> runCatching { store.id to core.passkeys(store.id) }.getOrNull() }

    /** Takes the passkey `name` out of the open `store`; the next save writes the file without it. */
    fun removePasskey(store: String, name: String) = core.removePasskey(store, name)

    /**
     * Runs `begin`, which keeps a new passkey in the open store file
     * `store` and saves it in the core, over what the document holds now.
     * A save to write is written only after `persist` kept what the core
     * needs to finish the passkey's ceremony after the app ended, and the
     * core takes the written bytes as its base. Returns what the save came
     * to; anything but [SaveResult.Saved] wrote nothing, and the core took
     * the passkey back out. A store in a repository is refused, since its
     * write waits for a push that may come after the ceremony expired.
     */
    fun savePasskey(store: String, begin: (FileStores, ByteArray) -> SaveOutcome, persist: () -> Unit): SaveResult {
        val file = file(store)
        if (file.git != null) throw MobileException.NotFound()
        val outcome = begin(passkeyStores, documents.read(file.uri))
        outcome.unwritten()?.let { return it }
        val bytes = (outcome as SaveOutcome.Write).bytes
        persist()
        documents.write(file.uri, bytes)
        core.committed(store, bytes)
        return SaveResult.Saved
    }

    /**
     * The open store files a passkey created for another app or site may
     * go to: those the core lets take passkeys, except stores in
     * repositories, whose write waits for a push the caller cannot wait
     * for. Empty while the stores are closed.
     */
    fun passkeyTargets(): List<StoreView> {
        if (!core.unlocked()) return emptyList()
        val repositories = list.all().filter { it.git != null }.map { it.id }.toSet()
        return core.passkeyStores().filter { it.id !in repositories }
    }

    /** The names of the passkeys `store` holds. */
    fun passkeyNames(store: String): Set<String> = core.passkeys(store).map { it.name }.toSet()

    /**
     * The passkeys of `rpId` the caller at `origin` may be offered over
     * the open store files; see [FileStoresInterface.queryPasskeys]. The
     * core answers `Locked` while no store is open.
     */
    fun queryPasskeys(rpId: String, origin: String, allow: List<String>): List<PasskeyOffer> =
        core.queryPasskeys(rpId, origin, allow)

    /** The assertion of passkey `name` of `store` for `request`, as `PublicKeyCredential.toJSON()` writes it. */
    fun assertPasskey(store: String, name: String, request: String, caller: PasskeyCaller, verified: Boolean): String =
        core.assertPasskey(store, name, request, caller, verified)

    /**
     * Creates a passkey for the creation options `options` as `name` in the
     * store file `store` and writes the store, merging a document that
     * changed with the identity of `identities`. Anything but
     * [SaveResult.Saved] wrote nothing, and the core took the passkey back
     * out; once saved, [passkeyRegistration] answers the caller. A store in
     * a repository is refused, as in [savePasskey].
     */
    fun createPasskey(store: String, name: String, options: String, caller: PasskeyCaller, verified: Boolean, identities: Identities?): SaveResult {
        val file = file(store)
        if (file.git != null) throw MobileException.NotFound()
        val current = documents.read(file.uri)
        val outcome = core.createPasskey(store, name, options, caller, verified, current, identities?.let { identityOf(store, it) })
        outcome.unwritten()?.let { return it }
        val bytes = (outcome as SaveOutcome.Write).bytes
        documents.write(file.uri, bytes)
        core.committed(store, bytes)
        return SaveResult.Saved
    }

    /** The registration of the passkey [createPasskey] wrote as `name` in `store`; answered once. */
    fun passkeyRegistration(store: String, name: String): String = core.passkeyRegistration(store, name)

    /**
     * Gives up a document created for a store that was never listed: it is
     * deleted where its provider allows, and its access released. Such a
     * document holds at most the new, empty store, so nothing is lost. A
     * document a listed store file reads is kept with its access, since it
     * holds that store.
     */
    fun abandon(uri: String) {
        if (reads(uri)) return
        try {
            documents.delete(uri)
        } catch (_: Exception) {
            // A provider that refuses keeps an empty or partial document,
            // which no store lists.
        }
        release(uri)
    }

    /**
     * Opens `file` from bytes already read, with whichever identity its
     * file is encrypted to. Returns the commit of a store that waits for a
     * push to a host that answered.
     */
    private fun decrypt(file: StoreFile, read: Fetched.Read, identities: Identities): WaitingPush? {
        val waiting = when (read) {
            is Fetched.Read.Document -> {
                identities.attempt { core.open(file.id, file.label, read.bytes, it) }
                null
            }
            is Fetched.Read.Head -> openHead(file, read.head, identities)
        }
        synchronized(failures) { failures.remove(file.id) }
        synchronized(fetchedRepositories) { fetchedRepositories -= file.id }
        return waiting
    }

    /**
     * Opens the file at a repository's fetched head. A commit an earlier
     * save could not push opens as that save, still pending, and when the
     * branch moved on past its parent, it is merged with the fetched branch
     * now, while the device's key is at hand, for [pushWaiting] to push.
     */
    private fun openHead(file: StoreFile, head: GitHead, identities: Identities): WaitingPush? {
        val unpushed = head.unpushed
        if (unpushed == null) {
            identities.attempt { core.open(file.id, file.label, head.bytes, it) }
        } else {
            identities.attempt { core.restore(file.id, file.label, unpushed.parent, unpushed.bytes, it) }
        }
        record(file.id, reached = !head.offline, waiting = unpushed != null)
        if (unpushed == null || head.offline) return null
        if (unpushed.onHead) return WaitingPush(file.id, merged = null)
        return when (val outcome = core.save(file.id, head.bytes, identityOf(file.id, identities))) {
            is SaveOutcome.Write -> WaitingPush(file.id, merged = head.bytes to outcome.bytes)
            // Conflicts and recipients this phone cannot encrypt to show at
            // the next save, which keeps the commit pending until then.
            else -> null
        }
    }

    /**
     * Opens the store of a repository the person set up from its fetched
     * head and lists it once it opened, so a repository this phone cannot
     * read is never kept.
     */
    fun addRepository(file: StoreFile, identities: Identities, fetched: Fetched = fetch(listOf(file))) {
        val read = fetched.of(file)
        decrypt(file, read, identities)
        val reached = read is Fetched.Read.Head && !read.head.offline
        list.add(if (reached) file.copy(git = file.git?.copy(lastSync = clock())) else file)
        repositoriesChanged()
    }

    /**
     * Opens the repository of `file`, a store in a repository, and fetches
     * its branch with the store's deploy key, trusting `hostKey`. The git
     * library copies the seed before the call returns, so the seed is
     * overwritten right after it.
     */
    private fun openRepository(file: StoreFile, hostKey: String): GitHead {
        val settings = requireNotNull(file.git)
        val seed = (deployKeys ?: throw DeployKeyMissingException()).seed(file.id)
        return try {
            connected(file.id) { git().open(file.id, settings.remote(), SshKeys(seed, hostKey)) }
        } finally {
            seed.fill(0)
        }
    }

    private fun git(): GitStoresInterface = requireNotNull(git) { "no git repositories" }

    /**
     * Runs a call that reaches the host of `store`, noting a host key other
     * than the pinned one. A call that trusted another key and met the
     * pinned one leaves no presented key.
     */
    private fun <T> connected(store: String, call: () -> T): T = try {
        call()
    } catch (error: GitException.HostKeyMismatch) {
        list.update(store) { file ->
            val settings = file.git ?: return@update file
            file.copy(git = settings.copy(presented = error.presented.takeIf { it != settings.hostKey }))
        }
        throw error
    }

    /**
     * Notes that `store` reached its repository just now, or not, and
     * whether a save waits for it. Reaching it means the host presented the
     * pinned key, so a key it presented earlier no longer stops the sync.
     */
    private fun record(store: String, reached: Boolean, waiting: Boolean? = null) = list.update(store) { file ->
        val settings = file.git ?: return@update file
        file.copy(
            git = settings.copy(
                lastSync = if (reached) clock() else settings.lastSync,
                waiting = waiting ?: settings.waiting,
                presented = if (reached) null else settings.presented,
            ),
        )
    }

    private fun file(store: String): StoreFile = list.all().firstOrNull { it.id == store } ?: throw MobileException.NotFound()

    /** The git settings of `store`, which only a store in a repository has. */
    fun repository(store: String): GitSettings? = list.all().firstOrNull { it.id == store }?.git

    /** Fetches the branch of `store` for [sync], before the authentication. */
    fun pullForSync(store: String): ByteArray = pull(store)

    /** Fetches the branch of the open `store`; a fetch either reaches the host or fails. */
    private fun pull(store: String): ByteArray = connected(store) { git().pull(store) }.also { record(store, reached = true) }

    /**
     * Merges the edits of `store` with `pulled`, its branch as fetched
     * before the authentication, reads the branch where the store holds no
     * edits, and only then pushes, without the device's key. A branch that
     * moved on after the fetch needs the key again for its merge, so the
     * push answers [SaveResult.NeedsIdentity] and the edits stay unsaved.
     * Only a store in a repository syncs.
     */
    fun sync(store: String, identities: Identities, pulled: ByteArray): SaveResult {
        val identity = identityOf(store, identities)
        val outcome = core.save(store, pulled, identity)
        when (val unwritten = outcome.unwritten()) {
            is SaveResult.Conflicts, is SaveResult.Unwritable -> return unwritten
            else -> Unit
        }
        val written = (outcome as? SaveOutcome.Write)?.bytes
        core.refresh(store, pulled, identity)
        return saveRepository(store, FileStoreMerge(core, store, identity = null, merged = written?.let { pulled to it }))
    }

    /** Pulls, merges and pushes `store`; for callers outside an authentication window. */
    fun sync(store: String, identities: Identities): SaveResult = sync(store, identities, pullForSync(store))

    /** The key the host of `store` presented instead of the pinned one, if it did. */
    fun presentedKey(store: String): String? = repository(store)?.presented

    /**
     * Takes `presented`, the key the host presented instead of the pinned
     * one, as the host's key, confirmed now, after [fetchTrusting] connected
     * with it. A store that is open keeps its edits; one that is not opens
     * from what that fetch read.
     */
    fun trustPresentedKey(store: String, presented: String, identities: Identities, fetched: Fetched) {
        val read = fetched.of(file(store))
        list.update(store) { file ->
            val settings = file.git ?: return@update file
            file.copy(git = settings.copy(hostKey = presented, hostKeyConfirmed = clock(), presented = null))
        }
        if (core.stores().none { it.id == store }) decrypt(file(store), read, identities)
    }

    /**
     * Leaves no repository of `store` trusting a key the person did not
     * pin, after [fetchTrusting] connected with one and the trust did not
     * finish. An open store reconnects with the pinned key; when that
     * fails, as it does while the host presents the other key, its
     * repository closes, so a save fails instead of connecting trusting
     * that key. A store that is not open closes its repository, and the
     * next unlock fetches it with the pinned key.
     */
    fun untrust(store: String) {
        synchronized(fetchedRepositories) { fetchedRepositories -= store }
        val file = file(store)
        val settings = file.git ?: return
        if (core.stores().none { it.id == store }) return git().close(store)
        runCatching { openRepository(file, settings.hostKey) }.onFailure { git().close(store) }
    }

    /** Fetches with the key the host of `store` presented, then trusts it as [trustPresentedKey] does; for callers outside an authentication window. */
    fun trustPresentedKey(store: String, identities: Identities) {
        val presented = presentedKey(store) ?: return
        trustPresentedKey(store, presented, identities, fetchTrusting(store, presented))
    }

    /**
     * Pushes the waiting saves of every store in a repository and fetches
     * its branch, without the device's key: an open store saves edits whose
     * file did not move on, and a closed one pushes the commit an earlier
     * save left. A merge needs the key and waits for the next save or
     * unlock. Stores whose host presented another key are skipped, and so
     * are stores whose repository a request fetched to open them, which
     * would otherwise lose the repository it holds. Returns whether the job
     * runs again: a host could not be reached, or a store was skipped for
     * such a request.
     */
    fun syncInBackground(): Boolean {
        var unreachable = false
        val open = core.stores().map { it.id }.toSet()
        val fetched = synchronized(fetchedRepositories) { fetchedRepositories.toSet() }
        for (file in list.all()) {
            val settings = file.git ?: continue
            if (settings.presented != null) continue
            if (file.id in fetched) {
                unreachable = true
                continue
            }
            try {
                if (file.id in open) {
                    connected(file.id) { git().save(file.id, FileStoreMerge(core, file.id, null)) }
                    connected(file.id) { git().pull(file.id) }
                    // A commit that needs the device's key for its merge
                    // still waits, as it does for a closed store.
                    record(file.id, reached = true, waiting = git().pending(file.id))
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
        val head = openRepository(file, settings.hostKey)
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
     * Closes `store` and drops it from the list. A store file gives up the
     * access to its document, which stays where it is unless `delete` asks
     * to delete it too; then it is deleted first, and a refused delete
     * leaves the store open and listed. A store in a repository forgets its
     * local repository, with a commit that was never pushed, and its deploy
     * key; the repository on the host stays as it is. Edits that were not
     * written are lost.
     */
    fun remove(store: String, delete: Boolean = false) {
        val file = file(store)
        val repository = file.git != null
        if (repository) {
            git().remove(store)
            deployKeys?.delete(store)
        } else if (delete) {
            documents.delete(file.uri)
        }
        core.close(store)
        synchronized(failures) { failures.remove(store) }
        synchronized(fetchedRepositories) { fetchedRepositories -= store }
        list.remove(store)
        if (repository) repositoriesChanged() else release(file.uri)
    }

    /**
     * Gives up the access to the document at `uri`, such as a chosen one
     * that did not open. The system keeps one grant per document, so it is
     * released only while no listed file reads that document.
     */
    fun release(uri: String) {
        if (!reads(uri)) documents.release(uri)
    }

    /** Whether a listed store file reads the document at `uri`. */
    private fun reads(uri: String) = list.all().any { it.git == null && it.uri == uri }

    /**
     * Gives up the set-up of store `id`, a store in a repository that was
     * never listed: its local repository, fetched before the store failed
     * to open, and its deploy key are deleted. A listed store keeps both.
     * A directory that cannot be deleted stays, as with [forget], so giving
     * up never keeps the set-up or the deploy key.
     */
    fun abandonRepository(id: String) {
        if (list.all().any { it.id == id }) return
        runCatching { git?.remove(id) }
        synchronized(fetchedRepositories) { fetchedRepositories -= id }
        deployKeys?.delete(id)
    }

    /** This phone's recipient in the open `store`, or `null` when the store does not list it. */
    private fun deviceRecipient(store: String): String? = core.recipients(store).firstOrNull { it.device }?.publicKey

    /** This phone's recipient in the open `store`: the recipient of the identity that opened it. */
    fun device(store: String): String? = deviceRecipient(store)

    /** Puts the recipient of `identity` in this phone's place in the open `store`; see [FileStoresInterface.moveDevice]. */
    fun moveDevice(store: String, identity: DecryptionIdentity) = core.moveDevice(store, identity)

    /** Whether `store` lives in a repository and a commit of it waits for a push. */
    fun waiting(store: String): Boolean = repository(store)?.waiting == true

    /**
     * The file of `store` as it is written now: the document read again,
     * or the branch fetched again from the repository's host.
     */
    fun written(store: String): ByteArray {
        val file = file(store)
        return if (file.git == null) documents.read(file.uri) else pull(store)
    }

    /**
     * Drops the edits of `store` that were not written by opening it again
     * from its file; a store that does not open again closes and is
     * remembered as failed, as at an unlock.
     */
    fun discard(store: String, identities: Identities) {
        runCatching { reopen(store, identities) }.onFailure { error ->
            core.close(store)
            synchronized(failures) { failures[store] = FailedFile(file(store), error) }
        }
    }

    /** The identity that opens the file of the open `store`: the one its listed device recipient belongs to. */
    private fun identityOf(store: String, identities: Identities): DecryptionIdentity =
        identities.forRecipient(runCatching { deviceRecipient(store) }.getOrNull())

    /**
     * Moves every open store file still encrypted to the previous
     * identity's recipient to the store-file identity: the core puts its
     * recipient in this phone's place, keeping its name, and a save writes
     * the file to it, merging with the previous identity what another
     * device wrote meanwhile. age encrypts a file to post-quantum or to
     * classic recipients only, so a store that lists other classic
     * recipients stays on the previous one and is returned, with their
     * names. A store holding edits that are not written waits for the next
     * unlock, and so does one whose save fails, which opens again from its
     * file.
     */
    fun moveTo(identities: Identities): FileMove {
        val previous = identities.previous ?: return FileMove(emptyList(), moved = false)
        val old = previous.recipient()
        val blocked = mutableListOf<BlockedStore>()
        var moved = false
        for (view in core.stores()) {
            val store = view.id
            if (deviceRecipient(store) != old || core.edited(store)) continue
            try {
                core.moveDevice(store, identities.fileIdentity)
            } catch (error: MobileException.File) {
                if (error.refusal == FileRefusal.CLASSIC_RECIPIENTS) {
                    blocked += BlockedStore(view.label, core.recipients(store).filterNot { it.device }.map { it.name })
                }
                continue
            }
            moved = true
            val saved = runCatching { save(store, Identities(previous)) }.getOrNull()
            if (saved != SaveResult.Saved && saved != SaveResult.Pending) discard(store, Identities(previous))
        }
        return FileMove(blocked, moved)
    }

    /**
     * Whether every listed store file is open and none of them is still
     * encrypted to the `previous` recipient, so nothing on this phone
     * needs the identity that holds it.
     */
    fun moved(previous: String): Boolean {
        val open = core.stores().map { it.id }.toSet()
        return list.all().all { it.id in open && deviceRecipient(it.id) != previous }
    }

    /** [EntryTransfers.transfer] between two store files. */
    fun transfer(request: TransferRequest): TransferOutcome = core.transfer(request)

    /** [EntryTransfers.finishMove] between two store files. */
    fun finishMove(pending: PendingMove): TransferOutcome = core.finishMove(pending)

    /** [EntryTransfers.readers] of two store files. */
    fun transferReaders(from: StoreRef, to: StoreRef): TransferReaders = core.transferReaders(from, to)

    /**
     * Takes `read`, the file of `store` as [reread] read it before the
     * authentication, as what the store holds; a store with edits keeps
     * them. A store in a repository syncs with it.
     */
    fun refresh(store: String, identities: Identities, read: Reread): SaveResult {
        if (file(store).git != null) return sync(store, identities, read.bytes)
        core.refresh(store, read.bytes, identityOf(store, identities))
        return SaveResult.Saved
    }

    /**
     * Whether the store files `a` and `b` may be one file listed twice, as
     * one document reached through two providers: both are documents or
     * both are in repositories, and their files hold the same bytes now, or
     * one of them cannot be read. age encrypts every save anew, so two
     * files of which one was just written never hold the same bytes.
     */
    fun oneFile(a: String, b: String): Boolean {
        if ((file(a).git == null) != (file(b).git == null)) return false
        return runCatching { written(a).contentEquals(written(b)) }.getOrDefault(true)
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
    override fun hotpCode(store: String, name: String) = core.hotpCode(store, name).takeText()
    override fun previewGoogleCsv(store: String, csv: ByteArray) = core.previewGoogleCsv(store, csv)
    override fun importGoogleCsv(store: String, csv: ByteArray, replace: Boolean) = core.importGoogleCsv(store, csv, replace)
    override fun exportGoogleCsv(store: String) = core.exportGoogleCsv(store)

    /**
     * Reads the document, lets the core encrypt or merge the edits, and
     * writes what it returns. The core takes the written bytes as its new
     * base only once [FileStoresInterface.committed] reports them, so a
     * write that fails leaves the edits pending for the next save.
     */
    override fun save(store: String, identities: Identities?): SaveResult {
        val identity = identities?.let { identityOf(store, it) }
        val file = file(store)
        if (file.git != null) return saveRepository(store, identity)
        val current = documents.read(file.uri)
        return saveDocument(store, file.uri, current, identity) { changed(file.uri, current) }
    }

    /**
     * A store in a repository syncs with the branch [reread] fetched. A
     * store file is read once more after the merge, outside the window, and
     * a document that changed meanwhile is not written over.
     */
    override fun save(store: String, identities: Identities, read: Reread): SaveResult {
        val file = file(store)
        if (file.git != null) return sync(store, identities, read.bytes)
        return saveDocument(store, file.uri, read.bytes, identityOf(store, identities)) { changed(file.uri, read.bytes) }
    }

    /**
     * Whether the document at `uri` no longer holds `read`. One that cannot
     * be read again counts as unchanged, and the write says whether it is
     * still there. Documents offer no write that fails when they changed,
     * so a change between this read and the write is still written over.
     */
    private fun changed(uri: String, read: ByteArray) =
        runCatching { documents.read(uri) }.getOrNull()?.contentEquals(read) == false

    /**
     * Lets the core encrypt or merge the edits of `store` over `current`, and
     * writes what it returns unless the document `moved` meanwhile; a moved
     * document needs a merge, which needs the key.
     */
    private fun saveDocument(store: String, uri: String, current: ByteArray, identity: DecryptionIdentity?, moved: () -> Boolean): SaveResult {
        val outcome = core.save(store, current, identity)
        outcome.unwritten()?.let { return it }
        if (moved()) return SaveResult.NeedsIdentity
        val bytes = (outcome as SaveOutcome.Write).bytes
        documents.write(uri, bytes)
        core.committed(store, bytes)
        return SaveResult.Saved
    }

    /**
     * What a save whose outcome writes nothing came to; `null` for a write,
     * which the caller carries out. A file the core no longer trusts is a
     * refusal, which leaves the edits unsaved.
     */
    private fun SaveOutcome.unwritten(): SaveResult? = when (this) {
        SaveOutcome.Unchanged -> SaveResult.Saved
        SaveOutcome.NeedsIdentity -> SaveResult.NeedsIdentity
        is SaveOutcome.Conflicts -> SaveResult.Conflicts(conflicts)
        is SaveOutcome.Unwritable -> SaveResult.Unwritable(recipient)
        is SaveOutcome.StoreChanged -> throw MobileException.File(FileRefusal.STORE_CHANGED)
        is SaveOutcome.Write -> null
    }

    /**
     * Commits and pushes the edits of a store in a repository. The core
     * takes the bytes as written only once the host accepted the push; a
     * host that cannot be reached leaves the commit on the phone, pending.
     */
    private fun saveRepository(store: String, identity: DecryptionIdentity?): SaveResult =
        saveRepository(store, FileStoreMerge(core, store, identity))

    private fun saveRepository(store: String, merge: FileStoreMerge): SaveResult {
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
    override fun reread(store: String): Reread {
        val file = file(store)
        return Reread(if (file.git == null) documents.read(file.uri) else pull(store))
    }

    /**
     * For a store in a repository, the local repository is then cloned
     * anew, which drops a commit that waits for a push; that reaches the
     * host only after the decryption, outside a hardware key's window.
     */
    override fun reopen(store: String, identities: Identities, read: Reread) {
        val file = file(store)
        identities.attempt { core.open(file.id, file.label, read.bytes, it) }
        synchronized(failures) { failures.remove(file.id) }
        val settings = file.git ?: return
        git().remove(store)
        openRepository(file, settings.hostKey)
        record(store, reached = true, waiting = false)
    }

    /** Rereads and reopens `store`; for callers outside an authentication window. */
    fun reopen(store: String, identities: Identities) = reopen(store, identities, reread(store))

    fun lock() {
        core.lock()
        git?.lock()
        synchronized(failures) { failures.clear() }
        synchronized(fetchedRepositories) { fetchedRepositories.clear() }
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
    override fun reveal(store: String, name: String) = core.reveal(store, name).takeText()
    override fun totp(store: String, name: String) = core.totp(store, name).taken()
    override fun query(request: FillRequest, verifier: DomainVerifier?) = core.query(request, verifier)
    override fun fill(request: FillRequest, store: String, name: String) = core.fill(request, store, name).taken()

    // No organization governs a store file; the managed configuration's
    // own limits are applied by the screens.
    override fun copying(store: String, wanted: Int) = wanted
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
class Vault(
    private val device: () -> DeviceInterface?,
    val files: FileSource,
    private val rotation: FileKeyRotation? = null,
    transfers: EntryTransfers? = null,
) :
    StoreSource by Stores({ listOfNotNull(device()?.let(::DeviceSource), files) }) {

    /** Copies and moves entries between the open stores; [EntryTransfer] says in which steps. */
    val transfers: EntryTransfers = transfers ?: CoreTransfers(device, files)

    /** Why the server device's stores did not open while files did, until the next lock. */
    @Volatile
    var deviceError: Throwable? = null
        private set

    /**
     * How far the last unlock that moved keys got in moving this phone to
     * its current identity, until the next lock; `null` when there was
     * nothing to move.
     */
    @Volatile
    var keyMove: KeyMove? = null
        private set

    /**
     * How far the last run of the store-file key rotation got, until the
     * next lock; `null` when no rotation ran.
     */
    @Volatile
    var keyRotation: RotationStatus? = null
        private set

    /** The editor of `store`, or `null` for a store no editable source lists, such as a server's. */
    fun editor(store: String): StoreEditor? = files.takeIf { source -> source.stores().any { it.id == store } }

    /** The writer of `store`, or `null` for a store the open server device does not list. */
    fun writer(store: String): SecretWriter? =
        device()?.takeIf { it.unlocked() }?.let(::DeviceSource)?.takeIf { source -> source.stores().any { it.id == store } }

    /**
     * What `store` allows on this phone, as the core's [StoreView.writable]
     * says before any write: a store file that lists a recipient this phone
     * cannot encrypt to is read-only and names it, and a server's store
     * takes no writes from the offline copy, from a release older than the
     * organization requires, or without a writer grant. Reads the device,
     * so it runs inside a request or while none runs.
     */
    fun edits(store: String): Edits {
        files.stores().firstOrNull { it.id == store }?.let { view ->
            return if (view.writable) Edits.Allowed else Edits.ReadOnly(files.unwritable(store).orEmpty())
        }
        val view = device()?.takeIf { it.unlocked() }?.stores()?.firstOrNull { it.id == store } ?: return Edits.None
        val outdated = if (view.writable) null else device()?.policy()?.takeIf { it.outdated }?.minClientVersion
        return serverEdits(offline(), view.writable, outdated)
    }

    /** Whether the policy in force lets values leave the server's stores for a store file. */
    fun exportAllowed(): Boolean = device()?.policy()?.exportAllowed != false

    /** Whether the server device is signed in and joined an organization, so an unlock opens its stores. */
    fun deviceJoined(): Boolean = device()?.let { it.signedIn() && it.organization() != null } == true

    /** Whether the server device's stores are open from its offline copy. */
    fun offline(): Boolean = device()?.let { it.unlocked() && it.offline() } == true

    /** Reads what opening the stores needs before the authentication; see [FileSource.fetch]. */
    fun fetch(): Fetched = files.fetch()

    /**
     * Opens the store files from what [fetch] read, then the stores of a
     * device that joined its organization, and only then pushes the
     * commits that wait. A hardware key agrees only for a short window
     * after authentication, so no decryption of a file `fetched` holds
     * waits on a git host; before the last one, the device's own unlock is
     * the only network call in that window. Fails only when nothing opened:
     * with the device's error, a file's error, [MobileException.NotSignedIn]
     * for a device whose session ended, or [NothingOpenedException].
     * An unlock of the app's own screen also runs the store-file key
     * rotation in progress, proving the files `fetched` read right after
     * they opened; see [FileKeyRotation].
     */
    fun open(identities: Identities, fetched: Fetched) {
        val waiting = files.open(identities, fetched)
        deviceError = null
        keyMove = null
        keyRotation = null
        if (identities.move) runCatching { rotation?.proveFetched(identities, fetched) }
        val device = device()
        val joined = device?.takeIf { deviceJoined() }
        if (joined != null) {
            // Changing the device's recipient needs no key, only the
            // network, so a failure leaves it for the next unlock. The
            // caller saves the device state the change wrote.
            if (identities.move) runCatching { identities.moveDevice(joined) }
            try {
                identities.unlock(joined)
            } catch (error: Exception) {
                if (!files.unlocked()) throw error
                deviceError = error
            }
        }
        if (!files.unlocked() && joined?.unlocked() != true) {
            files.failed().firstOrNull()?.let { throw it.error }
            if (device != null && !device.signedIn()) throw MobileException.NotSignedIn()
            throw NothingOpenedException()
        }
        files.pushWaiting(waiting)
        if (identities.move) keyMove = move(identities, joined)
        if (identities.move) rotate(identities)
    }

    /**
     * Runs the store-file key rotation in progress over the open store
     * files; see [FileKeyRotation]. A run that fails keeps its state for
     * the next one, and the status carries the error.
     */
    fun rotate(identities: Identities) {
        keyRotation = try {
            rotation?.run(identities, files)
        } catch (error: Exception) {
            RotationStatus(done = false, waiting = files.listed().map { it.label }, problem = error)
        }
    }

    /**
     * Moves the store files to the current identity and reports how far
     * the move of this phone got; see [KeyMove]. The server device has
     * moved once its recipient is the current one and no store it may read
     * still has keys wrapped to the previous one alone; the files have
     * moved once an unlock opened every one of them with the current
     * identity.
     */
    private fun move(identities: Identities, joined: DeviceInterface?): KeyMove? {
        val previous = identities.previous ?: return null
        val files = files.moveTo(identities)
        val recipient = joined?.recipient()
        val moved = joined != null && joined.unlocked() && recipient == identities.current.recipient()
        val keysMoved = moved && joined.keysMoved()
        return KeyMove(
            files.blocked,
            serverWaiting = moved && !keysMoved,
            // A file written to the current recipient now proves it opens
            // with the current identity only once a later unlock opens it.
            done = (joined == null || keysMoved) && !files.moved && this.files.moved(previous.recipient()),
            deviceRecipient = recipient,
        )
    }

    /** Reads and opens every store; for callers outside an authentication window. */
    fun open(identities: Identities) = open(identities, fetch())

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
        keyMove = null
        keyRotation = null
    }

    fun forget() {
        files.forget()
        deviceError = null
    }

    /**
     * Forgets what [forget] forgets and the repository set-up `pending`
     * keeps, with the local repository and the deploy key of its store.
     */
    fun forget(pending: PendingRepositories) {
        pending.load()?.let { files.abandonRepository(it.id) }
        forget()
        pending.clear()
    }
}

/**
 * How far an unlock got in moving this phone from its previous, classic
 * identity to its current one: the store files [blocked] by other classic
 * recipients, whether server stores still wait for an admin's client to
 * give them keys wrapped to the current recipient ([serverWaiting]),
 * whether nothing needs the previous identity any more ([done]), and the
 * server device's recipient after the move, if there is a device that
 * joined its organization.
 */
data class KeyMove(val blocked: List<BlockedStore>, val serverWaiting: Boolean, val done: Boolean, val deviceRecipient: String? = null)

/**
 * What opening store files needs, read before the authentication: each
 * document's bytes or each repository's fetched head, or why reading
 * failed, by store id.
 */
class Fetched(internal val reads: Map<String, Result<Read>>) {
    sealed interface Read {
        class Document(val bytes: ByteArray) : Read
        class Head(val head: GitHead) : Read
    }

    operator fun plus(other: Fetched) = Fetched(reads + other.reads)

    companion object {
        val NOTHING = Fetched(emptyMap())
    }
}
