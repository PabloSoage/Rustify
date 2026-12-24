// core_engine/src/engine/measured.rs
//
// The loudness of local files without ReplayGain tags, measured once and kept
// ([`crate::audio::loudness`]). A whole song has to be decoded for it, about a second of one core on a
// desktop, so it runs on the thread that opens files: before the next song, which is opened long before
// it is due, and after the one asked for now, which cannot wait and is levelled from the next time on.

use super::decode::Decoder;
use super::{source, EngineError};
use crate::audio::loudness::{Measured, Meter};
use crate::env::{Env, LogLevel};
use std::collections::HashMap;
use std::sync::{Mutex, MutexGuard, OnceLock, PoisonError};

/// One line per file, `[key, measured]`; appended, never rewritten.
const STORE: &str = "loudness.measured.jsonl";

/// `None` inside: measured, and there was nothing to say (silence, or too short).
type Known = HashMap<String, Option<Measured>>;

fn known<E: Env>() -> MutexGuard<'static, Known> {
    static KNOWN: OnceLock<Mutex<Known>> = OnceLock::new();
    KNOWN
        .get_or_init(|| {
            let text = crate::get_runtime().block_on(E::get_storage(STORE)).ok().flatten().unwrap_or_default();
            Mutex::new(text.lines().filter_map(|l| serde_json::from_str(l).ok()).collect())
        })
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
}

/// The file as it is now: edited or replaced, it is measured again.
fn key_of(path: &str) -> Option<String> {
    let meta = std::fs::metadata(path).ok()?;
    let modified = meta.modified().ok()?.duration_since(std::time::UNIX_EPOCH).ok()?.as_secs();
    Some(format!("{path}|{}|{modified}", meta.len()))
}

pub fn cached<E: Env>(path: &str) -> Option<Measured> {
    known::<E>().get(&key_of(path)?).copied().flatten()
}

/// [`cached`], or measured now and kept. Decodes the whole file.
pub fn measure<E: Env + 'static>(path: &str) -> Option<Measured> {
    let key = key_of(path)?;
    if let Some(done) = known::<E>().get(&key) {
        return *done;
    }
    let started = E::now_ms();
    let measured = match decode::<E>(path) {
        Ok(m) => m,
        Err(e) => {
            // Not kept: a file on a disk that went away is readable again later.
            E::log(LogLevel::Warn, "Loudness", &format!("could not measure: {e}"));
            return None;
        }
    };
    E::log(LogLevel::Info, "Loudness", &format!("{measured:?} in {} ms", E::now_ms() - started));
    known::<E>().insert(key.clone(), measured);
    if let Ok(line) = serde_json::to_string(&(key, measured)) {
        let _ = crate::get_runtime().block_on(E::append_storage(STORE, &format!("{line}\n")));
    }
    measured
}

fn decode<E: Env + 'static>(path: &str) -> Result<Option<Measured>, EngineError> {
    let (source, hint) = source::open::<E>(path)?;
    let mut decoder = Decoder::open(source, hint.as_deref())?;
    let mut meter: Option<Meter> = None;
    while let Some(block) = decoder.next_block()? {
        meter.get_or_insert_with(|| Meter::new(decoder.sample_rate(), block.channels)).push(&block.samples);
    }
    Ok(meter.and_then(|m| m.measured()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::MockEnv;

    #[test]
    fn a_file_is_measured_once_and_again_when_it_changes() {
        let _guard = crate::env::mock::lock_and_reset();
        let path = std::env::temp_dir().join("rustify_measured.wav");
        let file = path.to_str().unwrap();
        std::fs::write(&path, crate::engine::bpm::tests::synthetic_wav(120.0, 6.0, 44_100)).unwrap();
        assert_eq!(cached::<MockEnv>(file), None);
        let first = measure::<MockEnv>(file).expect("it has sound in it");
        assert!(first.track_peak > 0.5, "{first:?}");
        assert_eq!(cached::<MockEnv>(file), Some(first));

        std::fs::write(&path, crate::engine::bpm::tests::synthetic_wav(120.0, 7.0, 44_100)).unwrap();
        assert_eq!(cached::<MockEnv>(file), None);
        assert!(measure::<MockEnv>(file).is_some());
        let _ = std::fs::remove_file(&path);
        assert_eq!(measure::<MockEnv>(file), None);
    }
}
