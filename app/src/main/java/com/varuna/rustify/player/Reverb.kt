package com.varuna.rustify.player

import kotlin.math.pow

/**
 * A room around the music: the engine's `effects/reverb.rs`, with the same numbers, so that a setting sounds alike on both. A
 * feedback delay network: eight lines that feed each other through a matrix that loses nothing, each turned down a little, with
 * a low-pass in every loop so that the highs die first.
 */
internal class Reverb(sampleRate: Int) {
    private class Line(size: Int, val gain: Float) {
        val buf = FloatArray(size)
        var at = 0
        var low = 0f
    }

    private val lines = Array(DELAYS_MS.size) { i ->
        Line((DELAYS_MS[i] / 1000 * sampleRate).toInt().coerceAtLeast(1), 10.0.pow(-3 * DELAYS_MS[i] / 1000 / LASTS_S).toFloat())
    }
    private val damping = StereoTools.onePole(DAMPING_HZ, sampleRate)
    private val floor = StereoTools.onePole(FLOOR_HZ, sampleRate)

    /** What the amount moves in a frame: 20 ms from none to all, or a slider would click. */
    private val step = 1f / (0.02f * sampleRate)
    private var amount = 0f
    private var bassL = 0f
    private var bassR = 0f
    private val out = FloatArray(DELAYS_MS.size)

    /** Interleaved stereo, in place; [wanted] from 0 to 1. */
    fun process(samples: FloatArray, wanted: Float, count: Int = samples.size) {
        var i = 0
        while (i + 1 < count) {
            amount += (wanted - amount).coerceIn(-step, step)
            val l = samples[i]
            val r = samples[i + 1]
            bassL = floor * bassL + (1 - floor) * l
            bassR = floor * bassR + (1 - floor) * r
            val inL = (l - bassL) * 0.5f
            val inR = (r - bassR) * 0.5f
            var sum = 0f
            for (k in lines.indices) {
                val line = lines[k]
                line.low = damping * line.low + (1 - damping) * line.buf[line.at]
                out[k] = line.low * line.gain
                sum += out[k]
            }
            val shared = sum * 2 / lines.size
            var roomL = 0f
            var roomR = 0f
            for (k in lines.indices) {
                val line = lines[k]
                line.buf[line.at] = (if (k % 2 == 0) inL else inR) + out[k] - shared
                line.at = if (line.at + 1 == line.buf.size) 0 else line.at + 1
                val heard = if (k % 4 < 2) out[k] else -out[k]
                if (k % 2 == 0) roomL += heard else roomR += heard
            }
            val dry = 1 - DRY_LOSS * amount
            samples[i] = l * dry + roomL * WET * amount
            samples[i + 1] = r * dry + roomR * WET * amount
            i += 2
        }
    }

    private companion object {
        val DELAYS_MS = doubleArrayOf(29.7, 37.1, 41.1, 43.7, 50.3, 56.9, 61.7, 68.3)
        const val LASTS_S = 2.4
        const val DAMPING_HZ = 4_500.0
        const val FLOOR_HZ = 180.0
        const val WET = 0.9f
        const val DRY_LOSS = 0.35f
    }
}
