// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/CoreRequests.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.metrics.PlayImportReport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** What Home offers again (`core_engine/src/metrics/again.rs`). */
/** The parts of a video that are not its song (start and end, in ms) and how long that video is. */
@Serializable
data class NonMusic(val cuts: List<List<Long>> = emptyList(), val videoMs: Long = 0)

@Serializable
data class Memories(val thisWeek: List<PlayEvent> = emptyList(), val since: Long = 0, val forgotten: List<PlayEvent> = emptyList())

@Serializable
data class ListenAgain(val songs: List<PlayEvent> = emptyList(), val shortcuts: List<Shortcut> = emptyList()) {
    @Serializable
    data class Shortcut(
        /** `album` or `artist`. */
        val kind: String = "",
        val id: String = "",
        val name: String = "",
        val subtitle: String = "",
        val imageUrl: String = "",
        /** The id is YouTube Music's, which nothing in it says. */
        val youtubeMusic: Boolean = false,
    )
}

/** What the most played artists play (`core_engine/src/metrics/genres.rs`); [pending] artists are still to be asked about. */
@Serializable
data class TopGenres(val genres: List<Genre> = emptyList(), val pending: Int = 0) {
    @Serializable
    data class Genre(val name: String = "", val percent: Double = 0.0)
}

/** What opens and writes the encrypted Drive copy; kept by a device instead of the passphrase. */
@Serializable
data class BackupKey(val key: String = "", val salt: String = "", val cost: Cost = Cost()) {
    @Serializable
    data class Cost(val memoryKib: Int = 0, val passes: Int = 0, val lanes: Int = 0)
}

/** Whose YouTube Music account it is. */
@Serializable
data class YtmAccount(val name: String = "", val handle: String = "", val imageUrl: String = "")

/** The account's library; [missing] names the parts that could not be read this time. */
@Serializable
data class YtmAccountLibrary(
    val tracks: List<YtmTrack> = emptyList(),
    val albums: List<YtmAlbumSlim> = emptyList(),
    val artists: List<YtmArtistItem> = emptyList(),
    val playlists: List<YtmPlaylist> = emptyList(),
    val missing: List<String> = emptyList(),
)

/**
 * The core's `request` module (`core_engine/src/request.rs`), one function per method. Each throws a
 * [SpotifyEngineException] carrying the failure's kind, so `classifyError` and `retrying` read it as
 * they read every other bridge's.
 */
object CoreRequests {
    @Serializable private data class Text(val text: String = "")
    @Serializable private data class Id(val id: String = "")

    private suspend fun ask(method: String, build: JsonObjectBuilder.() -> Unit = {}): String =
        NativeEngine.request(method, buildJsonObject(build).toString())

    /** For a method whose only answer is that it worked. */
    private suspend fun done(method: String, build: JsonObjectBuilder.() -> Unit = {}) {
        decodeCheckedWire<JsonObject>(ask(method, build))
    }

    private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
    private fun key(key: BackupKey) = RustifyJson.encodeToJsonElement(BackupKey.serializer(), key)

    /** Each line in Latin letters, or null where it already is (or in a script the core does not read). */
    suspend fun romanize(lines: List<String>): List<String?> =
        (RustifyJson.parseToJsonElement(ask("romanize") { put("lines", strings(lines)) }) as? JsonArray)
            ?.map { (it as? JsonPrimitive)?.contentOrNull }
            ?.takeIf { it.size == lines.size }
            ?: List(lines.size) { null }

    suspend fun listenAgain(zoneJson: String, songs: Int, shortcuts: Int): ListenAgain =
        decodeCheckedWire(ask("listenAgain") {
            put("zone", RustifyJson.parseToJsonElement(zoneJson))
            put("songs", songs)
            put("shortcuts", shortcuts)
        })

    /** What of a YouTube video is not its song, as SponsorBlock's users marked it. */
    suspend fun nonMusic(videoId: String): NonMusic = decodeCheckedWire(ask("nonMusic") { put("id", videoId) })

    /** This week in other years, and favourites not heard for months: at most [most] songs of each. */
    suspend fun memories(most: Int): Memories = decodeCheckedWire(ask("memories") { put("most", most) })

    /** The places of the songs that are in [songs] (name and main artist) more than once, a group per song. */
    suspend fun repeatedSongs(songs: List<Pair<String, String>>): List<List<Int>> = decodeCheckedWire(ask("repeatedSongs") {
        put("songs", JsonArray(songs.map { (name, artist) -> strings(listOf(name, artist)) }))
    })

    /** The account's last 50 plays on any device, into the history. Needs a session. */
    suspend fun spotifyRecentPlays(): PlayImportReport = decodeCheckedWire(ask("spotifyRecentPlays"))

    /** The genres of [artists] (name and plays), asking MusicBrainz about at most [ask] of them, a second each. */
    suspend fun topGenres(artists: List<Pair<String, Int>>, ask: Int): TopGenres = decodeCheckedWire(ask("topGenres") {
        put("artists", JsonArray(artists.map { (name, plays) -> buildJsonObject { put("name", name); put("plays", plays) } }))
        put("ask", ask)
    })

    /** The key for [passphrase]: the one [copy] was written with (fails if it does not open it), or a new one. */
    suspend fun backupKey(passphrase: String, copy: String?): BackupKey =
        decodeCheckedWire(ask("backupKey") { put("passphrase", passphrase); put("copy", copy) })

    suspend fun backupSeal(key: BackupKey, text: String): String =
        decodeCheckedWire<Text>(ask("backupSeal") { put("key", key(key)); put("text", text) }).text

    suspend fun backupOpen(key: BackupKey, text: String): String =
        decodeCheckedWire<Text>(ask("backupOpen") { put("key", key(key)); put("text", text) }).text

    suspend fun devicesNewKey(): String =
        (decodeCheckedWire<JsonObject>(ask("devicesNewKey"))["key"] as? JsonPrimitive)?.contentOrNull
            ?: throw SpotifyEngineException("the core made no key")

    suspend fun devicesJoin(config: JsonObject) = done("devicesJoin") { put("config", config) }

    /** What the other devices said within [timeoutMs]. */
    suspend fun devicesPoll(timeoutMs: Int): List<JsonObject> =
        (RustifyJson.parseToJsonElement(ask("devicesPoll") { put("timeoutMs", timeoutMs) }) as? JsonArray)
            .orEmpty().filterIsInstance<JsonObject>()

    suspend fun devicesPublish(status: JsonObject) = done("devicesPublish") { put("status", status) }
    suspend fun devicesSend(to: String, body: JsonElement) = done("devicesSend") { put("to", to); put("body", body) }
    suspend fun devicesLeave() = done("devicesLeave")

    /** One song by its video id. */
    suspend fun ytmTrack(id: String): YtmTrack = decodeCheckedWire(ask("ytmTrack") { put("id", id) })

    /** What YouTube Music plays after the song [id]. */
    suspend fun ytmRadio(id: String): List<YtmTrack> = decodeCheckedWire(ask("ytmRadio") { put("id", id) })

    suspend fun ytmSignIn(cookie: String): YtmAccount = decodeCheckedWire(ask("ytmSignIn") { put("cookie", cookie) })
    suspend fun ytmSignOut() = done("ytmSignOut")
    suspend fun ytmLibrary(): YtmAccountLibrary = decodeCheckedWire(ask("ytmLibrary"))
    suspend fun ytmPlaylist(id: String): YtmPlaylist = decodeCheckedWire(ask("ytmPlaylist") { put("id", id) })
    suspend fun ytmLike(videoId: String, liked: Boolean) = done("ytmLike") { put("videoId", videoId); put("liked", liked) }
    suspend fun ytmCreatePlaylist(title: String, videoIds: List<String>): String =
        decodeCheckedWire<Id>(ask("ytmCreatePlaylist") { put("title", title); put("videoIds", strings(videoIds)) }).id
    suspend fun ytmAddToPlaylist(id: String, videoIds: List<String>) =
        done("ytmAddToPlaylist") { put("id", id); put("videoIds", strings(videoIds)) }
}
