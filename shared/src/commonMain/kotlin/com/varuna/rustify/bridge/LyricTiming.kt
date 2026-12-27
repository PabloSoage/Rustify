package com.varuna.rustify.bridge

/**
 * Lyrics being timed by hand: each tap says that line [at] starts now. A line may be gone back to; what was timed after it and
 * would no longer come after it is to be timed again.
 */
data class LyricTiming(val lines: List<Line>, val at: Int = 0) {
    data class Line(val text: String, val timeMs: Long? = null)

    val timed: Int get() = lines.count { it.timeMs != null }
    val isDone: Boolean get() = lines.isNotEmpty() && timed == lines.size

    /** Line [at] starts at [positionMs]; the next one is waited for. */
    fun tap(positionMs: Long): LyricTiming = if (at !in lines.indices) this else timeAt(at, positionMs).copy(at = at + 1)

    /** Back to the last line tapped, which was too early or too late. */
    fun back(): LyricTiming {
        val to = (at - 1).coerceAtLeast(0)
        return copy(lines = lines.mapIndexed { i, l -> if (i == to) l.copy(timeMs = null) else l }, at = to)
    }

    fun goTo(line: Int): LyricTiming = copy(at = line.coerceIn(0, lines.size))

    /** Line [line] a little earlier or later, never before the one ahead of it. */
    fun nudge(line: Int, byMs: Long): LyricTiming {
        val now = lines.getOrNull(line)?.timeMs ?: return this
        val before = lines.take(line).lastOrNull { it.timeMs != null }?.timeMs ?: 0L
        return timeAt(line, (now + byMs).coerceAtLeast(before))
    }

    fun result(): LyricsResult =
        if (isDone) LyricsResult(synced = lines.map { LyricLine(it.timeMs!!, it.text) }, providerId = LyricsChain.MINE)
        else LyricsResult(plain = lines.joinToString("\n") { it.text }, providerId = LyricsChain.MINE)

    private fun timeAt(line: Int, ms: Long) = copy(
        lines = lines.mapIndexed { i, l ->
            when {
                i == line -> l.copy(timeMs = ms)
                i > line && (l.timeMs ?: 0L) < ms -> l.copy(timeMs = null)
                i < line && (l.timeMs ?: 0L) > ms -> l.copy(timeMs = null)
                else -> l
            }
        }
    )

    companion object {
        fun of(text: String): LyricTiming = LyricTiming(text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { Line(it) })

        /** The lyrics there are, with their times if they have them; an empty line between two is a pause, and stays out. */
        fun of(lyrics: LyricsResult?): LyricTiming {
            val synced = lyrics?.synced.orEmpty().filter { it.text.isNotBlank() }
            return if (synced.isEmpty()) of(lyrics?.plain.orEmpty()) else LyricTiming(synced.map { Line(it.text, it.timeMs) })
        }
    }
}

/** As a `.lrc` file, which every player reads. */
fun LyricsResult.toLrc(title: String, artist: String): String = buildString {
    appendLine("[ti:$title]")
    appendLine("[ar:$artist]")
    synced.forEach { line ->
        val hundredths = (line.timeMs.coerceAtLeast(0) + 5) / 10
        fun two(n: Long) = n.toString().padStart(2, '0')
        appendLine("[${two(hundredths / 6000)}:${two(hundredths / 100 % 60)}.${two(hundredths % 100)}]${line.text}")
    }
    if (synced.isEmpty()) append(plain.orEmpty())
}
