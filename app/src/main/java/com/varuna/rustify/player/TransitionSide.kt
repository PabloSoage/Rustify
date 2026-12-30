// Media3's audio-processor API is @UnstableApi; this file is built on it.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.varuna.rustify.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.varuna.rustify.bridge.JniCore
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** One player's half of a transition (`transition::Side`): from its place in the song on, whatever the player is told meanwhile. */
class TransitionSide(private val always: Boolean = false) : BaseAudioProcessor() {
    /** [fromMs] and [lengthMs] are of the song, not of the clock. */
    class Part(val leaving: Boolean, val recipe: String, val fromMs: Long, val lengthMs: Long)

    /** Set before its place is heard by a second at least: what is on its way out has already been through here. */
    @Volatile var part: Part? = null

    /** This player's songs go through here; if not, the volumes are what there is. */
    @Volatile var handles = false
        private set

    private var side: JniCore.Side? = null
    private var doing: Part? = null
    /** The frame of the song that comes next. */
    private var at = 0L
    private var samples = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val pcm = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        handles = pcm && (always || part != null)
        return if (handles) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val channels = inputAudioFormat.channelCount
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val out = replaceOutputBuffer(bytes).order(ByteOrder.nativeOrder())
        val frames = bytes / channels / if (float) 4 else 2
        val rate = inputAudioFormat.sampleRate
        val now = part
        val from = now?.let { it.fromMs * rate / 1000 }
        if (from == null || at + frames <= from || (now !== doing && at > from + rate / 10)) {
            out.put(input)
        } else {
            if (now !== doing) {
                side?.end()
                side = JniCore.Side(now.leaving, now.recipe, (now.lengthMs * rate / 1000).toInt(), channels, rate)
                doing = now
            }
            // Up to its place, as it is.
            val before = (from - at).coerceIn(0, frames.toLong()).toInt() * channels
            val n = frames * channels - before
            if (samples.size < n) samples = FloatArray(n)
            if (float) {
                repeat(before) { out.putFloat(input.float) }
                for (k in 0 until n) samples[k] = input.float
            } else {
                repeat(before) { out.putShort(input.short) }
                for (k in 0 until n) samples[k] = input.short / 32768f
            }
            side?.process(samples, n)
            if (float) for (k in 0 until n) out.putFloat(samples[k])
            else for (k in 0 until n) out.putShort((samples[k] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort())
        }
        at += frames
        out.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val rate = inputAudioFormat.sampleRate.takeIf { it > 0 } ?: return
        val to = streamMetadata.positionOffsetUs * rate / 1_000_000
        // A change of speed passes by here too, and the song goes on where it was.
        if (abs(to - at) < rate / 10) return
        at = to
        letGo()
    }

    override fun onReset() = letGo()

    private fun letGo() {
        side?.end()
        side = null
        doing = null
    }
}
