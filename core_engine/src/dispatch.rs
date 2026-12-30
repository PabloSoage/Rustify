// core_engine/src/dispatch.rs
//
// The core's API: a method's name and its arguments as a JSON object, answered as JSON. Every platform
// comes in through here: Android and the desktop by JNI (`jni_bridge.rs`), iOS by the C ABI (`ffi.rs`),
// the web by `rustify-server`'s `/api/call`. So a method, its arguments and its answer are written once.
//
// Until 5.10 the JVM had a function of its own per method, a hundred and forty of them that said again
// what this file says.
//
// A failure is `{"success":false,"error":…,"kind":…}`. A method with nothing to answer answers
// `{"success":true}`; a bare string is a JSON string, a number a JSON number. The arguments of each are
// listed in `include/rustify.h`, which the tests in `ffi.rs` keep in step with [`METHODS`].
//
// A method blocks the thread that calls it. What calls from a main thread is `NativeEngine.kt`'s to rule:
// `suspend` for whatever touches the network or the disk.

use serde::Deserialize;
use serde_json::Value;

use crate::{
    addon, audio, autoeq, calendar, dsp, env, export, get_runtime, jam, links, listened, matcher, metrics,
    player, scrobble, search, serialize_result, server, spotify, subsonic, tempo, tonal, youtube,
};
use crate::spotify::client::SpotifyError;
use crate::spotify::playlist_edit::{Access, Place};

/// Answers `method` with its arguments as text. Text that is not JSON is refused: read as no arguments
/// at all, a write would go ahead with every one of them empty.
pub(crate) fn answer(method: &str, args: &str) -> String {
    match serde_json::from_str::<Value>(args) {
        Ok(args) => dispatch(method, &args),
        Err(e) => serialize_result::<(), _>(Err(format!("the arguments of {method} are not JSON: {e}"))),
    }
}

/// The argument `key` as a `T`, read in place: a library's worth of tracks is not copied to be read.
fn read<'a, T: Deserialize<'a>>(args: &'a Value, key: &str) -> Result<T, serde_json::Error> {
    T::deserialize(&args[key])
}

fn text(args: &Value, key: &str) -> String {
    match &args[key] {
        Value::String(s) => s.clone(),
        Value::Null => String::new(),
        other => other.to_string(),
    }
}

fn int(args: &Value, key: &str, default: i64) -> i64 {
    args[key].as_i64().unwrap_or(default)
}

fn flag(args: &Value, key: &str) -> bool {
    args[key].as_bool().unwrap_or(false)
}

/// A JSON array of strings, where the JNI twin takes the same array as a string of JSON.
fn strings(args: &Value, key: &str) -> Vec<String> {
    read(args, key).unwrap_or_default()
}

fn ok() -> String {
    r#"{"success":true}"#.to_string()
}

/// What the Spotify writes' JNI twins answer, built the way they build it: `{"success":true}` or
/// `{"success":false,"error":"…"}`, with no `kind`.
fn operation<T, E: std::fmt::Display>(result: Result<T, E>) -> String {
    let answer = spotify::models::OperationResult {
        success: result.is_ok(),
        error: result.err().map(|e| e.to_string()),
    };
    serde_json::to_string(&answer).unwrap_or_else(|_| r#"{"success": false}"#.to_string())
}

fn unknown(method: &str) -> String {
    serialize_result::<(), _>(Err(format!("unknown method: {method}")))
}

/// Every method this ABI answers, for the header's documentation and for the test that keeps the two
/// in step.
#[cfg(test)]
pub(crate) const METHODS: &[&str] = &[
    "initCacheDir",
    "initSpotifyCacheDir",
    "setLanguage",
    "parseLink",
    "wrapLink",
    "unwrapLink",
    "searchIndex",
    "searchQuery",
    "searchForget",
    "indexLocalTracks",
    "findLocalMatch",
    "lyricsMatch",
    "playerReduce",
    "arrangeReleases",
    "recordListening",
    "listContinueListening",
    "forgetListening",
    "recordTrackPlace",
    "trackPlace",
    "forgetTrackPlace",
    "placesExport",
    "placesMerge",
    "placesApply",
    "markListened",
    "listenedState",
    "forgetListened",
    "recordPlay",
    "importPlayHistory",
    "allPlays",
    "playStats",
    "topCsv",
    "exportData",
    "restoreData",
    "listenBrainzSubmit",
    "listenBrainzPlayingNow",
    "listenBrainzValidate",
    "lastFmLogin",
    "lastFmSubmit",
    "lastFmNowPlaying",
    "readReplayGain",
    "readEmbeddedLyrics",
    "readTags",
    "readCover",
    "writeTags",
    "bpmAnalyze",
    "tempoOf",
    "autoEqSearch",
    "autoEqProfile",
    "autoEqBands",
    "subsonicPing",
    "subsonicFind",
    "loginSpotify",
    "restoreSpotifySession",
    "refreshSpotifyToken",
    "isSpotifyAuthenticated",
    "logoutSpotify",
    "warmupSpotifyHashes",
    "getSpotifyHashes",
    "getSpotifyMe",
    "getSpotifySavedTracks",
    "getSpotifySavedAlbums",
    "getSpotifySavedPlaylists",
    "getSpotifyFollowedArtists",
    "searchSpotify",
    "getSpotifyBrowse",
    "getSpotifyAlbum",
    "getSpotifyAlbumTracks",
    "getSpotifyNewReleases",
    "saveSpotifyAlbums",
    "unsaveSpotifyAlbums",
    "getSpotifyArtist",
    "getSpotifyArtistTopTracks",
    "getSpotifyArtistAlbums",
    "getSpotifyRelatedArtists",
    "followSpotifyArtists",
    "unfollowSpotifyArtists",
    "getArtistAbout",
    "getSpotifyPlaylist",
    "getSpotifyPlaylistTracks",
    "createSpotifyPlaylist",
    "updateSpotifyPlaylist",
    "addTracksToPlaylist",
    "removeTracksFromPlaylist",
    "movePlaylistItems",
    "removePlaylistItems",
    "playlistAccess",
    "libraryFolders",
    "setPlaylistAccess",
    "playlistInvitation",
    "acceptPlaylistInvitation",
    "playlistMembers",
    "removePlaylistMember",
    "followPlaylist",
    "unfollowPlaylist",
    "extendPlaylist",
    "getSpotifyTrack",
    "saveSpotifyTracks",
    "unsaveSpotifyTracks",
    "getSpotifyTrackRadio",
    "getSpotifyTrackAnalysis",
    "getFollowedListening",
    "getSpotifyLyrics",
    "getTrackCredits",
    "getSpotifyCanvas",
    "searchYtMusic",
    "getYtmAlbum",
    "getYtmArtist",
    "getYtmPlaylist",
    "getYtmHome",
    "getYtmGenre",
    "searchYouTube",
    "resolveInnertubeAudio",
    "resolveInnertubeVideo",
    "setInnertubeClients",
    "forgetInnertubeVisitor",
    "registerTrackMetadata",
    "resolveYouTubeId",
    "setAlternativeTrack",
    "getAlternativeTrack",
    "updateQueue",
    "installAddon",
    "listAddons",
    "uninstallAddon",
    "setAddonEnabled",
    "reorderAddons",
    "resolveViaAddon",
    "jamNewCode",
    "jamJoin",
    "jamPoll",
    "jamPublishState",
    "jamSend",
    "jamKick",
    "jamLeave",
    "startLocalServer",
    "registerLocalStream",
    "registerLocalFile",
    "forgetLocalStream",
    "streamCacheSize",
    "clearStreamCache",
    "openCastListener",
    "closeCastListener",
    "castUrlFor",
    "castSession",
    "engineStart",
    "engineSend",
    "enginePoll",
    "engineStop",
    "engineOutputDevice",
    "engineTap",
    "secretGet",
    "secretSet",
    "secretRemove",
    "dspInfo",
    "dspBench",
    "dspMatBench",
    "dspAnalyze",
    "dspTonal",
    "decodeToWav",
];

/// Answers `method` with `args` (a JSON object).
pub(crate) fn dispatch(method: &str, args: &Value) -> String {
    let client = spotify::client::get_spotify_client;
    match method {
        "initCacheDir" => {
            let dir = text(args, "dir");
            youtube::server::init_cache_dir(&dir);
            env::android::init_storage_dir(&dir);
            get_runtime().block_on(youtube::server::init_mappings::<env::android::AndroidEnv>(&dir));
            ok()
        }
        "initSpotifyCacheDir" => {
            client().set_cache_dir(&text(args, "dir"));
            ok()
        }
        "setLanguage" => {
            client().set_accept_language(&text(args, "lang"));
            ok()
        }
        "parseLink" => match links::parse(&text(args, "text")) {
            None => "{}".to_string(),
            Some(target) => serde_json::json!({
                "kind": target.kind(),
                "id": target.id(),
                "token": target.deep_link_token(),
                "url": target.canonical_url(),
                "scheme": target.rustify_scheme(),
                "invitation": links::invitation(&text(args, "text")),
            })
            .to_string(),
        },
        // Answers the wrapped URL as a JSON string.
        "wrapLink" => {
            let host = text(args, "host");
            let wrapped = links::wrap(
                &text(args, "url"),
                if host.trim().is_empty() { None } else { Some(host.as_str()) },
            );
            Value::String(wrapped).to_string()
        }
        // Answers the inner URL as a JSON string, "" when it was not a wrapper.
        "unwrapLink" => {
            let hosts: Vec<String> =
                read(args, "knownHosts").unwrap_or_default();
            let refs: Vec<&str> = hosts.iter().map(String::as_str).collect();
            Value::String(links::unwrap_wrapper(&text(args, "url"), &refs).unwrap_or_default())
                .to_string()
        }
        "searchIndex" => {
            #[derive(serde::Deserialize)]
            struct Item {
                id: String,
                #[serde(default)]
                fields: Vec<String>,
            }
            match read::<Vec<Item>>(args, "items") {
                Err(e) => serde_json::json!({ "success": false, "error": e.to_string() }).to_string(),
                Ok(items) => {
                    let count = items.len();
                    let index =
                        search::Index::build(items.into_iter().map(|i| (i.id, i.fields)).collect());
                    search::put(&text(args, "name"), index);
                    serde_json::json!({ "success": true, "count": count }).to_string()
                }
            }
        }
        "searchQuery" => {
            let ids = search::query(
                &text(args, "name"),
                &text(args, "query"),
                int(args, "limit", 50).max(0) as usize,
            );
            serde_json::to_string(&ids).unwrap_or_else(|_| "[]".to_string())
        }
        "searchForget" => {
            search::forget(&text(args, "name"));
            ok()
        }

        // `items` is `[{id, name, artists, isrc, durationMs}]`.
        "indexLocalTracks" => {
            match read::<Vec<matcher::local::Candidate>>(args, "items") {
                Err(e) => serde_json::json!({ "success": false, "error": e.to_string() }).to_string(),
                Ok(items) => {
                    let count = matcher::local::put(&items);
                    serde_json::json!({ "success": true, "count": count }).to_string()
                }
            }
        }
        // `track` is a `matcher::local::Candidate`; `{"id":…}` or `{}`.
        "findLocalMatch" => {
            match read::<matcher::local::Candidate>(args, "track") {
                Err(e) => serde_json::json!({ "error": e.to_string() }).to_string(),
                Ok(track) => match matcher::local::find(&track) {
                    Some(id) => serde_json::json!({ "id": id }).to_string(),
                    None => "{}".to_string(),
                },
            }
        }

        // `wanted` and `found` are `matcher::local::Candidate`s; `{"match":…}`.
        "lyricsMatch" => lyrics_match_answer(
            read(args, "wanted").map_err(|e| e.to_string()),
            read(args, "found").map_err(|e| e.to_string()),
        ),
        "playerReduce" => {
            let mut state: player::PlayerState =
                read(args, "state").unwrap_or_default();
            let effects = match player::wire::player_action_from_json(&args["action"]) {
                Some(action) => player::reduce(&mut state, action),
                None => Vec::new(),
            };
            serde_json::json!({
                "state": state,
                "effects": effects.iter().map(player::wire::player_effect_to_json).collect::<Vec<_>>(),
            })
            .to_string()
        }

        // `entries` is `[{id, release_date, release_date_precision}]`.
        "arrangeReleases" => match read::<Vec<calendar::Entry>>(args, "entries") {
            Err(_) => "[]".to_string(),
            Ok(entries) => serde_json::to_string(&calendar::arrange(&entries, int(args, "nowMs", 0)))
                .unwrap_or_else(|_| "[]".to_string()),
        },

        // `session` is a `player::session::Session`.
        "recordListening" => match read::<player::session::Session>(args, "session") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(session) => serialize_result(
                get_runtime()
                    .block_on(player::session::record::<env::android::AndroidEnv>(session))
                    .map(|_| spotify::models::OperationResult {
                        success: true,
                        error: None,
                    }),
            ),
        },
        // Newest first.
        "listContinueListening" => {
            let sessions = get_runtime().block_on(player::session::list::<env::android::AndroidEnv>());
            serde_json::to_string(&sessions).unwrap_or_else(|_| "[]".to_string())
        }
        // An empty `id` forgets every context.
        "forgetListening" => {
            let id = text(args, "id");
            let outcome = get_runtime().block_on(async {
                if id.is_empty() {
                    player::session::clear::<env::android::AndroidEnv>().await
                } else {
                    player::session::forget::<env::android::AndroidEnv>(&id).await
                }
            });
            serialize_result(outcome.map(|_| ok_result()))
        }
        "recordTrackPlace" => serialize_result(
            get_runtime()
                .block_on(player::bookmark::record::<env::android::AndroidEnv>(
                    &text(args, "trackId"),
                    int(args, "positionMs", 0).max(0) as u64,
                    int(args, "durationMs", 0).max(0) as u64,
                ))
                .map(|_| ok_result()),
        ),
        // The place in ms as a JSON number, -1 when there is none to offer.
        "trackPlace" => get_runtime()
            .block_on(player::bookmark::get::<env::android::AndroidEnv>(&text(args, "trackId")))
            .map_or(-1, |place| place as i64)
            .to_string(),
        "forgetTrackPlace" => serialize_result(
            get_runtime()
                .block_on(player::bookmark::forget::<env::android::AndroidEnv>(&text(args, "trackId")))
                .map(|_| ok_result()),
        ),
        "placesExport" => {
            let block = get_runtime().block_on(player::places::export::<env::android::AndroidEnv>());
            serde_json::to_string(&block).unwrap_or_else(|_| "{}".to_string())
        }
        // `a` and `b` are blocks; one that does not parse is none.
        "placesMerge" => {
            let block = |key: &str| read(args, key).unwrap_or_default();
            let merged = player::places::merge(block("a"), block("b"));
            serde_json::to_string(&merged).unwrap_or_else(|_| "{}".to_string())
        }
        "placesApply" => match read::<player::places::Block>(args, "block") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(block) => serialize_result(
                get_runtime().block_on(player::places::apply::<env::android::AndroidEnv>(block)),
            ),
        },
        // `queue` is the context's track ids in order, sent every time.
        "markListened" => serialize_result(
            get_runtime()
                .block_on(listened::mark::<env::android::AndroidEnv>(
                    &text(args, "contextId"),
                    &strings(args, "queue"),
                    &text(args, "trackId"),
                ))
                .map(|_| ok_result()),
        ),
        // One boolean per position in `queue`.
        "listenedState" => {
            let marks = get_runtime().block_on(listened::state::<env::android::AndroidEnv>(
                &text(args, "contextId"),
                &strings(args, "queue"),
            ));
            serde_json::to_string(&marks).unwrap_or_else(|_| "[]".to_string())
        }
        // An empty `contextId` forgets every context's marks.
        "forgetListened" => {
            let context = text(args, "contextId");
            let outcome = get_runtime().block_on(async {
                if context.is_empty() {
                    listened::clear::<env::android::AndroidEnv>().await
                } else {
                    listened::forget::<env::android::AndroidEnv>(&context).await
                }
            });
            serialize_result(outcome.map(|_| ok_result()))
        }
        // `event` is a `metrics::Event`.
        "recordPlay" => match read::<metrics::Event>(args, "event") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(event) => serialize_result(
                get_runtime()
                    .block_on(metrics::record::<env::android::AndroidEnv>(event))
                    .map(|_| spotify::models::OperationResult {
                        success: true,
                        error: None,
                    }),
            ),
        },
        // `history` is the file's text.
        "importPlayHistory" => serialize_result(
            get_runtime().block_on(metrics::import::<env::android::AndroidEnv>(&text(args, "history"))),
        ),
        "allPlays" => serialize_result(get_runtime().block_on(metrics::load_all::<env::android::AndroidEnv>())),
        // `zone` is `[[fromMs, offsetMs], …]`.
        "playStats" => {
            let zone: metrics::stats::Zone = read(args, "zone").unwrap_or_default();
            let (from, to) = (int(args, "fromMs", 0), int(args, "toMs", i64::MAX));
            let events = get_runtime().block_on(metrics::load_all::<env::android::AndroidEnv>());
            serialize_result(events.map(|events| metrics::stats::compute(&events, from, to, &zone)))
        }
        // `kind` is `tracks`, `artists` or `albums`.
        "topCsv" => match serde_json::from_value::<metrics::stats::TopKind>(Value::String(text(args, "kind"))) {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(kind) => {
                let (from, to) = (int(args, "fromMs", 0), int(args, "toMs", i64::MAX));
                let events = get_runtime().block_on(metrics::load_all::<env::android::AndroidEnv>());
                serialize_result(events.map(|events| metrics::stats::top_csv(&events, from, to, kind)))
            }
        },
        // The document's text itself, or `{"error":…}`.
        "exportData" => {
            match get_runtime().block_on(export::to_json::<env::android::AndroidEnv>(&text(args, "producedBy"))) {
                Ok(document) => document,
                Err(e) => serde_json::json!({ "error": e.message() }).to_string(),
            }
        }
        // `json` is the text `exportData` answered. Replaces rather than merges.
        "restoreData" => {
            match get_runtime().block_on(export::restore::<env::android::AndroidEnv>(&text(args, "json"))) {
                Ok(done) => serde_json::json!({
                    "success": true,
                    "restored": done.keys,
                    "skipped": done.skipped,
                })
                .to_string(),
                Err(e) => serde_json::json!({ "success": false, "error": e.message() }).to_string(),
            }
        }

        // `listen` is a `scrobble::Listen`; answers a `scrobble::Report`.
        "listenBrainzSubmit" => match read::<scrobble::Listen>(args, "listen") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(listen) => serialize_result(get_runtime().block_on(
                scrobble::submit::<env::android::AndroidEnv>(&text(args, "token"), listen),
            )),
        },
        // Best effort, never queued.
        "listenBrainzPlayingNow" => match read::<scrobble::Listen>(args, "listen") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(listen) => serialize_result(
                get_runtime()
                    .block_on(scrobble::playing_now::<env::android::AndroidEnv>(&text(args, "token"), &listen))
                    .map(|_| ok_result()),
            ),
        },
        // The token's user as a JSON string, `null` when it is not valid.
        "listenBrainzValidate" => serialize_result(
            get_runtime().block_on(scrobble::validate::<env::android::AndroidEnv>(&text(args, "token"))),
        ),
        // Answers a `scrobble::lastfm::Session`.
        "lastFmLogin" => serialize_result(get_runtime().block_on(scrobble::lastfm::login::<
            env::android::AndroidEnv,
        >(
            &text(args, "apiKey"),
            &text(args, "secret"),
            &text(args, "user"),
            &text(args, "password"),
        ))),
        // `credentials` is a `scrobble::lastfm::Credentials`, `listen` a
        // `scrobble::Listen`; answers a `scrobble::Report`.
        "lastFmSubmit" => {
            let parsed = read::<scrobble::lastfm::Credentials>(args, "credentials")
                .and_then(|c| read::<scrobble::Listen>(args, "listen").map(|l| (c, l)));
            match parsed {
                Err(e) => serialize_result::<(), _>(Err(e)),
                Ok((c, listen)) => serialize_result(
                    get_runtime().block_on(scrobble::lastfm::submit::<env::android::AndroidEnv>(&c, listen)),
                ),
            }
        }
        // Best effort, never queued.
        "lastFmNowPlaying" => {
            let parsed = read::<scrobble::lastfm::Credentials>(args, "credentials")
                .and_then(|c| read::<scrobble::Listen>(args, "listen").map(|l| (c, l)));
            match parsed {
                Err(e) => serialize_result::<(), _>(Err(e)),
                Ok((c, listen)) => serialize_result(
                    get_runtime()
                        .block_on(scrobble::lastfm::now_playing::<env::android::AndroidEnv>(&c, &listen))
                        .map(|_| ok_result()),
                ),
            }
        }

        // `path` is a file this process can open; answers a `ReplayGain`.
        "readReplayGain" => serialize_result(audio::replaygain::read(&text(args, "path"))),
        // The lyrics as a JSON string, or `null`.
        "readEmbeddedLyrics" => serialize_result(audio::embedded_lyrics::read(&text(args, "path"))),
        // A `LocalTags`.
        "readTags" => serialize_result(audio::tags::read(&text(args, "path"))),
        // `{"mimeType":…,"data":<base64>}`, or `null`.
        "readCover" => serialize_result(audio::tags::read_cover(&text(args, "path"))),
        // `tags` is a `TagsToWrite` object.
        "writeTags" => match read::<audio::tags::TagsToWrite>(args, "tags") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(tags) => serialize_result(audio::tags::write(&text(args, "path"), &tags).map(|_| ok_result())),
        },
        // `path` is a file or URL; answers a `tempo::Estimate`, or `null`.
        #[cfg(feature = "engine")]
        "bpmAnalyze" => serialize_result(crate::engine::bpm::analyze::<env::android::AndroidEnv>(&text(args, "path"))),
        #[cfg(not(feature = "engine"))]
        "bpmAnalyze" => serialize_result::<Option<tempo::Estimate>, _>(Err("this build has no audio engine (feature engine)".to_string())),

        // `samples` is mono PCM (-1..1) as a JSON array; a `tempo::Estimate`, or
        // `null` with under 6 s of audio. CPU only.
        "tempoOf" => {
            let samples: Vec<f32> = read(args, "samples").unwrap_or_default();
            let mut t = tempo::Tempo::new(int(args, "sampleRate", 0).max(1) as u32);
            t.push(&samples);
            serialize_result::<_, String>(Ok(t.estimate()))
        }

        // `[{name, path, source}]`.
        "autoEqSearch" => serialize_result(
            get_runtime().block_on(autoeq::search_online::<env::android::AndroidEnv>(&text(args, "query"), 30)),
        ),
        // The profile's parametric EQ text, as a JSON string.
        "autoEqProfile" => serialize_result(
            get_runtime().block_on(autoeq::fetch_profile::<env::android::AndroidEnv>(&text(args, "path"))),
        ),
        // `n` bands `[{cutoffHz, gainDb}]`. Memory only.
        "autoEqBands" => serialize_result(
            autoeq::parse(&text(args, "peqText"))
                .map(|peq| autoeq::bands(&peq, int(args, "n", 10).max(2) as usize)),
        ),

        // `config` is a `subsonic::Config`; the server's name and version.
        "subsonicPing" => match read::<subsonic::Config>(args, "config") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(cfg) => serialize_result(get_runtime().block_on(subsonic::ping::<env::android::AndroidEnv>(&cfg))),
        },
        // `artists` is a JSON array of names; a `subsonic::Found` or `null`.
        "subsonicFind" => match read::<subsonic::Config>(args, "config") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(cfg) => serialize_result(get_runtime().block_on(subsonic::find::<env::android::AndroidEnv>(
                &cfg,
                &text(args, "title"),
                &strings(args, "artists"),
                int(args, "durationMs", 0),
            ))),
        },
        "loginSpotify" => {
            let cookie = text(args, "spDc");
            serialize_result(get_runtime().block_on(client().login_with_sp_dc(&cookie)))
        }
        "restoreSpotifySession" => {
            let cookie = text(args, "spDc");
            let token = text(args, "accessToken");
            let expiration = int(args, "expiration", 0);
            serialize_result(get_runtime().block_on(client().restore_session(
                &cookie,
                if token.is_empty() { None } else { Some(token.as_str()) },
                if expiration <= 0 { None } else { Some(expiration as u64) },
            )))
        }
        // `{"success":…,"error":…}`, no `kind`.
        "refreshSpotifyToken" => operation(get_runtime().block_on(client().refresh_token())),
        // `true` or `false`.
        "isSpotifyAuthenticated" => client().is_authenticated().to_string(),
        "logoutSpotify" => {
            client().logout();
            ok()
        }
        // Returns at once; the scrape runs on the core's runtime.
        "warmupSpotifyHashes" => {
            warmup_spotify_hashes();
            ok()
        }
        // `{"operationName":"sha256", …}`, or `{}`.
        "getSpotifyHashes" => {
            serde_json::to_string(&client().get_gql_hashes_snapshot()).unwrap_or_else(|_| "{}".to_string())
        }
        "getSpotifyMe" => serialize_result(get_runtime().block_on(client().get_me())),
        "getSpotifySavedTracks" => serialize_result(get_runtime().block_on(
            client().get_saved_tracks(int(args, "limit", 50) as u32, int(args, "offset", 0) as u32),
        )),
        "getSpotifySavedAlbums" => serialize_result(get_runtime().block_on(
            client().get_saved_albums(int(args, "limit", 50) as u32, int(args, "offset", 0) as u32),
        )),
        "getSpotifySavedPlaylists" => serialize_result(get_runtime().block_on(
            client().get_saved_playlists(int(args, "limit", 50) as u32, int(args, "offset", 0) as u32),
        )),
        "getSpotifyFollowedArtists" => serialize_result(get_runtime().block_on(
            client().get_followed_artists(int(args, "limit", 50) as u32, int(args, "offset", 0) as u32),
        )),
        "searchSpotify" => {
            let q = text(args, "query");
            let limit = int(args, "limit", 20) as u32;
            let offset = int(args, "offset", 0) as u32;
            let kind = text(args, "type");
            get_runtime().block_on(async {
                let c = client();
                match kind.as_str() {
                    "tracks" => serialize_result(c.search_tracks(&q, limit, offset).await),
                    "albums" => serialize_result(c.search_albums(&q, limit, offset).await),
                    "artists" => serialize_result(c.search_artists(&q, limit, offset).await),
                    "playlists" => serialize_result(c.search_playlists(&q, limit, offset).await),
                    _ => serialize_result(c.search_all(&q, limit).await),
                }
            })
        }
        "getSpotifyBrowse" => serialize_result(
            get_runtime().block_on(client().get_browse_sections(int(args, "limit", 20) as u32)),
        ),
        "getSpotifyAlbum" => {
            serialize_result(get_runtime().block_on(client().get_album(&text(args, "id"))))
        }
        "getSpotifyAlbumTracks" => serialize_result(get_runtime().block_on(
            client().get_album_tracks(
                &text(args, "id"),
                int(args, "limit", 50) as u32,
                int(args, "offset", 0) as u32,
            ),
        )),
        "getSpotifyNewReleases" => serialize_result(get_runtime().block_on(
            client().get_new_releases(int(args, "limit", 20) as u32, int(args, "offset", 0) as u32),
        )),
        // `ids` is a JSON array; `{"success":…,"error":…}`, no `kind`.
        "saveSpotifyAlbums" => operation(get_runtime().block_on(client().save_albums(&strings(args, "ids")))),
        "unsaveSpotifyAlbums" => {
            operation(get_runtime().block_on(client().unsave_albums(&strings(args, "ids"))))
        }
        "getSpotifyArtist" => {
            serialize_result(get_runtime().block_on(client().get_artist(&text(args, "id"))))
        }
        "getSpotifyArtistTopTracks" => serialize_result(get_runtime().block_on(
            client().get_artist_top_tracks(
                &text(args, "id"),
                int(args, "limit", 10) as u32,
                int(args, "offset", 0) as u32,
            ),
        )),
        "getSpotifyArtistAlbums" => serialize_result(get_runtime().block_on(
            client().get_artist_albums(
                &text(args, "id"),
                int(args, "limit", 20) as u32,
                int(args, "offset", 0) as u32,
            ),
        )),
        "getSpotifyRelatedArtists" => serialize_result(get_runtime().block_on(
            client().get_related_artists(
                &text(args, "id"),
                int(args, "limit", 20) as u32,
                int(args, "offset", 0) as u32,
            ),
        )),
        // `ids` is a JSON array; `{"success":…,"error":…}`, no `kind`.
        "followSpotifyArtists" => {
            operation(get_runtime().block_on(client().follow_artists(&strings(args, "ids"))))
        }
        "unfollowSpotifyArtists" => {
            operation(get_runtime().block_on(client().unfollow_artists(&strings(args, "ids"))))
        }
        // No session needed.
        "getArtistAbout" => {
            serialize_result(get_runtime().block_on(client().get_artist_about(&text(args, "id"))))
        }
        "getSpotifyPlaylist" => {
            serialize_result(get_runtime().block_on(client().get_playlist(&text(args, "id"))))
        }
        "getSpotifyPlaylistTracks" => serialize_result(get_runtime().block_on(
            client().get_playlist_tracks(
                &text(args, "id"),
                int(args, "limit", 100) as u32,
                int(args, "offset", 0) as u32,
            ),
        )),
        // Answers the new `FullPlaylist`.
        "createSpotifyPlaylist" => serialize_result(get_runtime().block_on(client().create_playlist(
            &text(args, "userId"),
            &text(args, "name"),
            &text(args, "description"),
            flag(args, "public"),
        ))),
        // An empty `name` or `description` leaves that one alone.
        "updateSpotifyPlaylist" => {
            let (name, description) = (text(args, "name"), text(args, "description"));
            operation(get_runtime().block_on(client().update_playlist(
                &text(args, "id"),
                if name.is_empty() { None } else { Some(name.as_str()) },
                if description.is_empty() { None } else { Some(description.as_str()) },
                None,
            )))
        }
        // `trackIds` is a JSON array; a negative `position` appends.
        "addTracksToPlaylist" => {
            let position = int(args, "position", -1);
            operation(get_runtime().block_on(client().add_tracks_to_playlist(
                &text(args, "id"),
                &strings(args, "trackIds"),
                if position < 0 { None } else { Some(position as u32) },
            )))
        }
        "removeTracksFromPlaylist" => operation(get_runtime().block_on(
            client().remove_tracks_from_playlist(&text(args, "id"), &strings(args, "trackIds")),
        )),
        // `to`: "top", "bottom" or the uid of the entry they go before.
        "movePlaylistItems" => operation(get_runtime().block_on(client().move_in_playlist(
            &text(args, "id"),
            &strings(args, "uids"),
            &Place::named(&text(args, "to")),
        ))),
        "removePlaylistItems" => {
            operation(get_runtime().block_on(client().remove_entries(&text(args, "id"), &strings(args, "uids"))))
        }
        // "BLOCKED" (only its owner), "VIEWER", "CONTRIBUTOR", or null.
        "libraryFolders" => serialize_result(get_runtime().block_on(client().get_library_folders())),
        "playlistAccess" => serialize_result(get_runtime().block_on(client().playlist_access(&text(args, "id")))),
        "setPlaylistAccess" => match serde_json::from_value::<Access>(text(args, "access").into()) {
            Ok(access) => operation(get_runtime().block_on(client().set_playlist_access(&text(args, "id"), access))),
            Err(e) => operation::<(), _>(Err(SpotifyError::ParseError(e.to_string()))),
        },
        // A link, good for a week.
        "playlistInvitation" => serialize_result(get_runtime().block_on(client().playlist_invitation(&text(args, "id")))),
        "acceptPlaylistInvitation" => {
            operation(get_runtime().block_on(client().accept_invitation(&text(args, "id"), &text(args, "token"))))
        }
        // [{"userId", "access"}].
        "playlistMembers" => serialize_result(get_runtime().block_on(client().playlist_members(&text(args, "id")))),
        "removePlaylistMember" => {
            operation(get_runtime().block_on(client().remove_member(&text(args, "id"), &text(args, "userId"))))
        }
        "followPlaylist" => operation(get_runtime().block_on(client().follow_playlist(&text(args, "id")))),
        "unfollowPlaylist" => {
            operation(get_runtime().block_on(client().unfollow_playlist(&text(args, "id"))))
        }
        // `skip` is a JSON array of track ids; `count` is held to 1..=50.
        "extendPlaylist" => serialize_result(get_runtime().block_on(client().extend_playlist(
            &text(args, "id"),
            &strings(args, "skip"),
            int(args, "count", 20).clamp(1, 50) as u32,
        ))),
        "getSpotifyTrack" => {
            serialize_result(get_runtime().block_on(client().get_track(&text(args, "id"))))
        }
        // `ids` is a JSON array; `{"success":…,"error":…}`, no `kind`.
        "saveSpotifyTracks" => operation(get_runtime().block_on(client().save_tracks(&strings(args, "ids")))),
        "unsaveSpotifyTracks" => {
            operation(get_runtime().block_on(client().unsave_tracks(&strings(args, "ids"))))
        }
        "getSpotifyTrackRadio" => {
            serialize_result(get_runtime().block_on(client().get_track_radio(&text(args, "id"))))
        }
        // No session needed. insight::Insight, or null.
        "getSpotifyTrackAnalysis" => {
            serialize_result(get_runtime().block_on(client().get_track_analysis(&text(args, "id"))))
        }
        // spotify::following::Listening, the latest first. Of the account signed in.
        "getFollowedListening" => serialize_result(get_runtime().block_on(client().get_followed_listening())),
        "getSpotifyLyrics" => {
            serialize_result(get_runtime().block_on(client().get_lyrics(&text(args, "id"))))
        }
        // No session needed.
        "getTrackCredits" => {
            serialize_result(get_runtime().block_on(client().get_track_credits(&text(args, "id"))))
        }
        // `uri` is a track id or `spotify:track:<id>`. `{"url":…}`, null
        // when the track has none, or `{"success":false,"error":…}`.
        "getSpotifyCanvas" => {
            let uri = text(args, "uri");
            match get_runtime().block_on(client().get_track_canvas(&uri)) {
                Ok(url) => serde_json::json!({ "url": url }).to_string(),
                Err(e) => {
                    <env::android::AndroidEnv as env::Env>::log(
                        env::LogLevel::Warn,
                        "Canvas",
                        &format!("{}: {}", uri, e),
                    );
                    serde_json::to_string(&spotify::models::OperationResult::err(e.to_string()))
                        .unwrap_or_else(|_| r#"{"success":false,"error":"canvas error"}"#.to_string())
                }
            }
        }
        "searchYtMusic" => {
            let results = get_runtime().block_on(youtube::ytmusic::ytm_search(&text(args, "query")));
            serde_json::to_string(&results).unwrap_or_else(|_| "{}".to_string())
        }
        "getYtmAlbum" => {
            let album = get_runtime().block_on(youtube::ytmusic::ytm_get_album(&text(args, "id")));
            serde_json::to_string(&album).unwrap_or_else(|_| "null".to_string())
        }
        "getYtmArtist" => {
            let artist =
                get_runtime().block_on(youtube::ytmusic::ytm_get_artist(&text(args, "id")));
            serde_json::to_string(&artist).unwrap_or_else(|_| "null".to_string())
        }
        "getYtmPlaylist" => {
            let playlist =
                get_runtime().block_on(youtube::ytmusic::ytm_get_playlist(&text(args, "id")));
            serde_json::to_string(&playlist).unwrap_or_else(|_| "null".to_string())
        }
        // `{seeds: [videoId, ...]}`, newest first.
        "getYtmHome" => {
            let home = get_runtime().block_on(youtube::ytmusic::ytm_home(&strings(args, "seeds")));
            serde_json::to_string(&home).unwrap_or_else(|_| "null".to_string())
        }
        "getYtmGenre" => {
            let genre = get_runtime().block_on(youtube::ytmusic::ytm_genre(&text(args, "id")));
            serde_json::to_string(&genre).unwrap_or_else(|_| "null".to_string())
        }
        // A list of `YouTubeTrack`.
        "searchYouTube" => {
            let query = text(args, "query");
            serialize_result(get_runtime().block_on(async {
                let scraper = youtube::scraper::YouTubeScraper::new();
                // `everywhere`: after YouTube Music's, what the rest of YouTube has.
                if read(args, "everywhere").unwrap_or(false) {
                    scraper.search_everywhere(&query).await
                } else {
                    scraper.search(&query).await
                }
            }))
        }
        "resolveInnertubeVideo" => serialize_result(get_runtime().block_on(youtube::innertube::resolve_video::<
            env::android::AndroidEnv,
        >(&text(args, "videoId")))),
        // IOS plays AAC (AVPlayer and the engine both); pass
        // `{"prefer":"aac"}` in `prefs`.
        "resolveInnertubeAudio" => {
            let prefs: youtube::innertube::AudioPrefs =
                read(args, "prefs").unwrap_or_default();
            serialize_result(get_runtime().block_on(youtube::innertube::resolve_audio::<
                env::android::AndroidEnv,
            >(
                &text(args, "videoId"), &prefs
            )))
        }
        // `clients` is a JSON array of
        // `youtube::innertube::ClientProfile`; `[]` restores the built-in table.
        "setInnertubeClients" => {
            match read::<Vec<youtube::innertube::ClientProfile>>(args, "clients") {
                Err(e) => serialize_result::<(), _>(Err(e)),
                Ok(list) => serialize_result(
                    get_runtime()
                        .block_on(youtube::innertube::set_clients::<env::android::AndroidEnv>(&list))
                        .map(|_| ok_result()),
                ),
            }
        }
        "forgetInnertubeVisitor" => serialize_result(
            get_runtime()
                .block_on(youtube::innertube::forget_visitor::<env::android::AndroidEnv>())
                .map(|_| ok_result()),
        ),

        // `artists` is a JSON array of names here, not a string of one.
        "registerTrackMetadata" => {
            let artists: Vec<String> =
                read(args, "artists").unwrap_or_default();
            youtube::server::register_track_meta(
                text(args, "id"),
                text(args, "name"),
                artists,
                int(args, "durationMs", 0).max(0) as u32,
                text(args, "isrc"),
            );
            ok()
        }
        // Answers the video id as a JSON string, or a failure envelope saying why there is none.
        "resolveYouTubeId" => {
            let spotify_id = text(args, "spotifyId");
            let hint = text(args, "youtubeId");
            let cache_dir = youtube::server::get_cache_dir().unwrap_or_default();
            let found = get_runtime().block_on(youtube::server::resolve_youtube_id_direct::<
                env::android::AndroidEnv,
            >(
                &spotify_id,
                if hint.is_empty() { None } else { Some(hint.as_str()) },
                &cache_dir,
            ));
            serialize_result(found)
        }
        // The write to disk runs in the background.
        "setAlternativeTrack" => {
            youtube::server::set_alternative_track::<env::android::AndroidEnv>(
                text(args, "spotifyId"),
                text(args, "youtubeId"),
            );
            ok()
        }
        // The video id as a JSON string, "" when there is no override.
        "getAlternativeTrack" => Value::String(
            youtube::server::get_alternative_track(&text(args, "spotifyId")).unwrap_or_default(),
        )
        .to_string(),
        // `trackIds` is a JSON array, in queue order.
        "updateQueue" => {
            youtube::server::update_playback_queue::<env::android::AndroidEnv>(strings(args, "trackIds"));
            ok()
        }

        // The installed add-on, or a failure.
        "installAddon" => serialize_result(
            get_runtime().block_on(addon::registry::install::<env::android::AndroidEnv>(&text(args, "url"))),
        ),
        // In the order they are tried.
        "listAddons" => serialize_result(get_runtime().block_on(addon::registry::list::<env::android::AndroidEnv>())),
        "uninstallAddon" => serialize_result(
            get_runtime()
                .block_on(addon::registry::uninstall::<env::android::AndroidEnv>(&text(args, "id")))
                .map(|_| spotify::models::OperationResult::ok()),
        ),
        "setAddonEnabled" => serialize_result(
            get_runtime()
                .block_on(addon::registry::set_enabled::<env::android::AndroidEnv>(
                    &text(args, "id"),
                    flag(args, "enabled"),
                ))
                .map(|_| spotify::models::OperationResult::ok()),
        ),
        // `ids` is a JSON array of add-on ids.
        "reorderAddons" => serialize_result(
            get_runtime()
                .block_on(addon::registry::reorder::<env::android::AndroidEnv>(&strings(args, "ids")))
                .map(|_| spotify::models::OperationResult::ok()),
        ),
        // `query` is an `addon::TrackQuery`. `{}` when the add-on does not
        // have the track, which means "ask the next provider", not a failure.
        "resolveViaAddon" => match read::<addon::TrackQuery>(args, "query") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(query) => {
                let id = text(args, "addonId");
                get_runtime().block_on(async {
                    let installed = addon::registry::list::<env::android::AndroidEnv>().await.unwrap_or_default();
                    match installed.iter().find(|a| a.manifest.id == id) {
                        None => serialize_result::<(), _>(Err(addon::AddonError::Refused(
                            "no such addon".into(),
                        ))),
                        Some(found) => {
                            match addon::transport::resolve_stream::<env::android::AndroidEnv>(found, &query)
                                .await
                            {
                                Ok(None) => "{}".to_string(),
                                Ok(Some(answer)) => {
                                    serde_json::to_string(&answer).unwrap_or_else(|_| "{}".to_string())
                                }
                                Err(e) => serialize_result::<(), _>(Err(e)),
                            }
                        }
                    }
                })
            }
        },

        // jamNewCode — the code as a JSON string.
        "jamNewCode" => serialize_result::<_, String>(Ok(jam::new_code())),
        // `config` is a `jam::session::Config`; blocks until the broker answers.
        "jamJoin" => match read::<jam::session::Config>(args, "config") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(cfg) => serialize_result(get_runtime().block_on(jam::session::join(cfg)).map(|_| ok_result())),
        },
        // Every event that arrived within `timeoutMs`, as a JSON array.
        "jamPoll" => serialize_result::<_, String>(Ok(get_runtime().block_on(jam::session::poll(
            int(args, "timeoutMs", 0).max(0) as u64,
        )))),
        // `state` is a `jam::State`.
        "jamPublishState" => match read::<jam::State>(args, "state") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(state) => serialize_result(
                get_runtime().block_on(jam::session::publish_state(&state)).map(|_| ok_result()),
            ),
        },
        // `command` is a `jam::Command`.
        "jamSend" => match read::<jam::Command>(args, "command") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(cmd) => serialize_result(get_runtime().block_on(jam::session::send(cmd)).map(|_| ok_result())),
        },
        "jamKick" => serialize_result(
            get_runtime().block_on(jam::session::kick(&text(args, "id"))).map(|_| ok_result()),
        ),
        "jamLeave" => {
            get_runtime().block_on(jam::session::leave());
            serialize_result::<_, String>(Ok(ok_result()))
        }
        "startLocalServer" => match get_runtime().block_on(server::start::<env::android::AndroidEnv>()) {
            Ok(handle) => serde_json::json!({ "port": handle.port, "token": handle.token }).to_string(),
            Err(e) => serialize_result::<(), _>(Err(e)),
        },
        // `request` is `{upstreamUrl, cacheKey, cacheRoot, mime,
        // deezerSngId, ttlMs, mode}`. Never touches the network.
        "registerLocalStream" => match read::<RegisterStreamRequest>(args, "request") {
            Err(_) => r#"{"status":"refused","reason":"bad request"}"#.to_string(),
            Ok(request) => register_local_stream(request),
        },
        "forgetLocalStream" => {
            server::handles::forget(&text(args, "handle"));
            ok()
        }
        // Bytes, as a JSON number.
        "streamCacheSize" => get_runtime().block_on(server::cache::size(&text(args, "cacheRoot"))).to_string(),
        // The bytes freed, as a JSON number.
        "clearStreamCache" => get_runtime().block_on(server::cache::clear(&text(args, "cacheRoot"))).to_string(),

        // `bindTo` is this device's address on the network (never
        // 0.0.0.0, which the core refuses); `device` is the one peer that gets an answer.
        "openCastListener" => {
            let (bind_str, device_str) = (text(args, "bindTo"), text(args, "device"));
            let parsed = bind_str
                .parse::<std::net::IpAddr>()
                .map_err(|e| format!("{bind_str} is not an address: {e}"))
                .and_then(|b| {
                    device_str
                        .parse::<std::net::IpAddr>()
                        .map_err(|e| format!("{device_str} is not an address: {e}"))
                        .map(|d| (b, d))
                });
            match parsed {
                Err(message) => serde_json::json!({ "success": false, "error": message }).to_string(),
                Ok((bind_ip, device_ip)) => {
                    match get_runtime().block_on(server::lan::open::<env::android::AndroidEnv>(bind_ip, device_ip)) {
                        Ok(port) => serde_json::json!({ "success": true, "port": port }).to_string(),
                        Err(e) => serde_json::json!({ "success": false, "error": e.message() }).to_string(),
                    }
                }
            }
        }
        "closeCastListener" => {
            server::lan::close::<env::android::AndroidEnv>();
            ok()
        }
        // `{"url":…}`, or `{}` when no session is open.
        // `{"path":…, "mime":…}` -> `{"handle":…}`
        "registerLocalFile" => {
            let path = text(args, "path");
            let mime = args["mime"].as_str();
            match server::register_file::<env::android::AndroidEnv>(&path, mime.map(|s| s.to_string())) {
                Some(handle) => serde_json::json!({ "handle": handle }).to_string(),
                None => serde_json::json!({ "handle": null }).to_string(),
            }
        }
        "castUrlFor" => match server::lan::url_for(&text(args, "handle")) {
            Some(url) => serde_json::json!({ "url": url }).to_string(),
            None => "{}".to_string(),
        },
        // `{"active":true,"boundTo":…,"port":…,"device":…}` or `{"active":false}`.
        "castSession" => match server::lan::current() {
            None => r#"{"active":false}"#.to_string(),
            Some(session) => serde_json::json!({
                "active": true,
                "boundTo": session.bound_to.to_string(),
                "port": session.port,
                "device": session.device.to_string(),
            })
            .to_string(),
        },

        // The audio engine. Needs `desktop-audio`.
        "engineStart" | "engineSend" | "enginePoll" | "engineStop" | "engineOutputDevice" | "engineTap" => {
            engine_call(method, args)
        }
        // The system's credential store. Needs `secure-store`.
        "secretGet" | "secretSet" | "secretRemove" => secret_call(method, args),

        // Audio lab: CPU-only scalar DSP operations on non-ARM, or ARM kernels on ARM.
        "dspInfo" => {
            serde_json::json!({
                "features": dsp::cpu_features(),
                "kernels": dsp::Kernel::available().iter().map(|k| serde_json::json!({"id": k.id(), "name": k.name()})).collect::<Vec<_>>(),
                "best": dsp::Kernel::best().id(),
                "sve_bits": dsp::vector_lengths().0,
                "sme_bits": dsp::vector_lengths().1,
                "mat_kernels": tonal::MatKernel::available().iter().map(|k| serde_json::json!({"id": k.id(), "name": k.name()})).collect::<Vec<_>>(),
                "mat_best": tonal::MatKernel::best().id(),
            })
            .to_string()
        }
        "dspBench" => {
            let n = (int(args, "n", 64).max(64) as usize).next_power_of_two();
            let iterations = int(args, "iterations", 1).max(1) as usize;
            let rows: Vec<serde_json::Value> = std::panic::catch_unwind(|| dsp::bench(n, iterations))
                .unwrap_or_default()
                .into_iter()
                .map(|(k, ns)| serde_json::json!({"id": k.id(), "name": k.name(), "ns": ns}))
                .collect();
            serde_json::Value::Array(rows).to_string()
        }
        "dspMatBench" => {
            let n = (int(args, "n", 64).max(64) as usize).next_power_of_two();
            let iterations = int(args, "iterations", 1).max(1) as usize;
            let rows: Vec<serde_json::Value> = std::panic::catch_unwind(|| tonal::bench(n, iterations))
                .unwrap_or_default()
                .into_iter()
                .map(|(k, ns)| serde_json::json!({"id": k.id(), "name": k.name(), "ns": ns}))
                .collect();
            serde_json::Value::Array(rows).to_string()
        }
        "dspAnalyze" => {
            let samples: Vec<f32> = read(args, "samples").unwrap_or_default();
            let values = analyse_frame(&samples, int(args, "sampleRate", 0), int(args, "bands", 64), &text(args, "kernel"));
            serde_json::json!(values).to_string()
        }
        "dspTonal" => {
            let samples: Vec<f32> = read(args, "samples").unwrap_or_default();
            serde_json::json!(tonal_frame(&samples, int(args, "sampleRate", 0), flag(args, "reset"))).to_string()
        }
        "decodeToWav" => {
            let src = text(args, "src");
            let dst = text(args, "dst");
            #[cfg(feature = "engine")]
            {
                operation(crate::engine::decode::decode_to_wav::<env::android::AndroidEnv>(&src, &dst))
            }
            #[cfg(not(feature = "engine"))]
            {
                let _ = (src, dst);
                operation::<(), _>(Err("this build has no audio engine"))
            }
        }

        // What has no bridge of its own.
        _ => crate::request::answer(method, args).unwrap_or_else(|| unknown(method)),
    }
}

#[cfg(feature = "desktop-audio")]
fn engine_call(method: &str, args: &Value) -> String {
    use crate::engine;
    let done = || {
        serialize_result::<_, String>(Ok(spotify::models::OperationResult {
            success: true,
            error: None,
        }))
    };
    match method {
        "engineStart" => {
            let mut slot = AUDIO_ENGINE.lock().unwrap_or_else(|e| e.into_inner());
            if slot.is_none() {
                match engine::Engine::start::<env::android::AndroidEnv>(Box::new(
                    engine::output::CpalOutput::new(),
                )) {
                    Ok(started) => *slot = Some(std::sync::Arc::new(started)),
                    Err(e) => return serialize_result::<(), _>(Err(e)),
                }
            }
            done()
        }
        "engineSend" => match read::<engine::Command>(args, "command") {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(command) => match audio_engine() {
                Some(engine) if engine.send(command) => done(),
                _ => serialize_result::<(), _>(Err("the audio engine is not running".to_string())),
            },
        },
        "enginePoll" => {
            let timeout = std::time::Duration::from_millis(int(args, "timeoutMs", 0).max(0) as u64);
            match audio_engine().and_then(|engine| engine.poll(timeout)) {
                Some(event) => serde_json::to_string(&event).unwrap_or_else(|_| "null".to_string()),
                None => "null".to_string(),
            }
        }
        // The output's name as a JSON string, or `null`.
        "engineOutputDevice" => serde_json::to_string(&engine::output::default_device_name())
            .unwrap_or_else(|_| "null".to_string()),
        "engineTap" => {
            let n = int(args, "n", 0).max(0) as usize;
            let (sample_rate, samples) = engine::output::engine_tap(n);
            serde_json::json!({
                "sampleRate": sample_rate,
                "samples": samples,
            })
            .to_string()
        }
        _ => {
            let taken = AUDIO_ENGINE.lock().unwrap_or_else(|e| e.into_inner()).take();
            drop(taken);
            done()
        }
    }
}

#[cfg(not(feature = "desktop-audio"))]
fn engine_call(method: &str, _args: &Value) -> String {
    if method == "engineTap" {
        return "{\"sampleRate\":0,\"samples\":[]}".to_string();
    }
    serialize_result::<(), _>(Err(
        "this build has no audio engine (feature desktop-audio)".to_string(),
    ))
}

#[cfg(feature = "secure-store")]
fn secret_call(method: &str, args: &Value) -> String {
    use crate::secrets;
    let key = text(args, "key");
    match method {
        // The value as a JSON string, or `null`.
        "secretGet" => serialize_result(secrets::get(&key)),
        "secretSet" => serialize_result(secrets::set(&key, &text(args, "value")).map(|_| ok_result())),
        _ => serialize_result(secrets::remove(&key).map(|_| ok_result())),
    }
}

#[cfg(not(feature = "secure-store"))]
fn secret_call(_method: &str, _args: &Value) -> String {
    serialize_result::<(), _>(Err(
        "this build has no credential store (feature secure-store)".to_string(),
    ))
}

fn ok_result() -> spotify::models::OperationResult {
    spotify::models::OperationResult { success: true, error: None }
}

/// What Kotlin sends to `registerLocalStream`.
///
/// JSON rather than six positional JNI arguments: this grew from four fields to six in one release,
/// and each of those would otherwise have been a signature change on both sides of the bridge —
/// exactly the kind of edit that compiles happily and then throws `NoSuchMethodError` at run time.
#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct RegisterStreamRequest {
    /// Where the bytes come from. Must be `http(s)`: local music is deliberately not routed.
    #[serde(default)]
    upstream_url: String,
    /// Stable per track, per backend and per format. Not used in `"proxy"` mode.
    #[serde(default)]
    cache_key: String,
    #[serde(default)]
    cache_root: String,
    #[serde(default)]
    mime: String,
    /// Set when the bytes are Deezer-encrypted, so the fill knows to decrypt them on the way in —
    /// and, in `"proxy"` mode, so the server knows what key to decrypt them *with*.
    #[serde(default)]
    deezer_sng_id: String,
    #[serde(default)]
    ttl_ms: i64,
    /// `"cache"` (the default) asks whether the track is already on disk. `"proxy"` asks for a URL
    /// that streams and decrypts straight from the CDN — for a track nothing has stored yet.
    #[serde(default)]
    mode: String,
}

#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct RegisterStreamAnswer {
    /// `"ready"`, `"notCached"` or `"refused"`.
    status: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    reason: Option<&'static str>,
}

/// The answer to a request that parsed, for `registerLocalStream`.
fn register_local_stream(request: RegisterStreamRequest) -> String {
    if request.mode == "proxy" {
        let answer = match server::register_proxy::<env::android::AndroidEnv>(
            &request.upstream_url,
            &request.deezer_sng_id,
            if request.mime.is_empty() {
                None
            } else {
                Some(request.mime)
            },
            if request.ttl_ms > 0 {
                Some(request.ttl_ms)
            } else {
                None
            },
            // Where a copy lands as it plays. Absent when the user has storing off, which is the
            // same switch that governs everything else the server does.
            if request.cache_root.is_empty() || request.cache_key.is_empty() {
                None
            } else {
                Some((request.cache_root.as_str(), request.cache_key.as_str()))
            },
        ) {
            Some(url) => RegisterStreamAnswer {
                status: "ready",
                url: Some(url),
                reason: None,
            },
            // The server is not up, or the request was not something to proxy. Either way the
            // caller falls back to playing it the way it did before.
            None => RegisterStreamAnswer {
                status: "notCached",
                url: None,
                reason: None,
            },
        };
        return serde_json::to_string(&answer)
            .unwrap_or_else(|_| r#"{"status":"notCached"}"#.to_string());
    }

    let cache_root = request.cache_root;
    let registration = server::Registration {
        upstream_url: request.upstream_url,
        cache_key: request.cache_key,
        mime: if request.mime.is_empty() {
            None
        } else {
            Some(request.mime)
        },
        deezer_sng_id: if request.deezer_sng_id.is_empty() {
            None
        } else {
            Some(request.deezer_sng_id)
        },
        ttl_ms: if request.ttl_ms > 0 {
            Some(request.ttl_ms)
        } else {
            None
        },
    };

    let answer = match server::register::<env::android::AndroidEnv>(registration, &cache_root) {
        server::Registered::Ready(url) => RegisterStreamAnswer {
            status: "ready",
            url: Some(url),
            reason: None,
        },
        server::Registered::NotCached => RegisterStreamAnswer {
            status: "notCached",
            url: None,
            reason: None,
        },
        server::Registered::Refused(reason) => RegisterStreamAnswer {
            status: "refused",
            url: None,
            reason: Some(reason),
        },
    };
    // The fallback is `notCached` and not an error object: whatever went wrong here, the caller's
    // correct move is to play the upstream URL.
    serde_json::to_string(&answer).unwrap_or_else(|_| r#"{"status":"notCached"}"#.to_string())
}

/// Starts the GQL hash scrape on the runtime and returns at once. `warmupSpotifyHashes`.
fn warmup_spotify_hashes() {
    get_runtime().spawn(async {
        <env::android::AndroidEnv as env::Env>::log(env::LogLevel::Info, "Spotify", "Background hash warmup started...");
        match spotify::client::get_spotify_client().refresh_hashes().await {
            Ok(read) => {
                let what = if read { "Background hash warmup completed successfully." } else { "The hashes on disk are the current ones." };
                <env::android::AndroidEnv as env::Env>::log(env::LogLevel::Info, "Spotify", what);
            }
            Err(e) => {
                <env::android::AndroidEnv as env::Env>::log(env::LogLevel::Info, "Spotify", &format!("Background hash warmup failed: {}", e));
            }
        }
    });
}

/// The answer both bridges give for `lyricsMatch`.
pub(crate) fn lyrics_match_answer(
    wanted: Result<matcher::local::Candidate, String>,
    found: Result<matcher::local::Candidate, String>,
) -> String {
    match (wanted, found) {
        (Ok(w), Ok(f)) => serde_json::json!({ "match": matcher::lyrics::accepts(&w, &f) }).to_string(),
        (Err(e), _) | (_, Err(e)) => serde_json::json!({ "error": e }).to_string(),
    }
}

/// Whether the audio lab's kernels take a frame of `n` samples at `sample_rate`.
fn usable_frame(n: usize, sample_rate: i64) -> bool {
    n >= 64 && n.is_power_of_two() && (1..=i64::from(u32::MAX)).contains(&sample_rate)
}

/// One frame's spectrum: `bands` levels in dB, then its RMS and its peak. `kernel` is an id of `dspInfo`,
/// or anything else for the best one. Empty for a frame the kernels do not take.
pub(crate) fn analyse_frame(samples: &[f32], sample_rate: i64, bands: i64, kernel: &str) -> Vec<f32> {
    if !usable_frame(samples.len(), sample_rate) {
        return Vec::new();
    }
    let kernel = dsp::Kernel::available().into_iter().find(|k| k.id() == kernel).unwrap_or_else(dsp::Kernel::best);
    std::panic::catch_unwind(|| dsp::analyse(kernel, samples, sample_rate as u32, bands.max(1) as usize))
        .map(|a| a.bands_db.into_iter().chain([a.rms, a.peak]).collect())
        .unwrap_or_default()
}

/// One more frame into the key and mel analysis: `[columns, key, r, chroma×12, columns×52 mel dB]`.
/// Empty for a frame the kernels do not take.
pub(crate) fn tonal_frame(samples: &[f32], sample_rate: i64, reset: bool) -> Vec<f32> {
    if !usable_frame(samples.len(), sample_rate) {
        return Vec::new();
    }
    let rate = sample_rate as u32;
    let mut slot = TONAL.lock().unwrap_or_else(|e| e.into_inner());
    if reset || !slot.as_ref().is_some_and(|t| t.fits(samples.len(), rate)) {
        *slot = None;
    }
    let t = slot.get_or_insert_with(|| tonal::Tonal::new(samples.len(), rate));
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        t.push(samples, dsp::Kernel::best(), tonal::MatKernel::best())
    }))
    .map(|u| {
        let (key, r) = u.key.map_or((-1.0, 0.0), |(k, r)| (k as f32, r));
        let mut v = vec![u.mel_db.len() as f32, key, r];
        v.extend_from_slice(&u.chroma);
        u.mel_db.iter().for_each(|c| v.extend_from_slice(c));
        v
    })
    .unwrap_or_default()
}


/// The lab's key and mel analysis, kept between calls (one lab screen at a time).
static TONAL: std::sync::Mutex<Option<tonal::Tonal>> = std::sync::Mutex::new(None);

#[cfg(feature = "desktop-audio")]
static AUDIO_ENGINE: std::sync::Mutex<Option<std::sync::Arc<crate::engine::Engine>>> =
    std::sync::Mutex::new(None);

/// The running engine, without holding the slot's lock — `poll` waits, and a command sent meanwhile
/// must not wait behind it.
#[cfg(feature = "desktop-audio")]
fn audio_engine() -> Option<std::sync::Arc<crate::engine::Engine>> {
    AUDIO_ENGINE
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The arms of [`dispatch`] as they are written, against the list the header is checked with.
    #[test]
    fn the_list_is_the_dispatcher() {
        let source = include_str!("dispatch.rs");
        let body = &source[source.find("pub(crate) fn dispatch(").unwrap()..source.find("fn engine_call(").unwrap()];
        let mut arms: Vec<&str> = body
            .lines()
            .filter(|l| l.starts_with("        \"") && l.contains("=>"))
            .flat_map(|l| l.split("=>").next().unwrap().split('|'))
            .map(|name| name.trim().trim_matches('"'))
            .collect();
        arms.sort_unstable();
        arms.dedup();
        let mut listed = METHODS.to_vec();
        listed.sort_unstable();
        assert_eq!(arms, listed);
    }

    #[test]
    fn arguments_that_are_not_json_are_refused_and_not_read_as_none() {
        let answer: Value = serde_json::from_str(&answer("forgetListening", "{\"id\":")).unwrap();
        assert_eq!(answer["success"], false);
        assert_eq!(answer["kind"], "permanent");
    }

    #[test]
    fn a_frame_the_kernels_do_not_take_is_empty() {
        assert!(analyse_frame(&[0.0; 100], 44_100, 8, "").is_empty());
        assert!(analyse_frame(&[0.0; 128], 0, 8, "").is_empty());
        assert!(tonal_frame(&[0.0; 32], 44_100, true).is_empty());
        assert_eq!(analyse_frame(&[0.0; 128], 44_100, 8, "no such kernel").len(), 10);
    }
}
