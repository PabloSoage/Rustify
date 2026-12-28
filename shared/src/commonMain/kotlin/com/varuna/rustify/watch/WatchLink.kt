package com.varuna.rustify.watch

import com.varuna.rustify.bridge.LyricsResult
import com.varuna.rustify.metrics.PlayEvent
import kotlinx.serialization.Serializable
import kotlin.math.abs

/** What the phone and its watch say to each other: the paths, and what goes with each. */
object WatchPaths {
    const val ROOT = "/rustify"

    /** [WatchHello]: the watch is being looked at. It is told what plays until [WATCHED_MS] after its last one. */
    const val HELLO = "$ROOT/hello"
    const val BYE = "$ROOT/bye"

    /** [WatchCommand] */
    const val DO = "$ROOT/do"

    /** [WatchNow] */
    const val NOW = "$ROOT/now"

    /** [WatchLyrics] */
    const val LYRICS = "$ROOT/lyrics"

    /** The song's id and a JPEG. */
    const val COVER = "$ROOT/cover"

    /** Asked with a [WatchAsk], answered with a [WatchShelf]. */
    const val SHELF = "$ROOT/shelf"

    /** Asked with the [PlayEvent] of the song, answered with a stream on the same path or with [NO_SONG]. */
    const val SONG = "$ROOT/song"

    /** [WatchNoSong] */
    const val NO_SONG = "$ROOT/nosong"

    /** What was heard on the watch, as [PlayEvent]s; answered with how many, once they are in the history. */
    const val PLAYS = "$ROOT/plays"

    const val WATCHED_MS = 90_000L

    /** What each declares to be found by the other. */
    const val PHONE = "rustify_phone"
    const val WATCH = "rustify_watch"
}

/** The songs whose cover and lyrics the watch has already. */
@Serializable
data class WatchHello(val cover: String = "", val lyrics: String = "")

/** What sounds on the phone. The position is the one of the moment it was sent. */
@Serializable
data class WatchNow(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val playing: Boolean = false,
    val loading: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val liked: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Boolean = false,
    /** 0 to 100. */
    val volume: Int = 0,
)

@Serializable
enum class WatchDo { PLAY, PAUSE, NEXT, PREVIOUS, SEEK, LIKE, MODE, LOUDER, QUIETER, PLAY_SHELF }

/** [value] is the position for [WatchDo.SEEK] and the place in the shelf [id] for [WatchDo.PLAY_SHELF]. */
@Serializable
data class WatchCommand(val what: WatchDo, val value: Long = 0, val id: String = "")

@Serializable
data class WatchLyrics(val id: String, val lyrics: LyricsResult? = null)

/** A folder of the library; [whole], to the last song of it and not only what is shown. */
@Serializable
data class WatchAsk(val shelf: String, val whole: Boolean = false)

/** What is in the folder [id]: other folders, or songs. */
@Serializable
data class WatchShelf(val id: String, val whole: Boolean = false, val folders: List<WatchFolder> = emptyList(), val songs: List<PlayEvent> = emptyList())

@Serializable
data class WatchFolder(val id: String, val title: String, val subtitle: String = "")

@Serializable
data class WatchNoSong(val id: String, val why: String = "")

/** Comes before a song's cover and its audio; see `WatchWords`. */
@Serializable
data class WatchSongHead(
    val song: PlayEvent,
    /** The file's extension. */
    val type: String,
    val bytes: Long,
    val coverBytes: Int = 0,
    val lyrics: LyricsResult? = null,
)

/** Whether the watch has to be told, given what it was told [ago] ms ago: it moves its own clock meanwhile. */
fun WatchNow.differsFrom(told: WatchNow?, ago: Long): Boolean {
    if (told == null || copy(positionMs = 0) != told.copy(positionMs = 0)) return true
    val expected = told.positionMs + if (told.playing && !told.loading) ago else 0
    return abs(positionMs - expected) > DRIFT_MS
}

private const val DRIFT_MS = 700L
