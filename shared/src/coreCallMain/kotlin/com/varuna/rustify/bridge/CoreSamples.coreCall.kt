package com.varuna.rustify.bridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put

internal actual object CoreSamples {
    /** A NaN or an infinity has no JSON form and would spoil the whole argument, so it goes as silence. */
    private fun array(samples: FloatArray) = JsonArray(samples.map { JsonPrimitive(if (it.isFinite()) it else 0f) })

    actual fun tempoOf(samples: FloatArray, sampleRate: Int): String = CoreCall.callBlocking(
        "tempoOf",
        buildJsonObject {
            put("samples", array(samples))
            put("sampleRate", sampleRate)
        },
    )

    actual fun analyze(samples: FloatArray, sampleRate: Int, bands: Int, kernel: String): FloatArray? = floats(
        CoreCall.callBlocking(
            "dspAnalyze",
            buildJsonObject {
                put("samples", array(samples))
                put("sampleRate", sampleRate)
                put("bands", bands)
                put("kernel", kernel)
            },
        ),
    )

    actual fun tonal(samples: FloatArray, sampleRate: Int, reset: Boolean): FloatArray? = floats(
        CoreCall.callBlocking(
            "dspTonal",
            buildJsonObject {
                put("samples", array(samples))
                put("sampleRate", sampleRate)
                put("reset", reset)
            },
        ),
    )

    private fun floats(answer: String): FloatArray? {
        val values = runCatching { Json.parseToJsonElement(answer) }.getOrNull() as? JsonArray ?: return null
        return FloatArray(values.size) { (values[it] as? JsonPrimitive)?.floatOrNull ?: 0f }
    }
}
