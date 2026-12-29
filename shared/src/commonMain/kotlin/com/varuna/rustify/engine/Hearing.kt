// shared/src/commonMain/kotlin/com/varuna/rustify/engine/Hearing.kt
package com.varuna.rustify.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * What each ear hears less of, found at home with the headphones one wears, and what makes up for it. It is a comparison
 * of one's own ears at each pitch: it says nothing of what a doctor's would.
 */
object Hearing {
    /** As `EAR_HZ` in the core. */
    val HZ = listOf(250, 500, 1_000, 2_000, 4_000, 8_000)

    /** How the ear itself hears softly at each of [HZ], in dB over 1 kHz (ISO 226, near the threshold): not a loss of anybody's. */
    private val USUAL = listOf(9f, 2f, 0f, -4f, -8f, 10f)
    private const val MOST = 12f

    /**
     * From the softest that was heard ([left] and [right], dB under full scale, one for each of [HZ]) to what is added. Half
     * of what is missing, as hearing aids do: a sound near what is heard needs help and a loud one does not. All of it at
     * zero or under, for nothing to clip.
     */
    fun gains(left: List<Float>, right: List<Float>): List<List<Float>> {
        val lost = listOf(left, right).map { ear -> ear.mapIndexed { i, heard -> heard - USUAL[i] } }
        val best = lost.flatten().sorted().let { it[it.size / 4] }
        val needs = lost.map { ear -> ear.map { ((it - best) / 2).coerceIn(0f, MOST) } }
        val most = needs.maxOf { it.max() }
        // Less than this is how well one pressed the button.
        if (most < 1.5f) return listOf(List(HZ.size) { 0f }, List(HZ.size) { 0f })
        return needs.map { ear -> ear.map { it - most } }
    }

    fun write(gains: List<List<Float>>): String = gains.joinToString(";") { it.joinToString(",") }

    /** What [write] wrote; null when it is not that, or does nothing. */
    fun read(text: String?): List<List<Float>>? {
        val gains = text?.split(";")?.map { ear -> ear.split(",").mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite)?.coerceIn(-24f, 24f) } }
        return gains?.takeIf { it.size == 2 && it.all { ear -> ear.size == HZ.size } && it.any { ear -> ear.any { g -> g != 0f } } }
    }

    /**
     * The steps of a test at one pitch in one ear: 10 dB softer each time it is heard and 5 louder when it is not, until the
     * same level is the softest heard twice.
     */
    class Steps(private val start: Float = -40f) {
        var level = start
            private set
        private val heardAt = HashMap<Float, Int>()
        private var turned = false
        private var asked = 0
        var found: Float? = null
            private set

        fun answer(heard: Boolean) {
            if (found != null) return
            asked++
            if (heard) {
                // Only a level come up to says anything: going down, one expects it.
                if (turned) heardAt[level] = (heardAt[level] ?: 0) + 1
                if ((heardAt[level] ?: 0) >= 2 || level <= SOFTEST) { found = level; return }
                level = (level - 10f).coerceAtLeast(SOFTEST)
            } else {
                turned = true
                if (level >= LOUDEST) { found = LOUDEST; return }
                level = (level + 5f).coerceAtMost(LOUDEST)
            }
            if (asked >= 24) found = heardAt.keys.minOrNull() ?: level
        }

        companion object {
            const val SOFTEST = -90f
            const val LOUDEST = -5f
        }
    }
}

/** Both ears' correction over interleaved stereo, where the engine does not do it (Android). As `stereo.rs`. */
class EarFilter(gains: List<List<Float>>, rate: Int) {
    private class Peak(hz: Double, db: Double, rate: Double) {
        private val b0: Double; private val b1: Double; private val b2: Double; private val a1: Double; private val a2: Double
        private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

        init {
            val a = 10.0.pow(db / 40)
            val w = 2 * PI * hz.coerceAtMost(rate * 0.45) / rate
            val alpha = sin(w) / (2 * 1.1)
            val a0 = 1 + alpha / a
            b0 = (1 + alpha * a) / a0; b1 = -2 * cos(w) / a0; b2 = (1 - alpha * a) / a0
            a1 = b1; a2 = (1 - alpha / a) / a0
        }

        fun run(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x; y2 = y1; y1 = if (y < 1e-25 && y > -1e-25) 0.0 else y
            return y
        }
    }

    private val ears = gains.map { ear -> ear.mapIndexedNotNull { i, db -> if (db == 0f) null else Peak(Hearing.HZ[i].toDouble(), db.toDouble(), rate.toDouble()) }.toTypedArray() }

    fun process(samples: FloatArray, count: Int = samples.size) {
        for (c in 0..1) {
            val peaks = ears[c]
            if (peaks.isEmpty()) continue
            var i = c
            while (i < count) {
                var x = samples[i].toDouble()
                for (peak in peaks) x = peak.run(x)
                samples[i] = x.toFloat()
                i += 2
            }
        }
    }
}
