// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import wtf.metio.pasejo.core.MobileException
import wtf.metio.pasejo.core.PasskeyOffer

/**
 * Builds what the provider hands Credential Manager: the requester of a
 * request, and the entries that open [PasskeyActivity].
 */
object PasskeyEntries {
    /** Google's allowlist of privileged browsers, in the form `CallingAppInfo.getOrigin` takes. */
    private val allowlist by lazy { Passkeys.allowlist() }

    /** Each pending intent needs a request code of its own, or the system reuses an earlier one's extras. */
    private val codes = AtomicInteger()

    /**
     * Who asks: a browser of the allowlist with the page's origin and the
     * hash of the client data it built, or an app by its signing
     * certificates; `null` when the caller shows no signer.
     */
    fun requester(info: CallingAppInfo, clientDataHash: ByteArray?): Requester? {
        val origin = try {
            info.getOrigin(allowlist)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (origin != null) return Requester.Browser(info.packageName, origin, clientDataHash)
        val signers = info.signingInfo.apkContentsSigners.orEmpty()
        val first = signers.firstOrNull() ?: return null
        return Requester.App(info.packageName, signers.map { Fingerprints.sha256(it.toByteArray()) }, appOriginOf(first.toByteArray()))
    }

    /** The sign-in entry of each offer, for the option of the query it was found for. */
    fun entries(context: Context, offers: List<Pair<PasskeyOffer, Int>>, options: List<BeginGetPublicKeyCredentialOption>): List<PublicKeyCredentialEntry> =
        offers.map { (offer, index) ->
            val intent = Intent(context, PasskeyActivity::class.java)
                .setAction(PasskeyActivity.ACTION_GET)
                .putExtra(PasskeyActivity.EXTRA_STORE, offer.store)
                .putExtra(PasskeyActivity.EXTRA_NAME, offer.name)
                .putExtra(PasskeyActivity.EXTRA_CONFIRM, offer.confirm)
            PublicKeyCredentialEntry.Builder(context, offer.userName.ifEmpty { offer.name }, pending(context, intent), options[index])
                .apply { offer.userDisplayName.takeIf { it.isNotEmpty() && it != offer.userName }?.let(::setDisplayName) }
                .build()
        }

    /** A pending intent Credential Manager may add its request to. */
    fun pending(context: Context, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, codes.incrementAndGet(), intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/**
 * pasejo's passkey provider for Credential Manager (Android 14 and later).
 *
 * The begin phase answers without asking the person anything: while the
 * stores are open it lists the passkeys a sign-in may use, without key
 * material, and the stores a new passkey may go to; while they are closed
 * it offers to unlock. Choosing an entry opens [PasskeyActivity], which
 * verifies the person and signs in the core. An app is offered passkeys
 * only of relying parties whose Digital Asset Links name it.
 */
@RequiresApi(34)
class PasejoCredentialService : CredentialProviderService() {
    private val app get() = application as PasejoApp

    // The begin phase may fetch Digital Asset Links, so it runs off the
    // binder thread; the core keeps its store files behind a lock of its own.
    private val worker = Executors.newSingleThreadExecutor()

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        val options = request.beginGetCredentialOptions.filterIsInstance<BeginGetPublicKeyCredentialOption>()
        val info = request.callingAppInfo
        if (options.isEmpty() || info == null) return callback.onResult(BeginGetCredentialResponse())
        if (!app.unlocked()) {
            if (app.vault.files.listed().isEmpty()) return callback.onResult(BeginGetCredentialResponse())
            val intent = Intent(this, PasskeyActivity::class.java).setAction(PasskeyActivity.ACTION_UNLOCK)
            val unlock = AuthenticationAction(getString(R.string.unlock_title), PasskeyEntries.pending(this, intent))
            return callback.onResult(BeginGetCredentialResponse.Builder().addAuthenticationAction(unlock).build())
        }
        worker.execute {
            val answer = runCatching {
                val offers = options.withIndex().flatMap { (index, option) ->
                    val requester = PasskeyEntries.requester(info, option.clientDataHash) ?: return@flatMap emptyList()
                    val parsed = Passkeys.request(option.requestJson) ?: return@flatMap emptyList()
                    val rpId = Passkeys.rpId(parsed, requester) ?: return@flatMap emptyList()
                    if (requester is Requester.App && !app.links.verified(rpId, requester.packageName, requester.certificates)) return@flatMap emptyList()
                    app.vault.files.queryPasskeys(rpId, Passkeys.origin(requester), parsed.allow).map { it to index }
                }
                BeginGetCredentialResponse.Builder().setCredentialEntries(PasskeyEntries.entries(this, offers, options)).build()
            }.recover { error ->
                // Only the server device is open, which holds no passkeys yet.
                if (error is MobileException.Locked) BeginGetCredentialResponse() else throw error
            }
            answer.onSuccess(callback::onResult)
            answer.onFailure { callback.onError(GetCredentialUnknownException(it.message)) }
        }
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        val creation = (request as? BeginCreatePublicKeyCredentialRequest)?.let { Passkeys.creation(it.requestJson) }
            ?: return callback.onError(CreateCredentialUnknownException(getString(R.string.provider_unreadable)))
        val description = getString(R.string.provider_create_for, creation.rpId)
        fun entry(label: String, store: String?): CreateEntry {
            val intent = Intent(this, PasskeyActivity::class.java).setAction(PasskeyActivity.ACTION_CREATE)
            if (store != null) intent.putExtra(PasskeyActivity.EXTRA_STORE, store)
            return CreateEntry.Builder(label, PasskeyEntries.pending(this, intent)).setDescription(description).build()
        }
        if (!app.unlocked()) {
            if (app.vault.files.listed().isEmpty()) return callback.onResult(BeginCreateCredentialResponse())
            return callback.onResult(BeginCreateCredentialResponse.Builder().addCreateEntry(entry(getString(R.string.provider_service), null)).build())
        }
        worker.execute {
            val answer = runCatching {
                val entries = app.vault.files.passkeyTargets().map { entry(it.label, it.id) }
                BeginCreateCredentialResponse.Builder().setCreateEntries(entries).build()
            }
            answer.onSuccess(callback::onResult)
            answer.onFailure { callback.onError(CreateCredentialUnknownException(it.message)) }
        }
    }

    /** pasejo keeps no sign-in state for callers, so there is nothing to clear. */
    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) = callback.onResult(null)
}
