package com.varuna.rustify.terminal

import com.jakewharton.mosaic.terminal.AnsiLevel
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.nav_search
import java.awt.image.BufferedImage
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TerminalTest {
    @Test
    fun aRowIsAsWideAsItIsAskedToBe() {
        for (text in listOf("", "Jóga", "Jo\u0301ga", "宇多田ヒカル", "a宇b多c", "🎵 song", "tab\there\u001b[31m")) {
            for (width in 0..14) assertEquals(width, widthOf(fit(text, width)), "“$text” in $width")
        }
        assertEquals("   ab", fit("ab", 5, toRight = true))
        assertEquals("Jóga", fit("Jo\u0301ga", 4))
        // What a title could do to the terminal it is written on.
        assertTrue('\u001b' !in fit("\u001b]0;title\u0007x", 20))
    }

    @Test
    fun aLongLineIsCutBetweenWords() {
        assertEquals(listOf("one two", "three"), wrap("one two three", 8))
        assertEquals(listOf("abcd", "efgh", "i"), wrap("abcdefghi", 4))
        assertTrue(wrap("宇多田ヒカルの歌", 5).all { widthOf(it) <= 5 })
    }

    @Test
    fun theTextsAreReadWithoutAScreen() {
        val before = java.util.Locale.getDefault()
        try {
            for ((code, said) in listOf("es" to "Buscar", "en" to "Search")) {
                java.util.Locale.setDefault(java.util.Locale.forLanguageTag(code))
                TextsWithoutScreen.install()
                Words.forget()
                assertEquals(said, Words[Res.string.nav_search])
                // Whoever asks without an environment gets this one too.
                assertEquals(said, kotlinx.coroutines.runBlocking { org.jetbrains.compose.resources.getString(Res.string.nav_search) })
            }
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun onlyTheRowsThatChangedAreWritten() {
        val painter = Painter(AnsiLevel.TRUECOLOR, { 10 }) {}
        assertTrue("one" in painter.difference(listOf("one", "two")))
        assertEquals("", painter.difference(listOf("one", "two")))
        val sent = painter.difference(listOf("one", "2$WIDE_REST"))
        assertTrue("one" !in sent && "2" in sent && WIDE_REST !in sent)
        assertTrue("\u001b[2;1H\u001b[2K" in painter.difference(listOf("one")))
    }

    private fun typed(vararg pieces: String): List<Input> = buildList {
        val keyboard = Keyboard(::add)
        pieces.forEach { keyboard.read(it.toByteArray()) }
        keyboard.settle()
    }

    @Test
    fun keysAreReadHoweverTheyCome() {
        assertEquals(listOf<Input>(Input.Key("ñ", "ñ"), Input.Key("宇", "宇")), typed("ñ宇"))
        assertEquals(listOf<Input>(Input.Key("Up"), Input.Key("Left", shift = true), Input.Key("PageDown"), Input.Key("Home")), typed("\u001b[A\u001b[1;2D\u001b[6~\u001bOH"))
        // Cut in the middle, as ssh may bring it.
        assertEquals(listOf<Input>(Input.Key("Right")), typed("\u001b", "[", "C"))
        assertEquals(listOf<Input>(Input.Key("Escape")), typed("\u001b"))
        assertEquals(listOf<Input>(Input.Key("c", ctrl = true), Input.Key("Enter"), Input.Key("Backspace")), typed("\u0003\r\u007f"))
        assertEquals(listOf<Input>(Input.Paste("a ñ\nb")), typed("\u001b[200~a ñ", "\rb\u001b[201~"))
        assertEquals(listOf(Input.Click(4, 2), Input.Wheel(0, 0, up = true)), typed("\u001b[<0;5;3M\u001b[<0;5;3m\u001b[<64;1;1M"))
        val split = "ñ".toByteArray()
        val heard = mutableListOf<Input>()
        Keyboard(heard::add).run { read(split.copyOf(1)); read(split.copyOfRange(1, 2)) }
        assertEquals(listOf<Input>(Input.Key("ñ", "ñ")), heard)
    }

    @Test
    fun theTerminalsAnswersAreNotKeys() {
        val said = mutableListOf<String>()
        val heard = mutableListOf<Input>()
        Keyboard(heard::add, said::add).read("\u001b_Gi=31;OK\u001b\\\u001b[?62;c".toByteArray())
        assertEquals(listOf("_Gi=31;OK", "[?62;c"), said)
        assertTrue(heard.isEmpty())
    }

    @Test
    fun theCursorPassesOverHeadings() {
        val rows = listOf(Entry("A", heading = true), Entry("1", run = {}), Entry("B", heading = true), Entry("Björk", run = {}))
        val page = Page("p", live = { rows })
        page.show(2)
        assertEquals(1, page.cursor)
        assertEquals(0, page.top)
        page.move(1, 2)
        assertEquals(3, page.cursor)
        page.move(-1, 2)
        assertEquals(1, page.cursor)
        page.move(100, 2)
        assertEquals(3, page.cursor)
        page.filter = "bjork"
        assertEquals(listOf("Björk"), assertNotNull(page.rows()).map { it.title })
        page.filter = "none"
        page.move(1, 2)
        assertNull(page.selected)
    }

    @Test
    fun aNoteIsLoudestInItsOwnBand() {
        val rate = 44_100
        val heard = spectrum(FloatArray(2048) { sin(2 * PI * 1000 * it / rate).toFloat() }, rate, 20)
        val expected = (20 * kotlin.math.ln(1000 / 40.0) / kotlin.math.ln(16_000 / 40.0)).toInt()
        assertEquals(expected, heard.indices.maxBy { heard[it] })
        assertTrue(spectrum(FloatArray(2048), rate, 20).all { it == 0f })
        assertEquals(20, spectrum(FloatArray(3), rate, 20).size)
    }

    @Test
    fun theBarFillsWithTheSong() {
        fun full(at: Long) = progress(at, 1000, 40).text.count { it == '█' }
        assertEquals(0, full(0))
        assertEquals(11, full(500))
        assertEquals(22, full(1000))
        for (at in 0L..1000L step 37) assertEquals(40, widthOf(progress(at, 1000, 40).text))
        assertEquals(40, widthOf(progress(5, 0, 40).text))
    }

    @Test
    fun aCoverIsDrawnInHalfCells() {
        val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB).apply { for (x in 0 until 64) for (y in 0 until 64) setRGB(x, y, if (y < 32) 0xFF0000 else 0x0000FF) }
        val rows = halfBlocks(image, 8, 4)
        assertEquals(4, rows.size)
        assertTrue(rows.all { it.text == "▀".repeat(8) })
        val sent = kitty(Picture(3, 2, 8, 4, ByteArray(9000)))
        assertTrue("m=1" in sent && "m=0" in sent && "\u001b[3;4H" in sent)
    }
}
