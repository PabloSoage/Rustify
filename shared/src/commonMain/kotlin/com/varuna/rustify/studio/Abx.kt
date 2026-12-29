// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Abx.kt
package com.varuna.rustify.studio

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What is taken from the second of the two (`abx::Taken`). */
@Serializable
enum class Taken {
    @SerialName("over16k") OVER_16K,
    @SerialName("over11k") OVER_11K,
    @SerialName("eightBits") EIGHT_BITS,
    @SerialName("quieter") QUIETER,
    @SerialName("mono") MONO,
}

/** The two files to tell apart. */
@Serializable
data class AbxPair(val whole: String, val less: String)

object Abx {
    /** Rounds of a test: sixteen, and twelve right are chance once in twenty-six. */
    const val ROUNDS = 16

    /** How likely it is to get [right] or more of [rounds] without hearing anything, 0 to 1. */
    fun byChance(right: Int, rounds: Int): Double {
        var ways = 1.0
        var total = 0.0
        for (k in 0..rounds) {
            if (k >= right) total += ways
            ways = ways * (rounds - k) / (k + 1)
        }
        repeat(rounds) { total /= 2 }
        return total
    }
}
