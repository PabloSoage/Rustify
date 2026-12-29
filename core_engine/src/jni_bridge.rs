// core_engine/src/jni_bridge.rs
//
// The JVM's way in, for Android and the desktop: `JniCore` in Kotlin.
//
// One function carries the API: `callNative(method, args)` over `dispatch`, the same dispatcher iOS
// and the web call, so a method is written once for every platform. The rest are here because JSON
// would cost them something: samples cross as a float array, the ad blocker answers once per request
// of a page from the WebView's own thread, and the desktop's media controls and window frame exist
// nowhere else.
//
// A new method goes in `dispatch` or `request`, not here.

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::{EnvUnowned, Outcome};

use crate::{adblock_engine, dispatch, env, insight, serialize_result, tempo, voice, BRIDGE_FAILURE_JSON};
#[cfg(feature = "media-controls")]
use crate::spotify;
#[cfg(feature = "media-controls")]
use crate::media_controls;
#[cfg(feature = "window-style")]
use crate::window_style;

/// Helper macro to reduce boilerplate in JNI bridge functions.
/// Handles the EnvUnowned → Env upgrade, string conversion, and error handling.
macro_rules! jni_bridge {
    // Variant for functions that return a jstring
    ($env_unowned:ident, |$env:ident| $body:expr) => {{
        let env_outcome = $env_unowned.with_env(|$env| -> jni::errors::Result<jstring> {
            let response_str: String = $body;
            let output = $env.new_string(response_str)?;
            Ok(output.into_raw())
        });
        match env_outcome.into_outcome() {
            Outcome::Ok(j_str) => j_str,
            _ => {
                <env::android::AndroidEnv as env::Env>::log(
                    env::LogLevel::Error,
                    "Engine",
                    "bridge failed or panicked; answering with a permanent failure",
                );
                let fallback = $env_unowned.with_env(|env| -> jni::errors::Result<jstring> {
                    Ok(env.new_string(BRIDGE_FAILURE_JSON)?.into_raw())
                });
                match fallback.into_outcome() {
                    Outcome::Ok(j_str) => j_str,
                    _ => std::ptr::null_mut(),
                }
            }
        }
    }};
}

/// Any method of [`dispatch`], by name, with its arguments as a JSON object. Blocks its thread until
/// the core answers.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_callNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    method: JString<'local>,
    args_json: JString<'local>,
) -> jstring {
    jni_bridge!(env_unowned, |env| {
        let method = method.mutf8_chars(env)?.to_string();
        let args = args_json.mutf8_chars(env)?.to_string();
        dispatch::answer(&method, &args)
    })
}

/// JNI Bridge: the tempo of mono PCM (-1..1) at `sample_rate`, as a JSON `tempo::Estimate`, or
/// `null` with under 6 s of audio. CPU only, no I/O; the app calls it off the main thread.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_tempoOfNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: jni::objects::JFloatArray<'local>,
    sample_rate: jint,
) -> jstring {
    jni_bridge!(env_unowned, |env| {
        let n = samples.len(env)?;
        let mut buf = vec![0f32; n];
        samples.get_region(env, 0, &mut buf)?;
        let mut t = tempo::Tempo::new(sample_rate.max(1) as u32);
        t.push(&buf);
        serialize_result::<_, String>(Ok(t.estimate()))
    })
}

/// The impulse responses in Android's chain of effects, by id, as [`HEARINGS`].
static CONVOLVERS: std::sync::Mutex<std::collections::BTreeMap<i32, crate::convolve::Convolver>> =
    std::sync::Mutex::new(std::collections::BTreeMap::new());

/// JNI Bridge: the impulse response in the file `path`, for songs at `sample_rate`; 0 if it is none. Reads a file.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_convolveStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    sample_rate: jint,
) -> jint {
    let made = env_unowned.with_env(|env| -> jni::errors::Result<jint> {
        let path: String = path.try_to_string(env)?;
        let wav = std::fs::read(path).ok().and_then(|bytes| crate::convolve::read(&bytes).ok());
        let Some(wav) = wav else { return Ok(0) };
        let convolver = crate::convolve::Convolver::new(&wav, sample_rate.max(1) as u32);
        let mut all = crate::locked(&CONVOLVERS);
        let id = all.last_key_value().map_or(1, |(last, _)| last.wrapping_add(1).max(1));
        all.insert(id, convolver);
        Ok(id)
    });
    match made.into_outcome() {
        Outcome::Ok(id) => id,
        _ => 0,
    }
}

/// JNI Bridge: the first `n` of `samples`, interleaved stereo, through it, in place. CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_convolveNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: jni::objects::JFloatArray<'local>,
    n: jint,
) {
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let mut buf = vec![0f32; (n.max(0) as usize).min(samples.len(env)?)];
            samples.get_region(env, 0, &mut buf)?;
            if let Some(convolver) = crate::locked(&CONVOLVERS).get_mut(&id) {
                convolver.process(&mut buf);
            }
            samples.set_region(env, 0, &buf)
        })
        .into_outcome();
}

/// JNI Bridge: lets go of it.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_convolveEndNative<'local>(_env: EnvUnowned<'local>, _class: JClass<'local>, id: jint) {
    crate::locked(&CONVOLVERS).remove(&id);
}

/// The songs Android is decoding to measure, by the id it holds. A map and not a pointer handed to
/// Kotlin: an id used after its end finds nothing.
static HEARINGS: std::sync::Mutex<std::collections::BTreeMap<i32, insight::Hearing>> =
    std::sync::Mutex::new(std::collections::BTreeMap::new());

/// JNI Bridge: starts hearing a song; answers the id for the next two. Memory only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_hearingStartNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
    channels: jint,
) -> jint {
    let hearing = insight::Hearing::new(sample_rate.max(1) as u32, channels.clamp(1, 16) as usize);
    let mut hearings = HEARINGS.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let id = hearings.last_key_value().map_or(1, |(last, _)| last.wrapping_add(1).max(1));
    hearings.insert(id, hearing);
    id
}

/// JNI Bridge: the next `n` samples of the song, interleaved PCM (-1..1). CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_hearingPushNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: jni::objects::JFloatArray<'local>,
    n: jint,
) {
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let mut buf = vec![0f32; (n.max(0) as usize).min(samples.len(env)?)];
            samples.get_region(env, 0, &mut buf)?;
            if let Some(hearing) = HEARINGS.lock().unwrap_or_else(std::sync::PoisonError::into_inner).get_mut(&id) {
                hearing.push(&buf);
            }
            Ok(())
        })
        .into_outcome();
}

/// JNI Bridge: the end of the song `track_id`: its `loudness::Measured` as JSON, or `null` for silence and
/// for under 400 ms. What it is made of (`insight`) is kept for `songInsight`; an empty id is a song given
/// up on, and keeps nothing. Writes a file.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_hearingEndNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    track_id: JString<'local>,
) -> jstring {
    jni_bridge!(env_unowned, |env| {
        let track_id = track_id.mutf8_chars(env)?.to_string();
        let hearing = HEARINGS.lock().unwrap_or_else(std::sync::PoisonError::into_inner).remove(&id).filter(|_| !track_id.is_empty());
        serialize_result::<_, String>(Ok(hearing.and_then(|h| {
            if let Some(heard) = h.listener.finish(crate::get_runtime().block_on(insight::told_meter::<env::android::AndroidEnv>(&track_id))) {
                // Not kept, it is heard again another time.
                let _ = crate::get_runtime().block_on(insight::keep::<env::android::AndroidEnv>(&track_id, &heard));
            }
            h.meter.measured()
        })))
    })
}

/// The songs Android is decoding to take their voice out (`voice`), by the id it holds, as [`HEARINGS`].
/// Each in its own lock: a push takes seconds, and must not hold the others.
static SEPARATIONS: std::sync::Mutex<std::collections::BTreeMap<i32, std::sync::Arc<std::sync::Mutex<Option<voice::Work>>>>> =
    std::sync::Mutex::new(std::collections::BTreeMap::new());

/// JNI Bridge: starts separating a song into `dir`, whose network must be there already; answers the id for
/// the next two, or 0 when it is being separated already or cannot be (`voiceState` says why). Opens a file.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_voiceStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    dir: JString<'local>,
    track_id: JString<'local>,
    sample_rate: jint,
    channels: jint,
    parts: jboolean,
) -> jint {
    let mut id = 0;
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let (dir, track_id) = (dir.mutf8_chars(env)?.to_string(), track_id.mutf8_chars(env)?.to_string());
            let work = voice::Work::start(std::path::Path::new(&dir), &track_id, sample_rate.max(1) as u32, channels.clamp(1, 16) as usize, parts);
            let Ok(Some(work)) = work else { return Ok(()) };
            let mut separations = crate::locked(&SEPARATIONS);
            id = separations.last_key_value().map_or(1, |(last, _)| last.wrapping_add(1).max(1));
            separations.insert(id, std::sync::Arc::new(std::sync::Mutex::new(Some(work))));
            Ok(())
        })
        .into_outcome();
    id
}

/// JNI Bridge: the next `n` samples of the song, interleaved PCM (-1..1); false when there is no use in going
/// on. Every ten seconds of them it takes seconds of CPU.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_voicePushNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: jni::objects::JFloatArray<'local>,
    n: jint,
) -> jboolean {
    let mut goes_on = false;
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let mut buf = vec![0f32; (n.max(0) as usize).min(samples.len(env)?)];
            samples.get_region(env, 0, &mut buf)?;
            let work = crate::locked(&SEPARATIONS).get(&id).cloned();
            goes_on = work.is_some_and(|w| crate::locked(&w).as_mut().is_some_and(|w| w.push(&buf) == Ok(true)));
            Ok(())
        })
        .into_outcome();
    if goes_on { JNI_TRUE } else { JNI_FALSE }
}

/// JNI Bridge: the end of the song: its file and its voice's levels are kept. `why` says why it could not be
/// read to its end, and is empty when it was; null is a song given up on. Writes files.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_voiceEndNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    why: JString<'local>,
) {
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let why = if why.is_null() { None } else { Some(why.mutf8_chars(env)?.to_string()) };
            let work = crate::locked(&SEPARATIONS).remove(&id).and_then(|w| crate::locked(&w).take());
            match (work, why) {
                (Some(work), Some(why)) if why.is_empty() => drop(work.finish::<env::android::AndroidEnv>()),
                (Some(work), Some(why)) => work.give_up(&why),
                _ => {}
            }
            Ok(())
        })
        .into_outcome();
}

/// The long recording Android is decoding (`session`): one at a time.
static SESSION: std::sync::Mutex<Option<crate::session::Work>> = std::sync::Mutex::new(None);

/// JNI Bridge: starts going through a recording, `ask` being a `session::Ask`; false while another goes through.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sessionStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    ask: JString<'local>,
    sample_rate: jint,
    channels: jint,
) -> jboolean {
    let mut started = false;
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let Ok(ask) = serde_json::from_str(&ask.mutf8_chars(env)?.to_string()) else { return Ok(()) };
            let work = crate::session::Work::start::<env::android::AndroidEnv>(ask, sample_rate.max(1) as u32, channels.clamp(1, 16) as usize);
            started = work.is_some();
            if started {
                *crate::locked(&SESSION) = work;
            }
            Ok(())
        })
        .into_outcome();
    if started { JNI_TRUE } else { JNI_FALSE }
}

/// JNI Bridge: the next `n` samples of the recording, interleaved PCM (-1..1); false when there is no use in going on.
/// Writes files when it is being cut.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sessionPushNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: jni::objects::JFloatArray<'local>,
    n: jint,
) -> jboolean {
    let mut goes_on = false;
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let mut buf = vec![0f32; (n.max(0) as usize).min(samples.len(env)?)];
            samples.get_region(env, 0, &mut buf)?;
            let mut session = crate::locked(&SESSION);
            match session.as_mut().map(|w| w.push(&buf)) {
                Some(Ok(more)) => goes_on = more,
                Some(Err(why)) => if let Some(work) = session.take() { work.give_up(&why) },
                None => {}
            }
            Ok(())
        })
        .into_outcome();
    if goes_on { JNI_TRUE } else { JNI_FALSE }
}

/// JNI Bridge: the end of the recording. `why` as in `voiceEndNative`.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sessionEndNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    why: JString<'local>,
) {
    let _ = env_unowned
        .with_env(|env| -> jni::errors::Result<()> {
            let why = if why.is_null() { None } else { Some(why.mutf8_chars(env)?.to_string()) };
            let work = crate::locked(&SESSION).take();
            match (work, why) {
                (Some(work), Some(why)) if why.is_empty() => drop(work.finish::<env::android::AndroidEnv>()),
                (Some(work), Some(why)) => work.give_up(&why),
                _ => {}
            }
            Ok(())
        })
        .into_outcome();
}

/// JNI Bridge: compile filter lists (uBO/EasyList syntax) into the blocking engine.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_adblockLoadRulesNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    rules: JString<'local>,
) -> jboolean {
    let mut ok = false;
    let _ = env_unowned.with_env(|env| -> jni::errors::Result<()> {
        let rules_str = rules.mutf8_chars(env)?.to_string();
        ok = adblock_engine::load_rules(&rules_str);
        Ok(())
    });
    if ok { JNI_TRUE } else { JNI_FALSE }
}

/// JNI Bridge: should this request be blocked? Called once per WebView request, so it must be cheap
/// and must never panic — every failure path answers "don't block".
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_adblockMatchesNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    source_url: JString<'local>,
    resource_type: JString<'local>,
) -> jboolean {
    let mut blocked = false;
    let _ = env_unowned.with_env(|env| -> jni::errors::Result<()> {
        let url_s = url.mutf8_chars(env)?.to_string();
        let src_s = source_url.mutf8_chars(env)?.to_string();
        let type_s = resource_type.mutf8_chars(env)?.to_string();
        blocked = adblock_engine::matches(&url_s, &src_s, &type_s);
        Ok(())
    });
    if blocked { JNI_TRUE } else { JNI_FALSE }
}

/// JNI Bridge: is a compiled engine available?
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_adblockIsReadyNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
) -> jboolean {
    if std::panic::catch_unwind(adblock_engine::is_ready).unwrap_or(false) { JNI_TRUE } else { JNI_FALSE }
}

/// JNI Bridge: release the compiled engine (web player closed).
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_adblockClearNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
) {
    let _ = std::panic::catch_unwind(adblock_engine::clear);
}

/// JNI Bridge: analyse one frame of mono PCM. Answers `bands` dB values, then RMS and peak; an empty
/// array when the input is unusable (not a power of two, too short) or anything fails. `kernel` is a
/// [`dsp::Kernel`] id, or empty for the best this CPU has.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_dspAnalyzeNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: jni::objects::JFloatArray<'local>,
    sample_rate: jint,
    bands: jint,
    kernel: JString<'local>,
) -> jni::sys::jfloatArray {
    let outcome = env_unowned.with_env(|env| -> jni::errors::Result<jni::sys::jfloatArray> {
        let n = samples.len(env)?;
        let mut buf = vec![0f32; n];
        samples.get_region(env, 0, &mut buf)?;
        let wanted = kernel.mutf8_chars(env)?.to_string();
        let values = dispatch::analyse_frame(&buf, i64::from(sample_rate), i64::from(bands), &wanted);
        let out = env.new_float_array(values.len())?;
        out.set_region(env, 0, &values)?;
        Ok(out.into_raw())
    });
    match outcome.into_outcome() {
        Outcome::Ok(arr) => arr,
        _ => std::ptr::null_mut(),
    }
}

/// JNI Bridge: push one frame into the key and mel analysis. Answers `[columns, key, r, chroma×12,
/// columns×52 mel dB]`: `columns` is 0, or 16 when this frame completed a batch (one matrix product);
/// `key` is 0–11 major on C…B, 12–23 minor, -1 when there is none yet; `r` its correlation. Empty
/// on unusable input. `reset` starts over (the lab opened, or the song changed).
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_dspTonalNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: jni::objects::JFloatArray<'local>,
    sample_rate: jint,
    reset: jboolean,
) -> jni::sys::jfloatArray {
    let outcome = env_unowned.with_env(|env| -> jni::errors::Result<jni::sys::jfloatArray> {
        let n = samples.len(env)?;
        let mut buf = vec![0f32; n];
        samples.get_region(env, 0, &mut buf)?;
        let values = dispatch::tonal_frame(&buf, i64::from(sample_rate), reset == JNI_TRUE);
        let out = env.new_float_array(values.len())?;
        out.set_region(env, 0, &values)?;
        Ok(out.into_raw())
    });
    match outcome.into_outcome() {
        Outcome::Ok(arr) => arr,
        _ => std::ptr::null_mut(),
    }
}

#[cfg(feature = "media-controls")]
static MEDIA_CONTROLS: std::sync::Mutex<Option<std::sync::Arc<media_controls::Controls>>> =
    std::sync::Mutex::new(None);

#[cfg(feature = "media-controls")]
fn media_controls() -> Option<std::sync::Arc<media_controls::Controls>> {
    MEDIA_CONTROLS
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

/// JNI Bridge: registers with the system's media controls. `hwnd` is the window handle on Windows
/// (0 elsewhere). Idempotent.
#[cfg(feature = "media-controls")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_SystemMediaControls_startNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    display_name: JString<'local>,
    hwnd: jni::sys::jlong,
) -> jstring {
    jni_bridge!(env_unowned, |env| {
        let name = display_name.mutf8_chars(env)?.to_string();
        let mut slot = MEDIA_CONTROLS.lock().unwrap_or_else(|e| e.into_inner());
        let started = if slot.is_some() {
            Ok(())
        } else {
            let handle = if hwnd != 0 { Some(hwnd as usize) } else { None };
            media_controls::Controls::start(&name, handle)
                .map(|controls| *slot = Some(std::sync::Arc::new(controls)))
        };
        serialize_result(started.map(|_| spotify::models::OperationResult {
            success: true,
            error: None,
        }))
    })
}

/// JNI Bridge: one `media_controls::Update` (JSON). Queues it and answers at once.
#[cfg(feature = "media-controls")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_SystemMediaControls_updateNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    update_json: JString<'local>,
) -> jstring {
    jni_bridge!(env_unowned, |env| {
        let raw = update_json.mutf8_chars(env)?.to_string();
        match serde_json::from_str::<media_controls::Update>(&raw) {
            Err(e) => serialize_result::<(), _>(Err(e)),
            Ok(update) => match media_controls() {
                Some(controls) if controls.update(update) => {
                    serialize_result::<_, String>(Ok(spotify::models::OperationResult {
                        success: true,
                        error: None,
                    }))
                }
                _ => serialize_result::<(), _>(Err("media controls are not running".to_string())),
            },
        }
    })
}

/// JNI Bridge: the next `media_controls::Request` as JSON, or `null` after `timeout_ms`.
#[cfg(feature = "media-controls")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_SystemMediaControls_pollNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    timeout_ms: jint,
) -> jstring {
    jni_bridge!(env_unowned, |_env| {
        let timeout = std::time::Duration::from_millis(timeout_ms.max(0) as u64);
        match media_controls().and_then(|controls| controls.poll(timeout)) {
            Some(request) => serde_json::to_string(&request).unwrap_or_else(|_| "null".to_string()),
            None => "null".to_string(),
        }
    })
}

/// JNI Bridge: unregisters from the system's media controls.
#[cfg(feature = "media-controls")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_SystemMediaControls_stopNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
) -> jstring {
    jni_bridge!(env_unowned, |_env| {
        let taken = MEDIA_CONTROLS.lock().unwrap_or_else(|e| e.into_inner()).take();
        drop(taken);
        serialize_result::<_, String>(Ok(spotify::models::OperationResult {
            success: true,
            error: None,
        }))
    })
}

/// JNI Bridge: paints the desktop window's frame in the app's colours (a dark title bar on
/// Windows; nothing elsewhere). `hwnd` is the window's native handle. Answers whether it took.
#[cfg(feature = "window-style")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_WindowStyle_darkFrameNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    hwnd: jni::sys::jlong,
) -> jni::sys::jboolean {
    window_style::dark_frame(hwnd as isize)
}

/// JNI Bridge: sets the Windows AppUserModelID and registers `DisplayName` + `IconUri` under HKCU
/// so Windows 11's media overlay (SMTC) shows "Rustify" with its icon instead of "Unknown app".
#[cfg(feature = "window-style")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_WindowStyle_registerAppIdentityNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    aumid: JString<'local>,
    display_name: JString<'local>,
    icon_path: JString<'local>,
) -> jni::sys::jboolean {
    let ok = env_unowned
        .with_env(|env| -> Result<bool, jni::errors::Error> {
            let aumid_s = aumid.mutf8_chars(env)?.to_string();
            let name_s = display_name.mutf8_chars(env)?.to_string();
            let icon_s = icon_path.mutf8_chars(env)?.to_string();
            let icon = (!icon_s.is_empty()).then_some(icon_s.as_str());
            Ok(window_style::register_app_identity(&aumid_s, &name_s, icon))
        })
        .resolve::<jni::errors::ThrowRuntimeExAndDefault>();
    ok
}

#[cfg(test)]
mod tests {
    /// A name that is on one side only is an `UnsatisfiedLinkError` the first time it is called, and no
    /// Android test loads the library.
    #[test]
    fn every_function_kotlin_declares_is_here_and_the_other_way_round() {
        let rust = include_str!("jni_bridge.rs");
        let kotlin = [
            ("bridge_JniCore", include_str!("../../shared/src/jvmCommonMain/kotlin/com/varuna/rustify/bridge/JniCore.kt")),
            (
                "engine_SystemMediaControls",
                include_str!("../../shared/src/desktopMain/kotlin/com/varuna/rustify/engine/SystemMediaControls.kt"),
            ),
            ("engine_WindowStyle", include_str!("../../shared/src/desktopMain/kotlin/com/varuna/rustify/engine/WindowStyle.kt")),
        ];
        let mut declared = Vec::new();
        for (class, source) in kotlin {
            let mut before = "";
            for line in source.lines() {
                if let Some((visibility, rest)) = line.split_once("external fun ") {
                    let name = rest.split('(').next().unwrap();
                    if visibility.contains("internal") {
                        assert_eq!(before.trim(), format!("@JvmName(\"{name}\")"), "Kotlin would rename {name}");
                    }
                    declared.push(format!("{class}_{name}"));
                }
                before = line;
            }
        }
        let mut here: Vec<String> = rust
            .lines()
            .filter_map(|l| l.strip_prefix("pub extern \"system\" fn Java_com_varuna_rustify_"))
            .map(|l| l.split('<').next().unwrap().to_string())
            .collect();
        declared.sort();
        here.sort();
        assert_eq!(declared, here);
    }
}
