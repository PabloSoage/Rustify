package com.varuna.rustify.ui

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.layout.ContentScale
import coil3.compose.LocalPlatformContext
import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.math.roundToInt

private const val SIDE = 48

/** How far the colours run, in pixels of those. */
private const val SPREAD = 2.4f

/**
 * [cover] out of focus, to go behind something. Softened once, small, and stretched: `Modifier.blur` does its work
 * again in every frame, which was a whole core on a computer that draws without a graphics card, and nothing at all
 * before Android 12.
 */
@Composable
fun SoftCover(cover: String, alpha: Float, modifier: Modifier = Modifier) {
    val context = LocalPlatformContext.current
    var soft by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(cover) {
        soft = try {
            pixelsOf(cover, context, SIDE)?.let { withContext(Dispatchers.Default) { pictureOf(soften(it, SIDE, SPREAD), SIDE) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SoftCover", "no backdrop from the cover", e)
            null
        }
    }
    soft?.let { Image(it, contentDescription = null, modifier, contentScale = ContentScale.Crop, alpha = alpha) }
}

/** A square of [side] by [side] pixels with each one the average of those around it, the nearer the heavier. */
internal fun soften(pixels: IntArray, side: Int, spread: Float): IntArray {
    val reach = (spread * 3).roundToInt()
    val weights = FloatArray(reach * 2 + 1) { exp(-(it - reach) * (it - reach) / (2 * spread * spread)) }
    val whole = weights.sum()
    /** Along one direction: `at(line, place)` is where a pixel is. The edge goes on past itself. */
    fun along(from: IntArray, at: (Int, Int) -> Int): IntArray {
        val to = IntArray(from.size)
        for (line in 0 until side) for (place in 0 until side) {
            var red = 0f
            var green = 0f
            var blue = 0f
            for (k in weights.indices) {
                val p = from[at(line, (place + k - reach).coerceIn(0, side - 1))]
                red += weights[k] * (p shr 16 and 0xFF)
                green += weights[k] * (p shr 8 and 0xFF)
                blue += weights[k] * (p and 0xFF)
            }
            fun level(sum: Float) = (sum / whole).roundToInt().coerceIn(0, 255)
            to[at(line, place)] = (0xFF shl 24) or (level(red) shl 16) or (level(green) shl 8) or level(blue)
        }
        return to
    }
    return along(along(pixels) { line, place -> line * side + place }) { line, place -> place * side + line }
}

private fun pictureOf(pixels: IntArray, side: Int): ImageBitmap {
    val picture = ImageBitmap(side, side)
    val canvas = Canvas(picture)
    val paint = Paint().apply { isAntiAlias = false }
    for (y in 0 until side) for (x in 0 until side) {
        paint.color = Color(pixels[y * side + x])
        canvas.drawRect(Rect(x.toFloat(), y.toFloat(), x + 1f, y + 1f), paint)
    }
    return picture
}
