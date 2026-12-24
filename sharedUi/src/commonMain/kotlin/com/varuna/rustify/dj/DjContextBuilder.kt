package com.varuna.rustify.dj

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.metrics.ListeningTracker
import com.varuna.rustify.ui.AppPlatform

/**
 * Builds the [DjContext] from signals that already exist, read-only:
 *  - Top artists / tracks from the listening history, as the core ranks them for the Metrics screen
 *    ([ListeningTracker.stats] over all time). This used to be a second copy of that aggregation,
 *    over every event as a `JSONObject`; since 4.0 the ranking exists once.
 *  - Player state (current track + queue preview) passed in by the caller.
 */
object DjContextBuilder {

    suspend fun build(
        platform: AppPlatform,
        nowPlaying: FullTrack?,
        queue: List<FullTrack>,
        topN: Int = 10
    ): DjContext {
        val stats = runCatching {
            ListeningTracker.stats(platform, 0L, com.varuna.rustify.platform.currentTimeMillis() + 1)
        }.getOrNull()

        // What is being listened to these weeks says more about what to play next than the top of years.
        val now = com.varuna.rustify.platform.currentTimeMillis()
        val lately = runCatching { ListeningTracker.stats(platform, now - RECENT_MS, now + 1) }.getOrNull()

        val topArtists = recentFirst(
            lately?.topArtists.orEmpty().map { it.name }, stats?.topArtists.orEmpty().map { it.name }, topN
        )
        val topTracks = recentFirst(lately?.topTracks.orEmpty().map(::fmt), stats?.topTracks.orEmpty().map(::fmt), topN)

        val language = runCatching {
            com.varuna.rustify.platform.defaultLanguage()
        }.getOrDefault("en")

        val nowStr = nowPlaying?.let { fmt(it) }
        // Queue preview: up to 10 tracks after the current one, so the DJ does not repeat what is already queued.
        val queuePreview = queue.take(10).map { fmt(it) }

        return DjContext(
            topArtists = topArtists,
            topTracks = topTracks,
            nowPlaying = nowStr,
            queuePreview = queuePreview,
            language = language
        )
    }

    private const val RECENT_MS = 30L * 24 * 3_600_000

    /** Up to two thirds of [n] from [recent], and the rest from [always], without repeating any. */
    internal fun recentFirst(recent: List<String>, always: List<String>, n: Int): List<String> {
        val first = recent.filter { it.isNotBlank() }.distinct().take((n * 2 + 2) / 3)
        return (first + always.filter { it.isNotBlank() } + recent.filter { it.isNotBlank() }).distinct().take(n)
    }

    private fun fmt(row: com.varuna.rustify.metrics.TopRow): String =
        if (row.subtitle.isNotBlank()) "${row.subtitle.substringBefore(", ")} — ${row.name}" else row.name

    private fun fmt(t: FullTrack): String {
        val artist = t.artists.firstOrNull()?.name.orEmpty()
        return if (artist.isNotBlank()) "$artist — ${t.name}" else t.name
    }
}
