// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.FileStores

/** How long a store-file key serves before an unlock replaces it. */
const val ROTATION_INTERVAL_DAYS = 365L

/** [ROTATION_INTERVAL_DAYS] in milliseconds. */
const val ROTATION_INTERVAL_MILLIS = ROTATION_INTERVAL_DAYS * 24 * 60 * 60 * 1000

/** The phases of a store-file key rotation; see [FileKeyRotation]. */
enum class RotationPhase {
    /** Store files gain the new recipient and prove it opens them. */
    ADDING,

    /** Store files drop the old recipient. */
    REMOVING,

    /** No store file lists the old recipient; its key goes. */
    RETIRING,
}

/**
 * A rotation of the store-file key in progress: the [generation] and
 * [recipient] of the new key, the [oldGeneration] and [oldRecipient] of
 * the key it replaces, where generation 0 is the device's own identity,
 * and the stores whose file, as written, opened with the new key.
 */
data class Rotation(
    val phase: RotationPhase,
    val generation: Int,
    val recipient: String,
    val oldGeneration: Int,
    val oldRecipient: String,
    val proven: Set<String> = emptySet(),
)

/**
 * What the store-file key keeps beside the device keys in `dir`: which
 * generation encrypts the store files, the rotation in progress, a
 * rotation the person asked for, and when the last one finished. Every
 * file is replaced in one rename, so a crash leaves the old or the new
 * content whole.
 */
class FileKeyState(
    private val dir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val interval: Long = ROTATION_INTERVAL_MILLIS,
) {
    private val currentFile = File(dir, "filekey.current")
    private val rotationFile = File(dir, "filekey.rotation")
    private val requestFile = File(dir, "filekey.request")
    private val rotatedFile = File(dir, "filekey.rotated")

    /** The generation of the key the store files are encrypted to; 0 while that is the device's own identity. */
    val generation: Int
        get() = currentFile.takeIf(File::exists)?.readText()?.trim()?.toInt() ?: 0

    /** The rotation in progress, or `null`. */
    val rotation: Rotation?
        get() = rotationFile.takeIf(File::exists)?.readText()?.let(::parse)

    /** Whether the person asked for a rotation that has not started yet. */
    val requested: Boolean
        get() = requestFile.exists()

    /** Asks the next unlock of the app's own screen to start a rotation. */
    fun request() {
        dir.mkdirs()
        requestFile.writeText("")
    }

    /**
     * Whether an unlock starts a rotation now: none is in progress, and the
     * person asked for one or the interval passed since the last one, or
     * since `created`, the time the keys were made, before the first.
     * Without either time nothing is due.
     */
    fun due(created: Long?): Boolean {
        if (rotationFile.exists()) return false
        if (requested) return true
        val since = rotatedFile.takeIf(File::exists)?.readText()?.trim()?.toLongOrNull() ?: created ?: return false
        return clock() - since >= interval
    }

    /** Records `rotation` as started, which answers a request. */
    fun started(rotation: Rotation) {
        save(rotation)
        requestFile.delete()
    }

    fun save(rotation: Rotation) = replace(rotationFile, format(rotation))

    /** Makes the rotation's new key the one the store files are encrypted to. */
    fun promote(rotation: Rotation) = replace(currentFile, rotation.generation.toString())

    /** Ends the rotation in progress and starts the interval to the next one. */
    fun finished() {
        replace(rotatedFile, clock().toString())
        rotationFile.delete()
    }

    /** Forgets everything, as when the keys are deleted. */
    fun clear() {
        for (file in listOf(currentFile, rotationFile, requestFile, rotatedFile)) file.delete()
    }

    private fun replace(file: File, text: String) {
        dir.mkdirs()
        val written = File(dir, "${file.name}.new")
        written.writeText(text)
        if (!written.renameTo(file)) {
            written.delete()
            throw IOException("${file.name} could not be replaced")
        }
    }

    private companion object {
        fun format(rotation: Rotation): String = JSONObject()
            .put("phase", rotation.phase.name)
            .put("generation", rotation.generation)
            .put("recipient", rotation.recipient)
            .put("oldGeneration", rotation.oldGeneration)
            .put("oldRecipient", rotation.oldRecipient)
            .put("proven", JSONArray(rotation.proven.sorted()))
            .toString()

        fun parse(text: String): Rotation {
            val json = JSONObject(text)
            val proven = json.getJSONArray("proven")
            return Rotation(
                RotationPhase.valueOf(json.getString("phase")),
                json.getInt("generation"),
                json.getString("recipient"),
                json.getInt("oldGeneration"),
                json.getString("oldRecipient"),
                (0 until proven.length()).map(proven::getString).toSet(),
            )
        }
    }
}

/**
 * How far a rotation got: [done] once the old key is gone, otherwise the
 * labels of the store files it [waiting] for: a file that did not open,
 * holds edits that are not written, lists a recipient this phone cannot
 * encrypt to, waits for its repository, or whose written file did not
 * open with the new key yet, and the [problem] that ended a run early.
 */
data class RotationStatus(val done: Boolean, val waiting: List<String> = emptyList(), val problem: Throwable? = null)

/**
 * Moves the store files from the store-file key to a new one, adding
 * before removing, so no file is ever encrypted to a key this phone has
 * not proven to hold. Per listed file:
 *
 * 1. a file that lists the old recipient gains the new one, under the old
 *    entry's name, and is saved;
 * 2. its file as written, the document read again or the branch fetched
 *    again, must open with the new identity;
 * 3. once every file passed both, each drops the old recipient (the core
 *    moves this phone's entry to the new key) and is saved again;
 * 4. once no listed file lists the old recipient and none waits for its
 *    repository, the new key becomes the store-file key and `retire`
 *    deletes the old one, unless it is the device's own identity.
 *
 * Each step reads the file's recipients first and the phase and the
 * proven files are kept in [FileKeyState] before the next step, so a run
 * that ends anywhere, by a crash, a cancelled prompt or a host that cannot
 * be reached, resumes at the next run without repeating or skipping a
 * step. A file that holds edits, cannot be written or waits for a push
 * waits for the next run, and so does the step after it.
 */
class FileKeyRotation(
    private val state: FileKeyState,
    private val retire: (generation: Int) -> Unit,
    private val opens: (ByteArray, DecryptionIdentity) -> Boolean = ::opensWith,
) {
    /**
     * Records which files, as `fetched` read them before the unlock, open
     * with the rotation's new identity. It runs right after the files
     * opened, so the hardware tier's new key agrees within the window of
     * the unlock's authentication.
     */
    fun proveFetched(identities: Identities, fetched: Fetched) {
        val rotation = state.rotation ?: return
        val fresh = identities.rotating?.takeIf { it.recipient() == rotation.recipient } ?: return
        val proven = rotation.proven.toMutableSet()
        for ((store, read) in fetched.reads) {
            if (store in proven) continue
            val bytes = when (val value = read.getOrNull()) {
                is Fetched.Read.Document -> value.bytes
                is Fetched.Read.Head -> value.head.bytes
                null -> continue
            }
            if (opens(bytes, fresh)) proven += store
        }
        if (proven != rotation.proven) state.save(rotation.copy(proven = proven))
    }

    /** Runs the rotation in progress over the open store files of `files`; `null` when none is in progress. */
    fun run(identities: Identities, files: FileSource): RotationStatus? {
        var rotation = state.rotation ?: return null
        if (rotation.phase == RotationPhase.RETIRING) return finish(rotation)
        val fresh = identities.rotating?.takeIf { it.recipient() == rotation.recipient }
            ?: return RotationStatus(done = false, waiting = files.listed().map { it.label })
        while (true) {
            val (next, waiting) = pass(rotation, identities, fresh, files)
            rotation = next
            if (waiting.isNotEmpty()) return RotationStatus(done = false, waiting = waiting)
            rotation = when (rotation.phase) {
                RotationPhase.ADDING -> rotation.copy(phase = RotationPhase.REMOVING).also(state::save)
                else -> return finish(rotation.copy(phase = RotationPhase.RETIRING).also(state::save))
            }
        }
    }

    /**
     * One pass over the listed files in the current phase; returns the
     * rotation as the pass left it and the labels of the files that wait.
     */
    private fun pass(start: Rotation, identities: Identities, fresh: DecryptionIdentity, files: FileSource): Pair<Rotation, List<String>> {
        var rotation = start
        val open = files.stores().map { it.id }.toSet()
        val waiting = mutableListOf<String>()
        for (file in files.listed()) {
            val store = file.id
            if (store !in open) {
                waiting += file.label
                continue
            }
            val keys = files.recipients(store).map { it.publicKey }
            if (rotation.recipient !in keys && store in rotation.proven) {
                rotation = rotation.copy(proven = rotation.proven - store).also(state::save)
            }
            if (rotation.oldRecipient !in keys) {
                // Moved already, or not encrypted to the store-file key.
                if (files.waiting(store)) waiting += file.label
                continue
            }
            if (files.edited(store) || files.unwritable(store) != null || files.waiting(store)) {
                waiting += file.label
                continue
            }
            if (rotation.recipient !in keys && !add(files, store, rotation, identities)) {
                waiting += file.label
                continue
            }
            if (store !in rotation.proven) {
                if (!prove(files, store, fresh)) {
                    waiting += file.label
                    continue
                }
                rotation = rotation.copy(proven = rotation.proven + store).also(state::save)
            }
            if (rotation.phase == RotationPhase.REMOVING && !remove(files, store, rotation, fresh, identities)) {
                waiting += file.label
            }
        }
        return rotation to waiting
    }

    /** Adds the new recipient under the name of the old one and saves; `false` when the save did not reach the file. */
    private fun add(files: FileSource, store: String, rotation: Rotation, identities: Identities): Boolean {
        val name = files.recipients(store).first { it.publicKey == rotation.oldRecipient }.name
        return edit(files, store, identities) { files.addRecipient(store, name, rotation.recipient) }
    }

    /**
     * Drops the old recipient and saves. Where this phone's entry is the
     * old one, the core moves it to the new key, which the store lists
     * already, so the entry goes; a store opened with the new identity
     * removes the old entry as any other recipient.
     */
    private fun remove(files: FileSource, store: String, rotation: Rotation, fresh: DecryptionIdentity, identities: Identities): Boolean =
        edit(files, store, identities) {
            if (files.device(store) == rotation.oldRecipient) files.moveDevice(store, fresh) else files.removeRecipient(store, rotation.oldRecipient)
        }

    /**
     * Runs `change` and saves. A save that waits for its repository keeps
     * the commit for the background sync; any other failure opens the
     * store again from its file, dropping the change.
     */
    private fun edit(files: FileSource, store: String, identities: Identities, change: () -> Unit): Boolean {
        val saved = runCatching {
            change()
            files.save(store, identities)
        }.getOrNull()
        if (saved == SaveResult.Saved) return true
        if (saved != SaveResult.Pending && files.edited(store)) files.discard(store, identities)
        return false
    }

    /** Whether the file of `store` as written now opens with the new identity. */
    private fun prove(files: FileSource, store: String, fresh: DecryptionIdentity): Boolean {
        val written = runCatching { files.written(store) }.getOrNull() ?: return false
        return runCatching { opens(written, fresh) }.getOrDefault(false)
    }

    private fun finish(rotation: Rotation): RotationStatus {
        state.promote(rotation)
        retire(rotation.oldGeneration)
        state.finished()
        return RotationStatus(done = true)
    }

    companion object {
        /** Whether `bytes`, a store file, open with `identity`, in a core of their own that is closed again. */
        fun opensWith(bytes: ByteArray, identity: DecryptionIdentity): Boolean {
            val scratch = FileStores()
            return try {
                scratch.open("proof", "proof", bytes, identity)
                true
            } catch (_: Exception) {
                false
            } finally {
                scratch.lock()
            }
        }
    }
}
