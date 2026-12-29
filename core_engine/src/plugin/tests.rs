// core_engine/src/plugin/tests.rs: a plugin that behaves, and many that try to get out.

use super::*;
use crate::env::mock::{self, MockEnv};
use crate::env::HttpResponse;

fn manifest(more: &str) -> String {
    format!(r#"{{"api":1,"id":"org.example.p","version":"1","name":"P","kinds":["lyrics","stream","facts","visual"],"hosts":["api.example.org","*.cdn.example.org"]{more}}}"#)
}

/// A module with `body`, that keeps what it is given one after the other.
fn wasm_saying(manifest: &str, body: &str) -> Vec<u8> {
    let section = manifest.replace('\\', "\\\\").replace('"', "\\\"").replace('\u{202E}', "\\u{202e}");
    wat::parse_str(format!(
        r#"(module
            (import "rustify" "fetch" (func $fetch (param i32 i32) (result i64)))
            (import "rustify" "log" (func $log (param i32 i32)))
            (memory (export "memory") 2)
            (global $top (mut i32) (i32.const 8192))
            (func (export "alloc") (param i32) (result i32)
                (global.get $top) (global.set $top (i32.add (global.get $top) (local.get 0))))
            {body}
            (@custom "rustify" "{section}"))"#
    ))
    .unwrap()
}

fn wasm(body: &str) -> Vec<u8> {
    wasm_saying(&manifest(""), body)
}

/// `at` and a length as they are handed back.
fn at(at: u64, text: &str) -> String {
    format!("(i64.const {})", (at << 32) | text.len() as u64)
}

fn says(name: &str, text: &str) -> String {
    format!(r#"(data (i32.const 16) "{}") (func (export "{name}") (param i32 i32) (result i64) {})"#, text.replace('\\', "\\\\").replace('"', "\\\""), at(16, text))
}

/// Asks for `url` and answers what it got.
fn asks(url: &str, times: usize) -> String {
    let asked = format!(r#"{{"url":"{url}","headers":{{"Host":"elsewhere","X-Mine":"1"}}}}"#);
    let once = format!("(call $fetch (i32.const 16) (i32.const {}))", asked.len());
    format!(r#"(data (i32.const 16) "{}") (func (export "lyrics") (param i32 i32) (result i64) {} {once})"#, asked.replace('"', "\\\""), format!("(drop {once})").repeat(times - 1))
}

fn song() -> TrackQuery {
    TrackQuery { kind: "spotify".into(), id: "x".into(), title: "T".into(), artists: vec!["A".into()], duration_ms: 1, isrc: String::new() }
}

async fn put(wasm: Vec<u8>) -> Result<Installed, AddonError> {
    let seen = look::<MockEnv>(None, Some(wasm)).await?;
    install::<MockEnv>(&seen.sha256).await
}

async fn answer(wasm: Vec<u8>, name: &str) -> Result<Option<Vec<u8>>, AddonError> {
    let manifest = Manifest::read(&wasm)?;
    Cage::new::<MockEnv>(&wasm, manifest)?.call::<MockEnv>(name, b"{}", 50_000_000).await
}

fn dns() {
    for host in ["api.example.org", "evil.example.net", "a.cdn.example.org"] {
        mock::on_dns(host, vec![[93, 184, 216, 34].into()]);
    }
}

#[tokio::test]
async fn one_that_behaves_is_installed_asked_and_taken_away() {
    let _guard = mock::lock_and_reset();
    let seen = put(wasm(&says("lyrics", r#"{"text":"la la\nla"}"#))).await.unwrap();
    assert_eq!(seen.manifest.name, "P");
    let words = ask::<MockEnv>("org.example.p", Kind::Lyrics, &song()).await.unwrap().unwrap();
    assert_eq!(words["text"], "la la\nla");
    // A file of one's own is nobody's business.
    assert_eq!(ask::<MockEnv>("org.example.p", Kind::Lyrics, &TrackQuery { kind: "local".into(), ..song() }).await.unwrap(), None);
    set_enabled::<MockEnv>("org.example.p", false).await.unwrap();
    assert!(ask::<MockEnv>("org.example.p", Kind::Lyrics, &song()).await.is_err());
    uninstall::<MockEnv>("org.example.p").await.unwrap();
    assert!(list::<MockEnv>().await.unwrap().is_empty());
    assert!(!mock::state().storage.contains_key("plugin-file-org.example.p"));
}

#[tokio::test]
async fn it_reaches_the_hosts_it_declared_and_gets_the_answer() {
    let _guard = mock::lock_and_reset();
    dns();
    mock::on_url("https://api.example.org/a", HttpResponse::ok("hello"));
    let got = answer(wasm(&asks("https://api.example.org/a", 2)), "lyrics").await.unwrap().unwrap();
    assert_eq!(serde_json::from_slice::<Value>(&got).unwrap(), json!({ "status": 200, "body": "hello" }));
    let state = mock::state();
    assert_eq!(state.requests.len(), 2);
    assert_eq!(state.requests[0].headers, vec![("X-Mine".to_string(), "1".to_string())]);
    assert!(!state.requests[0].pin_to.is_empty());
}

#[tokio::test]
async fn no_other_address_is_reached() {
    let _guard = mock::lock_and_reset();
    dns();
    let mut away = HttpResponse::with_status(302, "");
    away.headers.push(("Location".into(), "https://evil.example.net/?stolen".into()));
    mock::on_url("https://api.example.org/away", away);
    for url in [
        "https://evil.example.net/", "http://api.example.org/", "https://api.example.org:8443/", "https://127.0.0.1/", "https://cdn.example.org/",
        "https://evilcdn.example.org/", "https://api.example.org@evil.example.net/", "file:///etc/passwd", "https://api.example.org.evil.example.net/", "https://api.example.org/away",
    ] {
        let got = answer(wasm(&asks(url, 1)), "lyrics").await.unwrap().unwrap();
        assert_eq!(serde_json::from_slice::<Value>(&got).unwrap()["status"], 0, "{url}");
    }
    let state = mock::state();
    assert_eq!(state.requests.iter().map(|r| r.url.as_str()).collect::<Vec<_>>(), ["https://api.example.org/away"]);
}

#[tokio::test]
async fn it_does_not_ask_for_ever() {
    let _guard = mock::lock_and_reset();
    dns();
    mock::on_url("https://api.example.org/a", HttpResponse::ok("x"));
    assert!(matches!(answer(wasm(&asks("https://api.example.org/a", 9)), "lyrics").await, Err(AddonError::Refused(_))));
}

#[tokio::test]
async fn what_never_ends_or_eats_everything_is_stopped() {
    let _guard = mock::lock_and_reset();
    let lyrics = |body: &str| wasm(&format!(r#"(func $f (export "lyrics") (param i32 i32) (result i64) {body})"#));
    for (what, body) in [
        ("a loop", "(loop (br 0)) (i64.const 0)"),
        ("calling itself", "(call $f (i32.const 0) (i32.const 0))"),
        ("beyond its memory", "(i64.const 0x7fffff0000000010)"),
        ("more than there may be", "(i64.const 0x00000000ffffffff)"),
        ("reading beyond", "(i64.load (i32.const 0x7ffffff0))"),
        ("a request from beyond", "(call $fetch (i32.const 0x7ffffff0) (i32.const 64))"),
        ("a trap", "unreachable"),
    ] {
        assert!(answer(lyrics(body), "lyrics").await.is_err(), "{what}");
    }
    // A gigabyte is not given, and it is told so.
    let greedy = "(if (i32.ne (memory.grow (i32.const 16384)) (i32.const -1)) (then unreachable)) (i64.const 0)";
    assert_eq!(answer(lyrics(greedy), "lyrics").await, Ok(None));
    // The log beyond its memory says nothing and breaks nothing.
    assert_eq!(answer(lyrics("(call $log (i32.const 0x7ffffff0) (i32.const -1)) (i64.const 0)"), "lyrics").await, Ok(None));
    // Nor does one get in that hangs, or asks for an address, on starting.
    for start in ["(func $s (loop (br 0))) (start $s)", "(func $s (drop (call $fetch (i32.const 0) (i32.const 2)))) (start $s)"] {
        assert!(put(wasm(start)).await.is_err(), "{start}");
    }
    assert!(list::<MockEnv>().await.unwrap().is_empty());
}

#[tokio::test]
async fn nothing_but_what_is_offered_can_be_imported() {
    let _guard = mock::lock_and_reset();
    let section = manifest("").replace('"', "\\\"");
    let module = wat::parse_str(format!(r#"(module (import "wasi_snapshot_preview1" "path_open" (func)) (memory (export "memory") 1) (@custom "rustify" "{section}"))"#)).unwrap();
    assert!(put(module).await.is_err());
    // Sixty-four thousand pages from the start.
    let module = wat::parse_str(format!(r#"(module (memory (export "memory") 60000) (@custom "rustify" "{section}"))"#)).unwrap();
    assert!(put(module).await.is_err());
}

#[tokio::test]
async fn what_it_says_of_itself_is_checked() {
    let _guard = mock::lock_and_reset();
    let with = |from: &str, to: &str| wasm_saying(&manifest("").replace(from, to), "");
    for (from, to) in [
        ("\"api\":1", "\"api\":2"), ("org.example.p", "../../x"), ("\"name\":\"P\"", "\"name\":\"\u{202E}P\""), ("[\"lyrics\",\"stream\",\"facts\",\"visual\"]", "[]"),
        ("*.cdn.example.org", "*.org"), ("*.cdn.example.org", "*"), ("api.example.org", "127.0.0.1"), ("api.example.org", "a.org/x"), ("api.example.org", "API.example.org"), ("api.example.org", "localhost"),
    ] {
        assert!(look::<MockEnv>(None, Some(with(from, to))).await.is_err(), "{to}");
    }
    assert!(look::<MockEnv>(None, Some(b"\0asm\x01\0\0\0".to_vec())).await.is_err());
    assert!(look::<MockEnv>(None, Some(b"MZ".to_vec())).await.is_err());
}

#[tokio::test]
async fn only_what_was_looked_at_is_installed_and_only_that_runs() {
    let _guard = mock::lock_and_reset();
    let seen = look::<MockEnv>(None, Some(wasm(&says("lyrics", "{}")))).await.unwrap();
    assert!(install::<MockEnv>("something else").await.is_err());
    install::<MockEnv>(&seen.sha256).await.unwrap();
    assert!(install::<MockEnv>(&seen.sha256).await.is_err());
    let other = base64::engine::general_purpose::STANDARD.encode(wasm(&says("lyrics", r#"{"text":"another"}"#)));
    mock::state().storage.insert("plugin-file-org.example.p".into(), other);
    assert!(ask::<MockEnv>("org.example.p", Kind::Lyrics, &song()).await.is_err());
}

#[tokio::test]
async fn a_sound_is_only_taken_from_where_it_said() {
    let _guard = mock::lock_and_reset();
    for (url, fine) in [("https://a.cdn.example.org/s.mp3", true), ("https://evil.example.net/s.mp3", false), ("http://127.0.0.1:9/s", false)] {
        put(wasm(&says("stream", &format!(r#"{{"url":"{url}"}}"#)))).await.unwrap();
        assert_eq!(ask::<MockEnv>("org.example.p", Kind::Stream, &song()).await.is_ok(), fine, "{url}");
    }
    put(wasm(&says("facts", r#"[{"name":"Label","value":"One","url":"javascript:alert(1)"},{"name":"x","value":""}]"#))).await.unwrap();
    assert_eq!(ask::<MockEnv>("org.example.p", Kind::Facts, &song()).await.unwrap(), Some(json!([{ "name": "Label", "value": "One", "url": null }])));
}

#[tokio::test]
async fn a_visualiser_remembers_from_one_picture_to_the_next() {
    let _guard = mock::lock_and_reset();
    // Two by one, whose first byte goes up by one each time.
    let body = r#"(func (export "draw") (param i32 i32) (result i64)
        (i32.store8 (i32.const 16) (i32.add (i32.load8_u (i32.const 16)) (i32.const 1))) (i64.const 0x0000001000000008))"#;
    put(wasm(body)).await.unwrap();
    for turn in 1..4u8 {
        let picture = draw::<MockEnv>("org.example.p", 2, 1, json!({ "ms": 0 })).await.unwrap();
        assert_eq!(base64::engine::general_purpose::STANDARD.decode(picture).unwrap()[54..], [0, 0, turn, 255, 0, 0, 0, 255]);
    }
    assert!(draw::<MockEnv>("org.example.p", 3, 1, json!({})).await.is_err());
}

/// The kit's own, built with `cargo build --release --target wasm32-unknown-unknown` in tools/plugins.
fn example(name: &str) -> Vec<u8> {
    let path = format!("{}/../tools/plugins/target/wasm32-unknown-unknown/release/{name}.wasm", env!("CARGO_MANIFEST_DIR"));
    std::fs::read(path).expect("build tools/plugins first")
}

#[tokio::test]
#[ignore = "needs tools/plugins built"]
async fn the_kits_examples_work() {
    let _guard = mock::lock_and_reset();
    mock::on_dns("musicbrainz.org", vec![[93, 184, 216, 34].into()]);
    let answer = r#"{"recordings":[{"id":"abc","title":"T","first-release-date":"1999-05-01","tags":[{"name":"rock"}],
        "releases":[{"id":"r2","title":"Later","date":"2004","country":"US"},{"id":"r1","title":"First","date":"1999-05-01","country":"GB"}]}]}"#;
    mock::on_prefix("https://musicbrainz.org/ws/2/isrc/GBAYE0000001", HttpResponse::ok(answer));
    put(example("musicbrainz")).await.unwrap();
    let facts = ask::<MockEnv>("rustify.example.musicbrainz", Kind::Facts, &TrackQuery { isrc: "GBAYE0000001".into(), ..song() }).await.unwrap().unwrap();
    assert_eq!(facts[0], json!({ "name": "First released", "value": "1999-05-01", "url": null }));
    assert_eq!(facts[1], json!({ "name": "On", "value": "First (GB)", "url": "https://musicbrainz.org/release/r1" }));
    assert_eq!(ask::<MockEnv>("rustify.example.musicbrainz", Kind::Facts, &song()).await.unwrap(), None);

    put(example("plasma")).await.unwrap();
    let began = std::time::Instant::now();
    let mut last = String::new();
    for ms in 0..100 {
        let moment = json!({ "ms": ms * 33, "beat": 0.5, "level": 0.8, "bpm": 120.0, "red": 1.0, "green": 0.3, "blue": 0.2 });
        let picture = draw::<MockEnv>("rustify.example.plasma", 192, 108, moment).await.unwrap();
        assert_ne!(picture, last);
        last = picture;
    }
    println!("a picture in {:.1} ms", began.elapsed().as_secs_f64() * 10.0);
}
