// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PendingMove
import wtf.metio.pasejo.core.StoreRef
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TransferEntry
import wtf.metio.pasejo.core.TransferMode
import wtf.metio.pasejo.core.TransferOutcome
import wtf.metio.pasejo.core.TransferReaders
import wtf.metio.pasejo.core.TransferRefusal
import wtf.metio.pasejo.core.TransferRequest

/** The core's cross-store calls. */
interface EntryTransfers {
    fun transfer(request: TransferRequest): TransferOutcome
    fun finishMove(pending: PendingMove): TransferOutcome
    fun readers(from: StoreRef, to: StoreRef): TransferReaders
}

/** Two store files go to the core's store files, which need no device; anything else goes to the device. */
class CoreTransfers(private val device: () -> DeviceInterface?, private val files: FileSource) : EntryTransfers {
    private fun server(): DeviceInterface = device() ?: throw MobileException.Transfer(TransferRefusal.NeedsDevice)

    override fun transfer(request: TransferRequest): TransferOutcome =
        if (request.from is StoreRef.File && request.to is StoreRef.File) files.transfer(request) else server().transfer(files.passkeyStores, request)

    override fun finishMove(pending: PendingMove): TransferOutcome =
        if (pending.from is StoreRef.File) files.finishMove(pending) else server().finishMove(files.passkeyStores, pending)

    override fun readers(from: StoreRef, to: StoreRef): TransferReaders =
        if (from is StoreRef.File && to is StoreRef.File) files.transferReaders(from, to) else server().transferReaders(files.passkeyStores, from, to)
}

/** Why an open store is shown as a target that cannot be chosen. */
enum class TargetRefusal {
    /** The policy forbids exports, which a copy from a server's store into a store file is. */
    EXPORT_FORBIDDEN,

    /** The entry counts codes, which this phone cannot produce from a server's store. */
    HOTP_ON_SERVER,

    /** The store file holds edits that are not written, or a commit that waits for its push. */
    UNSAVED,
}

/** An open store an entry may go to, with why it cannot be chosen now, if so. */
data class TransferTarget(val store: StoreView, val refusal: TargetRefusal?)

/** The chosen target cannot take the entry any more; [refusal] is `null` for a store that is no target at all by now. */
class TargetRefusedException(val refusal: TargetRefusal?) : Exception()

/**
 * What the check before the first write found, for the person to confirm:
 * the [kinds] that go to [newName] of [target], those of them the target
 * already holds there ([taken]), and a kind it holds there that the source
 * does not have ([beside]). [readers] are the target's, or
 * [readersProblem] says why they are unknown. [hotp] says that the entry
 * counts codes, [file] that the target is a store file, and [repository]
 * that it lives in a git repository. With [again], a move only has to be finished, since the
 * target already holds every kind; [differs] says that finishing it found
 * other values there.
 */
data class TransferCheck(
    val target: String,
    val newName: String,
    val kinds: Set<TransferEntry>,
    val taken: Set<TransferEntry>,
    val beside: Set<TransferEntry>,
    val readers: TransferReaders?,
    val readersProblem: String?,
    val hotp: Boolean,
    val file: Boolean,
    val repository: Boolean,
    val again: Boolean = false,
    val differs: Boolean = false,
) {
    /** Whether going on replaces something in the target, which the person confirms on its own. */
    val replaces: Boolean get() = taken.isNotEmpty() && !again
}

/** One confirmed transfer; [overwrite] names the kinds whose replacement the person confirmed. */
data class TransferJob(
    val source: String,
    val name: String,
    val target: String,
    val newName: String,
    val mode: TransferMode,
    val kinds: Set<TransferEntry>,
    val overwrite: Set<TransferEntry> = emptySet(),
)

/**
 * The writes into a store file's edits: the moves to finish once they are
 * saved. After a [failure] the edits hold nothing of the entry any more
 * and a save clears them.
 */
class FileWrite(val pending: List<PendingMove>, val failure: Exception? = null)

/**
 * The commits to a server's store: the kinds the target took and those the
 * source gave up, with the [failure] that stopped the rest.
 */
class ServerWrite(val written: Set<TransferEntry>, val removed: Set<TransferEntry>, val failure: Exception? = null)

/** What finishing a move into a store file came to. */
sealed interface MoveFinish {
    /** The target's commit waits for its push, so the source keeps the entry. */
    data object Waiting : MoveFinish

    /** Both stores read the same file, or that could not be ruled out, so the source keeps the entry. */
    data object OneFile : MoveFinish

    /** The target holds other values than the source, which keeps the entry. */
    data object Differs : MoveFinish

    /** The source gave up the kinds [removed]; a [failure] stopped the rest. */
    class Removed(val removed: Set<TransferEntry>, val failure: Exception?) : MoveFinish
}

/** The kinds of entries `name` has in this store. */
fun StoreView.kinds(name: String): Set<TransferEntry> = buildSet {
    if (name in secrets) add(TransferEntry.SECRET)
    if (name in otp) add(TransferEntry.ONE_TIME_PASSWORD)
}

/**
 * The steps of copying or moving a name's secret and one-time password to
 * another open store of [vault]. The secret is written before the one-time
 * password and removed after it, so a source that lost only one kind still
 * holds the login. A move removes nothing before the target is known to
 * hold every kind. Except for [targets] the steps run inside a request.
 */
class EntryTransfer(private val vault: Vault) {
    private val files = vault.files
    private val transfers = vault.transfers

    private fun isFile(store: String) = vault.editor(store) != null

    private fun ref(store: String): StoreRef = if (isFile(store)) StoreRef.File(store) else StoreRef.Server(store)

    /** Whether the one-time password `name` of `source` counts codes; a server's store does not tell. */
    private fun counts(source: StoreView, name: String) = name in source.otp && isFile(source.id) && files.hotpEntry(source.id, name)

    /**
     * The open stores `name` of `source` may go to: every other store the
     * phone can write, except a second listing of the source's own file in
     * a git repository. Reads the device, so it runs inside a request or
     * while none runs.
     */
    fun targets(source: StoreView, name: String, mode: TransferMode): List<TransferTarget> {
        val fromFile = isFile(source.id)
        val repository = files.repository(source.id)
        val counts = counts(source, name)
        return vault.stores()
            .filter { it.id != source.id && vault.edits(it.id).writable }
            .filterNot { target -> repository != null && files.repository(target.id)?.sameFile(repository) == true }
            .map { target ->
                val toFile = isFile(target.id)
                val refusal = when {
                    toFile && !fromFile && !vault.exportAllowed() -> TargetRefusal.EXPORT_FORBIDDEN
                    !toFile && counts && mode == TransferMode.MOVE -> TargetRefusal.HOTP_ON_SERVER
                    toFile && (files.edited(target.id) || files.waiting(target.id)) -> TargetRefusal.UNSAVED
                    else -> null
                }
                TransferTarget(target, refusal)
            }
    }

    /**
     * Checks `job` before its first write. Fails when the source no longer
     * holds exactly its kinds, when a move's source cannot give them up,
     * and when the target cannot be chosen. A server's value is proven
     * readable only by reading it, which the server records, so that is
     * left to the write. `describe` words why the readers are unknown.
     */
    fun check(job: TransferJob, describe: (Throwable) -> String): TransferCheck {
        val newName = job.newName.trim()
        if (newName.isEmpty()) throw MobileException.Transfer(TransferRefusal.NameMissing)
        val source = vault.stores().firstOrNull { it.id == job.source }
        if (source == null || job.kinds.isEmpty() || source.kinds(job.name) != job.kinds) throw MobileException.NotFound()
        if (job.mode == TransferMode.MOVE) {
            if (!vault.edits(source.id).writable) throw MobileException.File(FileRefusal.READ_ONLY)
            if (isFile(source.id) && files.edited(source.id)) throw MobileException.File(FileRefusal.SAVE_NOT_WRITTEN)
        }
        val target = targets(source, job.name, job.mode).firstOrNull { it.store.id == job.target }
        if (target == null || target.refusal != null) throw TargetRefusedException(target?.refusal)
        val held = target.store.kinds(newName)
        val readers = runCatching { transfers.readers(ref(job.source), ref(job.target)) }
        return TransferCheck(
            target = job.target,
            newName = newName,
            kinds = job.kinds,
            taken = held intersect job.kinds,
            beside = held - job.kinds,
            readers = readers.getOrNull(),
            readersProblem = readers.exceptionOrNull()?.let(describe),
            hotp = counts(source, job.name),
            file = isFile(job.target),
            repository = files.repository(job.target) != null,
            again = job.mode == TransferMode.MOVE && isFile(job.target) && held.containsAll(job.kinds),
        )
    }

    /** The kinds of `job` in the order they are written. */
    private fun order(job: TransferJob) = listOf(TransferEntry.SECRET, TransferEntry.ONE_TIME_PASSWORD).filter { it in job.kinds }

    private fun send(job: TransferJob, kind: TransferEntry, mode: TransferMode = job.mode, overwrite: Boolean = kind in job.overwrite) =
        transfers.transfer(TransferRequest(ref(job.source), job.name, ref(job.target), job.newName, kind, mode, overwrite))

    /**
     * Writes every kind of `job` into the edits of its target, a store
     * file. When the first kind is refused, nothing changed and the refusal
     * is thrown. When the second one is, the first, always the secret, is
     * taken back out, or gets the value back that it replaced.
     */
    fun intoFile(job: TransferJob): FileWrite {
        val replaced = if (TransferEntry.SECRET in job.overwrite) files.reveal(job.target, job.newName) else null
        val pending = mutableListOf<PendingMove>()
        for ((index, kind) in order(job).withIndex()) {
            try {
                (send(job, kind) as? TransferOutcome.SaveTarget)?.let { pending += it.pending }
            } catch (error: Exception) {
                if (index == 0) throw error
                if (replaced == null) files.removeSecret(job.target, job.newName) else files.setSecret(job.target, job.newName, replaced)
                return FileWrite(emptyList(), error)
            }
        }
        return FileWrite(pending)
    }

    /**
     * Commits every kind of `job` to its target, a server's store. A move
     * of one kind removes it from the source at once. A move of both copies
     * them first and then moves each over its copy: a change another device
     * made in between fails that commit, and the source keeps the kind. A
     * refusal before anything was committed is thrown.
     */
    fun intoServer(job: TransferJob): ServerWrite {
        val kinds = order(job)
        if (job.mode == TransferMode.MOVE && kinds.size == 1) {
            return try {
                send(job, kinds.single())
                ServerWrite(job.kinds, job.kinds)
            } catch (error: MobileException.Transfer) {
                if (error.refusal !is TransferRefusal.SourceKept) throw error
                ServerWrite(job.kinds, emptySet(), error)
            }
        }
        val written = mutableSetOf<TransferEntry>()
        for (kind in kinds) {
            try {
                send(job, kind, TransferMode.COPY)
            } catch (error: Exception) {
                if (written.isEmpty()) throw error
                return ServerWrite(written, emptySet(), error)
            }
            written += kind
        }
        if (job.mode == TransferMode.COPY) return ServerWrite(written, emptySet())
        val (removed, failure) = removing(kinds) { send(job, it, TransferMode.MOVE, overwrite = true) }
        return ServerWrite(written, removed, failure)
    }

    /**
     * Finishes a move whose target, a store file, was just saved. The
     * source gives up nothing while the target's commit waits for its push
     * or while both stores may be one file listed twice.
     */
    fun finish(job: TransferJob, pending: List<PendingMove>): MoveFinish {
        if (files.waiting(job.target)) return MoveFinish.Waiting
        if (oneFile(job)) return MoveFinish.OneFile
        val (removed, failure) = removing(pending.map { it.entry }) { kind -> transfers.finishMove(pending.first { it.entry == kind }) }
        return MoveFinish.Removed(removed, failure)
    }

    /**
     * Finishes a move whose target already holds every kind, without
     * writing to the target. The target is first read again from `read`,
     * since the core compares with the file as it last read it, which
     * another device may have changed. Values that differ remove nothing.
     */
    fun again(job: TransferJob, identities: Identities, read: Reread): MoveFinish {
        if (files.refresh(job.target, identities, read) != SaveResult.Saved) throw MobileException.File(FileRefusal.SAVE_NOT_WRITTEN)
        if (oneFile(job)) return MoveFinish.OneFile
        val kinds = order(job)
        if (kinds.size > 1 && !sameSecret(job)) return MoveFinish.Differs
        val (removed, failure) = removing(kinds) {
            transfers.finishMove(PendingMove(ref(job.source), job.name, job.target, job.newName, it))
        }
        val differs = removed.isEmpty() && (failure as? MobileException.Transfer)?.refusal is TransferRefusal.TargetNotSaved
        return if (differs) MoveFinish.Differs else MoveFinish.Removed(removed, failure)
    }

    /** Whether the target holds the source's secret; one it no longer has counts as another value. */
    private fun sameSecret(job: TransferJob): Boolean {
        val target = try {
            files.reveal(job.target, job.newName)
        } catch (_: MobileException.NotFound) {
            return false
        }
        return vault.reveal(job.source, job.name) == target
    }

    private fun oneFile(job: TransferJob) = isFile(job.source) && files.oneFile(job.source, job.target)

    /** Takes `kinds` out of the source with `remove`, the last written first, until one fails. */
    private fun removing(kinds: List<TransferEntry>, remove: (TransferEntry) -> Unit): Pair<Set<TransferEntry>, Exception?> {
        val removed = mutableSetOf<TransferEntry>()
        for (kind in kinds.reversed()) {
            try {
                remove(kind)
            } catch (error: Exception) {
                return removed to error
            }
            removed += kind
        }
        return removed to null
    }
}
