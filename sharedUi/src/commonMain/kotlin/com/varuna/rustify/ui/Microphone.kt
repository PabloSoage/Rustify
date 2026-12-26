package com.varuna.rustify.ui

/** The microphone, to ask what song is playing around ([com.varuna.rustify.ui.components.WhatSongDialog]). */
interface Microphone {
    /**
     * [ms] of sound, mono at whatever [Sound.rate] the device gave, or null when it was refused.
     * Asks for the permission first where there is one.
     */
    suspend fun record(ms: Int): Sound?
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
