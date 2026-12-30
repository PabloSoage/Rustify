package com.varuna.rustify.bridge

import com.varuna.rustify.metrics.PlayEvent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How a session goes from its start to its end (`sounds::set::Shape`). */
@Serializable
enum class SetShape {
    @SerialName("up") UP,
    @SerialName("down") DOWN,
    @SerialName("wave") WAVE,
    @SerialName("steady") STEADY,
}

/** What was understood of a wish: the words that said something, and somebody it named who is not among one's songs. */
@Serializable
data class Wish(
    val understood: List<String> = emptyList(),
    val unknown: String? = null,
    val minutes: Int? = null,
    val shape: SetShape? = null,
)

@Serializable
data class WishGranted(val wish: Wish = Wish(), val songs: List<PlayEvent> = emptyList())

/** A list after what was said of it (`sounds::edit::Edited`): whole, with how many came and went. [did] is empty when nothing was understood to do. */
@Serializable
data class ListEdited(
    val wish: Wish = Wish(), val songs: List<PlayEvent> = emptyList(), val added: Int = 0, val removed: Int = 0, val did: List<String> = emptyList(),
)

/** The songs of a list that are of one kind, "calm" or "jazz" (`sounds::edit::Kind`). */
@Serializable
data class SoundKind(val kind: String, val ids: List<String> = emptyList(), /** Null for one the app has a word for. */ val name: String? = null)

/** What a list can be cut down to, and the [years] of its songs' records, by id, where they are known. */
@Serializable
data class SoundKinds(val kinds: List<SoundKind> = emptyList(), val years: Map<String, Int> = emptyMap())

/**
 * A song on the map: [at] seen from above and [deep] to turn around, 0 to 1 all of it. On either, no song shown before it is closer
 * than its [room]. [region] is an index into the map's; [near] into its songs, the most alike first, and [mixes] those of them whose
 * tempo and key go with its own.
 */
@Serializable
data class MapSong(
    val song: PlayEvent,
    val at: List<Float> = listOf(0.5f, 0.5f),
    val deep: List<Float> = listOf(0.5f, 0.5f, 0.5f),
    val room: List<Float> = listOf(0f, 0f),
    val region: Int = 0,
    val energy: Float = 0f,
    val near: List<Int> = emptyList(),
    val mixes: List<Int> = emptyList(),
    val bpm: Float? = null,
    val key: Int? = null,
) {
    val x: Float get() = at[0]
    val y: Float get() = at[1]
}

/** Where songs of a kind are, named by what sets them apart ([SongSound.words]'s tags). */
@Serializable
data class MapRegion(
    val at: List<Float> = listOf(0.5f, 0.5f),
    val deep: List<Float> = listOf(0.5f, 0.5f, 0.5f),
    val words: List<String> = emptyList(),
    val songs: Int = 0,
)

/** [gap]: from one song to the next, seen from above and turned around. */
@Serializable
data class SoundsMap(val songs: List<MapSong> = emptyList(), val regions: List<MapRegion> = emptyList(), val gap: List<Float> = listOf(0.1f, 0.1f))

/** How taking the voice out of a song is going. */
@Serializable
data class VoiceProgress(val state: String = NONE, val doneMs: Long = 0, val path: String? = null, val error: String? = null) {
    companion object {
        const val NONE = "none"
        const val WORKING = "working"
        const val READY = "ready"
        const val FAILED = "failed"
    }
}

/** [model]: the network is there. [possible]: this processor can run it. */
@Serializable
data class VoiceState(val song: VoiceProgress = VoiceProgress(), val model: Boolean = false, val possible: Boolean = false)

/** How loud the voice of a song is every [stepMs], 0 to 255, and the note it sings, in hundredths of a MIDI number (0: none). */
@Serializable
data class Singing(val stepMs: Int = 0, val levels: List<Int> = emptyList(), val notes: List<Int> = emptyList())

/** The ending of a separated song's file (`voice::ENDING`): four channels, the last two the voice, or [PARTS_ENDING]. */
const val SUNG_ENDING = ".sing.flac"

/** The ending of one with every part on its own: drums, bass, the rest and the voice, two channels each. */
const val PARTS_ENDING = ".parts.sing.flac"

/** A pause between two words: shorter is within one. */
private const val QUIET = 0.22f

/** What a word takes to sing, roughly: a letter each, and a little for starting. */
private const val START_OF_WORD = 1.5f

/**
 * These lyrics with each word timed by when the voice of [singing] sounds: a line's words share out the moments it is
 * heard in, the longer ones more of them. Lines the source times by the word stay as they are.
 */
fun LyricsResult.timedBy(singing: Singing): LyricsResult {
    if (singing.stepMs <= 0 || singing.levels.isEmpty() || synced.isEmpty()) return this
    return copy(synced = synced.mapIndexed { i, line ->
        if (line.words.isNotEmpty() || line.text.isBlank()) line
        else line.copy(words = wordsOf(line, synced.getOrNull(i + 1)?.timeMs ?: (line.timeMs + LAST_LINE_MS), singing))
    })
}

private const val LAST_LINE_MS = 8_000L

private fun wordsOf(line: LyricLine, until: Long, singing: Singing): List<LyricWord> {
    val step = singing.stepMs
    val first = (line.timeMs / step).toInt()
    val last = minOf((until / step).toInt(), singing.levels.size)
    if (last - first < 2) return emptyList()
    val loudest = (first until last).maxOf { singing.levels[it] }
    // Nobody sings here: its time is another recording's.
    if (loudest < 8) return emptyList()
    val sung = (first until last).filter { singing.levels[it] >= loudest * QUIET }
    val parts = partsOf(line.text)
    val weight = parts.sumOf { (it.last - it.first + 1 + START_OF_WORD).toDouble() }
    var gone = 0.0
    return parts.map { part ->
        val from = sung[(gone / weight * sung.size).toInt().coerceAtMost(sung.lastIndex)]
        gone += part.last - part.first + 1 + START_OF_WORD
        val to = sung[((gone / weight * sung.size).toInt() - 1).coerceIn(0, sung.lastIndex)]
        LyricWord(from.toLong() * step, (maxOf(from, to) + 1L) * step, part.first, part.last + 1)
    }
}

/** The words of [text], and each letter of the scripts that leave no spaces between them. */
private fun partsOf(text: String): List<IntRange> {
    val out = mutableListOf<IntRange>()
    var start = -1
    text.forEachIndexed { i, c ->
        val alone = c.code in 0x3040..0x9FFF || c.code in 0xF900..0xFAFF
        if ((c.isWhitespace() || alone) && start >= 0) {
            out += start until i
            start = -1
        }
        if (alone) out += i..i else if (!c.isWhitespace() && start < 0) start = i
    }
    if (start >= 0) out += start until text.length
    return out
}
