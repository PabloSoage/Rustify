// sharedUi/src/commonMain/kotlin/com/varuna/rustify/friends/SentThings.kt
package com.varuna.rustify.friends

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimpleAlbum
import com.varuna.rustify.bridge.SimpleArtist
import com.varuna.rustify.bridge.SpotifyImage
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.TrackStubs
import com.varuna.rustify.bridge.effectiveCoverUrl
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * What friends send each other besides words. A song goes as what it is, never where it is: not the address of its audio, nor
 * that of a file here. What comes was written by somebody else's app, so of it is taken only what has the shape it should.
 */
object SentThings {
    private val SPOTIFY = Regex("[A-Za-z0-9]{22}")
    private val YOUTUBE = Regex("[A-Za-z0-9_-]{11}")
    private val JAM = Regex("[A-Z0-9]{12}")
    /** A picture from anywhere else would tell its owner when it is looked at, and from where. */
    private val PICTURES = listOf("i.scdn.co", "mosaic.scdn.co", "image-cdn-ak.spotifycdn.com", "image-cdn-fa.spotifycdn.com", "i.ytimg.com", "lh3.googleusercontent.com", "yt3.googleusercontent.com")
    private const val MOST = 200

    fun song(track: FullTrack): JsonObject = buildJsonObject {
        put("type", "song")
        publicId(track.id)?.let { put("id", it) }
        put("title", track.name.take(MOST))
        put("artist", track.artists.joinToString(", ") { it.name }.take(MOST))
        put("durationMs", track.durationMs)
        track.effectiveCoverUrl()?.takeIf(::isPicture)?.let { put("cover", it) }
    }

    fun jam(code: String): JsonObject = buildJsonObject { put("type", "jam"); put("code", bare(code)) }

    /** Null when it is no song. Its id is empty when only its name is known: it is to be searched for. */
    fun songOf(body: JsonObject?): FullTrack? {
        if (body.text("type") != "song") return null
        val title = body.text("title").take(MOST).trim()
        if (title.isEmpty()) return null
        val artist = body.text("artist").take(MOST).trim()
        val long = (body?.get("durationMs") as? JsonPrimitive)?.longOrNull?.coerceIn(0, 24L * 3_600_000) ?: 0
        val stub = TrackStubs.of(publicId(body.text("id")).orEmpty(), title, artist, long)
        val cover = body.text("cover").takeIf(::isPicture) ?: return stub
        return stub.copy(artists = listOf(SimpleArtist("", artist, "", null)), album = SimpleAlbum("", "", "", null, null, listOf(SpotifyImage(cover))))
    }

    fun jamOf(body: JsonObject?): String? = bare(body.text("code")).takeIf { body.text("type") == "jam" && JAM.matches(it) }

    /** The id where it means the same to everybody. */
    private fun publicId(id: String?): String? = when (val ref = TrackRef.parse(id)) {
        is TrackRef.Spotify -> ref.raw.takeIf(SPOTIFY::matches)
        is TrackRef.Ytm -> ref.raw.takeIf { YOUTUBE.matches(ref.videoId) }
        else -> null
    }

    private fun isPicture(url: String): Boolean =
        url.length < 500 && url.startsWith("https://") && url.removePrefix("https://").substringBefore('/') in PICTURES

    private fun bare(code: String) = code.filter { it.isLetterOrDigit() }.uppercase()

    private fun JsonObject?.text(key: String): String = (this?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
