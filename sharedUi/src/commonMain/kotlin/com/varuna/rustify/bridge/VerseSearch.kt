// sharedUi/src/commonMain/kotlin/com/varuna/rustify/bridge/VerseSearch.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.platform.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * A song by a verse of it that is remembered. YouTube Music's search looks in the lyrics too and seldom misses, but it says nothing of
 * why it answers each song: here each one's lyrics are read, and only the ones that say it are left, with the line.
 */
object VerseSearch {
    /** Fewer words are a title. */
    private const val WORDS = 4
    private const val LOOKED_AT = 6

    fun isVerse(query: String): Boolean = query.split(' ', ',').count { it.isNotBlank() } >= WORDS || query.count { it.code in 0x3040..0x9FFF } >= 6

    suspend fun find(query: String, search: suspend (String) -> List<YtmTrack>, lyrics: LyricsProvider = LrcLibProvider): List<SaidLine> {
        if (!isVerse(query)) return emptyList()
        return try {
            coroutineScope {
                search(query).distinctBy { it.title.lowercase() to it.artists.firstOrNull()?.name?.lowercase() }.take(LOOKED_AT).map { track ->
                    async {
                        val artist = track.artists.firstOrNull()?.name.orEmpty()
                        val words = lyrics.fetch(artist, track.title, track.durationSec) ?: return@async null
                        val text = words.synced.joinToString("\n") { it.text }.ifEmpty { words.plain.orEmpty() }
                        CoreRequests.lyricsLine(text, query)?.let { SaidLine(track.toFullTrack().id.orEmpty(), track.title, artist, it) }
                    }
                }.awaitAll().filterNotNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("VerseSearch", "not found: ${e.message}")
            emptyList()
        }
    }
}
