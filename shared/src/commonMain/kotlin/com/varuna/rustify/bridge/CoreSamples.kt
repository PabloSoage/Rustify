package com.varuna.rustify.bridge

/**
 * The methods that take audio samples. A JVM hands them over as the array they are; elsewhere they cross
 * as JSON, like everything else. CPU only: keep them off the main thread.
 */
internal expect object CoreSamples {
    fun tempoOf(samples: FloatArray, sampleRate: Int): String
    fun analyze(samples: FloatArray, sampleRate: Int, bands: Int, kernel: String): FloatArray?
    fun tonal(samples: FloatArray, sampleRate: Int, reset: Boolean): FloatArray?
}
