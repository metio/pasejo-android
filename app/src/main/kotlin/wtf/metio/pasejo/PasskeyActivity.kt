// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotSupportedError
import androidx.credentials.exceptions.domerrors.SyntaxError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.PendingIntentHandler
import wtf.metio.pasejo.core.PasskeyOffer
import wtf.metio.pasejo.core.StoreView

/**
 * The screen behind pasejo's passkey entries in Credential Manager: it
 * reads the request the system attached, lets [PasskeyModel] verify the
 * person and sign or create in the core, and hands the answer back.
 */
@RequiresApi(34)
class PasskeyActivity : ComponentActivity() {
    private val app get() = application as PasejoApp
    private var ui by mutableStateOf<PasskeyUi>(PasskeyUi.Busy(""))
    private var model: PasskeyModel? = null

    /** The options of the sign-in the unlock answers, by the index its queries carry. */
    private var options: List<BeginGetPublicKeyCredentialOption> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        secure()
        setResult(RESULT_CANCELED)
        setContent { PasejoTheme { Content() } }
        val task = task() ?: return fail(PasskeyFailure.UNKNOWN, getString(R.string.provider_unknown_caller))
        model = PasskeyModel(Environment(), task) { ui = it }.also { it.start() }
    }

    /** What the system's request asks for, or `null` when it cannot be read or names no caller. */
    private fun task(): PasskeyTask? = when (intent.action) {
        ACTION_UNLOCK -> PendingIntentHandler.retrieveBeginGetCredentialRequest(intent)?.let { request ->
            val info = request.callingAppInfo ?: return null
            options = request.beginGetCredentialOptions.filterIsInstance<BeginGetPublicKeyCredentialOption>()
            PasskeyTask.Unlock(
                options.mapNotNull { option ->
                    val requester = PasskeyEntries.requester(info, option.clientDataHash) ?: return@mapNotNull null
                    Passkeys.request(option.requestJson)?.let { PasskeyQuery(it, requester) }
                }.takeIf { it.size == options.size } ?: return null,
            )
        }
        ACTION_GET -> PendingIntentHandler.retrieveProviderGetCredentialRequest(intent)?.let { request ->
            val option = request.credentialOptions.filterIsInstance<GetPublicKeyCredentialOption>().firstOrNull() ?: return null
            val requester = PasskeyEntries.requester(request.callingAppInfo, option.clientDataHash) ?: return null
            val store = intent.getStringExtra(EXTRA_STORE) ?: return null
            val name = intent.getStringExtra(EXTRA_NAME) ?: return null
            PasskeyTask.Get(store, name, intent.getBooleanExtra(EXTRA_CONFIRM, false), option.requestJson, requester)
        }
        ACTION_CREATE -> PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent)?.let { request ->
            val creation = request.callingRequest as? CreatePublicKeyCredentialRequest ?: return null
            val requester = PasskeyEntries.requester(request.callingAppInfo, creation.clientDataHash) ?: return null
            PasskeyTask.Create(intent.getStringExtra(EXTRA_STORE), creation.requestJson, requester)
        }
        else -> null
    }

    @Composable
    private fun Content() {
        val model = model
        when (val ui = ui) {
            is PasskeyUi.Busy -> Busy(ui.text)
            is PasskeyUi.Message -> PasskeyMessageScreen(ui.text) { model?.close() ?: finish() }
            is PasskeyUi.Stores -> if (model != null) PasskeyStoresScreen(ui.rpId, ui.stores, model::choose, model::cancel)
            is PasskeyUi.Confirm -> {
                Busy("")
                if (model != null) {
                    ConfirmDialog(
                        title = stringResource(R.string.provider_confirm_title),
                        text = stringResource(R.string.provider_confirm_message, ui.name, ui.rpId),
                        confirm = stringResource(android.R.string.ok),
                        onConfirm = model::confirm,
                        onDismiss = model::cancel,
                    )
                }
            }
        }
    }

    private fun fail(failure: PasskeyFailure, text: String) {
        val result = Intent()
        val message = text.ifEmpty { null }
        when (intent.action) {
            ACTION_GET -> PendingIntentHandler.setGetCredentialException(
                result,
                when (failure) {
                    PasskeyFailure.CANCELLED -> GetCredentialCancellationException(message)
                    PasskeyFailure.NO_CREDENTIAL -> NoCredentialException(message)
                    PasskeyFailure.NOT_SUPPORTED -> GetPublicKeyCredentialDomException(NotSupportedError(), message)
                    PasskeyFailure.SYNTAX -> GetPublicKeyCredentialDomException(SyntaxError(), message)
                    else -> GetCredentialUnknownException(message)
                },
            )
            ACTION_CREATE -> PendingIntentHandler.setCreateCredentialException(
                result,
                when (failure) {
                    PasskeyFailure.CANCELLED -> CreateCredentialCancellationException(message)
                    PasskeyFailure.EXCLUDED -> CreatePublicKeyCredentialDomException(InvalidStateError(), message)
                    PasskeyFailure.NOT_SUPPORTED -> CreatePublicKeyCredentialDomException(NotSupportedError(), message)
                    PasskeyFailure.SYNTAX -> CreatePublicKeyCredentialDomException(SyntaxError(), message)
                    else -> CreateCredentialUnknownException(message)
                },
            )
            else -> return finish()
        }
        setResult(RESULT_OK, result)
        finish()
    }

    private inner class Environment : AppPlatform(this@PasskeyActivity), PasskeyEnvironment {
        override fun verify(subtitle: Int, done: (Result<Unit>) -> Unit) = confirm(subtitle, done)

        override fun linked(rpId: String, requester: Requester.App) =
            app.links.verified(rpId, requester.packageName, requester.certificates)

        override fun answerEntries(offers: List<Pair<PasskeyOffer, Int>>) {
            val response = androidx.credentials.provider.BeginGetCredentialResponse.Builder()
                .setCredentialEntries(PasskeyEntries.entries(this@PasskeyActivity, offers, options))
                .build()
            val result = Intent()
            PendingIntentHandler.setBeginGetCredentialResponse(result, response)
            setResult(RESULT_OK, result)
            finish()
        }

        override fun answerGet(json: String) {
            val result = Intent()
            PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PublicKeyCredential(json)))
            setResult(RESULT_OK, result)
            finish()
        }

        override fun answerCreate(json: String) {
            val result = Intent()
            PendingIntentHandler.setCreateCredentialResponse(result, CreatePublicKeyCredentialResponse(json))
            setResult(RESULT_OK, result)
            finish()
        }

        override fun fail(failure: PasskeyFailure, text: String) = this@PasskeyActivity.fail(failure, text)
    }

    companion object {
        /** Opens the stores and answers the begin phase of a sign-in. */
        const val ACTION_UNLOCK = "wtf.metio.pasejo.passkey.UNLOCK"

        /** Signs in with the passkey [EXTRA_STORE] and [EXTRA_NAME] name. */
        const val ACTION_GET = "wtf.metio.pasejo.passkey.GET"

        /** Creates a passkey, in [EXTRA_STORE] when it is set. */
        const val ACTION_CREATE = "wtf.metio.pasejo.passkey.CREATE"
        const val EXTRA_STORE = "wtf.metio.pasejo.passkey.STORE"
        const val EXTRA_NAME = "wtf.metio.pasejo.passkey.NAME"

        /** Whether the passkey's login asks to be confirmed before it is used. */
        const val EXTRA_CONFIRM = "wtf.metio.pasejo.passkey.CONFIRM"
    }
}

@Composable
fun PasskeyMessageScreen(text: String, onClose: () -> Unit) = Page(title = null) {
    Hero(stringResource(R.string.provider_service), text)
    OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_close)) }
}

/** The stores a new passkey of `rpId` may go to; picking one creates it there. */
@Composable
fun PasskeyStoresScreen(rpId: String, stores: List<StoreView>, onChoose: (String) -> Unit, onCancel: () -> Unit) =
    Page(title = stringResource(R.string.provider_create_subtitle), onBack = onCancel) {
        Text(stringResource(R.string.provider_create_for, rpId), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.provider_choose_store))
        Card(Modifier.fillMaxWidth()) {
            stores.forEachIndexed { index, store ->
                if (index > 0) HorizontalDivider()
                ListItem(
                    headlineContent = { Text(store.label) },
                    leadingContent = { Monogram(store.label) },
                    modifier = Modifier.clickable { onChoose(store.id) },
                )
            }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(android.R.string.cancel)) }
    }
