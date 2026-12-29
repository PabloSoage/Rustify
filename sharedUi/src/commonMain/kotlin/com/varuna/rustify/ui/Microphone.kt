package com.varuna.rustify.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.collect

/** The microphone: to ask what song is playing around, to tune an instrument, or to hear somebody sing. */
interface Microphone {
    /**
     * What it hears, mono and in pieces of a tenth of a second or so at whatever [Sound.rate] the device gave, until nobody
     * collects it. It ends at once, with nothing, when it was refused. Asks for the permission first where there is one.
     */
    fun hear(): Flow<Sound>

    /** [ms] of sound, or null when it was refused. */
    suspend fun record(ms: Int): Sound? {
        var samples: ShortArray? = null
        var rate = 0
        var have = 0
        hear().transformWhile<Sound, Unit> { piece ->
            val all = samples ?: ShortArray((piece.rate.toLong() * ms / 1_000).toInt()).also { samples = it; rate = piece.rate }
            val taken = minOf(piece.samples.size, all.size - have)
            piece.samples.copyInto(all, have, 0, taken)
            have += taken
            have < all.size
        }.collect()
        return samples?.takeIf { have == it.size }?.let { Sound(it, rate) }
    }
}

class Sound(val samples: ShortArray, val rate: Int) {
    /** The same sound at 16 kHz, little-endian, as the core's fingerprint takes it. */
    fun at16k(): ByteArray {
        val out = ByteArray((samples.size.toLong() * RATE / rate).toInt() * 2)
        for (i in 0 until out.size / 2) {
            // Each sample is the mean of the ones it stands for, which also takes out what 16 kHz cannot hold.
            val from = (i.toLong() * rate / RATE).toInt()
            val to = ((i + 1L) * rate / RATE).toInt().coerceIn(from + 1, maxOf(from + 1, samples.size))
            var sum = 0
            for (k in from until to) sum += samples[minOf(k, samples.lastIndex)]
            val value = sum / (to - from)
            out[i * 2] = value.toByte()
            out[i * 2 + 1] = (value shr 8).toByte()
        }
        return out
    }

    private companion object {
        const val RATE = 16_000
    }
}
