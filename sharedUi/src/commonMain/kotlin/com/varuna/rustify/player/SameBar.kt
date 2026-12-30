// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/SameBar.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.SongInsight

/**
 * Two recordings of one song, bar against bar. Counting bars is not enough: one on stage has a longer entrance, another leaves a
 * chorus out. Their chords are laid one along the other instead, in whichever key each is played, and each bar gets its twin.
 */
class SameBar private constructor(private val a: Side, private val b: Side, private val toB: IntArray, private val toA: IntArray) {
    /** One of the two: where its bars start, in ms. */
    private class Side(val bars: List<Long>) {
        fun barAt(ms: Long): Int = bars.binarySearch(ms).let { if (it >= 0) it else (-it - 2).coerceAtLeast(0) }
    }

    /** The bar that sounds at [ms] of the first ([ofFirst]) or the second, and its twin in the other: where each starts. */
    fun at(ms: Long, ofFirst: Boolean): Pair<Long, Long> {
        val (from, to, twins) = if (ofFirst) Triple(a, b, toB) else Triple(b, a, toA)
        val bar = from.barAt(ms)
        return from.bars[bar] to to.bars[twins[bar]]
    }

    /** Where the bar [count] bars after the one at [ms] starts; null when the song ends before. */
    fun barsOn(ms: Long, count: Int, ofFirst: Boolean): Long? = (if (ofFirst) a else b).let { it.bars.getOrNull(it.barAt(ms) + count) }

    companion object {
        private const val FEWEST = 8
        private const val GAP = -0.5f

        /** Under this a bar they are not the same song, or it was heard badly. Among 20 real recordings, those of one song that match gave 0.24 to 0.6 and other songs 0.19 at most. */
        private const val ALIKE = 0.2f

        /** Null when the bars of one are not known, or when their chords have nothing to do with each other. */
        fun of(first: SongInsight, second: SongInsight): SameBar? {
            if (first.bars.size < FEWEST || second.bars.size < FEWEST) return null
            val x = halves(first)
            val y = halves(second)
            // In the key each is in: the shift under which they go together best.
            val best = (0 until 12).map { align(x, y, it) }.maxBy { it.score }
            if (best.score < ALIKE * minOf(x.size, y.size)) return null
            return SameBar(Side(first.bars), Side(second.bars), twins(x.size, best.pairs, y.size), twins(y.size, best.pairs.map { it.second to it.first }, x.size))
        }

        /** The chord that sounds at the start of each half of each bar. */
        private fun halves(song: SongInsight): List<IntArray> {
            fun at(ms: Long) = song.chords.binarySearchBy(ms) { it[0] }.let { if (it >= 0) it else -it - 2 }.let { song.chords.getOrNull(it)?.get(1)?.toInt() ?: SongInsight.NO_CHORD }
            return song.bars.mapIndexed { i, start ->
                val end = song.bars.getOrNull(i + 1) ?: song.durationMs.coerceAtLeast(start + 1)
                // A little after the start: a chord is heard to change around it, not on it.
                intArrayOf(at(start + (end - start) / 8), at(start + (end - start) * 5 / 8))
            }
        }

        private fun alike(x: Int, y: Int, shift: Int): Float {
            val a = SongInsight.rootOf(x)
            val b = SongInsight.rootOf(y)
            if (a == null || b == null) return if (a == b) 0.1f else -0.2f
            if ((a + shift) % 12 != b) return -0.6f
            return if (SongInsight.isMinor(x) == SongInsight.isMinor(y)) 1f else 0.4f
        }

        private class Laid(val score: Float, val pairs: List<Pair<Int, Int>>)

        /** The best way to lay one along the other; what one has before or after the other costs nothing. */
        private fun align(x: List<IntArray>, y: List<IntArray>, shift: Int): Laid {
            val w = y.size + 1
            val score = FloatArray((x.size + 1) * w)
            val way = ByteArray(score.size)
            for (i in 1..x.size) for (j in 1..y.size) {
                val at = i * w + j
                val both = score[at - w - 1] + (alike(x[i - 1][0], y[j - 1][0], shift) + alike(x[i - 1][1], y[j - 1][1], shift)) / 2
                val up = score[at - w] + if (j == y.size) 0f else GAP
                val left = score[at - 1] + if (i == x.size) 0f else GAP
                score[at] = maxOf(both, up, left)
                way[at] = if (both >= up && both >= left) 0 else if (up >= left) 1 else 2
            }
            val pairs = ArrayList<Pair<Int, Int>>()
            var i = x.size
            var j = y.size
            while (i > 0 && j > 0) when (way[i * w + j].toInt()) {
                0 -> { i--; j--; pairs += i to j }
                1 -> i--
                else -> j--
            }
            return Laid(score.last(), pairs.asReversed())
        }

        /** The twin of each of [size] bars. One that has none takes the place where it would be. */
        private fun twins(size: Int, pairs: List<Pair<Int, Int>>, others: Int): IntArray {
            val twins = IntArray(size) { -1 }
            pairs.forEach { (from, to) -> twins[from] = to }
            val first = twins.indexOfFirst { it >= 0 }
            if (first < 0) return IntArray(size) { minOf(it, others - 1) }
            for (i in first - 1 downTo 0) twins[i] = (twins[i + 1] - 1).coerceAtLeast(0)
            for (i in first until size) if (twins[i] < 0) twins[i] = (twins[i - 1] + 1).coerceAtMost(pairs.firstOrNull { it.first > i }?.second ?: (others - 1))
            return twins
        }
    }
}
