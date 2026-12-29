// server/src/hear.rs
//
// `POST /api/hear {what, trackId, uri}`: the core listens to a song the page plays (`insight`, what it
// is made of and sounds like) or takes its voice out (`voice`), here, on the server.
//
// The core's own methods take a path or a URL, so a browser may not call them: here the song is one the page
// can already reach by the server's other doors, and by their rules. A stream of the core's own server is
// checked as `/api/stream` does, a file as `/api/raw` does, and anything else is fetched first with the client
// of `/api/fetch`, which judges every address, into a file that is gone when it has been heard.

use std::path::{Path, PathBuf};

use axum::body::Bytes;
use axum::extract::{Query, State};
use axum::http::{header, StatusCode};
use axum::response::{IntoResponse, Response};

use crate::{fetch, stream, App};

/// Longer than any song: an hour and a half at 320 kbit/s.
const MOST_BYTES: usize = 220 * 1024 * 1024;

/// Where the songs without their voice are, seen from the page: a folder of its own files.
pub const SINGING: &str = "/cache/singing";

/// What the core is given to open, and whether it is to be deleted afterwards.
struct Source {
    uri: String,
    fetched: Option<PathBuf>,
}

impl Drop for Source {
    fn drop(&mut self) {
        if let Some(path) = &self.fetched {
            let _ = std::fs::remove_file(path);
        }
    }
}

/// `http://127.0.0.1:<port>/stream/<handle>?t=<token>`, put together again from its checked parts.
fn own_stream(uri: &str, port: Option<u16>) -> Option<String> {
    let port = port?;
    let rest = uri.strip_prefix(&format!("http://127.0.0.1:{port}/stream/"))?;
    let (handle, token) = rest.split_once("?t=")?;
    (stream::plain(handle) && stream::plain(token)).then(|| format!("http://127.0.0.1:{port}/stream/{handle}?t={token}"))
}

/// An app's song, sent here to be heard: how long it waits for that.
const WAITS: std::time::Duration = std::time::Duration::from_secs(3_600);
const ENDINGS: [&str; 9] = ["m4a", "mp3", "flac", "webm", "ogg", "opus", "wav", "aac", "bin"];

/// `<random>.<ending>` of [`upload`], put together again.
fn uploaded(cache: &str, name: &str) -> Option<PathBuf> {
    let (random, ending) = name.split_once('.')?;
    let fine = random.len() == 24 && random.bytes().all(|b| b.is_ascii_hexdigit()) && ENDINGS.contains(&ending);
    fine.then(|| Path::new(cache).join(format!("sent-{random}.{ending}")))
}

/// `POST /api/hear/upload?ending=m4a`: a song's bytes, from an app that lets this machine do its hearing. Answers the `uri`
/// that `/api/hear` takes, once.
pub async fn upload(State(app): State<App>, Query(q): Query<std::collections::HashMap<String, String>>, body: axum::body::Body) -> Response {
    forget_sent(&app.stream_cache, WAITS);
    let ending = q.get("ending").map(String::as_str).filter(|e| ENDINGS.contains(e)).unwrap_or("bin");
    let Some(random) = random_name() else { return StatusCode::INTERNAL_SERVER_ERROR.into_response() };
    let name = format!("{random}.{ending}");
    let Some(path) = uploaded(&app.stream_cache, &name) else { return StatusCode::INTERNAL_SERVER_ERROR.into_response() };
    // Deleted unless it gets here whole.
    let mut kept = Source { uri: String::new(), fetched: Some(path.clone()) };
    let Ok(mut file) = tokio::fs::File::create(&path).await else { return StatusCode::INSUFFICIENT_STORAGE.into_response() };
    let mut body = body;
    let mut size = 0;
    while let Some(piece) = http_body_util::BodyExt::frame(&mut body).await {
        let Ok(piece) = piece else { return StatusCode::BAD_REQUEST.into_response() };
        let Ok(piece) = piece.into_data() else { continue };
        size += piece.len();
        if size > MOST_BYTES {
            return StatusCode::PAYLOAD_TOO_LARGE.into_response();
        }
        if tokio::io::AsyncWriteExt::write_all(&mut file, &piece).await.is_err() {
            return StatusCode::INSUFFICIENT_STORAGE.into_response();
        }
    }
    if size == 0 || tokio::io::AsyncWriteExt::flush(&mut file).await.is_err() {
        return StatusCode::BAD_REQUEST.into_response();
    }
    kept.fetched = None;
    axum::Json(serde_json::json!({ "uri": format!("upload:{name}") })).into_response()
}

/// Deletes the songs sent longer than [than] ago that nobody asked to hear.
pub fn forget_sent(cache: &str, than: std::time::Duration) {
    for entry in std::fs::read_dir(cache).into_iter().flatten().flatten() {
        let old = entry.metadata().and_then(|m| m.modified()).is_ok_and(|t| t.elapsed().is_ok_and(|e| e >= than));
        if old && entry.file_name().to_string_lossy().starts_with("sent-") {
            let _ = std::fs::remove_file(entry.path());
        }
    }
}

fn random_name() -> Option<String> {
    let mut name = [0u8; 12];
    getrandom::getrandom(&mut name).ok()?;
    Some(name.iter().map(|b| format!("{b:02x}")).collect())
}

async fn source(app: &App, uri: &str) -> Option<Source> {
    if let Some(name) = uri.strip_prefix("upload:") {
        let path = uploaded(&app.stream_cache, name).filter(|p| p.is_file())?;
        return Some(Source { uri: path.to_string_lossy().into_owned(), fetched: Some(path) });
    }
    if let Some(uri) = own_stream(uri, app.stream_port) {
        return Some(Source { uri, fetched: None });
    }
    if let Some(path) = uri.strip_prefix("file://") {
        let real = app.roots.readable(path).filter(|p| p.is_file())?;
        return Some(Source { uri: real.to_string_lossy().into_owned(), fetched: None });
    }
    let url = reqwest::Url::parse(uri).ok().filter(fetch::allowed)?;
    let mut answer = app.fetcher.get(url).send().await.ok().filter(|a| a.status().is_success())?;
    let kind = answer.headers().get(header::CONTENT_TYPE).and_then(|v| v.to_str().ok()).unwrap_or("");
    let ending = match kind.split(';').next().unwrap_or("") {
        "audio/mp4" | "video/mp4" | "audio/aac" | "audio/x-m4a" => "m4a",
        "audio/mpeg" => "mp3",
        "audio/flac" | "audio/x-flac" => "flac",
        "audio/webm" | "video/webm" => "webm",
        _ => "bin",
    };
    let name = random_name()?;
    let path = Path::new(&app.stream_cache).join(format!("hearing-{name}.{ending}"));
    // From here on it is deleted whatever happens.
    let source = Source { uri: path.to_string_lossy().into_owned(), fetched: Some(path.clone()) };
    let mut file = tokio::fs::File::create(&path).await.ok()?;
    let mut size = 0;
    while let Some(piece) = answer.chunk().await.ok()? {
        size += piece.len();
        if size > MOST_BYTES {
            return None;
        }
        tokio::io::AsyncWriteExt::write_all(&mut file, &piece).await.ok()?;
    }
    tokio::io::AsyncWriteExt::flush(&mut file).await.ok()?;
    Some(source)
}

pub async fn hear(State(app): State<App>, body: Bytes) -> Response {
    let asked: serde_json::Value = serde_json::from_slice(&body).unwrap_or_default();
    let said = |name: &str| asked[name].as_str().unwrap_or_default().to_string();
    let parts = asked["parts"] == true;
    let (what, track_id, uri) = (said("what"), said("trackId"), said("uri"));
    if !matches!(what.as_str(), "insight" | "voice" | "session" | "abx") || track_id.is_empty() {
        return StatusCode::BAD_REQUEST.into_response();
    }
    // A song at a time: a playlist opened in three pages is not three processors.
    let Ok(turn) = app.hearing.clone().acquire_owned().await else {
        return StatusCode::SERVICE_UNAVAILABLE.into_response();
    };
    let Some(source) = source(&app, &uri).await else {
        return (StatusCode::BAD_REQUEST, "not a song this server can open").into_response();
    };
    if what == "insight" {
        let args = serde_json::json!({ "trackId": track_id, "path": source.uri }).to_string();
        let answer = app.core.call("songListen", args).await;
        return ([(header::CONTENT_TYPE, "application/json")], answer).into_response();
    }
    if what == "abx" {
        let args = serde_json::json!({ "dir": app.singing_dir(), "uri": source.uri, "atMs": asked["atMs"], "take": asked["take"] }).to_string();
        let answer = app.core.call("abxMake", args).await;
        let made = serde_json::from_str::<serde_json::Value>(&answer).is_ok_and(|v| v.get("whole").is_some());
        let seen = serde_json::json!({ "whole": format!("{SINGING}/abx-whole.wav"), "less": format!("{SINGING}/abx-less.wav") }).to_string();
        return ([(header::CONTENT_TYPE, "application/json")], if made { seen } else { answer }).into_response();
    }
    if what == "session" {
        // Only listened to: a browser does not say where to write.
        let ask = core_engine::session::Ask { track_id, ..Default::default() };
        let started = std::thread::Builder::new().name("session".into()).spawn(move || {
            let _turn = turn;
            if let Err(e) = core_engine::session::go_through::<core_engine::env::android::AndroidEnv>(ask, &source.uri) {
                tracing::warn!("a long recording: {e}");
            }
        });
        return if started.is_ok() { ([(header::CONTENT_TYPE, "application/json")], r#"{"success":true}"#).into_response() } else { StatusCode::INTERNAL_SERVER_ERROR.into_response() };
    }
    // Longer than a request should last: `voiceState` says how it goes.
    let dir = app.singing_dir();
    let started = std::thread::Builder::new().name("voice".into()).spawn(move || {
        let _turn = turn;
        if let Err(e) = core_engine::voice::separate::<core_engine::env::android::AndroidEnv>(&dir, &track_id, &source.uri, parts) {
            tracing::warn!("the voice of a song: {e}");
        }
    });
    match started {
        Ok(_) => ([(header::CONTENT_TYPE, "application/json")], r#"{"success":true}"#).into_response(),
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    }
}

/// The core says where a song is on this machine; the page is told where it is for it.
pub fn seen_by_the_page(answer: String) -> String {
    let Ok(mut value) = serde_json::from_str::<serde_json::Value>(&answer) else { return answer };
    // `voicePart` says it alone, `mashup` beside how it goes, and `voiceState` with the rest of the song.
    let path = match &value {
        serde_json::Value::String(_) => &mut value,
        v if v.get("path").is_some() => &mut value["path"],
        _ => &mut value["song"]["path"],
    };
    let Some(real) = path.as_str() else { return answer };
    let name = Path::new(real).file_name().unwrap_or_default().to_string_lossy().into_owned();
    *path = format!("{SINGING}/{name}").into();
    value.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_cores_own_streams_are_opened_on_this_machine() {
        let port = Some(4_123);
        assert_eq!(own_stream("http://127.0.0.1:4123/stream/ab?t=cd", port).as_deref(), Some("http://127.0.0.1:4123/stream/ab?t=cd"));
        for bad in [
            "http://127.0.0.1:4124/stream/ab?t=cd", "http://127.0.0.1:4123/other/ab?t=cd", "http://127.0.0.1:4123/stream/../x?t=cd",
            "http://127.0.0.1:4123/stream/ab?t=cd&x=http://a", "http://127.0.0.1:4123/stream/ab", "http://127.0.0.1:4123@evil/stream/ab?t=c",
        ] {
            assert_eq!(own_stream(bad, port), None, "{bad}");
        }
        assert_eq!(own_stream("http://127.0.0.1:4123/stream/ab?t=cd", None), None);
        assert!(!fetch::allowed(&reqwest::Url::parse("http://127.0.0.1:4123/stream/ab?t=cd").unwrap()));
    }

    #[test]
    fn a_song_sent_is_named_by_nothing_but_its_own_name() {
        assert!(uploaded("/c", "0123456789abcdef01234567.m4a").unwrap().ends_with("sent-0123456789abcdef01234567.m4a"));
        for bad in ["../x.m4a", "0123456789abcdef01234567.exe", "0123456789abcdef01234567", "0123456789abcdef0123456/.m4a", ""] {
            assert_eq!(uploaded("/c", bad), None, "{bad}");
        }
    }

    #[test]
    fn the_page_is_told_where_the_song_is_for_it() {
        let real = r#"{"model":true,"song":{"state":"ready","path":"/srv/data/web/cache/singing/ab.sing.flac"}}"#;
        let seen: serde_json::Value = serde_json::from_str(&seen_by_the_page(real.into())).unwrap();
        assert_eq!(seen["song"]["path"], "/cache/singing/ab.sing.flac");
        assert_eq!(seen_by_the_page(r#"{"song":{"path":null}}"#.into()), r#"{"song":{"path":null}}"#);
    }
}
