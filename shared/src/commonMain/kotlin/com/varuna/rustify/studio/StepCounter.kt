// shared/src/commonMain/kotlin/com/varuna/rustify/studio/StepCounter.kt
package com.varuna.rustify.studio

import kotlin.math.sqrt

/**
 * How many steps a minute somebody takes, from how hard their phone is moved. A step is a bump that comes back at the
 * same distance, whatever pocket it is in: that distance is what the last seconds agree with themselves at.
 */
class StepCounter {
    private val g = FloatArray(SIZE)
    private val at = LongArray(SIZE)
    private var count = 0L
    private val read = ArrayDeque<Float>()

    /** One reading, in g. Gives the steps a minute once a second while somebody walks or runs, and null otherwise. */
    fun add(force: Float, atMs: Long): Float? {
        val i = (count % SIZE).toInt()
        // Asleep for a while, what came before is from other steps.
        if (count > 0 && atMs - at[((count - 1) % SIZE).toInt()] > 500) { count = 0; read.clear(); return add(force, atMs) }
        g[i] = force
        at[i] = atMs
        count++
        if (count < SIZE || count % EVERY != 0L) return null
        val now = measure()
        if (now == null) { read.clear(); return null }
        read.addLast(now)
        if (read.size > 5) read.removeFirst()
        return read.sorted()[read.size / 2]
    }

    private fun measure(): Float? {
        val first = (count % SIZE).toInt()
        val x = FloatArray(SIZE) { g[(first + it) % SIZE] }
        val perSecond = (SIZE - 1) * 1000f / (at[(first + SIZE - 1) % SIZE] - at[first]).coerceAtLeast(1)
        val mean = x.average().toFloat()
        for (i in x.indices) x[i] -= mean
        if (sqrt(x.sumOf { (it * it).toDouble() } / SIZE) < STILL) return null
        val from = (perSecond * 60 / MOST).toInt().coerceAtLeast(2)
        val to = (perSecond * 60 / LEAST).toInt().coerceAtMost(SIZE / 2)
        if (to <= from + 2) return null
        val like = FloatArray(to + 2) { lag -> if (lag < from - 1) 0f else likeness(x, lag) }
        val peaks = (from..to).filter { like[it] >= like[it - 1] && like[it] >= like[it + 1] && like[it] > SURE }
        val best = peaks.maxByOrNull { like[it] } ?: return null
        // Two steps are as alike as one, or more: a left foot is not a right one.
        val lag = peaks.firstOrNull { like[it] > like[best] * 0.75f && it * 2 in best - 2..best + 2 } ?: best
        val (a, b, c) = Triple(like[lag - 1], like[lag], like[lag + 1])
        val between = (a - 2 * b + c).let { if (it == 0f) 0f else (a - c) / (2 * it) }
        return perSecond * 60 / (lag + between)
    }

    private fun likeness(x: FloatArray, lag: Int): Float {
        var both = 0f
        var one = 0f
        var other = 0f
        for (i in 0 until SIZE - lag) {
            both += x[i] * x[i + lag]
            one += x[i] * x[i]
            other += x[i + lag] * x[i + lag]
        }
        return both / sqrt(one * other).coerceAtLeast(1e-9f)
    }

    companion object {
        const val LEAST = 80
        const val MOST = 220
        /** Six seconds of fifty a second. */
        private const val SIZE = 300
        private const val EVERY = 50L
        /** Moved less than this it is on a table, or in a car. */
        private const val STILL = 0.05
        private const val SURE = 0.4f
    }
}
