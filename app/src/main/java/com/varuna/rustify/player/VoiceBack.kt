// Media3's audio-processor API is @UnstableApi; this file is built on it.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.varuna.rustify.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A separated song ([Karaoke]) comes in four channels, the song without its voice and the voice alone, or in eight, every
 * part on its own: as two, with as much of each as one wants, moved while it plays (`voice::fold` in the core). First in
 * the chain, so that everything after it hears a song like any other. [sung] says that the song about to play is one of those.
 */
class VoiceBack(@Volatile var sung: Boolean = false) : BaseAudioProcessor() {
    /** How much of each part is heard now, on its way to [Karaoke.mix]. */
    private var levels = floatArrayOf(1f, 1f, 1f, 0f)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val pcm = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        // One's own quadraphonic record is left alone.
        if (inputAudioFormat.channelCount !in setOf(4, 8) || !pcm || !sung) return AudioProcessor.AudioFormat.NOT_SET
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, inputAudioFormat.encoding)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val pairs = inputAudioFormat.channelCount / 2
        val frames = input.remaining() / (pairs * if (float) 8 else 4)
        val out = replaceOutputBuffer(frames * if (float) 8 else 4).order(ByteOrder.nativeOrder())
        val target = Karaoke.mix.value.levels
        // There in 20 ms, or moving it would click.
        val step = 1f / (inputAudioFormat.sampleRate / 50)
        // Of four channels, the first two are everything but the voice, and always whole.
        val parts = if (pairs == 2) intArrayOf(-1, 3) else intArrayOf(0, 1, 2, 3)
        repeat(frames) {
            for (p in levels.indices) levels[p] += (target[p] - levels[p]).coerceIn(-step, step)
            var l = 0f
            var r = 0f
            for (part in parts) {
                val level = if (part < 0) 1f else levels[part]
                l += (if (float) input.float else input.short.toFloat()) * level
                r += (if (float) input.float else input.short.toFloat()) * level
            }
            if (float) {
                out.putFloat(l)
                out.putFloat(r)
            } else {
                out.putShort(l.coerceIn(-32768f, 32767f).toInt().toShort())
                out.putShort(r.coerceIn(-32768f, 32767f).toInt().toShort())
            }
        }
        out.flip()
    }

    override fun onFlush() {
        levels = Karaoke.mix.value.levels.copyOf()
    }
}
