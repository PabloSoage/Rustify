// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/Lyricsfile.kt
package com.varuna.rustify.bridge

/**
 * LRCLIB's `lyricsfile`: a song's lines and, when somebody timed them, the words of each. It is YAML, and
 * what LRCLIB writes of it is always the same few shapes, which is what this reads: a list of lines under
 * `lines:`, each with `text`, `start_ms`, `end_ms` and a list of `words` of the same three.
 *
 * Empty when it is not that, or when no line has its words timed: the plain LRC beside it says the rest.
 */
fun parseLyricsfile(yaml: String): List<LyricLine> {
    val rows = yaml.lines()
    val start = rows.indexOfFirst { it.trimEnd() == "lines:" }
    if (start < 0) return emptyList()

    val lines = mutableListOf<LyricLine>()
    var line: MutableMap<String, String>? = null
    val words = mutableListOf<MutableMap<String, String>>()
    fun close() {
        val at = line?.get("start_ms")?.toLongOrNull()
        if (at != null) {
            val pieces = words.mapNotNull { w ->
                TimedPiece(w["start_ms"]?.toLongOrNull() ?: return@mapNotNull null, w["end_ms"]?.toLongOrNull(), w["text"].orEmpty())
            }
            val (text, timed) = joinPieces(pieces)
            // A line whose words are not all timed keeps its own text, and is sung whole.
            val whole = line?.get("text").orEmpty().replace(Regex("\\s+"), " ").trim()
            lines += if (pieces.size == words.size && timed.isNotEmpty() && (whole.isEmpty() || same(whole, text))) LyricLine(at, text, timed)
            else LyricLine(at, whole)
        }
        line = null
        words.clear()
    }

    var lineIndent = -1
    for (row in rows.drop(start + 1)) {
        val body = row.trimStart()
        if (body.isEmpty()) continue
        val indent = row.length - body.length
        val item = body.startsWith("- ")
        if (lineIndent < 0) lineIndent = indent
        if (indent < lineIndent || (indent == lineIndent && !item)) break
        if (item && indent == lineIndent) {
            close()
            line = mutableMapOf()
        } else if (item) {
            words += mutableMapOf<String, String>()
        }
        val pair = if (item) body.drop(2).trimStart() else body
        val colon = pair.indexOf(':')
        if (colon <= 0) continue
        // A key of the line sits two columns in; anything deeper belongs to the word being read.
        val into = if (indent + (if (item) 2 else 0) <= lineIndent + 2) line else words.lastOrNull()
        into?.put(pair.substring(0, colon), scalar(pair.substring(colon + 1).trim()))
    }
    close()
    return if (lines.any { it.words.isNotEmpty() }) lines.sortedBy { it.timeMs } else emptyList()
}

private fun same(a: String, b: String) = a.filterNot { it.isWhitespace() } == b.filterNot { it.isWhitespace() }

/** A YAML scalar on one line: plain, in single quotes or in double ones. */
private fun scalar(value: String): String = when {
    value.length >= 2 && value.startsWith("'") && value.endsWith("'") -> value.substring(1, value.length - 1).replace("''", "'")
    value.length >= 2 && value.startsWith("\"") && value.endsWith("\"") -> unescape(value.substring(1, value.length - 1))
    else -> value
}

private fun unescape(s: String): String = buildString {
    var i = 0
    while (i < s.length) {
        val c = s[i++]
        if (c != '\\' || i >= s.length) {
            append(c)
            continue
        }
        val digits = when (val e = s[i++]) {
            'n' -> { append('\n'); 0 }
            't' -> { append('\t'); 0 }
            'x' -> 2
            'u' -> 4
            else -> { append(e); 0 }
        }
        if (digits > 0 && i + digits <= s.length) {
            s.substring(i, i + digits).toIntOrNull(16)?.let { append(it.toChar()) }
            i += digits
        }
    }
}
