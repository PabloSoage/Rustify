// app/src/main/java/com/varuna/rustify/audio/YtDlpProxy.kt
package com.varuna.rustify.audio

import com.varuna.rustify.platform.NetworkProxy
import com.yausername.youtubedl_android.YoutubeDLRequest

/** yt-dlp is a program of its own: it is told the way out. */
internal fun YoutubeDLRequest.proxied(): YoutubeDLRequest = apply {
    NetworkProxy.now.value.takeIf { it.on }?.let { addOption("--proxy", it.url(byName = true)) }
}
