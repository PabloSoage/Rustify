package com.varuna.rustify.engine

import com.varuna.rustify.platform.KeyValueStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The equaliser whose points are the listener's: twelve to begin with, each to be moved, narrowed, made a shelf or taken away.
 * The same filters on every platform (`equalizer.rs`), where the simple one is, on Android, the phone's own.
 */
object FineEqualizer {
    const val KEY_ON = "eq_fine"
    const val KEY_POINTS = "eq_points"

    const val MAX_DB = 12f
    const val MIN_HZ = 20f
    const val MAX_HZ = 20_000f
    const val MIN_Q = 0.3f
    const val MAX_Q = 8f
    const val MOST = 24

    /** As far from each other to the ear, and as wide as that distance. */
    val HZ = listOf(25f, 45f, 80f, 140f, 250f, 450f, 800f, 1_400f, 2_500f, 4_500f, 8_000f, 14_000f)
    const val Q = 1.7f

    /** Curves to begin from, in dB at each of [HZ]. */
    enum class Shape(vararg val db: Float) {
        FLAT(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        BASS_MORE(5f, 5.5f, 5f, 3.5f, 1.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        BASS_LESS(-8f, -7f, -5f, -3f, -1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        TREBLE_MORE(0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 2f, 3.5f, 4.5f, 5f),
        VOICES(-5f, -4f, -2.5f, -1f, 0f, 1f, 2f, 3.5f, 4f, 2.5f, 0f, -1.5f),
        SMALL_SPEAKERS(-12f, -9f, -2f, 4f, 4f, 1.5f, 0f, -1f, 0f, 1.5f, 2.5f, 3f),
        QUIETLY(5f, 5f, 4f, 2.5f, 1f, 0f, 0f, 0f, 0.5f, 1.5f, 3f, 4f);

        fun points(): List<EqBand> = HZ.mapIndexed { i, hz -> EqBand(FilterKind.PEAK, hz, db[i], Q) }
    }

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun isOn(settings: KeyValueStore): Boolean = settings.getBoolean(KEY_ON, false)

    fun points(settings: KeyValueStore): List<EqBand> =
        settings.getString(KEY_POINTS)?.let { text -> runCatching { json.decodeFromString<List<EqBand>>(text) }.getOrNull() }
            ?: Shape.FLAT.points()

    fun written(points: List<EqBand>): String = json.encodeToString(points.take(MOST))

    /** How much [points] raise [hz] all together, in dB: the curve on the screen, by the engine's own formulas. */
    fun response(points: List<EqBand>, hz: Float, rate: Double = 48_000.0): Float =
        points.sumOf { if (it.gainDb == 0f) 0.0 else response(it, hz.toDouble(), rate) }.toFloat()

    /** The Audio EQ Cookbook's filters. */
    private fun response(band: EqBand, hz: Double, rate: Double): Double {
        val a = 10.0.pow(band.gainDb / 40.0)
        val w = 2 * PI * band.freqHz.toDouble().coerceAtMost(rate * 0.49) / rate
        val c = cos(w)
        val alpha = sin(w) / (2 * band.q)
        val root = 2 * sqrt(a) * alpha
        val b: Triple<Double, Double, Double>
        val d: Triple<Double, Double, Double>
        when (band.kind) {
            FilterKind.PEAK -> {
                b = Triple(1 + alpha * a, -2 * c, 1 - alpha * a)
                d = Triple(1 + alpha / a, -2 * c, 1 - alpha / a)
            }
            FilterKind.LOW_SHELF -> {
                b = Triple(a * ((a + 1) - (a - 1) * c + root), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - root))
                d = Triple((a + 1) + (a - 1) * c + root, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - root)
            }
            FilterKind.HIGH_SHELF -> {
                b = Triple(a * ((a + 1) + (a - 1) * c + root), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - root))
                d = Triple((a + 1) - (a - 1) * c + root, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - root)
            }
        }
        val at = 2 * PI * hz / rate
        fun power(p: Triple<Double, Double, Double>): Double {
            val re = p.first + p.second * cos(at) + p.third * cos(2 * at)
            val im = p.second * sin(at) + p.third * sin(2 * at)
            return re * re + im * im
        }
        return 10 * log10(power(b) / power(d))
    }
}
