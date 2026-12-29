// core_engine/src/far.rs
//
// The heavy hearing done by one's own `rustify-server` instead of by this device: the song's bytes go there
// (`/api/hear/upload`), and what it is made of, or its copy without the voice, comes back and is kept as if it had been made
// here. A phone that takes two minutes over a song waits for the NAS, or the computer, and spends no battery on it.
//
// On the server the song is called by its own bytes, never by its id: under one id each device may play another recording.

use std::path::{Path, PathBuf};
use std::time::Duration;

use serde_json::{json, Value};

use crate::env::{Env, EnvError, HttpRequest, HttpResponse, Method};
use crate::insight::{self, Insight};
use crate::voice::{self, Singing, Work};

/// A song this long is not sent: it is a set, or something without compressing.
const MOST_BYTES: usize = 200 * 1024 * 1024;
const PIECE: usize = 1024 * 1024;
const PIECES_AT_ONCE: usize = 4;
const LOOK_EVERY: Duration = Duration::from_millis(1_500);
/// Times in a row it may answer that it knows nothing of the song, or nothing at all, before it is given up on.
const PATIENCE: u32 = 20;
/// The server hears a song at a time, so this one may wait for others.
const HEARS_WITHIN_MS: u64 = 600_000;

/// Where one's server is, and the session it gave this app.
#[derive(Clone)]
pub struct Server {
    pub base: String,
    pub session: String,
}

impl Server {
    fn request(&self, method: Method, path: &str) -> HttpRequest {
        HttpRequest::new(method, format!("{}{path}", self.base.trim_end_matches('/'))).header("Cookie", format!("rustify_session={}", self.session))
    }

    async fn send<E: Env>(request: HttpRequest) -> Result<HttpResponse, EnvError> {
        let answer = E::fetch(request).await?;
        if answer.is_success() {
            return Ok(answer);
        }
        Err(EnvError::Fetch(format!("your server answered {}", answer.status)))
    }

    async fn ask<E: Env>(&self, path: &str, body: &Value, within_ms: u64) -> Result<Value, EnvError> {
        let answer = Self::send::<E>(self.request(Method::Post, path).timeout_ms(within_ms).body_json(body)?).await?;
        let value: Value = serde_json::from_slice(&answer.body)?;
        // How the core says that something failed.
        if value["success"] == false {
            return Err(EnvError::Other(value["error"].as_str().unwrap_or("your server could not").to_string()));
        }
        Ok(value)
    }

    async fn call<E: Env>(&self, method: &str, args: Value) -> Result<Value, EnvError> {
        self.ask::<E>(&format!("/api/call/{method}"), &args, 150_000).await
    }

    /// Sends the song; answers what to call it there, once.
    async fn upload<E: Env>(&self, song: Vec<u8>) -> Result<String, EnvError> {
        let request = self.request(Method::Post, &format!("/api/hear/upload?ending={}", ending_of(&song)));
        let request = request.header("Content-Type", "application/octet-stream").timeout_ms(300_000).body_bytes(song);
        let answer: Value = serde_json::from_slice(&Self::send::<E>(request).await?.body)?;
        answer["uri"].as_str().map(String::from).ok_or_else(|| EnvError::Other("your server did not take the song".into()))
    }
}

/// What the bytes are, by how they begin.
fn ending_of(song: &[u8]) -> &'static str {
    match song {
        [b'f', b'L', b'a', b'C', ..] => "flac",
        [b'I', b'D', b'3', ..] => "mp3",
        [0xFF, second, ..] if second & 0xF6 == 0xF0 => "aac",
        [0xFF, second, ..] if second & 0xE0 == 0xE0 => "mp3",
        [_, _, _, _, b'f', b't', b'y', b'p', ..] => "m4a",
        [b'O', b'g', b'g', b'S', ..] => "ogg",
        [b'R', b'I', b'F', b'F', ..] => "wav",
        [0x1A, 0x45, 0xDF, 0xA3, ..] => "webm",
        _ => "bin",
    }
}

/// The song at [uri]: an address, or a file of this device.
async fn bytes_of<E: Env>(uri: &str) -> Result<Vec<u8>, EnvError> {
    let song = if uri.starts_with("http://") || uri.starts_with("https://") {
        fetched::<E>(uri).await?
    } else {
        let path = uri.strip_prefix("file://").unwrap_or(uri);
        if std::fs::metadata(path).is_ok_and(|m| m.len() > MOST_BYTES as u64) {
            return Err(EnvError::Other("too long to send".into()));
        }
        std::fs::read(path).map_err(|e| EnvError::Storage(e.to_string()))?
    };
    if song.is_empty() || song.len() > MOST_BYTES {
        return Err(EnvError::Other("not a song to send".into()));
    }
    Ok(song)
}

/// The song at an address, in pieces and several at once: asked for whole, YouTube sends it no faster than it plays.
async fn fetched<E: Env>(url: &str) -> Result<Vec<u8>, EnvError> {
    let piece = |from: usize| HttpRequest::get(url).header("Range", format!("bytes={from}-{}", from + PIECE - 1)).timeout_ms(120_000);
    let first = Server::send::<E>(piece(0)).await?;
    let all = first.header("Content-Range").and_then(|r| r.rsplit('/').next()?.trim().parse::<usize>().ok());
    let mut song = first.body;
    if first.status != 206 || song.len() < PIECE {
        return Ok(song);
    }
    let all = all.filter(|all| *all <= MOST_BYTES).ok_or_else(|| EnvError::Other("not a song to send".into()))?;
    song.resize(all, 0);
    let mut left = (PIECE..all).step_by(PIECE);
    let mut coming = tokio::task::JoinSet::new();
    let next = |coming: &mut tokio::task::JoinSet<_>, from: usize| {
        let request = piece(from);
        coming.spawn(async move { (from, Server::send::<E>(request).await) });
    };
    left.by_ref().take(PIECES_AT_ONCE).for_each(|from| next(&mut coming, from));
    while let Some(come) = coming.join_next().await {
        let (from, answer) = come.map_err(|e| EnvError::Other(e.to_string()))?;
        let bytes = answer?.body;
        if bytes.len() != PIECE.min(all - from) {
            return Err(EnvError::Fetch("a piece of the song came short".into()));
        }
        song[from..from + bytes.len()].copy_from_slice(&bytes);
        if let Some(from) = left.next() {
            next(&mut coming, from);
        }
    }
    Ok(song)
}

fn name_of(song: &[u8]) -> String {
    use sha2::Digest;
    sha2::Sha256::digest(song).iter().take(12).fold("sent-".to_string(), |name, b| format!("{name}{b:02x}"))
}

/// What the song is made of, heard by the server and kept here.
pub async fn listen<E: Env>(server: &Server, track_id: &str, uri: &str) -> Result<Option<Insight>, EnvError> {
    let song = bytes_of::<E>(uri).await?;
    let name = name_of(&song);
    let sent = server.upload::<E>(song).await?;
    let heard = server.ask::<E>("/api/hear", &json!({ "what": "insight", "trackId": name, "uri": sent }), HEARS_WITHIN_MS).await?;
    let heard: Option<Insight> = serde_json::from_value(heard)?;
    if let Some(heard) = &heard {
        insight::keep::<E>(track_id, heard).await?;
    }
    Ok(heard)
}

/// Has the server take the song apart, on a thread of its own: `voice::progress` says how it goes, as if it were done here.
/// [uri] has been read when this answers.
pub fn separate<E: Env>(server: Server, dir: &Path, track_id: &str, uri: &str, parts: bool) -> Result<(), String> {
    let song = crate::get_runtime().block_on(bytes_of::<E>(uri)).map_err(|e| e.to_string())?;
    let Some(work) = Work::elsewhere(track_id) else { return Ok(()) };
    let from = (!uri.starts_with("http") && !uri.starts_with("/proc/")).then(|| uri.to_string());
    let (dir, track_id) = (dir.to_path_buf(), track_id.to_string());
    let started = std::thread::Builder::new().name("voice, far".into()).spawn(move || {
        match crate::get_runtime().block_on(bring::<E>(&server, &work, &dir, &track_id, song, parts, from)) {
            Ok(()) => {}
            Err(e) => work.give_up(&e.to_string()),
        }
    });
    started.map(|_| ()).map_err(|e| e.to_string())
}

async fn bring<E: Env>(server: &Server, work: &Work, dir: &Path, track_id: &str, song: Vec<u8>, parts: bool, from: Option<String>) -> Result<(), EnvError> {
    let name = name_of(&song);
    // The folder is the server's own: it puts it itself.
    let about = json!({ "dir": "", "trackId": name, "parts": parts });
    let state = server.call::<E>("voiceState", about.clone()).await?;
    if state["possible"] == false {
        return Err(EnvError::Other("your server's processor cannot".into()));
    }
    if state["model"] != true {
        server.call::<E>("voiceModel", json!({ "dir": "" })).await?;
    }
    if !matches!(state["song"]["state"].as_str(), Some("ready" | "working")) {
        let sent = server.upload::<E>(song).await?;
        if !work.told(0) {
            return Ok(());
        }
        server.ask::<E>("/api/hear", &json!({ "what": "voice", "trackId": name, "uri": sent, "parts": parts }), HEARS_WITHIN_MS).await?;
    }
    let mut lost = 0;
    let there = loop {
        let state = server.call::<E>("voiceState", about.clone()).await.map(|s| s["song"].clone());
        match state.as_ref().map(|s| (s["state"].as_str().unwrap_or("none"), s)) {
            Ok(("ready", song)) => break song["path"].as_str().unwrap_or_default().to_string(),
            Ok(("failed", song)) => {
                let why = song["error"].as_str().unwrap_or("your server could not").to_string();
                let _ = server.call::<E>("voiceStop", json!({ "trackId": name })).await;
                return Err(EnvError::Other(why));
            }
            Ok(("working", song)) => {
                lost = 0;
                if !work.told(song["doneMs"].as_u64().unwrap_or(0)) {
                    let _ = server.call::<E>("voiceStop", json!({ "trackId": name })).await;
                    return Ok(());
                }
            }
            // It has not begun, or did not answer this time.
            _ if lost < PATIENCE => lost += 1,
            Ok(_) => return Err(EnvError::Other("your server forgot the song".into())),
            Err(e) => return Err(EnvError::Fetch(e.to_string())),
        }
        tokio::time::sleep(LOOK_EVERY).await;
    };
    let singing = server.call::<E>("voiceLevels", json!({ "trackId": name })).await?;
    let singing: Option<Singing> = serde_json::from_value(singing)?;
    let mut singing = singing.ok_or_else(|| EnvError::Other("your server forgot the song".into()))?;
    singing.came_from = from;
    // The one with every part serves for singing too, and there may have been one.
    let path: PathBuf = voice::song_path(dir, track_id, there.ends_with(voice::PARTS_ENDING));
    std::fs::create_dir_all(dir).map_err(|e| EnvError::Storage(e.to_string()))?;
    let raw = server.request(Method::Get, &format!("/api/raw{there}")).timeout_ms(600_000);
    // Written before the file, whose being there says that it is all done.
    voice::keep_singing::<E>(track_id, &singing).await?;
    E::fetch_to_file(raw, &path.to_string_lossy()).await?;
    let _ = server.call::<E>("voiceForget", json!({ "dir": "", "trackId": name })).await;
    Ok(())
}

#[cfg(all(test, feature = "mock-env"))]
mod tests {
    use super::*;
    use crate::env::mock::{lock_and_reset, on_prefix, on_url, state, MockEnv};

    const AT: &str = "http://192.168.1.4:8484";

    fn server() -> Server {
        Server { base: format!("{AT}/"), session: "s3".into() }
    }

    fn says(path: &str, body: &str) {
        on_url(format!("{AT}{path}"), HttpResponse { status: 200, headers: Vec::new(), body: body.as_bytes().to_vec() });
    }

    fn song() -> (PathBuf, PathBuf) {
        let dir = std::env::temp_dir().join(format!("rustify-far-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let song = dir.join("song.flac");
        std::fs::write(&song, b"fLaC and the rest").unwrap();
        (dir, song)
    }

    #[test]
    fn a_song_heard_far_is_known_here() {
        let _one = lock_and_reset();
        let (_, song) = song();
        says("/api/hear/upload?ending=flac", r#"{"uri":"upload:ab.flac"}"#);
        says("/api/hear", r#"{"durationMs":1000,"bpm":120.0}"#);
        let heard = crate::get_runtime().block_on(listen::<MockEnv>(&server(), "t1", &song.to_string_lossy())).unwrap().unwrap();
        assert_eq!(heard.duration_ms, 1_000);
        assert!(crate::get_runtime().block_on(insight::known::<MockEnv>("t1")).is_some());
        let asked = state().requests.clone();
        assert!(asked.iter().all(|r| r.headers.iter().any(|(k, v)| k == "Cookie" && v == "rustify_session=s3")));
    }

    #[test]
    fn a_song_at_an_address_comes_in_pieces() {
        let _one = lock_and_reset();
        let whole: Vec<u8> = (0..PIECE * 6 + 123).map(|i| (i / 777) as u8).collect();
        for (ranges, asked) in [(true, 7), (false, 1)] {
            state().requests.clear();
            state().honour_ranges = ranges;
            on_url("https://cdn/song", HttpResponse { status: 200, headers: Vec::new(), body: whole.clone() });
            let song = crate::get_runtime().block_on(bytes_of::<MockEnv>("https://cdn/song")).unwrap();
            assert!(song == whole, "{ranges}");
            assert_eq!(state().requests.len(), asked);
        }
    }

    #[test]
    fn a_song_taken_apart_far_is_here_when_it_is_ready() {
        let _one = lock_and_reset();
        let (dir, song) = song();
        says("/api/call/voiceState", r#"{"song":{"state":"ready","doneMs":0,"path":"/cache/singing/x.sing.flac"},"model":true,"possible":true}"#);
        says("/api/call/voiceLevels", r#"{"stepMs":50,"levels":[1,200],"cameFrom":"/srv/streams/sent-1.flac"}"#);
        says("/api/call/voiceForget", r#"{"success":true}"#);
        on_prefix(format!("{AT}/api/raw/cache/singing/"), HttpResponse { status: 200, headers: Vec::new(), body: b"its copy".to_vec() });
        let work = Work::elsewhere("t2").unwrap();
        assert!(Work::elsewhere("t2").is_none(), "one at a time");
        let bytes = std::fs::read(&song).unwrap();
        crate::get_runtime().block_on(bring::<MockEnv>(&server(), &work, &dir, "t2", bytes, false, Some("/music/a.flac".into()))).unwrap();
        drop(work);
        assert_eq!(voice::progress(&dir, "t2", false).state, "ready");
        let kept = crate::get_runtime().block_on(voice::singing::<MockEnv>("t2")).unwrap();
        assert_eq!((kept.levels, kept.came_from.as_deref()), (vec![1, 200], Some("/music/a.flac")));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn what_a_song_is_by_how_it_begins() {
        assert_eq!(ending_of(b"ID3\x04"), "mp3");
        assert_eq!(ending_of(&[0xFF, 0xFB, 0x90]), "mp3");
        assert_eq!(ending_of(&[0xFF, 0xF1, 0x50]), "aac");
        assert_eq!(ending_of(b"\0\0\0\x20ftypM4A "), "m4a");
        assert_eq!(ending_of(b""), "bin");
        assert_eq!(name_of(b"a"), name_of(b"a"));
        assert_ne!(name_of(b"a"), name_of(b"b"));
    }
}
