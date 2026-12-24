package com.varuna.rustify.metrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RecapMusicTest {
    private fun row(key: String, name: String, subtitle: String = "", plays: Int = 10, ms: Long = 10 * 240_000L) =
        TopRow(key = key, name = name, subtitle = subtitle, plays = plays, ms = ms)

    private val recap = Recap(
        year = 2026, minutes = 1, plays = 1, distinctArtists = 1,
        topArtist = row("ar", "Ado"),
        topTrack = row("4uLU6hMCjMI75M1A2tKUQC", "Song A", "Someone"),
        topAlbum = null,
        topArtists = emptyList(),
        topTracks = listOf(row("4uLU6hMCjMI75M1A2tKUQC", "Song A", "Someone"), row("1301WleyT98MSxVHPZCA6M", "Usseewa", "Ado")),
        peakMonth = null, peakWeekday = null, listener = ListenerType.NONE, longestStreakDays = 0,
    )

    @Test
    fun theArtistsCardPlaysTheirMostPlayedSong() {
        assertEquals("Usseewa", RecapMusic.songFor(RecapMusic.Card.TOP_ARTIST, recap)?.name)
        assertEquals("Song A", RecapMusic.songFor(RecapMusic.Card.MINUTES, recap)?.name)
        assertEquals("Usseewa", RecapMusic.songFor(RecapMusic.Card.WHEN, recap)?.name)
    }

    @Test
    fun theArtistsAndAlbumsPlayTheirOwnSongsAlsoOutsideTheTopOnes() {
        val artistSongs = listOf(
            row("0VjIjW4GlUZAMYd2vXMi3b", "Theirs", "Ado"),
            row("4uLU6hMCjMI75M1A2tKUQC", "Song A", "Someone"),
            row("3n3Ppam7vgaVa1iaRUc9Lp", "Third's", "Third"),
        )
        val full = recap.copy(
            artistSongs = artistSongs,
            albumSongs = listOf(artistSongs[2], row("n:x|y", "Imported"), row("7qiZfU4dY1lWllzX7mPBI3", "Album's", "Fourth")),
        )
        assertEquals("Theirs", RecapMusic.songFor(RecapMusic.Card.TOP_ARTIST, full)?.name)
        // Not the second artist's: the year's top song has been playing since the first card.
        assertEquals("Third's", RecapMusic.songFor(RecapMusic.Card.TOP_ARTISTS, full)?.name)
        // Nor the one the artists' card has just played, nor one that cannot play.
        assertEquals("Album's", RecapMusic.songFor(RecapMusic.Card.TOP_ALBUMS, full)?.name)
        assertNull(RecapMusic.songShown(RecapMusic.Card.TOP_ARTIST, recap))
    }

    @Test
    fun aSongThatCannotPlayIsNeverChosenAndEachIsPreparedOnce() {
        val imported = recap.withRows(emptyList(), listOf(row("n:x|y", "Imported", "Ado")) + recap.topTracks, emptyList())
        assertEquals("Song A", RecapMusic.songFor(RecapMusic.Card.TOP_TRACK, imported)?.name)
        assertEquals(listOf("Song A", "Usseewa"), RecapMusic.samples(imported).map { it.first.name })
    }

    @Test
    fun aListOfOneHasNoCardOfItsOwn() {
        val one = recap.withRows(listOf(row("ar", "Ado")), recap.topTracks.take(1), emptyList())
        assertEquals(
            listOf(RecapMusic.Card.MINUTES, RecapMusic.Card.TOP_TRACK, RecapMusic.Card.TOP_ARTIST, RecapMusic.Card.WHEN, RecapMusic.Card.SUMMARY),
            RecapMusic.cards(one),
        )
    }

    @Test
    fun theSampleStartsAThirdIn() {
        assertEquals(80_000L, RecapMusic.startMs(row("x", "x", plays = 2, ms = 480_000L)))
        assertEquals(45_000L, RecapMusic.startMs(row("x", "x", plays = 0, ms = 0)))
    }

    @Test
    fun aRowKeyedByNameIsNotPlayable() {
        assertNull(RecapMusic.trackOf(row("n:song|artist", "song")))
        assertEquals(listOf("Ado"), RecapMusic.trackOf(row("1301WleyT98MSxVHPZCA6M", "Usseewa", "Ado"))?.artists?.map { it.name })
    }
}
