package com.varuna.rustify.ui.theme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.varuna.rustify.platform.KeyValueStore

/** The colour of what is on, chosen or playing. */
val AccentColor: Color get() = Look.accent

/** What the screens are drawn on. */
val AppBackground: Color get() = if (Look.black) Color.Black else Look.theme?.background ?: Color(0xFF121212)

/** One of the greys the app is drawn with, by its level (`0x1E` is a card), in the colours of the theme when there is one. */
fun tone(level: Int): Color = if (Look.style.glass && level > 0x12) Color.White.copy(alpha = (level - 0x12) * 1.5f / 0xFF) else solid(level)

/**
 * How the app looks (Settings, Appearance). [accent] and [black] are snapshot state: whatever drew
 * with them is drawn again when they change.
 */
object Look {
    val GREEN = Color(0xFF1DB954)
    /** Offered in Settings; all of them read on the dark background. */
    val COLOURS = listOf(GREEN, Color(0xFF4FC3F7), Color(0xFF7C9CFF), Color(0xFFB388FF), Color(0xFFFF80AB), Color(0xFFFF8A65), Color(0xFFFFB74D), Color(0xFFFFEB3B), Color(0xFF64FFDA), Color(0xFFE0E0E0))

    /** Kept as `#AARRGGBB`, or one of these two. */
    const val COVER = "cover"
    const val SYSTEM = "system"

    private const val KEY_ACCENT = "look_accent"
    private const val KEY_BLACK = "look_black"
    private const val KEY_SIZE = "look_size"
    private const val KEY_THEME = "look_theme"
    private const val KEY_STYLE = "look_style"
    private const val KEY_CSS = "look_css"
    private const val KEY_STILL = "look_still"

    /** How big everything is, in percent, where the system has no setting of its own for it: on a computer. */
    val SIZES = 80..150
    var size by mutableStateOf(100)
        private set

    fun setSize(prefs: KeyValueStore, percent: Int) {
        size = percent.coerceIn(SIZES)
        prefs.putInt(KEY_SIZE, size)
    }

    /** Nothing moves that does not have to: because it was asked for here, or in the system's settings. */
    val still: Boolean get() = stillChosen || stillSystem
    var stillChosen by mutableStateOf(false)
        private set
    var stillSystem by mutableStateOf(false)

    fun setStill(prefs: KeyValueStore, on: Boolean) {
        stillChosen = on
        prefs.putBoolean(KEY_STILL, on)
    }

    var accent by mutableStateOf(GREEN)
        private set
    var black by mutableStateOf(false)
        private set
    /** What the window shows along its top while that is not [AppBackground], for the frame around it on a computer. */
    var top by mutableStateOf<Color?>(null)

    /** Empty for the green it always was. */
    var choice by mutableStateOf("")
        private set

    /** Null for the greys it always had. */
    var theme by mutableStateOf<ColourTheme?>(null)
        private set

    var style by mutableStateOf(Style.OWN.first())
        private set
    /** The style sheet written, kept while another style is on. */
    var css by mutableStateOf("")
        private set

    fun dress(prefs: KeyValueStore, chosen: Style, system: Color?) {
        prefs.putString(KEY_STYLE, chosen.name)
        style = chosen
        wear(prefs, chosen.colours, system)
    }

    fun write(prefs: KeyValueStore, sheet: String, system: Color?) {
        css = sheet
        prefs.putString(KEY_CSS, sheet)
        dress(prefs, StyleSheet.read(sheet).style, system)
    }

    fun wear(prefs: KeyValueStore, chosen: ColourTheme?, system: Color?) {
        prefs.putString(KEY_THEME, chosen?.toJson().orEmpty())
        theme = chosen
        choose(prefs, chosen?.let { named(it.accent) }.orEmpty(), system)
    }

    fun load(prefs: KeyValueStore, system: Color?) {
        css = prefs.getString(KEY_CSS).orEmpty()
        val worn = prefs.getString(KEY_STYLE)
        style = Style.OWN.firstOrNull { it.name == worn } ?: if (worn == null || css.isBlank()) Style.OWN.first() else StyleSheet.read(css).style
        theme = ColourTheme.parse(prefs.getString(KEY_THEME).orEmpty())
        black = prefs.getBoolean(KEY_BLACK, false)
        stillChosen = prefs.getBoolean(KEY_STILL, false)
        size = prefs.getInt(KEY_SIZE, 100).coerceIn(SIZES)
        choice = prefs.getString(KEY_ACCENT).orEmpty()
        accent = colourOf(choice, system) ?: GREEN
    }

    fun choose(prefs: KeyValueStore, chosen: String, system: Color?) {
        prefs.putString(KEY_ACCENT, chosen)
        choice = chosen
        accent = colourOf(chosen, system) ?: GREEN
    }

    fun setBlack(prefs: KeyValueStore, on: Boolean) {
        prefs.putBoolean(KEY_BLACK, on)
        black = on
    }

    /** The cover's colour, when that is the choice; null (a grey cover, nothing playing) is the green. */
    fun fromCover(colour: Color?) {
        if (choice == COVER) accent = colour ?: GREEN
    }

    fun named(colour: Color): String = "#" + colour.value.shr(32).toString(16).padStart(8, '0')

    private fun colourOf(choice: String, system: Color?): Color? =
        if (choice == SYSTEM) system else choice.removePrefix("#").takeIf { it.length == 8 && choice != it }?.toLongOrNull(16)?.let { Color(it) }
}
