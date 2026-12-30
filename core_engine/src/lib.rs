// core_engine/src/lib.rs
//
// Rustify's core: what every platform's app is built over. `dispatch` is its API, one JSON call per
// method; `jni_bridge` (Android, desktop) and `ffi` (iOS, the server) are the ways into it.

// Tests hold `env::mock::lock_and_reset()` for their whole body, awaits included: that guard is what
// serialises the tests sharing the global mock. The production rule — never a lock across an
// `.await` — is checked on the library, where clippy is clean.
#![cfg_attr(test, allow(clippy::await_holding_lock))]

pub mod abx;
pub mod adblock_engine;
pub mod backup;
pub mod blend;
pub mod chapters;
pub mod codes;
pub mod connect;
pub mod dav;
pub mod devices;
pub mod home;
pub mod request;
pub mod romanize;
mod sealed;
pub mod addon;
pub mod audio;
pub mod autoeq;
mod dispatch;
pub mod cores;
pub mod dsp;
pub mod equalizer;
pub mod filters;
pub mod limiter;
pub mod reverb;
pub mod scene;
pub mod transition;
#[cfg(feature = "engine")]
pub mod engine;
#[cfg(feature = "c-api")]
pub mod ffi;
#[cfg(feature = "hotkeys")]
pub mod hotkeys;
#[cfg(feature = "media-controls")]
pub mod media_controls;
#[cfg(feature = "window-style")]
pub mod window_style;
#[cfg(feature = "secure-store")]
pub mod secrets;
pub mod far;
pub mod friends;
pub mod feel;
pub mod insight;
pub mod nn;
pub mod noise;
pub mod hum;
pub mod lyrics;
pub mod tempo;
pub mod tonal;
pub mod calendar;
pub mod env;
mod jni_bridge;
pub mod errors;
pub mod export;
pub mod links;
pub mod listened;
pub mod matcher;
pub mod feeds;
pub mod games;
pub mod alarm;
pub mod chromecast;
pub mod collection;
pub mod convolve;
pub mod color;
pub mod lights;
#[cfg(not(any(target_os = "android", target_os = "ios")))]
pub mod discord;
pub mod open_sources;
pub mod pieces;
pub mod playlists;
pub mod recognize;
pub mod resample;
pub mod memory;
pub mod metrics;
pub mod player;
pub mod proxy;
pub mod plugin;
pub mod scrobble;
pub mod jam;
pub mod search;
pub mod server;
pub mod session;
pub mod sounds;
pub mod pitch;
pub mod quality;
pub mod stretch;
pub mod structure;
pub mod spotify;
pub mod subsonic;
pub mod types;
pub mod voice;
pub mod youtube;

/// The wire contract between this crate and `bridge/SpotifyModels.kt`, written down as checked-in
/// JSON. Test-only: it produces nothing the app links against.
#[cfg(test)]
mod wire_fixtures;

use std::sync::OnceLock;
use tokio::runtime::Runtime;

// Native Rust 1.70+ thread-safe lazy initialization for the asynchronous runtime.
static RUNTIME: OnceLock<Runtime> = OnceLock::new();

/// Helper function to initialize and retrieve the Tokio Runtime securely.
///
/// `pub(crate)` since 3.0: `env::android::AndroidEnv::exec_concurrent` needs *this* runtime. A bare
/// `tokio::spawn` panics when no runtime is in scope, and JNI calls arrive on JVM threads.
pub(crate) fn get_runtime() -> &'static Runtime {
    RUNTIME.get_or_init(|| {
        // Tokio's default is a thread per core (32 on a big PC) for work that is waiting on the network
        // nearly all of its time; the CPU's own work goes to threads of its own.
        let workers = std::thread::available_parallelism().map_or(2, |n| n.get()).clamp(2, 8);
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(workers)
            .thread_name("rustify-core")
            .enable_all()
            .build()
            .expect("Failed to initialize Tokio Runtime")
    })
}

/// The failure half of the bridge's answer.
///
/// Its own struct rather than a field on `OperationResult` because seventeen call sites build that
/// one as a literal, and because these two are genuinely different shapes: a hand-written refusal
/// has no error *type* behind it to classify, while everything arriving here does.
#[derive(serde::Serialize)]
struct FailedOperation {
    success: bool,
    error: String,
    /// What kind of failure — `auth`, `rateLimited`, `transient`, `permanent`. The caller decides
    /// whether to retry from this and not from [`Self::error`]. See [`errors`].
    kind: &'static str,
}

/// Generic helper to serialize results to JSON and handle errors.
///
/// Uses serde_json for proper escaping of error messages (which may contain quotes, newlines, and
/// nested JSON from API error responses).
///
/// The error path also states the **kind** of failure. That used to be re-derived on the Kotlin side
/// by matching substrings of this very message — `"401"`, `"expired"`, `"not authenticated"` — which
/// meant the difference between "refresh the session and retry" and "give up" hung on the wording of
/// a `Display` impl. The type knew all along; now it says so. See `errors::Classify`.
fn serialize_result<T: serde::Serialize, E: std::fmt::Display + errors::Classify>(
    result: Result<T, E>,
) -> String {
    match result {
        Ok(data) => serde_json::to_string(&data).unwrap_or_else(|_| "[]".to_string()),
        Err(e) => {
            // Through `Env` rather than `eprintln!`, which on Android goes nowhere: this is the one
            // line printed for every failed bridge call, and it was invisible in logcat.
            <env::android::AndroidEnv as env::Env>::log(
                env::LogLevel::Warn,
                "Engine",
                &format!("{} ({})", e, e.kind()),
            );
            let error_response = FailedOperation {
                success: false,
                error: e.to_string(),
                kind: e.kind().as_str(),
            };
            serde_json::to_string(&error_response).unwrap_or_else(|_| {
                r#"{"success":false,"error":"Unknown error","kind":"permanent"}"#.to_string()
            })
        }
    }
}

/// A lock that a panic cannot take away: every bridge catches the panic, so with `unwrap` one while a Jam's list was
/// held left the Jam dead until the app was opened again. What it guards here is whole after every statement.
pub(crate) fn locked<T: ?Sized>(m: &std::sync::Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

/// What a bridge answers when its body panicked or a JNI call inside it failed.
///
/// `with_env` already catches the panic — jni 0.22 wraps the closure in `catch_unwind` — so the
/// process survives. What it used to hand Kotlin afterwards was `null`, into an `external fun` declared
/// to return `String`: the crash just moved to the first line that read the answer. A failure in the
/// shape every other failure has lets `classifyError` treat it like one.
const BRIDGE_FAILURE_JSON: &str =
    r#"{"success":false,"error":"internal engine error","kind":"permanent"}"#;
