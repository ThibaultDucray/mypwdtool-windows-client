package fr.tducray.mypwdtool.android

import android.Manifest
import android.content.pm.PackageManager
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import fr.tducray.mypwdtool.shared.resources.Res
import fr.tducray.mypwdtool.shared.resources.*
import org.jetbrains.compose.resources.stringResource
import java.util.concurrent.Executors

/** Bypasses `rememberLauncherForActivityResult`/`ActivityResultRegistry` for the camera
 * permission request — that path generates its own internal request code via `ComponentActivity`,
 * and on at least one Samsung One UI build this throws `IllegalArgumentException: Can only use
 * lower 16 bits for requestCode` on the very first call (reproduced live, 2026-09-09, on a fresh
 * install — so not a stale-counter issue, an OEM-specific bug in that androidx code path).
 * Requesting the permission directly with our own fixed, small request code sidesteps it
 * entirely. [MainActivity.onRequestPermissionsResult] forwards the result here. */
internal object CameraPermissionBridge {
    const val REQUEST_CODE = 4210
    var pendingCallback: ((Boolean) -> Unit)? = null

    fun onResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode != REQUEST_CODE) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        pendingCallback?.invoke(granted)
        pendingCallback = null
    }
}

/** Full-screen camera scanner for the "Add a device" pairing-code join flow — the Android
 * equivalent of Swift's iOS-only `QRScannerSheet` (VisionKit `DataScannerViewController`); macOS
 * has no camera-scan entry point either, matching that same platform split. Decodes with ZXing's
 * `MultiFormatReader` directly off CameraX's `ImageAnalysis` frames rather than pulling in ML Kit
 * (and its Google Play Services dependency) — `com.google.zxing:core` is already a dependency for
 * generating this device's own pairing-code QR (see build.gradle.kts). */
@Composable
fun QrScannerScreen(onScanned: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) {
            val activity = context as? android.app.Activity ?: return@LaunchedEffect
            CameraPermissionBridge.pendingCallback = { granted -> hasPermission = granted }
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.CAMERA), CameraPermissionBridge.REQUEST_CODE)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.common_back)) } },
                title = { Text(stringResource(Res.string.sync_scan_qr_title)) },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().then(Modifier.padding(padding)), contentAlignment = Alignment.Center) {
            if (hasPermission) {
                CameraPreview(onScanned = onScanned)
            } else {
                Icon(Icons.Filled.CameraAlt, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CameraPreview(onScanned: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val onScannedState = rememberUpdatedState(onScanned)
    var found by remember { mutableStateOf(false) }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            val analysisExecutor = Executors.newSingleThreadExecutor()
            val reader = MultiFormatReader()

            cameraProviderFuture.addListener({
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { proxy: ImageProxy ->
                    if (!found) {
                        decodeQr(proxy, reader)?.let { text ->
                            found = true
                            onScannedState.value(text)
                        }
                    }
                    proxy.close()
                }
                runCatching {
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            }, ContextCompat.getMainExecutor(ctx))

            previewView
        },
    )

    DisposableEffect(Unit) {
        onDispose { runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() } }
    }
}

/** Reads the Y-plane of a YUV_420_888 frame directly — the standard zero-copy approach for
 * feeding CameraX frames into ZXing without a full RGB conversion (luminance alone is enough for
 * a QR code's black/white modules). */
private fun decodeQr(proxy: ImageProxy, reader: MultiFormatReader): String? {
    val buffer = proxy.planes[0].buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val source = PlanarYUVLuminanceSource(
        bytes, proxy.width, proxy.height, 0, 0, proxy.width, proxy.height, false,
    )
    return try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    } catch (e: NotFoundException) {
        null
    } finally {
        reader.reset()
    }
}
