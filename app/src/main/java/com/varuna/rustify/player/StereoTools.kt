// Media3's audio-processor and mixer APIs are @UnstableApi; this file is built on them.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.varuna.rustify.player

import android.content.Context
import com.varuna.rustify.bridge.JniCore
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.varuna.rustify.engine.EarFilter
import com.varuna.rustify.engine.Hearing
import com.varuna.rustify.engine.FineEqualizer
import com.varuna.rustify.engine.SceneKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow

/**
 * Stereo tools (`22` §7), the ones UAPP, Symfonium, Wavelet and Poweramp all have and Rustify did not:
 *
 * - **Crossfeed:** on headphones each ear hears only its own channel, which a hard-panned 60s record
 *   makes tiring. A little of the other channel, low-passed (the head shadows the highs) is fed in,
 *   as a loudspeaker in a room would; the Bauer/bs2b idea, at its usual 700 Hz and 4.5 dB.
 * - **Balance:** one side quieter, for an uneven ear or uneven earbuds.
 * - **Mono:** both channels mixed, for one earbud.
 * - **Voice reduction:** the centre (usually the voice) cancelled, the bass kept, for karaoke.
 *
 * A media3 processor in the PCM chain: 16-bit and float stereo, anything else passes untouched.
 * When none is on it reports itself inactive and media3 skips it entirely. Any of them on turns
 * offload off ([AudioOffload]) and counts as changing the samples for bit-perfect ([BitPerfect]).
 */
object StereoTools {
    private const val PREFS = "rustify_settings"

    data class Settings(
        val crossfeed: Boolean = false,
        /** -100 (left only) … 0 … 100 (right only). */
        val balance: Int = 0,
        val mono: Boolean = false,
        val voiceReduction: Boolean = false,
        /** 0 to 1, see [Reverb]. */
        val reverb: Float = 0f,
        /** What each ear needs, by the hearing test ([Hearing]); null for nothing. */
        val ears: List<List<Float>>? = null,
        /** The impulse response everything goes through, by its path. */
        val impulse: String = "",
        /** The music as heard somewhere else: the engine's own effects, through [JniCore.Scene]. */
        val scene: SceneKind = SceneKind.NONE,
        /** The points of the fine equaliser while it is on, as the core reads them. */
        val points: String = "",
    ) {
        val active: Boolean get() = crossfeed || balance != 0 || mono || voiceReduction || reverb > 0f || ears != null || impulse.isNotEmpty() || scene != SceneKind.NONE || points.isNotEmpty()
    }

    @Volatile var settings = Settings()
        private set

    fun load(context: Context): Settings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        settings = Settings(
            crossfeed = p.getBoolean("stereo_crossfeed", false),
            balance = p.getInt("stereo_balance", 0),
            mono = p.getBoolean("stereo_mono", false),
            voiceReduction = p.getBoolean("stereo_voice_reduction", false),
            reverb = p.getInt(com.varuna.rustify.engine.EffectsConfig.KEY_REVERB, 0).coerceIn(0, 100) / 100f,
            ears = Hearing.read(p.getString(com.varuna.rustify.engine.EffectsConfig.KEY_EARS, null)),
            impulse = p.getString(com.varuna.rustify.engine.EffectsConfig.KEY_IMPULSE, null).orEmpty(),
            scene = SceneKind.of(p.getString(com.varuna.rustify.engine.EffectsConfig.KEY_SCENE, null)),
            points = if (p.getBoolean(com.varuna.rustify.engine.EffectsConfig.KEY_EQ_ENABLED, false) && p.getBoolean(FineEqualizer.KEY_ON, false)) {
                p.getString(FineEqualizer.KEY_POINTS, null).orEmpty()
            } else "",
        )
        return settings
    }

    fun save(context: Context, s: Settings) {
        // The room and the effect have their own place (speed and pitch), the ears and the impulse response theirs: they are not this screen's to change.
        settings = s.copy(reverb = settings.reverb, ears = settings.ears, impulse = settings.impulse, scene = settings.scene, points = settings.points)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("stereo_crossfeed", s.crossfeed)
            .putInt("stereo_balance", s.balance.coerceIn(-100, 100))
            .putBoolean("stereo_mono", s.mono)
            .putBoolean("stereo_voice_reduction", s.voiceReduction)
            .apply()
    }

    fun isActive(context: Context): Boolean = load(context).active

    /** One-pole low-pass coefficient for [cutoffHz] at [sampleRate]. */
    fun onePole(cutoffHz: Double, sampleRate: Int): Float = exp(-2.0 * PI * cutoffHz / sampleRate).toFloat()

    /** Gains of (left, right) for a balance in -100…100: the side being turned away from goes down. */
    fun balanceGains(balance: Int): Pair<Float, Float> {
        val b = balance.coerceIn(-100, 100) / 100f
        return (if (b > 0) 1f - b else 1f) to (if (b < 0) 1f + b else 1f)
    }

    /** Filter memory, one per stream. */
    class State {
        var crossL = 0f
        var crossR = 0f
        var bass = 0f
    }

    private val CROSSFEED_GAIN = 10.0.pow(-4.5 / 20).toFloat()

    /**
     * Processes interleaved stereo [frames] in place. The arithmetic of the processor, kept apart
     * from buffers so it can be tested on its own.
     */
    fun process(samples: FloatArray, sampleRate: Int, s: Settings, st: State, count: Int = samples.size) {
        val aCross = onePole(700.0, sampleRate)
        val aBass = onePole(200.0, sampleRate)
        val (gl, gr) = balanceGains(s.balance)
        var i = 0
        while (i + 1 < count) {
            var l = samples[i]
            var r = samples[i + 1]
            if (s.voiceReduction) {
                val mid = (l + r) * 0.5f
                st.bass = aBass * st.bass + (1 - aBass) * mid
                val side = (l - r) * 0.5f
                l = side + st.bass
                r = -side + st.bass
            }
            if (s.mono) {
                val m = (l + r) * 0.5f
                l = m; r = m
            }
            if (s.crossfeed) {
                st.crossL = aCross * st.crossL + (1 - aCross) * l
                st.crossR = aCross * st.crossR + (1 - aCross) * r
                // Normalised so a centred (mono) signal keeps its level at low frequencies.
                val nl = (l + CROSSFEED_GAIN * st.crossR) / (1 + CROSSFEED_GAIN)
                val nr = (r + CROSSFEED_GAIN * st.crossL) / (1 + CROSSFEED_GAIN)
                l = nl; r = nr
            }
            samples[i] = l * gl
            samples[i + 1] = r * gr
            i += 2
        }
    }

    /** The media3 side: lives in the player's chain, reads [settings] at each configuration. */
    class Processor : BaseAudioProcessor() {
        private var state = State()
        private var room: Reverb? = null
        private var ears: Pair<List<List<Float>>, EarFilter>? = null
        private var convolver: Pair<String, JniCore.Convolver>? = null
        private var scene: JniCore.Scene? = null
        private var limiter: JniCore.Limiter? = null
        private var tuner: JniCore.Tuner? = null
        private var tuned = ""
        private var applied = Settings()
        private var scratch = FloatArray(0)

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            applied = settings
            val stereo = inputAudioFormat.channelCount == 2 &&
                (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT)
            return if (stereo && applied.active) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val format = inputAudioFormat
            val bytes = inputBuffer.remaining()
            val float = format.encoding == C.ENCODING_PCM_FLOAT
            val n = bytes / if (float) 4 else 2
            if (scratch.size < n) scratch = FloatArray(n)
            val inBuf = inputBuffer.order(ByteOrder.nativeOrder())
            if (float) for (k in 0 until n) scratch[k] = inBuf.float
            else for (k in 0 until n) scratch[k] = inBuf.short / 32768f
            // Read live: while the processor is in the chain, a change applies at once.
            applied = settings
            if (applied.impulse != convolver?.first.orEmpty()) {
                convolver?.second?.end()
                convolver = applied.impulse.takeIf { it.isNotEmpty() }?.let { it to JniCore.Convolver(it, format.sampleRate) }
            }
            if (applied.points.isNotEmpty() || tuner != null) {
                val filters = tuner ?: JniCore.Tuner(format.sampleRate).also { tuner = it; tuned = "" }
                if (tuned != applied.points) filters.set(applied.points.also { tuned = it })
                filters.process(scratch, n)
            }
            convolver?.second?.process(scratch, n)
            process(scratch, format.sampleRate, applied, state, n)
            if (applied.scene != SceneKind.NONE || scene != null) {
                (scene ?: JniCore.Scene(format.sampleRate).also { scene = it }).process(applied.scene.wire, scratch, n)
            }
            if (applied.reverb > 0f || room != null) {
                (room ?: Reverb(format.sampleRate).also { room = it }).process(scratch, applied.reverb, n)
            }
            applied.ears?.let { gains ->
                val filter = ears?.takeIf { it.first == gains }?.second ?: EarFilter(gains, format.sampleRate).also { ears = gains to it }
                filter.process(scratch, n)
            }
            (limiter ?: JniCore.Limiter(format.sampleRate).also { limiter = it }).process(scratch, n)
            val out = replaceOutputBuffer(bytes).order(ByteOrder.nativeOrder())
            if (float) for (k in 0 until n) out.putFloat(scratch[k])
            else for (k in 0 until n) out.putShort((scratch[k] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
            out.flip()
        }

        override fun onFlush() {
            state = State()
            room = null
            ears = null
            letGo()
        }

        override fun onReset() = letGo()

        private fun letGo() {
            convolver?.second?.end()
            convolver = null
            scene?.end()
            scene = null
            limiter?.end()
            limiter = null
            tuner?.end()
            tuner = null
        }
    }

    val processor = Processor()
}
