package com.varuna.rustify.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontFamily
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StyleSheetTest {
    @Test
    fun `the example is understood whole`() {
        val read = StyleSheet.read(StyleSheet.EXAMPLE)
        assertEquals(emptyList(), read.problems)
        with(read.style) {
            assertEquals(Color(0xFF9BE7FF), assertNotNull(colours).accent)
            assertEquals(Color(0xFF0B0E14), colours.background)
            assertEquals(Style.Back.Colours(listOf(Color(0xFF1B2A4A), Color(0xFF0B0E14))), back)
            assertEquals(FontFamily.Serif, font)
            assertEquals(1.05f, letter)
            assertEquals(1.25f, round)
            assertTrue(glass && floating)
        }
    }

    @Test
    fun `what does nothing is said, with its line`() {
        val read = StyleSheet.read(":root {\n  color: red;\n  accent-color: #zz0011;\n}\n/* two\nlines */ .track:hover { opacity: 1 }\n.card { border-radius: 4px }\nstray")
        assertEquals(listOf(2, 3, 6, 8), read.problems.map { it.line })
        assertEquals(0.25f, read.style.round)
        assertNull(read.style.colours)
    }

    @Test
    fun `colours that could not be read on are left out`() {
        val read = StyleSheet.read("body { background: white }")
        assertNull(read.style.colours)
        assertEquals(StyleSheet.UNREADABLE, read.problems.single().text)
        assertEquals(Style.Back.Plain, StyleSheet.read(":root { background-image: linear-gradient(#fff, #000) }").style.back)
    }

    @Test
    fun `half written, going round in circles or empty, it answers`() {
        for (css in listOf("", "{", "}", ".card {", ":root { --a: var(--b); --b: var(--a); accent-color: var(--a) }", "/*", ";;;{;:;}", ":root{accent-color:rgb(1,2)}", "a".repeat(100_000))) StyleSheet.read(css)
        assertEquals(Style.Back.Cover, StyleSheet.read("html{background-image:url('cover')}").style.back)
        assertEquals(Color(1f, 1f, 1f, 0.5f), StyleSheet.colourOf("rgb(100% 100% 100% / 50%)"))
        assertEquals(Color(0x80FF0000), StyleSheet.colourOf("#ff000080"))
    }

    @Test
    fun `the app's own can be read on, over the whitest cover too`() {
        Style.OWN.mapNotNull { it.colours }.forEach { assertNotNull(ColourTheme.parse(it.toJson()), it.name) }
        val back = Style.OWN.first { it.back == Style.Back.Cover }.colours!!.background
        val card = Color.White.copy(alpha = (0x2A - 0x12) * 1.5f / 0xFF).compositeOver(Color.White.copy(alpha = THROUGH).compositeOver(back))
        assertTrue(ColourTheme.contrast(Color.White, card) >= 4.5f, "${ColourTheme.contrast(Color.White, card)}")
    }
}
