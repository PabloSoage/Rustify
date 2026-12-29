package com.varuna.rustify.terminal

import androidx.compose.runtime.mutableStateMapOf
import com.jakewharton.mosaic.text.AnnotatedString
import com.jakewharton.mosaic.text.SpanStyle
import com.jakewharton.mosaic.text.buildAnnotatedString
import com.jakewharton.mosaic.text.withStyle
import com.jakewharton.mosaic.ui.Color
import com.varuna.rustify.platform.httpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import javax.imageio.ImageIO

/** The covers, small: the terminal has two dots per cell, so 160 across is more than any screen shows. */
class Covers(private val scope: CoroutineScope) {
    private val http by lazy { httpClient() }
    private val asked = HashSet<String>()
    private val kept = mutableStateMapOf<String, BufferedImage>()
    private val pngs = HashMap<String, ByteArray>()

    /** Null until it is here; reading it from the screen asks for it. */
    fun of(url: String?): BufferedImage? {
        if (url.isNullOrBlank()) return null
        kept[url]?.let { return it }
        if (asked.add(url)) scope.launch {
            val image = withContext(Dispatchers.IO) { runCatching { ImageIO.read(ByteArrayInputStream(bytes(url)))?.let { shrink(it, SIDE, SIDE) } }.getOrNull() }
            if (image == null) return@launch
            if (kept.size >= MOST) { kept.clear(); pngs.clear(); asked.clear(); asked += url }
            kept[url] = image
        }
        return null
    }

    fun png(url: String?): ByteArray? {
        val image = of(url) ?: return null
        return pngs.getOrPut(url!!) { ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray() }
    }

    private suspend fun bytes(url: String): ByteArray = when {
        url.startsWith("http://") || url.startsWith("https://") -> http.get(url).readRawBytes()
        url.startsWith("file:") -> File(URI(url)).readBytes()
        else -> File(url).readBytes()
    }

    private companion object {
        const val SIDE = 320
        const val MOST = 80
    }
}

internal fun shrink(from: BufferedImage, width: Int, height: Int): BufferedImage {
    var image = from
    // By halves: straight to a tenth of the size it would only look at a few of the dots.
    while (image.width / 2 >= width && image.height / 2 >= height) image = scaled(image, image.width / 2, image.height / 2)
    return scaled(image, width, height)
}

private fun scaled(from: BufferedImage, width: Int, height: Int) = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).also { to ->
    val g = to.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.drawImage(from, 0, 0, width, height, null)
    g.dispose()
}

/** [image] in [columns] by [rows] cells, each its upper dot in the ink and its lower one in the paper. */
fun halfBlocks(image: BufferedImage, columns: Int, rows: Int): List<AnnotatedString> {
    val small = shrink(image, columns, rows * 2)
    fun colour(x: Int, y: Int) = small.getRGB(x, y).let { Color(it shr 16 and 255, it shr 8 and 255, it and 255) }
    return List(rows) { y ->
        buildAnnotatedString { for (x in 0 until columns) withStyle(SpanStyle(colour(x, 2 * y), colour(x, 2 * y + 1))) { append("▀") } }
    }
}
