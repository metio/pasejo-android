// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionsManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import javax.crypto.Cipher
import wtf.metio.pasejo.core.Device
import wtf.metio.pasejo.core.DeviceTier
import wtf.metio.pasejo.core.FileStores
import wtf.metio.pasejo.core.PolicyView
import wtf.metio.pasejo.core.ServerInfo
import wtf.metio.pasejo.core.verifyAppDomain
import wtf.metio.pasejo.git.GitStores

/**
 * Holds the one device of this installation, the store files, the keys
 * and the unlock period. Store keys and opened files stay in memory only
 * while the period runs; it ends early when the screen turns off.
 */
class PasejoApp : Application() {
    lateinit var keys: DeviceKeys
        private set
    lateinit var states: StateStore
        private set
    lateinit var vault: Vault
        private set
    lateinit var deployKeys: SealedDeployKeys
        private set
    lateinit var pendingRepositories: PendingRepositories
        private set
    val clock = UnlockClock()
    val links = LinkCache(::verifyAppDomain)

    /** The login the autofill service offers to save, until the save screen takes it. */
    val pendingSaves = PendingSaves()
    private val worker = Executors.newSingleThreadExecutor()

    // Locking takes the core's lock, which a running request may hold for
    // its network timeouts, so it waits on a thread of its own instead of
    // the main thread or behind queued requests.
    private val locker = Executors.newSingleThreadExecutor()

    // A question to the server that no screen waits for, so it holds up neither
    // the worker's requests nor a lock.
    private val asker = Executors.newSingleThreadExecutor()

    /** How often the stores were locked; an unlock that saw a lock while it ran closes them again. */
    private val lockCount = java.util.concurrent.atomic.AtomicInteger()
    val locks: Int get() = lockCount.get()
    val requests = InFlight()

    /**
     * The last change of the organization, kept here because its request
     * outlives a lock, Back and the activity that started it.
     */
    @Volatile
    var orgReport: OrgChangeReport? = null

    /** What the verifications of the audit trails said, kept here since one outlives the activity that started it. */
    @Volatile
    var auditChecks: AuditChecks? = null
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { lock() }

    /** Verifies audit trails on a thread of its own, for as long as a long trail takes. */
    val audits = AuditLane(Executors.newSingleThreadExecutor(), { main.post(it) }, ::save)

    /**
     * Called on the main thread when the stores locked or the managed
     * configuration changed, so the open screen can draw itself again.
     */
    var onChange: (() -> Unit)? = null

    @Volatile
    var device: Device? = null
        private set

    /** Why the saved device could not be restored, if it could not; the screens word it. */
    var restoreError: Throwable? = null
        private set

    /**
     * The policy in force on the server device as the last request left
     * it, read on the worker so the main thread never waits for the core's
     * lock; `null` without a device.
     */
    @Volatile
    var policy: PolicyView? = null
        private set(value) {
            field = value
            // The organization's file_stores_allowed also holds for store
            // files, which the core refuses to open, create or save under it.
            if (::vault.isInitialized) vault.files.setPolicy(value)
        }

    val managed: ManagedConfig
        get() {
            val restrictions = getSystemService(RestrictionsManager::class.java).applicationRestrictions
            @Suppress("DEPRECATION")
            return ManagedConfig.parse { key -> restrictions.get(key) }
        }

    override fun onCreate() {
        super.onCreate()
        keys = DeviceKeys(File(noBackupFilesDir, "keys"), DeviceKeys.APP_ALIAS_PREFIX)
        states = StateStore(File(noBackupFilesDir, "device.state"))
        deployKeys = SealedDeployKeys(File(noBackupFilesDir, "deploy-keys"), KeyStoreSealer.deployKeys(DeviceKeys.APP_ALIAS_PREFIX))
        pendingRepositories = JsonPendingRepositories(File(noBackupFilesDir, "repository-setup.json"))
        val repositories = File(noBackupFilesDir, "repositories").apply { mkdirs() }
        val list = JsonStoreFileList(File(noBackupFilesDir, "files.json"))
        val files = FileSource(
            FileStores(),
            list,
            ResolverDocuments(contentResolver),
            GitStores(repositories.path, Build.MODEL),
            deployKeys,
            waiting = { SyncWork.soon(this) },
            repositoriesChanged = ::repositoriesChanged,
        )
        vault = Vault({ device }, files, FileKeyRotation(keys.fileKeys, keys::retireFileKey))
        // A save left waiting by the last run is pushed as soon as there is a network.
        val synced = list.all().any { it.git != null }
        SyncWork.schedule(this, synced)
        if (synced) SyncWork.soon(this)
        registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = lock()
            },
            IntentFilter(Intent.ACTION_SCREEN_OFF),
        )
        // Only a running app receives restriction changes; one that starts
        // later reads the current restrictions anyway.
        registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = policyChanged()
            },
            IntentFilter(Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED),
            Context.RECEIVER_NOT_EXPORTED,
        )
        restore()
    }

    /**
     * Restores the saved device. A failure is kept for the screens, and
     * another call tries again: the key store can refuse for a while, such
     * as while the phone is locked, and the only other way on deletes the
     * keys.
     */
    fun restore() {
        try {
            if (keys.legacySigning) replaceLegacySigning()
            device = states.load()?.let { Device.restore(it, keys.signer(), TrustAnchors.system()).also(::configure) }
            policy = device?.policy()
            restoreError = null
        } catch (error: Exception) {
            restoreError = error
        }
    }

    /**
     * Replaces a signing key made before composite signatures (Ed25519,
     * with or without an ML-DSA-65 half). No server accepts such a key and
     * the core restores no state that names one, so a saved server device
     * is forgotten and [serverReset] tells the person once; the age
     * identity, the store files and the repositories stay. The checkpoint
     * key the set-up remembers is an Ed25519 key, which no server presents
     * any more, so it goes too. The state is deleted only once the new key
     * exists, so a key store that refuses now, as while the phone is locked,
     * leaves both for the next restore.
     */
    private fun replaceLegacySigning() {
        keys.replaceSigningKey()
        if (states.exists) {
            serverResetFile.writeText("")
            states.delete()
            getSharedPreferences("setup", MODE_PRIVATE).edit().remove("checkpoint").apply()
        }
    }

    private val serverResetFile get() = File(noBackupFilesDir, "server-reset")

    /**
     * Whether a server device was forgotten because its signing key
     * predates composite signatures, until the person read the notice or
     * set up a server again; see [replaceLegacySigning].
     */
    val serverReset: Boolean
        get() = serverResetFile.exists()

    fun dismissServerReset() {
        serverResetFile.delete()
    }

    /** The tier this phone supports; Curve25519 in KeyMint needs KeyMint 2. */
    fun supportedTier(): Tier =
        DeviceKeys.supportedTier(packageManager.hasSystemFeature(PackageManager.FEATURE_HARDWARE_KEYSTORE, 200))

    /**
     * Creates the keys and a device for `serverUrl`. The age identity needs
     * the screen lock or a biometric, so a phone without a secure lock
     * screen gets no keys at all; see [ensureKeys] for `authenticate`.
     *
     * Every device enrolls post-quantum: classic keys move to an X-Wing
     * identity first, keeping the X25519 identity while store files are
     * listed, since they stay encrypted to it. A signing key that an
     * earlier device of these keys holds, or that predates composite
     * signatures, is replaced when the new device cannot take that
     * device's place (see [DeviceKeys.signingReplacementDue]); the earlier
     * device then stays in its organization until an admin removes it.
     */
    fun create(serverUrl: String, authenticate: (Cipher?) -> Cipher?): Device {
        ensureKeys(authenticate)
        keys.moveToPostQuantum(keepPrevious = vault.files.listed().isNotEmpty(), authenticate)
        if (keys.signingReplacementDue) keys.replaceSigningKey()
        val created = Device.create(serverUrl, Build.MODEL, keys.signer(), keys.enrollmentIdentity(), TrustAnchors.system())
        keys.enrolled()
        dismissServerReset()
        configure(created)
        device = created
        policy = created.policy()
        restoreError = null
        return created
    }

    /**
     * Declares the keys' tier and attaches their attestation, which a join
     * carries into the enrollment, and hands the managed configuration to
     * `device` as its policy layer. The core keeps neither the tier nor the
     * policy layer in the device state, so every created or restored device
     * gets all three.
     */
    private fun configure(device: Device) {
        keys.tier?.let { device.declareTier(if (it == Tier.HARDWARE) DeviceTier.HARDWARE else DeviceTier.SEALED) }
        keys.attestation()?.let { (signing, agreement) -> device.attest(signing, agreement) }
        device.setDevicePolicy(managed.policyEntries())
    }

    @Synchronized
    fun save() {
        device?.let { states.save(it.state()) }
    }

    /**
     * Whether store keys or files are open; see [storesOpen]. A server
     * session that ended closes the server's stores and leaves the store
     * files open for the rest of the period.
     */
    fun unlocked(): Boolean = storesOpen(clock.open(), device, vault.files::unlocked)

    /** The unlock period the person chose, before the policy caps it. */
    var chosenUnlockSeconds: Int
        get() = getSharedPreferences("unlock", MODE_PRIVATE).getInt("seconds", ManagedConfig.DEFAULT_UNLOCK_SECONDS)
        set(seconds) {
            getSharedPreferences("unlock", MODE_PRIVATE).edit().putInt("seconds", seconds).apply()
            shortenTo(unlockSeconds())
        }

    /**
     * The unlock period that applies: the person's choice, capped by the
     * managed configuration and by the server device's policy.
     */
    fun unlockSeconds(): Int = managed.unlockSeconds(chosenUnlockSeconds, policy?.unlockMaxSeconds?.toInt())

    /** Ends a running unlock period after `seconds` at the latest. */
    private fun shortenTo(seconds: Int) {
        if (clock.open()) {
            clock.shorten(seconds)
            scheduleExpiry()
        }
    }

    /**
     * Hands a new managed configuration to the device as its policy layer
     * and applies it to a running unlock period. Setting the layer takes
     * the core's lock, so it runs as a request on the worker.
     */
    fun policyChanged() = background({ device?.setDevicePolicy(managed.policyEntries()) }) { changed() }

    fun opened(seconds: Int) {
        clock.unlock(seconds)
        scheduleExpiry()
        vault.keyMove?.let(::keysMoved)
    }

    /**
     * Records what the unlock's key move reached: a server device whose
     * recipient changed is the device of the current recipient now, and a
     * previous identity nothing needs any more is dropped.
     */
    private fun keysMoved(move: KeyMove) {
        runCatching {
            if (move.deviceRecipient != null && move.deviceRecipient == keys.recipient()) keys.enrolled()
            if (move.done) keys.retirePrevious()
        }.onFailure { Log.w(TAG, "the key move could not be recorded", it) }
    }

    fun lock() {
        main.removeCallbacks(expire)
        clock.lock()
        lockCount.incrementAndGet()
        val current = device
        locker.execute {
            current?.lock()
            vault.lock()
        }
        changed()
    }

    private fun scheduleExpiry() {
        main.removeCallbacks(expire)
        main.postDelayed(expire, clock.remainingMillis())
    }

    private fun changed() {
        main.post { onChange?.invoke() }
    }

    /**
     * Creates the device keys unless they exist, asking the person to
     * authenticate through `authenticate` once (see [DeviceKeys.create]).
     * Everything encrypted to the phone depends on the keys, so they are
     * created once and replaced only by [reset].
     */
    fun ensureKeys(authenticate: (Cipher?) -> Cipher?) {
        if (keys.tier != null) return
        if (!getSystemService(KeyguardManager::class.java).isDeviceSecure) throw NoScreenLockException()
        keys.create(supportedTier(), authenticate)
    }

    /** Signs out and forgets the server device, keeping the keys. */
    fun forgetServer() {
        lock()
        runCatching { device?.signOut() }
        // A save beside this request, as after a verification, would write
        // the forgotten state back after its file is gone.
        synchronized(this) {
            device = null
            states.delete()
        }
        orgReport = null
        auditChecks = null
        policy = null
        restoreError = null
    }

    /**
     * This phone's age recipient, which a store file is encrypted to for
     * this phone to open it: the store-file key's, or the device's current
     * identity's until a rotation separated the two; post-quantum for
     * every key that moved.
     */
    fun ageRecipient(): String = keys.fileRecipient()

    /**
     * Forgets the server device, the store files, the repository set-up
     * and the repositories' local copies and deletes the keys, the deploy keys included; the
     * documents and the repositories on their hosts stay.
     */
    fun reset() {
        forgetServer()
        vault.forget(pendingRepositories)
        deployKeys.destroy()
        keys.destroy()
        dismissServerReset()
        SyncWork.schedule(this, repositories = false)
    }

    /** Whether a store lives in a git repository, so the background sync keeps running. */
    fun repositoriesChanged() = SyncWork.schedule(this, vault.files.listed().any { it.git != null })

    /**
     * Runs the background sync as one of the app's tasks on its worker, so
     * it never runs beside a request of the screens. Returns whether the
     * job runs again; see [FileSource.syncInBackground].
     */
    fun syncInBackground(): Boolean = worker.submit<Boolean> { vault.files.syncInBackground() }.get()

    /**
     * Runs `work` off the main thread and hands its result to `done` on it;
     * a redraw a screen asked for meanwhile follows once nothing runs. A
     * request may have fetched a log with another policy, so the policy is
     * read again on the worker, and a running unlock period ends no later
     * than the new cap allows before `done` sees the result.
     */
    fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        requests.started()
        worker.execute {
            val result = runCatching(work)
            runCatching { device?.policy() }.onSuccess { policy = it }
            main.post {
                shortenTo(unlockSeconds())
                requests.finished({ done(result) }) { onChange?.invoke() }
            }
        }
    }

    /**
     * Asks the device's server about itself beside the app's requests and
     * hands the answer to `done` on the main thread; see [serverInfo]. Reads
     * the device's state, so it is called while no request runs.
     */
    fun askServer(done: (Result<ServerInfo>) -> Unit) {
        val state = checkNotNull(device).state()
        asker.execute {
            val result = runCatching { serverInfo(state, keys.signer(), TrustAnchors.system()) }
            main.post { done(result) }
        }
    }

    private companion object {
        const val TAG = "pasejo"
    }
}
