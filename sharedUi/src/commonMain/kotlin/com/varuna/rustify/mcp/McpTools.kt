// sharedUi/src/commonMain/kotlin/com/varuna/rustify/mcp/McpTools.kt
package com.varuna.rustify.mcp

import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SimplePlaylist
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.player.AudioPlayerState
import com.varuna.rustify.player.PlayerController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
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

    /** Opens [url] as a link handed to the app would be; false when it is not one Rustify opens. */
    fun openLink(url: String): Boolean

    /** 0..1, or null where the platform does not set the volume itself (the phone's is the system's). */
    val volume: Float?
    fun setVolume(level: Float): Boolean
}

/**
 * The tools (docs `serie-4.x/34`). Tracks found by [search][McpTools] or seen in the queue are
 * remembered by id for the session, so `play_tracks` and `enqueue_tracks` take ids rather than the
 * whole track an agent would otherwise have to send back.
 */
class McpTools(private val host: McpHost) {
    private val known = LinkedHashMap<String, FullTrack>()
    private val knownLock = Mutex()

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
            when (val action = args.string("action")) {
                "play" -> p.play()
                "pause" -> p.pause()
                "toggle" -> p.togglePlayPause()
                "next" -> p.skipToNext()
                "previous" -> p.skipToPrevious()
                "cycle_mode" -> p.cyclePlaybackMode()
                else -> throw McpToolError("Unknown action: $action")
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
            host.player.seekTo(position.coerceIn(0, end))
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
            description = "Searches the catalogue. kind is tracks (default), albums, artists or playlists. Answers ids: " +
                "track ids go to play_tracks / enqueue_tracks, album and playlist ids to play_collection, and every " +
                "row has a link open_link can show.",
            inputSchema = schema(required = listOf("query")) {
                putJsonObject("query") { put("type", "string"); put("minLength", 1) }
                putJsonObject("kind") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("tracks", "albums", "artists", "playlists").forEach { add(JsonPrimitive(it)) } }
                    put("default", "tracks")
                }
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
            name = "play_collection",
            description = "Plays a whole album or playlist by id (from search or list_playlists), optionally shuffled.",
            inputSchema = schema(required = listOf("kind", "id")) {
                putJsonObject("kind") {
                    put("type", "string")
                    putJsonArray("enum") { add(JsonPrimitive("album")); add(JsonPrimitive("playlist")) }
                }
                putJsonObject("id") { put("type", "string") }
                putJsonObject("shuffle") { put("type", "boolean"); put("default", false) }
            },
        ) { args ->
            val repo = repo()
            val id = args.string("id") ?: throw McpToolError("id is required")
            val tracks = when (args.string("kind")) {
                "album" -> repo.getAllAlbumTracks(id)
                "playlist" -> repo.getAllPlaylistTracks(id)
                else -> throw McpToolError("kind is album or playlist")
            }.filter { it.name.isNotBlank() }
            if (tracks.isEmpty()) throw McpToolError("That ${args.string("kind")} has no playable tracks")
            remember(tracks)
            if (args.bool("shuffle") == true) host.player.shufflePlay(tracks) else host.player.loadPlaylist(tracks, 0)
            buildJsonObject { put("queued", tracks.size); put("playback", playback()) }
        },
        McpTool(
            name = "list_playlists",
            description = "The user's saved and own playlists, a page at a time, with ids for play_collection.",
            inputSchema = schema {
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("default", 0) }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 50); put("default", 20) }
            },
            readOnly = true,
        ) { args ->
            val page = repo().getSavedPlaylists((args.int("limit") ?: 20).coerceIn(1, 50), (args.int("offset") ?: 0).coerceAtLeast(0))
            buildJsonObject {
                put("total", page.total)
                page.nextOffset?.let { put("next_offset", it) }
                putJsonArray("playlists") { page.items.forEach { add(playlistJson(it)) } }
            }
        },
        McpTool(
            name = "list_liked_tracks",
            description = "The user's liked songs, newest first, a page at a time, with ids for play_tracks.",
            inputSchema = schema {
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0); put("default", 0) }
                putJsonObject("limit") { put("type", "integer"); put("minimum", 1); put("maximum", 50); put("default", 20) }
            },
            readOnly = true,
        ) { args ->
            val page = repo().getSavedTracks((args.int("limit") ?: 20).coerceIn(1, 50), (args.int("offset") ?: 0).coerceAtLeast(0))
            remember(page.items)
            buildJsonObject {
                put("total", page.total)
                page.nextOffset?.let { put("next_offset", it) }
                putJsonArray("tracks") { page.items.forEach { add(trackJson(it)) } }
            }
        },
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

    private suspend fun search(args: JsonObject): JsonObject {
        val query = args.string("query")?.trim()?.takeIf { it.isNotEmpty() } ?: throw McpToolError("query is required")
        val limit = (args.int("limit") ?: 10).coerceIn(1, 25)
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
        private const val MAX_TRACKS = 500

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
