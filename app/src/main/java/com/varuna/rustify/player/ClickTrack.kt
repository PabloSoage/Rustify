// Media3's audio-processor API is @UnstableApi; this file is built on it.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.varuna.rustify.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.varuna.rustify.studio.Clicks
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The metronome ([Clicks.now]) over the song, as `clicks.rs` puts it there in the core's engine. Before the speed, so
 * that it goes by the song's own time. Always in the chain: it can be turned on in the middle of a song.
 */
class ClickTrack(@Volatile var song: String? = null) : BaseAudioProcessor() {
    /** Of the song: where the next sample is. */
    private var fromUs = 0L
    private var frames = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) inputAudioFormat
        else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        fromUs = streamMetadata.positionOffsetUs
        frames = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size).order(ByteOrder.nativeOrder())
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val channels = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate
        val count = size / (channels * if (float) 4 else 2)
        val fromMs = fromUs / 1000.0 + frames * 1000.0 / rate
        frames += count
        val clicks = Clicks.now.value?.takeIf { it.first == song }?.second
        if (clicks == null) {
            out.put(inputBuffer)
        } else {
            val over = clicks.wave(fromMs, count, rate)
            val silent = ((clicks.silentUntilMs - fromMs) * rate / 1000).coerceIn(0.0, count.toDouble()).toInt()
            val input = inputBuffer.order(ByteOrder.nativeOrder())
            for (i in 0 until count) {
                val click = over?.get(i) ?: 0f
                repeat(channels) {
                    if (float) {
                        val x = input.float
                        out.putFloat((if (i < silent) 0f else x) + click)
                    } else {
                        val x = input.short.toFloat()
                        out.putShort(((if (i < silent) 0f else x) + click * 32767f).coerceIn(-32768f, 32767f).toInt().toShort())
                    }
                }
            }
        }
        out.flip()
    }
}

/** What the clicks alone sound like in [count] samples from [fromMs]; null when none falls there. */
internal fun Clicks.wave(fromMs: Double, count: Int, rate: Int): FloatArray? {
    val toMs = fromMs + count * 1000.0 / rate
    var i = beats.binarySearch((fromMs - Clicks.RINGS_MS).toLong()).let { if (it < 0) -it - 1 else it }
    var out: FloatArray? = null
    while (i < beats.size && beats[i] < toMs) {
        val beat = beats[i].toDouble()
        val (hz, loud) = Clicks.SOUNDS[(kinds.getOrNull(i) ?: Clicks.BEAT).coerceIn(0, 2)]
        val wave = out ?: FloatArray(count).also { out = it }
        val start = ((beat - fromMs) * rate / 1000).coerceAtLeast(0.0).toInt()
        val end = ((beat + Clicks.RINGS_MS - fromMs) * rate / 1000).toInt().coerceAtMost(count)
        for (n in start until end) {
            val t = (fromMs - beat) / 1000 + n.toDouble() / rate
            // Up in a millisecond, which keeps it from tearing, and down like wood.
            val shape = (t * 1000).coerceIn(0.0, 1.0) * exp(-t * 90)
            wave[n] += (sin(2 * PI * hz * t) * shape * loud).toFloat() * level
        }
        i++
    }
    return out
}
