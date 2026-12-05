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
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PolicyView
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

    /** How often the stores were locked; an unlock that saw a lock while it ran closes them again. */
    private val lockCount = java.util.concurrent.atomic.AtomicInteger()
    val locks: Int get() = lockCount.get()
    val requests = InFlight()
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { lock() }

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
        vault = Vault({ device }, files)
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
        // Keys created before hybrid signing gain their ML-DSA half here; a
        // key store that refuses now leaves the Ed25519 signer, and the next
        // restore tries again.
        runCatching { keys.ensureHybridSigning() }.onFailure { Log.w(TAG, "the ML-DSA half could not be created", it) }
        try {
            device = states.load()?.let { Device.restore(it, keys.signer(), TrustAnchors.system()).also(::configure) }
            policy = device?.policy()
            restoreError = null
        } catch (error: Exception) {
            restoreError = error
        }
        upgradeSigning()
    }

    /**
     * Records the signing key's ML-DSA half for a device enrolled with
     * Ed25519 alone: the core binds it to the session and, once the device
     * is active in a classic organization, appends it to the membership
     * log. It runs while the core reports work left, after every restore
     * and unlock, since an approval or a session can arrive in between,
     * and saves the state the upgrade changed. A failure leaves the
     * upgrade for the next try, except in an organization that requires
     * hybrid signatures already: the core refuses with a key error there
     * and reports no work left, since the device can only enroll anew,
     * and the screens then offer that through [reenrollRequired].
     */
    fun upgradeSigning() {
        val current = device ?: return
        background({
            if (current.signingUpgradePending()) {
                try {
                    persistingState { current.upgradeSigning() }
                } catch (error: MobileException.Key) {
                    if (keys.hybridSigning && !current.signingUpgradePending()) keys.requireNewSigningKey()
                    throw error
                }
            }
        }) { result -> result.onFailure { Log.w(TAG, "the signing key could not be upgraded", it) } }
    }

    /**
     * Whether the server device has to be set up again: its organization
     * requires hybrid signatures, which it was enrolled without. A new
     * device, with a new signing key, replaces it; see [create].
     */
    val reenrollRequired: Boolean
        get() = device != null && keys.newSigningKeyRequired

    private fun persistingState(work: () -> Unit) = try {
        work()
    } finally {
        save()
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
     * earlier device of these keys holds is replaced when the new device
     * cannot take that device's place (see [DeviceKeys.signingReplacementDue]);
     * the earlier device then stays in its organization until an admin
     * removes it.
     */
    fun create(serverUrl: String, authenticate: (Cipher?) -> Cipher?): Device {
        ensureKeys(authenticate)
        keys.moveToPostQuantum(keepPrevious = vault.files.listed().isNotEmpty(), authenticate)
        if (keys.signingReplacementDue) keys.replaceSigningKey()
        val created = Device.create(serverUrl, Build.MODEL, keys.signer(), keys.enrollmentIdentity(), TrustAnchors.system())
        keys.enrolled()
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
        upgradeSigning()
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
        device = null
        policy = null
        restoreError = null
        states.delete()
    }

    /**
     * This phone's age recipient, which a store file is encrypted to for
     * this phone to open it: the current one, post-quantum for every key
     * that moved.
     */
    fun ageRecipient(): String = keys.recipient()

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

    private companion object {
        const val TAG = "pasejo"
    }
}
