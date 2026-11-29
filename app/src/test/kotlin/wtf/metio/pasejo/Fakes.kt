// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DomainVerifier
import wtf.metio.pasejo.core.Enrollment
import wtf.metio.pasejo.core.FileConflict
import wtf.metio.pasejo.core.FileStoresInterface
import wtf.metio.pasejo.core.FillCredential
import wtf.metio.pasejo.core.FileRecipient
import wtf.metio.pasejo.core.FillMatch
import wtf.metio.pasejo.core.FillRequest
import wtf.metio.pasejo.core.KeyAgreement
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.OrgInfo
import wtf.metio.pasejo.core.QueryResult
import wtf.metio.pasejo.core.SaveOutcome
import wtf.metio.pasejo.core.ServerInfo
import wtf.metio.pasejo.core.StoreView
import wtf.metio.pasejo.core.TotpCode

val teamStore = StoreView("s1", "Team", listOf("mail", "bank"), listOf("mail"))

fun match(name: String, confirm: Boolean = false) =
    FillMatch(store = "s1", storeLabel = "Team", name = name, username = "me", url = null, exact = true, confirm = confirm, score = 1.0)

/**
 * A device whose answers the tests set, and which records a call made
 * outside a request while a request holds the core's lock.
 */
class FakeDevice : DeviceInterface {
    var signedIn = true
    var organization: String? = "acme"
    var unlocked = true
    var held = false
    var insideRequest = false
    var connectError: Throwable? = null
    var refreshError: Throwable? = null
    var unlockError: Throwable? = null

    /** Runs when the device unlocks, before it opens its stores. */
    var onUnlock: () -> Unit = {}
    val outsideCalls = mutableListOf<String>()
    val secrets = mutableMapOf("mail" to "hunter2\nuser: me")
    var matches = listOf(match("mail"))
    var credential = FillCredential("me", "hunter2", "123456")
    val fills = mutableListOf<String>()
    val queries = mutableListOf<FillRequest>()

    private fun call(name: String) {
        if (held && !insideRequest) outsideCalls += name
    }

    override fun connect(checkpointKey: String?): ServerInfo {
        call("connect")
        connectError?.let { throw it }
        return ServerInfo("1", "key", false)
    }
    override fun deviceId() = "device-1".also { call("deviceId") }
    override fun enrollment() = Enrollment(pending = false, active = true).also { call("enrollment") }
    override fun fill(request: FillRequest, store: String, name: String): FillCredential {
        call("fill")
        check(unlocked) { "locked" }
        fills += name
        return credential
    }
    override fun fingerprint() = "ABCD 1234".also { call("fingerprint") }
    override fun finishSignIn(redirect: String) = call("finishSignIn")
    override fun join(org: String, genesis: String) = Enrollment(pending = true, active = false).also { call("join") }
    override fun lock() {
        call("lock")
        unlocked = false
    }
    override fun offline() = false.also { call("offline") }
    override fun organization() = organization.also { call("organization") }
    override fun query(request: FillRequest, verifier: DomainVerifier?): QueryResult {
        call("query")
        queries += request
        return QueryResult(matches, emptyList(), request)
    }
    override fun refresh(): OrgInfo {
        call("refresh")
        refreshError?.let { throw it }
        return OrgInfo("acme", active = true, offlineReads = false)
    }
    override fun reveal(store: String, name: String) = secrets.getValue(name).also { call("reveal") }
    override fun serverUrl() = "https://pasejo.example".also { call("serverUrl") }
    override fun signOut() = call("signOut")
    override fun signedIn() = signedIn.also { call("signedIn") }
    override fun startSignIn(redirectUri: String) = "https://pasejo.example/auth".also { call("startSignIn") }
    override fun state() = "{}".also { call("state") }
    override fun stores() = listOf(teamStore).also { call("stores") }
    override fun totp(store: String, name: String) = TotpCode("123456", 20u).also { call("totp") }
    override fun unlock(identity: KeyAgreement): List<StoreView> {
        call("unlock")
        onUnlock()
        unlockError?.let { throw it }
        unlocked = true
        return stores()
    }
    override fun unlocked() = unlocked.also { call("unlocked") }
}

/**
 * The core's store files over documents whose bytes spell their entries:
 * `name=value` pairs separated by `;`, and HOTP entries as `#name=counter`.
 * Documents in [refused] are not encrypted to this phone. Edits, saves and
 * commits follow the core's contract: a save of an unchanged document
 * writes, a changed one needs an identity and merges (conflicting on the
 * names in [conflicting]), and edits wait while a save is not committed.
 */
class FakeFileStores : FileStoresInterface {
    private class Open(
        val label: String,
        var base: String,
        val secrets: MutableMap<String, String>,
        val hotp: MutableMap<String, Int>,
    ) {
        var edited = false
        var pending: String? = null
    }

    private val open = linkedMapOf<String, Open>()
    val refused = mutableSetOf<String>()
    var matches: (String) -> List<FillMatch> = { emptyList() }
    val fills = mutableListOf<Pair<String, String>>()
    var opens = 0

    /** The recipient each store cannot be encrypted to, by store id. */
    val unwritable = mutableMapOf<String, String>()

    /** Entry names that conflict when a changed document is merged. */
    val conflicting = mutableListOf<FileConflict>()

    /** Whether each save received an identity, in order. */
    val saves = mutableListOf<Boolean>()
    val commits = mutableListOf<String>()

    /** Runs when a commit is reported, before the core takes the bytes as its base. */
    var onCommit: () -> Unit = {}

    private fun parse(text: String): Pair<MutableMap<String, String>, MutableMap<String, Int>> {
        val pairs = text.split(';').filter { it.isNotEmpty() }.map { it.substringBefore('=') to it.substringAfter('=') }
        val secrets = pairs.filterNot { it.first.startsWith("#") }.toMap().toMutableMap()
        val hotp = pairs.filter { it.first.startsWith("#") }.associate { it.first.removePrefix("#") to it.second.toInt() }.toMutableMap()
        return secrets to hotp
    }

    private fun text(secrets: Map<String, String>, hotp: Map<String, Int>) =
        (secrets.map { "${it.key}=${it.value};" } + hotp.map { "#${it.key}=${it.value};" }).joinToString("")

    override fun open(id: String, label: String, bytes: ByteArray, identity: KeyAgreement): StoreView {
        opens++
        val text = String(bytes)
        if (text in refused) throw MobileException.NotARecipient()
        val (secrets, hotp) = parse(text)
        open[id] = Open(label, text, secrets, hotp)
        return view(id)
    }
    private fun view(id: String) = open.getValue(id).let { StoreView(id, it.label, it.secrets.keys.toList(), it.hotp.keys.toList()) }
    private fun file(id: String): Open {
        if (open.isEmpty()) throw MobileException.Locked()
        return open[id] ?: throw MobileException.NotFound()
    }
    private fun secret(id: String, name: String): String = file(id).secrets[name] ?: throw MobileException.NotFound()
    private fun edit(id: String): Open = file(id).also {
        if (it.pending != null) throw MobileException.Invalid("a save of this store is not written yet")
        it.edited = true
    }

    override fun lock() = open.clear()
    override fun close(id: String) {
        open.remove(id)
    }
    override fun unlocked() = open.isNotEmpty()
    override fun create(id: String, label: String, deviceName: String, identity: KeyAgreement): ByteArray {
        open[id] = Open(label, "", mutableMapOf(), mutableMapOf())
        return ByteArray(0)
    }
    override fun recipients(id: String) = emptyList<FileRecipient>().also { view(id) }
    override fun addRecipient(id: String, name: String, publicKey: String) = Unit.also { view(id) }
    override fun removeRecipient(id: String, publicKey: String) = Unit.also { view(id) }
    override fun isHotp(id: String, name: String) = name in file(id).hotp
    override fun stores() = open.keys.map(::view)
    override fun reveal(id: String, name: String) = secret(id, name)
    override fun totp(id: String, name: String): TotpCode {
        val store = file(id)
        if (name in store.hotp) throw MobileException.Invalid("only TOTP codes can be shown on this device")
        secret(id, name)
        return TotpCode("654321", 10u)
    }
    override fun query(request: FillRequest, verifier: DomainVerifier?) =
        QueryResult(open.keys.flatMap { matches(it) }, emptyList(), request)
    override fun fill(request: FillRequest, store: String, name: String): FillCredential {
        val value = secret(store, name)
        fills += store to name
        return FillCredential("file-user", value, null)
    }
    override fun unwritable(id: String): String? = file(id).let { unwritable[id] }
    override fun edited(id: String) = file(id).edited
    override fun committed(id: String, bytes: ByteArray) {
        val store = file(id)
        val written = String(bytes)
        if (store.pending != written) throw MobileException.Invalid("these bytes are not the last save")
        onCommit()
        store.base = written
        store.pending = null
        store.edited = false
        commits += id
    }
    override fun hotp(id: String, name: String): String {
        val counter = file(id).hotp[name] ?: throw MobileException.NotFound()
        edit(id).hotp[name] = counter + 1
        return "code-$counter"
    }
    override fun removeSecret(id: String, name: String) {
        secret(id, name)
        edit(id).secrets.remove(name)
    }
    override fun renameSecret(id: String, from: String, to: String) {
        val value = secret(id, from)
        if (to in file(id).secrets) throw MobileException.Invalid("the new name is taken or empty")
        edit(id).secrets.remove(from)
        file(id).secrets[to] = value
    }
    override fun save(id: String, current: ByteArray, identity: KeyAgreement?): SaveOutcome {
        val store = file(id)
        saves += identity != null
        store.pending = null
        if (!store.edited) return SaveOutcome.Unchanged
        val text = String(current)
        val target = if (text == store.base) {
            text(store.secrets, store.hotp)
        } else {
            if (identity == null) return SaveOutcome.NeedsIdentity
            if (conflicting.isNotEmpty()) return SaveOutcome.Conflicts(conflicting.toList())
            val (theirs, theirHotp) = parse(text)
            text(theirs + store.secrets, theirHotp + store.hotp)
        }
        unwritable[id]?.let { return SaveOutcome.Unwritable(it) }
        store.pending = target
        return SaveOutcome.Write(target.toByteArray())
    }
    override fun setSecret(id: String, name: String, value: String) {
        edit(id).secrets[name] = value
    }
}

/**
 * Documents in memory by URI; a missing one fails to read, as a deleted
 * document does. [writeError] fails every write, and [deleteRefused] makes
 * the provider refuse deletes.
 */
class FakeDocuments(val texts: MutableMap<String, String> = mutableMapOf()) : StoreDocuments {
    var writeError: Throwable? = null
    var deleteRefused = false
    val writes = mutableListOf<String>()
    val released = mutableListOf<String>()
    val deleted = mutableListOf<String>()

    override fun read(uri: String) = texts[uri]?.toByteArray() ?: throw java.io.FileNotFoundException(uri)
    override fun write(uri: String, bytes: ByteArray) {
        writeError?.let { throw it }
        texts[uri] = String(bytes)
        writes += uri
    }
    override fun release(uri: String) {
        released += uri
    }
    override fun delete(uri: String) {
        if (deleteRefused) throw DocumentNotDeletedException()
        texts.remove(uri)
        deleted += uri
    }
}

/** The list of store files, in memory. */
class FakeStoreFileList(vararg files: StoreFile) : StoreFileList {
    val files = files.toMutableList()
    override fun all() = files.toList()
    override fun add(file: StoreFile) {
        files.removeAll { it.id == file.id }
        files += file
    }
    override fun remove(id: String) {
        files.removeAll { it.id == id }
    }
    override fun clear() = files.clear()
}

/** An age identity the fake device never uses. */
val unusedIdentity = object : KeyAgreement {
    override fun publicKey() = ByteArray(32)
    override fun agree(share: ByteArray) = ByteArray(32)
}

/**
 * The app as the screens see it. Requests wait in a queue until the test
 * finishes them, as on the worker; the requests count is the real one.
 */
open class FakePlatform(override var device: DeviceInterface?, vararg files: StoreFile) : Platform {
    val fake get() = device as FakeDevice
    val core = FakeFileStores()
    val fileList = FakeStoreFileList(*files)

    val docs = FakeDocuments()

    /** The documents' text by URI; a missing one fails to read, as a deleted document does. */
    val documents get() = docs.texts
    override val vault = Vault({ device }, FileSource(core, fileList, docs))
    override val requests = InFlight()
    val queue = ArrayDeque<() -> Unit>()
    var authentication: Result<() -> KeyAgreement>? = Result.success { unusedIdentity }
    var authentications = 0
    var periodOpen = true
    var saves = 0
    override var locks = 0

    /** Whether a request's work runs right now. */
    var inRequest = false

    /** What PasejoApp calls as onChange: the redraw of the screen in front. */
    var redraw: () -> Unit = {}

    override fun unlocked() = periodOpen && vault.unlocked()
    override fun lock() {
        periodOpen = false
        locks++
        device?.lock()
        vault.lock()
    }
    override fun save() {
        saves++
    }
    override fun text(id: Int, vararg args: Any) = "text $id ${args.toList()}"
    override fun describe(error: Throwable) = "error ${error.message?.takeIf(String::isNotEmpty) ?: error.javaClass.simpleName}"
    override fun authenticate(done: (Result<() -> KeyAgreement>) -> Unit) {
        authentications++
        done(requireNotNull(authentication))
    }
    override fun opened() {
        periodOpen = true
    }

    override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        requests.started()
        (device as? FakeDevice)?.held = true
        queue.addLast {
            val device = device as? FakeDevice
            device?.insideRequest = true
            inRequest = true
            val result = try {
                runCatching(work)
            } finally {
                device?.insideRequest = false
                inRequest = false
            }
            device?.held = queue.isNotEmpty()
            requests.finished({ done(result) }, redraw)
        }
    }

    /** Finishes the oldest running request. */
    fun finish() = queue.removeFirst()()

    fun finishAll() {
        while (queue.isNotEmpty()) finish()
    }
}

/** The main screen's environment over the shared fake app. */
class FakeEnvironment(device: DeviceInterface?, vararg files: StoreFile) : FakePlatform(device, *files), MainEnvironment {
    val copied = mutableListOf<String>()
    var createError: Throwable? = null
    var browseError: Throwable? = null
    val browsed = mutableListOf<String>()
    var resetInsideRequest: Boolean? = null

    override var restoreError: String? = null
    var restoreFails = false
    var restores = 0

    override fun restore() {
        restores++
        restoreError = if (restoreFails) "key store refused" else null
    }
    override var managed = ManagedConfig()
    override val keyTier: Tier? = Tier.HARDWARE
    override val supportedTier = Tier.HARDWARE
    override var chosenUnlockSeconds = 300
    override var setup = SetupValues("https://pasejo.example", "acme", "genesis", "")

    override fun unlockSeconds() = managed.unlockSeconds(chosenUnlockSeconds)
    var keysDeleted = false

    override fun reset() {
        keysDeleted = true
        device = null
        vault.forget()
    }
    var keysEnsured = 0
    var keysError: Throwable? = null
    override fun ensureKeys() {
        keysError?.let { throw it }
        keysEnsured++
    }
    override fun recipient() = "age1phone"
    override val deviceName = "Pixel 9a"
    override fun forgetServer() {
        resetInsideRequest = inRequest
        device = null
    }
    override fun browse(url: String) {
        browseError?.let { throw it }
        browsed += url
        savesBeforeBrowsing = saves
    }
    var savesBeforeBrowsing = -1
    override fun create(server: String): DeviceInterface = FakeDevice().also {
        it.connectError = createError
        device = it
    }
    override fun autofillMissing() = false
    override fun copy(value: String) {
        copied += value
    }
}
