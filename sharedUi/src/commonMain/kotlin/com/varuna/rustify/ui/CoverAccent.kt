package com.varuna.rustify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.theme.Look
import kotlinx.coroutines.CancellationException

/** Pixels that can be read back: Android would decode into video memory otherwise. */
expect fun ImageRequest.Builder.readable(): ImageRequest.Builder

private const val SIDE = 24

/** Dresses the app in the colour of [cover] while that is the choice in Settings. */
@Composable
fun CoverAccent(cover: String?) {
    val context = LocalPlatformContext.current
    LaunchedEffect(cover, Look.choice) {
        if (Look.choice != Look.COVER) return@LaunchedEffect
        try {
            Look.fromCover(cover?.let { colourOf(it, context) }?.let { Color(0xFF000000 or it.toLong()) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("CoverAccent", "no colour from the cover", e)
        }
    }
}

/** The colour that stands out in [cover], 0xRRGGBB; null for a grey one. */
internal suspend fun colourOf(cover: String, context: PlatformContext): Int? {
    val request = ImageRequest.Builder(context).data(cover).size(SIDE * 2).readable().build()
    val painter = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.asPainter(context) ?: return null
    val small = ImageBitmap(SIDE, SIDE)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(small), Size(SIDE.toFloat(), SIDE.toFloat())) { with(painter) { draw(size) } }
    val pixels = IntArray(SIDE * SIDE)
    small.readPixels(pixels)
    return CoreRequests.accentOf(pixels)?.and(0xFFFFFF)
}
