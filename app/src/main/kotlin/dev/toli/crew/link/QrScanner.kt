package dev.toli.crew.link

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dev.toli.crew.R
import java.util.concurrent.Executors

/** Camera preview that calls [onFound] on the main thread with the text of each QR code it sees, once per new text. Works offline. */
@Composable
fun QrScanner(modifier: Modifier = Modifier, onFound: (String) -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(hasCamera(context)) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> allowed = ok; refused = !ok }
    // The owner may have allowed the camera in Settings meanwhile.
    LifecycleResumeEffect(Unit) { allowed = hasCamera(context); onPauseOrDispose {} }

    Box(modifier, contentAlignment = Alignment.Center) {
        if (allowed) Viewfinder(onFound)
        else Column(Modifier.padding(24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Text(stringResource(R.string.scan_about), textAlign = TextAlign.Center)
            val activity = LocalActivity.current
            // After a second refusal Android no longer shows its question, so the only way is the settings page.
            val blocked = refused && activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == false
            Button(onClick = {
                if (blocked) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                else ask.launch(Manifest.permission.CAMERA)
            }) { Text(stringResource(if (blocked) R.string.open_settings else R.string.scan_allow)) }
        }
    }
}

private fun hasCamera(context: android.content.Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@Composable
private fun Viewfinder(onFound: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val found by rememberUpdatedState(onFound)
    val view = remember { PreviewView(context).apply { contentDescription = context.getString(R.string.scan_label) } }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var problem by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }

    DisposableEffect(owner) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val pending = ProcessCameraProvider.getInstance(context)
        val preview = Preview.Builder().build()
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        var over = false
        var last: String? = null
        pending.addListener({
            if (over) return@addListener
            try {
                preview.surfaceProvider = view.surfaceProvider
                analysis.setAnalyzer(worker) { frame ->
                    val text = frame.use(::readQr)
                    if (text != null) main.execute { if (!over && text != last) { last = text; found(text) } }
                }
                camera = pending.get().bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: Exception) {
                problem = true
            }
        }, main)
        onDispose {
            over = true
            analysis.clearAnalyzer()
            runCatching { if (pending.isDone) pending.get().unbind(preview, analysis) }
            worker.shutdown()
        }
    }
    LaunchedEffect(camera, torch) { camera?.cameraControl?.enableTorch(torch) }

    if (problem) {
        Text(stringResource(R.string.scan_problem), Modifier.padding(24.dp), textAlign = TextAlign.Center)
        return
    }
    Box {
        AndroidView({ view })
        if (camera?.cameraInfo?.hasFlashUnit() == true) {
            Surface(
                Modifier.align(Alignment.BottomEnd).padding(16.dp).toggleable(torch, role = Role.Switch) { torch = it },
                shape = androidx.compose.foundation.shape.CircleShape,
            ) { Text(stringResource(if (torch) R.string.light_off else R.string.light_on), Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) }
        }
    }
}

private fun readQr(frame: ImageProxy): String? {
    val y = frame.planes[0]
    val bytes = ByteArray(y.buffer.remaining()).also { y.buffer.get(it) }
    // The last row may be shorter than the stride.
    val rows = if (bytes.size >= y.rowStride * frame.height) frame.height else frame.height - 1
    return decodeQr(bytes, y.rowStride, frame.width, rows)
}

internal fun decodeQr(luma: ByteArray, stride: Int, width: Int, height: Int): String? = try {
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(luma, stride, height, 0, 0, width, height, false)))).text
} catch (_: ReaderException) {
    null
}
