package com.varuna.rustify.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeMixesTest {
    private fun track(id: String, name: String, artist: String, isrc: String = "") = FullTrack(
        id = id, name = name, externalUri = "", explicit = false, durationMs = 1000, isrc = isrc,
        artists = listOf(SimpleArtist("", artist, "", null)), album = null,
    )

    private fun radio(prefix: String, artists: Int, each: Int) =
        (0 until artists * each).map { track("$prefix$it", "$prefix song $it", "$prefix artist ${it % artists}") }

    @Test
    fun oneFromEachRadioInTurnAndNoArtistTakesOver() {
        val mixes = HomeMixes.deal(listOf(radio("a", 10, 5), radio("b", 15, 5)), emptySet(), (0 until 10).map { "a artist $it" }.toSet())
        assertEquals(20, mixes.yours.size)
        assertTrue(mixes.yours.all { it.name.startsWith("a") })
        assertEquals(15, mixes.discoveries.size)
        assertEquals(15, mixes.discoveries.distinctBy { it.artists.first().name }.size)
    }

    @Test
    fun aRecordingIsThereOnceWhateverServiceItCameFrom() {
        val a = listOf(track("x", "One", "Someone", "ISRC1")) + radio("a", 20, 1)
        val b = listOf(track("ytm:y", "One (Remastered)", "someone"), track("z", "Uno", "Other", "ISRC1")) + radio("b", 20, 1)
        val mixes = HomeMixes.deal(listOf(a, b), emptySet(), emptySet())
        val ids = (mixes.yours + mixes.discoveries).map { it.id }
        assertTrue("x" in ids && "ytm:y" !in ids && "z" !in ids)
    }

    @Test
    fun whatWasHeardIsNoDiscoveryAndAHandfulIsNoMix() {
        val songs = radio("a", 20, 1)
        val mixes = HomeMixes.deal(listOf(songs), heard = songs.mapNotNull { it.id }.take(5).toSet(), familiar = emptySet())
        assertEquals(15, mixes.discoveries.size)
        assertEquals(HomeMixes.Mixes(), HomeMixes.deal(listOf(radio("a", 3, 1)), emptySet(), emptySet()))
        assertEquals(HomeMixes.Mixes(), HomeMixes.deal(emptyList(), emptySet(), emptySet()))
    }

    @Test
    fun theSongsAskedAboutAreFromServicesThatCanAnswer() {
        val top = listOf("4uLU6hMCjMI75M1A2tKUQC", "ytm:abcdefghijk", "local:/music/a.mp3")
        assertEquals(listOf<TrackRef>(TrackRef.Ytm("abcdefghijk")), HomeMixes.seeds(top, emptyList(), 1, withSpotify = false))
        assertEquals(2, HomeMixes.seeds(top, emptyList(), 1, withSpotify = true).size)
        val many = (10 until 40).map { "ytm:abcdefghi$it" }
        assertEquals(HomeMixes.seeds(many, many, 7, true), HomeMixes.seeds(many, many, 7, true))
        assertEquals(5, HomeMixes.seeds(many, many, 7, true).size)
    }
}
