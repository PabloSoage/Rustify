// Media3's audio-processor API is @UnstableApi; this file is built on it.
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.varuna.rustify.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A song whose voice was taken out ([Karaoke]) comes in four channels, the song without it and the voice alone: as two,
 * with as much of the voice as one wants, moved while it plays (`voice::fold` in the core). First in the chain, so that
 * everything after it hears a song like any other. [sung] says that the song about to play is one of those.
 */
class VoiceBack(@Volatile var sung: Boolean = false) : BaseAudioProcessor() {
    /** How much is heard now, on its way to [Karaoke.level]. */
    private var level = 0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val pcm = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT || inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        // One's own quadraphonic record is left alone.
        if (inputAudioFormat.channelCount != 4 || !pcm || !sung) return AudioProcessor.AudioFormat.NOT_SET
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, 2, inputAudioFormat.encoding)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val frames = input.remaining() / if (float) 16 else 8
        val out = replaceOutputBuffer(frames * if (float) 8 else 4).order(ByteOrder.nativeOrder())
        val target = Karaoke.level.value
        // There in 20 ms, or moving it would click.
        val step = 1f / (inputAudioFormat.sampleRate / 50)
        repeat(frames) {
            level += (target - level).coerceIn(-step, step)
            if (float) {
                val (l, r) = input.float to input.float
                out.putFloat(l + input.float * level)
                out.putFloat(r + input.float * level)
            } else {
                val l = input.short
                val r = input.short
                out.putShort((l + input.short * level).coerceIn(-32768f, 32767f).toInt().toShort())
                out.putShort((r + input.short * level).coerceIn(-32768f, 32767f).toInt().toShort())
            }
        }
        out.flip()
    }

    override fun onFlush() {
        level = Karaoke.level.value
    }
}
