package com.varuna.rustify.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StandSongsTest {
    @Test
    fun onlyTheWordsCallThem() {
        assertTrue(callsStands(" JoJo\n"))
        assertTrue(callsStands("スタンド"))
        assertFalse(callsStands(""))
        assertFalse(callsStands("Queen - Killer Queen\nQueen - Bohemian Rhapsody"))
    }

    @Test
    fun everyLineIsAnArtistAndASong() {
        for (part in STAND_PARTS) {
            val lines = part.songs.lines()
            assertEquals(lines.distinct(), lines, part.name)
            for (line in lines) assertTrue(Regex("""\S.*\S - \S.*|\S - \S.*""").matches(line), line)
        }
    }
}
