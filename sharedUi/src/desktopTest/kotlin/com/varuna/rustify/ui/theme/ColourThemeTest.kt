// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/ui/theme/ColourThemeTest.kt
package com.varuna.rustify.ui.theme

import androidx.compose.ui.graphics.Color
import com.varuna.rustify.bridge.RustifyJson
import kotlinx.serialization.json.JsonArray
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ColourThemeTest {
    @Test
    fun `every theme sent can be read on and is one of a kind`() {
        val json = File("../themes/themes.json").readText()
        val sent = ColourTheme.parseList(json)
        val refused = (RustifyJson.parseToJsonElement(json) as JsonArray).map { it.toString() }.filter { ColourTheme.parse(it) == null }
        assertEquals(emptyList(), refused, "not themes, or not legible")
        assertEquals(sent.size, sent.distinctBy { it.name.lowercase() }.size, "two with one name")
    }

    @Test
    fun `the app's own are legible and survive being written`() {
        ColourTheme.OWN.forEach { assertEquals(it, assertNotNull(ColourTheme.parse(it.toJson()), it.name)) }
    }

    @Test
    fun `one that is light or that hides its accent is refused`() {
        fun json(accent: String, back: String, card: String) = """{"name":"x","accent":"$accent","background":"$back","card":"$card"}"""
        assertNotNull(ColourTheme.parse(json("#5CC8FF", "#0D1620", "#16232F")))
        assertNull(ColourTheme.parse(json("#5CC8FF", "#FFFFFF", "#EEEEEE")))
        assertNull(ColourTheme.parse(json("#202830", "#0D1620", "#16232F")))
        assertNull(ColourTheme.parse(json("blue", "#0D1620", "#16232F")))
        assertNull(ColourTheme.parse("not json"))
    }

    @Test
    fun `without a theme the greys are the ones there were`() {
        assertEquals(Color(0xFF1E1E1E), tone(0x1E))
        val theme = ColourTheme.OWN.first()
        assertEquals(theme.background, theme.tone(0x12))
        assertEquals(theme.card, theme.tone(0x1E))
    }
}
