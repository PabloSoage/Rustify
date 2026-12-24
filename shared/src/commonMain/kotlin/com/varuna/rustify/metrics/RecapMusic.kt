package com.varuna.rustify.metrics

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.TrackRef

/**
 * Which song plays behind each recap card, and from where (docs `31` §13.3): the year's top song
 * behind the totals and its own card, the favourite artist's most played song behind theirs, and the
 * next ones behind the lists. Only songs that can be played are chosen, so no card goes silent over a
 * row an import left without an id. Pure, so it is tested on the JVM.
 */
object RecapMusic {
    /** In the order they are told. */
    enum class Card { MINUTES, TOP_TRACK, TOP_TRACKS, TOP_ARTIST, TOP_ARTISTS, TOP_ALBUMS, WHEN, SUMMARY }

    /** The cards [r] has something to say on. A list of one is what its own card already said. */
    fun cards(r: Recap): List<Card> = Card.entries.filter { card ->
        when (card) {
            Card.TOP_TRACK -> r.topTrack != null
            Card.TOP_TRACKS -> r.topTracks.size > 1
            Card.TOP_ARTIST -> r.topArtist != null
            Card.TOP_ARTISTS -> r.topArtists.size > 1
            Card.TOP_ALBUMS -> r.topAlbums.isNotEmpty()
            else -> true
        }
    }

    fun songFor(card: Card, r: Recap): TopRow? {
        val songs = r.topTracks.filter { trackOf(it) != null }
        val top = songs.firstOrNull()
        return when (card) {
            Card.MINUTES, Card.TOP_TRACK, Card.SUMMARY -> top
            Card.TOP_TRACKS -> songs.getOrNull(2) ?: top
            Card.TOP_ARTIST, Card.TOP_ARTISTS ->
                r.topArtist?.let { a -> songs.firstOrNull { it.subtitle.contains(a.name, ignoreCase = true) } } ?: top
            Card.TOP_ALBUMS -> songs.getOrNull(3) ?: top
            Card.WHEN -> songs.getOrNull(1) ?: top
        }
    }

    /** Every sample the recap will play and where it starts, in the order they are first heard. */
    fun samples(r: Recap): List<Pair<FullTrack, Long>> = cards(r)
        .mapNotNull { songFor(it, r) }
        .distinctBy { it.key }
        .mapNotNull { row -> trackOf(row)?.let { it to startMs(row) } }

    /**
     * A track to resolve from a top row: its id, title and artists are what the resolvers match on.
     * Null for a row keyed by name only (an imported play with no id), which nothing can resolve.
     */
    fun trackOf(row: TopRow): FullTrack? = if (row.key.startsWith(NAME_KEY) || TrackRef.parse(row.key) == null) null else FullTrack(
        id = row.key,
        name = row.name,
        artists = row.subtitle.split(", ").filter { it.isNotBlank() }.map { SimpleArtist(name = it) },
        durationMs = typicalLengthMs(row).toInt(),
    )

    /**
     * Where the sample starts: about a third in, where a chorus usually is, since where it really is
     * is not known. The length is what a play of it lasted on average, which for a favourite song is
     * close to all of it; without one, 45 s in.
     */
    fun startMs(row: TopRow): Long {
        val length = typicalLengthMs(row)
        return when {
            length <= 0L -> 45_000L
            length < 60_000L -> maxOf(0L, length - 30_000L)
            else -> length / 3
        }
    }

    private fun typicalLengthMs(row: TopRow): Long = if (row.plays > 0) row.ms / row.plays else 0L

    /** False for a row the history only knows by name. */
    fun hasId(row: TopRow): Boolean = !row.key.startsWith(NAME_KEY)

    /** How the core keys a row with no id (`metrics::stats::Identities`): not a track id at all. */
    private const val NAME_KEY = "n:"

    /** How long a card stays before the next one comes on its own. */
    const val CARD_MS = 10_000L
}
