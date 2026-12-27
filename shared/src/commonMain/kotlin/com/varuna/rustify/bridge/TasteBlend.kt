package com.varuna.rustify.bridge

import kotlinx.serialization.Serializable

/** A taste as it is given to a friend, and how many [songs] it has: none, and there is nothing to give yet. */
@Serializable
data class TasteText(val text: String, val songs: Int = 0)

/** One's taste mixed with a friend's (`blend::Blend`); [alike] is 0 to 100. */
@Serializable
data class TasteBlend(val name: String = "", val alike: Int = 0, val artists: List<String> = emptyList(), val songs: List<BlendSong> = emptyList())

@Serializable
data class BlendSong(
    val trackId: String,
    val title: String,
    val artist: String,
    val durationMs: Long = 0,
    val mine: Boolean = false,
    val theirs: Boolean = false,
)
