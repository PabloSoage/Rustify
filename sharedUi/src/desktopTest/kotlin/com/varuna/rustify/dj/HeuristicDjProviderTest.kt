// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/dj/HeuristicDjProviderTest.kt
package com.varuna.rustify.dj

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class HeuristicDjProviderTest {
    private val playing = DjContext(emptyList(), emptyList(), nowPlaying = "Rick Astley — Never Gonna Give You Up", queuePreview = emptyList(), language = "en")

    private suspend fun seeds(request: String) = HeuristicDjProvider().plan(playing, request).seeds

    @Test
    fun whatItDoesNotRecogniseIsStillWhatWasAskedFor() = runBlocking {
        assertEquals(listOf(DjSeed(DjSeed.Type.QUERY, "Sunset drive")), seeds(" Sunset drive "))
    }

    @Test
    fun aMoodAnArtistAndNothingAreWhatTheyWere() = runBlocking {
        assertEquals(listOf(DjSeed(DjSeed.Type.MOOD, "chill")), seeds("something chill"))
        assertEquals(listOf(DjSeed(DjSeed.Type.ARTIST, "radiohead")), seeds("more like Radiohead"))
        assertEquals(listOf(DjSeed(DjSeed.Type.TRACK, playing.nowPlaying!!)), seeds(""))
    }
}