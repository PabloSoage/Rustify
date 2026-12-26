package com.varuna.rustify.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException

/** The system's default microphone. */
object DesktopMicrophone : Microphone {
    override suspend fun record(ms: Int): Sound? = withContext(Dispatchers.IO) {
        // Not every driver opens at 16 kHz; nearly all do at 44.1.
        val line = listOf(16_000f, 44_100f, 48_000f).firstNotNullOfOrNull { rate ->
            val format = AudioFormat(rate, 16, 1, true, false)
            try {
                AudioSystem.getTargetDataLine(format).also { it.open(format) }
            } catch (_: LineUnavailableException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            }
        } ?: return@withContext null
        try {
            line.start()
            val rate = line.format.sampleRate.toInt()
            val bytes = ByteArray((rate.toLong() * ms / 1_000).toInt() * 2)
            var have = 0
            while (have < bytes.size) {
                ensureActive()
                val read = line.read(bytes, have, minOf(bytes.size - have, rate / 10 * 2))
                if (read <= 0) return@withContext null
                have += read
            }
            Sound(ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }, rate)
        } finally {
            line.close()
        }
    }
}
