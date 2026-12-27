package com.varuna.rustify.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** The core on Android and the desktop: one JNI function over the dispatcher ([JniCore]). */
actual object CoreCall {
    actual fun callBlocking(method: String, args: JsonObject): String = JniCore.callNative(method, args.toString())

    // The arguments are written out over there too: a library's worth is not the main thread's work.
    actual suspend fun call(method: String, args: JsonObject): String =
        withContext(Dispatchers.IO) { callBlocking(method, args) }
}

internal actual object CoreSamples {
    actual fun tempoOf(samples: FloatArray, sampleRate: Int): String = JniCore.tempoOfNative(samples, sampleRate)

    actual fun analyze(samples: FloatArray, sampleRate: Int, bands: Int, kernel: String): FloatArray? =
        JniCore.dspAnalyzeNative(samples, sampleRate, bands, kernel)

    actual fun tonal(samples: FloatArray, sampleRate: Int, reset: Boolean): FloatArray? =
        JniCore.dspTonalNative(samples, sampleRate, reset)
}
