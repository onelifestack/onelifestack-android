package com.onelifestack.android.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.util.Size
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.onelifestack.android.pairing.QrImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Camera preview that hands each QR it reads to [onCode] until that returns true (a code that isn't ours keeps it
 * scanning). CameraX frames are decoded by ZXing on the phone ([QrImage.decode], the Y plane only); nothing leaves
 * it. The camera is asked for only here; a refusal, or a phone without a usable camera, falls back to typing the
 * code ([onUnavailable]).
 */
@Composable
fun QrScanner(onCode: (String) -> Boolean, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val currentOnCode by rememberUpdatedState(onCode)
    val currentOnUnavailable by rememberUpdatedState(onUnavailable)
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (!ok) currentOnUnavailable()
    }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    if (!granted) {
        Text("OneLifeStack needs the camera only to read the code.")
        return
    }

    val owner = LocalLifecycleOwner.current
    val preview = remember { PreviewView(context) }
    DisposableEffect(owner) {
        val main = ContextCompat.getMainExecutor(context)
        val executor = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        val disposed = AtomicBoolean(false)
        val accepted = AtomicBoolean(false)
        val checking = AtomicBoolean(false) // one payload at a time on the main thread
        var analysisRef: ImageAnalysis? = null // set and read on the main thread
        future.addListener({
            if (disposed.get()) return@addListener // left the screen before the camera was ready: never bind
            try {
                val provider = future.get()
                val p = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                // the default (~640x480) leaves a QR on another phone's screen too few pixels to read
                val resolution = ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(
                        Size(QrImage.ANALYSIS_WIDTH, QrImage.ANALYSIS_HEIGHT),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                    ),
                ).build()
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolution)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysisRef = analysis
                analysis.setAnalyzer(executor) { proxy ->
                    val text = try {
                        if (accepted.get() || disposed.get()) {
                            null
                        } else {
                            // YUV_420_888: plane 0 is luminance with a pixel stride of 1; a QR reads at any rotation
                            val plane = proxy.planes[0]
                            val buf = plane.buffer
                            val y = ByteArray(buf.remaining()).also { buf.get(it) }
                            QrImage.decode(y, plane.rowStride, proxy.width, proxy.height)
                        }
                    } catch (e: RuntimeException) { // never let one frame end the app (analyzer thread)
                        Log.w("OneLifeStack", "frame skipped", e)
                        null
                    } finally {
                        proxy.close()
                    }
                    if (text != null && !accepted.get() && checking.compareAndSet(false, true)) {
                        main.execute {
                            if (!disposed.get() && currentOnCode(text)) accepted.set(true)
                            checking.set(false)
                        }
                    }
                }
                val selector = when {
                    provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                    provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                    else -> null
                }
                if (selector == null) {
                    currentOnUnavailable()
                    return@addListener
                }
                provider.unbindAll()
                provider.bindToLifecycle(owner, selector, p, analysis)
            } catch (e: Exception) { // no camera service, camera in use, bind refused
                Log.w("OneLifeStack", "camera unavailable", e)
                if (!disposed.get()) currentOnUnavailable()
            }
        }, main)
        onDispose {
            disposed.set(true)
            // no frame may be handed to the executor once it is shut down (RejectedExecutionException on a camera
            // thread): detach the analyzer first
            analysisRef?.clearAnalyzer()
            if (future.isDone) runCatching { future.get().unbindAll() }
            executor.shutdown()
        }
    }
    AndroidView({ preview }, Modifier.fillMaxWidth().height(320.dp))
}
