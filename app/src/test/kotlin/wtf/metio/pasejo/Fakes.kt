// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DomainVerifier
import wtf.metio.pasejo.core.Enrollment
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
 * The core's store files over documents whose bytes spell their secrets:
 * `name=value` pairs separated by `;`. Documents in [refused] are not
 * encrypted to this phone.
 */
class FakeFileStores : FileStoresInterface {
    private val open = linkedMapOf<String, Pair<String, Map<String, String>>>()
    val refused = mutableSetOf<String>()
    var matches: (String) -> List<FillMatch> = { emptyList() }
    val fills = mutableListOf<Pair<String, String>>()
    var opens = 0

    override fun open(id: String, label: String, bytes: ByteArray, identity: KeyAgreement): StoreView {
        opens++
        val text = String(bytes)
        if (text in refused) throw MobileException.NotARecipient()
        val secrets = text.split(';').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
        open[id] = label to secrets
        return view(id)
    }
    private fun view(id: String) = open.getValue(id).let { (label, secrets) -> StoreView(id, label, secrets.keys.toList(), emptyList()) }
    private fun secret(id: String, name: String): String {
        if (open.isEmpty()) throw MobileException.Locked()
        return open[id]?.second?.get(name) ?: throw MobileException.NotFound()
    }

    override fun lock() = open.clear()
    override fun close(id: String) {
        open.remove(id)
    }
    override fun unlocked() = open.isNotEmpty()
    override fun create(id: String, label: String, deviceName: String, identity: KeyAgreement): ByteArray {
        open[id] = label to emptyMap()
        return ByteArray(0)
    }
    override fun recipients(id: String) = emptyList<FileRecipient>().also { view(id) }
    override fun addRecipient(id: String, name: String, publicKey: String) = Unit.also { view(id) }
    override fun removeRecipient(id: String, publicKey: String) = Unit.also { view(id) }
    override fun isHotp(id: String, name: String) = false.also { secret(id, name) }
    override fun stores() = open.keys.map(::view)
    override fun reveal(id: String, name: String) = secret(id, name)
    override fun totp(id: String, name: String) = TotpCode("654321", 10u).also { secret(id, name) }
    override fun query(request: FillRequest, verifier: DomainVerifier?) =
        QueryResult(open.keys.flatMap { matches(it) }, emptyList(), request)
    override fun fill(request: FillRequest, store: String, name: String): FillCredential {
        val value = secret(store, name)
        fills += store to name
        return FillCredential("file-user", value, null)
    }
    override fun unwritable(id: String): String? = null
    override fun edited(id: String) = false
    override fun committed(id: String, bytes: ByteArray) = error("not in this slice")
    override fun hotp(id: String, name: String) = error("not in this slice")
    override fun removeSecret(id: String, name: String) = error("not in this slice")
    override fun renameSecret(id: String, from: String, to: String) = error("not in this slice")
    override fun save(id: String, current: ByteArray, identity: KeyAgreement?): SaveOutcome = error("not in this slice")
    override fun setSecret(id: String, name: String, value: String) = error("not in this slice")
}

/** The list of store files, in memory. */
class FakeStoreFileList(vararg files: StoreFile) : StoreFileList {
    val files = files.toMutableList()
    override fun all() = files.toList()
    override fun add(file: StoreFile) {
        files.removeAll { it.id == file.id }
        files += file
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

    /** The documents' bytes by URI; a missing one fails to read, as a deleted document does. */
    val documents = mutableMapOf<String, String>()
    override val vault = Vault({ device }, FileSource(core, fileList) { uri ->
        documents[uri]?.toByteArray() ?: throw java.io.FileNotFoundException(uri)
    })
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
