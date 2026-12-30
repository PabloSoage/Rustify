// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/CodeReader.kt
package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource

/** What a camera is seeing, for as long as it is shown: [onText] gets what each code says, [onRefused] that it may not be used. */
typealias CodeCamera = @Composable (onText: (String) -> Unit, onRefused: () -> Unit, modifier: Modifier) -> Unit

private const val WIDEST = 1_400

/** What the QR codes in a picture's file say. */
internal suspend fun codesIn(file: ByteArray): List<String> {
    val whole = file.decodeToImageBitmap()
    val scale = minOf(1f, WIDEST.toFloat() / maxOf(whole.width, whole.height))
    val (w, h) = maxOf(1, (whole.width * scale).toInt()) to maxOf(1, (whole.height * scale).toInt())
    val small = ImageBitmap(w, h)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(small), Size(w.toFloat(), h.toFloat())) {
        // A code with nothing behind it is drawn on paper.
        drawRect(Color.White)
        drawImage(whole, dstSize = IntSize(w, h), filterQuality = FilterQuality.Medium)
    }
    val pixels = IntArray(w * h).also { small.readPixels(it) }
    val luma = ByteArray(pixels.size) { i ->
        val p = pixels[i]
        (((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8).toByte()
    }
    return CoreRequests.codeRead(w, h, luma)
}

/**
 * The function that lets somebody read a QR code: with the camera where there is one, and from a picture everywhere. [take]
 * says whether a text was what was being looked for; until one is, the camera goes on looking.
 */
@Composable
fun rememberCodeReader(title: String, take: suspend (String) -> Boolean): () -> Unit {
    val platform = LocalAppPlatform.current
    val camera = LocalAppServices.current.codeCamera
    val taking by rememberUpdatedState(take)
    var open by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<List<String>?>(null) }
    val pick = rememberOpenFile(listOf("image/*"), { _, bytes -> codesIn(bytes) }) { answer -> if (answer != null) picked = answer.getOrDefault(emptyList()) }
    LaunchedEffect(picked) {
        val said = picked ?: return@LaunchedEffect
        if (said.any { taking(it) }) open = false else platform.toast(Res.string.code_not_found)
        picked = null
    }
    if (open && camera != null) {
        var seen by remember { mutableStateOf<String?>(null) }
        var refused by remember { mutableStateOf(false) }
        // One text at a time, and the same one only once: a camera says it many times a second.
        LaunchedEffect(seen) { if (seen?.let { taking(it) } == true) open = false }
        Dialog({ open = false }, DialogProperties(usePlatformDefaultWidth = false)) {
            Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    if (refused) Text(stringResource(Res.string.code_no_camera), color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
                    else {
                        camera({ seen = it }, { refused = true }, Modifier.fillMaxSize())
                        Box(Modifier.fillMaxWidth(0.7f).widthIn(max = 360.dp).aspectRatio(1f).border(3.dp, AccentColor, rounded(24.dp)))
                    }
                }
                Row(Modifier.padding(8.dp)) {
                    TextButton(pick) { Text(stringResource(Res.string.code_from_picture), color = AccentColor) }
                    TextButton({ open = false }) { Text(stringResource(Res.string.cancel), color = Color.White) }
                }
            }
        }
    }
    return { if (camera != null) open = true else pick() }
}
