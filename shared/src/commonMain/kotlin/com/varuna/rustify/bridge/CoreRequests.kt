// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/CoreRequests.kt
package com.varuna.rustify.bridge

import com.varuna.rustify.studio.AbxPair
import com.varuna.rustify.studio.Impulse
import com.varuna.rustify.studio.NoiseSound
import com.varuna.rustify.studio.Taken
import kotlinx.serialization.json.JsonNull
import com.varuna.rustify.metrics.PlayEvent
import com.varuna.rustify.metrics.PlayImportReport
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import kotlinx.serialization.json.putJsonArray

/** What Home offers again (`core_engine/src/metrics/again.rs`). */
/** The parts of a video that are not its song (start and end, in ms) and how long that video is. */
@Serializable
data class NonMusic(val cuts: List<List<Long>> = emptyList(), val videoMs: Long = 0)

@Serializable
enum class SmartOrder {
    @kotlinx.serialization.SerialName("mostPlayed") MostPlayed,
    @kotlinx.serialization.SerialName("recent") Recent,
    @kotlinx.serialization.SerialName("oldest") Oldest,
    @kotlinx.serialization.SerialName("newest") Newest,
    @kotlinx.serialization.SerialName("shuffled") Shuffled,
}

/** What a playlist that makes itself holds (`metrics::smart::Rules` in the core); 0 and empty are no rule. */
@Serializable
data class SmartRules(
    val minPlays: Int = 0,
    val maxPlays: Int = 0,
    val playedWithin: Int = 0,
    val notPlayedFor: Int = 0,
    val foundWithin: Int = 0,
    val artists: String = "",
    val longestMin: Int = 0,
    val shortestMin: Int = 0,
    val likedOnly: Boolean = false,
    val noSkipped: Boolean = false,
    val order: SmartOrder = SmartOrder.MostPlayed,
    val most: Int = 0,
)

@Serializable
data class SmartPlaylist(
    val name: String, val rules: SmartRules = SmartRules(),
    /** What was said to make it, in order; empty when it is made of [rules] alone. */
    val said: List<String> = emptyList(),
    val keep: KeptBySelf = KeptBySelf(),
    /** The songs it has, for one that was said. */
    val songs: List<PlayEvent> = emptyList(),
    /** When it is made again, ms since the epoch; 0 for as soon as can be. */
    val next: Long = 0,
)

/** When and how a playlist that was said is made again. */
@Serializable
data class KeptBySelf(
    /** Minutes since midnight. */
    val at: Int = 6 * 60,
    /** Bits from Monday; none is every day. */
    val days: Int = 0,
    /** What is new goes over what there was, instead of in its place. */
    val onTop: Boolean = false,
    val most: Int = 40,
)

/** The minutes of each day up to [today], which is in days since 1970. */
@Serializable
data class ListeningDays(val today: Long = 0, val minutes: List<Long> = emptyList())

/** [part] is 0 for the night, 1 the morning, 2 the afternoon, 3 the evening. */
@Serializable
data class ListeningMoment(val part: Int = 0, val songs: List<PlayEvent> = emptyList())

@Serializable
data class SongStory(
    val plays: Int = 0,
    val listenedMs: Long = 0,
    val first: Long = 0,
    val last: Long = 0,
    /** Among all the songs by plays, from 1; 0 when never played. */
    val place: Int = 0,
    val bestDayPlays: Int = 0,
    /** Days since 1970. */
    val bestDay: Long = 0,
    val hour: Int = 0,
    /** `[year, plays]`, every year since the first. */
    val years: List<List<Long>> = emptyList(),
    /** How many songs of its artist have been played, this one among them. */
    val ofArtist: Int = 0,
)

@Serializable
data class Chromecast(val address: String, val port: Int, val name: String)

@Serializable
data class ChromecastSong(val url: String = "", val title: String = "", val artist: String = "", val cover: String = "", val durationMs: Long = 0)

/** [state] in UPnP's words, as [com.varuna.rustify.cast.DlnaController.transportState]. */
@Serializable
data class ChromecastState(val state: String = "", val positionMs: Long = 0)

/** A song of a playlist from elsewhere, as it is named there (`playlists` in the core). */
@Serializable
data class ListedSong(val title: String, val artists: List<String> = emptyList(), val album: String = "", val durationMs: Int = 0, val isrc: String = "")

@Serializable
data class ListedSongs(val name: String = "", val songs: List<ListedSong> = emptyList())

/** A song heard by the microphone (`recognize` in the core); [at] and [id] are the history's. */
@Serializable
data class KnownSong(val title: String, val artist: String = "", val image: String = "", val at: Long = 0, val id: String = "")

@Serializable
data class RecognizeAnswer(val song: KnownSong? = null, val waiting: Boolean = false)

@Serializable
data class KnownSongs(val songs: List<KnownSong> = emptyList(), val waiting: Int = 0)

/** A station (`radio:<address>`, a track's id) or a show (`podcast:<feed>`). */
@Serializable
data class FeedItem(val id: String, val title: String = "", val subtitle: String = "", val image: String = "")

@Serializable
data class Episode(
    val id: String,
    val title: String = "",
    val about: String = "",
    val publishedAt: Long = 0,
    val durationMs: Long = 0,
    val image: String = "",
    val heard: Boolean = false,
    val show: FeedItem,
)

/** Somebody followed on Spotify, and the song they play or last played: since [at], from the list [from]. */
@Serializable
data class FollowedListening(
    val userId: String, val name: String = "", val image: String = "", val at: Long = 0,
    val trackId: String, val title: String = "", val artistId: String = "", val artist: String = "",
    val albumId: String = "", val album: String = "", val cover: String = "", val from: String = "",
)

@Serializable
data class PodcastShow(val item: FeedItem, val about: String = "", val episodes: List<Episode> = emptyList())

/** A song of one's own to guess, what the songs it came from are called, and eight names with its own among them. */
@Serializable
data class OwnTundle(val song: PlayEvent, val names: List<String>, val options: List<String>)

/** A song to guess: the names to choose from, which of them sounds, and from where. */
@Serializable
data class GuessRound(val choices: List<PlayEvent>, val right: Int, val startMs: Long)

@Serializable
data class Tundle(
    val day: Long,
    val number: Long,
    val title: String,
    val artist: String,
    val tries: List<String?>,
    val marks: List<Mark>,
    val won: Boolean,
    val over: Boolean,
    val clipMs: Long,
    val streak: Int,
    val longest: Int,
    val share: String,
    /** The names were asked for, and they are [options]: the song's among others. */
    val helped: Boolean,
    val options: List<String>,
) {
    @Serializable
    enum class Mark {
        @kotlinx.serialization.SerialName("unused") Unused,
        @kotlinx.serialization.SerialName("skipped") Skipped,
        @kotlinx.serialization.SerialName("wrong") Wrong,
        @kotlinx.serialization.SerialName("right") Right,
    }
}

@Serializable
data class Memories(
    val thisWeek: List<PlayEvent> = emptyList(), val since: Long = 0, val forgotten: List<PlayEvent> = emptyList(),
    /** This very day of other years, the latest first. */
    val thisDay: List<Day> = emptyList(),
) {
    @Serializable
    data class Day(val years: Int = 0, val songs: List<PlayEvent> = emptyList())
}

/** Where the most played artists are from (`core_engine/src/metrics/origins.rs`); [code] is the country's two letters. */
@Serializable
data class TopCountries(val countries: List<Country> = emptyList(), val pending: Int = 0) {
    @Serializable
    data class Country(val code: String = "", val plays: Int = 0, val artists: List<String> = emptyList())
}

/** A record announced; [date] is a day, a month or a year, as exact as what was said. */
@Serializable
data class AlbumSoon(val id: String = "", val title: String = "", val artist: String = "", val date: String = "", val kind: String = "")

@Serializable
data class ListenAgain(val songs: List<PlayEvent> = emptyList(), val shortcuts: List<Shortcut> = emptyList()) {
    @Serializable
    data class Shortcut(
        /** `album` or `artist`; pinned by hand, also `playlist`, `track`, `show`, `folder` or `dj`. */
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
data class YtmAccount(
    val name: String = "",
    val handle: String = "",
    val imageUrl: String = "",
    val refreshedCookie: String? = null,
)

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

    private fun events(songs: List<PlayEvent>) = JsonArray(songs.map { RustifyJson.encodeToJsonElement(PlayEvent.serializer(), it) })
    private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
    private fun key(key: BackupKey) = RustifyJson.encodeToJsonElement(BackupKey.serializer(), key)

    /** How the kanji of each line are said; empty for every line of a song that is not Japanese. */
    suspend fun furigana(lines: List<String>): List<List<KanjiSaid>> = decodeCheckedWire(ask("furigana") { put("lines", strings(lines)) })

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

    /** The songs [rules] choose from the history; [liked] are the ids of the liked ones, for the rule about them. */
    suspend fun smartPlaylist(rules: SmartRules, liked: List<String>): List<PlayEvent> = decodeCheckedWire(ask("smartPlaylist") {
        put("rules", RustifyJson.encodeToJsonElement(SmartRules.serializer(), rules))
        put("liked", strings(liked))
    })

    suspend fun listeningCalendar(zoneJson: String, days: Int): ListeningDays = decodeCheckedWire(ask("listeningCalendar") {
        put("zone", RustifyJson.parseToJsonElement(zoneJson))
        put("days", days)
    })

    /** The songs of this hour of this kind of day, at most [most]. */
    suspend fun listeningMoment(zoneJson: String, most: Int): ListeningMoment = decodeCheckedWire(ask("listeningMoment") {
        put("zone", RustifyJson.parseToJsonElement(zoneJson))
        put("most", most)
    })

    /** What was played on [day] (days since 1970 where the device is), in order. */
    suspend fun listeningDay(zoneJson: String, day: Long): List<PlayEvent> = decodeCheckedWire(ask("listeningDay") {
        put("zone", RustifyJson.parseToJsonElement(zoneJson))
        put("day", day)
    })

    /** What the history says of a song, whatever id it was played with. */
    suspend fun songStory(zoneJson: String, name: String, artist: String): SongStory = decodeCheckedWire(ask("songStory") {
        put("zone", RustifyJson.parseToJsonElement(zoneJson))
        put("name", name)
        put("artist", artist)
    })

    /** The colour that stands out in [pixels] (ARGB), light enough to read on dark; null for a grey picture. */
    suspend fun accentOf(pixels: IntArray): Int? =
        decodeCheckedWire(ask("accentOf") { put("pixels", JsonArray(pixels.map(::JsonPrimitive))) })

    /** The next time it is [minutes] past midnight on one of [days] (bits from Monday, 0 for any), ms since the epoch. */
    suspend fun alarmNext(zone: String, minutes: Int, days: Int): Long =
        decodeCheckedWire(ask("alarmNext") { put("zone", Json.parseToJsonElement(zone)); put("minutes", minutes); put("days", days) })

    /** The Chromecasts, and what speaks as one, that answer on this network within [waitMs]. */
    suspend fun chromecasts(waitMs: Long): List<Chromecast> = decodeCheckedWire(ask("chromecasts") { put("waitMs", waitMs) })

    /** [action] (`play` with a [song], `pause`, `resume`, `seek`, `stop`, or `state`) at the Chromecast [to], `address:port`. */
    suspend fun chromecast(to: String, action: String, song: ChromecastSong = ChromecastSong(), positionMs: Long = 0): ChromecastState =
        decodeCheckedWire(ask("chromecast") {
            put("to", to); put("action", action); put("positionMs", positionMs)
            put("song", Json.encodeToJsonElement(ChromecastSong.serializer(), song))
        })

    /** This device's own address on the network [address] is in. */
    suspend fun addressFacing(address: String): String? = decodeCheckedWire(ask("addressFacing") { put("address", address) })

    /** The songs of a playlist from elsewhere: a Deezer or Apple Music link, a CSV, an M3U, or `artist - title` lines. */
    suspend fun playlistRead(text: String): ListedSongs = decodeCheckedWire(ask("playlistRead") { put("text", text) })

    /** [song] on YouTube Music; null when nothing there is surely it. */
    suspend fun playlistFind(song: ListedSong): YtmTrack? =
        decodeCheckedWire(ask("playlistFind") { put("song", Json.encodeToJsonElement(ListedSong.serializer(), song)) })

    /** [songs] as a CSV that other services' importers read. */
    suspend fun playlistCsv(songs: List<ListedSong>): String =
        decodeCheckedWire(ask("playlistCsv") { put("songs", JsonArray(songs.map { Json.encodeToJsonElement(ListedSong.serializer(), it) })) })

    /** What the desk's lights do from now on (`lights.rs`); [colour] is 0xRRGGBB. */
    suspend fun lights(beat: Boolean, cover: Boolean, colour: Int, playing: Boolean, address: String) =
        done("lights") { put("beat", beat); put("cover", cover); put("colour", colour); put("playing", playing); put("address", address) }

    /** Gives the core what plays (mono, 16-bit little-endian) where it does not play it; the colour to show now. */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    suspend fun lightsHear(rate: Int, pcm: ByteArray): Int =
        decodeCheckedWire(ask("lightsHear") { put("rate", rate); put("samples", kotlin.io.encoding.Base64.encode(pcm)) })

    /** The devices of the OpenRGB server at [address] (empty: this machine's). */
    suspend fun lightsDevices(address: String): List<String> = decodeCheckedWire(ask("lightsDevices") { put("address", address) })

    /** What the Discord profile of whoever is at this computer shows (`discord.rs`); with no [title], nothing. */
    suspend fun discord(app: String, title: String, artist: String, album: String, cover: String, startedMs: Long, durationMs: Long) =
        done("discord") {
            put("app", app); put("title", title); put("artist", artist); put("album", album); put("cover", cover)
            put("startedMs", startedMs); put("durationMs", durationMs)
        }

    /** Where [service] (see `OpenAudioSource`) has the whole song, or null when it does not. */
    suspend fun openStream(service: String, title: String, artists: List<String>, durationMs: Long, isrc: String): String? =
        decodeCheckedWire(ask("openStream") {
            put("service", service)
            put("title", title)
            put("artists", JsonArray(artists.map(::JsonPrimitive)))
            put("durationMs", durationMs)
            put("isrc", isrc)
        })

    /**
     * The song in [pcm] (mono, 16-bit little-endian, 16 kHz). With no network and [keep], its
     * fingerprint waits for [recognized].
     */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    suspend fun recognize(pcm: ByteArray, keep: Boolean): RecognizeAnswer =
        decodeCheckedWire(ask("recognize") { put("samples", kotlin.io.encoding.Base64.encode(pcm)); put("keep", keep) })

    /** The songs recognised so far; with [retry], after asking about the ones waiting. */
    suspend fun recognized(retry: Boolean): KnownSongs = decodeCheckedWire(ask("recognized") { put("retry", retry) })

    suspend fun forgetSong(id: String) = done("forgetSong") { put("id", id) }

    /** Stations of the directory; blank asks for all, the most listened to first. */
    suspend fun radioStations(name: String, tag: String = "", country: String = ""): List<FeedItem> =
        decodeCheckedWire(ask("radioStations") { put("name", name); put("tag", tag); put("country", country) })

    /** What the station at [url] is playing; empty when it does not say. */
    suspend fun radioTitle(url: String): String = decodeCheckedWire(ask("radioTitle") { put("url", url) })
    /** Audiobooks of the public domain by title or author, the newest with no [text]. Each is a podcast from there on. */
    suspend fun bookSearch(text: String): List<FeedItem> = decodeCheckedWire(ask("bookSearch") { put("text", text) })

    /** The countries of [artists] (name and plays), asking MusicBrainz about at most [ask] of them, a second each. */
    suspend fun topCountries(artists: List<Pair<String, Int>>, ask: Int): TopCountries = decodeCheckedWire(ask("topCountries") {
        put("artists", JsonArray(artists.map { (name, plays) -> buildJsonObject { put("name", name); put("plays", plays) } }))
        put("ask", ask)
    })

    /** What [names] have announced and is not out, soonest first. MusicBrainz is asked once a day. */
    suspend fun albumsSoon(names: List<String>): List<AlbumSoon> = decodeCheckedWire(ask("albumsSoon") { put("names", strings(names)) })

    suspend fun podcastSearch(text: String, country: String): List<FeedItem> =
        decodeCheckedWire(ask("podcastSearch") { put("text", text); put("country", country) })
    suspend fun podcastTop(country: String): List<FeedItem> = decodeCheckedWire(ask("podcastTop") { put("country", country) })
    suspend fun podcastShow(feed: String): PodcastShow = decodeCheckedWire(ask("podcastShow") { put("feed", feed) })

    /** The newest episodes of the shows followed. */
    suspend fun podcastLatest(): List<Episode> = decodeCheckedWire(ask("podcastLatest"))

    /** What is followed: [kind] is `radio:` or `podcast:`. */
    suspend fun follows(kind: String): List<FeedItem> = decodeCheckedWire(ask("follows") { put("kind", kind) })
    suspend fun follow(item: FeedItem, on: Boolean) =
        done("follow") { put("item", RustifyJson.encodeToJsonElement(FeedItem.serializer(), item)); put("on", on) }
    suspend fun episodeHeard(url: String, on: Boolean) = done("episodeHeard") { put("url", url); put("on", on) }
    suspend fun opmlExport(): String = decodeCheckedWire(ask("opmlExport"))

    /** Follows the shows of an OPML file; answers how many it had. */
    suspend fun opmlImport(text: String): Int = decodeCheckedWire(ask("opmlImport") { put("text", text) })
    suspend fun feedsExport(): JsonObject = decodeCheckedWire(ask("feedsExport"))
    suspend fun feedsApply(feeds: JsonObject) = done("feedsApply") { put("feeds", feeds) }
    suspend fun feedsMerge(a: JsonObject, b: JsonObject): JsonObject = decodeCheckedWire(ask("feedsMerge") { put("a", a); put("b", b) })

    /** Ten songs to guess among the ones played most, and some spare ones; empty when there are too few. */
    suspend fun guessGame(): List<GuessRound> = decodeCheckedWire(ask("guessGame"))

    /** The song of the day and how it goes (`games::tundle` in the core, which keeps it). */
    suspend fun tundle(zoneJson: String): Tundle = decodeCheckedWire(ask("tundle") { put("zone", RustifyJson.parseToJsonElement(zoneJson)) })

    /** A try at [day]'s song; null gives it up for a longer clip. */
    suspend fun tundlePlay(day: Long, guess: String?, helped: Boolean): Tundle =
        decodeCheckedWire(ask("tundlePlay") { put("day", day); put("guess", guess); put("helped", helped) })

    /** One of the songs played most, not one of [heard] while there is another; null with too few of them. */
    suspend fun tundleOwn(heard: List<String>): OwnTundle? = decodeCheckedWire(ask("tundleOwn") { put("heard", strings(heard)) })

    /** How a game with [own] goes after [tries]. The core keeps nothing of it. */
    suspend fun tundleOwnPlay(own: OwnTundle, tries: List<String?>, helped: Boolean): Tundle = decodeCheckedWire(ask("tundleOwnPlay") {
        put("song", RustifyJson.encodeToJsonElement(PlayEvent.serializer(), own.song))
        put("tries", JsonArray(tries.map { JsonPrimitive(it) }))
        put("helped", helped); put("options", strings(own.options))
    })

    /** What is called like [text], of the days' songs or [among] others. */
    suspend fun tundleSuggest(text: String, among: List<String>? = null): List<String> =
        decodeCheckedWire(ask("tundleSuggest") { put("text", text); if (among != null) put("among", strings(among)) })
    suspend fun tundleExport(): JsonObject = decodeCheckedWire(ask("tundleExport"))
    suspend fun tundleApply(games: JsonObject) = done("tundleApply") { put("games", games) }
    suspend fun tundleMerge(a: JsonObject, b: JsonObject): JsonObject = decodeCheckedWire(ask("tundleMerge") { put("a", a); put("b", b) })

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
    /** The network this device is in, the same for every device with [key] in it and nothing to anybody else. */
    suspend fun devicesPlace(key: String): String = decodeCheckedWire(ask("devicesPlace") { put("key", key) })
    suspend fun devicesLeave() = done("devicesLeave")

    suspend fun connectJoin(config: JsonObject) = done("connectJoin") { put("config", config) }

    /** What Spotify Connect said within [timeoutMs]. */
    suspend fun connectPoll(timeoutMs: Int): List<JsonObject> =
        (RustifyJson.parseToJsonElement(ask("connectPoll") { put("timeoutMs", timeoutMs) }) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    suspend fun connectPublish(mine: JsonObject) = done("connectPublish") { put("mine", mine) }
    suspend fun connectSend(to: String, body: JsonObject) = done("connectSend") { put("to", to); put("body", body) }
    suspend fun connectLeave() = done("connectLeave")

    suspend fun friendsNewKey(): String =
        (decodeCheckedWire<JsonObject>(ask("friendsNewKey"))["key"] as? JsonPrimitive)?.contentOrNull
            ?: throw IllegalStateException("no key")

    suspend fun friendsLink(config: FriendsConfig): FriendsLink =
        decodeCheckedWire(ask("friendsLink") { put("config", RustifyJson.encodeToJsonElement(FriendsConfig.serializer(), config)) })

    /** Whether the video kept for [track] was plainly another song; it is let go. Not for one the user chose. */
    suspend fun matchCheck(track: FullTrack): Boolean = decodeCheckedWire(ask("matchCheck") {
        put("id", track.id.orEmpty())
        put("name", track.name)
        putJsonArray("artists") { track.artists.forEach { add(it.name) } }
        put("durationMs", track.durationMs)
    })

    /** The video [track] would be given if it were looked for now, as `searchYouTube` writes one. Nothing kept is read or changed. */
    suspend fun matchAgain(track: FullTrack): JsonObject = decodeCheckedWire(ask("matchAgain") {
        put("name", track.name)
        putJsonArray("artists") { track.artists.forEach { add(it.name) } }
        put("durationMs", track.durationMs)
        put("isrc", track.isrc.orEmpty())
    })

    /** [text] as a QR code, a row of ones and zeros a line; empty when it is too long for one. */
    suspend fun codeDraw(text: String): List<String> = decodeCheckedWire(ask("codeDraw") { put("text", text) })

    /** What the QR codes in a grey picture say: [luma] is a byte per pixel, row after row. */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    suspend fun codeRead(width: Int, height: Int, luma: ByteArray): List<String> = decodeCheckedWire(ask("codeRead") {
        put("width", width)
        put("height", height)
        put("luma", kotlin.io.encoding.Base64.encode(luma))
    })

    /** Whose link there is in [text]; null when there is none. */
    suspend fun friendsReadLink(text: String): Contact? = decodeCheckedWire(ask("friendsReadLink") { put("text", text) })

    suspend fun friendsJoin(config: FriendsConfig) =
        done("friendsJoin") { put("config", RustifyJson.encodeToJsonElement(FriendsConfig.serializer(), config)) }

    /** What happened within [timeoutMs]. */
    suspend fun friendsPoll(timeoutMs: Int): List<FriendsNews> = decodeCheckedWire(ask("friendsPoll") { put("timeoutMs", timeoutMs) })
    suspend fun friendsState(): FriendsState = decodeCheckedWire(ask("friendsState"))
    suspend fun friendsChat(id: String): List<ChatMessage> = decodeCheckedWire(ask("friendsChat") { put("id", id) })

    /** [what] is one of `friends::Order`. */
    suspend fun friendsDo(what: String, body: JsonObjectBuilder.() -> Unit) =
        done("friendsDo") { put("order", buildJsonObject { put("what", what); body() }) }

    suspend fun friendsLeave(forget: Boolean = false) = done("friendsLeave") { put("forget", forget) }

    /** Home Assistant, over the house's broker (`core_engine/src/home.rs`): [config] is a `home::Config`. */
    suspend fun homeJoin(config: JsonObject) = done("homeJoin") { put("config", config) }
    suspend fun homeState(state: JsonObject) = done("homeState") { put("state", state) }
    suspend fun homePoll(timeoutMs: Int): JsonObject = decodeCheckedWire(ask("homePoll") { put("timeoutMs", timeoutMs) })
    suspend fun homeLeave(forget: Boolean) = done("homeLeave") { put("forget", forget) }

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
    /** What [trackId] is made of; null until it has been listened to. */
    suspend fun songInsight(trackId: String): SongInsight? = decodeCheckedWire(ask("songInsight") { put("trackId", trackId) })

    /** What Spotify says one of its songs is made of; null when it has not analysed it. Network, the first time. */
    suspend fun songTold(trackId: String): SongInsight? = decodeCheckedWire(ask("getSpotifyTrackAnalysis") { put("id", trackId) })

    /** What the people followed on Spotify listen to, the latest first. Of the account signed in. */
    suspend fun followedListening(): List<FollowedListening> = decodeCheckedWire(ask("getFollowedListening"))

    /** The same, listening to [path] (a file or a URL) when it had not been: seconds of CPU. Where the core has its engine. */
    suspend fun songListen(trackId: String, path: String): SongInsight? =
        decodeCheckedWire(ask("songListen") { put("trackId", trackId); put("path", path) })

    /** How to mix [from] into [to]; null unless both have been listened to. */
    suspend fun songMix(from: String, to: String): SongMix? = decodeCheckedWire(ask("songMix") { put("from", from); put("to", to) })

    /** The order in which those songs follow each other best: from the first one on, or through [shape] with none of [artists] twice in a row. */
    suspend fun songsFlow(trackIds: List<String>, shape: SetShape? = null, artists: List<String> = emptyList()): SongsFlow =
        decodeCheckedWire(ask("songsFlow") {
            put("trackIds", strings(trackIds))
            if (shape != null) {
                put("shape", shape.name.lowercase())
                put("artists", strings(artists))
            }
        })

    /** What has been heard of each of those songs, in their order. */
    suspend fun songsSound(trackIds: List<String>): List<FlowSong> = decodeCheckedWire(ask("songsSound") { put("trackIds", strings(trackIds)) })

    /** Of the songs played most, the ones that would follow [trackId] best. */
    suspend fun songGoesWith(trackId: String, most: Int): List<GoesWell> =
        decodeCheckedWire(ask("songGoesWith") { put("trackId", trackId); put("most", most) })

    // --- What one's songs sound like (`sounds` in the core). ---

    /** Puts [songs] among one's sounds, those that have been listened to; answers how many. */
    suspend fun soundsKeep(songs: List<PlayEvent>): Int = decodeCheckedWire(ask("soundsKeep") { put("songs", events(songs)) })

    /** Says which songs of the device's own are still there, and lets go of the others. */
    suspend fun soundsHere(ids: List<String>): Int = decodeCheckedWire(ask("soundsHere") { put("ids", strings(ids)) })

    /** Which of [ids] have not been listened to. */
    /** How many heavy things are worth doing side by side where the core runs. */
    suspend fun coresToSpare(): Int = decodeCheckedWire(ask("coresToSpare"))

    suspend fun soundsMissing(ids: List<String>): List<String> = decodeCheckedWire(ask("soundsMissing") { put("ids", strings(ids)) })

    /** Songs for what is asked in [text], in any of the app's languages. [others] are songs to choose from besides those played and heard. */
    suspend fun soundsWish(text: String, others: List<PlayEvent>, most: Int, seed: Long): WishGranted =
        decodeCheckedWire(ask("soundsWish") { put("text", text); put("others", events(others)); put("most", most); put("seed", seed) })

    /** Learns what Spotify says of [most] songs of [trackIds], with the words in [language]; how many are left. */
    suspend fun songsDescribe(trackIds: List<String>, language: String, most: Int): Int = decodeCheckedWire(ask("songsDescribe") {
        put("trackIds", strings(trackIds)); put("language", language); put("most", most)
    })

    /** [songs] after what [text] asks to change in them; from none, a list of [most]. */
    suspend fun soundsEdit(text: String, songs: List<PlayEvent>, others: List<PlayEvent>, most: Int, seed: Long): ListEdited = decodeCheckedWire(ask("soundsEdit") {
        put("text", text); put("songs", events(songs)); put("others", events(others)); put("most", most); put("seed", seed)
    })

    /** Which of [songs] are of each kind, the kinds with most songs first. */
    suspend fun soundsKinds(songs: List<PlayEvent>): SoundKinds = decodeCheckedWire(ask("soundsKinds") { put("songs", events(songs)) })

    /** A session of [minutes], starting with the song [first] when there is one. */
    suspend fun soundsSession(minutes: Int, shape: SetShape, first: String?, others: List<PlayEvent>, seed: Long): List<PlayEvent> =
        decodeCheckedWire(ask("soundsSession") {
            put("minutes", minutes)
            put("shape", RustifyJson.encodeToJsonElement(SetShape.serializer(), shape))
            put("first", first.orEmpty())
            put("others", events(others))
            put("seed", seed)
        })

    /** Of the songs listened to, those that meet [steps] a minute, with the speed that makes them. */
    suspend fun songsForSteps(steps: Float, most: Int): List<PacedSong> = decodeCheckedWire(ask("songsForSteps") { put("steps", steps); put("most", most) })

    /** The same recording under more than one id, by how it sounds. */
    suspend fun soundsTwins(): List<List<PlayEvent>> = decodeCheckedWire(ask("soundsTwins"))

    suspend fun soundsMap(): SoundsMap = decodeCheckedWire(ask("soundsMap"))

    // --- Songs without their voice (`voice` in the core), kept in a folder. The web's server uses its own. ---

    /** [parts]: with every part on its own; otherwise the voice alone will do. */
    suspend fun voiceState(dir: String, trackId: String, parts: Boolean = false): VoiceState =
        decodeCheckedWire(ask("voiceState") { put("dir", dir); put("trackId", trackId); put("parts", parts) })

    /** Brings the network that does it, 13 MB, when it is not there. */
    suspend fun voiceModel(dir: String) = done("voiceModel") { put("dir", dir) }

    /** Starts on the song at [uri], where the core has its engine; [voiceState] says how it goes. */
    suspend fun voiceStart(dir: String, trackId: String, uri: String, parts: Boolean) =
        done("voiceStart") { put("dir", dir); put("trackId", trackId); put("uri", uri); put("parts", parts) }

    /** Drops the copy without its voice: another recording is played under that id now. */
    suspend fun voiceForget(dir: String, trackId: String) = done("voiceForget") { put("dir", dir); put("trackId", trackId) }

    /** What one's own server ([server], with the [session] it gave) hears in the song at [uri], kept here as [songListen] does. */
    suspend fun farListen(server: String, session: String, trackId: String, uri: String): SongInsight? =
        decodeCheckedWire(ask("farListen") { put("server", server); put("session", session); put("trackId", trackId); put("uri", uri) })

    /** [voiceStart], done by one's own server; [uri] has been read when this returns. */
    suspend fun farVoice(server: String, session: String, dir: String, trackId: String, uri: String, parts: Boolean) = done("farVoice") {
        put("server", server); put("session", session); put("dir", dir); put("trackId", trackId); put("uri", uri); put("parts", parts)
    }

    suspend fun voiceStop(trackId: String) = done("voiceStop") { put("trackId", trackId) }

    /** Lets go of the songs sung longest ago until they take [most] bytes; answers what they take. */
    /** What the songs kept once played may take from now on; those over it go, and answers what is left. */
    suspend fun streamCacheMost(cacheRoot: String, most: Long): Long = decodeCheckedWire(ask("streamCacheMost") { put("cacheRoot", cacheRoot); put("most", most) })
    suspend fun voiceTrim(dir: String, most: Long): Long = decodeCheckedWire(ask("voiceTrim") { put("dir", dir); put("most", most) })

    /** One of the four parts of a song already apart, as a file of its own: whoever asks deletes it once kept. */
    suspend fun voicePart(dir: String, trackId: String, part: Int): String =
        decodeCheckedWire(ask("voicePart") { put("dir", dir); put("trackId", trackId); put("part", part) })

    /** The voice of one song over the music of another, both apart already: asked again until it has a path. */
    suspend fun mashup(dir: String, voice: String, base: String): Mashup =
        decodeCheckedWire(ask("mashup") { put("dir", dir); put("voice", voice); put("base", base) })

    // --- The songs of a long recording (`session` in the core). ---

    /** Goes through the recording at [uri], where the core has its engine: [sessionState] says how it goes. */
    suspend fun sessionStart(ask: SessionAsk, uri: String) =
        done("sessionStart") { put("ask", RustifyJson.encodeToJsonElement(SessionAsk.serializer(), ask)); put("uri", uri) }

    suspend fun sessionState(trackId: String): SessionProgress = decodeCheckedWire(ask("sessionState") { put("trackId", trackId) })
    suspend fun sessionStop() = done("sessionStop") {}
    suspend fun chapters(trackId: String): List<Chapter> = decodeCheckedWire(ask("chapters") { put("trackId", trackId) })
    /** Those kept, or else its author's: in the file at [path] (an address too), or told by the podcast's feed. */
    suspend fun chaptersFind(trackId: String, path: String): List<Chapter> =
        decodeCheckedWire(ask("chaptersFind") { put("trackId", trackId); put("path", path) })

    suspend fun chaptersKeep(trackId: String, chapters: List<Chapter>) =
        done("chaptersKeep") { put("trackId", trackId); put("chapters", RustifyJson.encodeToJsonElement(ListSerializer(Chapter.serializer()), chapters)) }

    suspend fun cueRead(text: String): List<Chapter> = decodeCheckedWire(ask("cueRead") { put("text", text) })
    suspend fun cueWrite(file: String, title: String, chapters: List<Chapter>): String = decodeCheckedWire(
        ask("cueWrite") { put("file", file); put("title", title); put("chapters", RustifyJson.encodeToJsonElement(ListSerializer(Chapter.serializer()), chapters)) },
    )

    /** Those songs, each with where its file is, as [format] is written. */
    suspend fun djExport(format: String, name: String, songs: List<Pair<FullTrack, String>>): String = decodeCheckedWire(
        ask("djExport") {
            put("format", format)
            put("name", name)
            put("songs", buildJsonArray {
                songs.forEach { (track, path) ->
                    addJsonObject {
                        put("trackId", track.id.orEmpty())
                        put("title", track.name)
                        put("artist", track.artists.joinToString(", ") { it.name })
                        put("album", track.album?.name.orEmpty())
                        put("durationMs", track.durationMs)
                        put("path", path)
                    }
                }
            })
        },
    )

    // --- The tools. ---

    /** [sound] on an output of its own, under the music, where the core has an engine; null stops it. */
    suspend fun noisePlay(sound: NoiseSound?, level: Float) = done("noisePlay") {
        put("sound", if (sound == null) JsonNull else RustifyJson.encodeToJsonElement(NoiseSound.serializer(), sound))
        put("level", level)
    }

    /** A file of [sound] to go round and round, made the first time. */
    suspend fun noiseFile(dir: String, sound: NoiseSound): String =
        decodeCheckedWire(ask("noiseFile") { put("dir", dir); put("sound", RustifyJson.encodeToJsonElement(NoiseSound.serializer(), sound)) })

    /** Three soft pulses of [hz] in one ear, 0 the left, [db] under all there is. */
    suspend fun toneFile(dir: String, hz: Int, db: Float, ear: Int): String =
        decodeCheckedWire(ask("toneFile") { put("dir", dir); put("hz", hz); put("db", db); put("ear", ear) })

    /** An equaliser somebody wrote elsewhere (Equalizer APO, Peace, REW, Wavelet) as a `ParametricEQ.txt`; throws for what is none. */
    suspend fun eqRead(text: String): String = decodeCheckedWire(ask("eqRead") { put("text", text) })

    suspend fun plugins(): List<Plugin> = decodeCheckedWire(ask("plugins"))

    /** What the plugin at [url], or in [file], says of itself. Nothing of it runs. */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    suspend fun pluginLook(url: String? = null, file: ByteArray? = null): Plugin =
        decodeCheckedWire(ask("pluginLook") { put("url", url); put("file", file?.let { kotlin.io.encoding.Base64.encode(it) }) })

    /** Installs the one looked at last, if it is the one with [sha256]. */
    suspend fun pluginInstall(sha256: String): Plugin = decodeCheckedWire(ask("pluginInstall") { put("sha256", sha256) })
    suspend fun pluginEnable(id: String, enabled: Boolean) = done("pluginEnable") { put("id", id); put("enabled", enabled) }
    suspend fun pluginUninstall(id: String) = done("pluginUninstall") { put("id", id) }

    /** What the plugin [id] says about [song] (`songQuery`); null when it knows nothing. */
    internal suspend inline fun <reified T> pluginAsk(id: String, kind: String, song: JsonObject): T? =
        decodeCheckedWire<T?>(ask("pluginAsk") { put("id", id); put("kind", kind); put("song", song) })

    /** One picture of a visualiser, as a .bmp. */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    suspend fun pluginDraw(id: String, width: Int, height: Int, moment: JsonObject): ByteArray =
        kotlin.io.encoding.Base64.decode(decodeCheckedWire<String>(ask("pluginDraw") { put("id", id); put("width", width); put("height", height); put("moment", moment) }))

    suspend fun pluginRest(id: String) = done("pluginRest") { put("id", id) }

    /** What an impulse response is, from the bytes of its `.wav`; throws for what is none. */
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    suspend fun impulseRead(wav: ByteArray): Impulse =
        decodeCheckedWire(ask("impulseRead") { put("wav", kotlin.io.encoding.Base64.encode(wav)) })

    suspend fun abxMake(dir: String, uri: String, atMs: Long, take: Taken): AbxPair = decodeCheckedWire(
        ask("abxMake") { put("dir", dir); put("uri", uri); put("atMs", atMs); put("take", RustifyJson.encodeToJsonElement(Taken.serializer(), take)) },
    )

    /** [notes] one every [stepMs], in hundredths of a MIDI number, 0 for none: those of [songs] whose melody is most like it. */
    suspend fun humFind(notes: List<Int>, stepMs: Int, songs: List<String>, most: Int): List<Hummed> = decodeCheckedWire(
        ask("humFind") { put("notes", buildJsonArray { notes.forEach { add(JsonPrimitive(it)) } }); put("stepMs", stepMs); put("songs", strings(songs)); put("most", most) },
    )

    suspend fun scrobblesBring(from: PastFrom, user: String, key: String) =
        done("scrobblesBring") { put("from", RustifyJson.encodeToJsonElement(PastFrom.serializer(), from)); put("user", user); put("key", key) }

    suspend fun scrobblesState(): PastProgress = decodeCheckedWire(ask("scrobblesState"))
    suspend fun scrobblesStop() = done("scrobblesStop") {}

    suspend fun collectionRead(csv: String): List<ShelfRecord> = decodeCheckedWire(ask("collectionRead") { put("text", csv) })

    /** How many songs each side of a record has; empty for what is not turned over. */
    suspend fun recordSides(releaseId: Long): List<Int> = decodeCheckedWire(ask("recordSides") { put("releaseId", releaseId) })
    suspend fun usualSetlist(artist: String, key: String): UsualSetlist = decodeCheckedWire(ask("usualSetlist") { put("artist", artist); put("key", key) })

    /** The songs of a WebDAV folder; without tags those whose stamp is the one in [known], by path. */
    suspend fun davScan(door: DavMusic.Door, excluded: List<String>, known: Map<String, String>): List<DavMusic.Song> =
        decodeCheckedWire(ask("davScan") {
            put("door", RustifyJson.encodeToJsonElement(DavMusic.Door.serializer(), door))
            put("excluded", strings(excluded))
            put("known", JsonObject(known.mapValues { JsonPrimitive(it.value) }))
        })

    /** Fails when that folder cannot be read. */
    suspend fun davLook(door: DavMusic.Door) =
        done("davLook") { put("door", RustifyJson.encodeToJsonElement(DavMusic.Door.serializer(), door)) }

    suspend fun davCover(door: DavMusic.Door, path: String): LocalCover? = decodeCheckedWire(ask("davCover") {
        put("door", RustifyJson.encodeToJsonElement(DavMusic.Door.serializer(), door))
        put("path", path)
    })

    /** This device's own address for the song at [path]; null while its server is not running. */
    suspend fun davOpen(door: DavMusic.Door, path: String): String? = decodeCheckedWire(ask("davOpen") {
        put("door", RustifyJson.encodeToJsonElement(DavMusic.Door.serializer(), door))
        put("path", path)
    })

    /** Hands the system what the core's allocator keeps free: when nobody looks at the app. */
    suspend fun giveMemoryBack() = done("giveMemoryBack")

    /** How loud the voice is all through the song; null until it has been taken out once. */
    suspend fun voiceLevels(trackId: String): Singing? = decodeCheckedWire(ask("voiceLevels") { put("trackId", trackId) })

    suspend fun lyricsKeep(words: LyricsWords, lyrics: LyricsResult) = done("lyricsKeep") {
        put("words", RustifyJson.encodeToJsonElement(LyricsWords.serializer(), words))
        put("lyrics", RustifyJson.encodeToJsonElement(LyricsResult.serializer(), lyrics))
    }

    suspend fun lyricsKept(trackId: String): LyricsResult? = decodeCheckedWire(ask("lyricsKept") { put("trackId", trackId) })
    suspend fun lyricsFind(query: String, most: Int): List<SaidLine> =
        decodeCheckedWire(ask("lyricsFind") { put("query", query); put("most", most) })

    /** The line of [text] that says [query], or null when it is not in it. */
    suspend fun lyricsLine(text: String, query: String): String? = decodeCheckedWire(ask("lyricsLine") { put("text", text); put("query", query) })

    /** The proof of work LRCLIB asks of whoever publishes: seconds of CPU. */
    suspend fun lyricsWork(prefix: String, target: String): String? = decodeCheckedWire(ask("lyricsWork") { put("prefix", prefix); put("target", target) })

    /** What one has been playing, as a text to give a friend. */
    suspend fun tasteWrite(name: String): TasteText = decodeCheckedWire(ask("tasteWrite") { put("name", name) })

    /** Mixed with the taste in [text]; null when there is none in it. */
    suspend fun tasteBlend(text: String): TasteBlend? = decodeCheckedWire(ask("tasteBlend") { put("text", text) })

    suspend fun ytmAddToPlaylist(id: String, videoIds: List<String>) =
        done("ytmAddToPlaylist") { put("id", id); put("videoIds", strings(videoIds)) }

    /** Brings today's and yesterday's plays of the account into the history; see `sync_history` in the core. */
    suspend fun ytmSyncHistory(zoneJson: String): PlayImportReport =
        decodeCheckedWire(ask("ytmSyncHistory") { put("zone", RustifyJson.parseToJsonElement(zoneJson)) })
}
