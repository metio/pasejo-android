// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource

/**
 * Saves the login the autofill service received into a store once the
 * person confirms; [SaveModel] decides what the screen shows.
 */
class SaveActivity : ComponentActivity() {
    private var ui by mutableStateOf<SaveUi>(SaveUi.Busy(""))
    private var model: SaveModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        secure()
        setContent { PasejoTheme { Content() } }
        val draft = (application as PasejoApp).pendingSaves.take(intent.getStringExtra(EXTRA_TOKEN)) ?: return finish()
        model = SaveModel(Environment(), draft) { ui = it }.also { it.start() }
    }

    @Composable
    private fun Content() {
        val model = model ?: return
        when (val ui = ui) {
            is SaveUi.Busy -> Busy(ui.text)
            is SaveUi.Message -> SaveMessageScreen(ui.text, model::cancel)
            is SaveUi.Form -> {
                SaveScreen(
                    stores = ui.stores,
                    store = ui.store,
                    name = ui.name,
                    username = ui.username,
                    url = ui.url,
                    problem = ui.problem,
                    onChoose = model::choose,
                    onSave = model::save,
                    onCancel = model::cancel,
                    certificates = ui.certificates,
                )
                val replacing = ui.replacing
                if (replacing != null) {
                    val label = ui.stores.firstOrNull { it.id == ui.store }?.label.orEmpty()
                    ConfirmDialog(
                        title = stringResource(R.string.save_replace_title, replacing),
                        text = stringResource(R.string.save_replace_message, replacing, label),
                        confirm = stringResource(R.string.action_replace),
                        onConfirm = model::replace,
                        onDismiss = model::keep,
                    )
                }
            }
            is SaveUi.Conflicts -> ConflictsScreen(
                label = ui.store.label,
                conflicts = ui.conflicts,
                problem = ui.problem,
                onRetry = model::retry,
                onDiscard = model::discard,
                onBack = model::cancel,
            )
        }
    }

    private inner class Environment : AppPlatform(this@SaveActivity), SaveEnvironment {
        override fun done(text: String) {
            Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
            finish()
        }

        override fun close() = finish()
    }

    companion object {
        /** The key of the login in [PasejoApp.pendingSaves]. */
        const val EXTRA_TOKEN = "wtf.metio.pasejo.SAVE_TOKEN"
    }
}
