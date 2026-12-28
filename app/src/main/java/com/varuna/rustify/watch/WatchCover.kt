package com.varuna.rustify.watch

import android.content.Context
import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.varuna.rustify.bridge.FullTrack
import java.io.ByteArrayOutputStream

object WatchCover {
    /** Watches are 384 to 480 pixels across. */
    const val SCREEN = 400

    suspend fun of(context: Context, track: FullTrack, size: Int): ByteArray? {
        val url = track.album?.images?.firstOrNull()?.url?.ifBlank { null } ?: return null
        val asked = ImageRequest.Builder(context).data(url).size(size).allowHardware(false).build()
        val image = (SingletonImageLoader.get(context).execute(asked) as? SuccessResult)?.image ?: return null
        return ByteArrayOutputStream().also { image.toBitmap().compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
            .takeIf { it.size < WatchWords.MESSAGE_MAX - 1_000 }
    }
}
