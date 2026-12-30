package com.varuna.rustify.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily

/**
 * A style of one's own, written in the part of CSS that means something here. The app is not a page: there are three things to
 * dress, `:root`, `.card` and `.bar`, and [Read.problems] says every line that did nothing.
 */
object StyleSheet {
    data class Read(val style: Style, val problems: List<Problem>)

    data class Problem(val line: Int, val text: String)

    const val EXAMPLE = """:root {
  --night: #0b0e14;
  accent-color: #9be7ff;
  background-color: var(--night);
  /* or url(cover), for the song playing */
  background-image: linear-gradient(#1b2a4a, var(--night));
  font-family: serif;
  font-size: 105%;
}

.card {
  background-color: rgba(255, 255, 255, 0.08);
  border-radius: 20px;
}

img { border-radius: 8px; }

.bar { margin: 8px; }
"""

    /** What the app's own corners are, for a radius in pixels to be told in times of them. */
    private const val CARD = 16f
    private const val PICTURE = 5f

    fun read(css: String, name: String = "CSS"): Read {
        val problems = mutableListOf<Problem>()
        val text = css.take(LONGEST).replace(Regex("/\\*.*?(\\*/|$)", RegexOption.DOT_MATCHES_ALL)) { c -> "\n".repeat(c.value.count { it == '\n' }) }
        fun lineOf(at: Int) = text.substring(0, at.coerceIn(0, text.length)).count { it == '\n' } + 1

        class Said(val where: String, val what: String, val value: String, val line: Int)
        val all = mutableListOf<Said>()
        var at = 0
        while (at < text.length) {
            val open = text.indexOf('{', at)
            if (open < 0) {
                val rest = text.substring(at)
                if (rest.isNotBlank()) problems += Problem(lineOf(at + rest.indexOfFirst { !it.isWhitespace() }), rest.trim().take(60))
                break
            }
            val close = text.indexOf('}', open).let { if (it < 0) text.length else it }
            val selectors = text.substring(at, open)
            val line = lineOf(at + selectors.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0))
            val places = selectors.split(',').map { it.trim().lowercase() }.mapNotNull { s -> PLACES[s].also { if (it == null) problems += Problem(line, s.take(60)) } }
            var from = open + 1
            for (one in text.substring(open + 1, close).split(';')) {
                val here = lineOf(from + one.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0))
                from += one.length + 1
                if (one.isBlank()) continue
                val what = one.substringBefore(':').trim().lowercase()
                val value = one.substringAfter(':', "").trim().removeSuffix("!important").trim()
                if (value.isEmpty()) problems += Problem(here, one.trim().take(60)) else places.forEach { all += Said(it, what, value, here) }
            }
            at = close + 1
        }

        val named = all.filter { it.what.startsWith("--") }.associate { it.what to it.value }
        /** With each `var(--x)` put in its place; one that stands for another too, and not for ever. */
        fun whole(value: String): String {
            var now = value
            repeat(5) { now = VAR.replace(now) { m -> named[m.groupValues[1].lowercase()] ?: m.groupValues[2].ifBlank { "?" } } }
            return now
        }

        var style = Style(name)
        val plain = ColourTheme(name, "", Look.GREEN, Color(0xFF121212), Color(0xFF1E1E1E))
        var colours = plain
        for (said in all) {
            if (said.what.startsWith("--")) continue
            val value = whole(said.value)
            fun colour() = colourOf(value)?.takeIf { it.alpha == 1f }
            fun corner(of: Float) = pixels(value)?.let { (it / of).coerceIn(0f, 4f) }
            val done: Any? = when (said.where to said.what) {
                ROOT to "accent-color" -> colour()?.also { colours = colours.copy(accent = it) }
                ROOT to "background-color" -> colour()?.also { colours = colours.copy(background = it) }
                ROOT to "background", ROOT to "background-image" -> colour()?.also { colours = colours.copy(background = it) }
                    ?: backOf(value)?.also { style = style.copy(back = it) }
                ROOT to "font-family" -> fontOf(value)?.also { style = style.copy(font = it) }
                ROOT to "font-size" -> sizeOf(value)?.also { style = style.copy(letter = it) }
                CARDS to "background", CARDS to "background-color" -> colourOf(value)?.also {
                    if (it.alpha < 1f) style = style.copy(glass = true) else colours = colours.copy(card = it)
                }
                CARDS to "border-radius" -> corner(CARD)?.also { style = style.copy(round = it) }
                PICTURES to "border-radius" -> corner(PICTURE)?.also { style = style.copy(pictures = it) }
                BAR to "margin" -> pixels(value)?.also { style = style.copy(floating = it > 0f) }
                else -> null
            }
            if (done == null) problems += Problem(said.line, "${said.what}: ${said.value}".take(60))
        }
        // The words of the app are light: colours they could not be read on are left out, and said.
        val back = style.back
        if (back is Style.Back.Colours && back.from.any { ColourTheme.contrast(Color.White, it) < 7f }) {
            problems += Problem(all.last { it.what.startsWith("background") && it.where == ROOT }.line, UNREADABLE)
            style = style.copy(back = Style.Back.Plain)
        }
        if (colours != plain) {
            if (ColourTheme.parse(colours.toJson()) != null) style = style.copy(colours = colours)
            else problems += Problem(all.first { it.what.contains("color") || it.what == "background" }.line, UNREADABLE)
        }
        return Read(style, problems.sortedBy { it.line })
    }

    /** Stands for the reason, which the screen says in the reader's language. */
    const val UNREADABLE = "\u0000"

    private const val LONGEST = 20_000
    private const val ROOT = "root"
    private const val CARDS = "card"
    private const val PICTURES = "img"
    private const val BAR = "bar"
    private val PLACES = mapOf(":root" to ROOT, "html" to ROOT, "body" to ROOT, ".card" to CARDS, "img" to PICTURES, ".cover" to PICTURES, ".bar" to BAR)
    private val VAR = Regex("""var\(\s*(--[\w-]+)\s*(?:,([^()]*))?\)""", RegexOption.IGNORE_CASE)

    private fun pixels(value: String): Float? = if (value == "0") 0f else value.lowercase().removeSuffix("px").takeIf { it.length < value.length }?.trim()?.toFloatOrNull()?.takeIf { it in 0f..200f }

    private fun sizeOf(value: String): Float? {
        val v = value.lowercase()
        val times = when {
            v.endsWith("%") -> v.dropLast(1).toFloatOrNull()?.div(100f)
            v.endsWith("rem") -> v.dropLast(3).toFloatOrNull()
            v.endsWith("em") -> v.dropLast(2).toFloatOrNull()
            else -> pixels(v)?.div(16f)
        }
        return times?.takeIf { it in 0.7f..1.6f }
    }

    /** Of a list, the first there is here: the families of a system are not known by name. */
    private fun fontOf(value: String): FontFamily? = value.split(',').firstNotNullOfOrNull {
        when (it.trim().trim('"', '\'').lowercase()) {
            "serif", "ui-serif", "georgia", "times new roman" -> FontFamily.Serif
            "monospace", "ui-monospace", "courier new", "consolas" -> FontFamily.Monospace
            "sans-serif", "ui-sans-serif", "arial", "helvetica" -> FontFamily.SansSerif
            "cursive" -> FontFamily.Cursive
            "system-ui" -> FontFamily.Default
            else -> null
        }
    }

    private fun backOf(value: String): Style.Back? {
        val v = value.lowercase()
        if (v == "none") return Style.Back.Plain
        if (v.replace("\"", "").replace("'", "") == "url(cover)") return Style.Back.Cover
        val inside = v.takeIf { it.startsWith("linear-gradient(") && it.endsWith(")") }?.substringAfter('(')?.dropLast(1) ?: return null
        // The commas inside a colour do not part it.
        val parts = Regex(""",(?![^(]*\))""").split(inside).map { it.trim() }
        val stops = if (parts.first() == "to bottom" || parts.first() == "180deg") parts.drop(1) else parts
        val colours = stops.map { colourOf(it)?.takeIf { c -> c.alpha == 1f } ?: return null }
        return if (colours.size in 2..8) Style.Back.Colours(colours) else null
    }

    internal fun colourOf(value: String): Color? {
        val v = value.trim().lowercase()
        when (v) {
            "black" -> return Color.Black
            "white" -> return Color.White
            "transparent" -> return Color.Transparent
        }
        if (v.startsWith("#")) {
            val hex = v.drop(1).let { if (it.length == 3 || it.length == 4) it.map { c -> "$c$c" }.joinToString("") else it }
            if (hex.any { it !in "0123456789abcdef" }) return null
            return when (hex.length) {
                6 -> Color(0xFF000000 or hex.toLong(16))
                8 -> Color(hex.takeLast(2).toLong(16) shl 24 or hex.take(6).toLong(16))
                else -> null
            }
        }
        val parts = Regex("""rgba?\(([^()]*)\)""").matchEntire(v)?.groupValues?.get(1)?.split(',', ' ', '/')?.filter { it.isNotBlank() } ?: return null
        if (parts.size !in 3..4) return null
        val (r, g, b) = parts.take(3).map { p -> (if (p.endsWith("%")) p.dropLast(1).toFloatOrNull()?.times(2.55f) else p.toFloatOrNull())?.div(255f)?.takeIf { it in 0f..1f } ?: return null }
        val alpha = parts.getOrNull(3)?.let { p -> (if (p.endsWith("%")) p.dropLast(1).toFloatOrNull()?.div(100f) else p.toFloatOrNull())?.takeIf { it in 0f..1f } ?: return null } ?: 1f
        return Color(r, g, b, alpha)
    }
}
