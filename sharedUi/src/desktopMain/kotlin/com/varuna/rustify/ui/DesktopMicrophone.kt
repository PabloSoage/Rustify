package com.varuna.rustify.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException

/** The system's default microphone. */
object DesktopMicrophone : Microphone {
    override fun hear(): Flow<Sound> = flow {
        // Not every driver opens at 16 kHz; nearly all do at 44.1.
        val line = listOf(16_000f, 44_100f, 48_000f).firstNotNullOfOrNull { rate ->
            val format = AudioFormat(rate, 16, 1, true, false)
            try {
                // A tenth of a second at most in hand: Java's own half came in lumps on Linux, and what
                // is sung is scored by when it is heard.
                AudioSystem.getTargetDataLine(format).also { it.open(format, rate.toInt() / 10 * 2) }
            } catch (_: LineUnavailableException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            }
        } ?: return@flow
        try {
            line.start()
            val rate = line.format.sampleRate.toInt()
            val bytes = ByteArray(rate / 20 * 2)
            while (true) {
                val read = line.read(bytes, 0, bytes.size)
                if (read <= 0) return@flow
                emit(Sound(ShortArray(read / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }, rate))
            }
        } finally {
            line.close()
        }
    }.flowOn(Dispatchers.IO)
}
