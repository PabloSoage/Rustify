package com.varuna.rustify.terminal

import java.text.Normalizer

/**
 * The second cell of a character two cells wide. The canvas gives each character one cell, and a Japanese title
 * would push the rest of its row to the right; the [Painter] leaves this one out.
 */
const val WIDE_REST = '\uE0FE'

/** Whether a terminal draws [code] two cells wide (East Asian Width W and F, and the emoji). */
fun isWide(code: Int): Boolean = code >= 0x1100 && (
    code <= 0x115F || code in 0x2E80..0x303E || code in 0x3041..0x4DBF || code in 0x4E00..0xA4CF ||
        code in 0xAC00..0xD7A3 || code in 0xF900..0xFAFF || code in 0xFE30..0xFE6F || code in 0xFF00..0xFF60 ||
        code in 0xFFE0..0xFFE6 || code in 0x1F300..0x1F64F || code in 0x1F680..0x1F6FF || code in 0x1F900..0x1F9FF || code in 0x20000..0x3FFFD
    )

/** [text] as cells: nothing that moves the cursor, no loose accents, and wide characters taking their two. */
private fun cells(text: String): List<String> = buildList {
    val clean = Normalizer.normalize(text, Normalizer.Form.NFC)
    var i = 0
    while (i < clean.length) {
        val code = clean.codePointAt(i)
        i += Character.charCount(code)
        when {
            code == '\t'.code || code == '\n'.code -> add(" ")
            Character.isISOControl(code) || code == WIDE_REST.code -> Unit
            Character.getType(code).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.ENCLOSING_MARK.toInt() || it == Character.FORMAT.toInt() } -> Unit
            isWide(code) -> { add(String(Character.toChars(code))); add(WIDE_REST.toString()) }
            else -> add(String(Character.toChars(code)))
        }
    }
}

fun widthOf(text: String): Int = cells(text).size

/** [text] in exactly [width] cells: cut with an ellipsis, or filled with spaces ([toRight]: before it). */
fun fit(text: String, width: Int, toRight: Boolean = false): String {
    if (width <= 0) return ""
    val all = cells(text)
    if (all.size <= width) {
        val rest = " ".repeat(width - all.size)
        return if (toRight) rest + all.joinToString("") else all.joinToString("") + rest
    }
    val kept = all.take(width - 1).toMutableList()
    // Half a wide character is none.
    if (all[width - 1] == WIDE_REST.toString()) kept[kept.lastIndex] = " "
    return kept.joinToString("") + "…"
}

/** [text] in rows of at most [width] cells, cut between words where there are any. */
fun wrap(text: String, width: Int): List<String> {
    if (width <= 0) return emptyList()
    val rows = mutableListOf<String>()
    var row = ""
    for (word in text.split(' ')) {
        var left = word
        while (widthOf(left) > width) {
            if (row.isNotEmpty()) { rows += row; row = "" }
            var cut = left.length
            while (widthOf(left.substring(0, cut)) > width) cut = left.offsetByCodePoints(cut, -1)
            if (cut == 0) return rows
            rows += left.substring(0, cut)
            left = left.substring(cut)
        }
        val joined = if (row.isEmpty()) left else "$row $left"
        if (widthOf(joined) > width) { rows += row; row = left } else row = joined
    }
    return rows + row
}

fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
