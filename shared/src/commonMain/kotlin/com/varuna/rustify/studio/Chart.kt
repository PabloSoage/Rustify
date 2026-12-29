// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Chart.kt
package com.varuna.rustify.studio

import com.varuna.rustify.bridge.LyricLine
import com.varuna.rustify.bridge.SongInsight
import com.varuna.rustify.bridge.SongPartKind

/** A bar of a song as it is read off a stand: where it starts and the chords that begin in it, each at its beat. */
data class ChartBar(val startMs: Long, val chords: List<Pair<Int, Chord?>>, val part: SongPartKind? = null)

/** What is put on the stand: the bars of the song, its chords moved by [transpose] semitones. */
fun SongInsight.chart(transpose: Int = 0): List<ChartBar> {
    val count = meter ?: 4
    val starts = bars.ifEmpty { beats.drop(bar).chunked(count).map { it.first() } }
    if (starts.isEmpty()) return emptyList()
    val partAt = parts.associateBy { p -> starts.indexOfLast { it <= p.startMs + 200 }.coerceAtLeast(0) }
    var next = 0
    var sounding: Chord? = null
    return starts.mapIndexed { i, start ->
        val end = starts.getOrNull(i + 1) ?: Long.MAX_VALUE
        val here = ArrayList<Pair<Int, Chord?>>()
        // A chord that comes in just before its bar is of that bar.
        while (next < chords.size && chords[next][0] < end - EARLY_MS) {
            val (at, number) = chords[next++]
            val chord = Chord.of(number.toInt())?.up(transpose)
            if (chord == null && end - at > EARLY_MS * 4 && sounding != null) continue
            if (chord != null) {
                val beat = beats.count { it > start + EARLY_MS && it <= at + EARLY_MS }.coerceIn(0, count - 1)
                if (chord != sounding || here.isEmpty()) {
                    here.removeAll { it.first == beat }
                    here += beat to chord
                }
                sounding = chord
            }
        }
        // Every bar says its chord, so that one can come in anywhere.
        if (here.none { it.first == 0 }) here.add(0, 0 to (if (here.isEmpty()) sounding else chordBefore(start, transpose)))
        ChartBar(start, here, partAt[i]?.kind)
    }
}

private const val EARLY_MS = 120L

private fun SongInsight.chordBefore(ms: Long, transpose: Int): Chord? =
    chords.lastOrNull { it[0] <= ms }?.let { Chord.of(it[1].toInt()) }?.up(transpose)

/** The notes as they are written in this song once it is moved up by [transpose]. */
fun SongInsight.spelling(transpose: Int = 0): List<String> =
    SongInsight.notesOf(key?.takeIf { it in 0 until SongInsight.NO_CHORD }?.let { (it % 12 + transpose).mod(12) + it / 12 * 12 })

/** How long each chord of it sounds. */
fun SongInsight.chordWeights(): Map<Chord, Long> {
    val out = LinkedHashMap<Chord, Long>()
    chords.forEachIndexed { i, (start, number) ->
        val chord = Chord.of(number.toInt()) ?: return@forEachIndexed
        out[chord] = (out[chord] ?: 0L) + (chords.getOrNull(i + 1)?.get(0) ?: durationMs) - start
    }
    return out
}

/** The song as ChordPro, the text every songbook app reads: its chords over [lyrics], or by bars when there are none. */
fun chordPro(title: String, artist: String, insight: SongInsight, lyrics: List<LyricLine>, transpose: Int = 0, capo: Int = 0): String =
    buildString {
        fun tag(name: String, value: String) { if (value.isNotBlank()) append("{$name: ${value.replace("}", ")")}}\n") }
        tag("title", title)
        tag("artist", artist)
        insight.key?.let { key -> Chord.of(key)?.let { tag("key", it.up(transpose).name(insight.spelling(transpose)).plain()) } }
        insight.bpm?.let { tag("tempo", it.toInt().toString()) }
        insight.meter?.let { tag("time", "$it/4") }
        if (capo > 0) tag("capo", capo.toString())
        append('\n')
        val notes = insight.spelling(transpose - capo)
        val changes = insight.chords.mapNotNull { (at, number) -> Chord.of(number.toInt())?.let { at to it.up(transpose - capo).name(notes).plain() } }
        val sung = lyrics.filter { it.text.isNotBlank() }
        if (sung.isEmpty()) {
            var part: SongPartKind? = null
            insight.chart(transpose - capo).chunked(4).forEach { row ->
                row.firstNotNullOfOrNull { it.part }?.let { if (it != part) append("\n{comment: ${it.name.lowercase().replaceFirstChar(Char::uppercase)}}\n"); part = it }
                append(row.joinToString(" | ", "| ", " |\n") { bar -> bar.chords.joinToString(" ") { "[${it.second?.name(notes)?.plain() ?: "N.C."}]" } })
            }
            return@buildString
        }
        val before = changes.filter { it.first < sung.first().timeMs - 300 }
        if (before.isNotEmpty()) append(before.joinToString(" ") { "[${it.second}]" }).append("\n\n")
        sung.forEachIndexed { i, line ->
            val end = sung.getOrNull(i + 1)?.timeMs ?: Long.MAX_VALUE
            val text = line.text.replace("[", "(").replace("]", ")")
            var written = 0
            changes.filter { it.first >= line.timeMs - 300 && it.first < end - 300 }.forEach { (at, name) ->
                val place = placeOf(line, at, end, text).coerceAtLeast(written)
                append(text, written, place)
                append("[$name]")
                written = place
            }
            append(text, written, text.length).append('\n')
        }
    }

/** Which letter of [line] is sung at [at]: by its timed words, or by how much of it has gone by. */
private fun placeOf(line: LyricLine, at: Long, end: Long, text: String): Int {
    if (line.words.isNotEmpty()) {
        return line.words.firstOrNull { it.startMs + 60 >= at }?.from?.coerceIn(0, text.length) ?: text.length
    }
    val long = (minOf(end, line.timeMs + 8_000) - line.timeMs).coerceAtLeast(1)
    val guess = (text.length * (at - line.timeMs).coerceAtLeast(0) / long).toInt().coerceAtMost(text.length)
    // At the start of a word.
    return if (guess == 0) 0 else (text.lastIndexOf(' ', guess) + 1).coerceIn(0, text.length)
}

/** With plain letters: what other programs read. */
private fun String.plain() = replace('♯', '#').replace('♭', 'b')
