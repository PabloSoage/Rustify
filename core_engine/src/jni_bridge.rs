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

use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};

use jni::objects::{JClass, JFloatArray, JString};
use jni::sys::{jboolean, jfloatArray, jint, jstring};
use jni::{EnvUnowned, Outcome};

use crate::env::android::AndroidEnv;
use crate::{adblock_engine, dispatch, env, insight, locked, serialize_result, tempo, voice, BRIDGE_FAILURE_JSON};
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
                <AndroidEnv as env::Env>::log(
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

/// What `f` answers, or the type's nothing when it failed or panicked.
fn or_nothing<'local, R: Default>(env: &mut EnvUnowned<'local>, f: impl FnOnce(&mut jni::Env<'local>) -> jni::errors::Result<R>) -> R {
    match env.with_env(f).into_outcome() {
        Outcome::Ok(value) => value,
        _ => R::default(),
    }
}

thread_local! {
    /// Where a thread's samples are copied to: a player sends hundreds of blocks a second, all of one length.
    static BLOCK: std::cell::Cell<Vec<f32>> = const { std::cell::Cell::new(Vec::new()) };
}

/// `f` over the first `n` of `samples` (all of them without it), copied out of the JVM into this thread's own block.
fn with_samples<'local, R>(
    env: &mut jni::Env<'local>,
    samples: &JFloatArray<'local>,
    n: Option<jint>,
    f: impl FnOnce(&mut jni::Env<'local>, &mut [f32]) -> jni::errors::Result<R>,
) -> jni::errors::Result<R> {
    let all = samples.len(env)?;
    let mut block = BLOCK.take();
    block.resize(n.map_or(all, |n| (n.max(0) as usize).min(all)), 0.0);
    let answer = samples.get_region(env, 0, &mut block).and_then(|()| f(env, &mut block));
    BLOCK.set(block);
    answer
}

/// What Android feeds with samples, by the id it holds. An id and not a pointer handed to Kotlin: one used after
/// its end finds nothing. Each is in its own lock, so songs are heard side by side and a push that takes seconds
/// holds nobody else.
struct Held<T>(Mutex<BTreeMap<jint, Arc<Mutex<Option<T>>>>>);

impl<T> Held<T> {
    const fn new() -> Self {
        Self(Mutex::new(BTreeMap::new()))
    }

    /// Its id, never 0.
    fn hold(&self, it: T) -> jint {
        let mut all = locked(&self.0);
        let id = all.last_key_value().map_or(1, |(last, _)| last.wrapping_add(1).max(1));
        all.insert(id, Arc::new(Mutex::new(Some(it))));
        id
    }

    fn with<R>(&self, id: jint, f: impl FnOnce(&mut T) -> R) -> Option<R> {
        let it = locked(&self.0).get(&id).cloned()?;
        let answer = locked(&it).as_mut().map(f);
        answer
    }

    /// Lets go of it, once whoever is at it has done.
    fn end(&self, id: jint) -> Option<T> {
        let it = locked(&self.0).remove(&id)?;
        let last = locked(&it).take();
        last
    }
}

/// The impulse responses in Android's chain of effects.
static CONVOLVERS: Held<crate::convolve::Convolver> = Held::new();
/// The sound effects Android is playing through ([`crate::scene::Scenes`]).
static SCENES: Held<crate::scene::Scenes> = Held::new();
static TUNERS: Held<crate::equalizer::Tuner> = Held::new();
/// The two halves of a transition ([`crate::transition::Side`]).
static SIDES: Held<crate::transition::Side> = Held::new();
static LIMITERS: Held<crate::limiter::Limiter> = Held::new();
/// The songs Android is decoding to measure.
static HEARINGS: Held<insight::Hearing> = Held::new();
/// The songs Android is decoding to take their voice out (`voice`).
static SEPARATIONS: Held<voice::Work> = Held::new();
/// The long recording Android is decoding (`session`): one at a time.
static SESSION: Mutex<Option<crate::session::Work>> = Mutex::new(None);

/// JNI Bridge: the tempo of mono PCM (-1..1) at `sample_rate`, as a JSON `tempo::Estimate`, or
/// `null` with under 6 s of audio. CPU only, no I/O; the app calls it off the main thread.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_tempoOfNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    sample_rate: jint,
) -> jstring {
    jni_bridge!(env_unowned, |env| {
        with_samples(env, &samples, None, |_, block| {
            let mut t = tempo::Tempo::new(sample_rate.max(1) as u32);
            t.push(block);
            Ok(serialize_result::<_, String>(Ok(t.estimate())))
        })?
    })
}

/// JNI Bridge: the impulse response in the file `path`, for songs at `sample_rate`; 0 if it is none. Reads a file.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_convolveStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
    sample_rate: jint,
) -> jint {
    or_nothing(&mut env_unowned, |env| {
        let wav = std::fs::read(path.try_to_string(env)?).ok().and_then(|bytes| crate::convolve::read(&bytes).ok());
        Ok(wav.map_or(0, |wav| CONVOLVERS.hold(crate::convolve::Convolver::new(&wav, sample_rate.max(1) as u32))))
    })
}

/// JNI Bridge: the first `n` of `samples`, interleaved stereo, through it, in place. CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_convolveNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: JFloatArray<'local>,
    n: jint,
) {
    or_nothing(&mut env_unowned, |env| {
        with_samples(env, &samples, Some(n), |env, block| match CONVOLVERS.with(id, |c| c.process(block)) {
            Some(()) => samples.set_region(env, 0, block),
            None => Ok(()),
        })
    })
}

/// JNI Bridge: lets go of it.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_convolveEndNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
) {
    CONVOLVERS.end(id);
}

/// JNI Bridge: the sound effects, for songs at `sample_rate`; answers the id for the next two. Memory only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sceneStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
) -> jint {
    or_nothing(&mut env_unowned, |_| Ok(SCENES.hold(crate::scene::Scenes::new(sample_rate.max(1) as u32))))
}

/// JNI Bridge: the first `n` of `samples`, interleaved stereo, through the effect called `kind`, in place. CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sceneNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    kind: JString<'local>,
    samples: JFloatArray<'local>,
    n: jint,
) {
    or_nothing(&mut env_unowned, |env| {
        let kind = crate::scene::SceneKind::named(&kind.try_to_string(env)?);
        with_samples(env, &samples, Some(n), |env, block| {
            let heard = SCENES.with(id, |s| {
                s.set(kind);
                s.process(block);
            });
            match heard {
                Some(()) => samples.set_region(env, 0, block),
                None => Ok(()),
            }
        })
    })
}

/// JNI Bridge: lets go of it.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sceneEndNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
) {
    SCENES.end(id);
}

/// JNI Bridge: the limiter, for interleaved stereo at `sample_rate`; answers the id for the next two. Memory only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_limiterStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
) -> jint {
    or_nothing(&mut env_unowned, |_| Ok(LIMITERS.hold(crate::limiter::Limiter::new(2, sample_rate.max(1) as u32))))
}

/// JNI Bridge: the first `n` of `samples`, interleaved stereo, kept within full scale, in place. CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_limiterNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: JFloatArray<'local>,
    n: jint,
) {
    or_nothing(&mut env_unowned, |env| {
        with_samples(env, &samples, Some(n), |env, block| match LIMITERS.with(id, |l| l.process(block)) {
            Some(()) => samples.set_region(env, 0, block),
            None => Ok(()),
        })
    })
}

/// JNI Bridge: lets go of it.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_limiterEndNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
) {
    LIMITERS.end(id);
}

/// JNI Bridge: the fine equaliser, for interleaved stereo at `sample_rate`; answers the id for the next three. Memory only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_tunerStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
) -> jint {
    or_nothing(&mut env_unowned, |_| Ok(TUNERS.hold(crate::equalizer::Tuner::new(sample_rate.max(1) as u32))))
}

/// JNI Bridge: its points, a list of `EqBand` as JSON. CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_tunerSetNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    points: JString<'local>,
) {
    or_nothing(&mut env_unowned, |env| {
        let points = points.try_to_string(env)?;
        TUNERS.with(id, |t| t.set(&points));
        Ok(())
    })
}

/// JNI Bridge: the first `n` of `samples`, interleaved stereo, through it, in place. CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_tunerNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: JFloatArray<'local>,
    n: jint,
) {
    or_nothing(&mut env_unowned, |env| {
        with_samples(env, &samples, Some(n), |env, block| match TUNERS.with(id, |t| t.process(block)) {
            Some(()) => samples.set_region(env, 0, block),
            None => Ok(()),
        })
    })
}

/// JNI Bridge: lets go of it.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_tunerEndNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
) {
    TUNERS.end(id);
}

/// JNI Bridge: one song's half of a transition of `frames`, interleaved; answers the id for the next two. Memory only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sideStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    leaving: jboolean,
    recipe: JString<'local>,
    frames: jint,
    channels: jint,
    sample_rate: jint,
) -> jint {
    use crate::transition::{Side, Which};
    or_nothing(&mut env_unowned, |env| {
        let recipe = serde_json::from_str(&recipe.try_to_string(env)?).unwrap_or_default();
        let which = if leaving { Which::Leaving } else { Which::Coming };
        Ok(SIDES.hold(Side::new(which, recipe, frames.max(1) as usize, channels.clamp(1, 16) as usize, sample_rate.max(1) as u32)))
    })
}

/// JNI Bridge: the first `n` of `samples` through it, in place. CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sideNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: JFloatArray<'local>,
    n: jint,
) {
    or_nothing(&mut env_unowned, |env| {
        with_samples(env, &samples, Some(n), |env, block| match SIDES.with(id, |s| s.process(block)) {
            Some(()) => samples.set_region(env, 0, block),
            None => Ok(()),
        })
    })
}

/// JNI Bridge: lets go of it.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sideEndNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
) {
    SIDES.end(id);
}

/// JNI Bridge: starts hearing a song; answers the id for the next two. Memory only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_hearingStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    sample_rate: jint,
    channels: jint,
) -> jint {
    or_nothing(&mut env_unowned, |_| {
        Ok(HEARINGS.hold(insight::Hearing::new(sample_rate.max(1) as u32, channels.clamp(1, 16) as usize)))
    })
}

/// JNI Bridge: the next `n` samples of the song, interleaved PCM (-1..1). CPU only.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_hearingPushNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: JFloatArray<'local>,
    n: jint,
) {
    or_nothing(&mut env_unowned, |env| {
        with_samples(env, &samples, Some(n), |_, block| {
            HEARINGS.with(id, |hearing| hearing.push(block));
            Ok(())
        })
    })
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
        let hearing = HEARINGS.end(id).filter(|_| !track_id.is_empty());
        serialize_result::<_, String>(Ok(hearing.and_then(|h| {
            if let Some(heard) = h.listener.finish(crate::get_runtime().block_on(insight::told_meter::<AndroidEnv>(&track_id))) {
                // Not kept, it is heard again another time.
                let _ = crate::get_runtime().block_on(insight::keep::<AndroidEnv>(&track_id, &heard));
            }
            h.meter.measured()
        })))
    })
}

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
    or_nothing(&mut env_unowned, |env| {
        let (dir, track_id) = (dir.mutf8_chars(env)?.to_string(), track_id.mutf8_chars(env)?.to_string());
        let work = voice::Work::start(std::path::Path::new(&dir), &track_id, sample_rate.max(1) as u32, channels.clamp(1, 16) as usize, parts);
        Ok(work.ok().flatten().map_or(0, |work| SEPARATIONS.hold(work)))
    })
}

/// JNI Bridge: the next `n` samples of the song, interleaved PCM (-1..1); false when there is no use in going
/// on. Every ten seconds of them it takes seconds of CPU.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_voicePushNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    id: jint,
    samples: JFloatArray<'local>,
    n: jint,
) -> jboolean {
    or_nothing(&mut env_unowned, |env| {
        with_samples(env, &samples, Some(n), |_, block| Ok(SEPARATIONS.with(id, |work| work.push(block)) == Some(Ok(true))))
    })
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
    or_nothing(&mut env_unowned, |env| {
        let why = if why.is_null() { None } else { Some(why.mutf8_chars(env)?.to_string()) };
        match (SEPARATIONS.end(id), why) {
            (Some(work), Some(why)) if why.is_empty() => drop(work.finish::<AndroidEnv>()),
            (Some(work), Some(why)) => work.give_up(&why),
            _ => {}
        }
        Ok(())
    })
}

/// JNI Bridge: starts going through a recording, `ask` being a `session::Ask`; false while another goes through.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sessionStartNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    ask: JString<'local>,
    sample_rate: jint,
    channels: jint,
) -> jboolean {
    or_nothing(&mut env_unowned, |env| {
        let Ok(ask) = serde_json::from_str(&ask.mutf8_chars(env)?.to_string()) else { return Ok(false) };
        let work = crate::session::Work::start::<AndroidEnv>(ask, sample_rate.max(1) as u32, channels.clamp(1, 16) as usize);
        let started = work.is_some();
        if started {
            *locked(&SESSION) = work;
        }
        Ok(started)
    })
}

/// JNI Bridge: the next `n` samples of the recording, interleaved PCM (-1..1); false when there is no use in going on.
/// Writes files when it is being cut.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sessionPushNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    n: jint,
) -> jboolean {
    or_nothing(&mut env_unowned, |env| {
        with_samples(env, &samples, Some(n), |_, block| {
            let mut session = locked(&SESSION);
            Ok(match session.as_mut().map(|w| w.push(block)) {
                Some(Ok(more)) => more,
                Some(Err(why)) => {
                    if let Some(work) = session.take() {
                        work.give_up(&why);
                    }
                    false
                }
                None => false,
            })
        })
    })
}

/// JNI Bridge: the end of the recording. `why` as in `voiceEndNative`.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_sessionEndNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    why: JString<'local>,
) {
    or_nothing(&mut env_unowned, |env| {
        let why = if why.is_null() { None } else { Some(why.mutf8_chars(env)?.to_string()) };
        let work = locked(&SESSION).take();
        match (work, why) {
            (Some(work), Some(why)) if why.is_empty() => drop(work.finish::<AndroidEnv>()),
            (Some(work), Some(why)) => work.give_up(&why),
            _ => {}
        }
        Ok(())
    })
}

/// JNI Bridge: compile filter lists (uBO/EasyList syntax) into the blocking engine.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_adblockLoadRulesNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    rules: JString<'local>,
) -> jboolean {
    or_nothing(&mut env_unowned, |env| Ok(adblock_engine::load_rules(&rules.mutf8_chars(env)?.to_string())))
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
    or_nothing(&mut env_unowned, |env| {
        let (url, source) = (url.mutf8_chars(env)?.to_string(), source_url.mutf8_chars(env)?.to_string());
        Ok(adblock_engine::matches(&url, &source, &resource_type.mutf8_chars(env)?.to_string()))
    })
}

/// JNI Bridge: is a compiled engine available?
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_adblockIsReadyNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
) -> jboolean {
    or_nothing(&mut env_unowned, |_| Ok(adblock_engine::is_ready()))
}

/// JNI Bridge: release the compiled engine (web player closed).
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_adblockClearNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
) {
    or_nothing(&mut env_unowned, |_| {
        adblock_engine::clear();
        Ok(())
    })
}

/// `values` as a Java array, or null when it could not be made.
fn floats<'local>(env: &mut EnvUnowned<'local>, f: impl FnOnce(&mut jni::Env<'local>) -> jni::errors::Result<Vec<f32>>) -> jfloatArray {
    let made = env.with_env(|env| -> jni::errors::Result<jfloatArray> {
        let values = f(env)?;
        let out = env.new_float_array(values.len())?;
        out.set_region(env, 0, &values)?;
        Ok(out.into_raw())
    });
    match made.into_outcome() {
        Outcome::Ok(array) => array,
        _ => std::ptr::null_mut(),
    }
}

/// JNI Bridge: analyse one frame of mono PCM. Answers `bands` dB values, then RMS and peak; an empty
/// array when the input is unusable (not a power of two, too short) or anything fails. `kernel` is a
/// [`dsp::Kernel`] id, or empty for the best this CPU has.
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_dspAnalyzeNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    sample_rate: jint,
    bands: jint,
    kernel: JString<'local>,
) -> jfloatArray {
    floats(&mut env_unowned, |env| {
        let wanted = kernel.mutf8_chars(env)?.to_string();
        with_samples(env, &samples, None, |_, block| Ok(dispatch::analyse_frame(block, i64::from(sample_rate), i64::from(bands), &wanted)))
    })
}

/// JNI Bridge: push one frame into the key and mel analysis. Answers `[columns, key, r, chroma×12,
/// columns×52 mel dB]`: `columns` is 0, or 16 when this frame completed a batch (one matrix product);
/// `key` is 0–11 major on C…B, 12–23 minor, -1 when there is none yet; `r` its correlation. Empty
/// on unusable input. `reset` starts over (the lab opened, or the song changed).
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_bridge_JniCore_dspTonalNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    samples: JFloatArray<'local>,
    sample_rate: jint,
    reset: jboolean,
) -> jfloatArray {
    floats(&mut env_unowned, |env| {
        with_samples(env, &samples, None, |_, block| Ok(dispatch::tonal_frame(block, i64::from(sample_rate), reset)))
    })
}

#[cfg(feature = "media-controls")]
static MEDIA_CONTROLS: Mutex<Option<Arc<media_controls::Controls>>> = Mutex::new(None);

#[cfg(feature = "media-controls")]
fn media_controls() -> Option<Arc<media_controls::Controls>> {
    locked(&MEDIA_CONTROLS).clone()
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
        let mut slot = locked(&MEDIA_CONTROLS);
        let started = if slot.is_some() {
            Ok(())
        } else {
            let handle = if hwnd != 0 { Some(hwnd as usize) } else { None };
            media_controls::Controls::start(&name, handle)
                .map(|controls| *slot = Some(Arc::new(controls)))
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

#[cfg(feature = "hotkeys")]
static HOTKEYS: Mutex<Option<Arc<crate::hotkeys::HotKeys>>> = Mutex::new(None);

/// JNI Bridge: takes `keys_json`, `{action: keys}`, instead of the ones held; `{}` lets go. Answers `hotkeys::Started`.
/// Under Wayland it waits for the user to answer the desktop: off the main thread.
#[cfg(feature = "hotkeys")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_GlobalShortcuts_holdNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    keys_json: JString<'local>,
) -> jstring {
    jni_bridge!(env_unowned, |env| {
        let raw = keys_json.mutf8_chars(env)?.to_string();
        let keys: std::collections::BTreeMap<String, String> = serde_json::from_str(&raw).unwrap_or_default();
        let held = locked(&HOTKEYS).take();
        if let Some(held) = held {
            held.release();
        }
        if keys.is_empty() {
            serialize_result::<_, String>(Ok(crate::hotkeys::Started::default()))
        } else {
            serialize_result(crate::hotkeys::HotKeys::start(&keys).map(|(held, started)| {
                *locked(&HOTKEYS) = Some(Arc::new(held));
                started
            }))
        }
    })
}

/// JNI Bridge: the next action whose keys were pressed, or empty after `timeout_ms` or with none held.
#[cfg(feature = "hotkeys")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_GlobalShortcuts_pollNative<'local>(
    mut env_unowned: EnvUnowned<'local>,
    _class: JClass<'local>,
    timeout_ms: jint,
) -> jstring {
    jni_bridge!(env_unowned, |_env| {
        let wait = std::time::Duration::from_millis(timeout_ms.max(0) as u64);
        let held = locked(&HOTKEYS).clone();
        match held {
            Some(held) => held.poll(wait).unwrap_or_default(),
            None => {
                std::thread::sleep(wait);
                String::new()
            }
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
        let taken = locked(&MEDIA_CONTROLS).take();
        drop(taken);
        serialize_result::<_, String>(Ok(spotify::models::OperationResult {
            success: true,
            error: None,
        }))
    })
}

/// JNI Bridge: paints the desktop window's frame in the colour given (a dark title bar on
/// Windows; nothing elsewhere). `hwnd` is the window's native handle. Answers whether it took.
#[cfg(feature = "window-style")]
#[no_mangle]
pub extern "system" fn Java_com_varuna_rustify_engine_WindowStyle_frameNative<'local>(
    _env: EnvUnowned<'local>,
    _class: JClass<'local>,
    hwnd: jni::sys::jlong,
    rgb: jni::sys::jint,
) -> jni::sys::jboolean {
    window_style::frame(hwnd as isize, rgb as u32)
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
    use super::Held;

    /// Two songs are heard at once, and one that ended is not there for who still holds its id.
    #[test]
    fn what_is_held_does_not_hold_the_others() {
        static HELD: Held<Vec<f32>> = Held::new();
        let (one, two) = (HELD.hold(vec![1.0]), HELD.hold(vec![2.0]));
        assert!(one != 0 && two != 0 && one != two);
        let other = HELD.with(one, |_| std::thread::spawn(move || HELD.with(two, |v| v[0])).join().unwrap());
        assert_eq!(other, Some(Some(2.0)));
        assert_eq!(HELD.end(one), Some(vec![1.0]));
        assert!(HELD.with(one, |_| ()).is_none() && HELD.end(one).is_none());
        assert_eq!(HELD.end(two), Some(vec![2.0]));
    }

    /// A name that is on one side only is an `UnsatisfiedLinkError` the first time it is called, and no
    /// Android test loads the library.
    #[test]
    fn every_function_kotlin_declares_is_here_and_the_other_way_round() {
        let rust = include_str!("jni_bridge.rs");
        let kotlin = [
            ("engine_GlobalShortcuts", include_str!("../../shared/src/desktopMain/kotlin/com/varuna/rustify/engine/GlobalShortcuts.kt")),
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
