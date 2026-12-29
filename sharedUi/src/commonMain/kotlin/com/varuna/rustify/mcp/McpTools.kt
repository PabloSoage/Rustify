// sharedUi/src/commonMain/kotlin/com/varuna/rustify/mcp/McpTools.kt
package com.varuna.rustify.mcp

import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimplePlaylist
import com.varuna.rustify.bridge.PlaylistRef
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.TrackFavorites
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.bridge.YtMusicRepository
import com.varuna.rustify.bridge.YtmAccountSession
import com.varuna.rustify.bridge.YtmLocalPlaylist
import com.varuna.rustify.bridge.YtmPlaylist
import com.varuna.rustify.bridge.ytmTrackOf
import com.varuna.rustify.bridge.toFullTrack
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.Karaoke
import com.varuna.rustify.player.LibraryEar
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.AppFile
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * What the agent's tools act on, from the running app: the same player the screens use, the same
 * repository, and the platform's own way of opening a link. Nothing here is a second way of doing
 * something the app already does — a tool is a button an agent can press.
 */
interface McpHost {
    val player: PlayerController

    /** The repository once the core is up (null before, or when this platform has none yet). */
    fun repository(): SpotifyRepository?

    /** Where the app keeps its library: YouTube Music's favourites and playlists live there. */
    val filesDir: AppFile

    /** Opens [url] as a link handed to the app would be; false when it is not one Rustify opens. */
    fun openLink(url: String): Boolean

    /** 0..1, or null where the platform does not set the volume itself (the phone's is the system's). */
    val volume: Float?
    fun setVolume(level: Float): Boolean

    /** Saves [tracks] in the download folder; false where there is none (none picked, or no such thing here). */
    fun download(tracks: List<FullTrack>): Boolean = false
}

/**
 * The tools (docs `serie-4.x/34`). Tracks found by [search][McpTools] or seen in the queue are
 * remembered by id for the session, so `play_tracks` and `enqueue_tracks` take ids rather than the
 * whole track an agent would otherwise have to send back.
 */
class McpTools(private val host: McpHost) {
    private val known = LinkedHashMap<String, FullTrack>()
    private val knownLock = Mutex()

    /** Albums and playlists already listed that are YouTube Music's: a remote one's id does not say so. */
    private val ytmCollections = LinkedHashSet<String>()
    private val ytm by lazy { YtMusicRepository(host.filesDir) }

    val all: List<McpTool> = listOf(
        McpTool(
            name = "get_playback",
            description = "What Rustify is playing now: the track, whether it plays, position and length in milliseconds, " +
                "shuffle and repeat, the queue's length and where in it, the volume and the sleep timer.",
            inputSchema = schema(),
            readOnly = true,
        ) { playback() },
        McpTool(
            name = "control",
            description = "Presses a transport button: play, pause, toggle, next, previous, or cycle_mode " +
                "(off → shuffle → repeat, as the player's mode button).",
            inputSchema = schema(required = listOf("action")) {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("play", "pause", "toggle", "next", "previous", "cycle_mode").forEach { add(JsonPrimitive(it)) } }
                }
            },
        ) { args ->
            val p = host.player
            val before = p.state.value
            val action = args.string("action")
            when (action) {
                "play" -> p.play()
                "pause" -> p.pause()
                "toggle" -> p.togglePlayPause()
                "next" -> p.skipToNext()
                "previous" -> p.skipToPrevious()
                "cycle_mode" -> p.cyclePlaybackMode()
                else -> throw McpToolError("Unknown action: $action")
            }
            // The player acts a moment later: answered at once, "next" named the song just left.
            settled {
                when (action) {
                    "play" -> it.isPlaying
                    "pause" -> !it.isPlaying
                    "toggle" -> it.isPlaying != before.isPlaying
                    "cycle_mode" -> it.isShuffle != before.isShuffle || it.isRepeat != before.isRepeat
                    else -> it.currentTrack?.id != before.currentTrack?.id || it.positionMs < before.positionMs
                }
            }
            playback()
        },
        McpTool(
            name = "seek",
            description = "Moves the current track to a position, in milliseconds from its start.",
            inputSchema = schema(required = listOf("position_ms")) {
                putJsonObject("position_ms") { put("type", "integer"); put("minimum", 0) }
            },
        ) { args ->
            val st = host.player.state.value
            st.currentTrack ?: throw McpToolError("Nothing is playing")
            val position = args.long("position_ms") ?: throw McpToolError("position_ms is required")
            val end = st.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
            val to = position.coerceIn(0, end)
            host.player.seekTo(to)
            settled { it.positionMs in to..to + SEEK_NEAR_MS }
            playback()
        },
        McpTool(
            name = "set_volume",
            description = "Sets Rustify's own volume, from 0.0 (silent) to 1.0 (full).",
            inputSchema = schema(required = listOf("level")) {
                putJsonObject("level") { put("type", "number"); put("minimum", 0); put("maximum", 1) }
            },
        ) { args ->
            val level = args.double("level") ?: throw McpToolError("level is required")
            if (!host.setVolume(level.toFloat().coerceIn(0f, 1f))) {
                throw McpToolError("This platform's volume is the system's; Rustify does not set it")
            }
            playback()
        },
        McpTool(
            name = "get_queue",
            description = "The play queue, in playing order, a page at a time. Each row has its index (for " +
                "play_queue_index, remove_from_queue and move_queue_item) and the track's id.",
            inputSchema = schema {
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("default", 0) }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 200); put("default", 50) }
            },
            readOnly = true,
        ) { args ->
            val st = host.player.state.value
            val offset = (args.int("offset") ?: 0).coerceAtLeast(0)
            val limit = (args.int("limit") ?: 50).coerceIn(1, 200)
            remember(st.queue)
            buildJsonObject {
                put("total", st.queue.size)
                put("current_index", host.player.currentQueuePosition(st))
                putJsonArray("tracks") {
                    st.queue.drop(offset).take(limit).forEachIndexed { i, t ->
                        add(trackJson(t) { put("index", offset + i) })
                    }
                }
            }
        },
        McpTool(
            name = "play_queue_index",
            description = "Plays the queue's row at an index from get_queue.",
            inputSchema = schema(required = listOf("index")) { putJsonObject("index") { put("type", "integer"); put("minimum", 0) } },
        ) { args ->
            val st = host.player.state.value
            val index = queueIndex(args, "index", st.queue.size)
            val track = st.queue[index]
            host.player.playSpecificTrackInQueue(track.id.orEmpty(), queueIndex = index)
            playback()
        },
        McpTool(
            name = "remove_from_queue",
            description = "Removes the queue's row at an index from get_queue.",
            inputSchema = schema(required = listOf("index")) { putJsonObject("index") { put("type", "integer"); put("minimum", 0) } },
        ) { args ->
            val size = host.player.state.value.queue.size
            val index = queueIndex(args, "index", size)
            host.player.removeFromQueue(index)
            val after = settled { it.queue.size < size }
            buildJsonObject { put("removed", index); put("queue_length", after.queue.size) }
        },
        McpTool(
            name = "move_queue_item",
            description = "Moves a queue row from one index to another (indices from get_queue).",
            inputSchema = schema(required = listOf("from", "to")) {
                putJsonObject("from") { put("type", "integer"); put("minimum", 0) }
                putJsonObject("to") { put("type", "integer"); put("minimum", 0) }
            },
        ) { args ->
            val size = host.player.state.value.queue.size
            val from = queueIndex(args, "from", size)
            val to = queueIndex(args, "to", size)
            host.player.moveQueueItem(from, to)
            buildJsonObject { put("moved", true); put("from", from); put("to", to) }
        },
        McpTool(
            name = "search",
            description = "Searches the catalogue. kind is tracks (default), albums, artists or playlists. source is " +
                "spotify or youtube_music; without it, Spotify when an account is connected and YouTube Music when not. " +
                "Answers ids: track ids go to play_tracks / enqueue_tracks, album and playlist ids to play_collection, " +
                "and every row has a link open_link can show.",
            inputSchema = schema(required = listOf("query")) {
                putJsonObject("query") { put("type", "string"); put("minLength", 1) }
                putJsonObject("kind") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("tracks", "albums", "artists", "playlists").forEach { add(JsonPrimitive(it)) } }
                    put("default", "tracks")
                }
                source()
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 25); put("default", 10) }
            },
            readOnly = true,
        ) { args -> search(args) },
        McpTool(
            name = "play_tracks",
            description = "Replaces the queue with these tracks (ids from search, get_queue or list results) and plays, " +
                "from start_index.",
            inputSchema = schema(required = listOf("track_ids")) {
                putJsonObject("track_ids") { put("type", "array"); put("minItems", 1); putJsonObject("items") { put("type", "string") } }
                putJsonObject("start_index") { put("type", "integer"); put("minimum", 0); put("default", 0) }
                putJsonObject("shuffle") { put("type", "boolean"); put("default", false) }
            },
        ) { args ->
            val tracks = lookUp(args.strings("track_ids"))
            if (args.bool("shuffle") == true) {
                host.player.shufflePlay(tracks)
            } else {
                host.player.loadPlaylist(tracks, (args.int("start_index") ?: 0).coerceIn(0, tracks.lastIndex))
            }
            val ids = tracks.map { it.id }
            settled { st -> st.queue.size == tracks.size && st.currentTrack?.id in ids }
            playback()
        },
        McpTool(
            name = "enqueue_tracks",
            description = "Adds tracks (ids from search, get_queue or list results) to the end of the queue, without " +
                "interrupting what plays.",
            inputSchema = schema(required = listOf("track_ids")) {
                putJsonObject("track_ids") { put("type", "array"); put("minItems", 1); putJsonObject("items") { put("type", "string") } }
            },
        ) { args ->
            val tracks = lookUp(args.strings("track_ids"))
            val size = host.player.state.value.queue.size
            host.player.enqueueAll(tracks)
            val after = settled { it.queue.size >= size + tracks.size }
            buildJsonObject { put("added", tracks.size); put("queue_length", after.queue.size) }
        },
        McpTool(
            name = "download_tracks",
            description = "Saves these tracks (ids from search, get_queue or list results) in the person's download folder.",
            inputSchema = schema(required = listOf("track_ids")) {
                putJsonObject("track_ids") { put("type", "array"); put("minItems", 1); putJsonObject("items") { put("type", "string") } }
            },
        ) { args ->
            val tracks = lookUp(args.strings("track_ids"))
            if (!host.download(tracks)) throw McpToolError("No download folder is set: pick one in Settings, Downloads")
            buildJsonObject { put("downloading", tracks.size) }
        },
        McpTool(
            name = "play_collection",
            description = "Plays a whole album or playlist by id (from search or list_playlists), optionally shuffled. " +
                "source is only needed for a YouTube Music id no tool has listed.",
            inputSchema = schema(required = listOf("kind", "id")) {
                putJsonObject("kind") {
                    put("type", "string")
                    putJsonArray("enum") { add(JsonPrimitive("album")); add(JsonPrimitive("playlist")) }
                }
                putJsonObject("id") { put("type", "string") }
                putJsonObject("shuffle") { put("type", "boolean"); put("default", false) }
                source()
            },
        ) { args ->
            val id = args.string("id") ?: throw McpToolError("id is required")
            val tracks = collection(args.string("kind"), id, args.string("source")).filter { it.name.isNotBlank() }
            if (tracks.isEmpty()) throw McpToolError("That ${args.string("kind")} has no playable tracks")
            remember(tracks)
            if (args.bool("shuffle") == true) host.player.shufflePlay(tracks) else host.player.loadPlaylist(tracks, 0)
            buildJsonObject { put("queued", tracks.size); put("playback", playback()) }
        },
        McpTool(
            name = "list_playlists",
            description = "The user's saved and own playlists, a page at a time, with ids for play_collection and " +
                "add_to_playlist. source is spotify or youtube_music; without it, whichever the user has connected.",
            inputSchema = schema {
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("default", 0) }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 50); put("default", 20) }
                source()
            },
            readOnly = true,
        ) { args ->
            if (fromYtm(args)) {
                val all = ytm.playlists.map(::ytmPlaylistJson) + YtmAccountSession.library.playlists.map(::ytmAccountPlaylistJson)
                return@McpTool page(args, all, "playlists") { add(it) }
            }
            val page = repo().getSavedPlaylists((args.int("limit") ?: 20).coerceIn(1, 50), (args.int("offset") ?: 0).coerceAtLeast(0))
            buildJsonObject {
                put("total", page.total)
                page.nextOffset?.let { put("next_offset", it) }
                putJsonArray("playlists") { page.items.forEach { add(playlistJson(it)) } }
            }
        },
        McpTool(
            name = "list_liked_tracks",
            description = "The user's liked songs, newest first, a page at a time, with ids for play_tracks. source is " +
                "spotify or youtube_music; without it, whichever the user has connected.",
            inputSchema = schema {
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("default", 0) }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 50); put("default", 20) }
                source()
            },
            readOnly = true,
        ) { args ->
            if (fromYtm(args)) {
                val liked = ytm.allFavorites.asReversed().map { it.toFullTrack() }
                remember(liked)
                return@McpTool page(args, liked, "tracks") { add(trackJson(it)) }
            }
            val page = repo().getSavedTracks((args.int("limit") ?: 20).coerceIn(1, 50), (args.int("offset") ?: 0).coerceAtLeast(0))
            remember(page.items)
            buildJsonObject {
                put("total", page.total)
                page.nextOffset?.let { put("next_offset", it) }
                putJsonArray("tracks") { page.items.forEach { add(trackJson(it)) } }
            }
        },
        McpTool(
            name = "set_liked",
            description = "Likes tracks, or takes the like away (liked false): the heart button. Without track_ids, the " +
                "track playing. Each goes to its own library: Spotify's, YouTube Music's or the local one.",
            inputSchema = schema(required = listOf("liked")) {
                putJsonObject("liked") { put("type", "boolean") }
                putJsonObject("track_ids") { put("type", "array"); put("maxItems", LIKES_MAX); putJsonObject("items") { put("type", "string") } }
            },
        ) { args ->
            val liked = args.bool("liked") ?: throw McpToolError("liked is required")
            val ids = args.strings("track_ids")
            if (ids.size > LIKES_MAX) throw McpToolError("At most $LIKES_MAX tracks at a time")
            val tracks = if (ids.isNotEmpty()) lookUp(ids)
            else listOf(host.player.state.value.currentTrack ?: throw McpToolError("Nothing is playing"))
            // Read back from the library rather than assumed: a write Spotify refused is reported as such.
            val refused = tracks.filter { t ->
                TrackFavorites.isSaved(host.filesDir, t) != liked && TrackFavorites.toggle(host.filesDir, t) != liked
            }
            if (refused.size == tracks.size) throw McpToolError("The library did not take it (is the account connected?)")
            buildJsonObject {
                put("liked", liked)
                put("changed", tracks.size - refused.size)
                if (refused.isNotEmpty()) putJsonArray("refused") { refused.forEach { add(JsonPrimitive(it.id.orEmpty())) } }
            }
        },
        McpTool(
            name = "add_to_playlist",
            description = "Adds tracks to a playlist: one from list_playlists (playlist_id), or a new one named new_playlist. " +
                "Spotify tracks go to Spotify playlists and YouTube Music tracks to YouTube Music ones.",
            inputSchema = schema(required = listOf("track_ids")) {
                putJsonObject("track_ids") { put("type", "array"); put("minItems", 1); putJsonObject("items") { put("type", "string") } }
                putJsonObject("playlist_id") { put("type", "string") }
                putJsonObject("new_playlist") { put("type", "string") }
            },
        ) { args -> addToPlaylist(args) },
        McpTool(
            name = "open_link",
            description = "Opens a link in Rustify as if it had been clicked: a Spotify, YouTube or YouTube Music track, " +
                "album, artist or playlist URL, or a rustify:// link. The window shows it (and a track link plays).",
            inputSchema = schema(required = listOf("url")) { putJsonObject("url") { put("type", "string"); put("minLength", 1) } },
        ) { args ->
            val url = args.string("url") ?: throw McpToolError("url is required")
            if (!host.openLink(url)) throw McpToolError("Not a link Rustify opens: $url")
            buildJsonObject { put("opened", true) }
        },
        McpTool(
            name = "get_lyrics",
            description = "The lyrics of the track playing, when they have been found: synced lines with their time in " +
                "milliseconds, or plain text, and the line being sung now.",
            inputSchema = schema(),
            readOnly = true,
        ) { lyrics() },
        McpTool(
            name = "find_by_sound",
            description = "Chooses among the user's own songs by how they sound, from a wish in plain words in any of the " +
                "app's languages: a mood, a genre, an instrument, an activity, a decade, an artist (\"something calm to " +
                "drive at night\"). With a length and a course (\"45 minutes, from calm to lively\") it is a session, in " +
                "the order to play it. Only songs already listened to on this device. Play them with play_tracks.",
            inputSchema = schema(required = listOf("wish")) {
                putJsonObject("wish") { put("type", "string") }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 100); put("default", 25) }
            },
            readOnly = true,
        ) { args ->
            val wish = args.string("wish")?.takeIf { it.isNotBlank() } ?: throw McpToolError("wish is required")
            val granted = CoreRequests.soundsWish(
                wish, LibraryEar.likedSongs(), (args.int("limit") ?: 25).coerceIn(1, 100), Random.nextInt(Int.MAX_VALUE).toLong(),
            )
            val tracks = granted.songs.map { it.toFullTrack() }
            remember(tracks)
            buildJsonObject {
                putJsonArray("understood") { granted.wish.understood.forEach { add(JsonPrimitive(it)) } }
                granted.wish.unknown?.let { put("artist_not_found", it) }
                putJsonArray("tracks") { tracks.forEach { add(trackJson(it)) } }
            }
        },
        McpTool(
            name = "karaoke",
            description = "Takes the voice out of what plays, on the device, to sing along (on), or puts it back (off). It " +
                "answers how it goes: the song keeps playing as it is until its voiceless copy is ready.",
            inputSchema = schema {
                putJsonObject("on") { put("type", "boolean"); put("description", "Left out, it only answers how it goes.") }
            },
        ) { args ->
            args.bool("on")?.let { Karaoke.turn(it) }
            buildJsonObject {
                put("on", Karaoke.on.value)
                when (val now = Karaoke.state.value) {
                    Karaoke.State.Off -> put("state", "off")
                    Karaoke.State.FetchingModel -> put("state", "fetching the model")
                    is Karaoke.State.Working -> { put("state", "working"); put("done", now.part.toDouble()) }
                    Karaoke.State.Ready -> put("state", "ready")
                    Karaoke.State.NotThis -> put("state", "not a song")
                    Karaoke.State.Impossible -> put("state", "this device cannot")
                    is Karaoke.State.Failed -> { put("state", "failed"); put("error", now.why) }
                }
            }
        },
        McpTool(
            name = "set_sleep_timer",
            description = "Stops playback after some minutes (1–600), at the end of the current track (end_of_track), " +
                "or cancels the timer (minutes 0).",
            inputSchema = schema {
                putJsonObject("minutes") { put("type", "integer"); put("minimum", 0); put("maximum", 600) }
                putJsonObject("end_of_track") { put("type", "boolean"); put("default", false) }
            },
        ) { args ->
            when {
                args.bool("end_of_track") == true -> host.player.setSleepTimer(PlayerController.SLEEP_MINUTES_TRACK_END)
                else -> {
                    val minutes = args.int("minutes") ?: throw McpToolError("minutes or end_of_track is required")
                    // A ten-hour timer nobody asked for is worse than a refusal the agent can read.
                    if (minutes !in 0..600) throw McpToolError("minutes is 0 (cancel) to 600, not $minutes")
                    host.player.setSleepTimer(minutes)
                }
            }
            playback()
        },
    )

    // --- answers ---------------------------------------------------------------------------------

    /**
     * The player's state once [done] holds, or as it is after [SETTLE_MS]: a command is applied on
     * the player's own turn, so reading the state straight after it answers what was there before.
     */
    private suspend fun settled(done: (AudioPlayerState) -> Boolean): AudioPlayerState =
        withTimeoutOrNull(SETTLE_MS) { host.player.state.first(done) } ?: host.player.state.value

    private suspend fun playback(): JsonObject {
        val p = host.player
        val st = p.state.value
        st.currentTrack?.let { remember(listOf(it)) }
        return buildJsonObject {
            put("track", st.currentTrack?.let { trackJson(it) } ?: kotlinx.serialization.json.JsonNull)
            put("playing", st.isPlaying)
            put("buffering", st.isBuffering)
            if (st.isError) put("error", st.errorMessage.ifBlank { "playback failed" })
            put("position_ms", st.positionMs)
            put("duration_ms", st.durationMs)
            put("shuffle", st.isShuffle)
            put("repeat", st.isRepeat)
            put("queue_length", st.queue.size)
            put("queue_index", p.currentQueuePosition(st))
            host.volume?.let { put("volume", it.toDouble()) }
            p.sleepTimer.value?.let { put("sleep_timer_ends_at_epoch_ms", it) }
            p.sleepTracks.value.takeIf { it > 0 }?.let { put("sleep_after_tracks", it) }
        }
    }

    private fun lyrics(): JsonObject {
        val p = host.player
        val st = p.state.value
        val track = st.currentTrack ?: throw McpToolError("Nothing is playing")
        val found = p.preloadedLyrics.value?.takeIf { p.preloadedLyricsTrackId == null || p.preloadedLyricsTrackId == track.id }
            ?: throw McpToolError("No lyrics found (yet) for ${track.name}")
        return buildJsonObject {
            put("track", trackJson(track))
            found.providerId?.let { put("provider", it) }
            if (found.synced.isNotEmpty()) {
                val now = found.synced.indexOfLast { it.timeMs <= st.positionMs }
                if (now >= 0) put("current_line", now)
                putJsonArray("synced") {
                    found.synced.forEach { line -> add(buildJsonObject { put("time_ms", line.timeMs); put("text", line.text) }) }
                }
            }
            found.plain?.takeIf { it.isNotBlank() }?.let { put("plain", it) }
        }
    }

    private suspend fun addToPlaylist(args: JsonObject): JsonObject {
        val tracks = lookUp(args.strings("track_ids"))
        val id = args.string("playlist_id")?.takeIf { it.isNotBlank() }
        val name = args.string("new_playlist")?.trim()?.takeIf { it.isNotEmpty() }
        if ((id == null) == (name == null)) throw McpToolError("Give playlist_id or new_playlist, one of them")
        val kinds = tracks.map { TrackRef.parse(it.id) }
        // Decided before anything is written: a playlist holds one service's tracks.
        val isYtm = when {
            kinds.all { it is TrackRef.Ytm } -> true
            kinds.all { it is TrackRef.Spotify } -> false
            else -> throw McpToolError("The tracks must all be Spotify's or all YouTube Music's, and not local files")
        }
        if (isYtm) {
            if (id != null && YtmAccountSession.playlist(id) != null) {
                YtmAccountSession.addToPlaylist(id, tracks.mapNotNull { TrackRef.youtubeVideoIdOf(it.id) })
                return buildJsonObject { put("playlist_id", id); put("added", tracks.size) }
            }
            if (id != null && ytm.playlists.none { it.localId == id }) {
                throw McpToolError("Not a YouTube Music playlist of the user's: $id")
            }
            val target = id ?: ytm.createPlaylist(name!!).localId
            val added = tracks.count { t -> ytmTrackOf(t)?.let { ytm.addToPlaylist(target, it) } == true }
            return buildJsonObject { put("playlist_id", target); put("added", added); put("already_there", tracks.size - added) }
        }
        val repo = repo()
        if (!repo.hasSavedSession()) throw McpToolError("No Spotify account is connected")
        if (id != null && PlaylistRef.parse(id) !is PlaylistRef.Spotify) throw McpToolError("Not a Spotify playlist: $id")
        val target = id ?: repo.createPlaylist(repo.getMe().id, name!!).id
        val added = repo.addAllTracksToPlaylist(target, tracks.mapNotNull { it.id })
        return buildJsonObject { put("playlist_id", target); put("added", added) }
    }

    /** Every track of an album or playlist, from whichever service it is. */
    private suspend fun collection(kind: String?, id: String, source: String?): List<FullTrack> {
        if (kind != "album" && kind != "playlist") throw McpToolError("kind is album or playlist")
        if (PlaylistRef.isYtmLocal(id)) {
            return ytm.playlists.firstOrNull { it.localId == id }?.items?.map { it.toFullTrack() }
                ?: throw McpToolError("No such playlist: $id")
        }
        val isYtm = if (source != null) sourceIsYtm(source) else id in ytmCollections || YtmAccountSession.playlist(id) != null
        if (!isYtm) return if (kind == "album") repo().getAllAlbumTracks(id) else repo().getAllPlaylistTracks(id)
        val tracks = if (kind == "album") ytm.getAlbum(id)?.tracks else ytm.getPlaylist(id)?.tracks
        return tracks?.map { it.toFullTrack() } ?: throw McpToolError("YouTube Music did not answer for that $kind")
    }

    private fun sourceIsYtm(source: String): Boolean = when (source) {
        "youtube_music" -> true
        "spotify" -> false
        else -> throw McpToolError("source is spotify or youtube_music")
    }

    /** Which service a call without `source` means: Spotify when there is an account, else YouTube Music. */
    private fun fromYtm(args: JsonObject): Boolean =
        args.string("source")?.let(::sourceIsYtm) ?: !repo().hasSavedSession()

    private fun rememberCollection(id: String) {
        ytmCollections.remove(id)
        ytmCollections.add(id)
        while (ytmCollections.size > KNOWN_MAX) ytmCollections.remove(ytmCollections.first())
    }

    private fun <T> page(args: JsonObject, all: List<T>, key: String, row: kotlinx.serialization.json.JsonArrayBuilder.(T) -> Unit): JsonObject {
        val offset = (args.int("offset") ?: 0).coerceAtLeast(0)
        val limit = (args.int("limit") ?: 20).coerceIn(1, 50)
        return buildJsonObject {
            put("total", all.size)
            if (offset + limit < all.size) put("next_offset", offset + limit)
            putJsonArray(key) { all.drop(offset).take(limit).forEach { row(it) } }
        }
    }

    private suspend fun searchYtm(kind: String, query: String, limit: Int): JsonObject {
        val found = ytm.search(query)
        return when (kind) {
            "tracks" -> {
                val tracks = found.tracks.take(limit).map { it.toFullTrack() }
                remember(tracks)
                buildJsonObject { putJsonArray("tracks") { tracks.forEach { add(trackJson(it)) } } }
            }
            "albums" -> buildJsonObject {
                putJsonArray("albums") {
                    found.albums.take(limit).forEach { a ->
                        rememberCollection(a.browseId)
                        add(buildJsonObject {
                            put("id", a.browseId)
                            put("name", a.title)
                            a.year?.let { put("release_date", it.toString()) }
                            put("link", "https://music.youtube.com/browse/${a.browseId}")
                        })
                    }
                }
            }
            "artists" -> buildJsonObject {
                putJsonArray("artists") {
                    found.artists.take(limit).forEach { a ->
                        add(buildJsonObject { put("id", a.id); put("name", a.name); put("link", "https://music.youtube.com/channel/${a.id}") })
                    }
                }
            }
            "playlists" -> buildJsonObject {
                putJsonArray("playlists") {
                    found.playlists.take(limit).forEach { p ->
                        rememberCollection(p.playlistId)
                        add(buildJsonObject {
                            put("id", p.playlistId)
                            put("name", p.title)
                            p.author?.let { put("owner", it) }
                            put("link", "https://music.youtube.com/playlist?list=${p.playlistId}")
                        })
                    }
                }
            }
            else -> throw McpToolError("Unknown kind: $kind")
        }
    }

    private suspend fun search(args: JsonObject): JsonObject {
        val query = args.string("query")?.trim()?.takeIf { it.isNotEmpty() } ?: throw McpToolError("query is required")
        val limit = (args.int("limit") ?: 10).coerceIn(1, 25)
        if (fromYtm(args)) return searchYtm(args.string("kind") ?: "tracks", query, limit)
        val repo = repo()
        return when (val kind = args.string("kind") ?: "tracks") {
            "tracks" -> repo.searchTracks(query, limit).items.let { tracks ->
                remember(tracks)
                buildJsonObject { putJsonArray("tracks") { tracks.forEach { add(trackJson(it)) } } }
            }
            "albums" -> buildJsonObject {
                putJsonArray("albums") {
                    repo.searchAlbums(query, limit).items.forEach { a ->
                        add(buildJsonObject {
                            put("id", a.id)
                            put("name", a.name)
                            put("artists", a.artists.joinToString(", ") { it.name })
                            a.releaseDate?.let { put("release_date", it) }
                            put("link", a.externalUri)
                        })
                    }
                }
            }
            "artists" -> buildJsonObject {
                putJsonArray("artists") {
                    repo.searchArtists(query, limit).items.forEach { a ->
                        add(buildJsonObject { put("id", a.id); put("name", a.name); put("link", a.externalUri) })
                    }
                }
            }
            "playlists" -> buildJsonObject {
                putJsonArray("playlists") { repo.searchPlaylists(query, limit).items.forEach { add(playlistJson(it)) } }
            }
            else -> throw McpToolError("Unknown kind: $kind")
        }
    }

    // --- helpers ---------------------------------------------------------------------------------

    private fun repo(): SpotifyRepository = host.repository()
        ?: throw McpToolError("Rustify is still starting; try again in a moment")

    private suspend fun remember(tracks: List<FullTrack>) = knownLock.withLock {
        tracks.forEach { t -> t.id?.takeIf { it.isNotBlank() }?.let { known.remove(it); known[it] = t } }
        while (known.size > KNOWN_MAX) known.remove(known.keys.first())
    }

    private suspend fun lookUp(ids: List<String>): List<FullTrack> {
        if (ids.isEmpty()) throw McpToolError("track_ids is empty")
        if (ids.size > MAX_TRACKS) throw McpToolError("At most $MAX_TRACKS tracks at a time")
        remember(host.player.state.value.queue)
        val missing = mutableListOf<String>()
        val found = knownLock.withLock { ids.mapNotNull { id -> known[id] ?: run { missing += id; null } } }
        if (missing.isNotEmpty()) {
            throw McpToolError("Unknown track ids (search for them first): ${missing.take(10).joinToString()}")
        }
        return found
    }

    private fun queueIndex(args: JsonObject, key: String, size: Int): Int {
        val index = args.int(key) ?: throw McpToolError("$key is required")
        if (index !in 0 until size) throw McpToolError("$key $index is outside the queue (0..${size - 1})")
        return index
    }

    companion object {
        private const val KNOWN_MAX = 2_000
        private const val SETTLE_MS = 2_000L
        private const val SEEK_NEAR_MS = 2_000L
        private const val MAX_TRACKS = 500

        /** One write to Spotify each, so few at a time. */
        private const val LIKES_MAX = 20

        private fun kotlinx.serialization.json.JsonObjectBuilder.source() = putJsonObject("source") {
            put("type", "string")
            putJsonArray("enum") { add(JsonPrimitive("spotify")); add(JsonPrimitive("youtube_music")) }
        }

        private fun ytmPlaylistJson(p: YtmLocalPlaylist): JsonObject = buildJsonObject {
            put("id", p.localId)
            put("name", p.name)
            put("tracks", p.items.size)
        }

        private fun ytmAccountPlaylistJson(p: YtmPlaylist): JsonObject = buildJsonObject {
            put("id", p.playlistId)
            put("name", p.title)
            put("of", "the YouTube Music account")
        }

        fun trackJson(t: FullTrack, extra: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null): JsonObject =
            buildJsonObject {
                extra?.invoke(this)
                put("id", t.id.orEmpty())
                put("name", t.name)
                put("artists", t.artists.joinToString(", ") { it.name })
                t.album?.name?.takeIf { it.isNotBlank() }?.let { put("album", it) }
                put("duration_ms", t.durationMs)
                if (t.explicit) put("explicit", true)
                t.externalUri.takeIf { it.isNotBlank() }?.let { put("link", it) }
            }

        private fun playlistJson(p: SimplePlaylist): JsonObject = buildJsonObject {
            put("id", p.id)
            put("name", p.name)
            p.owner?.name?.takeIf { it.isNotBlank() }?.let { put("owner", it) }
            p.totalTracks?.let { put("tracks", it) }
            put("link", p.externalUri)
        }

        private fun schema(
            required: List<String> = emptyList(),
            properties: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null,
        ): JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { properties?.invoke(this) }
            if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            put("additionalProperties", false)
        }

        private fun JsonObject.prim(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
        private fun JsonObject.string(key: String): String? = prim(key)?.contentOrNull
        private fun JsonObject.int(key: String): Int? = prim(key)?.intOrNull ?: prim(key)?.doubleOrNull?.toInt()
        private fun JsonObject.long(key: String): Long? = prim(key)?.longOrNull ?: prim(key)?.doubleOrNull?.toLong()
        private fun JsonObject.double(key: String): Double? = prim(key)?.doubleOrNull
        private fun JsonObject.bool(key: String): Boolean? = prim(key)?.booleanOrNull
        private fun JsonObject.strings(key: String): List<String> =
            (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }.orEmpty()
    }
}

/** The tools over [host], served under the app's name and [version]. */
fun rustifyMcpServer(host: McpHost, version: String): McpServer = McpServer(
    name = "rustify",
    version = version.ifBlank { "dev" },
    tools = McpTools(host).all,
    instructions = "Controls the Rustify music player running on this computer. Call get_playback first to see " +
        "what is playing. To play something: search, then play_tracks with the ids (or play_collection for an " +
        "album or playlist). Track ids are only known once a tool has listed them.",
)
