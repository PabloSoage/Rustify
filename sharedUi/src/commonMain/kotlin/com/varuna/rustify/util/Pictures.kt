// sharedUi/src/commonMain/kotlin/com/varuna/rustify/util/Pictures.kt
package com.varuna.rustify.util

import com.varuna.rustify.platform.httpClient
import com.varuna.rustify.ui.FileSink
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.isSuccess

/** A song's cover and Canvas loop, saved as files. */
object Pictures {
    private val http by lazy { httpClient { install(HttpTimeout) { requestTimeoutMillis = 60_000; connectTimeoutMillis = 15_000 } } }

    /** Where [cover] may be found, the largest first: Spotify serves the picture it was sent beside its 640 px copy. */
    fun sizes(cover: String): List<String> = listOf(cover.replace("ab67616d0000b273", "ab67616d000082c1"), cover).distinct()

    /** [artist] - [title] as a file name no system refuses. */
    fun fileName(artist: String, title: String, extension: String): String =
        listOf(artist, title).filter { it.isNotBlank() }.joinToString(" - ")
            .replace(Regex("""[\\/:*?"<>|\x00-\x1f]"""), "_").trim(' ', '.').take(120).ifEmpty { "Rustify" } + ".$extension"

    /** The first of [urls] that answers, written to [sink]; throws when none does. */
    suspend fun save(urls: List<String>, sink: FileSink) {
        for (url in urls) {
            val answer = http.get(url)
            if (answer.status.isSuccess()) return sink.write(answer.readRawBytes())
        }
        error("no picture at ${urls.last()}")
    }
}
