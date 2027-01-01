// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import java.security.MessageDigest
import java.util.Base64
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FileRefusal
import wtf.metio.pasejo.core.FileStoresInterface
import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.git.GitException
import wtf.metio.pasejo.git.GitRemote
import wtf.metio.pasejo.git.MergeOutcome
import wtf.metio.pasejo.git.StoreMerge

/**
 * Where a git-backed store file lives and how the phone recognizes its
 * host: the repository, its branch and the file's path in it, the public
 * half of the store's deploy key, and the host key the person confirmed
 * on [hostKeyConfirmed] (milliseconds since the epoch). [lastSync] is the
 * last time the phone reached the repository, [waiting] whether a save
 * waits to be pushed, and [presented] the key the host presented instead
 * of the pinned one, which stops every sync until the person confirms it.
 */
data class GitSettings(
    val url: String,
    val branch: String,
    val path: String,
    val publicKey: String,
    val hostKey: String,
    val hostKeyConfirmed: Long,
    val lastSync: Long? = null,
    val waiting: Boolean = false,
    val presented: String? = null,
) {
    fun remote() = GitRemote(url, branch, path)

    /**
     * Whether `other` names the same file of the same branch. An address
     * counts by its host, port and repository path, whatever its user or
     * form. On a plain SSH host `ssh://host/a` and `host:a` can name two
     * directories; such a pair counts as the same file too.
     */
    fun sameFile(other: GitSettings): Boolean =
        address(url) == address(other.url) && branch == other.branch && path.removePrefix("./") == other.path.removePrefix("./")

    private companion object {
        const val SCHEME = "ssh://"

        /** The host in lower case, the port and the repository path of an SSH address in either form. */
        fun address(url: String): Triple<String, String, String> {
            val address = url.trim()
            val uri = address.startsWith(SCHEME, ignoreCase = true)
            val rest = if (uri) address.drop(SCHEME.length) else address
            // The path follows the first slash of a URL and the first colon
            // of the short form, whose host may be a bracketed IPv6 address.
            val separator = if (uri) '/' else ':'
            val bracket = if ('[' in rest.substringBefore(separator)) rest.indexOf(']').coerceAtLeast(0) else 0
            val end = rest.indexOf(separator, bracket).let { if (it < 0) rest.length else it }
            val authority = rest.take(end).substringAfterLast('@')
            val colon = authority.lastIndexOf(':').takeIf { uri && it > authority.lastIndexOf(']') }
            val host = if (colon == null) authority else authority.take(colon)
            val port = if (colon == null) "" else authority.drop(colon + 1)
            val path = rest.drop(end + 1).trim('/').removeSuffix(".git")
            return Triple(host.lowercase(), port.ifEmpty { "22" }, path)
        }
    }
}

/**
 * A store being added from a git repository, kept across restarts so the
 * deploy key the person already added is never lost: what was typed, the
 * deploy key's public half, and the host key once fetched, with the time
 * the person confirmed it.
 */
data class PendingRepository(
    val id: String,
    val label: String,
    val url: String,
    val branch: String,
    val path: String,
    val publicKey: String,
    val hostKey: String? = null,
    val hostKeyConfirmed: Long? = null,
)

/** The store being added from a git repository, if any. */
interface PendingRepositories {
    fun load(): PendingRepository?
    fun save(pending: PendingRepository)
    fun clear()
}

/**
 * The seeds of the stores' Ed25519 deploy keys, one per git-backed store,
 * since a git host accepts a deploy key on one repository only.
 */
interface DeployKeys {
    /** Creates a random 32-byte seed for `store`, keeps it and returns it. */
    fun create(store: String): ByteArray

    /**
     * The seed of `store`; the caller overwrites it once used. Fails with
     * [DeployKeyMissingException] when the seed or the key sealing it is gone.
     */
    fun seed(store: String): ByteArray

    /** Deletes the seed of `store`; a store without one needs nothing. */
    fun delete(store: String)
}

/** A store's deploy key is gone from this phone, so the store neither opens nor syncs until it is added again. */
class DeployKeyMissingException : Exception()

/** The comment of a store's deploy key, naming the phone and the store as the git host lists it. */
fun deployKeyComment(deviceName: String, label: String) = "pasejo $deviceName / $label"

/** Ways of showing public keys so people can compare them. */
object KeyFingerprints {
    private const val BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /**
     * Four groups of four characters derived from `publicKey`: the first 16
     * characters of the base32 SHA-256 of the key. An OpenSSH key counts
     * only by its type and key data, so its comment never changes it.
     */
    fun short(publicKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical(publicKey).toByteArray())
        return base32(digest).take(16).chunked(4).joinToString(" ")
    }

    /**
     * The SHA-256 fingerprint of an OpenSSH public key as `ssh-keygen -l`
     * and git hosts publish it: `SHA256:` and the unpadded base64 of the
     * digest of the key data.
     */
    fun ssh(publicKey: String): String {
        val data = publicKey.trim().split(Regex("\\s+")).getOrNull(1) ?: return publicKey
        val blob = try {
            Base64.getDecoder().decode(data)
        } catch (_: IllegalArgumentException) {
            return publicKey
        }
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
    }

    /** The key type of an OpenSSH key, or `null` for another kind of key. */
    fun sshType(publicKey: String): String? = publicKey.trim().substringBefore(' ').takeIf { it.startsWith("ssh-") }

    private fun canonical(publicKey: String): String {
        val fields = publicKey.trim().split(Regex("\\s+"))
        return if (sshType(publicKey) != null && fields.size >= 2) "${fields[0]} ${fields[1]}" else publicKey.trim()
    }

    private fun base32(bytes: ByteArray): String = buildString {
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                append(BASE32[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) append(BASE32[(buffer shl (5 - bits)) and 31])
    }
}

/**
 * The [StoreMerge] of one store file over the core's `FileStores`: a save
 * of a git-backed store asks it for the bytes to commit, and it hears of
 * the accepted push through [committed], which is when the core takes the
 * bytes as written and releases HOTP codes. Without `identity` a file that
 * moved on cannot be merged and the save waits for one, unless `merged`
 * holds a merge done earlier with the key against that same file. What the core
 * refused is kept here, since the git library only learns that the merge
 * failed.
 */
class FileStoreMerge(
    private val core: FileStoresInterface,
    private val store: String,
    private val identity: DecryptionIdentity?,
    /** A merge done earlier: the file it merged with and the bytes it wrote, which the core holds as its pending save. */
    private val merged: Pair<ByteArray, ByteArray>? = null,
) : StoreMerge {
    var conflicts: List<FileConflict> = emptyList()
        private set
    var unwritable: String? = null
        private set
    var failure: MobileException? = null
        private set

    override fun pending(): ByteArray? = refusing { core.pending(store) }

    override fun merge(current: ByteArray): MergeOutcome = refusing {
        if (merged != null && merged.first.contentEquals(current)) return@refusing MergeOutcome.Write(merged.second)
        when (val outcome = core.save(store, current, identity)) {
            SaveOutcome.Unchanged -> MergeOutcome.Unchanged
            is SaveOutcome.Write -> MergeOutcome.Write(outcome.bytes)
            SaveOutcome.NeedsIdentity -> MergeOutcome.NeedsIdentity
            is SaveOutcome.Conflicts -> {
                conflicts = outcome.conflicts
                MergeOutcome.Conflicts
            }
            is SaveOutcome.Unwritable -> {
                unwritable = outcome.recipient
                MergeOutcome.Unwritable
            }
            is SaveOutcome.StoreChanged -> throw MobileException.File(FileRefusal.STORE_CHANGED)
        }
    }

    override fun committed(bytes: ByteArray) = refusing { core.committed(store, bytes) }

    private fun <T> refusing(call: () -> T): T = try {
        call()
    } catch (error: MobileException) {
        failure = error
        throw GitException.Merge()
    }
}

/**
 * The [StoreMerge] of a background job while the stores are locked: it
 * pushes the commit an earlier save left, whose [bytes] it reports as
 * pending, and cannot merge, since that needs the device's key.
 */
class WaitingCommit(private val bytes: ByteArray) : StoreMerge {
    override fun pending(): ByteArray = bytes
    override fun merge(current: ByteArray): MergeOutcome = MergeOutcome.NeedsIdentity
    override fun committed(bytes: ByteArray) = Unit
}

/** What a step of adding a repository, or a sync, failed on, so the screen says it next to that. */
enum class Concern { URL, BRANCH, PATH, DEPLOY_KEY, HOST_KEY, OTHER }

/** What a git error concerns. */
fun concernOf(error: Throwable): Concern = when (error) {
    is GitException.RemoteInvalid, is GitException.Unreachable, is GitException.RepositoryFailed -> Concern.URL
    is GitException.BranchMissing -> Concern.BRANCH
    is GitException.FileMissing -> Concern.PATH
    is GitException.AuthenticationFailed -> Concern.DEPLOY_KEY
    is GitException.HostKeyMismatch -> Concern.HOST_KEY
    else -> Concern.OTHER
}

/** The text saying why a git call failed; a changed host key names the fingerprint it presented. */
fun gitErrorText(error: GitException): Pair<Int, List<Any>> = when (error) {
    is GitException.Unreachable -> R.string.git_unreachable to emptyList()
    is GitException.RemoteInvalid -> R.string.git_remote_invalid to emptyList()
    is GitException.KeyInvalid -> R.string.git_key_invalid to emptyList()
    is GitException.AuthenticationFailed -> R.string.git_authentication_failed to emptyList()
    is GitException.HostKeyMismatch -> R.string.git_host_key_mismatch to listOf(KeyFingerprints.ssh(error.presented))
    is GitException.BranchMissing -> R.string.git_branch_missing to emptyList()
    is GitException.FileMissing -> R.string.git_file_missing to emptyList()
    is GitException.PushRejected -> R.string.git_push_rejected to emptyList()
    is GitException.RepositoryFailed -> R.string.git_repository_failed to emptyList()
    is GitException.Locked -> R.string.error_locked to emptyList()
    is GitException.NotFound -> R.string.error_not_found to emptyList()
    is GitException.Merge -> R.string.git_merge_failed to emptyList()
    // Only a device that insists on a post-quantum key exchange refuses a host for it, and the app leaves that off.
    is GitException.KeyExchangeRefused -> R.string.error_unexpected to emptyList()
}
