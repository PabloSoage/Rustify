// shared/src/commonMain/kotlin/com/varuna/rustify/jam/JamRoom.kt
package com.varuna.rustify.jam

/**
 * The Jam as "My devices" uses it: a room it opens and enters by itself, over whichever Jam the
 * platform has ([JamSession], or Android's own). Every answer that is a `String?` is null when it
 * worked, or why it did not.
 */
interface JamRoom {
    enum class Part { NONE, HOST, GUEST }

    val part: Part

    /** The broker set for Jams; "My devices" meets at the same one. */
    val broker: String
    val port: Int

    /** The room's code while in one, as shown to people; [sameCode] compares two. */
    val code: String

    suspend fun open(): String?
    suspend fun enter(code: String): String?

    /** A guest carries the room on when who hosted it left: same code, same queue, now hosting. */
    suspend fun takeOver(): String?

    suspend fun exit()

    companion object {
        fun sameCode(a: String, b: String): Boolean = a.isNotEmpty() && bare(a) == bare(b)
        private fun bare(code: String) = code.filter { it.isLetterOrDigit() }.uppercase()
    }
}
