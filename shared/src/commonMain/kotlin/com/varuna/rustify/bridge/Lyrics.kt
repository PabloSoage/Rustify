// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/Lyrics.kt
package com.varuna.rustify.bridge

import kotlinx.serialization.Serializable

/** A single synchronized lyric line, with its [words] when the source times each of them. */
@Serializable
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
)

/** What is sung from [startMs] to [endMs]: the characters [from] until [to] of its line's text. A word, or a syllable. */
@Serializable
data class LyricWord(val startMs: Long, val endMs: Long, val from: Int, val to: Int)

/**
 * How much of the line has been sung at [positionMs], in characters: 3.5 is halfway through the fourth. A line
 * without timed words is sung whole from its start.
 */
fun LyricLine.sungUntil(positionMs: Long): Float {
    if (words.isEmpty()) return if (positionMs >= timeMs) text.length.toFloat() else 0f
    val word = words.lastOrNull { it.startMs <= positionMs } ?: return 0f
    if (positionMs >= word.endMs) return word.to.toFloat()
    val part = (positionMs - word.startMs).toFloat() / (word.endMs - word.startMs)
    return word.from + part * (word.to - word.from)
}

/** Lyrics result: synced lines (empty if none) + a plain-text fallback, and who answered. */
@Serializable
data class LyricsResult(
    val synced: List<LyricLine> = emptyList(),
    val plain: String? = null,
    /** The provider's id ([LyricsProviders]), or [LyricsChain.LOCAL] for the file's own. */
    val providerId: String? = null
)

/** How long the last word of a line lasts when nothing says where it ends. */
private const val LAST_WORD_MS = 600L

private val lineStamp = Regex("""^\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

/** A word's stamp: `<00:12.50>` (enhanced LRC), or in square brackets inside the line, as some editors write it. */
private val wordStamp = Regex("""[<\[](\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?[>\]]""")

private fun MatchResult.stampMs(): Long {
    val (mm, ss, frac) = destructured
    return mm.toLong() * 60_000 + ss.toLong() * 1_000 + (frac.takeIf { it.isNotEmpty() }?.padEnd(3, '0')?.toLongOrNull() ?: 0L)
}

/**
 * Shared LRC parser: `[mm:ss.xx] text`.
 *
 * Also what files made by hand or by taggers carry (`17` §4, after Gramophone): several stamps on
 * one line for a repeated chorus (`[00:12.00][01:30.00]text`), stamps without a fraction
 * (`[01:02]`), a one-digit minute, and per-word stamps (`<00:12.50> word`), which become the line's
 * [LyricLine.words]. Tag lines such as `[ar:…]` have no time and are skipped.
 */
fun parseLrcText(lrc: String): List<LyricLine> {
    val lines = mutableListOf<LyricLine>()
    for (raw in lrc.lines()) {
        var rest = raw.trim()
        val times = mutableListOf<Long>()
        while (true) {
            val m = lineStamp.find(rest) ?: break
            times += m.stampMs()
            rest = rest.substring(m.value.length)
        }
        if (times.isEmpty()) continue
        val (text, words) = readWords(rest, times.first())
        times.forEach { t ->
            // The word stamps are the first repetition's: the others are sung the same, later.
            val shift = t - times.first()
            lines.add(LyricLine(t, text, if (shift == 0L) words else words.map { it.copy(startMs = it.startMs + shift, endMs = it.endMs + shift) }))
        }
    }
    // The last word of a line has no stamp after it: it is not held past the next line's start.
    val sorted = lines.sortedBy { it.timeMs }
    return sorted.mapIndexed { i, line ->
        val last = line.words.lastOrNull() ?: return@mapIndexed line
        val next = sorted.getOrNull(i + 1)?.timeMs ?: return@mapIndexed line
        if (last.endMs <= next || next <= last.startMs) line
        else line.copy(words = line.words.dropLast(1) + last.copy(endMs = next))
    }
}

/** The text of [rest] without its word stamps, spaces collapsed, and the words those stamps time. */
private fun readWords(rest: String, lineMs: Long): Pair<String, List<LyricWord>> {
    val stamps = wordStamp.findAll(rest).toList()
    if (stamps.isEmpty()) return rest.replace(Regex("\\s+"), " ").trim() to emptyList()
    // The empty pieces only say where the one before ends.
    val pieces = mutableListOf(TimedPiece(lineMs, null, rest.substring(0, stamps[0].range.first)))
    stamps.forEachIndexed { i, m ->
        val until = stamps.getOrNull(i + 1)?.range?.first ?: rest.length
        pieces += TimedPiece(m.stampMs(), null, rest.substring(m.range.last + 1, until))
    }
    return joinPieces(pieces)
}

/** A stretch of a line's text and when it is sung; without an end, it lasts until the next one. */
internal class TimedPiece(val startMs: Long, val endMs: Long?, val text: String)

/** The line those pieces make, spaces collapsed, and its words. */
internal fun joinPieces(pieces: List<TimedPiece>): Pair<String, List<LyricWord>> {
    val text = StringBuilder()
    val words = pieces.mapIndexedNotNull { i, piece ->
        var from = -1
        var to = 0
        for (c in piece.text) {
            if (c.isWhitespace()) {
                if (text.isNotEmpty() && text.last() != ' ') text.append(' ')
            } else {
                if (from < 0) from = text.length
                text.append(c)
                to = text.length
            }
        }
        if (from < 0) return@mapIndexedNotNull null
        val end = piece.endMs ?: pieces.getOrNull(i + 1)?.startMs ?: (piece.startMs + LAST_WORD_MS)
        LyricWord(piece.startMs, maxOf(end, piece.startMs), from, to)
    }
    return text.toString().trimEnd() to words
}

/** The line being sung at [positionMs]: the last one that has started, or -1 before the first. */
fun List<LyricLine>.indexAt(positionMs: Long): Int {
    var lo = 0
    var hi = size - 1
    var found = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].timeMs <= positionMs) {
            found = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return found
}
