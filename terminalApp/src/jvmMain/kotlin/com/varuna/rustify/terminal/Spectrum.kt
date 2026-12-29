package com.varuna.rustify.terminal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** How loud each of [bands] is in [samples], 0 to 1, from 40 Hz to 16 kHz in equal steps for the ear. */
fun spectrum(samples: FloatArray, sampleRate: Int, bands: Int): FloatArray {
    val n = Integer.highestOneBit(samples.size)
    if (n < 64 || sampleRate <= 0 || bands <= 0) return FloatArray(bands.coerceAtLeast(0))
    val re = DoubleArray(n) { samples[samples.size - n + it] * (0.5 - 0.5 * cos(2 * PI * it / (n - 1))) }
    val im = DoubleArray(n)
    fft(re, im)
    val top = minOf(16_000.0, sampleRate / 2.0)
    fun edge(i: Int) = 40.0 * (top / 40.0).pow(i.toDouble() / bands)
    return FloatArray(bands) { b ->
        val from = (edge(b) * n / sampleRate).toInt().coerceIn(1, n / 2 - 1)
        val to = (edge(b + 1) * n / sampleRate).toInt().coerceIn(from + 1, n / 2)
        var most = 0.0
        for (k in from until to) most = maxOf(most, sqrt(re[k] * re[k] + im[k] * im[k]) * 4 / n)
        // From -60 dB, and the treble a little helped, as it carries less.
        ((20 * log10(most + 1e-9) + 60 + 12.0 * b / bands) / 60).toFloat().coerceIn(0f, 1f)
    }
}

private fun fft(re: DoubleArray, im: DoubleArray) {
    val n = re.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
        j = j or bit
        if (i < j) { val r = re[i]; re[i] = re[j]; re[j] = r; val m = im[i]; im[i] = im[j]; im[j] = m }
    }
    var size = 2
    while (size <= n) {
        for (start in 0 until n step size) for (k in 0 until size / 2) {
            val a = -2 * PI * k / size
            val (c, s) = cos(a) to sin(a)
            val (p, q) = start + k to start + k + size / 2
            val r = re[q] * c - im[q] * s
            val m = re[q] * s + im[q] * c
            re[q] = re[p] - r; im[q] = im[p] - m
            re[p] += r; im[p] += m
        }
        size *= 2
    }
}
