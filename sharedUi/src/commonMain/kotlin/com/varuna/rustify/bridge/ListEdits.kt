package com.varuna.rustify.bridge

import com.varuna.rustify.player.LibraryOrder
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.min

/** What is known of how a song sounds: enough to say whether another goes well after it. */
data class Sounding(val bpm: Float?, val key: Int?) {
    val told: String get() = listOfNotNull(key?.let(SongInsight::camelot), bpm?.let { "${kotlin.math.round(it).toInt()} BPM" }).joinToString(" · ")
}

/** How far apart two songs may be and still go well one after the other: [steps] round the circle of fifths, [percent] of tempo. */
@Serializable
data class Fit(val steps: Int = 1, val percent: Int = 5) {
    /** Null when too little is known of either. */
    fun of(from: Sounding?, to: Sounding?): Boolean? {
        val keys = if (from?.key != null && to?.key != null) apart(from.key, to.key) <= steps else null
        val tempos = if (from?.bpm != null && to?.bpm != null) stretch(from.bpm, to.bpm) * 100 <= percent else null
        return if (keys == null || tempos == null) null else keys && tempos
    }

    /** The better, the smaller. */
    internal fun distance(from: Sounding, to: Sounding): Float =
        apart(from.key ?: return Float.MAX_VALUE, to.key ?: return Float.MAX_VALUE) + 25 * stretch(from.bpm ?: return Float.MAX_VALUE, to.bpm ?: return Float.MAX_VALUE)

    companion object {
        val STEPS = listOf(0, 1, 2, 3)
        val PERCENTS = listOf(5, 10)

        /** Steps round the circle of fifths; a key and its relative one are a step apart. */
        internal fun apart(a: Int, b: Int): Int {
            fun number(key: Int) = (if (key >= 12) key + 3 else key) % 12 * 7 % 12
            val round = abs(number(a) - number(b))
            return min(round, 12 - round) + if (a >= 12 == b >= 12) 0 else 1
        }

        /** How much one would have to be stretched to go at the pace of the other, at twice it or at half. */
        internal fun stretch(a: Float, b: Float): Float = listOf(b, b * 2, b / 2).minOf { abs(it / a - 1) }
    }
}

/** [uids] go right before [before], or to the end. */
data class ListMove(val uids: List<String>, val before: String?)

/** The arithmetic of putting a list in another order. */
object ListEdits {
    /** The songs of each decade, by the date of their record; nothing when they are all of one. */
    fun decades(songs: List<FullTrack>, years: Map<String, Int> = emptyMap()): List<SoundKind> = songs
        .mapNotNull { song -> (song.album?.releaseDate?.take(4)?.toIntOrNull() ?: years[song.id])?.takeIf { it in 1900..2100 }?.let { year -> year / 10 * 10 to (song.id ?: return@mapNotNull null) } }
        .groupBy({ it.first }, { it.second }).takeIf { it.size > 1 }.orEmpty()
        .entries.sortedByDescending { it.key }.map { (decade, ids) -> SoundKind("$decade–${(decade + 9) % 100}".let { if (decade % 100 == 0) "$decade–09" else it }, ids.distinct()) }

    /** The places of [songs] put in order by [by]; what lacks it goes last, forwards or [backwards]. */
    fun sorted(songs: List<FullTrack>, by: ListSort, backwards: Boolean, sounds: List<Sounding?> = emptyList()): List<Int> {
        fun text(of: (FullTrack) -> String?): List<Comparable<*>?> = songs.map { t -> of(t)?.takeIf { it.isNotBlank() }?.let(LibraryOrder::sortKey) }
        fun sound(i: Int) = sounds.getOrNull(i) ?: songs[i].inList?.let { Sounding(it.bpm, it.key) }
        val keys: List<Comparable<*>?> = when (by) {
            ListSort.OWN -> return songs.indices.toList().let { if (backwards) it.reversed() else it }
            ListSort.TITLE -> text { it.name }
            ListSort.ARTIST -> text { it.artists.firstOrNull()?.name }
            ListSort.ALBUM -> text { it.album?.name }
            ListSort.ADDED -> songs.map { it.addedAt?.takeIf { at -> at.isNotBlank() } }
            ListSort.BY -> text { it.inList?.by }
            ListSort.DURATION -> songs.map { it.durationMs }
            ListSort.TEMPO -> songs.indices.map { sound(it)?.bpm }
            // As they go round the circle, each next to its neighbours.
            ListSort.KEY -> songs.indices.map { i -> sound(i)?.key?.let { key -> SongInsight.camelot(key) }?.padStart(3, '0') }
        }
        val (known, unknown) = songs.indices.partition { keys[it] != null }
        @Suppress("UNCHECKED_CAST")
        val order = Comparator<Int> { a, b -> (keys[a] as Comparable<Any>).compareTo(keys[b] as Any) }
        return known.sortedWith(if (backwards) order.reversed() else order) + unknown
    }

    /** For each song of [target], the entry of [now] that is it, each used once; and the ones there is no entry for. */
    fun matched(now: List<FullTrack>, target: List<String>): Pair<List<String>, List<String>> {
        val left = HashMap<String, ArrayDeque<String>>()
        for (t in now) left.getOrPut(t.id ?: continue) { ArrayDeque() }.addLast(t.inList?.uid ?: continue)
        val (entries, missing) = ArrayList<String>() to ArrayList<String>()
        for (id in target) left[id]?.removeFirstOrNull()?.let(entries::add) ?: missing.add(id)
        return entries to missing
    }

    /**
     * The fewest entries moved for [now] to end up as [target], which has the same ones: the longest run already in order stays, and
     * what is next to each other in [target] goes together.
     */
    fun moves(now: List<String>, target: List<String>): List<ListMove> {
        val place = now.withIndex().associate { it.value to it.index }
        require(now.size == target.size && target.all { it in place }) { "not the same entries" }
        val still = longestRising(target.map(place::getValue))
        val moves = ArrayList<ListMove>()
        var end = target.size
        while (end > 0) {
            if (end - 1 in still) { end--; continue }
            var start = end - 1
            while (start > 0 && start - 1 !in still) start--
            moves += ListMove(target.subList(start, end), target.getOrNull(end))
            end = start
        }
        return moves
    }

    /** The places of a longest rising run in [of]. */
    private fun longestRising(of: List<Int>): Set<Int> {
        val ends = ArrayList<Int>() // For each length, the place where the run that ends lowest ends.
        val before = IntArray(of.size)
        for (i in of.indices) {
            val at = ends.binarySearchBy(of[i]) { of[it] }.let { if (it < 0) -it - 1 else it }
            before[i] = if (at > 0) ends[at - 1] else -1
            if (at == ends.size) ends += i else ends[at] = i
        }
        val run = HashSet<Int>()
        var i = ends.lastOrNull() ?: return run
        while (i >= 0) { run += i; i = before[i] }
        return run
    }

    /** [more] among [songs], one after every [every] of them; those left over do not go in. */
    fun <T> sprinkled(songs: List<T>, more: List<T>, every: Int): List<T> = buildList {
        val left = more.iterator()
        songs.forEachIndexed { i, song ->
            add(song)
            if ((i + 1) % every == 0 && left.hasNext()) add(left.next())
        }
    }

    /** The songs after place [at] that would go well right after it, the best first: "bring it up here". */
    fun wouldFollow(at: Int, sounds: List<Sounding?>, fit: Fit): List<Int> {
        val from = sounds.getOrNull(at) ?: return emptyList()
        return (at + 2 until sounds.size).filter { fit.of(from, sounds[it]) == true }.sortedBy { fit.distance(from, sounds[it]!!) }
    }
}
