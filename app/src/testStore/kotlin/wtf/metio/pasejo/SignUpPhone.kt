// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import wtf.metio.pasejo.core.DecryptionIdentity
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.core.DeviceSigner
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.PasskeyClient
import wtf.metio.pasejo.hosted.SignUpEnvironment

/** The signing certificate of the app the tests stand for. */
val CERTIFICATE = "the app's signing certificate".toByteArray()

/** The sign-up of one phone: a real core and real keys, with requests that run at once. */
class SignUpPhone(
    override val defaultServer: String,
    val identity: DecryptionIdentity = pqIdentity(),
    val signer: DeviceSigner = softwareSigner(),
) : SignUpEnvironment {
    val core = FileStores()
    val list = FakeStoreFileList()
    val docs = ByteDocuments()
    override val vault = Vault({ device }, FileSource(core, list, docs))
    override var device: DeviceInterface? = null
    override val requests = InFlight()
    override val restoreError: Throwable? = null
    override var locks = 0
    var saved: String? = null

    /** What the next saves of the device state come to, in order: an error, or `null` for one that works, as every later one does. */
    val saves = ArrayDeque<Throwable?>()
    val documentsAsked = mutableListOf<String>()
    var closed = false
    var period = false

    override fun unlocked() = storesOpen(period, device, vault.files::unlocked)
    override fun lock() {
        period = false
        locks++
        device?.lock()
        vault.lock()
    }
    override fun save() {
        saves.removeFirstOrNull()?.let { throw it }
        saved = device?.state()
    }
    override fun text(id: Int, vararg args: Any) = "text $id ${args.toList()}"
    override fun describe(error: Throwable) = errorText(error).let { (text, args) -> text(text, *args.toTypedArray()) }
    override fun authenticate(done: (Result<() -> Identities>) -> Unit) = done(Result.success { Identities(identity) })
    override fun opened() {
        period = true
    }
    override fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        requests.started()
        val result = runCatching(work)
        requests.finished({ done(result) }) {}
    }

    override val deviceName = "phone"
    override fun ensureKeys() = Unit
    override fun create(server: String): DeviceInterface = Device.create(server, "phone", signer, identity, emptyList()).also { device = it }
    override fun forgetServer() {
        lock()
        runCatching { device?.signOut() }
        device = null
    }
    override fun createDocument(name: String) {
        documentsAsked += name
    }
    var certificate = CERTIFICATE
    override fun passkeyClient(verified: Boolean): PasskeyClient = passkeyClient(appOriginOf(certificate), verified)
    override fun copy(value: String, seconds: Int) = Unit
    val browsed = mutableListOf<String>()
    var browseError: Throwable? = null
    override fun browse(url: String) {
        browseError?.let { throw it }
        browsed += url
    }
    override fun close() {
        closed = true
    }
}
