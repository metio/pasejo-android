// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus

/**
 * Runs [content] so that no text leaves its fields while [forbidden] holds:
 * the selection menu offers neither Copy nor Cut, and writes to the
 * clipboard, such as a keyboard's copy shortcut, are dropped. Pasting and
 * selecting stay available.
 */
@Composable
fun NoCopy(forbidden: Boolean, content: @Composable () -> Unit) {
    if (!forbidden) return content()
    CompositionLocalProvider(
        LocalClipboard provides ReadOnlyClipboard(LocalClipboard.current),
        LocalTextToolbar provides WithoutCopy(LocalTextToolbar.current),
        content = content,
    )
}

/** A clipboard that reads from [clipboard] and ignores every write. */
class ReadOnlyClipboard(private val clipboard: Clipboard) : Clipboard {
    override suspend fun getClipEntry(): ClipEntry? = clipboard.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit

    override val nativeClipboard: NativeClipboard get() = clipboard.nativeClipboard
}

/** The selection menu of [toolbar] without its Copy and Cut actions. */
class WithoutCopy(private val toolbar: TextToolbar) : TextToolbar by toolbar {
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) = toolbar.showMenu(rect, null, onPasteRequested, null, onSelectAllRequested)

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
        onAutofillRequested: (() -> Unit)?,
    ) = toolbar.showMenu(rect, null, onPasteRequested, null, onSelectAllRequested, onAutofillRequested)

    override val status: TextToolbarStatus get() = toolbar.status
}
