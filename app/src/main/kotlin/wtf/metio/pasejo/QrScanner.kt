// SPDX-FileCopyrightText: The pasejo Authors
// SPDX-License-Identifier: 0BSD

package wtf.metio.pasejo

import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

/**
 * The text of a QR code in a frame, or `null` without one. `luminance`
 * holds `height` rows of `rowStride` bytes, of which the first `width` are
 * the picture; the last row may end with the picture.
 */
fun decodeQr(luminance: ByteArray, width: Int, height: Int, rowStride: Int): String? = try {
    val source = PlanarYUVLuminanceSource(luminance, rowStride, height, 0, 0, width, height, false)
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true)).text
} catch (_: ReaderException) {
    null
}

/**
 * Whether the camera stays dark after `error` until the person acts: a
 * device policy or a fault keeps it closed, or another app holds it. CameraX
 * opens it again by itself after any other error.
 */
fun keepsCameraClosed(error: CameraState.StateError): Boolean = error.type == CameraState.ErrorType.CRITICAL ||
    error.code == CameraState.ERROR_CAMERA_IN_USE || error.code == CameraState.ERROR_MAX_CAMERAS_IN_USE

/**
 * The camera's picture while it looks for a new device's approval link;
 * other QR codes are passed over. A link goes to [onLink] on the main
 * thread until that takes one, which ends the search. The frames are read
 * in memory and kept nowhere. [onUnavailable] hears that no camera opens.
 */
@Composable
fun QrScanner(onLink: (String) -> Boolean, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val take by rememberUpdatedState(onLink)
    val unavailable by rememberUpdatedState(onUnavailable)
    // A texture scrolls and clips with the screen around it, which a surface of its own does not.
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner) {
        val main = context.mainExecutor
        val worker = Executors.newSingleThreadExecutor()
        val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        // Read and written on the main thread only.
        var searching = true
        analysis.setAnalyzer(worker) { frame ->
            val text = frame.use(::qrIn)?.takeIf { approvalLinkOf(it) != null } ?: return@setAnalyzer
            main.execute {
                if (searching && take(text)) {
                    searching = false
                    analysis.clearAnalyzer()
                }
            }
        }
        var state: LiveData<CameraState>? = null
        var before: CameraState? = null
        // A camera that cannot open says so here, after it was bound. The
        // first state may still be the one an earlier scan ended with.
        val observer = Observer<CameraState> { current ->
            val error = current.error
            if (searching && current !== before && error != null && keepsCameraClosed(error)) unavailable()
        }
        val provider = ProcessCameraProvider.getInstance(context)
        provider.addListener({
            if (!searching) return@addListener
            try {
                val cameras = provider.get()
                val facing = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).first(cameras::hasCamera)
                val states = cameras.getCameraInfo(facing).cameraState
                before = states.value
                cameras.bindToLifecycle(owner, facing, preview, analysis)
                states.observe(owner, observer)
                state = states
            } catch (_: Exception) {
                // No camera to bind: the code can still be typed.
                unavailable()
            }
        }, main)
        onDispose {
            searching = false
            analysis.clearAnalyzer()
            state?.removeObserver(observer)
            if (provider.isDone) runCatching { provider.get().unbind(preview, analysis) }
            worker.shutdown()
        }
    }
    val description = stringResource(R.string.scan_description)
    AndroidView(
        factory = { view },
        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clipToBounds().testTag("scanner").semantics { contentDescription = description },
    )
}

/** The text of a QR code in the brightness plane of `frame`. */
private fun qrIn(frame: ImageProxy): String? {
    val plane = frame.planes[0]
    val luminance = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
    return decodeQr(luminance, frame.width, frame.height, plane.rowStride)
}
