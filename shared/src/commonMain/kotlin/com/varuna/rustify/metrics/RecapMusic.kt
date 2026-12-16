package com.varuna.rustify.metrics

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.TrackRef

/**
 * Which song plays behind each recap card, and from where (docs `31` §13.3): the year's top song
 * behind the totals and its own card, the favourite artist's most played song behind theirs, and the
 * runner-up behind "when you listen". Pure, so it is tested on the JVM.
 */
object RecapMusic {
    enum class Card { MINUTES, TOP_ARTIST, TOP_TRACK, WHEN }

    fun songFor(card: Card, r: Recap): TopRow? = when (card) {
        Card.MINUTES, Card.TOP_TRACK -> r.topTrack
        Card.TOP_ARTIST -> r.topArtist?.let { a -> r.topTracks.firstOrNull { it.subtitle.contains(a.name, ignoreCase = true) } } ?: r.topTrack
        Card.WHEN -> r.topTracks.getOrNull(1) ?: r.topTrack
    }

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

    /** How the core keys a row with no id (`metrics::stats::Identities`): not a track id at all. */
    private const val NAME_KEY = "n:"

    /** How long a card stays before the next one comes on its own. */
    const val CARD_MS = 12_000L
}
