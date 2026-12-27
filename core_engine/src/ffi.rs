// core_engine/src/ffi.rs
//
// The C ABI: the core for callers that are not a JVM — iOS first (Kotlin/Native through cinterop, or
// Swift), docs `24` §3 and `25`.
//
// One entry point, `rustify_call("searchSpotify", "{…}")`, over the dispatcher every platform calls
// (`dispatch.rs`), which holds the methods, their arguments and what they answer. Left out of it on purpose:
//
// - `adblock*`: they filter the requests of the in-app Spotify Web Player, which is an Android WebView.
// - The desktop's media controls and window frame (`jni_bridge.rs`). On iOS, Now Playing and the remote
//   commands are MPNowPlayingInfoCenter and MPRemoteCommandCenter, which the app drives itself.
//
// Memory: every string returned is allocated here and must be handed back to `rustify_free`. A null
// argument is read as `{}`. Nothing here panics across the boundary: a panic inside a method answers
// a permanent failure.

use std::ffi::{c_char, CStr, CString};

/// Calls `method` with `args_json` (a JSON object) and answers JSON. Free the answer with
/// [`rustify_free`].
///
/// # Safety
/// `method` and `args_json` must each be null or a valid NUL-terminated string that stays alive for
/// the duration of the call.
#[no_mangle]
pub unsafe extern "C" fn rustify_call(method: *const c_char, args_json: *const c_char) -> *mut c_char {
    // SAFETY: the caller promises valid C strings or null.
    let method = unsafe { read(method) };
    let args = unsafe { read(args_json) };
    let answer = std::panic::catch_unwind(|| crate::dispatch::answer(&method, &args))
        .unwrap_or_else(|_| crate::BRIDGE_FAILURE_JSON.to_string());
    into_c(answer)
}

/// Releases a string this library returned. Null is ignored.
///
/// # Safety
/// `s` must be null or a pointer returned by this library that has not been freed yet.
#[no_mangle]
pub unsafe extern "C" fn rustify_free(s: *mut c_char) {
    if !s.is_null() {
        // SAFETY: `s` came from `CString::into_raw` in `into_c`.
        drop(unsafe { CString::from_raw(s) });
    }
}

/// The core's version (`Cargo.toml`), so a mismatched framework and app can say so. Free it.
#[no_mangle]
pub extern "C" fn rustify_version() -> *mut c_char {
    into_c(env!("CARGO_PKG_VERSION").to_string())
}

/// # Safety
/// `p` must be null or a valid NUL-terminated string.
unsafe fn read(p: *const c_char) -> String {
    if p.is_null() {
        return "{}".to_string();
    }
    // SAFETY: as promised by the caller.
    unsafe { CStr::from_ptr(p) }.to_string_lossy().into_owned()
}

fn into_c(s: String) -> *mut c_char {
    // An interior NUL cannot be represented; JSON never carries a raw one, so this is a fallback for
    // a bug elsewhere rather than a path anyone takes.
    CString::new(s)
        .unwrap_or_else(|_| CString::new(crate::BRIDGE_FAILURE_JSON).unwrap_or_default())
        .into_raw()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch::METHODS;
    use serde_json::Value;

    fn call(method: &str, args: &str) -> String {
        let m = CString::new(method).unwrap();
        let a = CString::new(args).unwrap();
        // SAFETY: both strings live until the end of the call; the answer is freed below.
        unsafe {
            let answer = rustify_call(m.as_ptr(), a.as_ptr());
            let text = CStr::from_ptr(answer).to_string_lossy().into_owned();
            rustify_free(answer);
            text
        }
    }

    #[test]
    fn an_unknown_method_is_a_permanent_failure_not_a_crash() {
        let answer: Value = serde_json::from_str(&call("noSuchThing", "{}")).unwrap();
        assert_eq!(answer["success"], false);
        assert_eq!(answer["kind"], "permanent");
    }

    #[test]
    fn null_arguments_read_as_an_empty_object() {
        let m = CString::new("searchQuery").unwrap();
        // SAFETY: a null `args_json` is documented as allowed.
        let answer = unsafe { rustify_call(m.as_ptr(), std::ptr::null()) };
        // SAFETY: freshly returned by rustify_call.
        let text = unsafe { CStr::from_ptr(answer) }.to_string_lossy().into_owned();
        unsafe { rustify_free(answer) };
        assert_eq!(text, "[]");
    }

    #[test]
    fn links_answer_what_the_jni_bridge_answers() {
        let answer: Value = serde_json::from_str(&call(
            "parseLink",
            r#"{"text":"https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"}"#,
        ))
        .unwrap();
        assert_eq!(answer["kind"], "track");
        assert_eq!(answer["id"], "4uLU6hMCjMI75M1A2tKUQC");
    }

    #[test]
    fn search_index_then_query_round_trips() {
        call(
            "searchIndex",
            r#"{"name":"ffi-test","items":[{"id":"a","fields":["Björk","Jóga"]},{"id":"b","fields":["Queen"]}]}"#,
        );
        assert_eq!(
            call("searchQuery", r#"{"name":"ffi-test","query":"bjork","limit":10}"#),
            r#"["a"]"#
        );
        call("searchForget", r#"{"name":"ffi-test"}"#);
    }

    #[test]
    fn the_reducer_is_reachable() {
        let answer: Value = serde_json::from_str(&call(
            "playerReduce",
            r#"{"state":{"queue":["x","y"],"index":0,"position_ms":0},"action":{"type":"next"}}"#,
        ))
        .unwrap();
        assert_eq!(answer["state"]["index"], 1);
    }

    #[test]
    fn every_listed_method_is_dispatched() {
        // Methods that would reach the network or start threads are not called; the rest of the
        // list is checked for being known (an unknown one answers "unknown method").
        let offline = [
            "parseLink",
            "searchQuery",
            "searchForget",
            "isSpotifyAuthenticated",
            "getSpotifyHashes",
            "findLocalMatch",
            "lyricsMatch",
            "arrangeReleases",
            "bpmAnalyze",
            "tempoOf",
            "autoEqBands",
            "getAlternativeTrack",
            "castUrlFor",
            "castSession",
            "readTags",
            "readCover",
            "writeTags",
        ];
        for method in offline {
            assert!(!call(method, "{}").contains("unknown method"), "{method}");
        }
        let mut seen = std::collections::HashSet::new();
        for method in METHODS.iter().chain(crate::request::METHODS) {
            assert!(seen.insert(*method), "{method} listed twice");
        }
    }

    #[test]
    fn the_header_lists_every_method() {
        let header = include_str!("../include/rustify.h");
        for method in METHODS.iter().chain(crate::request::METHODS) {
            assert!(header.contains(&format!(" {method} {{")), "{method} is not in rustify.h");
        }
    }

    #[test]
    fn a_stream_request_that_does_not_parse_is_refused_as_over_jni() {
        assert_eq!(
            call("registerLocalStream", "{}"),
            r#"{"status":"refused","reason":"bad request"}"#
        );
    }

    #[test]
    fn the_tags_of_no_file_are_a_failure_as_over_jni() {
        for (method, args) in [
            ("readTags", r#"{"path":"/no/such/rustify/file.mp3"}"#),
            ("readCover", r#"{"path":"/no/such/rustify/file.mp3"}"#),
            ("writeTags", r#"{"path":"/no/such/rustify/file.mp3","tags":{"title":"x"}}"#),
            ("writeTags", r#"{"path":"/no/such/rustify/file.mp3"}"#),
        ] {
            let answer: Value = serde_json::from_str(&call(method, args)).unwrap();
            assert_eq!(answer["success"], false, "{method} {args}");
        }
    }

    #[test]
    fn too_little_audio_has_no_tempo_as_over_jni() {
        assert_eq!(call("tempoOf", r#"{"samples":[0.0,0.5,-0.5],"sampleRate":44100}"#), "null");
    }

    // Only where the C ABI has the engine (desktop-audio); elsewhere it answers no samples at all.
    #[cfg(feature = "desktop-audio")]
    #[test]
    fn engine_tap_dispatch_returns_sample_rate_and_samples() {
        let res: Value = serde_json::from_str(&call("engineTap", r#"{"n":16}"#)).unwrap();
        assert!(res["sampleRate"].as_u64().is_some());
        assert_eq!(res["samples"].as_array().unwrap().len(), 16);
    }

    #[test]
    fn the_version_is_the_crate_version() {
        let v = rustify_version();
        // SAFETY: freshly returned by rustify_version.
        let text = unsafe { CStr::from_ptr(v) }.to_string_lossy().into_owned();
        unsafe { rustify_free(v) };
        assert_eq!(text, env!("CARGO_PKG_VERSION"));
    }

    #[test]
    fn dsp_operations_work_via_ffi() {
        let info: Value = serde_json::from_str(&call("dspInfo", "{}")).unwrap();
        assert!(info["kernels"].as_array().is_some());
        assert!(info["mat_kernels"].as_array().is_some());

        let bench: Value = serde_json::from_str(&call("dspBench", r#"{"n":64,"iterations":1}"#)).unwrap();
        assert!(!bench.as_array().unwrap().is_empty());

        let mat_bench: Value = serde_json::from_str(&call("dspMatBench", r#"{"n":64,"iterations":1}"#)).unwrap();
        assert!(!mat_bench.as_array().unwrap().is_empty());

        let samples: Vec<f64> = (0..64).map(|i| (i as f64 * 0.1).sin()).collect();
        let samples_json = serde_json::to_string(&samples).unwrap();
        let analyze_arg = format!(r#"{{"samples":{samples_json},"sampleRate":44100,"bands":16,"kernel":""}}"#);
        let analyzed: Value = serde_json::from_str(&call("dspAnalyze", &analyze_arg)).unwrap();
        assert_eq!(analyzed.as_array().unwrap().len(), 16 + 2);

        let tonal_arg = format!(r#"{{"samples":{samples_json},"sampleRate":44100,"reset":true}}"#);
        let tonal_res: Value = serde_json::from_str(&call("dspTonal", &tonal_arg)).unwrap();
        assert!(!tonal_res.as_array().unwrap().is_empty());
    }

    #[test]
    fn decode_to_wav_works_via_ffi() {
        let res: Value = serde_json::from_str(&call("decodeToWav", r#"{"src":"nonexistent.mp3","dst":"out.wav"}"#)).unwrap();
        assert_eq!(res["success"], false);
    }
}
