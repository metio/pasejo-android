// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Moves passwords between Google Password Manager and a store file: the
 * import of Google's export ([ImportModel]) or an export in Google's
 * format ([ExportModel]), as [EXTRA_MODE] says. The exported file is
 * opened or created through the system's file picker; the app keeps no
 * lasting access to it.
 */
class GoogleActivity : ComponentActivity() {
    private var importUi by mutableStateOf<ImportUi>(ImportUi.Explain())
    private var exportUi by mutableStateOf<ExportUi>(ExportUi.Busy(""))
    private var importModel: ImportModel? = null
    private var exportModel: ExportModel? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importModel?.picked(uri.toString())
    }

    private val createFile = registerForActivityResult(ActivityResultContracts.CreateDocument(CSV)) { uri ->
        val model = exportModel ?: return@registerForActivityResult
        if (uri == null) model.cancelled() else model.created(uri.toString())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        secure()
        if (intent.getStringExtra(EXTRA_MODE) == MODE_EXPORT) {
            exportModel = ExportModel(ExportPlatform()) { exportUi = it }.also { it.start() }
        } else {
            importModel = ImportModel(ImportPlatform()) { importUi = it }.also { it.start() }
        }
        setContent { PasejoTheme { Content() } }
    }

    override fun onResume() {
        super.onResume()
        importModel?.resume()
    }

    @Composable
    private fun Content() {
        importModel?.let { model ->
            BackHandler { model.back() }
            ImportContent(
                importUi,
                model,
                onAutofill = { AutofillSettings.chooseService(this) },
                onPasswordSettings = ::openPasswordSettings,
                onChromeSettings = { AutofillSettings.openChrome(this, CHROME) },
            )
        }
        exportModel?.let { model -> ExportContent(exportUi, model) }
    }

    /**
     * The system's passwords and passkeys settings, where Google's
     * additional service is switched off; before Android 15, which adds
     * the intent for that page, the autofill service settings. Both take
     * the app's package as their data; Android 16 resolves the passwords
     * page only with it.
     */
    private fun openPasswordSettings() {
        val pasejo = Uri.parse("package:$packageName")
        launch(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                Intent(Settings.ACTION_CREDENTIAL_PROVIDER).setData(pasejo)
            } else {
                Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(pasejo)
            },
        )
    }

    private fun launch(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.import_settings_missing, Toast.LENGTH_LONG).show()
        }
    }

    private inner class ImportPlatform : AppPlatform(this@GoogleActivity), ImportEnvironment {
        // Providers name a CSV file text/csv, text/comma-separated-values,
        // or offer it as plain text or bytes.
        override fun pickFile() = pickFile.launch(arrayOf(CSV, "text/comma-separated-values", "text/plain", "application/octet-stream"))
        override fun readDocument(uri: String) = Documents.read(contentResolver, uri)
        override fun deleteDocument(uri: String) = Documents.delete(contentResolver, uri)
        override fun autofillMissing() = autofillStatus(AutofillSettings.service(this@GoogleActivity)).service is ServiceStatus.Missing
        override fun close() = finish()
    }

    private inner class ExportPlatform : AppPlatform(this@GoogleActivity), ExportEnvironment {
        override val exportForbidden: Boolean get() = app.managed.exportAllowed == false
        override fun createFile(name: String) = createFile.launch(name)
        override fun writeDocument(uri: String, bytes: ByteArray) = Documents.write(contentResolver, uri, bytes)
        override fun close() = finish()
    }

    companion object {
        const val EXTRA_MODE = "wtf.metio.pasejo.GOOGLE_MODE"
        const val MODE_IMPORT = "import"
        const val MODE_EXPORT = "export"
        private const val CSV = "text/csv"
        private const val CHROME = "com.android.chrome"

        fun intent(context: Context, mode: String): Intent = Intent(context, GoogleActivity::class.java).putExtra(EXTRA_MODE, mode)
    }
}
