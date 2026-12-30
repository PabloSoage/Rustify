/*
 * rustify.h — the C ABI of core_engine (src/ffi.rs), for callers that are not a JVM: iOS through
 * Kotlin/Native cinterop (shared/src/nativeInterop/cinterop/rustify.def) or Swift.
 *
 * Built with the `c-api` feature (plus `desktop-audio` for the engine* methods and `secure-store`
 * for the secret* ones), as a static library: see tools/ios/build-core.sh.
 *
 * Every function that returns a string allocates it; hand it back to rustify_free. Answers are the
 * JSON every platform gets from the core's dispatcher (src/dispatch.rs), read by the Kotlin decoders
 * in bridge/SpotifyModels.kt. A failure is
 * {"success":false,"error":"…","kind":"auth|rateLimited|transient|permanent"}.
 *
 * Blocking: a method that reaches the network blocks the calling thread until it answers. Call it from a background queue, never the main thread.
 */
#ifndef RUSTIFY_H
#define RUSTIFY_H

#ifdef __cplusplus
extern "C" {
#endif

/*
 * Calls `method` with `args_json` (a JSON object; NULL reads as {}). The methods and their
 * arguments, in camelCase:
 *
 *   initCacheDir {dir}                 initSpotifyCacheDir {dir}          setLanguage {lang}
 *   parseLink {text}                   wrapLink {url, host}               unwrapLink {url, knownHosts}
 *   searchIndex {name, items}          searchQuery {name, query, limit}   searchForget {name}
 *   indexLocalTracks {items}           findLocalMatch {track}             lyricsMatch {wanted, found}
 *   playerReduce {state, action}       arrangeReleases {entries, nowMs}
 *   recordListening {session}          listContinueListening {}           forgetListening {id}
 *   recordTrackPlace {trackId, positionMs, durationMs}  trackPlace {trackId}  forgetTrackPlace {trackId}
 *   placesExport {}  placesMerge {a, b}  placesApply {block}   (blocks are JSON objects, player::places)
 *   markListened {contextId, queue, trackId}  listenedState {contextId, queue}  forgetListened {contextId}
 *   recordPlay {event}  importPlayHistory {history}  allPlays {}
 *   playStats {fromMs, toMs, zone}     topCsv {fromMs, toMs, kind}
 *   exportData {producedBy}            restoreData {json}
 *   listenBrainzSubmit {token, listen}  listenBrainzPlayingNow {token, listen}  listenBrainzValidate {token}
 *   lastFmLogin {apiKey, secret, user, password}
 *   lastFmSubmit {credentials, listen}  lastFmNowPlaying {credentials, listen}
 *   readReplayGain {path}  readEmbeddedLyrics {path}  bpmAnalyze {path}  tempoOf {samples, sampleRate}
 *   readTags {path}  readCover {path}  writeTags {path, tags}
 *   autoEqSearch {query}   autoEqProfile {path}  autoEqBands {peqText, n}
 *   subsonicPing {config}  subsonicFind {config, title, artists, durationMs}
 *   loginSpotify {spDc}                restoreSpotifySession {spDc, accessToken, expiration}
 *   refreshSpotifyToken {}             isSpotifyAuthenticated {}          logoutSpotify {}
 *   warmupSpotifyHashes {}             getSpotifyHashes {}                getSpotifyMe {}
 *   getSpotifySavedTracks {limit, offset}     getSpotifySavedAlbums {limit, offset}
 *   getSpotifySavedPlaylists {limit, offset}  getSpotifyFollowedArtists {limit, offset}
 *   searchSpotify {query, type, limit, offset}                getSpotifyBrowse {limit}
 *   getSpotifyAlbum {id}               getSpotifyAlbumTracks {id, limit, offset}
 *   getSpotifyNewReleases {limit, offset}     saveSpotifyAlbums {ids}  unsaveSpotifyAlbums {ids}
 *   getSpotifyArtist {id}              getSpotifyArtistTopTracks {id, limit, offset}
 *   getSpotifyArtistAlbums {id, limit, offset}  getSpotifyRelatedArtists {id, limit, offset}
 *   followSpotifyArtists {ids}         unfollowSpotifyArtists {ids}       getArtistAbout {id}
 *   getSpotifyPlaylist {id}            getSpotifyPlaylistTracks {id, limit, offset}
 *   createSpotifyPlaylist {userId, name, description, public}
 *   updateSpotifyPlaylist {id, name, description}
 *   addTracksToPlaylist {id, trackIds, position}   removeTracksFromPlaylist {id, trackIds}
 *   movePlaylistItems {id, uids, to}   removePlaylistItems {id, uids}   playlistAccess {id}
 *   libraryFolders {}
 *   setPlaylistAccess {id, access}     playlistInvitation {id}          acceptPlaylistInvitation {id, token}
 *   playlistMembers {id}               removePlaylistMember {id, userId}
 *   followPlaylist {id}                unfollowPlaylist {id}              extendPlaylist {id, skip, count}
 *   getSpotifyTrack {id}               saveSpotifyTracks {ids}            unsaveSpotifyTracks {ids}
 *   getSpotifyTrackRadio {id}          getSpotifyLyrics {id}              getTrackCredits {id}
 *   getSpotifyTrackAnalysis {id}
 *   getFollowedListening {}
 *   getSpotifyCanvas {uri}
 *
 * The Spotify writes (save*, unsave*, follow*, unfollow*, updateSpotifyPlaylist, addTracksToPlaylist,
 * removeTracksFromPlaylist) and refreshSpotifyToken answer {"success":…,"error":…} without a kind.
 *
 *   searchYtMusic {query}              getYtmAlbum {id}  getYtmArtist {id}  getYtmPlaylist {id}
 *   getYtmHome {seeds: [videoId]}      getYtmGenre {id}
 *   searchYouTube {query}              resolveInnertubeAudio {videoId, prefs}
 *   resolveInnertubeVideo {videoId}
 *   setInnertubeClients {clients}  forgetInnertubeVisitor {}
 *   registerTrackMetadata {id, name, artists, durationMs, isrc}   resolveYouTubeId {spotifyId, youtubeId}
 *   setAlternativeTrack {spotifyId, youtubeId}  getAlternativeTrack {spotifyId}  updateQueue {trackIds}
 *   installAddon {url}  listAddons {}  uninstallAddon {id}  setAddonEnabled {id, enabled}
 *   reorderAddons {ids}  resolveViaAddon {addonId, query}
 *   jamNewCode {}  jamJoin {config}  jamPoll {timeoutMs}  jamPublishState {state}
 *   jamSend {command}  jamKick {id}  jamLeave {}
 *   startLocalServer {}  registerLocalStream {request}  registerLocalFile {path, mime}  forgetLocalStream {handle}
 *   streamCacheSize {cacheRoot}  clearStreamCache {cacheRoot}  streamCacheMost {cacheRoot, most}
 *   openCastListener {bindTo, device}  closeCastListener {}  castUrlFor {handle}  castSession {}
 *   engineStart {}  engineSend {command}  enginePoll {timeoutMs}  engineStop {}  engineOutputDevice {}  engineTap {n}
 *   decodeToWav {src, dst}
 *   secretGet {key}  secretSet {key, value}  secretRemove {key}
 *   romanize {lines: [string]}  furigana {lines: [string]}         listenAgain {zone, songs, shortcuts}
 *   spotifyRecentPlays {}  topGenres {artists: [{name, plays}], ask}
 *   backupKey {passphrase, copy}  backupSeal {key, text}  backupOpen {key, text}
 *   devicesNewKey {}  devicesJoin {config}  devicesPoll {timeoutMs}  devicesPublish {status}
 *   devicesSend {to, body}  devicesLeave {}  devicesPlace {key}
 *   connectJoin {config}  connectPoll {timeoutMs}  connectPublish {mine}  connectSend {to, body}  connectLeave {}
 *   friendsNewKey {}  friendsLink {config}  friendsReadLink {text}  codeRead {width, height, luma}  codeDraw {text}  matchCheck {id, name, artists, durationMs}  matchAgain {name, artists, durationMs, isrc}  friendsJoin {config}  friendsLeave {forget}
 *   friendsPoll {timeoutMs}  friendsState {}  friendsChat {id}  friendsDo {order}
 *   homeJoin {config}  homeState {state}  homePoll {timeoutMs}  homeLeave {forget}
 *   ytmTrack {id}
 *   ytmRadio {id}
 *   ytmSignIn {cookie}  ytmSignOut {}  ytmLibrary {}  ytmSyncHistory {zone}  ytmPlaylist {id}  ytmLike {videoId, liked}
 *   ytmCreatePlaylist {title, videoIds}  ytmAddToPlaylist {id, videoIds}
 *   nonMusic {id}  memories {most}  repeatedSongs {songs}
 *   smartPlaylist {rules, liked}  listeningCalendar {zone, days}
 *   listeningMoment {zone, most}  listeningDay {zone, day}  songStory {zone, name, artist}
 *   guessGame {}  tundle {zone}  tundlePlay {day, guess?, helped?}  tundleSuggest {text, among?}
 *   tundleOwn {heard}  tundleOwnPlay {song, tries, helped, options}
 *   accentOf {pixels}
 *   alarmNext {zone, minutes, days}
 *   lights {beat, cover, colour, playing, address}
 *   lightsHear {rate, samples}
 *   lightsDevices {address}
 *   discord {app, title, artist, album, cover, startedMs, durationMs}
 *   chromecasts {waitMs}
 *   chromecast {to, action, song, positionMs}
 *   addressFacing {address}
 *   playlistRead {text}
 *   playlistFind {song: {title, artists, album, durationMs, isrc}}
 *   playlistCsv {songs}
 *   openStream {service, title, artists, durationMs, isrc}
 *   recognize {samples, keep}
 *   recognized {retry}
 *   forgetSong {id}
 *   radioStations {name, tag, country}  radioTitle {url}  podcastSearch {text, country}
 *   bookSearch {text}  topCountries {artists: [{name, plays}], ask}  albumsSoon {names}
 *   podcastTop {country}  podcastShow {feed}  podcastLatest {}  follows {kind}
 *   follow {item, on}  episodeHeard {url, on}  opmlExport {}  opmlImport {text}
 *   feedsExport {}  feedsApply {feeds}  feedsMerge {a, b}
 *   songInsight {trackId}  songListen {trackId, path}  songMix {from, to}  songsFlow {trackIds, shape?, artists?}   (insight.rs)
 *   songGoesWith {trackId, most}              songsSound {trackIds}
 *   coresToSpare {}  (cores.rs)
 *   plugins {}  pluginLook {url?, file?}  pluginInstall {sha256}  pluginEnable {id, enabled}  pluginUninstall {id}
 *   pluginAsk {id, kind, song}  pluginDraw {id, width, height, moment}  pluginRest {id}
 *   songsForSteps {steps, most}  soundsTwins {}
 *   soundsKeep {songs}  soundsHere {ids}  soundsMissing {ids}  soundsMap {}   (sounds/)
 *   soundsEdit {text, songs, others, most, seed}  soundsKinds {songs}
 *   songsDescribe {trackIds, language, most}
 *   soundsWish {text, others, most, seed}  soundsSession {minutes, shape, first, others, seed}
 *   voiceState {dir, trackId}  voiceModel {dir}  voiceStart {dir, trackId, uri}  voiceStop {trackId}   (voice/)
 *   farListen {server, session, trackId, uri}  farVoice {server, session, dir, trackId, uri, parts?}   (far.rs)
 *   voiceForget {dir, trackId}  voiceTrim {dir, most}  voiceLevels {trackId}
 *   voicePart {dir, trackId, part}  mashup {dir, voice, base}
 *   djExport {format, name, songs}   (export/dj.rs)
 *   sessionStart {ask, uri}  sessionState {trackId}  sessionStop {}  chapters {trackId}  chaptersKeep {trackId, chapters}   (session.rs)
 *   chaptersFind {trackId, path}   (chapters.rs)
 *   noisePlay {sound, level}  noiseFile {dir, sound}  toneFile {dir, hz, db, ear}   (noise.rs)
 *   eqRead {text}   (autoeq.rs)          impulseRead {wav}   (convolve.rs)
 *   abxMake {dir, uri, atMs, take}   (abx.rs)    humFind {notes, stepMs, songs, most}   (hum.rs)
 *   scrobblesBring {from, user, key}  scrobblesState {}  scrobblesStop {}   (scrobble/past.rs)
 *   collectionRead {text}  recordSides {releaseId}  usualSetlist {artist, key}   (collection.rs)
 *   cueRead {text}  cueWrite {file, title, chapters}
 *   lyricsKeep {words: {trackId, title, artist, text}, lyrics}  lyricsKept {trackId}  lyricsFind {query, most}  lyricsLine {text, query}  lyricsWork {prefix, target}
 *   tasteWrite {name}  tasteBlend {text}   (blend.rs)
 *   davScan {door: {base, user, password}, excluded, known}  davLook {door}  davCover {door, path}  davOpen {door, path}   (dav.rs)
 *   giveMemoryBack {}   (memory.rs)
 *   setProxy {"address":"socks5://user:password@host:port"}   (proxy.rs; empty for none)
 *   tundleExport {}  tundleApply {games}  tundleMerge {a, b}
 *   dspInfo {}  dspBench {n, iterations}  dspMatBench {n, iterations}
 *   dspAnalyze {samples, sampleRate, bands, kernel}  dspTonal {samples, sampleRate, reset}
 *
 * Every answer is JSON: a bare string
 * (wrapLink, unwrapLink, resolveYouTubeId, getAlternativeTrack) is a JSON string, a long
 * (trackPlace, streamCacheSize, clearStreamCache) a number, a boolean (isSpotifyAuthenticated)
 * true or false, and nothing at all {"success":true}. Arguments the app holds as a string of
 * JSON (an id list, a session, a config) are passed as JSON values. engine* need the
 * `desktop-audio` feature and secret* the `secure-store` one; without it they answer a failure.
 *
 * The list is kept in step with dispatch::METHODS and request::METHODS by the tests in src/ffi.rs.
 */
char *rustify_call(const char *method, const char *args_json);

/* Releases a string returned by this library. NULL is ignored. */
void rustify_free(char *s);

/* The core's version, e.g. "5.0.0". Free it with rustify_free. */
char *rustify_version(void);

#ifdef __cplusplus
}
#endif

#endif /* RUSTIFY_H */
