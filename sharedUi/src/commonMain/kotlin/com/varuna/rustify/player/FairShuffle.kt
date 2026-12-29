// sharedUi/src/commonMain/kotlin/com/varuna/rustify/player/FairShuffle.kt
package com.varuna.rustify.player

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.platform.KeyValueStore
import kotlin.random.Random

/** What comes after the song playing, shuffled as it was chosen: song by song, album by album, or fairly. */
object QueueShuffle {
    /** [tracks] in the order to play them. The movements of a classical work are never parted. */
    fun arrange(tracks: List<FullTrack>, current: FullTrack?, prefs: KeyValueStore, random: Random = Random.Default): List<FullTrack> {
        val albumOf: (FullTrack) -> String? = { t -> t.album?.id?.takeIf { it.isNotBlank() } ?: t.album?.name }
        if (AlbumShuffle.enabled(prefs)) return AlbumShuffle.arrange(tracks, albumOf, firstAlbum = current?.let(albumOf), random)
        val works = Works.group(tracks, current)
        val rest = works.rest
        val shuffled = if (!FairShuffle.enabled(prefs)) rest.shuffled(random)
        else FairShuffle.arrange(rest, { it.first().artists.firstOrNull()?.name }, FairShuffle.recent(prefs).let { heard -> { work -> work.first().id in heard } }, random)
        return works.next + shuffled.flatten()
    }
}

/**
 * Chance puts three songs of one band together, and people call that a bad shuffle. Here each artist's songs go as far from
 * one another as they can, and what was heard lately waits until the rest has been.
 */
object FairShuffle {
    private const val KEY = "shuffle_fair"
    private const val HEARD = "shuffle_heard"
    private const val MOST = 300

    fun enabled(prefs: KeyValueStore): Boolean = prefs.getBoolean(KEY, false)
    fun setEnabled(prefs: KeyValueStore, on: Boolean) = prefs.putBoolean(KEY, on)

    /** Ids of what was heard last. */
    fun recent(prefs: KeyValueStore): Set<String> = prefs.getString(HEARD)?.split('\n')?.toSet().orEmpty()

    fun heard(prefs: KeyValueStore, trackId: String) =
        prefs.putString(HEARD, (listOf(trackId) + recent(prefs).filter { it != trackId }).take(MOST).joinToString("\n"))

    fun <T> arrange(songs: List<T>, artistOf: (T) -> String?, heard: (T) -> Boolean = { false }, random: Random = Random.Default): List<T> {
        val (known, fresh) = songs.partition(heard)
        val first = spread(fresh, artistOf, random)
        return first + spread(known, artistOf, random, after = first.lastOrNull()?.let(artistOf))
    }

    private fun <T> spread(songs: List<T>, artistOf: (T) -> String?, random: Random, after: String? = null): List<T> {
        val placed = songs.groupBy { artistOf(it)?.lowercase() ?: it }.values.flatMap { own ->
            // Each artist all along the list, starting anywhere in their first gap, and not quite on the mark.
            val gap = 1.0 / own.size
            val start = random.nextDouble() * gap
            own.shuffled(random).mapIndexed { i, song -> (start + gap * (i + (random.nextDouble() - 0.5) * 0.4)) to song }
        }.sortedBy { it.first }.mapTo(ArrayList()) { it.second }
        // Two that still touched, where another can come between.
        var last = after?.lowercase()
        for (i in placed.indices) {
            val artist = artistOf(placed[i])?.lowercase()
            if (artist != null && artist == last) {
                val other = (i + 1..placed.lastIndex).firstOrNull { artistOf(placed[it])?.lowercase() != artist }
                if (other != null) placed.add(i, placed.removeAt(other))
            }
            last = artistOf(placed[i])?.lowercase()
        }
        return placed
    }
}

/** The works of classical music whose movements are songs of their own: "Symphony No. 5, Op. 67: II. Andante con moto". */
object Works {
    private val MOVEMENT = Regex("^(.{4,}?)\\s*[:\\-–—,]\\s*(?:(?:No|Nr|Act|Scene)\\.?\\s*)?([IVX]{1,6}|\\d{1,2})[.:)]\\s+\\S", RegexOption.IGNORE_CASE)

    /** What the movements of one work have in common; null for a song like any other. */
    fun of(track: FullTrack): String? {
        val name = MOVEMENT.find(track.name)?.groupValues?.get(1)?.lowercase()?.trim() ?: return null
        return "${track.album?.id ?: track.album?.name.orEmpty()}\n$name"
    }

    /** [next] is what is left of the work that plays; [rest], the others: a whole work each, or a song. */
    class Grouped(val next: List<FullTrack>, val rest: List<List<FullTrack>>)

    fun group(tracks: List<FullTrack>, current: FullTrack?): Grouped {
        val playing = current?.let(::of)
        val at = current?.name?.let(::number) ?: 0
        val works = LinkedHashMap<Any, MutableList<FullTrack>>()
        tracks.forEachIndexed { i, t -> works.getOrPut(of(t) ?: i) { mutableListOf() }.add(t) }
        val own = playing?.let { works.remove(it) }.orEmpty()
        val (before, next) = own.partition { number(it.name) <= at }
        return Grouped(next.sortedBy { number(it.name) }, works.values.map { work -> if (work.size > 1) work.sortedBy { number(it.name) } else work } + before.map(::listOf))
    }

    private fun number(name: String): Int {
        val said = MOVEMENT.find(name)?.groupValues?.get(2)?.uppercase() ?: return 0
        said.toIntOrNull()?.let { return it }
        val values = said.map { when (it) { 'I' -> 1; 'V' -> 5; else -> 10 } }
        return values.indices.sumOf { i -> if (i < values.lastIndex && values[i] < values[i + 1]) -values[i] else values[i] }
    }
}
