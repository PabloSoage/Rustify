// core_engine/src/abx.rs
//
//! Whether anybody hears the difference: a stretch of a song as it is, and the same one with something taken from it. The
//! two are as long and as loud, for what is judged to be only that.

use std::io;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

/// What is done to the second one.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Taken {
    /// Nothing over 16 kHz, as in many a compressed file.
    Over16k,
    /// Nothing over 11 kHz.
    Over11k,
    /// Eight bits a sample.
    EightBits,
    /// Half a decibel less: what usually passes for better sound.
    Quieter,
    Mono,
}

pub const LENGTH_MS: usize = 8_000;

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Pair {
    pub whole: PathBuf,
    pub less: PathBuf,
}

/// A windowed sinc: flat to just under `hz` and nothing from there on.
fn low_pass(x: &[f32], hz: f32, rate: u32) -> Vec<f32> {
    const HALF: isize = 128;
    let cut = hz / rate as f32;
    let taps: Vec<f32> = (-HALF..=HALF)
        .map(|n| {
            let t = n as f32;
            let sinc = if n == 0 { 2.0 * cut } else { (std::f32::consts::TAU * cut * t).sin() / (std::f32::consts::PI * t) };
            let at = (t / HALF as f32 + 1.0) * std::f32::consts::PI;
            sinc * (0.42 - 0.5 * at.cos() + 0.08 * (2.0 * at).cos())
        })
        .collect();
    (0..x.len() as isize)
        .map(|i| taps.iter().zip(-HALF..).filter_map(|(tap, n)| x.get(usize::try_from(i - n).ok()?).map(|x| x * tap)).sum())
        .collect()
}

fn without(stereo: &[f32], what: Taken, rate: u32) -> Vec<f32> {
    let by_ear = |change: &(dyn Fn(&[f32]) -> Vec<f32> + Sync)| {
        let ears: Vec<Vec<f32>> = (0..2).map(|c| stereo.iter().skip(c).step_by(2).copied().collect()).collect();
        let done = crate::cores::each(&ears, 2, |ear| change(ear));
        done[0].iter().zip(&done[1]).flat_map(|(l, r)| [*l, *r]).collect()
    };
    match what {
        Taken::Over16k => by_ear(&|x| low_pass(x, 16_000.0, rate)),
        Taken::Over11k => by_ear(&|x| low_pass(x, 11_000.0, rate)),
        Taken::EightBits => stereo.iter().map(|x| (x * 127.0).round() / 127.0).collect(),
        Taken::Quieter => stereo.iter().map(|x| x * 0.944).collect(),
        Taken::Mono => stereo.as_chunks::<2>().0.iter().flat_map(|f| [(f[0] + f[1]) / 2.0; 2]).collect(),
    }
}

/// Both files in `dir`, from what sounds: interleaved, of `channels`.
pub fn write(dir: &Path, samples: &[f32], rate: u32, channels: usize, what: Taken) -> io::Result<Pair> {
    let mut whole: Vec<f32> = samples.chunks_exact(channels.max(1)).flat_map(|f| [f[0], f[1.min(f.len() - 1)]]).collect();
    if whole.is_empty() {
        return Err(io::Error::other("no sound"));
    }
    // Room for what a filter overshoots, and no click at either end.
    let soft = (rate as usize / 50).min(whole.len() / 4);
    let frames = whole.len() / 2;
    for (n, frame) in whole.as_chunks_mut::<2>().0.iter_mut().enumerate() {
        let edge = (n.min(frames - 1 - n) as f32 / soft.max(1) as f32).min(1.0);
        *frame = frame.map(|x| x * edge * 0.89);
    }
    std::fs::create_dir_all(dir)?;
    let pair = Pair { whole: dir.join("abx-whole.wav"), less: dir.join("abx-less.wav") };
    crate::noise::write(&pair.whole, &whole, rate)?;
    crate::noise::write(&pair.less, &without(&whole, what, rate), rate)?;
    Ok(pair)
}

/// The same from the song at `uri`, or from a WAV of sixteen bits that a platform with its own decoder left.
pub fn make<E: crate::env::Env + 'static>(dir: &Path, uri: &str, at_ms: u64, what: Taken) -> Result<Pair, String> {
    let said = |e: io::Error| e.to_string();
    if let Some((samples, rate, channels)) = std::fs::read(uri).ok().and_then(|b| wav(&b)) {
        return write(dir, &samples, rate, channels, what).map_err(said);
    }
    #[cfg(feature = "engine")]
    {
        use crate::engine::{decode::Decoder, source};
        let (source, hint) = source::open::<E>(uri).map_err(|e| e.to_string())?;
        let mut decoder = Decoder::open(source, hint.as_deref()).map_err(|e| e.to_string())?;
        decoder.seek(at_ms).map_err(|e| e.to_string())?;
        let (mut samples, mut rate, mut channels) = (Vec::new(), 0, 1);
        while let Some(block) = decoder.next_block().map_err(|e| e.to_string())? {
            (rate, channels) = (block.sample_rate, block.channels);
            samples.extend_from_slice(&block.samples);
            if samples.len() >= rate as usize * channels * LENGTH_MS / 1_000 {
                break;
            }
        }
        write(dir, &samples, rate, channels, what).map_err(said)
    }
    #[cfg(not(feature = "engine"))]
    {
        let _ = (at_ms, std::marker::PhantomData::<E>);
        Err("not a WAV of sixteen bits".into())
    }
}

/// Only what [`crate::noise::write`] and the apps write: sixteen bits, and the header as short as it can be.
fn wav(bytes: &[u8]) -> Option<(Vec<f32>, u32, usize)> {
    let word = |at: usize| bytes.get(at..at + 2).map(|b| u16::from_le_bytes([b[0], b[1]]));
    if bytes.get(..4)? != b"RIFF" || bytes.get(36..40)? != b"data" || word(34)? != 16 {
        return None;
    }
    let rate = u32::from(word(24)?) | u32::from(word(26)?) << 16;
    let samples = bytes[44..].as_chunks::<2>().0.iter().map(|b| f32::from(i16::from_le_bytes(*b)) / 32_768.0).collect();
    Some((samples, rate, usize::from(word(22)?)))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tone(hz: f32) -> Vec<f32> {
        (0..44_100).flat_map(|n| [(n as f32 * hz / 44_100.0 * std::f32::consts::TAU).sin() * 0.5; 2]).collect()
    }

    fn loud(x: &[f32]) -> f32 {
        (x.iter().map(|x| x * x).sum::<f32>() / x.len() as f32).sqrt()
    }

    #[test]
    fn what_is_over_goes_and_the_rest_stays() {
        assert!(loud(&without(&tone(18_000.0), Taken::Over16k, 44_100)) < 0.002);
        assert!((loud(&without(&tone(10_000.0), Taken::Over16k, 44_100)) - loud(&tone(10_000.0))).abs() < 0.005);
        assert!(loud(&without(&tone(12_500.0), Taken::Over11k, 44_100)) < 0.002);
    }

    #[test]
    fn a_wav_left_by_the_app_makes_the_two() {
        let dir = std::env::temp_dir().join(format!("rustify-abx-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let from = dir.join("from.wav");
        crate::noise::write(&from, &tone(1_000.0), 44_100).unwrap();
        let pair = make::<crate::env::mock::MockEnv>(&dir, from.to_str().unwrap(), 0, Taken::Quieter).unwrap();
        let read = |p: &Path| wav(&std::fs::read(p).unwrap()).unwrap();
        let (whole, less) = (read(&pair.whole), read(&pair.less));
        assert_eq!((whole.1, whole.2, whole.0.len()), (44_100, 2, less.0.len()));
        assert!((loud(&less.0) / loud(&whole.0) - 0.944).abs() < 0.001);
        std::fs::remove_dir_all(dir).unwrap();
    }
}
