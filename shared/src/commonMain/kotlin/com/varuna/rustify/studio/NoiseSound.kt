// shared/src/commonMain/kotlin/com/varuna/rustify/studio/NoiseSound.kt
package com.varuna.rustify.studio

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the core's `noise.rs` makes. */
@Serializable
enum class NoiseKind {
    @SerialName("white") WHITE,
    @SerialName("pink") PINK,
    @SerialName("brown") BROWN,
    @SerialName("rain") RAIN,
    @SerialName("sea") SEA,
}

/** A tone in each ear, [beatHz] apart; or [pulsed], one that comes and goes, for whoever wears no headphones. */
@Serializable
data class Beats(val carrierHz: Float, val beatHz: Float, val pulsed: Boolean = false)

@Serializable
data class NoiseSound(val noise: NoiseKind? = null, val beats: Beats? = null) {
    val isSilent: Boolean get() = noise == null && beats == null
}

/** The bands brain waves are told apart by, each with the beat and the tone it is usually listened to with. */
enum class BrainWave(val range: String, val beatHz: Float, val carrierHz: Float) {
    DELTA("0.5–4", 2f, 100f),
    THETA("4–8", 6f, 140f),
    ALPHA("8–12", 10f, 200f),
    SMR("12–15", 14f, 200f),
    BETA("15–30", 18f, 220f),
    GAMMA("30–45", 40f, 240f);

    val beats: Beats get() = Beats(carrierHz, beatHz)

    companion object {
        /** The band a beat of [hz] falls in. */
        fun of(hz: Float): BrainWave = when {
            hz < 4f -> DELTA
            hz < 8f -> THETA
            hz < 12f -> ALPHA
            hz < 15f -> SMR
            hz < 30f -> BETA
            else -> GAMMA
        }
    }
}
