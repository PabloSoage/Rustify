package com.varuna.rustify.bridge

import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

/** What a song's lyrics are found by (`lyrics::Words`). */
@Serializable
data class LyricsWords(val trackId: String, val title: String, val artist: String, val text: String)

/** A song found by its lyrics, and the [line] that was meant (`lyrics::Line`). */
@Serializable
data class SaidLine(val trackId: String, val title: String, val artist: String, val line: String)

/**
 * The lyrics that have been seen, kept by the core: a downloaded song has its words without a connection, and a song is found by
 * a line of it. Nothing here fails: without them the lyrics are asked for as always.
 */
object KeptLyrics {
    private const val TAG = "KeptLyrics"

    suspend fun of(trackId: String): LyricsResult? = quietly("read") { CoreRequests.lyricsKept(trackId) }

    suspend fun keep(trackId: String, title: String, artist: String, lyrics: LyricsResult) {
        val text = if (lyrics.synced.isNotEmpty()) lyrics.synced.joinToString("\n") { it.text } else lyrics.plain.orEmpty()
        quietly("keep") { CoreRequests.lyricsKeep(LyricsWords(trackId, title, artist, text), lyrics) }
    }

    /** Empty for a word or two: they are in every song. */
    suspend fun find(query: String, most: Int = 8): List<SaidLine> = quietly("find") { CoreRequests.lyricsFind(query, most) }.orEmpty()

    private inline fun <T> quietly(what: String, ask: () -> T): T? = try {
        ask()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$what: ${e.message}")
        null
    }
}
