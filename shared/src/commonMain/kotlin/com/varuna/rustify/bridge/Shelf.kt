// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/Shelf.kt
package com.varuna.rustify.bridge

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Something on somebody's shelf, from what Discogs lets them download (`collection.rs`). */
@Serializable
data class ShelfRecord(
    val releaseId: Long = 0,
    val artist: String = "",
    val title: String = "",
    val format: String = "",
    val year: Int = 0,
    val rating: Int = 0,
    val folder: String = "",
)

/** What a band plays on stage lately, most played first. */
@Serializable
data class UsualSetlist(val concerts: Int = 0, val songs: List<UsualSong> = emptyList())

@Serializable
data class UsualSong(val title: String = "", val times: Int = 0)

/** A song like the one hummed, by its melody (`hum.rs`). */
@Serializable
data class Hummed(val trackId: String, val like: Float = 0f, val atMs: Long = 0)

/** Where a history comes from (`scrobble/past.rs`). */
@Serializable
enum class PastFrom {
    @SerialName("lastFm") LAST_FM,
    @SerialName("listenBrainz") LISTEN_BRAINZ,
}

@Serializable
data class PastProgress(
    val running: Boolean = false,
    val read: Int = 0,
    val total: Int = 0,
    val added: Int = 0,
    val duplicates: Int = 0,
    val done: Boolean = false,
    val error: String? = null,
)
