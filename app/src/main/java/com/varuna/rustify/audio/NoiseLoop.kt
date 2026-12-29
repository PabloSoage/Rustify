package com.varuna.rustify.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.studio.NoiseSound
import java.io.File
import java.io.RandomAccessFile

/** The core's noise and beats under the music: its file round and round, with no gap where it begins again. */
class NoiseLoop(context: Context) {
    private val folder = File(context.applicationContext.cacheDir, "noise")
    private var playing: Playing? = null

    suspend fun play(sound: NoiseSound?, level: Float) {
        playing?.takeIf { it.sound == sound && it.isAlive }?.let { it.level = level; return }
        val file = sound?.takeIf { !it.isSilent }?.let { File(CoreRequests.noiseFile(folder.path, it)) }
        synchronized(this) {
            playing?.stop = true
            playing = if (sound != null && file != null) Playing(sound, file, level).also { it.start() } else null
        }
    }

    private class Playing(val sound: NoiseSound, private val file: File, @Volatile var level: Float) : Thread("noise") {
        @Volatile var stop = false

        override fun run() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
            val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(format).setBufferSizeInBytes(RATE * 4).build()
            try {
                RandomAccessFile(file, "r").use { from ->
                    val piece = ByteArray(16_384)
                    var gain = 0f
                    from.seek(HEADER)
                    track.setVolume(0f)
                    track.play()
                    while (!stop || gain > 0.01f) {
                        gain += ((if (stop) 0f else level) - gain) * 0.35f
                        track.setVolume(gain)
                        val n = from.read(piece)
                        if (n <= 0) from.seek(HEADER) else if (track.write(piece, 0, n) < 0) return
                    }
                    track.pause()
                    track.flush()
                }
            } catch (e: Exception) {
                android.util.Log.w("NoiseLoop", "it stopped", e)
            } finally {
                track.release()
            }
        }
    }

    private companion object {
        const val RATE = 44_100
        const val HEADER = 44L
    }
}
