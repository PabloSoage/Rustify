package com.varuna.rustify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.varuna.rustify.ui.theme.AppBackground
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

/** On a computer the window's frame goes on with the player's backdrop: [cover] blurred at half strength, or the dark over a video. */
@Composable
fun FrameLike(cover: String?, overVideo: Boolean) {
    if (LocalAppPlatform.current.kind != AppPlatform.Kind.DESKTOP) return
    val context = LocalPlatformContext.current
    LaunchedEffect(cover, overVideo, Look.black) {
        Look.top = if (overVideo) Color(0xFF0A0A0A) else cover?.let { pixelsOf(it, context) }?.let { half(it.take(SIDE * SIDE / 3), AppBackground) }
    }
    DisposableEffect(Unit) { onDispose { Look.top = null } }
}

/** The average of [pixels], halfway to [under]. */
internal fun half(pixels: List<Int>, under: Color): Color {
    fun average(shift: Int) = pixels.sumOf { it shr shift and 0xFF } / 255f / pixels.size
    return Color((average(16) + under.red) / 2, (average(8) + under.green) / 2, (average(0) + under.blue) / 2)
}

/** The colour that stands out in [cover], 0xRRGGBB; null for a grey one. */
internal suspend fun colourOf(cover: String, context: PlatformContext): Int? =
    pixelsOf(cover, context)?.let { CoreRequests.accentOf(it)?.and(0xFFFFFF) }

/** [side] by [side] pixels of [cover], 0xAARRGGBB. */
internal suspend fun pixelsOf(cover: String, context: PlatformContext, side: Int = SIDE): IntArray? {
    val request = ImageRequest.Builder(context).data(cover).size(side * 2).readable().build()
    val painter = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.asPainter(context) ?: return null
    val small = ImageBitmap(side, side)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(small), Size(side.toFloat(), side.toFloat())) { with(painter) { draw(size) } }
    val pixels = IntArray(side * side)
    small.readPixels(pixels)
    return pixels
}
