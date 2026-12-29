// shared/src/commonMain/kotlin/com/varuna/rustify/engine/StreamResolver.kt
package com.varuna.rustify.engine

import com.varuna.rustify.bridge.DavMusic
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where a track's audio comes from on the platforms that play through the core's engine (desktop,
 * iOS): a local file from its own path, a `ytm:` id as that video, a Spotify track through the
 * core's resolver, as on the phone. One answer for [QueuePlayer] and for the desktop's downloads, so
 * what is downloaded is the recording that plays.
 *
 * With [sources] set (the desktop: the phone's chain of audio sources, in the order and with the
 * settings the user chose), a track that is not a file is resolved by them. Without (iOS, for now),
 * by the core's resolver and InnerTube directly.
 */
class StreamResolver(
    private val backend: PlayerBackend,
    /** The platform's chain of audio sources, when it has one. */
    var sources: Sources? = null,
) {
    /**
     * The app's own copy of a track, kept for when there is no network (smart downloads). Asked for
     * the song, so never with a hint; the user's local music goes first.
     */
    var keptCopy: ((FullTrack) -> Stream?)? = null

    /**
     * The song's own file without its voice, when one is singing along and it is there: a path. The song's, so never with
     * a hint, and before anything else that could play it.
     */
    var sungCopy: (suspend (FullTrack) -> String?)? = null

    /** How loud each song turned out to be, for the same song from another place to be played the same. */
    private val loudness = mutableMapOf<String, Double>()

    /** What `resolveInnertubeAudio` answers (`youtube::innertube::InnertubeAudio`), the fields used here. */
    @Serializable
    data class Stream(
        val url: String = "",
        val mimeType: String = "",
        val loudnessDb: Double? = null,
        /** The stream's size when YouTube says it, for a download's progress. */
        val contentLength: Long? = null,
        val success: Boolean? = null,
        val error: String? = null,
    ) {
        val plays: Boolean get() = success != false && url.isNotBlank()
    }

    /**
     * A platform's chain of audio sources (the phone's `AudioSourceChain`, on the desktop).
     *
     * [hint] is a YouTube video id: play *that* recording rather than whatever the track resolves
     * to. A chain asked with one asks only the sources that can honour it.
     */
    interface Sources {
        /**
         * The stream for [track]; null, or one with `success` false that says why, when no source had one. Its
         * metadata is registered first.
         */
        suspend fun resolve(track: FullTrack, hint: String?): Stream?
    }

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /**
     * The stream for [track], or null when there is none. [localCopy] is asked for a track that is
     * not a file of its own (the phone's "match local first"): its answer, a `file://` URI, wins.
     *
     * [hint] is a YouTube video id: play *this* recording of the track (a chosen alternative, an
     * audition, a retry of one). A hint names a recording, and the local copy is the song's, so with
     * one it is not asked; a chain is asked with the hint; without a chain, the video is played.
     */
    suspend fun resolve(
        track: FullTrack,
        localCopy: (suspend (FullTrack) -> String?)? = null,
        hint: String? = null,
    ): Stream? = attempt(track, localCopy, hint)?.takeIf { it.plays }

    /** [resolve], but when a source said why it has none, that comes back: a [Stream] that does not [Stream.plays]. */
    suspend fun attempt(track: FullTrack, localCopy: (suspend (FullTrack) -> String?)? = null, hint: String? = null): Stream? {
        val id = track.id
        if (id != null && hint.isNullOrBlank()) sungCopy?.invoke(track)?.let { return Stream(url = it, loudnessDb = loudness[id]) }
        return elsewhere(track, localCopy, hint)?.also { found -> if (id != null) found.loudnessDb?.let { loudness[id] = it } }
    }

    private suspend fun elsewhere(track: FullTrack, localCopy: (suspend (FullTrack) -> String?)?, hint: String?): Stream? {
        val id = track.id ?: return null
        val ref = TrackRef.parse(id) ?: return null
        val chosen = hint?.takeIf { it.isNotBlank() }
        when (ref) {
            // A file on this computer is played from where it is: no resolver, and not through the
            // core's local server either, which would add a hop to something that has no problem.
            // Only a file:// URI names one; a phone's content:// track has nothing here to open.
            is TrackRef.Local -> return when {
                ref.uri.startsWith("file:") -> Stream(url = ref.uri)
                DavMusic.isHere(ref.uri) -> DavMusic.playable(ref.uri)?.let { Stream(url = it) }
                else -> null
            }
            // `#live` is how the core's engine knows a stream that never ends (engine/live.rs).
            is TrackRef.Radio -> return Stream(url = ref.url + "#live")
            is TrackRef.Episode -> return keptCopy?.invoke(track) ?: Stream(url = ref.url)
            is TrackRef.Ytm -> if (chosen == null) keptCopy?.invoke(track)?.let { return it }
            is TrackRef.Spotify, is TrackRef.SpotifyLocal -> {
                if (chosen == null) {
                    localCopy?.invoke(track)?.let { return Stream(url = it) }
                    keptCopy?.invoke(track)?.let { return it }
                }
                // The resolvers match a Spotify track by its metadata, so they need it first.
                backend.registerTrackMetadata(track)
            }
        }
        sources?.let { chain ->
            // A ytm: id is the video itself, which makes it a hint (and the one that wins), as on the
            // phone (AudioPlayerService.playTrack): only the sources that fetch from YouTube are asked.
            return chain.resolve(track, (ref as? TrackRef.Ytm)?.videoId ?: chosen)
        }
        val videoId = when (ref) {
            is TrackRef.Local, is TrackRef.Radio, is TrackRef.Episode -> null // answered above
            is TrackRef.Ytm -> ref.videoId
            // A Spotify track: the video asked for, else the same resolver the phone uses, with the
            // metadata registered above.
            is TrackRef.Spotify, is TrackRef.SpotifyLocal -> chosen ?: VIDEO_ID.find(backend.resolveYouTubeId(id))?.value
        } ?: return null
        // AAC (itag 140): the engine's decoder has no Opus (core_engine/src/engine/decode.rs).
        val raw = backend.resolveAudio(videoId, """{"prefer":"aac","maxKbps":0}""")
        return runCatching { json.decodeFromString(Stream.serializer(), raw) }.getOrNull()
    }

    private companion object {
        /** A YouTube video id inside whatever the resolver answered. */
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
