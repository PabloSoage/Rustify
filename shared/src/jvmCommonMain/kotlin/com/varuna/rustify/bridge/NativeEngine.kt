// shared/src/jvmCommonMain/kotlin/com/varuna/rustify/bridge/NativeEngine.kt

package com.varuna.rustify.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * JNI bridge to the Rust `core_engine`.
 *
 * ## Why half of this file is `suspend`
 *
 * **A JNI call blocks the thread that makes it.** Every bridge in `lib.rs` that talks to the
 * network runs `get_runtime().block_on(...)`, so the calling thread sits there until the request
 * comes back. On the main thread, on a slow connection, that is an ANR — the dialog that says
 * Rustify is not responding while the app is, in fact, perfectly alive.
 *
 * Before 3.1 the discipline for that lived at the call sites: forty-two plain `external fun`s and
 * eighty-odd places that were each individually expected to remember `Dispatchers.IO`. That is not
 * a discipline, it is an invitation, and one forgetful call site is enough.
 *
 * So the rule is now in the API, where the compiler enforces it:
 *
 * - **Anything that can touch the network or the filesystem is `suspend`** and wraps itself in
 *   `Dispatchers.IO`. Calling one from the main thread is not something you can do by accident.
 * - **Anything that only reads or writes memory stays plain**, and says so.
 * - The blocking `external fun` underneath is **private**. It keeps its name, because the JNI
 *   symbol is derived from it; what changes is that nothing outside this file can reach it.
 *
 * Same philosophy as `TrackRef`: make the mistake unrepresentable rather than documented. See
 * `docs/stremio-core/PLAN-3.x.md` §7.
 */
actual object NativeEngine {
    init {
        NativeLibrary.load()
    }

    /** Every blocking bridge goes through here, so there is exactly one place that names the pool. */
    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private external fun requestNative(method: String, argsJson: String): String
    actual suspend fun request(method: String, argsJson: String): String = io { requestNative(method, argsJson) }


    // =====================================================================
    // LISTENING HISTORY (4.0)
    // =====================================================================
    //
    // Every play, kept by the core with no ceiling. All of these touch storage, so all are `suspend`.

    private external fun recordPlayNative(eventJson: String): String

    /** Appends one of the app's own plays. */
    actual suspend fun recordPlay(eventJson: String): String = io { recordPlayNative(eventJson) }

    private external fun importPlayHistoryNative(historyJson: String): String

    /** Imports a Rustify, Spotify Extended or legacy history file; answers an import report. */
    actual suspend fun importPlayHistory(historyJson: String): String = io { importPlayHistoryNative(historyJson) }

    private external fun allPlaysNative(): String

    /** Every play, oldest first, as a JSON array. For export and backup; screens ask for stats. */
    actual suspend fun allPlays(): String = io { allPlaysNative() }

    private external fun playStatsNative(fromMs: Long, toMs: Long, zoneJson: String): String

    /** The Metrics screen's numbers for `[fromMs, toMs)`, in the zone described by [zoneJson]. */
    actual suspend fun playStats(fromMs: Long, toMs: Long, zoneJson: String): String =
        io { playStatsNative(fromMs, toMs, zoneJson) }

    private external fun readReplayGainNative(path: String): String

    /** The ReplayGain tags of a local file opened at [path] (`/proc/self/fd/N`), as JSON. Blocking. */
    actual fun readReplayGain(path: String): String = readReplayGainNative(path)

    private external fun readEmbeddedLyricsNative(path: String): String

    /** The lyrics embedded in a local file opened at [path] (`/proc/self/fd/N`), as JSON. Blocking. */
    actual fun readEmbeddedLyrics(path: String): String = readEmbeddedLyricsNative(path)

    // A local file's tags (audio::tags), for the desktop's local scan and its downloads. They read
    // and write the file, so all three are suspend.
    private external fun readTagsNative(path: String): String
    private external fun readCoverNative(path: String): String
    private external fun writeTagsNative(path: String, tagsJson: String): String

    /** The tags and duration of the file at [path], as a [LocalTags] JSON (or a failure). */
    actual suspend fun readTags(path: String): String = io { readTagsNative(path) }

    /** The file's embedded cover as `{"mimeType":…,"data":<base64>}`, or `null`. */
    actual suspend fun readCover(path: String): String = io { readCoverNative(path) }

    /** Writes [tagsJson] (a [TagsToWrite]) into the file at [path]; `{"success":true}` or a failure. */
    actual suspend fun writeTags(path: String, tagsJson: String): String = io { writeTagsNative(path, tagsJson) }

    // ListenBrainz (scrobble::). Network, so suspend over private blocking bridges.
    private external fun listenBrainzSubmitNative(token: String, listenJson: String): String
    private external fun listenBrainzPlayingNowNative(token: String, listenJson: String): String
    private external fun listenBrainzValidateNative(token: String): String

    /** Queues a listen and sends the queue; answers a report (sent, pending, rejected). */
    actual suspend fun listenBrainzSubmit(token: String, listenJson: String): String = io { listenBrainzSubmitNative(token, listenJson) }
    actual suspend fun listenBrainzPlayingNow(token: String, listenJson: String): String = io { listenBrainzPlayingNowNative(token, listenJson) }
    /** The token's user name as a JSON string, or `null` when ListenBrainz says it is invalid. */
    actual suspend fun listenBrainzValidate(token: String): String = io { listenBrainzValidateNative(token) }

    // Jam (jam::). Network, so suspend over private blocking bridges; the code is memory only.
    actual external fun jamNewCode(): String
    private external fun jamJoinNative(configJson: String): String
    private external fun jamPollNative(timeoutMs: Int): String
    private external fun jamPublishStateNative(stateJson: String): String
    private external fun jamSendNative(commandJson: String): String
    private external fun jamKickNative(id: String): String
    private external fun jamLeaveNative(): String
    actual suspend fun jamJoin(configJson: String): String = io { jamJoinNative(configJson) }
    /** Waits up to [timeoutMs] for the room to say something; an IO thread, never the main one. */
    actual suspend fun jamPoll(timeoutMs: Int): String = io { jamPollNative(timeoutMs) }
    actual suspend fun jamPublishState(stateJson: String): String = io { jamPublishStateNative(stateJson) }
    actual suspend fun jamSend(commandJson: String): String = io { jamSendNative(commandJson) }
    actual suspend fun jamKick(id: String): String = io { jamKickNative(id) }
    actual suspend fun jamLeave(): String = io { jamLeaveNative() }

    // Last.fm (scrobble::lastfm). Network, so suspend over private blocking bridges.
    private external fun lastFmLoginNative(apiKey: String, secret: String, user: String, password: String): String
    private external fun lastFmSubmitNative(credentialsJson: String, listenJson: String): String
    private external fun lastFmNowPlayingNative(credentialsJson: String, listenJson: String): String
    actual suspend fun lastFmLogin(apiKey: String, secret: String, user: String, password: String): String =
        io { lastFmLoginNative(apiKey, secret, user, password) }
    actual suspend fun lastFmSubmit(credentialsJson: String, listenJson: String): String = io { lastFmSubmitNative(credentialsJson, listenJson) }
    actual suspend fun lastFmNowPlaying(credentialsJson: String, listenJson: String): String = io { lastFmNowPlayingNative(credentialsJson, listenJson) }

    private external fun bpmAnalyzeNative(path: String): String

    /** The tempo of an audio file or stream at [path], as JSON `{bpm, confidence}` or `null`. Off the main thread. */
    actual suspend fun bpmAnalyze(path: String): String = io { bpmAnalyzeNative(path) }

    private external fun tempoOfNative(samples: FloatArray, sampleRate: Int): String

    /** The tempo of mono PCM, as JSON `{bpm, confidence}` or `null`. CPU-bound, so off the main thread. */
    actual suspend fun tempoOf(samples: FloatArray, sampleRate: Int): String =
        withContext(Dispatchers.Default) { tempoOfNative(samples, sampleRate) }

    // Subsonic / OpenSubsonic (subsonic::). Network, so suspend over private blocking bridges.
    private external fun subsonicPingNative(configJson: String): String
    private external fun subsonicFindNative(configJson: String, title: String, artistsJson: String, durationMs: Long): String

    /** The server's name and version as a JSON string, or the failure envelope. */
    actual suspend fun subsonicPing(configJson: String): String = io { subsonicPingNative(configJson) }
    /** The server's copy of a track (`{id, streamUrl, suffix, bitRate}`), `null`, or the failure envelope. */
    actual suspend fun subsonicFind(configJson: String, title: String, artistsJson: String, durationMs: Long): String =
        io { subsonicFindNative(configJson, title, artistsJson, durationMs) }

    // AutoEq (autoeq::). Search and profile touch the network; bands is pure arithmetic.
    private external fun autoEqSearchNative(query: String): String
    private external fun autoEqProfileNative(path: String): String
    private external fun autoEqBandsNative(peqText: String, n: Int): String

    actual suspend fun autoEqSearch(query: String): String = io { autoEqSearchNative(query) }
    actual suspend fun autoEqProfile(path: String): String = io { autoEqProfileNative(path) }
    /** Memory only: parses a parametric EQ and evaluates it at [n] bands. */
    actual fun autoEqBands(peqText: String, n: Int): String = autoEqBandsNative(peqText, n)

    private external fun topCsvNative(fromMs: Long, toMs: Long, kind: String): String

    /** The whole ranking of `[fromMs, toMs)` as CSV; [kind] is `tracks`, `artists` or `albums`. */
    actual suspend fun topCsv(fromMs: Long, toMs: Long, kind: String): String = io { topCsvNative(fromMs, toMs, kind) }

    // =====================================================================
    // CONTINUE LISTENING
    // =====================================================================
    //
    // Reads and writes stored state, so both are `suspend`.

    private external fun recordListeningNative(sessionJson: String): String

    /**
     * Records where playback is in a context (an album, a playlist, a radio), so Home can offer it
     * back.
     *
     * Anything not worth resuming — barely started, or finished — **removes** the entry rather than
     * being ignored: an album you completed should stop being offered, not freeze at its last
     * twenty seconds.
     */
    actual suspend fun recordListening(sessionJson: String): String =
        io { recordListeningNative(sessionJson) }

    private external fun listContinueListeningNative(): String

    /** The contexts to offer, newest first, as a JSON array. */
    actual suspend fun listContinueListening(): String = io { listContinueListeningNative() }

    private external fun forgetListeningNative(id: String): String

    /** Drops one context, or every one when [id] is empty. */
    actual suspend fun forgetListening(id: String): String = io { forgetListeningNative(id) }

    private external fun recordTrackPlaceNative(trackId: String, positionMs: Long, durationMs: Long): String

    /**
     * Keeps the place in a long track (4.9) — or drops it, once finished or barely started. The
     * rules (how long is long, what counts as finished) are the core's: `player::bookmark`.
     */
    actual suspend fun recordTrackPlace(trackId: String, positionMs: Long, durationMs: Long): String =
        io { recordTrackPlaceNative(trackId, positionMs, durationMs) }

    private external fun trackPlaceNative(trackId: String): Long

    /** Where to pick a long track up again, or -1 when there is no place to offer. */
    actual suspend fun trackPlace(trackId: String): Long = io { trackPlaceNative(trackId) }

    private external fun forgetTrackPlaceNative(trackId: String): String

    /** Forgets the place in a track, because the person chose to start it over. */
    actual suspend fun forgetTrackPlace(trackId: String): String = io { forgetTrackPlaceNative(trackId) }

    private external fun placesExportNative(): String

    /**
     * This device's places — "continue listening" and long tracks, with what was removed — as they
     * travel in the backup. A file on the device travels as its tags (`player::places`).
     */
    actual suspend fun placesExport(): String = io { placesExportNative() }

    private external fun placesMergeNative(a: String, b: String): String

    /** Two backups' places as one, newest per place. Memory only. */
    actual fun placesMerge(a: String, b: String): String = placesMergeNative(a, b)

    private external fun placesApplyNative(blockJson: String): String

    /**
     * Takes in a backup's places, written here in this device's ids; a place whose songs this
     * device does not have is left out. Answers `{sessions, bookmarks, skipped}`.
     */
    actual suspend fun placesApply(blockJson: String): String = io { placesApplyNative(blockJson) }
    // =====================================================================
    // LOCAL SEARCH (point J)
    // =====================================================================
    //
    // Pure and in-memory on the Rust side, so these are plain — no `suspend`, no `Dispatchers.IO`,
    // safe from the composition. That is the point: a search that hopped to another thread per
    // keystroke would arrive after the next keystroke.
    //
    // The split exists because sending a library across JNI on every character would be slower than
    // the `contains` this replaces. [searchIndex] pays the folding cost once, when a screen loads
    // its list; [searchQuery] then sends only the query.

    /**
     * Hands a list over to be folded and kept under [name].
     *
     * [itemsJson] is `[{"id":"…","fields":["name","artist",…]}]` with the fields in **importance
     * order** — `fields[0]` outranks `fields[1]` in the results.
     */
    actual external fun searchIndexNative(name: String, itemsJson: String): String

    /**
     * Matching ids from a named index, best first, as a JSON array.
     *
     * [limit] of 0 means all of them. An empty [query] returns the list in its original order: an
     * empty search box is not a filter. An unknown [name] returns `[]`.
     */
    actual external fun searchQueryNative(name: String, query: String, limit: Int): String

    /** Drops a named index, for a screen that is going away. */
    actual external fun searchForgetNative(name: String): String

    // =====================================================================
    // MATCHING A SPOTIFY TRACK TO A LOCAL FILE
    // =====================================================================
    //
    // Pure and in-memory on the Rust side, so both are plain — no `suspend`, no `Dispatchers.IO`.
    //
    // Split the same way local search is, and for the same reason: a lookup runs over the whole
    // local library, so sending one track per candidate would be slower than the Kotlin this
    // replaces. [indexLocalTracksNative] pays the folding cost once; [findLocalMatchNative] then
    // sends only the track being looked up. Use [LocalMatcher], not these.

    /**
     * Hands the local library over to be folded and kept, replacing whatever was there.
     *
     * [itemsJson] is `[{"id":…,"name":…,"artists":[…],"isrc":…,"durationMs":…}]`.
     */
    actual external fun indexLocalTracksNative(itemsJson: String): String

    /**
     * The id of the local file that is this track, as `{"id":…}`, or `{}`.
     *
     * `{}` means both "nothing matches" and "nothing registered" — the same answer to the caller.
     */
    actual external fun findLocalMatchNative(trackJson: String): String

    /** Whether a lyrics site's song is the one playing, as `{"match":…}`. Pure, in memory. */
    actual external fun lyricsMatchNative(wantedJson: String, foundJson: String): String

    // =====================================================================
    // ALREADY LISTENED (point I)
    // =====================================================================
    //
    // Reads and writes stored state, so all three are `suspend`.

    private external fun markListenedNative(
        contextId: String,
        queueJson: String,
        trackId: String
    ): String

    /**
     * Marks a track as listened within a context.
     *
     * [queueJson] is the context's current track ids in order, and it is passed **every time** on
     * purpose: the marks are stored as a bitfield indexed by position, and handing over the current
     * order is what lets it realign when a playlist has been edited underneath.
     */
    actual suspend fun markListened(contextId: String, queueJson: String, trackId: String): String =
        io { markListenedNative(contextId, queueJson, trackId) }

    private external fun listenedStateNative(contextId: String, queueJson: String): String

    /** One boolean per position in the queue, as a JSON array. */
    actual suspend fun listenedState(contextId: String, queueJson: String): String =
        io { listenedStateNative(contextId, queueJson) }

    private external fun forgetListenedNative(contextId: String): String

    /** Drops one context's marks, or every one when [contextId] is empty. */
    actual suspend fun forgetListened(contextId: String): String = io { forgetListenedNative(contextId) }

    // =====================================================================
    // DATA EXPORT (point L)
    // =====================================================================

    private external fun exportDataNative(producedBy: String): String

    /**
     * The whole export document as pretty-printed JSON text.
     *
     * Never carries a credential — no Spotify session, no ARL. That is a decision with a test
     * behind it in `export::redacted`, not a side effect of what happens to be stored.
     */
    actual suspend fun exportData(producedBy: String): String = io { exportDataNative(producedBy) }

    private external fun restoreDataNative(json: String): String

    /**
     * Restores a document produced by [exportData]. **Replaces rather than merges.**
     *
     * @return `{"success":true,"restored":[…],"skipped":[…]}` or `{"success":false,"error":"…"}`.
     *   `skipped` names keys the file carried that this build does not know — which is how someone
     *   finds out they restored an export from a newer version.
     */
    actual suspend fun restoreData(json: String): String = io { restoreDataNative(json) }

    // =====================================================================
    // RELEASE CALENDAR (point K)
    // =====================================================================

    /**
     * Places releases on the calendar and sorts them newest first, undated last.
     *
     * [entriesJson] is `[{"id":"…","release_date":"…","release_date_precision":"…"}]`.
     * Pure and in-memory, so plain rather than `suspend`.
     *
     * The clock is passed in rather than read inside, which is what makes the bucketing testable —
     * and the reason this is in the core at all is that Spotify dates come in three precisions and
     * treating `"1975"` as the 1st of January is exactly the bug nobody notices.
     *
     * @return `[{"id":"…","bucket":"this_week","day":19889}]`
     */
    actual external fun arrangeReleasesNative(entriesJson: String, nowMs: Long): String

    // =====================================================================
    // THE PLAYER REDUCER (point H)
    // =====================================================================

    /**
     * Applies one action to the player state and says what follows from it.
     *
     * Pure and in-memory — no storage, no network — so it is plain and safe from the main thread,
     * which it has to be: this runs on a button press.
     *
     * What crosses is ids and a verb. The `FullTrack` objects, ExoPlayer, the notification and the
     * queue the user built by hand all stay on this side; what moves is the *decision* — what
     * "next" means with repeat on, what "previous" means twenty seconds in, and where the index
     * lands. Those had two implementations that were free to disagree, and now have one.
     *
     * @param stateJson a `PlayerState`: `{"queue":[…],"index":0,"position_ms":0,"repeat":"off","shuffle":false}`
     * @param actionJson `{"type":"next"}`, `{"type":"previous"}`, `{"type":"track_ended"}`,
     *   `{"type":"seek","ms":…}`, `{"type":"tick","ms":…}`, `{"type":"set_repeat","repeat":"one"}`,
     *   `{"type":"set_shuffle","on":true,"order":[…]}`, `{"type":"set_queue","tracks":[…],"start":0}`
     *   or `{"type":"clear"}`
     * @return `{"state":{…},"effects":[{"type":"play","track":"…","positionMs":0}, …]}`.
     *   An unreadable action returns the state untouched and no effects.
     */
    actual external fun playerReduceNative(stateJson: String, actionJson: String): String

    // =====================================================================
    // CASTING (E16)
    // =====================================================================
    //
    // The only place the local server stops being loopback-only. Why, and the four layers that make
    // it defensible, are in `core_engine/src/server/lan.rs` and `docs/16-casting.md`.

    /**
     * Opens the local server to one interface, answering one device.
     *
     * [bindTo] is this phone's address on the wifi. It must **never** be `0.0.0.0` — the core
     * refuses it, and that refusal exists so the mistake E11 was about cannot be made twice.
     * [device] is the only peer that gets an answer; anything else is dropped before a byte of its
     * request is read.
     *
     * Binds a socket, so this is blocking — call it off the main thread.
     *
     * @return `{"success":true,"port":41234}` or `{"success":false,"error":"…"}`
     */
    actual external fun openCastListenerNative(bindTo: String, device: String): String

    /**
     * Ends the cast session.
     *
     * Takes effect immediately: the allow-check reads the same state, so even a connection accepted
     * a moment earlier stops being answered. Pure and in-memory.
     */
    actual external fun closeCastListenerNative(): String

    /**
     * The URL to hand the cast device for an already-registered handle, or `{}` when no session is
     * open. Same handle and same token as the loopback URL; only the host differs.
     */
    actual external fun registerLocalFileNative(path: String, mime: String): String
    actual external fun castUrlForNative(handle: String): String

    /**
     * The session as the **core** sees it — which is the only version that counts.
     *
     * @return `{"active":true,"boundTo":"…","port":N,"device":"…"}` or `{"active":false}`
     */
    actual external fun castSessionNative(): String


    // =====================================================================
    // YOUTUBE ENGINE
    // =====================================================================

    private external fun searchYouTubeNative(query: String): String

    /**
     * Searches YouTube Music through the InnerTube API.
     * @param query Example: "USUM71700966" or "Bohemian Rhapsody Queen".
     * @return JSON: a list of YouTubeTrack objects.
     */
    actual suspend fun searchYouTube(query: String): String = io { searchYouTubeNative(query) }

    private external fun getSpotifyLyricsNative(trackId: String): String

    /** Spotify's own lyrics for a track (needs a session). Answers `SpotifyLyrics` or a failure. */
    actual suspend fun getSpotifyLyrics(trackId: String): String = io { getSpotifyLyricsNative(trackId) }

    private external fun resolveInnertubeAudioNative(videoId: String, prefsJson: String): String

    /**
     * A YouTube video's audio stream from one `/youtubei/v1/player` request, no yt-dlp (4.1).
     * Answers an `InnertubeAudio` or the failure envelope.
     */
    actual suspend fun resolveInnertubeAudio(videoId: String, prefsJson: String): String =
        io { resolveInnertubeAudioNative(videoId, prefsJson) }

    private external fun resolveInnertubeVideoNative(videoId: String): String

    actual suspend fun resolveInnertubeVideo(videoId: String): String =
        io { resolveInnertubeVideoNative(videoId) }

    private external fun setInnertubeClientsNative(clientsJson: String): String

    /** Replaces the client table; `[]` restores the built-in one. */
    actual suspend fun setInnertubeClients(clientsJson: String): String = io { setInnertubeClientsNative(clientsJson) }

    private external fun forgetInnertubeVisitorNative(): String

    /** Drops the cached visitor id; the next resolve asks for a new one. Storage. */
    actual suspend fun forgetInnertubeVisitor(): String = io { forgetInnertubeVisitorNative() }

    private external fun resolveYouTubeIdNative(spotifyId: String, youtubeId: String): String

    /** Resolves a Spotify track id to a YouTube video id. Network. */
    actual suspend fun resolveYouTubeId(spotifyId: String, youtubeId: String): String =
        io { resolveYouTubeIdNative(spotifyId, youtubeId) }

    private external fun initCacheDirNative(cacheDir: String)

    /**
     * Points the resolver at its cache directory and loads the persisted
     * spotify-id to youtube-id matches. Reads a file, so it is not free.
     *
     * @param cacheDir absolute path; must be `filesDir`, not `cacheDir` — the matches are the
     *   user's own choices and the OS may clear the cache directory at any time.
     */
    actual suspend fun initCacheDir(cacheDir: String) = io { initCacheDirNative(cacheDir) }

    /** In memory. Makes a Spotify track matchable by the YouTube resolver. */
    actual external fun registerTrackMetadataNative(
        id: String,
        name: String,
        artistsJson: String,
        durationMs: Int,
        isrc: String
    )

    /** In memory, with the write to disk handed to a background task in Rust. */
    actual external fun setAlternativeTrackNative(spotifyId: String, youtubeId: String)

    /** In memory: reads the live match map. Empty string when there is no match. */
    actual external fun getAlternativeTrackNative(spotifyId: String): String

    /** In memory. Tells the engine what is queued so it can pre-buffer. */
    actual external fun updateQueueNative(trackIdsJson: String)


    // =====================================================================
    // LINKS
    // =====================================================================
    //
    // In memory and pure: parsing a link touches nothing but the string it is given, so these stay
    // plain. The deep-link handler runs on the main thread and has to.

    /**
     * Reads any link Rustify understands out of arbitrary text.
     *
     * @return `{"kind":"track","id":"…","token":"track:…","url":"…","scheme":"rustify://…"}`, or
     *   `{}` when the text is not one of ours. `{}` means "not ours", never "unsafe".
     */
    actual external fun parseLinkNative(text: String): String

    /** Wraps a link so tapping it opens Rustify. An empty [host] falls back to `rustify://`. */
    actual external fun wrapLinkNative(url: String, host: String): String

    /**
     * Recovers the link inside a wrapper URL, or `""` if it is not one.
     * [knownHostsJson] is a JSON array — checked, not trusted.
     */
    actual external fun unwrapLinkNative(url: String, knownHostsJson: String): String

    // ── Add-ons: installable audio backends ─────────────────────────────────────────────────
    //
    // A backend stops being "code plus a release" and becomes a URL. What an add-on is told about a
    // track is the whole of `AddonTrackQuery` and nothing else: no Spotify token, no cookie, no
    // account id ever reaches one.

    private external fun installAddonNative(url: String): String

    /**
     * Installs the add-on served at [url]. Fetches and validates its manifest first, so one that is
     * unreachable, served over plain http, pointing at a private address or badly described never
     * reaches the installed list.
     *
     * @return the add-on as JSON, or `{"success":false,"error":"..."}`.
     */
    actual suspend fun installAddon(url: String): String = io { installAddonNative(url) }

    private external fun listAddonsNative(): String

    /** The installed add-ons as a JSON array, in the order they are tried. Reads storage. */
    actual suspend fun listAddons(): String = io { listAddonsNative() }

    private external fun uninstallAddonNative(id: String): String

    actual suspend fun uninstallAddon(id: String): String = io { uninstallAddonNative(id) }

    private external fun setAddonEnabledNative(id: String, enabled: Boolean): String

    /** Turns an add-on off without losing the installation. */
    actual suspend fun setAddonEnabled(id: String, enabled: Boolean): String =
        io { setAddonEnabledNative(id, enabled) }

    private external fun reorderAddonsNative(idsJson: String): String

    /** Reorders the fallback chain. [idsJson] is a JSON array of add-on ids. */
    actual suspend fun reorderAddons(idsJson: String): String = io { reorderAddonsNative(idsJson) }

    private external fun resolveViaAddonNative(addonId: String, queryJson: String): String

    /**
     * Asks one add-on to resolve a track.
     *
     * @return the answer as JSON, `{}` when the add-on does not have this track — a normal outcome
     *   meaning "move on to the next provider" — or `{"success":false,...}` on failure.
     */
    actual suspend fun resolveViaAddon(addonId: String, queryJson: String): String =
        io { resolveViaAddonNative(addonId, queryJson) }

    // ── Local streaming server and the stream cache ─────────────────────────────────────────
    //
    // Lets Media3 play an ordinary http:// URL instead of needing a custom DataSource for the disk
    // cache and for decryption. The server binds 127.0.0.1 only, on an ephemeral port, and every
    // request carries a per-process token: on Android any installed app can reach localhost, so
    // binding to loopback is necessary and nowhere near sufficient.

    private external fun startLocalServerNative(): String

    /**
     * Starts the loopback streaming server, or returns the one already running.
     * @return `{"port":N,"token":"..."}`, or `{"success":false,"error":"..."}` on failure.
     */
    actual suspend fun startLocalServer(): String = io { startLocalServerNative() }

    private external fun registerLocalStreamNative(requestJson: String): String

    /**
     * Registers a track with the local server and asks for the URL to play.
     *
     * [requestJson] carries `upstreamUrl`, `cacheKey`, `cacheRoot`, and optionally `mime`,
     * `deezerSngId` and `ttlMs`. JSON rather than positional arguments because this signature has
     * already changed twice, and a changed JNI signature is a `NoSuchMethodError` at run time
     * rather than an error at build time.
     *
     * @return `{"status":"ready","url":"http://127.0.0.1:…"}` when the bytes are already on disk,
     *   `{"status":"notCached"}` when they are not — in which case **play the upstream URL**, which
     *   is what the app did before this server existed, while a background fill runs — or
     *   `{"status":"refused","reason":"…"}`.
     */
    actual suspend fun registerLocalStream(requestJson: String): String =
        io { registerLocalStreamNative(requestJson) }

    /** In memory. Drops a registration once the player is done with it. */
    actual external fun forgetLocalStreamNative(handle: String)

    private external fun streamCacheSizeNative(cacheRoot: String): Long

    /** Bytes the stream cache is currently using. Walks a directory. */
    actual suspend fun streamCacheSize(cacheRoot: String): Long = io { streamCacheSizeNative(cacheRoot) }

    private external fun clearStreamCacheNative(cacheRoot: String): Long

    /** Empties the stream cache and returns the bytes freed. */
    actual suspend fun clearStreamCache(cacheRoot: String): Long = io { clearStreamCacheNative(cacheRoot) }

    /** In memory. Sets the Accept-Language header the Spotify client presents. */
    actual external fun setLanguageNative(langCode: String)

    // =====================================================================
    // SPOTIFY — AUTHENTICATION
    // =====================================================================

    private external fun loginSpotifyNative(spDcCookie: String): String

    /**
     * Authenticates with the intercepted session cookie, running the full TOTP token flow.
     * @return `{"success":true,"user":{...}}` or `{"success":false,"error":"..."}`.
     */
    actual suspend fun loginSpotify(spDcCookie: String): String = io { loginSpotifyNative(spDcCookie) }

    /** In memory. Clears the session, both the token and the cookie behind it. */
    actual external fun logoutSpotifyNative()

    private external fun refreshSpotifyTokenNative(): String

    /** Refreshes the access token from the stored cookie. */
    actual suspend fun refreshSpotifyToken(): String = io { refreshSpotifyTokenNative() }

    /**
     * In memory: one `Option` read behind a lock held for the length of a comparison.
     *
     * This one is worth a note. It used to be able to block for as long as a token refresh took,
     * because the engine held a process-wide write lock across the network call — and it is called
     * from the main thread at start-up. That is fixed on the Rust side (see `SPOTIFY_CLIENT`), not
     * by moving this call, which is why it is still allowed to be plain.
     */
    actual external fun isSpotifyAuthenticatedNative(): Boolean

    private external fun restoreSpotifySessionNative(
        spDcCookie: String,
        accessToken: String,
        expirationMs: Long
    ): String

    /**
     * Restores a previous session from a saved cookie and cached token.
     *
     * Free when the cached token is still live — no request at all — and a full login when it is
     * not, which is why it is `suspend` either way.
     */
    actual suspend fun restoreSpotifySession(
        spDcCookie: String,
        accessToken: String,
        expirationMs: Long
    ): String = io { restoreSpotifySessionNative(spDcCookie, accessToken, expirationMs) }

    // =====================================================================
    // SPOTIFY — USER / LIBRARY
    // =====================================================================

    private external fun getSpotifyMeNative(): String

    actual suspend fun getSpotifyMe(): String = io { getSpotifyMeNative() }

    private external fun getSpotifySavedTracksNative(limit: Int, offset: Int): String

    /** The user's liked songs. `limit` maxes out at 50. */
    actual suspend fun getSpotifySavedTracks(limit: Int, offset: Int): String =
        io { getSpotifySavedTracksNative(limit, offset) }

    private external fun getSpotifySavedAlbumsNative(limit: Int, offset: Int): String

    actual suspend fun getSpotifySavedAlbums(limit: Int, offset: Int): String =
        io { getSpotifySavedAlbumsNative(limit, offset) }

    private external fun getSpotifySavedPlaylistsNative(limit: Int, offset: Int): String

    actual suspend fun getSpotifySavedPlaylists(limit: Int, offset: Int): String =
        io { getSpotifySavedPlaylistsNative(limit, offset) }

    private external fun getSpotifyFollowedArtistsNative(limit: Int, offset: Int): String

    actual suspend fun getSpotifyFollowedArtists(limit: Int, offset: Int): String =
        io { getSpotifyFollowedArtistsNative(limit, offset) }

    // =====================================================================
    // SPOTIFY — ALBUMS
    // =====================================================================

    private external fun getSpotifyAlbumNative(albumId: String): String

    actual suspend fun getSpotifyAlbum(albumId: String): String = io { getSpotifyAlbumNative(albumId) }

    private external fun getSpotifyAlbumTracksNative(
        albumId: String,
        limit: Int,
        offset: Int
    ): String

    actual suspend fun getSpotifyAlbumTracks(albumId: String, limit: Int, offset: Int): String =
        io { getSpotifyAlbumTracksNative(albumId, limit, offset) }

    private external fun getSpotifyNewReleasesNative(limit: Int, offset: Int): String

    actual suspend fun getSpotifyNewReleases(limit: Int, offset: Int): String =
        io { getSpotifyNewReleasesNative(limit, offset) }

    private external fun saveSpotifyAlbumsNative(idsJson: String): String

    actual suspend fun saveSpotifyAlbums(idsJson: String): String = io { saveSpotifyAlbumsNative(idsJson) }

    private external fun unsaveSpotifyAlbumsNative(idsJson: String): String

    actual suspend fun unsaveSpotifyAlbums(idsJson: String): String =
        io { unsaveSpotifyAlbumsNative(idsJson) }

    // =====================================================================
    // SPOTIFY — ARTISTS
    // =====================================================================

    private external fun getSpotifyArtistNative(artistId: String): String

    actual suspend fun getSpotifyArtist(artistId: String): String = io { getSpotifyArtistNative(artistId) }

    private external fun getSpotifyArtistTopTracksNative(
        artistId: String,
        limit: Int,
        offset: Int
    ): String

    actual suspend fun getSpotifyArtistTopTracks(artistId: String, limit: Int, offset: Int): String =
        io { getSpotifyArtistTopTracksNative(artistId, limit, offset) }

    private external fun getSpotifyArtistAlbumsNative(
        artistId: String,
        limit: Int,
        offset: Int
    ): String

    actual suspend fun getSpotifyArtistAlbums(artistId: String, limit: Int, offset: Int): String =
        io { getSpotifyArtistAlbumsNative(artistId, limit, offset) }

    private external fun getSpotifyRelatedArtistsNative(
        artistId: String,
        limit: Int,
        offset: Int
    ): String

    actual suspend fun getSpotifyRelatedArtists(artistId: String, limit: Int, offset: Int): String =
        io { getSpotifyRelatedArtistsNative(artistId, limit, offset) }

    private external fun followSpotifyArtistsNative(idsJson: String): String

    actual suspend fun followSpotifyArtists(idsJson: String): String =
        io { followSpotifyArtistsNative(idsJson) }

    private external fun unfollowSpotifyArtistsNative(idsJson: String): String

    actual suspend fun unfollowSpotifyArtists(idsJson: String): String =
        io { unfollowSpotifyArtistsNative(idsJson) }

    // =====================================================================
    // SPOTIFY — PLAYLISTS
    // =====================================================================

    private external fun getSpotifyPlaylistNative(playlistId: String): String

    actual suspend fun getSpotifyPlaylist(playlistId: String): String =
        io { getSpotifyPlaylistNative(playlistId) }

    private external fun getSpotifyPlaylistTracksNative(
        playlistId: String,
        limit: Int,
        offset: Int
    ): String

    actual suspend fun getSpotifyPlaylistTracks(playlistId: String, limit: Int, offset: Int): String =
        io { getSpotifyPlaylistTracksNative(playlistId, limit, offset) }

    private external fun createSpotifyPlaylistNative(
        userId: String,
        name: String,
        description: String,
        isPublic: Boolean
    ): String

    actual suspend fun createSpotifyPlaylist(
        userId: String,
        name: String,
        description: String,
        isPublic: Boolean
    ): String = io { createSpotifyPlaylistNative(userId, name, description, isPublic) }

    private external fun updateSpotifyPlaylistNative(
        playlistId: String,
        name: String,
        description: String
    ): String

    /** Empty [name] or [description] means "leave that one alone". */
    actual suspend fun updateSpotifyPlaylist(
        playlistId: String,
        name: String,
        description: String
    ): String = io { updateSpotifyPlaylistNative(playlistId, name, description) }

    private external fun addTracksToPlaylistNative(
        playlistId: String,
        trackIdsJson: String,
        position: Int
    ): String

    /** [position] of -1 appends. */
    actual suspend fun addTracksToPlaylist(
        playlistId: String,
        trackIdsJson: String,
        position: Int
    ): String = io { addTracksToPlaylistNative(playlistId, trackIdsJson, position) }

    private external fun removeTracksFromPlaylistNative(
        playlistId: String,
        trackIdsJson: String
    ): String

    actual suspend fun removeTracksFromPlaylist(playlistId: String, trackIdsJson: String): String =
        io { removeTracksFromPlaylistNative(playlistId, trackIdsJson) }

    private external fun followPlaylistNative(playlistId: String): String

    actual suspend fun followPlaylist(playlistId: String): String = io { followPlaylistNative(playlistId) }

    private external fun unfollowPlaylistNative(playlistId: String): String

    actual suspend fun unfollowPlaylist(playlistId: String): String =
        io { unfollowPlaylistNative(playlistId) }

    // =====================================================================
    // SPOTIFY — TRACKS
    // =====================================================================

    private external fun getSpotifyTrackNative(trackId: String): String

    actual suspend fun getSpotifyTrack(trackId: String): String = io { getSpotifyTrackNative(trackId) }

    private external fun saveSpotifyTracksNative(idsJson: String): String

    actual suspend fun saveSpotifyTracks(idsJson: String): String = io { saveSpotifyTracksNative(idsJson) }

    private external fun unsaveSpotifyTracksNative(idsJson: String): String

    actual suspend fun unsaveSpotifyTracks(idsJson: String): String =
        io { unsaveSpotifyTracksNative(idsJson) }

    private external fun getSpotifyTrackRadioNative(trackId: String): String

    /** Builds a "radio" for a track by finding a matching radio playlist. */
    actual suspend fun getSpotifyTrackRadio(trackId: String): String =
        io { getSpotifyTrackRadioNative(trackId) }

    private external fun getArtistAboutNative(artistId: String): String

    /** Biography, listeners, top cities and concerts of an artist (4.7). Answers `ArtistAbout`. */
    actual suspend fun getArtistAbout(artistId: String): String = io { getArtistAboutNative(artistId) }

    private external fun getTrackCreditsNative(trackId: String): String

    /** Who made a track, grouped by role (4.6). No session needed. Answers `TrackCredits`. */
    actual suspend fun getTrackCredits(trackId: String): String = io { getTrackCreditsNative(trackId) }

    private external fun extendPlaylistNative(playlistId: String, skipJson: String, count: Int): String

    /** Tracks that fit a playlist and are not in it (4.6). No session needed. Answers `List<FullTrack>`. */
    actual suspend fun extendPlaylist(playlistId: String, skipJson: String, count: Int): String =
        io { extendPlaylistNative(playlistId, skipJson, count) }

    private external fun getSpotifyCanvasNative(trackUri: String): String

    /**
     * The Spotify Canvas — the short looping mp4 behind the cover art. Accepts a track id or a
     * full `spotify:track:<id>` URI.
     *
     * @return `{"url":"<mp4>"}`, `{"url":null}` when the track has no canvas, or
     *   `{"success":false,"error":"..."}`.
     */
    actual suspend fun getSpotifyCanvas(trackUri: String): String = io { getSpotifyCanvasNative(trackUri) }

    // =====================================================================
    // SPOTIFY — SEARCH
    // =====================================================================

    private external fun searchSpotifyNative(
        query: String,
        searchType: String,
        limit: Int,
        offset: Int
    ): String

    /**
     * @param searchType one of "all", "tracks", "albums", "artists", "playlists".
     * @return NormalizedSearchResults for "all", a PaginatedResponse otherwise.
     */
    actual suspend fun searchSpotify(query: String, searchType: String, limit: Int, offset: Int): String =
        io { searchSpotifyNative(query, searchType, limit, offset) }

    // =====================================================================
    // SPOTIFY — BROWSE
    // =====================================================================

    private external fun getSpotifyBrowseNative(limit: Int): String

    actual suspend fun getSpotifyBrowse(limit: Int): String = io { getSpotifyBrowseNative(limit) }

    private external fun initSpotifyCacheDirNative(cacheDir: String)

    /** Points the Spotify client at its cache directory and reads the cached GQL hashes off disk. */
    actual suspend fun initSpotifyCacheDir(cacheDir: String) = io { initSpotifyCacheDirNative(cacheDir) }

    /** Returns immediately: the scrape itself runs on the Rust runtime. */
    actual external fun warmupSpotifyHashesNative()

    /**
     * In memory: a snapshot of the GQL operation-name to sha256 map.
     * Example: `{"libraryV3":"2de10199b244...","fetchLibraryTracks":"087278b20b74..."}`, or `{}`.
     */
    actual external fun getSpotifyHashesNative(): String

    // =====================================================================
    // YOUTUBE MUSIC
    // =====================================================================

    private external fun searchYtMusicNative(query: String): String

    actual suspend fun searchYtMusic(query: String): String = io { searchYtMusicNative(query) }

    private external fun getYtmAlbumNative(browseId: String): String

    actual suspend fun getYtmAlbum(browseId: String): String = io { getYtmAlbumNative(browseId) }

    private external fun getYtmArtistNative(channelId: String): String

    actual suspend fun getYtmArtist(channelId: String): String = io { getYtmArtistNative(channelId) }

    private external fun getYtmPlaylistNative(playlistId: String): String

    actual suspend fun getYtmPlaylist(playlistId: String): String = io { getYtmPlaylistNative(playlistId) }

    private external fun getYtmHomeNative(seedsJson: String): String

    actual suspend fun getYtmHome(seedsJson: String): String = io { getYtmHomeNative(seedsJson) }

    private external fun getYtmGenreNative(genreId: String): String

    actual suspend fun getYtmGenre(genreId: String): String = io { getYtmGenreNative(genreId) }

    // =====================================================================
    // ADBLOCK — network filtering for the in-app Spotify Web Player
    // =====================================================================

    /**
     * Compiles filter lists (uBlock Origin / EasyList syntax) into the blocking engine.
     *
     * Plain rather than `suspend` because it touches nothing outside memory — but it is CPU-heavy
     * enough to matter, and its one caller already runs it on `Dispatchers.IO`.
     */
    external fun adblockLoadRulesNative(rules: String): Boolean

    /**
     * Should this request be blocked?
     *
     * Called once per WebView request from the WebView's own thread, so it is deliberately **not**
     * `suspend`: it has to answer synchronously or the page waits. Every failure path answers false,
     * so a filtering problem can never break the page.
     *
     * @param resourceType adblock-rust vocabulary: "script", "image", "xmlhttprequest", "media"…
     */
    external fun adblockMatchesNative(url: String, sourceUrl: String, resourceType: String): Boolean

    /** True once a filter list has been compiled. */
    external fun adblockIsReadyNative(): Boolean

    // --- Audio lab (4.7.1). CPU only, no I/O: plain calls, but keep them off the main thread. ---

    /**
     * One frame of mono PCM (length a power of two, ≥ 64) → [bands] dB values, then RMS and peak.
     * Empty on unusable input. [kernel] is an id from [dspInfoNative], or "" for the best one.
     */
    actual external fun dspAnalyzeNative(samples: FloatArray, sampleRate: Int, bands: Int, kernel: String): FloatArray?

    /** `{"features":[…],"kernels":[{"id","name"}],"best":"…"}` — the CPU's ARM extensions and kernels. */
    actual external fun dspInfoNative(): String

    /** `[{"id","name","ns"}]` — nanoseconds per [n]-sample frame for each kernel, [iterations] runs. */
    actual external fun dspBenchNative(n: Int, iterations: Int): String

    /**
     * Pushes one frame into the key and mel analysis: `[columns, key, r, chroma×12, columns×52 mel dB]`.
     * `columns` is 0 or 16 (a batch went through the matrix product); `key` 0–11 major on C…B, 12–23
     * minor, -1 for none yet. [reset] starts over. Empty on unusable input.
     */
    actual external fun dspTonalNative(samples: FloatArray, sampleRate: Int, reset: Boolean): FloatArray?

    /** `[{"id","name","ns"}]` — nanoseconds per 64×k by k×16 matrix product, k = [n] / 2. */
    actual external fun dspMatBenchNative(n: Int, iterations: Int): String

    // --- A song's loudness, decoded by Android and measured by the core. Memory and CPU: off the main thread. ---

    private external fun loudnessStartNative(sampleRate: Int, channels: Int): Int
    private external fun loudnessPushNative(id: Int, samples: FloatArray, n: Int)
    private external fun loudnessEndNative(id: Int): String

    /** One song being measured (`audio::loudness`). [end] always, or the core keeps it. */
    class LoudnessMeter(sampleRate: Int, channels: Int) {
        private val id = loudnessStartNative(sampleRate, channels)

        /** The first [n] of [samples], interleaved, -1..1. */
        fun push(samples: FloatArray, n: Int) = loudnessPushNative(id, samples, n)

        /** `{"trackGainDb":…,"trackPeak":…}`, or `null` for silence. */
        fun end(): String = loudnessEndNative(id)
    }

    /** `{"sampleRate":44100,"samples":[...]}` — latest [n] mono samples from audio output. */
    actual external fun engineTapNative(n: Int): String

    /** Releases the compiled engine (frees its memory when the web player closes). */
    external fun adblockClearNative()

    private external fun decodeToWavNative(srcPath: String, dstPath: String): Boolean

    actual suspend fun decodeToWav(srcPath: String, dstPath: String): Boolean =
        io { decodeToWavNative(srcPath, dstPath) }
}
