// shared/src/commonMain/kotlin/com/varuna/rustify/bridge/NativeEngine.kt

package com.varuna.rustify.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The core (`core_engine`) as the app calls it: a function per method of its dispatcher
 * (`core_engine/src/dispatch.rs`), on every platform, over [CoreCall]. JNI, iOS's C ABI and the web's
 * `/api/call` are each one function; what they carry is written here once.
 *
 * Every answer is the core's JSON, which the decoders in `SpotifyModels.kt` read, and so is a failure:
 * `{"success":false,"error":…,"kind":…}`. An argument named `…Json` is a string of JSON and crosses as
 * the value it holds.
 *
 * ## `suspend` or plain
 *
 * A call into the core blocks the thread that makes it until the core answers. So:
 *
 * - **Anything that can touch the network or the filesystem is `suspend`** and moves itself off the
 *   calling thread. Calling one from the main thread is not something you can do by accident.
 * - **Anything that only reads or writes memory stays plain**, and says so. The ones named `…Native`
 *   are from when each had a JNI function of its own.
 * - A plain call that is documented as blocking (`readReplayGain`, `openCastListenerNative`) is the
 *   caller's to keep off the main thread.
 *
 * What only a JVM has a use for (the WebView's ad blocker, the loudness of a song Android decodes) is in
 * `JniCore`.
 *
 * A new method needs an arm in the core and a function in `CoreRequests`; nothing here.
 */
object NativeEngine {
    private fun now(method: String, build: JsonObjectBuilder.() -> Unit = {}): String =
        CoreCall.callBlocking(method, buildJsonObject(build))

    private suspend fun io(method: String, build: JsonObjectBuilder.() -> Unit = {}): String =
        CoreCall.call(method, buildJsonObject(build))

    /** A paged Spotify read: `{limit, offset}`, plus the `id` of what is paged when there is one. */
    private suspend fun page(method: String, limit: Int, offset: Int, id: String? = null): String = io(method) {
        if (id != null) put("id", id)
        put("limit", limit)
        put("offset", offset)
    }

    private fun json(text: String) = CoreDispatch.value(text)

    private fun ours(text: String) = CoreDispatch.ours(text)

    /**
     * Any method of the core's `request` module by name, with its arguments as a JSON object: what has
     * no bridge of its own. May touch the network or the disk. Call it through [CoreRequests].
     */
    suspend fun request(method: String, argsJson: String): String =
        CoreCall.call(method, parseJsonObject(argsJson) ?: buildJsonObject {})

    // ── Listening history (4.0). Storage, so `suspend`. ─────────────────────────────────────────

    /** Appends one of the app's own plays. */
    suspend fun recordPlay(eventJson: String): String = io("recordPlay") { put("event", json(eventJson)) }

    /** Imports a Rustify, Spotify Extended or legacy history file; answers an import report. */
    suspend fun importPlayHistory(historyJson: String): String =
        io("importPlayHistory") { put("history", historyJson) }

    /** Every play, oldest first, as a JSON array. */
    suspend fun allPlays(): String = io("allPlays")

    /** The Metrics screen's numbers for `[fromMs, toMs)`, in the zone described by [zoneJson]. */
    suspend fun playStats(fromMs: Long, toMs: Long, zoneJson: String): String = io("playStats") {
        put("fromMs", fromMs)
        put("toMs", toMs)
        put("zone", json(zoneJson))
    }

    /** The ReplayGain tags of a local file opened at [path], as JSON. Blocking. */
    fun readReplayGain(path: String): String = now("readReplayGain") { put("path", path) }

    /** The lyrics embedded in a local file opened at [path], as JSON. Blocking. */
    fun readEmbeddedLyrics(path: String): String = now("readEmbeddedLyrics") { put("path", path) }

    // ── A local file's tags (`audio::tags`). The file, so `suspend`. ───────────────────────────

    /** The tags and duration of the file at [path], as a [LocalTags] JSON (or a failure). */
    suspend fun readTags(path: String): String = io("readTags") { put("path", path) }

    /** The file's embedded cover as a [LocalCover] JSON, or `null`. */
    suspend fun readCover(path: String): String = io("readCover") { put("path", path) }

    /** Writes [tagsJson] (a [TagsToWrite]) into the file at [path]; `{"success":true}` or a failure. */
    suspend fun writeTags(path: String, tagsJson: String): String = io("writeTags") {
        put("path", path)
        put("tags", json(tagsJson))
    }

    // ── ListenBrainz. Network. ──────────────────────────────────────────────────────────────────

    /** Queues a listen and sends the queue; answers a report (sent, pending, rejected). */
    suspend fun listenBrainzSubmit(token: String, listenJson: String): String = io("listenBrainzSubmit") {
        put("token", token)
        put("listen", json(listenJson))
    }
    suspend fun listenBrainzPlayingNow(token: String, listenJson: String): String =
        io("listenBrainzPlayingNow") {
            put("token", token)
            put("listen", json(listenJson))
        }

    /** The token's user name as a JSON string, or `null` when ListenBrainz says it is invalid. */
    suspend fun listenBrainzValidate(token: String): String = io("listenBrainzValidate") { put("token", token) }

    // ── Jam. Network, except the code, which is memory only. ───────────────────────────────────

    /** A fresh room code, as a JSON string. Memory only. */
    fun jamNewCode(): String = now("jamNewCode")
    suspend fun jamJoin(configJson: String): String = io("jamJoin") { put("config", json(configJson)) }

    /** Waits up to [timeoutMs] for the room to say something; never on the calling thread. */
    suspend fun jamPoll(timeoutMs: Int): String = io("jamPoll") { put("timeoutMs", timeoutMs) }
    suspend fun jamPublishState(stateJson: String): String =
        io("jamPublishState") { put("state", json(stateJson)) }
    suspend fun jamSend(commandJson: String): String = io("jamSend") { put("command", json(commandJson)) }
    suspend fun jamKick(id: String): String = io("jamKick") { put("id", id) }
    suspend fun jamLeave(): String = io("jamLeave")

    // ── Last.fm. Network. ───────────────────────────────────────────────────────────────────────

    suspend fun lastFmLogin(apiKey: String, secret: String, user: String, password: String): String =
        io("lastFmLogin") {
            put("apiKey", apiKey)
            put("secret", secret)
            put("user", user)
            put("password", password)
        }
    suspend fun lastFmSubmit(credentialsJson: String, listenJson: String): String = io("lastFmSubmit") {
        put("credentials", json(credentialsJson))
        put("listen", json(listenJson))
    }
    suspend fun lastFmNowPlaying(credentialsJson: String, listenJson: String): String =
        io("lastFmNowPlaying") {
            put("credentials", json(credentialsJson))
            put("listen", json(listenJson))
        }

    /** The tempo of an audio file or stream at [path], as JSON `{bpm, confidence}` or `null`. Off the caller's thread. */
    suspend fun bpmAnalyze(path: String): String = io("bpmAnalyze") { put("path", path) }

    /** The tempo of mono PCM, as JSON `{bpm, confidence}` or `null`. CPU-bound, so off the caller's thread. */
    suspend fun tempoOf(samples: FloatArray, sampleRate: Int): String =
        withContext(Dispatchers.Default) { CoreSamples.tempoOf(samples, sampleRate) }

    // ── Subsonic / OpenSubsonic. Network. ───────────────────────────────────────────────────────

    /** The server's name and version as a JSON string, or the failure envelope. */
    suspend fun subsonicPing(configJson: String): String = io("subsonicPing") { put("config", json(configJson)) }

    /** The server's copy of a track (`{id, streamUrl, suffix, bitRate}`), `null`, or the failure envelope. */
    suspend fun subsonicFind(configJson: String, title: String, artistsJson: String, durationMs: Long): String =
        io("subsonicFind") {
            put("config", json(configJson))
            put("title", title)
            put("artists", json(artistsJson))
            put("durationMs", durationMs)
        }

    // ── AutoEq. Search and profile touch the network; bands is arithmetic. ──────────────────────

    suspend fun autoEqSearch(query: String): String = io("autoEqSearch") { put("query", query) }
    suspend fun autoEqProfile(path: String): String = io("autoEqProfile") { put("path", path) }

    /** Memory only: parses a parametric EQ and evaluates it at [n] bands. */
    fun autoEqBands(peqText: String, n: Int): String = now("autoEqBands") {
        put("peqText", peqText)
        put("n", n)
    }

    /** The whole ranking of `[fromMs, toMs)` as CSV; [kind] is `tracks`, `artists` or `albums`. */
    suspend fun topCsv(fromMs: Long, toMs: Long, kind: String): String = io("topCsv") {
        put("fromMs", fromMs)
        put("toMs", toMs)
        put("kind", kind)
    }

    // ── Continue listening, and the place in a long track. Storage. ────────────────────────────

    /** Records where playback is in a context; anything not worth resuming removes the entry. */
    suspend fun recordListening(sessionJson: String): String =
        io("recordListening") { put("session", json(sessionJson)) }

    /** The contexts to offer, newest first, as a JSON array. */
    suspend fun listContinueListening(): String = io("listContinueListening")

    /** Drops one context, or every one when [id] is empty. */
    suspend fun forgetListening(id: String): String = io("forgetListening") { put("id", id) }

    /** Keeps the place in a long track, or drops it once finished or barely started. */
    suspend fun recordTrackPlace(trackId: String, positionMs: Long, durationMs: Long): String =
        io("recordTrackPlace") {
            put("trackId", trackId)
            put("positionMs", positionMs)
            put("durationMs", durationMs)
        }

    /** Where to pick a long track up again, or -1 when there is no place to offer. */
    suspend fun trackPlace(trackId: String): Long =
        CoreDispatch.long(io("trackPlace") { put("trackId", trackId) }, -1L)

    /** Forgets the place in a track, because the person chose to start it over. */
    suspend fun forgetTrackPlace(trackId: String): String = io("forgetTrackPlace") { put("trackId", trackId) }

    /** This device's places (contexts, long tracks, their removals) as they travel in the backup. */
    suspend fun placesExport(): String = io("placesExport")

    /** Two backups' places as one, newest per place. Memory only. */
    fun placesMerge(a: String, b: String): String = now("placesMerge") {
        put("a", json(a))
        put("b", json(b))
    }

    /** Takes in a backup's places, in this device's ids; answers `{sessions, bookmarks, skipped}`. */
    suspend fun placesApply(blockJson: String): String = io("placesApply") { put("block", json(blockJson)) }

    // ── Local search. Memory only, safe from the composition. ──────────────────────────────────

    /** Hands a list over to be folded and kept under [name]; `[{"id":…,"fields":[…]}]`, most important field first. */
    fun searchIndexNative(name: String, itemsJson: String): String = now("searchIndex") {
        put("name", name)
        put("items", ours(itemsJson))
    }

    /** Matching ids from a named index, best first, as a JSON array. [limit] 0 means all. */
    fun searchQueryNative(name: String, query: String, limit: Int): String = now("searchQuery") {
        put("name", name)
        put("query", query)
        put("limit", limit)
    }

    /** Drops a named index. */
    fun searchForgetNative(name: String): String = now("searchForget") { put("name", name) }

    // ── Matching a Spotify track to a local file. Memory only; use [LocalMatcher]. ─────────────

    /** Hands the local library over, replacing what was there. */
    fun indexLocalTracksNative(itemsJson: String): String =
        now("indexLocalTracks") { put("items", ours(itemsJson)) }

    /** The id of the local file that is this track, as `{"id":…}`, or `{}`. */
    fun findLocalMatchNative(trackJson: String): String = now("findLocalMatch") { put("track", json(trackJson)) }

    /**
     * Whether [foundJson] (the song a lyrics site matched) is [wantedJson] (the one playing), as
     * `{"match":…}`. Both are `{name, artists, durationMs}`. Memory only; use [LyricsMatch].
     */
    fun lyricsMatchNative(wantedJson: String, foundJson: String): String =
        now("lyricsMatch") { put("wanted", json(wantedJson)); put("found", json(foundJson)) }

    // ── Already listened. Storage. ──────────────────────────────────────────────────────────────

    /** Marks a track as listened within a context; [queueJson] is the context's ids in order, every time. */
    suspend fun markListened(contextId: String, queueJson: String, trackId: String): String =
        io("markListened") {
            put("contextId", contextId)
            put("queue", ours(queueJson))
            put("trackId", trackId)
        }

    /** One boolean per position in the queue, as a JSON array. */
    suspend fun listenedState(contextId: String, queueJson: String): String = io("listenedState") {
        put("contextId", contextId)
        put("queue", ours(queueJson))
    }

    /** Drops one context's marks, or every one when [contextId] is empty. */
    suspend fun forgetListened(contextId: String): String = io("forgetListened") { put("contextId", contextId) }

    // ── Data export. Storage. ───────────────────────────────────────────────────────────────────

    /** The whole export document as pretty-printed JSON text. Never carries a credential. */
    suspend fun exportData(producedBy: String): String = io("exportData") { put("producedBy", producedBy) }

    /** Restores a document produced by [exportData]. **Replaces rather than merges.** */
    suspend fun restoreData(json: String): String = io("restoreData") { put("json", json) }

    // ── Release calendar and the player reducer. Memory only. ──────────────────────────────────

    /** Places releases on the calendar, newest first, undated last: `[{"id":…,"bucket":…,"day":…}]`. */
    fun arrangeReleasesNative(entriesJson: String, nowMs: Long): String = now("arrangeReleases") {
        put("entries", ours(entriesJson))
        put("nowMs", nowMs)
    }

    /** Applies one action to the player state: `{"state":{…},"effects":[…]}`. Runs on a button press. */
    fun playerReduceNative(stateJson: String, actionJson: String): String = now("playerReduce") {
        put("state", ours(stateJson))
        put("action", json(actionJson))
    }

    // ── Casting: the one place the local server is not loopback-only. ──────────────────────────

    /** Opens the local server to one interface, answering one device. Binds a socket: blocking. */
    fun openCastListenerNative(bindTo: String, device: String): String = now("openCastListener") {
        put("bindTo", bindTo)
        put("device", device)
    }

    /** Ends the cast session, immediately. Memory only. */
    fun closeCastListenerNative(): String = now("closeCastListener")

    /** The URL to hand the cast device for a registered handle, `{"url":…}`, or `{}`. */
    fun registerLocalFileNative(path: String, mime: String): String = now("registerLocalFile") { put("path", path); put("mime", mime) }
    fun castUrlForNative(handle: String): String = now("castUrlFor") { put("handle", handle) }

    /** The session as the core sees it: `{"active":true,…}` or `{"active":false}`. */
    fun castSessionNative(): String = now("castSession")

    // ── YouTube. ────────────────────────────────────────────────────────────────────────────────

    /** Searches YouTube Music, and with [everywhere] the rest of YouTube too; a list of `YouTubeTrack`. */
    suspend fun searchYouTube(query: String, everywhere: Boolean = false): String = io("searchYouTube") {
        put("query", query)
        put("everywhere", everywhere)
    }

    /** Spotify's own lyrics for a track (needs a session). */
    suspend fun getSpotifyLyrics(trackId: String): String = io("getSpotifyLyrics") { put("id", trackId) }

    /** A YouTube video's audio stream from one player request; an `InnertubeAudio` or the failure envelope. */
    suspend fun resolveInnertubeAudio(videoId: String, prefsJson: String): String =
        io("resolveInnertubeAudio") {
            put("videoId", videoId)
            put("prefs", json(prefsJson))
        }

    /** A YouTube video with its sound, from one player request; an `InnertubeVideo` or the failure envelope. */
    suspend fun resolveInnertubeVideo(videoId: String): String =
        io("resolveInnertubeVideo") { put("videoId", videoId) }

    /** Replaces the client table; `[]` restores the built-in one. */
    suspend fun setInnertubeClients(clientsJson: String): String =
        io("setInnertubeClients") { put("clients", json(clientsJson)) }

    /** Drops the cached visitor id; the next resolve asks for a new one. Storage. */
    suspend fun forgetInnertubeVisitor(): String = io("forgetInnertubeVisitor") { }

    /** Resolves a Spotify track id to a YouTube video id, `""` when none was found. Network. */
    suspend fun resolveYouTubeId(spotifyId: String, youtubeId: String): String = CoreDispatch.string(
        io("resolveYouTubeId") {
            put("spotifyId", spotifyId)
            put("youtubeId", youtubeId)
        },
    )

    /** [resolveYouTubeId], failing with the reason when there is none. */
    suspend fun findYouTubeId(spotifyId: String, youtubeId: String): String {
        val answer = io("resolveYouTubeId") {
            put("spotifyId", spotifyId)
            put("youtubeId", youtubeId)
        }
        return CoreDispatch.string(answer).ifBlank { error(CoreDispatch.failure(answer) ?: "no YouTube id") }
    }

    /** Points the resolver at its directory and loads the persisted matches. Reads a file. */
    suspend fun initCacheDir(cacheDir: String) {
        io("initCacheDir") { put("dir", cacheDir) }
    }

    /** Memory only. Makes a Spotify track matchable by the YouTube resolver. */
    fun registerTrackMetadataNative(id: String, name: String, artistsJson: String, durationMs: Int, isrc: String) {
        now("registerTrackMetadata") {
            put("id", id)
            put("name", name)
            put("artists", json(artistsJson))
            put("durationMs", durationMs)
            put("isrc", isrc)
        }
    }

    /** Memory only; the write to disk is handed to the core's background work. */
    fun setAlternativeTrackNative(spotifyId: String, youtubeId: String) {
        now("setAlternativeTrack") {
            put("spotifyId", spotifyId)
            put("youtubeId", youtubeId)
        }
    }

    /** Memory only: the chosen video id, or `""` when there is no match. */
    fun getAlternativeTrackNative(spotifyId: String): String =
        CoreDispatch.string(now("getAlternativeTrack") { put("spotifyId", spotifyId) })

    /** Memory only. Tells the engine what is queued so it can pre-buffer. */
    fun updateQueueNative(trackIdsJson: String) {
        now("updateQueue") { put("trackIds", ours(trackIdsJson)) }
    }

    // ── Links. Memory only and pure. ────────────────────────────────────────────────────────────

    /** Any link Rustify understands, as `{"kind":…,"id":…,…}`, or `{}` when it is not ours. */
    fun parseLinkNative(text: String): String = now("parseLink") { put("text", text) }

    /** Wraps a link so tapping it opens Rustify. An empty [host] falls back to `rustify://`. */
    fun wrapLinkNative(url: String, host: String): String = CoreDispatch.string(
        now("wrapLink") {
            put("url", url)
            put("host", host)
        },
    )

    /** The link inside a wrapper URL, or `""`. [knownHostsJson] is a JSON array, checked. */
    fun unwrapLinkNative(url: String, knownHostsJson: String): String = CoreDispatch.string(
        now("unwrapLink") {
            put("url", url)
            put("knownHosts", json(knownHostsJson))
        },
    )

    // ── Add-ons. ────────────────────────────────────────────────────────────────────────────────

    /** Installs the add-on served at [url], after fetching and validating its manifest. */
    suspend fun installAddon(url: String): String = io("installAddon") { put("url", url) }

    /** The installed add-ons as a JSON array, in the order they are tried. */
    suspend fun listAddons(): String = io("listAddons")
    suspend fun uninstallAddon(id: String): String = io("uninstallAddon") { put("id", id) }

    /** Turns an add-on off without losing the installation. */
    suspend fun setAddonEnabled(id: String, enabled: Boolean): String = io("setAddonEnabled") {
        put("id", id)
        put("enabled", enabled)
    }

    /** Reorders the fallback chain. [idsJson] is a JSON array of add-on ids. */
    suspend fun reorderAddons(idsJson: String): String = io("reorderAddons") { put("ids", json(idsJson)) }

    /** Asks one add-on to resolve a track: the answer, `{}` when it does not have it, or a failure. */
    suspend fun resolveViaAddon(addonId: String, queryJson: String): String = io("resolveViaAddon") {
        put("addonId", addonId)
        put("query", json(queryJson))
    }

    // ── Local streaming server and the stream cache. ───────────────────────────────────────────

    /** Starts the loopback streaming server, or returns the one running: `{"port":N,"token":…}`. */
    suspend fun startLocalServer(): String = io("startLocalServer")

    /** Registers a track with the local server: `ready` with a URL, `notCached`, or `refused`. */
    suspend fun registerLocalStream(requestJson: String): String =
        io("registerLocalStream") { put("request", json(requestJson)) }

    /** Memory only. Drops a registration once the player is done with it. */
    fun forgetLocalStreamNative(handle: String) {
        now("forgetLocalStream") { put("handle", handle) }
    }

    /** Bytes the stream cache is using. Walks a directory. */
    suspend fun streamCacheSize(cacheRoot: String): Long =
        CoreDispatch.long(io("streamCacheSize") { put("cacheRoot", cacheRoot) }, 0L)

    /** Empties the stream cache and returns the bytes freed. */
    suspend fun clearStreamCache(cacheRoot: String): Long =
        CoreDispatch.long(io("clearStreamCache") { put("cacheRoot", cacheRoot) }, 0L)

    /** Memory only. Sets the Accept-Language the Spotify client presents. */
    fun setLanguageNative(langCode: String) {
        now("setLanguage") { put("lang", langCode) }
    }

    /** Memory only: which way everything the core asks goes out; empty for straight (`NetworkProxy`). */
    fun setProxyNative(address: String) {
        now("setProxy") { put("address", address) }
    }

    // ── Spotify: authentication. ────────────────────────────────────────────────────────────────

    /** Authenticates with the session cookie: `{"success":true,"user":{…}}` or a failure. */
    suspend fun loginSpotify(spDcCookie: String): String = io("loginSpotify") { put("spDc", spDcCookie) }

    /** Memory only. Clears the session, the token and the cookie behind it. */
    fun logoutSpotifyNative() {
        now("logoutSpotify")
    }

    /** Refreshes the access token from the stored cookie. */
    suspend fun refreshSpotifyToken(): String = io("refreshSpotifyToken")

    /** Memory only: whether there is a session. Called from the main thread at start-up. */
    fun isSpotifyAuthenticatedNative(): Boolean = CoreDispatch.boolean(now("isSpotifyAuthenticated"))

    /** Restores a session from a saved cookie and cached token; a full login when the token is stale. */
    suspend fun restoreSpotifySession(spDcCookie: String, accessToken: String, expirationMs: Long): String =
        io("restoreSpotifySession") {
            put("spDc", spDcCookie)
            put("accessToken", accessToken)
            put("expiration", expirationMs)
        }

    // ── Spotify: user and library. ──────────────────────────────────────────────────────────────

    suspend fun getSpotifyMe(): String = io("getSpotifyMe")

    /** The user's liked songs. [limit] maxes out at 50. */
    suspend fun getSpotifySavedTracks(limit: Int, offset: Int): String = page("getSpotifySavedTracks", limit, offset)
    suspend fun getSpotifySavedAlbums(limit: Int, offset: Int): String = page("getSpotifySavedAlbums", limit, offset)
    suspend fun getSpotifySavedPlaylists(limit: Int, offset: Int): String =
        page("getSpotifySavedPlaylists", limit, offset)
    suspend fun getSpotifyFollowedArtists(limit: Int, offset: Int): String =
        page("getSpotifyFollowedArtists", limit, offset)

    // ── Spotify: albums. ────────────────────────────────────────────────────────────────────────

    suspend fun getSpotifyAlbum(albumId: String): String = io("getSpotifyAlbum") { put("id", albumId) }
    suspend fun getSpotifyAlbumTracks(albumId: String, limit: Int, offset: Int): String =
        page("getSpotifyAlbumTracks", limit, offset, albumId)
    suspend fun getSpotifyNewReleases(limit: Int, offset: Int): String = page("getSpotifyNewReleases", limit, offset)
    suspend fun saveSpotifyAlbums(idsJson: String): String = io("saveSpotifyAlbums") { put("ids", json(idsJson)) }
    suspend fun unsaveSpotifyAlbums(idsJson: String): String =
        io("unsaveSpotifyAlbums") { put("ids", json(idsJson)) }

    // ── Spotify: artists. ───────────────────────────────────────────────────────────────────────

    suspend fun getSpotifyArtist(artistId: String): String = io("getSpotifyArtist") { put("id", artistId) }
    suspend fun getSpotifyArtistTopTracks(artistId: String, limit: Int, offset: Int): String =
        page("getSpotifyArtistTopTracks", limit, offset, artistId)
    suspend fun getSpotifyArtistAlbums(artistId: String, limit: Int, offset: Int): String =
        page("getSpotifyArtistAlbums", limit, offset, artistId)
    suspend fun getSpotifyRelatedArtists(artistId: String, limit: Int, offset: Int): String =
        page("getSpotifyRelatedArtists", limit, offset, artistId)
    suspend fun followSpotifyArtists(idsJson: String): String =
        io("followSpotifyArtists") { put("ids", json(idsJson)) }
    suspend fun unfollowSpotifyArtists(idsJson: String): String =
        io("unfollowSpotifyArtists") { put("ids", json(idsJson)) }

    // ── Spotify: playlists. ─────────────────────────────────────────────────────────────────────

    suspend fun getSpotifyPlaylist(playlistId: String): String = io("getSpotifyPlaylist") { put("id", playlistId) }
    suspend fun getSpotifyPlaylistTracks(playlistId: String, limit: Int, offset: Int): String =
        page("getSpotifyPlaylistTracks", limit, offset, playlistId)
    suspend fun createSpotifyPlaylist(userId: String, name: String, description: String, isPublic: Boolean): String =
        io("createSpotifyPlaylist") {
            put("userId", userId)
            put("name", name)
            put("description", description)
            put("public", isPublic)
        }

    /** Empty [name] or [description] means "leave that one alone". */
    suspend fun updateSpotifyPlaylist(playlistId: String, name: String, description: String): String =
        io("updateSpotifyPlaylist") {
            put("id", playlistId)
            put("name", name)
            put("description", description)
        }

    /** [position] of -1 appends. */
    suspend fun addTracksToPlaylist(playlistId: String, trackIdsJson: String, position: Int): String =
        io("addTracksToPlaylist") {
            put("id", playlistId)
            put("trackIds", ours(trackIdsJson))
            put("position", position)
        }
    suspend fun removeTracksFromPlaylist(playlistId: String, trackIdsJson: String): String =
        io("removeTracksFromPlaylist") {
            put("id", playlistId)
            put("trackIds", ours(trackIdsJson))
        }
    /** [to]: "top", "bottom" or the uid of the entry they go before. */
    suspend fun movePlaylistItems(playlistId: String, uids: List<String>, to: String): String =
        io("movePlaylistItems") {
            put("id", playlistId)
            put("uids", ours(RustifyJson.encodeToString(uids)))
            put("to", to)
        }
    suspend fun removePlaylistItems(playlistId: String, uids: List<String>): String =
        io("removePlaylistItems") {
            put("id", playlistId)
            put("uids", ours(RustifyJson.encodeToString(uids)))
        }
    suspend fun libraryFolders(): String = io("libraryFolders")
    suspend fun playlistAccess(playlistId: String): String = io("playlistAccess") { put("id", playlistId) }
    suspend fun setPlaylistAccess(playlistId: String, access: String): String =
        io("setPlaylistAccess") {
            put("id", playlistId)
            put("access", access)
        }
    suspend fun playlistInvitation(playlistId: String): String = io("playlistInvitation") { put("id", playlistId) }
    suspend fun acceptPlaylistInvitation(playlistId: String, token: String): String =
        io("acceptPlaylistInvitation") {
            put("id", playlistId)
            put("token", token)
        }
    suspend fun playlistMembers(playlistId: String): String = io("playlistMembers") { put("id", playlistId) }
    suspend fun removePlaylistMember(playlistId: String, userId: String): String =
        io("removePlaylistMember") {
            put("id", playlistId)
            put("userId", userId)
        }
    suspend fun followPlaylist(playlistId: String): String = io("followPlaylist") { put("id", playlistId) }
    suspend fun unfollowPlaylist(playlistId: String): String = io("unfollowPlaylist") { put("id", playlistId) }

    // ── Spotify: tracks. ────────────────────────────────────────────────────────────────────────

    suspend fun getSpotifyTrack(trackId: String): String = io("getSpotifyTrack") { put("id", trackId) }
    suspend fun saveSpotifyTracks(idsJson: String): String = io("saveSpotifyTracks") { put("ids", json(idsJson)) }
    suspend fun unsaveSpotifyTracks(idsJson: String): String =
        io("unsaveSpotifyTracks") { put("ids", json(idsJson)) }

    /** Builds a "radio" for a track by finding a matching radio playlist. */
    suspend fun getSpotifyTrackRadio(trackId: String): String = io("getSpotifyTrackRadio") { put("id", trackId) }

    /** Biography, listeners, top cities and concerts of an artist. */
    suspend fun getArtistAbout(artistId: String): String = io("getArtistAbout") { put("id", artistId) }

    /** Who made a track, grouped by role. No session needed. */
    suspend fun getTrackCredits(trackId: String): String = io("getTrackCredits") { put("id", trackId) }

    /** Tracks that fit a playlist and are not in it. No session needed. */
    suspend fun extendPlaylist(playlistId: String, skipJson: String, count: Int): String = io("extendPlaylist") {
        put("id", playlistId)
        put("skip", json(skipJson))
        put("count", count)
    }

    /** The Canvas behind the cover art: `{"url":…}`, `{"url":null}`, or a failure. */
    suspend fun getSpotifyCanvas(trackUri: String): String = io("getSpotifyCanvas") { put("uri", trackUri) }

    // ── Spotify: search and browse. ─────────────────────────────────────────────────────────────

    /** [searchType] is "all", "tracks", "albums", "artists" or "playlists". */
    suspend fun searchSpotify(query: String, searchType: String, limit: Int, offset: Int): String =
        io("searchSpotify") {
            put("query", query)
            put("type", searchType)
            put("limit", limit)
            put("offset", offset)
        }
    suspend fun getSpotifyBrowse(limit: Int): String = io("getSpotifyBrowse") { put("limit", limit) }

    /** Points the Spotify client at its cache directory and reads the cached GQL hashes. */
    suspend fun initSpotifyCacheDir(cacheDir: String) {
        io("initSpotifyCacheDir") { put("dir", cacheDir) }
    }

    /** Returns immediately: the scrape runs on the core's runtime. */
    fun warmupSpotifyHashesNative() {
        now("warmupSpotifyHashes")
    }

    /** Memory only: a snapshot of the GQL operation-name to sha256 map, or `{}`. */
    fun getSpotifyHashesNative(): String = now("getSpotifyHashes")

    // ── YouTube Music. Network. ─────────────────────────────────────────────────────────────────

    suspend fun searchYtMusic(query: String): String = io("searchYtMusic") { put("query", query) }
    suspend fun getYtmAlbum(browseId: String): String = io("getYtmAlbum") { put("id", browseId) }
    suspend fun getYtmArtist(channelId: String): String = io("getYtmArtist") { put("id", channelId) }
    suspend fun getYtmPlaylist(playlistId: String): String = io("getYtmPlaylist") { put("id", playlistId) }
    /** The YouTube Music home (`YtmHome`); [seedsJson] is a JSON array of recent video ids, newest first. */
    suspend fun getYtmHome(seedsJson: String): String = io("getYtmHome") {
        put("seeds", json(seedsJson))
    }
    /** A mood or genre from its home chip (`YtmGenre`, or `null`). */
    suspend fun getYtmGenre(genreId: String): String = io("getYtmGenre") { put("id", genreId) }

    // ── Audio lab (4.7.1). CPU only, no I/O: plain calls, but keep them off the main thread. ──

    /**
     * One frame of mono PCM (length a power of two, ≥ 64) → [bands] dB values, then RMS and peak.
     * Empty on unusable input. [kernel] is an id from [dspInfoNative], or "" for the best one.
     */
    fun dspAnalyzeNative(samples: FloatArray, sampleRate: Int, bands: Int, kernel: String): FloatArray? =
        CoreSamples.analyze(samples, sampleRate, bands, kernel)

    /** `{"features":[…],"kernels":[{"id","name"}],"best":"…"}` — the CPU's ARM extensions and kernels. */
    fun dspInfoNative(): String = now("dspInfo")

    /** `[{"id","name","ns"}]` — nanoseconds per [n]-sample frame for each kernel, [iterations] runs. */
    fun dspBenchNative(n: Int, iterations: Int): String = now("dspBench") {
        put("n", n)
        put("iterations", iterations)
    }

    /**
     * Pushes one frame into the key and mel analysis: `[columns, key, r, chroma×12, columns×52 mel dB]`.
     * `columns` is 0 or 16 (a batch went through the matrix product); `key` 0–11 major on C…B, 12–23
     * minor, -1 for none yet. [reset] starts over. Empty on unusable input.
     */
    fun dspTonalNative(samples: FloatArray, sampleRate: Int, reset: Boolean): FloatArray? =
        CoreSamples.tonal(samples, sampleRate, reset)

    /** `[{"id","name","ns"}]` — nanoseconds per 64×k by k×16 matrix product, k = [n] / 2. */
    fun dspMatBenchNative(n: Int, iterations: Int): String = now("dspMatBench") {
        put("n", n)
        put("iterations", iterations)
    }

    /** `{"sampleRate":44100,"samples":[...]}` — latest [n] mono samples from audio output. */
    fun engineTapNative(n: Int): String = now("engineTap") {
        put("n", n)
    }

    /** Decodes an audio file at [srcPath] to a standard 16-bit PCM WAV at [dstPath]. */
    suspend fun decodeToWav(srcPath: String, dstPath: String): Boolean {
        val res = io("decodeToWav") {
            put("src", srcPath)
            put("dst", dstPath)
        }
        return res.contains("\"success\":true")
    }
}
