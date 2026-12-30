// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/KanjiSaid.kt
package com.varuna.rustify.bridge

import kotlinx.serialization.Serializable

/** The [len] characters of a line from [at] on, all kanji, and how they are said, in hiragana (`romanize::Said`). */
@Serializable
data class KanjiSaid(val at: Int, val len: Int, val say: String)
