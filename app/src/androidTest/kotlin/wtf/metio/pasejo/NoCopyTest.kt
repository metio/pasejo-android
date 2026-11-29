// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import wtf.metio.pasejo.core.PasswordOptions

@RunWith(AndroidJUnit4::class)
class NoCopyTest {
    @get:Rule
    val compose = createComposeRule()

    /** Records what reaches the clipboard instead of writing to the system's. */
    private class Recording : Clipboard {
        val written = mutableListOf<ClipEntry?>()

        override suspend fun getClipEntry(): ClipEntry? = null

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            written += clipEntry
        }

        override val nativeClipboard: NativeClipboard =
            InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }

    private fun copyTheValue(allowCopy: Boolean): Recording {
        val clipboard = Recording()
        compose.setContent {
            CompositionLocalProvider(LocalClipboard provides clipboard) {
                PasejoTheme {
                    EditSecretScreen(
                        name = "", value = "hunter2", new = true,
                        defaults = PasswordOptions(
                            length = 20u, numbers = true, lowercaseLetters = true, uppercaseLetters = true,
                            symbols = false, spaces = false, excludeSimilarCharacters = true, strict = true,
                        ),
                        saveProblem = null, onSave = { _, _ -> }, onBack = {},
                        allowCopy = allowCopy,
                    )
                }
            }
        }
        val field = compose.onNodeWithTag("edit-value")
        field.performTextInputSelection(TextRange(0, "hunter2".length))
        field.performSemanticsAction(SemanticsActions.CopyText)
        compose.waitForIdle()
        return clipboard
    }

    @Test
    fun aValueCanBeCopiedWhileCopyingIsAllowed() {
        assertEquals(1, copyTheValue(allowCopy = true).written.size)
    }

    @Test
    fun aValueStaysInTheFormWhileCopyingIsForbidden() {
        assertEquals(emptyList<ClipEntry?>(), copyTheValue(allowCopy = false).written)
    }
}
