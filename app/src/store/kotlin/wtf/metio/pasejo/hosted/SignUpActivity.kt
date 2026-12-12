// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo.hosted

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import javax.crypto.Cipher
import wtf.metio.pasejo.AppPlatform
import wtf.metio.pasejo.Clipboard
import wtf.metio.pasejo.Documents
import wtf.metio.pasejo.PasejoApp
import wtf.metio.pasejo.PasejoTheme
import wtf.metio.pasejo.Unlocker
import wtf.metio.pasejo.appOrigin
import wtf.metio.pasejo.core.DeviceInterface
import wtf.metio.pasejo.passkeyClient
import wtf.metio.pasejo.secure

/**
 * Signs up for a pasejo account from the phone, with the account passkey
 * kept in the local `passkeys` store, and founds the account's first
 * organization ([SignUpModel]).
 *
 * Nothing outside the `hosted` package refers to this activity by type:
 * the main screen starts it by its class name and offers the sign-up only
 * when the activity resolves. A build that leaves out the package and the
 * activity's manifest entry has no sign-up and nothing else changes.
 * Started with [EXTRA_REQUEST], it opens the request for early access when
 * the server offers one.
 */
class SignUpActivity : ComponentActivity() {
    private val app get() = application as PasejoApp
    private var ui by mutableStateOf<SignUpUi>(SignUpUi.Busy(""))
    private lateinit var model: SignUpModel

    // The picker creates the document and grants access to it; keeping that
    // access lets the app write the passkeys store now and read it at every unlock.
    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@registerForActivityResult model.documentCancelled()
        val name = try {
            Documents.keep(contentResolver, uri)
            Documents.name(contentResolver, uri)
        } catch (error: Exception) {
            return@registerForActivityResult model.documentRefused(uri.toString(), error)
        }
        model.documentCreated(uri.toString(), name)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        secure()
        model = SignUpModel(Environment(), request = intent.getBooleanExtra(EXTRA_REQUEST, false)) { ui = it }
        setContent {
            PasejoTheme {
                BackHandler { model.back() }
                SignUpContent(ui, model)
            }
        }
        model.render()
    }

    override fun onResume() {
        super.onResume()
        app.onChange = model::render
        model.resumed()
    }

    override fun onPause() {
        super.onPause()
        app.onChange = null
    }

    private inner class Environment : AppPlatform(this@SignUpActivity), SignUpEnvironment {
        private fun authenticateForNewKeys(cipher: Cipher?) = Unlocker.authenticateForNewKeys(this@SignUpActivity, cipher)

        override val defaultServer = HOSTED_SERVER
        override val deviceName: String get() = Build.MODEL
        override fun ensureKeys() = app.ensureKeys(::authenticateForNewKeys)
        override fun create(server: String): DeviceInterface = app.create(server, ::authenticateForNewKeys)
        override fun forgetServer() = app.forgetServer()
        override fun createDocument(name: String) = createFile.launch(name)
        override fun passkeyClient(verified: Boolean) = passkeyClient(appOrigin(this@SignUpActivity), verified)
        override fun copy(value: String, seconds: Int) = Clipboard.copy(this@SignUpActivity, CLIP_LABEL, value, seconds)
        override fun close() = finish()
    }

    companion object {
        /** The hosted pasejo service. */
        const val HOSTED_SERVER = "https://app.pasejo.org"

        /** Whether to open the request for early access; the main screen names it by this value. */
        const val EXTRA_REQUEST = "wtf.metio.pasejo.hosted.REQUEST"
        private const val CLIP_LABEL = "pasejo"
    }
}
