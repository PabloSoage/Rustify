// sharedUi/src/desktopTest/kotlin/com/varuna/rustify/bridge/HomeFeedMixerTest.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.platform.KeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class MapStore : KeyValueStore {
    private val map = HashMap<String, Any>()
    override fun getString(key: String): String? = map[key] as? String
    override fun putString(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    override fun getBoolean(key: String, default: Boolean): Boolean = map[key] as? Boolean ?: default
    override fun putBoolean(key: String, value: Boolean) { map[key] = value }
    override fun getInt(key: String, default: Int): Int = map[key] as? Int ?: default
    override fun putInt(key: String, value: Int) { map[key] = value }
    override fun getLong(key: String, default: Long): Long = map[key] as? Long ?: default
    override fun putLong(key: String, value: Long) { map[key] = value }
    override fun getFloat(key: String, default: Float): Float = map[key] as? Float ?: default
    override fun putFloat(key: String, value: Float) { map[key] = value }
    override fun contains(key: String): Boolean = key in map
    override fun remove(key: String) { map.remove(key) }
}

class HomeFeedMixerTest {
    private fun spTrack(id: String, name: String, artist: String, durationMs: Int = 200_000, isrc: String = "") =
        FullTrack(
            id = id,
            name = name,
            externalUri = "https://open.spotify.com/track/$id",
            explicit = false,
            durationMs = durationMs,
            isrc = isrc,
            artists = listOf(SimpleArtist("a-$artist", artist)),
            album = null,
        )

    private fun ytmTrack(videoId: String, title: String, artist: String, durationSec: Int = 200) =
        YtmTrack(
            videoId = videoId,
            title = title,
            artists = listOf(YtmArtistRef("uc-$artist", artist)),
            albumId = null,
            durationSec = durationSec,
            thumbnailUrl = "",
        )

    @Test
    fun feedModeDefaultsToAllAndPersistsSelection() {
        val prefs = MapStore()
        assertEquals(HomeFeedMode.ALL, HomeFeedMode.load(prefs))
        HomeFeedMode.save(prefs, HomeFeedMode.MIX)
        assertEquals(HomeFeedMode.MIX, HomeFeedMode.load(prefs))
        HomeFeedMode.save(prefs, HomeFeedMode.YOUTUBE_MUSIC)
        assertEquals(HomeFeedMode.YOUTUBE_MUSIC, HomeFeedMode.load(prefs))
    }

    @Test
    fun interleavesBothProvidersAndPreservesOrigin() {
        val sp = listOf(
            MixedTrackItem(FeedProvider.SPOTIFY, spTrack("sp1", "Alpha", "Artist A")),
            MixedTrackItem(FeedProvider.SPOTIFY, spTrack("sp2", "Beta", "Artist B")),
        )
        val ytm = listOf(
            MixedTrackItem(FeedProvider.YOUTUBE_MUSIC, ytmTrack("vid1", "Gamma", "Artist C").toFullTrack()),
            MixedTrackItem(FeedProvider.YOUTUBE_MUSIC, ytmTrack("vid2", "Delta", "Artist D").toFullTrack()),
        )
        val mixed = HomeFeedMixer.interleaveAndDedupeTracks(sp, ytm, limit = 10)
        assertEquals(
            listOf(FeedProvider.SPOTIFY, FeedProvider.YOUTUBE_MUSIC, FeedProvider.SPOTIFY, FeedProvider.YOUTUBE_MUSIC),
            mixed.map { it.provider },
        )
        assertEquals(listOf("sp1", "ytm:vid1", "sp2", "ytm:vid2"), mixed.map { it.track.id })
    }

    @Test
    fun deduplicatesExactSameRecordingButNeverMergesDifferentSongsWithSameTitle() {
        val sp = listOf(
            MixedTrackItem(FeedProvider.SPOTIFY, spTrack("sp1", "Hello", "Adele", durationMs = 295_000, isrc = "ISRC1")),
            MixedTrackItem(FeedProvider.SPOTIFY, spTrack("sp2", "Hello", "Lionel Richie", durationMs = 251_000)),
        )
        val ytm = listOf(
            // Same song as Adele's (same artist + matching duration): must deduplicate.
            MixedTrackItem(FeedProvider.YOUTUBE_MUSIC, ytmTrack("vid1", "Hello (Official Video)", "Adele", durationSec = 296).toFullTrack()),
            // Different artist with the same title "Hello": MUST NOT be merged!
            MixedTrackItem(FeedProvider.YOUTUBE_MUSIC, ytmTrack("vid2", "Hello", "Martin Solveig", durationSec = 191).toFullTrack()),
        )
        val mixed = HomeFeedMixer.interleaveAndDedupeTracks(sp, ytm, limit = 10)
        assertEquals(3, mixed.size)
        assertEquals(listOf("sp1", "sp2", "ytm:vid2"), mixed.map { it.track.id })
    }

    @Test
    fun gracefullyDegradesWhenOnlyOneProviderHasResults() {
        val ytmHome = YtmHome(
            moods = emptyList(),
            shelves = listOf(
                YtmHomeShelf(
                    id = "quick_picks",
                    title = "",
                    kind = "quick_picks",
                    tracks = listOf(ytmTrack("v1", "Song One", "Artist X")),
                    playlists = listOf(YtmPlaylist("PL1", "YTM Hits", "YouTube Music", "", emptyList())),
                )
            ),
        )
        val onlyYtm = HomeFeedMixer.buildMix(emptyList(), emptyList(), ytmHome)
        assertEquals(1, onlyYtm.tracks.size)
        assertEquals(FeedProvider.YOUTUBE_MUSIC, onlyYtm.tracks.first().provider)
        assertEquals(1, onlyYtm.collections.size)

        val bothEmpty = HomeFeedMixer.buildMix(emptyList(), emptyList(), null)
        assertTrue(bothEmpty.isEmpty)
    }
}
