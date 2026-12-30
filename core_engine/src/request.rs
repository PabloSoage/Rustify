// core_engine/src/request.rs
//
// One bridge for what is a question with a JSON answer: a method's name and its arguments.
//
// A bridge of its own costs a JNI function, an arm in the C ABI, a line in its header and two Kotlin
// declarations, all saying the same thing. That was worth it while each side's types were being pinned
// down; what is added since 5.8.1 comes through here and is written once. The C ABI's dispatcher asks
// here for what it does not know, so iOS, the server and the JVMs answer the same.
//
// The rules of a bridge hold: it blocks its thread (Kotlin's `NativeEngine.request` is `suspend`),
// failures say their kind, and a method that takes a path or opens a port must be in the server's
// `RESERVED` — none of these does.

use crate::env::android::AndroidEnv as Real;
use crate::{abx, connect, plugin, alarm, autoeq, backup, blend, collection, convolve, dav, far, hum, noise, lyrics, color, lights, devices, feeds, friends, games, get_runtime, insight, matcher, metrics, open_sources, playlists, chromecast, recognize, romanize, serialize_result, session, sounds, voice, youtube};
use crate::spotify::described;
use serde::de::DeserializeOwned;
use serde_json::{json, Value};

/// Every method answered here, for `ffi::METHODS`'s test and the header.
pub const METHODS: &[&str] = &[
    "giveMemoryBack",
    "setProxy",
    "romanize",
    "furigana",
    "listenAgain",
    "spotifyRecentPlays",
    "topGenres",
    "backupKey",
    "backupSeal",
    "backupOpen",
    "devicesNewKey",
    "devicesJoin",
    "devicesPoll",
    "devicesPublish",
    "devicesPlace",
    "devicesSend",
    "devicesLeave",
    "connectJoin",
    "connectPoll",
    "connectPublish",
    "connectSend",
    "connectLeave",
    "friendsNewKey",
    "friendsLink",
    "friendsReadLink",
    "codeRead",
    "codeDraw",
    "matchCheck",
    "matchAgain",
    "friendsJoin",
    "friendsPoll",
    "friendsState",
    "friendsChat",
    "friendsDo",
    "friendsLeave",
    "homeJoin",
    "homeState",
    "homePoll",
    "homeLeave",
    "ytmTrack",
    "ytmRadio",
    "ytmSignIn",
    "ytmSignOut",
    "ytmLibrary",
    "ytmSyncHistory",
    "ytmPlaylist",
    "ytmLike",
    "ytmCreatePlaylist",
    "ytmAddToPlaylist",
    "nonMusic",
    "memories",
    "repeatedSongs",
    "smartPlaylist",
    "listeningCalendar",
    "listeningMoment",
    "listeningDay",
    "songStory",
    "accentOf",
    "alarmNext",
    "lights",
    "lightsHear",
    "lightsDevices",
    "discord",
    "openStream",
    "chromecasts",
    "chromecast",
    "addressFacing",
    "playlistRead",
    "playlistFind",
    "playlistCsv",
    "recognize",
    "recognized",
    "forgetSong",
    "radioStations",
    "radioTitle",
    "podcastSearch",
    "bookSearch",
    "topCountries",
    "albumsSoon",
    "podcastTop",
    "podcastShow",
    "podcastLatest",
    "follows",
    "follow",
    "episodeHeard",
    "opmlExport",
    "opmlImport",
    "feedsExport",
    "feedsApply",
    "feedsMerge",
    "guessGame",
    "tundle",
    "tundlePlay",
    "tundleOwn",
    "tundleOwnPlay",
    "tundleSuggest",
    "tundleExport",
    "tundleApply",
    "tundleMerge",
    "songInsight",
    "songListen",
    "songMix",
    "songsFlow",
    "songsSound",
    "songGoesWith",
    "soundsKeep",
    "soundsHere",
    "soundsMissing",
    "coresToSpare",
    "soundsWish",
    "soundsEdit",
    "soundsKinds",
    "songsDescribe",
    "soundsSession",
    "soundsMap",
    "songsForSteps",
    "soundsTwins",
    "voiceState",
    "voiceModel",
    "voiceStart",
    "voiceStop",
    "farListen",
    "davScan",
    "davLook",
    "davCover",
    "davOpen",
    "farVoice",
    "voiceForget",
    "voiceTrim",
    "streamCacheMost",
    "voiceLevels",
    "voicePart",
    "mashup",
    "noisePlay",
    "noiseFile",
    "toneFile",
    "abxMake",
    "eqRead",
    "impulseRead",
    "humFind",
    "scrobblesBring",
    "scrobblesState",
    "scrobblesStop",
    "collectionRead",
    "recordSides",
    "usualSetlist",
    "sessionStart",
    "sessionState",
    "sessionStop",
    "chapters",
    "chaptersKeep",
    "chaptersFind",
    "cueRead",
    "cueWrite",
    "djExport",
    "lyricsKeep",
    "lyricsKept",
    "lyricsFind",
    "lyricsLine",
    "lyricsWork",
    "tasteWrite",
    "tasteBlend",
    "pluginLook",
    "pluginInstall",
    "plugins",
    "pluginEnable",
    "pluginUninstall",
    "pluginAsk",
    "pluginDraw",
    "pluginRest",
];

fn far_server(args: &Value) -> Result<far::Server, String> {
    Ok(far::Server { base: arg(args, "server")?, session: arg(args, "session")? })
}

fn arg<T: DeserializeOwned>(args: &Value, key: &str) -> Result<T, String> {
    serde_json::from_value(args[key].clone()).map_err(|e| format!("{key}: {e}"))
}

fn done<E: std::fmt::Display + crate::errors::Classify>(result: Result<(), E>) -> String {
    serialize_result(result.map(|()| json!({ "success": true })))
}

/// The songs the games are made of, the ones played most, and the time it is.
async fn most_played() -> Result<(Vec<metrics::Event>, i64), crate::env::EnvError> {
    let now = <Real as crate::env::Env>::now_ms();
    let rules = metrics::smart::Rules { most: 150, ..Default::default() };
    let events = metrics::load_since::<Real>(i64::MIN).await?;
    Ok((metrics::smart::songs(&events, &rules, &Default::default(), now), now))
}

/// Half a year of plays, or everything when that is hardly anything.
async fn recent_taste(name: &str) -> Result<blend::Taste, crate::env::EnvError> {
    let since = <Real as crate::env::Env>::now_ms() - 182 * 86_400_000;
    let recent = blend::taste(name, &metrics::load_taste::<Real>(since).await?);
    if recent.songs.len() >= 10 {
        return Ok(recent);
    }
    Ok(blend::taste(name, &metrics::load_taste::<Real>(i64::MIN).await?))
}

/// Of the songs played most, the ones that would follow `track_id` best.
async fn goes_with(track_id: &str, most: usize) -> Result<Vec<Value>, crate::env::EnvError> {
    let Some(song) = insight::known::<Real>(track_id).await else { return Ok(Vec::new()) };
    let now = <Real as crate::env::Env>::now_ms();
    let rules = metrics::smart::Rules { most: 800, ..Default::default() };
    let events = metrics::smart::songs(&metrics::load_taste::<Real>(i64::MIN).await?, &rules, &Default::default(), now);
    let title = events.iter().find(|e| e.track_id == track_id).map(|e| crate::search::fold(&e.track_name));
    let mut found = Vec::new();
    for event in events {
        // Another recording of the same song goes with it all too well.
        if event.track_id == track_id || title.as_ref() == Some(&crate::search::fold(&event.track_name)) {
            continue;
        }
        if let Some(other) = insight::known::<Real>(&event.track_id).await {
            let score = insight::follows(&song, &other);
            // Under this neither the key nor the beat fits.
            if score >= 0.6 {
                found.push((score, other.bpm, other.key, event));
            }
        }
    }
    found.sort_by(|a, b| b.0.total_cmp(&a.0));
    found.truncate(most);
    Ok(found.into_iter().map(|(score, bpm, key, song)| json!({ "song": song, "bpm": bpm, "key": key, "score": score })).collect())
}

/// One's music by how it sounds: what has been listened to, and what is guessed of the rest of the history and
/// of the songs the caller has (`others`: one's likes).
async fn my_sounds(others: Vec<sounds::Song>) -> Result<Vec<sounds::Sound>, crate::env::EnvError> {
    let heard = sounds::all::<Real>().await;
    let played = metrics::load_taste::<Real>(i64::MIN).await?;
    let told = described::known::<Real>().await?;
    Ok(sounds::with_guesses(&heard, others.into_iter().chain(played.iter().rev().map(sounds::Song::from)), &told.songs))
}

/// `None` when it is not one of [`METHODS`].
pub fn answer(method: &str, args: &Value) -> Option<String> {
    if !METHODS.contains(&method) {
        return None;
    }
    Some(match run(method, args) {
        Ok(json) => json,
        // An argument that does not read: the caller's bug, never worth a retry.
        Err(why) => serialize_result::<(), _>(Err(why)),
    })
}

/// Listens to `path` once and keeps what was heard; the next time it only reads it.
#[cfg(feature = "engine")]
fn listen(track_id: &str, path: &str) -> Result<Option<insight::Insight>, crate::engine::EngineError> {
    let rt = get_runtime();
    if let Some(known) = rt.block_on(insight::known::<Real>(track_id)).filter(|k| k.is_whole()) {
        return Ok(Some(known));
    }
    let heard = crate::engine::bpm::listen::<Real>(path)?;
    if let Some(heard) = &heard {
        // Not kept, it is listened to again another time.
        let _ = rt.block_on(insight::keep::<Real>(track_id, heard));
    }
    Ok(heard)
}

#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct Mashup {
    #[serde(skip_serializing_if = "Option::is_none")]
    path: Option<String>,
    part: f32,
}

/// Starts it the first time it is asked for, and from then on says how it goes. One at a time: a new one stops the other.
fn mashup(dir: &str, voice: &str, base: &str) -> Result<Mashup, String> {
    struct Going {
        what: String,
        part: f32,
        failed: Option<String>,
    }
    static NOW: std::sync::Mutex<Option<Going>> = std::sync::Mutex::new(None);
    let folder = std::path::Path::new(dir);
    let path = crate::voice::mashup::path_of(folder, voice, base);
    if path.is_file() {
        voice::touch(&path);
        return Ok(Mashup { path: Some(path.to_string_lossy().into_owned()), part: 1.0 });
    }
    let what = path.to_string_lossy().into_owned();
    let mut now = crate::locked(&NOW);
    if let Some(going) = now.as_ref().filter(|g| g.what == what) {
        if let Some(why) = going.failed.clone() {
            // Said once; asked again, it is tried again.
            *now = None;
            return Err(why);
        }
        return Ok(Mashup { path: None, part: going.part });
    }
    *now = Some(Going { what: what.clone(), part: 0.0, failed: None });
    drop(now);
    let (folder, voice, base) = (folder.to_path_buf(), voice.to_string(), base.to_string());
    std::thread::Builder::new().name("mashup".into()).spawn(move || {
        let rt = get_runtime();
        let of = |id: &str| rt.block_on(async { insight::known::<Real>(id).await.zip(voice::singing::<Real>(id).await) });
        let made = of(&voice).zip(of(&base)).ok_or_else(|| "not taken apart yet".to_string()).and_then(|(v, b)| {
            let song = |id, s| {
                let (heard, sung): &(insight::Insight, voice::Singing) = s;
                crate::voice::mashup::Song { id, heard, sung }
            };
            crate::voice::mashup::make(&folder, &song(&voice, &v), &song(&base, &b), |part| {
                match crate::locked(&NOW).as_mut().filter(|g| g.what == what) {
                    Some(going) => {
                        going.part = part.min(0.99);
                        true
                    }
                    None => false,
                }
            })
        });
        if let Some(going) = crate::locked(&NOW).as_mut().filter(|g| g.what == what) {
            going.failed = made.err();
        }
    }).map_err(|e| e.to_string())?;
    Ok(Mashup { path: None, part: 0.0 })
}

fn run(method: &str, args: &Value) -> Result<String, String> {
    let rt = get_runtime();
    Ok(match method {
        "setProxy" => done(crate::proxy::choose(&arg::<String>(args, "address")?)),
        "giveMemoryBack" => {
            crate::memory::give_back();
            done(Ok::<_, String>(()))
        }
        // {trackId} → insight::Insight, or null for a song not listened to yet
        "songInsight" => serialize_result::<_, String>(Ok(rt.block_on(insight::known::<Real>(&arg::<String>(args, "trackId")?)))),
        // {trackId, path} → the same, listening to the file (or URL) when it had not been; needs the engine
        #[cfg(feature = "engine")]
        "songListen" => serialize_result(listen(&arg::<String>(args, "trackId")?, &arg::<String>(args, "path")?)),
        #[cfg(not(feature = "engine"))]
        "songListen" => serialize_result::<Option<insight::Insight>, _>(Err("this build has no audio engine (feature engine)")),
        // {from, to} (track ids) → insight::Mix, or null where one of them has not been listened to
        "songMix" => {
            let from = rt.block_on(insight::known::<Real>(&arg::<String>(args, "from")?));
            let to = rt.block_on(insight::known::<Real>(&arg::<String>(args, "to")?));
            let sung = ["from", "to"].map(|which| args[which].as_str().and_then(|id| rt.block_on(voice::singing::<Real>(id))));
            let [first, second] = &sung;
            let sings: [insight::Sings; 2] = [&|a, b| first.as_ref()?.sings(a, b), &|a, b| second.as_ref()?.sings(a, b)];
            serialize_result::<_, String>(Ok(from.zip(to).and_then(|(from, to)| insight::mix(&from, &to, sings))))
        }
        // {trackIds, shape?, artists?} → {order: [index], heard: how many could be placed, before and after: how smooth it was and is,
        // songs: [{bpm, key, energy}] as asked}. Without a shape the first song stays where it is
        "songsFlow" => {
            let ids: Vec<String> = arg(args, "trackIds")?;
            let songs = rt.block_on(async {
                let mut songs = Vec::with_capacity(ids.len());
                for id in &ids {
                    songs.push(insight::known::<Real>(id).await);
                }
                songs
            });
            let heard = songs.iter().flatten().count();
            let was: Vec<usize> = (0..songs.len()).collect();
            let order = match args.get("shape").filter(|s| !s.is_null()) {
                None => insight::flowing_order(&songs),
                Some(_) => sounds::set::arrange(&songs, &arg::<Vec<String>>(args, "artists")?, arg(args, "shape")?),
            };
            let (before, after) = (sounds::set::smoothness(&songs, &was), sounds::set::smoothness(&songs, &order));
            let told: Vec<_> = songs
                .iter()
                .map(|s| json!({ "bpm": s.as_ref().and_then(|s| s.bpm), "key": s.as_ref().and_then(|s| s.key), "energy": s.as_ref().and_then(|s| Some(s.sound.as_ref()?.energy)) }))
                .collect();
            serialize_result::<_, String>(Ok(json!({ "order": order, "heard": heard, "before": before, "after": after, "songs": told })))
        }
        // {trackIds} → [{bpm, key, energy}], each null in what is not known of it
        "songsSound" => {
            let mut told = Vec::new();
            for id in arg::<Vec<String>>(args, "trackIds")? {
                let song = rt.block_on(insight::known::<Real>(&id));
                let energy = song.as_ref().and_then(|s| Some(s.sound.as_ref()?.energy));
                told.push(json!({ "bpm": song.as_ref().and_then(|s| s.bpm), "key": song.as_ref().and_then(|s| s.key), "energy": energy }));
            }
            serialize_result::<_, String>(Ok(told))
        }
        // {trackId, most} → [{song: event, bpm, key, score}]: what goes well after it, of what has been played and heard
        "songGoesWith" => {
            let (id, most) = (arg::<String>(args, "trackId")?, arg::<usize>(args, "most")?);
            serialize_result(rt.block_on(goes_with(&id, most)))
        }
        // {songs: [sounds::Song]} → how many of them had been listened to and are in one's sounds from now on
        "soundsKeep" => serialize_result(rt.block_on(sounds::keep::<Real>(arg(args, "songs")?))),
        // {ids} (the device's own songs that are there) → how many others were let go of
        "soundsHere" => {
            let ids: std::collections::HashSet<String> = arg::<Vec<String>>(args, "ids")?.into_iter().collect();
            serialize_result(rt.block_on(sounds::still_here::<Real>(&ids)))
        }
        // {} → how many heavy things are worth doing side by side here
        "coresToSpare" => serialize_result::<_, String>(Ok(crate::cores::to_spare())),
        // {ids} → those of them not among one's sounds
        "soundsMissing" => {
            let ids: Vec<String> = arg(args, "ids")?;
            let heard = rt.block_on(sounds::all::<Real>());
            let heard: std::collections::HashSet<&str> = heard.iter().map(|s| s.song.track_id.as_str()).collect();
            serialize_result::<_, String>(Ok(ids.into_iter().filter(|id| !heard.contains(id.as_str())).collect::<Vec<_>>()))
        }
        // {text, others, most, seed} → sounds::wish::Granted
        "soundsWish" => {
            let (text, most, seed): (String, usize, u64) = (arg(args, "text")?, arg(args, "most")?, arg(args, "seed")?);
            serialize_result(rt.block_on(my_sounds(arg(args, "others")?)).map(|songs| sounds::wish::grant(&text, &songs, most, seed)))
        }
        // {text, songs, others, most, seed} → sounds::edit::Edited
        "soundsEdit" => {
            let (text, most, seed): (String, usize, u64) = (arg(args, "text")?, arg(args, "most")?, arg(args, "seed")?);
            let songs: Vec<sounds::Song> = arg(args, "songs")?;
            let mut others: Vec<sounds::Song> = arg(args, "others")?;
            others.extend(songs.iter().cloned());
            serialize_result(rt.block_on(my_sounds(others)).map(|all| sounds::edit::edit(&text, &songs, &all, most, seed)))
        }
        // {songs} → sounds::edit::Kinds, by what is known of them already
        "soundsKinds" => {
            let songs: Vec<sounds::Song> = arg(args, "songs")?;
            let ids = songs.iter().map(|s| s.track_id.clone()).collect();
            serialize_result(rt.block_on(async {
                let all = my_sounds(songs).await?;
                Ok::<_, crate::env::EnvError>(sounds::edit::kinds(&ids, &all, &*described::known::<Real>().await?))
            }))
        }
        // {trackIds, language, most} → how many of them nothing is known of still
        "songsDescribe" => {
            let (ids, language, most): (Vec<String>, String, usize) = (arg(args, "trackIds")?, arg(args, "language")?, arg(args, "most")?);
            serialize_result(rt.block_on(crate::spotify::client::get_spotify_client().describe(&ids, &language, most)))
        }
        // {minutes, shape, first (a track id, or ""), others, seed} → [sounds::Song]
        "soundsSession" => {
            let (minutes, shape, seed): (u32, sounds::set::Shape, u64) = (arg(args, "minutes")?, arg(args, "shape")?, arg(args, "seed")?);
            let first: String = arg(args, "first")?;
            serialize_result(rt.block_on(my_sounds(arg(args, "others")?)).map(|songs| {
                let first = songs.iter().position(|s| s.song.track_id == first);
                let set = sounds::set::plan(&songs, &vec![0.5; songs.len()], minutes, shape, first, seed);
                set.into_iter().map(|i| songs[i].song.clone()).collect::<Vec<_>>()
            }))
        }
        // {} → sounds::map::Map, of what has been listened to
        "soundsMap" => serialize_result::<_, String>(Ok(rt.block_on(async {
            let heard = sounds::with_guesses(&sounds::all::<Real>().await, [], &Default::default());
            sounds::map::draw::<Real>(&heard).await
        }))),
        // {steps: a minute, most} → [{song, bpm, speed}]
        "songsForSteps" => {
            let (steps, most): (f32, usize) = (arg(args, "steps")?, arg(args, "most")?);
            serialize_result::<_, String>(Ok(sounds::pace::for_steps(&rt.block_on(sounds::all::<Real>()), steps, most)))
        }
        // The same recording under several ids → [[song]]
        "soundsTwins" => serialize_result::<_, String>(Ok(rt.block_on(sounds::pace::twins::<Real>()))),
        // {dir, trackId, parts?: every part on its own, or the voice alone} → voice::Progress and whether the network is there. Being asked for, the song is not the first to go
        "voiceState" => {
            let dir: String = arg(args, "dir")?;
            let dir = std::path::Path::new(&dir);
            let state = voice::progress(dir, &arg::<String>(args, "trackId")?, args["parts"] == true);
            if let Some(path) = &state.path {
                voice::touch(std::path::Path::new(path));
            }
            serialize_result::<_, String>(Ok(json!({ "song": state, "model": voice::has_model(dir), "possible": voice::POSSIBLE })))
        }
        // {dir}: brings the network (13 MB) when it is not there
        "voiceModel" => done(rt.block_on(voice::fetch_model::<Real>(std::path::Path::new(&arg::<String>(args, "dir")?)))),
        // {dir, trackId, uri, parts?}: starts separating it, on a thread of its own; `voiceState` says how it goes
        #[cfg(feature = "engine")]
        "voiceStart" => {
            let (dir, id, uri): (String, String, String) = (arg(args, "dir")?, arg(args, "trackId")?, arg(args, "uri")?);
            let parts = args["parts"] == true;
            let started = std::thread::Builder::new().name("voice".into()).spawn(move || {
                // What went wrong is in its state.
                let _ = voice::separate::<Real>(std::path::Path::new(&dir), &id, &uri, parts);
            });
            done(started.map(|_| ()).map_err(|e| crate::env::EnvError::Other(e.to_string())))
        }
        #[cfg(not(feature = "engine"))]
        "voiceStart" => serialize_result::<(), _>(Err("this build has no audio engine (feature engine)")),
        // {door: {base, user, password}, excluded: [path], known: {path: stamp}} → [dav::Song]
        "davScan" => {
            let (excluded, known) = (arg(args, "excluded")?, arg(args, "known")?);
            serialize_result(rt.block_on(dav::scan::<Real>(arg(args, "door")?, excluded, known)))
        }
        // {door}: whether the folder can be read
        "davLook" => done(rt.block_on(dav::look::<Real>(&arg(args, "door")?))),
        // {door, path} → tags::Cover, or null
        "davCover" => serialize_result(rt.block_on(dav::cover::<Real>(arg(args, "door")?, &arg::<String>(args, "path")?))),
        // {door, path} → this device's own address for it, or null while the local server is not running
        "davOpen" => serialize_result::<_, String>(Ok(dav::open::<Real>(&arg(args, "door")?, &arg::<String>(args, "path")?))),
        // {server, session, trackId, uri} → what one's own server hears in the song, kept here too
        "farListen" => serialize_result(rt.block_on(far::listen::<Real>(&far_server(args)?, &arg::<String>(args, "trackId")?, &arg::<String>(args, "uri")?))),
        // {server, session, dir, trackId, uri, parts?}: `voiceStart`, done by it; the song has been read when this answers
        "farVoice" => {
            let dir: String = arg(args, "dir")?;
            let begun = far::separate::<Real>(far_server(args)?, std::path::Path::new(&dir), &arg::<String>(args, "trackId")?, &arg::<String>(args, "uri")?, args["parts"] == true);
            done(begun.map_err(crate::env::EnvError::Other))
        }
        // {trackId}: gives up on it, or forgets that it failed
        "voiceStop" => {
            voice::stop(&arg::<String>(args, "trackId")?);
            done::<crate::env::EnvError>(Ok(()))
        }
        // {dir, trackId}: another recording is played under that id now
        "voiceForget" => {
            rt.block_on(voice::forget::<Real>(std::path::Path::new(&arg::<String>(args, "dir")?), &arg::<String>(args, "trackId")?));
            done::<crate::env::EnvError>(Ok(()))
        }
        // {dir, most} → the bytes the songs take after letting go of those sung longest ago
        "streamCacheMost" => {
            let (root, most) = (arg::<String>(args, "cacheRoot")?, arg(args, "most")?);
            crate::server::cache::set_most(most);
            serialize_result::<_, String>(Ok(rt.block_on(async {
                crate::server::cache::sweep(&root, most).await;
                crate::server::cache::size(&root).await
            })))
        }
        "voiceTrim" => serialize_result::<_, String>(Ok(voice::trim(std::path::Path::new(&arg::<String>(args, "dir")?), arg(args, "most")?))),
        // {dir, trackId, part: 0 drums, 1 bass, 2 the rest, 3 the voice} → the path of its own stereo file, for whoever asks to keep and delete
        "voicePart" => serialize_result(voice::part_alone(
            std::path::Path::new(&arg::<String>(args, "dir")?),
            &arg::<String>(args, "trackId")?,
            arg::<usize>(args, "part")?.min(3),
        )),
        // {dir, voice, base: track ids, both taken apart} → its path when it is made, or how much of it is, 0 to 1; asked again until then
        "mashup" => serialize_result(mashup(&arg::<String>(args, "dir")?, &arg::<String>(args, "voice")?, &arg::<String>(args, "base")?)),
        // {sound: noise::Sound or null, level}: on an output of its own
        #[cfg(feature = "desktop-audio")]
        "noisePlay" => done(noise::play(arg(args, "sound")?, arg(args, "level")?).map_err(crate::env::EnvError::Other)),
        #[cfg(not(feature = "desktop-audio"))]
        "noisePlay" => serialize_result::<(), _>(Err("this build has no audio engine (feature desktop-audio)")),
        // {dir, sound} → the path of a file to loop ; {dir, hz, db, ear: 0 or 1} → that of a tone
        "noiseFile" => serialize_result(noise::file(std::path::Path::new(&arg::<String>(args, "dir")?), arg(args, "sound")?).map_err(|e| crate::env::EnvError::Storage(e.to_string()))),
        "toneFile" => serialize_result(
            noise::tone(std::path::Path::new(&arg::<String>(args, "dir")?), arg(args, "hz")?, arg(args, "db")?, arg(args, "ear")?).map_err(|e| crate::env::EnvError::Storage(e.to_string())),
        ),
        // {dir, uri, atMs, take: abx::Taken} → abx::Pair
        "abxMake" => serialize_result(abx::make::<Real>(std::path::Path::new(&arg::<String>(args, "dir")?), &arg::<String>(args, "uri")?, arg(args, "atMs")?, arg(args, "take")?)),
        // {text} → a ParametricEQ.txt
        "eqRead" => serialize_result(autoeq::read(&arg::<String>(args, "text")?)),
        // {wav: base64} → convolve::About
        "impulseRead" => serialize_result(
            base64::Engine::decode(&base64::engine::general_purpose::STANDARD, arg::<String>(args, "wav")?)
                .map_err(|e| e.to_string())
                .and_then(|bytes| convolve::about(&bytes)),
        ),
        // {url?, file?: base64} → plugin::Installed, not installed yet
        "pluginLook" => {
            let file = match arg::<Option<String>>(args, "file")? {
                Some(file) => Some(base64::Engine::decode(&base64::engine::general_purpose::STANDARD, file).map_err(|e| e.to_string())?),
                None => None,
            };
            serialize_result(rt.block_on(plugin::look::<Real>(arg(args, "url")?, file)))
        }
        "pluginInstall" => serialize_result(rt.block_on(plugin::install::<Real>(&arg::<String>(args, "sha256")?))),
        "plugins" => serialize_result(rt.block_on(plugin::list::<Real>())),
        "pluginEnable" => done(rt.block_on(plugin::set_enabled::<Real>(&arg::<String>(args, "id")?, arg(args, "enabled")?))),
        "pluginUninstall" => done(rt.block_on(plugin::uninstall::<Real>(&arg::<String>(args, "id")?))),
        // {id, kind, song: addon::TrackQuery} → by kind, or null
        "pluginAsk" => serialize_result(rt.block_on(plugin::ask::<Real>(&arg::<String>(args, "id")?, arg(args, "kind")?, &arg(args, "song")?))),
        // {id, width, height, moment} → a .bmp in base64
        "pluginDraw" => serialize_result(rt.block_on(plugin::draw::<Real>(&arg::<String>(args, "id")?, arg(args, "width")?, arg(args, "height")?, arg(args, "moment")?))),
        "pluginRest" => {
            plugin::rest(&arg::<String>(args, "id")?);
            done::<String>(Ok(()))
        }
        // {notes, stepMs, songs, most} → [hum::Hummed]
        "humFind" => serialize_result::<_, String>(Ok(rt.block_on(hum::find::<Real>(
            &arg::<Vec<u16>>(args, "notes")?,
            arg(args, "stepMs")?,
            arg(args, "songs")?,
            arg(args, "most")?,
        )))),
        // {from: scrobble::past::From, user, key}: everything they ever scrobbled, on a thread of its own
        "scrobblesBring" => {
            let begun = crate::scrobble::past::start::<Real>(arg(args, "from")?, arg(args, "user")?, arg(args, "key")?);
            serialize_result::<_, String>(Ok(json!({ "begun": begun })))
        }
        "scrobblesState" => serialize_result::<_, String>(Ok(crate::scrobble::past::progress())),
        "scrobblesStop" => {
            crate::scrobble::past::stop();
            done::<crate::env::EnvError>(Ok(()))
        }
        // {text} → [collection::Record] ; {releaseId} → songs on each side ; {artist, key} → collection::Usual
        "collectionRead" => serialize_result::<_, String>(Ok(collection::records(&arg::<String>(args, "text")?))),
        "recordSides" => serialize_result(rt.block_on(collection::sides_of::<Real>(arg(args, "releaseId")?))),
        "usualSetlist" => serialize_result(rt.block_on(collection::usual::<Real>(&arg::<String>(args, "artist")?, &arg::<String>(args, "key")?))),
        // {ask: session::Ask, uri}: goes through a long recording, on a thread of its own; `sessionState` says how it goes
        #[cfg(feature = "engine")]
        "sessionStart" => {
            let (ask, uri): (session::Ask, String) = (arg(args, "ask")?, arg(args, "uri")?);
            let started = std::thread::Builder::new().name("session".into()).spawn(move || drop(session::go_through::<Real>(ask, &uri)));
            done(started.map(|_| ()).map_err(|e| crate::env::EnvError::Other(e.to_string())))
        }
        #[cfg(not(feature = "engine"))]
        "sessionStart" => serialize_result::<(), _>(Err("this build has no audio engine (feature engine)")),
        "sessionState" => serialize_result::<_, String>(Ok(session::progress(&arg::<String>(args, "trackId")?))),
        "sessionStop" => {
            session::stop();
            done::<crate::env::EnvError>(Ok(()))
        }
        // {trackId} → [session::Chapter] ; {trackId, chapters}
        "chapters" => serialize_result::<_, String>(Ok(rt.block_on(session::chapters::<Real>(&arg::<String>(args, "trackId")?)))),
        "chaptersKeep" => done(rt.block_on(session::keep::<Real>(&arg::<String>(args, "trackId")?, &arg::<Vec<session::Chapter>>(args, "chapters")?))),
        // {trackId, path} → [session::Chapter]: the kept ones, or its author's
        "chaptersFind" => serialize_result::<_, String>(Ok(rt.block_on(crate::chapters::of::<Real>(&arg::<String>(args, "trackId")?, &arg::<String>(args, "path")?)))),
        // {text} → [session::Chapter] ; {file, title, chapters} → text
        "cueRead" => serialize_result::<_, String>(Ok(session::read_cue(&arg::<String>(args, "text")?))),
        "cueWrite" => serialize_result::<_, String>(Ok(session::write_cue(
            &arg::<String>(args, "file")?,
            &arg::<String>(args, "title")?,
            &arg::<Vec<session::Chapter>>(args, "chapters")?,
        ))),
        // {format, name, songs: [export::dj::Song]} → the file's text
        "djExport" => {
            let songs: Vec<crate::export::dj::Song> = arg(args, "songs")?;
            let songs = rt.block_on(async {
                let mut with = Vec::with_capacity(songs.len());
                for song in songs {
                    let heard = insight::known::<Real>(&song.track_id).await;
                    with.push((song, heard));
                }
                with
            });
            serialize_result::<_, String>(Ok(crate::export::dj::write(arg(args, "format")?, &arg::<String>(args, "name")?, &songs)))
        }
        // {trackId} → voice::Singing, or null
        "voiceLevels" => serialize_result::<_, String>(Ok(rt.block_on(voice::singing::<Real>(&arg::<String>(args, "trackId")?)))),
        // {words: {trackId, title, artist, text}, lyrics: any} ; {trackId} → what was kept, or null ; {query, most} → [lyrics::Line]
        "lyricsKeep" => done(rt.block_on(lyrics::keep::<Real>(&arg(args, "words")?, &arg(args, "lyrics")?))),
        "lyricsKept" => serialize_result::<_, String>(Ok(rt.block_on(lyrics::kept::<Real>(&arg::<String>(args, "trackId")?)))),
        "lyricsFind" => serialize_result(rt.block_on(lyrics::find::<Real>(&arg::<String>(args, "query")?, arg(args, "most")?))),
        // {text, query} → the line of the lyrics that says it, or null
        "lyricsLine" => serialize_result::<_, String>(Ok(lyrics::line_of(&arg::<String>(args, "text")?, &arg::<String>(args, "query")?))),
        // {prefix, target} → the number LRCLIB asks for to publish, as text, or null
        "lyricsWork" => serialize_result::<_, String>(Ok(lyrics::work(&arg::<String>(args, "prefix")?, &arg::<String>(args, "target")?).map(|n| n.to_string()))),
        // {name} → {text, songs}: what one has been playing, to give somebody
        "tasteWrite" => {
            let name: String = arg(args, "name")?;
            serialize_result(rt.block_on(recent_taste(&name)).map(|t| json!({ "text": blend::write(&t), "songs": t.songs.len() })))
        }
        // {text} → blend::Blend with whoever wrote it, or null when there is no taste in it
        "tasteBlend" => match blend::read(&arg::<String>(args, "text")?) {
            None => serialize_result::<Option<blend::Blend>, String>(Ok(None)),
            Some(theirs) => serialize_result(rt.block_on(recent_taste("")).map(|mine| blend::blend(&mine, &theirs))),
        },
        // {lines: [string]} → [string|null]
        "romanize" => serialize_result::<_, String>(Ok(romanize::lines(&arg::<Vec<String>>(args, "lines")?))),
        // {lines: [string]} → [[{at, len, say}]]
        "furigana" => serialize_result::<_, String>(Ok(romanize::readings(&arg::<Vec<String>>(args, "lines")?))),
        // {zone, songs, shortcuts} → {songs: [event], shortcuts: [{kind,id,name,subtitle,imageUrl}]}
        "listenAgain" => {
            let zone = arg(args, "zone").unwrap_or_default();
            let (songs, shortcuts) = (arg(args, "songs")?, arg(args, "shortcuts")?);
            let now = <Real as crate::env::Env>::now_ms();
            let events = rt.block_on(metrics::load_taste::<Real>(now - metrics::again::WINDOW_MS));
            serialize_result(events.map(|e| metrics::again::compute(&e, now, &zone, songs, shortcuts)))
        }

        // {} → {read, added, duplicates}: the account's last plays anywhere, into the history
        "spotifyRecentPlays" => {
            serialize_result(rt.block_on(metrics::recent::sync(crate::spotify::client::get_spotify_client())))
        }

        // {artists: [{name, plays}], ask} → {genres: [{name, percent}], pending}; asks MusicBrainz
        "topGenres" => {
            let artists: Vec<metrics::genres::Artist> = arg(args, "artists")?;
            serialize_result(rt.block_on(metrics::genres::top::<Real>(&artists, arg(args, "ask")?)))
        }

        // {id} → {cuts: [[startMs, endMs]], videoMs}: what of a video is not its song
        "nonMusic" => serialize_result(rt.block_on(youtube::segments::non_music::<Real>(&arg::<String>(args, "id")?))),
        // {most} → {thisWeek: [event], since, forgotten: [event], thisDay: [{years, songs: [event]}]}
        "memories" => {
            let (most, now) = (arg(args, "most")?, <Real as crate::env::Env>::now_ms());
            let events = rt.block_on(metrics::load_since::<Real>(i64::MIN));
            serialize_result(events.map(|e| metrics::memories::compute(&e, now, most)))
        }
        // {rules, liked: [id]} → [event], the last play of each song
        "smartPlaylist" => {
            let (rules, liked) = (arg::<metrics::smart::Rules>(args, "rules")?, arg(args, "liked")?);
            let events = rt.block_on(metrics::load_since::<Real>(i64::MIN));
            serialize_result(events.map(|e| metrics::smart::songs(&e, &rules, &liked, <Real as crate::env::Env>::now_ms())))
        }
        // {zone, days} → {today, minutes: [n]}
        "listeningCalendar" => {
            let (zone, days, now) = (arg(args, "zone")?, arg::<i64>(args, "days")?, <Real as crate::env::Env>::now_ms());
            // A day more than asked for: today is a day too, and began before now.
            let events = rt.block_on(metrics::load_since::<Real>(now - (days.clamp(1, 3_660) + 1) * 86_400_000));
            serialize_result(events.map(|e| metrics::smart::calendar(&e, &zone, now, days)))
        }
        // {zone, most} → {part: 0 night, 1 morning, 2 afternoon, 3 evening, songs: [event]}: what is played at this hour
        "listeningMoment" => {
            let (zone, most, now) = (arg(args, "zone")?, arg(args, "most")?, <Real as crate::env::Env>::now_ms());
            let events = rt.block_on(metrics::load_since::<Real>(i64::MIN));
            serialize_result(events.map(|e| metrics::diary::moment(&e, &zone, now, most)))
        }
        // {zone, day: days since 1970} → [event], as they were played
        "listeningDay" => {
            let (zone, day): (_, i64) = (arg(args, "zone")?, arg(args, "day")?);
            // No zone is a whole day away.
            let events = rt.block_on(metrics::load_since::<Real>(day.saturating_sub(1).saturating_mul(86_400_000)));
            serialize_result(events.map(|e| metrics::diary::day(&e, &zone, day)))
        }
        // {zone, name, artist} → what the history says of a song (`metrics::diary::Story`)
        "songStory" => {
            let (name, artist): (String, String) = (arg(args, "name")?, arg(args, "artist")?);
            let (zone, now) = (arg(args, "zone")?, <Real as crate::env::Env>::now_ms());
            let events = rt.block_on(metrics::load_since::<Real>(i64::MIN));
            serialize_result(events.map(|e| metrics::diary::story(&e, &zone, now, &name, &artist)))
        }
        // {pixels: [0xAARRGGBB]} → the accent in them, or null
        "accentOf" => serialize_result(Ok::<_, String>(color::accent(&arg::<Vec<i32>>(args, "pixels")?))),
        // {beat, cover, colour: 0xRRGGBB, playing, address}: the desk's lights from now on
        "lights" => {
            lights::set(serde_json::from_value(args.clone()).map_err(|e| e.to_string())?);
            done(Ok::<_, String>(()))
        }
        // {rate, samples: base64 of mono s16le} → the colour to show, 0xRRGGBB
        "lightsHear" => {
            let heard: Vec<f32> = recognize::samples_in(&arg::<String>(args, "samples")?)?.iter().map(|s| *s as f32 / 32_768.0).collect();
            serialize_result(Ok::<_, String>(lights::hear(arg(args, "rate")?, &heard)))
        }
        // {address} → what an OpenRGB server there has, by name
        "lightsDevices" => serialize_result(lights::devices(&arg::<String>(args, "address")?)),
        // {app, title, artist, album, cover, startedMs, durationMs}: what the Discord profile shows; no title, nothing
        "discord" => {
            #[cfg(not(any(target_os = "android", target_os = "ios")))]
            crate::discord::show(serde_json::from_value(args.clone()).map_err(|e| e.to_string())?);
            done(Ok::<_, String>(()))
        }
        // {zone, minutes past midnight, days: bits from Monday or 0} → ms since the epoch
        "alarmNext" => {
            let now = <Real as crate::env::Env>::now_ms();
            serialize_result(Ok::<_, String>(alarm::next(now, &arg(args, "zone")?, arg(args, "minutes")?, arg(args, "days")?)))
        }
        // {waitMs} → [{address, port, name}]
        "chromecasts" => serialize_result(chromecast::search(std::time::Duration::from_millis(arg::<u64>(args, "waitMs")?.min(10_000))).map_err(|e| e.to_string())),
        // {to: address:port, action: play|pause|resume|seek|stop|state, song, positionMs} → {state, positionMs} for `state`
        "chromecast" => {
            let mut song: chromecast::Song = arg(args, "song")?;
            if song.mime.is_empty() {
                let handle = song.url.rsplit('/').next().unwrap_or_default();
                song.mime = crate::server::handles::resolve::<Real>(handle).and_then(|e| e.mime).unwrap_or_else(|| "audio/mp4".into());
            }
            serialize_result(chromecast::act(&arg::<String>(args, "to")?, &arg::<String>(args, "action")?, &song, arg(args, "positionMs")?))
        }
        "addressFacing" => serialize_result(Ok::<_, String>(chromecast::address_facing(&arg::<String>(args, "address")?))),
        // {text: a link, a file or its lines} → {name, songs: [{title, artists, album, durationMs, isrc}]}
        "playlistRead" => serialize_result(rt.block_on(playlists::read::<Real>(&arg::<String>(args, "text")?))),
        // {song} → the YtmTrack that is surely it, or null
        "playlistFind" => serialize_result(Ok::<_, String>(rt.block_on(playlists::find(&arg(args, "song")?)))),
        "playlistCsv" => serialize_result(Ok::<_, String>(playlists::csv(&arg::<Vec<playlists::Song>>(args, "songs")?))),
        // {service, title, artists, durationMs, isrc} → the address of the whole song, or null
        "openStream" => {
            let wanted = matcher::local::Candidate {
                id: String::new(),
                name: arg(args, "title")?,
                artists: arg(args, "artists")?,
                isrc: arg(args, "isrc")?,
                duration_ms: arg(args, "durationMs")?,
            };
            serialize_result(rt.block_on(open_sources::find::<Real>(&arg::<String>(args, "service")?, &wanted)))
        }
        // {samples: base64 of mono s16le at 16 kHz, keep} → {song: {title, artist, isrc, image} or null, waiting}
        "recognize" => {
            let samples = recognize::samples_in(&arg::<String>(args, "samples")?)?;
            serialize_result(rt.block_on(recognize::recognize::<Real>(&samples, arg(args, "keep")?)))
        }
        // {retry} → {songs: [{id, at, title, artist, image}], waiting}
        "recognized" => serialize_result(rt.block_on(recognize::history::<Real>(arg(args, "retry")?))),
        "forgetSong" => done(rt.block_on(feeds::forget::<Real>(&arg::<String>(args, "id")?))),
        // {name, tag, country} → [{id, title, subtitle, image}]
        "radioStations" => {
            let ask = feeds::radio::Ask { name: arg(args, "name")?, tag: arg(args, "tag")?, country: arg(args, "country")? };
            serialize_result(rt.block_on(feeds::radio::stations::<Real>(&ask)))
        }
        "radioTitle" => serialize_result(rt.block_on(feeds::radio::title::<Real>(&arg::<String>(args, "url")?))),
        // {text} → [feeds::Item]: audiobooks, each of which is a podcast to `podcastShow`
        "bookSearch" => serialize_result(rt.block_on(feeds::books::search::<Real>(&arg::<String>(args, "text")?))),
        // {artists: [{name, plays}], ask} → {countries: [{code, plays, artists}], pending}; asks MusicBrainz
        "topCountries" => {
            let artists: Vec<metrics::genres::Artist> = arg(args, "artists")?;
            serialize_result(rt.block_on(metrics::origins::of::<Real>(&artists, arg(args, "ask")?)))
        }
        // {names} → [{id, title, artist, date, kind}]: records announced, soonest first; asks MusicBrainz
        "albumsSoon" => serialize_result(rt.block_on(metrics::origins::soon::<Real>(&arg::<Vec<String>>(args, "names")?))),
        "podcastSearch" => serialize_result(rt.block_on(feeds::podcasts::search::<Real>(&arg::<String>(args, "text")?, &arg::<String>(args, "country")?))),
        "podcastTop" => serialize_result(rt.block_on(feeds::podcasts::top::<Real>(&arg::<String>(args, "country")?))),
        // {feed} → {item, about, episodes: [{id, title, about, publishedAt, durationMs, image, heard, show}]}
        "podcastShow" => {
            let feed: String = arg(args, "feed")?;
            serialize_result(rt.block_on(async { feeds::podcasts::show::<Real>(&feed, &feeds::load::<Real>().await?).await }))
        }
        "podcastLatest" => serialize_result(rt.block_on(async { Ok::<_, crate::env::EnvError>(feeds::podcasts::latest::<Real>(&feeds::load::<Real>().await?).await) })),
        // {kind: "radio:" or "podcast:"} → [item]
        "follows" => {
            let kind: String = arg(args, "kind")?;
            serialize_result(rt.block_on(feeds::load::<Real>()).map(|kept| kept.followed(&kind)))
        }
        "follow" => done(rt.block_on(feeds::follow::<Real>(vec![arg(args, "item")?], arg(args, "on")?))),
        "episodeHeard" => done(rt.block_on(feeds::set_heard::<Real>(&arg::<String>(args, "url")?, arg(args, "on")?))),
        "opmlExport" => serialize_result(rt.block_on(feeds::load::<Real>()).map(|kept| feeds::podcasts::to_opml(&kept.followed("podcast:")))),
        // {text} → how many shows it had
        "opmlImport" => {
            let shows = feeds::podcasts::from_opml(&arg::<String>(args, "text")?);
            let count = shows.len();
            serialize_result(rt.block_on(feeds::follow::<Real>(shows, true)).map(|()| count))
        }
        // What is followed and heard, as the backup carries it.
        "feedsExport" => serialize_result(rt.block_on(feeds::load::<Real>())),
        "feedsApply" => done(rt.block_on(feeds::apply::<Real>(arg(args, "feeds")?))),
        "feedsMerge" => serialize_result::<_, String>(Ok(feeds::merge(arg(args, "a")?, arg(args, "b")?))),
        // {} → [{choices: [event], right, startMs}]; empty with too few songs played
        "guessGame" => {
            serialize_result(rt.block_on(most_played()).map(|(songs, now)| games::guess::game(songs, now as u64)))
        }
        // The song of the day: {zone} → its state; {day, guess: text or null, helped} → the state after that try
        "tundle" => serialize_result(rt.block_on(games::tundle::now::<Real>(&arg(args, "zone")?))),
        "tundlePlay" => {
            let guess = args.get("guess").and_then(|g| g.as_str()).map(str::to_string);
            serialize_result(rt.block_on(games::tundle::play::<Real>(arg(args, "day")?, guess, arg(args, "helped").unwrap_or(false))))
        }
        // {heard: [track id]} → {song, names, options} or null; {song, tries, helped, options} → its state
        "tundleOwn" => {
            let heard: Vec<String> = arg(args, "heard")?;
            serialize_result(rt.block_on(most_played()).map(|(songs, now)| games::tundle::own(songs, &heard, now as u64)))
        }
        "tundleOwnPlay" => {
            let song: metrics::Event = arg(args, "song")?;
            serialize_result::<_, String>(Ok(games::tundle::own_state(&song, arg(args, "tries")?, arg(args, "helped")?, arg(args, "options")?)))
        }
        // {text, among: [song] or null} → [song]
        "tundleSuggest" => serialize_result::<_, String>(Ok(games::tundle::suggest(&arg::<String>(args, "text")?, arg(args, "among").unwrap_or(None)))),
        // The games as the backup carries them: {day: {tries, won}}
        "tundleExport" => serialize_result(rt.block_on(games::tundle::load::<Real>())),
        "tundleApply" => done(rt.block_on(games::tundle::apply::<Real>(arg(args, "games")?))),
        "tundleMerge" => serialize_result::<_, String>(Ok(games::tundle::merge(arg(args, "a")?, arg(args, "b")?))),
        // {songs: [[name, artist]]} → [[index]]: the ones that are there more than once
        "repeatedSongs" => {
            serialize_result::<_, String>(Ok(metrics::memories::repeated(&arg::<Vec<(String, String)>>(args, "songs")?)))
        }

        // {passphrase, copy?} → {key, salt, cost}
        "backupKey" => {
            let copy: Option<String> = arg(args, "copy")?;
            serialize_result(backup::key_for(&arg::<String>(args, "passphrase")?, copy.as_deref()))
        }
        // {key, text} → {text}
        "backupSeal" => serialize_result(
            backup::seal(&arg(args, "key")?, &arg::<String>(args, "text")?).map(|t| json!({ "text": t })),
        ),
        "backupOpen" => serialize_result(
            backup::open(&arg(args, "key")?, &arg::<String>(args, "text")?).map(|t| json!({ "text": t })),
        ),

        "devicesNewKey" => json!({ "key": devices::new_key() }).to_string(),
        "devicesJoin" => done(rt.block_on(devices::join(arg(args, "config")?))),
        "devicesPoll" => {
            serialize_result::<_, String>(Ok(rt.block_on(devices::poll(arg(args, "timeoutMs")?))))
        }
        // {key} → the same text in every device of one network
        "devicesPlace" => serialize_result(rt.block_on(devices::place::<Real>(&arg::<String>(args, "key")?))),
        "devicesPublish" => done(rt.block_on(devices::publish(&args["status"]))),
        "devicesSend" => done(rt.block_on(devices::send(&arg::<String>(args, "to")?, args["body"].clone()))),
        // Friends (friends/mod.rs), over Nostr. The key is the person: whoever has it is them
        "friendsNewKey" => json!({ "key": friends::new_key() }).to_string(),
        // {config: {key, name, relays}} → {link, drawn}, connected or not
        "friendsLink" => serialize_result(friends::link(&arg(args, "config")?).map(|link| json!({ "drawn": crate::codes::drawn(&link), "link": link })).ok_or("not a key")),
        // {text} → {id, name, …} of whose link it is, or null
        // {width, height, luma} → [string]: what the QR codes in a grey picture say; `luma` is base64
        // {id, name, artists, durationMs} → whether the video kept for it was plainly another song, and is let go
        "matchCheck" => {
            let meta = crate::youtube::server::SpotifyTrackMeta {
                name: arg(args, "name")?,
                artists: arg(args, "artists")?,
                duration_ms: arg(args, "durationMs")?,
                isrc: String::new(),
            };
            let id: String = arg(args, "id")?;
            serialize_result::<_, String>(Ok(rt.block_on(crate::youtube::server::check_match::<Real>(&id, &meta))))
        }
        // {name, artists, durationMs, isrc} → the video it would be given today; nothing kept is read or changed
        "matchAgain" => {
            let meta = crate::youtube::server::SpotifyTrackMeta {
                name: arg(args, "name")?,
                artists: arg(args, "artists")?,
                duration_ms: arg(args, "durationMs")?,
                isrc: arg(args, "isrc")?,
            };
            let cache = crate::youtube::server::get_cache_dir().unwrap_or_default();
            serialize_result(rt.block_on(crate::youtube::server::look_for(&meta, &cache)).map(|(video, _)| video))
        }
        "codeRead" => {
            use base64::Engine;
            let luma = base64::engine::general_purpose::STANDARD.decode(arg::<String>(args, "luma")?).map_err(|e| e.to_string())?;
            serialize_result::<_, String>(Ok(crate::codes::read(arg(args, "width")?, arg(args, "height")?, &luma)))
        }
        // {text} → [a row of ones and zeros, …]
        "codeDraw" => serialize_result::<_, String>(Ok(crate::codes::drawn(&arg::<String>(args, "text")?))),
        "friendsReadLink" => serialize_result::<_, String>(Ok(friends::read_link(&arg::<String>(args, "text")?))),
        "friendsJoin" => done(rt.block_on(friends::join(arg(args, "config")?))),
        // {timeoutMs} → [{type: relays | friends | chat | message | request, …}]
        "friendsPoll" => {
            let wait = arg(args, "timeoutMs")?;
            serialize_result::<_, String>(Ok(match friends::current() {
                Some(f) => rt.block_on(f.poll(wait)),
                None => Vec::new(),
            }))
        }
        // {} → {open, friends: [contact + {unread, last, now}]}
        "friendsState" => serialize_result(match friends::current() {
            Some(f) => Ok(json!({ "open": f.open_relays(), "friends": rt.block_on(f.rows()) })),
            None => Err("not connected"),
        }),
        // {id} → what was said with them, the oldest first
        "friendsChat" => {
            let id: String = arg(args, "id")?;
            serialize_result(match friends::current() {
                Some(f) => Ok(rt.block_on(f.chat(&id))),
                None => Err("not connected"),
            })
        }
        // {order: {what, …}} (friends::Order)
        "friendsDo" => {
            let order = arg(args, "order")?;
            done(match friends::current() {
                Some(f) => rt.block_on(f.obey(order)),
                None => Err("not connected".into()),
            })
        }
        // {forget}: with it, the friends and what was said go too
        "friendsLeave" => done(rt.block_on(friends::leave(arg(args, "forget")?))),
        "devicesLeave" => {
            rt.block_on(devices::leave());
            json!({ "success": true }).to_string()
        }

        // Spotify Connect (`connect`): what plays on the account's other devices, and being one of them.
        "connectJoin" => done(rt.block_on(connect::join(arg(args, "config")?))),
        "connectPoll" => serialize_result::<_, String>(Ok(rt.block_on(connect::poll(arg(args, "timeoutMs")?)))),
        "connectPublish" => done(rt.block_on(connect::publish(arg(args, "mine")?))),
        "connectSend" => done(rt.block_on(connect::send(&arg::<String>(args, "to")?, &args["body"]))),
        "connectLeave" => {
            rt.block_on(connect::leave());
            json!({ "success": true }).to_string()
        }

        // Home Assistant over one's own broker (`home`).
        "homeJoin" => done(rt.block_on(crate::home::join(arg(args, "config")?))),
        "homeState" => done(rt.block_on(crate::home::state(&args["state"]))),
        "homePoll" => serialize_result::<_, String>(Ok(rt.block_on(crate::home::poll(arg(args, "timeoutMs")?)))),
        "homeLeave" => {
            rt.block_on(crate::home::leave(args["forget"].as_bool().unwrap_or(false)));
            json!({ "success": true }).to_string()
        }

        // {id} → YtmTrack, for a link that carries nothing else
        "ytmTrack" => serialize_result(rt.block_on(youtube::ytmusic::ytm_track(&arg::<String>(args, "id")?))),
        // {id} → [YtmTrack]
        "ytmRadio" => serialize_result(rt.block_on(youtube::ytmusic::ytm_radio(&arg::<String>(args, "id")?))),
        "ytmSignIn" => serialize_result(rt.block_on(youtube::account::sign_in::<Real>(&arg::<String>(args, "cookie")?))),
        "ytmSignOut" => {
            youtube::account::sign_out();
            json!({ "success": true }).to_string()
        }
        "ytmLibrary" => serialize_result(rt.block_on(youtube::account::library())),
        "ytmSyncHistory" => serialize_result(rt.block_on(youtube::account::sync_history::<Real>(&arg(args, "zone")?))),
        "ytmPlaylist" => serialize_result(rt.block_on(youtube::account::playlist(&arg::<String>(args, "id")?))),
        "ytmLike" => done(rt.block_on(youtube::account::like::<Real>(
            &arg::<String>(args, "videoId")?,
            arg(args, "liked")?,
        ))),
        "ytmCreatePlaylist" => serialize_result(
            rt.block_on(youtube::account::create_playlist::<Real>(
                &arg::<String>(args, "title")?,
                &arg::<Vec<String>>(args, "videoIds")?,
            ))
            .map(|id| json!({ "id": id })),
        ),
        "ytmAddToPlaylist" => done(rt.block_on(youtube::account::add_to_playlist::<Real>(
            &arg::<String>(args, "id")?,
            &arg::<Vec<String>>(args, "videoIds")?,
        ))),
        _ => return Err(format!("unknown method: {method}")),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_missing_argument_says_which_and_never_panics() {
        for method in METHODS {
            // The ones that would touch the network or the disk need arguments first, or a session.
            if matches!(*method, "giveMemoryBack" | "devicesLeave" | "devicesPoll" | "connectLeave" | "connectPoll" | "homeLeave" | "homePoll" | "ytmSignOut" | "soundsMap" | "soundsTwins" | "coresToSpare" | "sessionStop" | "scrobblesState" | "scrobblesStop" | "plugins") {
                continue;
            }
            let answer: Value = serde_json::from_str(&answer(method, &json!({})).unwrap()).unwrap();
            if matches!(*method, "devicesNewKey" | "friendsNewKey") {
                assert!(answer["key"].is_string());
                continue;
            }
            assert_eq!(answer["success"], false, "{method}");
            assert!(answer["kind"].is_string(), "{method}");
        }
        assert_eq!(answer("noSuchThing", &json!({})), None);
    }

    #[test]
    fn lines_come_back_in_their_places() {
        let answer = answer("romanize", &json!({ "lines": ["さくら", "la la"] })).unwrap();
        assert_eq!(answer, r#"["sakura",null]"#);
    }
}
