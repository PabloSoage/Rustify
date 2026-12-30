package com.varuna.rustify

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

/** The back camera, looked at by the core (`codes.rs`): no Play Services, and nothing of what it sees is kept. */
@Composable
fun AndroidCodeCamera(onText: (String) -> Unit, onRefused: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val said by rememberUpdatedState(onText)
    val refused by rememberUpdatedState(onRefused)
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) allowed = true else refused() }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    if (!allowed) return
    val view = remember { PreviewView(context) }
    LaunchedEffect(owner) {
        val looking = Executors.newSingleThreadExecutor()
        var camera: ProcessCameraProvider? = null
        try {
            camera = ProcessCameraProvider.awaitInstance(context)
            val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
            val sizes = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
            val frames = ImageAnalysis.Builder().setResolutionSelector(sizes).build()
            frames.setAnalyzer(looking) { frame ->
                val texts = frame.use { f -> runCatching { runBlocking { middleOf(f).let { (side, luma) -> CoreRequests.codeRead(side, side, luma) } } }.getOrDefault(emptyList()) }
                texts.firstOrNull()?.let { text -> view.post { said(text) } }
            }
            camera.unbindAll()
            camera.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, frames)
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No back camera, or another app holds it.
            Log.w("CodeCamera", "no camera", e)
            refused()
        } finally {
            camera?.unbindAll()
            looking.shutdown()
        }
    }
    AndroidView({ view }, modifier)
}

/** The square in the middle of [frame], grey: its first plane is the brightness. */
private fun middleOf(frame: ImageProxy): Pair<Int, ByteArray> {
    val plane = frame.planes[0]
    val side = minOf(frame.width, frame.height)
    val (left, top) = (frame.width - side) / 2 to (frame.height - side) / 2
    val luma = ByteArray(side * side)
    val row = ByteArray(side * plane.pixelStride)
    for (y in 0 until side) {
        plane.buffer.position((top + y) * plane.rowStride + left * plane.pixelStride)
        val length = minOf(row.size, plane.buffer.remaining())
        plane.buffer.get(row, 0, length)
        for (x in 0 until side) luma[y * side + x] = row[x * plane.pixelStride]
    }
    return side to luma
}
