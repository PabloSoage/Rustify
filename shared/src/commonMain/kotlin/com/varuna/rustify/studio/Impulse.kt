// shared/src/commonMain/kotlin/com/varuna/rustify/studio/Impulse.kt
package com.varuna.rustify.studio

import kotlinx.serialization.Serializable

/** What an impulse response is (`convolve.rs`): how long it goes on, and one channel, two or the four of a true stereo one. */
@Serializable
data class Impulse(val ms: Long = 0, val channels: Int = 0, val rate: Int = 0)
