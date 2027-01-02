// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder

/**
 * A public key as people compare and pass it on: what it is for in plain
 * words, a short fingerprint as the one thing to read aloud, the full key
 * behind a tap, and Copy, Share and Show QR. [fingerprint] comes from
 * [KeyFingerprints.short]. With `onRotate`, the card also offers to
 * replace the key, after the person confirmed it.
 */
@Composable
fun KeyCard(
    purpose: String,
    publicKey: String,
    fingerprint: String,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
    onRotate: (() -> Unit)? = null,
) {
    var expanded by rememberSaveable(publicKey) { mutableStateOf(false) }
    var showingQr by rememberSaveable(publicKey) { mutableStateOf(false) }
    var confirmingRotation by rememberSaveable(publicKey) { mutableStateOf(false) }
    val context = LocalContext.current
    val shareTitle = stringResource(R.string.key_share_title)
    OutlinedCard(modifier.fillMaxWidth().testTag("key-card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(purpose, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                fingerprint,
                style = MaterialTheme.typography.headlineMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("key-fingerprint"),
            )
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("key-expand")) {
                Text(stringResource(if (expanded) R.string.key_hide_full else R.string.key_show_full))
            }
            if (expanded) {
                Text(keyTypeName(publicKey), Modifier.testTag("key-type"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SelectionContainer {
                    Text(publicKey, Modifier.testTag("key-full"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onCopy(publicKey) }, modifier = Modifier.testTag("key-copy")) {
                    Text(stringResource(R.string.action_copy))
                }
                TextButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, publicKey)
                        context.startActivity(Intent.createChooser(send, shareTitle))
                    },
                    modifier = Modifier.testTag("key-share"),
                ) { Text(stringResource(R.string.action_share)) }
                TextButton(onClick = { showingQr = true }, modifier = Modifier.testTag("key-qr")) {
                    Text(stringResource(R.string.action_show_qr))
                }
            }
            if (onRotate != null) {
                TextButton(onClick = { confirmingRotation = true }, modifier = Modifier.testTag("key-rotate")) {
                    Text(stringResource(R.string.key_rotate))
                }
            }
        }
    }
    if (showingQr) {
        AlertDialog(
            onDismissRequest = { showingQr = false },
            title = { Text(fingerprint, fontFamily = FontFamily.Monospace) },
            text = { QrCode(publicKey, stringResource(R.string.key_qr_description)) },
            confirmButton = { TextButton(onClick = { showingQr = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
    if (confirmingRotation && onRotate != null) {
        AlertDialog(
            onDismissRequest = { confirmingRotation = false },
            title = { Text(stringResource(R.string.key_rotate_title)) },
            text = { Text(stringResource(R.string.key_rotate_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingRotation = false
                        onRotate()
                    },
                    modifier = Modifier.testTag("key-rotate-confirm"),
                ) { Text(stringResource(R.string.key_rotate)) }
            },
            dismissButton = { TextButton(onClick = { confirmingRotation = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/**
 * The technical name of the key's type, shown only with the full key. A
 * post-quantum age recipient starts with `age1pq1`, which no classic X25519
 * recipient can, since Bech32 data holds no `1`.
 */
@Composable
private fun keyTypeName(publicKey: String): String {
    val ssh = KeyFingerprints.sshType(publicKey)
    return when {
        ssh != null -> stringResource(R.string.key_type_ssh, ssh)
        publicKey.startsWith("age1pq1") -> stringResource(R.string.key_type_age_post_quantum)
        publicKey.startsWith("age1") -> stringResource(R.string.key_type_age)
        else -> stringResource(R.string.key_type_other)
    }
}

/**
 * `text` as a QR code, dark modules on a light ground whatever the theme,
 * since scanners expect that contrast, with the quiet zone the standard
 * asks for.
 */
@Composable
fun QrCode(text: String, description: String, tag: String = "key-qr-code") {
    val modules = qrModules(text)
    Canvas(
        Modifier.fillMaxWidth().widthIn(max = 320.dp).aspectRatio(1f).testTag(tag).semantics { contentDescription = description },
    ) {
        val count = modules.size + 2 * QR_QUIET_ZONE
        val module = size.minDimension / count
        drawRect(Color.White, size = Size(module * count, module * count))
        modules.forEachIndexed { y, row ->
            row.forEachIndexed { x, dark ->
                if (dark) {
                    drawRect(
                        Color.Black,
                        topLeft = Offset((x + QR_QUIET_ZONE) * module, (y + QR_QUIET_ZONE) * module),
                        size = Size(module, module),
                    )
                }
            }
        }
    }
}

/** The modules a QR scanner wants around the code. */
const val QR_QUIET_ZONE = 4

/** The modules of `text` as a QR code at error correction level M, row by row, `true` for dark. */
fun qrModules(text: String): List<BooleanArray> {
    val matrix = Encoder.encode(text, ErrorCorrectionLevel.M, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix
    return (0 until matrix.height).map { y -> BooleanArray(matrix.width) { x -> matrix.get(x, y).toInt() == 1 } }
}
