// core_engine/src/quality.rs
//
//! What an audiophile asks of a file: how loud it is mastered, how much room there is between the quiet and the loud, whether
//! it clips once it is sound again, and whether all the treble its format promises is there. Taken while the song is
//! listened to ([`crate::insight`]).
//!
//! The dynamic range is the DR14 of the TT meter, as its published method describes it; loudness and its range are EBU
//! R128's, and the peak between samples ITU-R BS.1770's, four times oversampled.

use serde::{Deserialize, Serialize};

use crate::audio::loudness::Meter;
use crate::dsp::{self, Kernel};

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Quality {
    pub lufs: Option<f32>,
    /// Loudness range, in LU.
    pub range: Option<f32>,
    /// DR: about 5 for a master pressed flat, 14 and over for one that breathes.
    pub dr: Option<u8>,
    /// The highest the wave gets between samples, in dBTP: over 0 it clips in the converter.
    pub peak_db: Option<f32>,
    /// Where the treble ends, and by how many dB it falls there: a cliff at 16 kHz is what an MP3 leaves behind.
    pub cutoff_hz: Option<u32>,
    pub cliff_db: Option<u8>,
    /// Bits a sample really uses, 16 or 24; none for what was never whole numbers.
    pub bits: Option<u8>,
    pub rate: u32,
}

const DR_BLOCK_S: usize = 3;
const POINTS: usize = 8_192;
/// A spectrum is taken this often.
const LOOKS_MS: usize = 370;

pub struct Judge {
    rate: u32,
    channels: usize,
    kernel: Kernel,
    meter: Meter,
    /// (sum of squares, peak) of the block that goes on and of those gone by, a list per channel.
    block: Vec<(f64, f32)>,
    in_block: usize,
    blocks: Vec<Vec<(f64, f32)>>,
    peak: f32,
    /// The last samples of each channel, for the ones between them.
    last: Vec<[f32; TAPS]>,
    spectrum: Vec<f64>,
    looks: u32,
    until_look: usize,
    whole_16: bool,
    whole_24: bool,
    /// What did not complete a frame.
    rest: Vec<f32>,
}

/// Samples on both sides that say what is between two of them.
const TAPS: usize = 12;

/// The three points between two samples, by a windowed sinc.
fn between() -> &'static [[f32; TAPS]; 3] {
    static TABLE: std::sync::OnceLock<[[f32; TAPS]; 3]> = std::sync::OnceLock::new();
    TABLE.get_or_init(|| {
        std::array::from_fn(|phase| {
            let at = (phase as f32 + 1.0) / 4.0;
            let row: [f32; TAPS] = std::array::from_fn(|t| {
                let x = t as f32 - (TAPS / 2 - 1) as f32 - at;
                let sinc = (std::f32::consts::PI * x).sin() / (std::f32::consts::PI * x);
                let window = 0.5 + 0.5 * (std::f32::consts::PI * x / (TAPS / 2) as f32).cos();
                sinc * window
            });
            let sum: f32 = row.iter().sum();
            row.map(|v| v / sum)
        })
    })
}

impl Judge {
    pub fn new(sample_rate: u32, channels: usize) -> Judge {
        let channels = channels.max(1);
        Judge {
            rate: sample_rate.max(8_000),
            channels,
            kernel: Kernel::best(),
            meter: Meter::new(sample_rate, channels),
            block: vec![(0.0, 0.0); channels],
            in_block: 0,
            blocks: vec![Vec::new(); channels],
            peak: 0.0,
            last: vec![[0.0; TAPS]; channels],
            spectrum: vec![0.0; POINTS / 2],
            looks: 0,
            until_look: 0,
            whole_16: true,
            whole_24: true,
            rest: Vec::new(),
        }
    }

    /// The next interleaved samples, -1..1.
    pub fn push(&mut self, samples: &[f32]) {
        self.meter.push(samples);
        let joined;
        let samples = if self.rest.is_empty() {
            samples
        } else {
            self.rest.extend_from_slice(samples);
            joined = std::mem::take(&mut self.rest);
            &joined
        };
        let frames = samples.len() / self.channels;
        self.rest = samples[frames * self.channels..].to_vec();
        let samples = &samples[..frames * self.channels];
        self.look(samples, frames);
        if self.whole_24 {
            let whole = |by: f32| samples.iter().all(|x| (x * by).fract() == 0.0);
            self.whole_16 = self.whole_16 && whole(32_768.0);
            self.whole_24 = self.whole_16 || whole(8_388_608.0);
        }
        let long = self.rate as usize * DR_BLOCK_S;
        let table = between();
        for frame in samples.chunks_exact(self.channels) {
            for (c, &x) in frame.iter().enumerate() {
                let x = if x.is_finite() { x } else { 0.0 };
                let block = &mut self.block[c];
                block.0 += f64::from(x * x);
                block.1 = block.1.max(x.abs());
                self.peak = self.peak.max(x.abs());
                let last = &mut self.last[c];
                last.copy_within(1.., 0);
                last[TAPS - 1] = x;
                // Between two samples far under the top there cannot be a new one.
                if last[TAPS / 2 - 1].abs().max(last[TAPS / 2].abs()) > self.peak * 0.6 {
                    for row in table {
                        let v: f32 = row.iter().zip(last.iter()).map(|(a, b)| a * b).sum();
                        self.peak = self.peak.max(v.abs());
                    }
                }
            }
            self.in_block += 1;
            if self.in_block == long {
                self.close_block();
            }
        }
    }

    fn close_block(&mut self) {
        for (block, all) in self.block.iter_mut().zip(&mut self.blocks) {
            all.push((block.0 / self.in_block as f64, block.1));
            *block = (0.0, 0.0);
        }
        self.in_block = 0;
    }

    fn look(&mut self, samples: &[f32], frames: usize) {
        let mut at = self.until_look;
        while at + POINTS <= frames {
            let mono: Vec<f32> = samples[at * self.channels..(at + POINTS) * self.channels]
                .chunks_exact(self.channels)
                .map(|f| f.iter().sum::<f32>() / self.channels as f32)
                .collect();
            for (sum, p) in self.spectrum.iter_mut().zip(dsp::power_spectrum(self.kernel, &mono)) {
                *sum += f64::from(p);
            }
            self.looks += 1;
            at += self.rate as usize * LOOKS_MS / 1000;
        }
        self.until_look = at.saturating_sub(frames);
    }

    pub fn finish(mut self) -> Quality {
        // A last block too short would say more than it knows.
        if self.in_block * 2 > self.rate as usize * DR_BLOCK_S {
            self.close_block();
        }
        let round = |x: f64| (x * 10.0).round() as f32 / 10.0;
        let (cutoff_hz, cliff_db) = self.cutoff().map_or((None, None), |(hz, db)| (Some(hz), Some(db)));
        Quality {
            lufs: self.meter.lufs().map(round),
            range: self.meter.range().map(round),
            dr: self.dr(),
            peak_db: (self.peak > 0.0).then(|| round(20.0 * f64::from(self.peak).log10())),
            cutoff_hz,
            cliff_db,
            bits: if self.peak == 0.0 {
                None
            } else if self.whole_16 {
                Some(16)
            } else {
                self.whole_24.then_some(24)
            },
            rate: self.rate,
        }
    }

    fn dr(&self) -> Option<u8> {
        let each: Vec<f64> = self
            .blocks
            .iter()
            .filter_map(|blocks| {
                let mut peaks: Vec<f32> = blocks.iter().map(|b| b.1).collect();
                peaks.sort_by(|a, b| b.total_cmp(a));
                // The second highest: one click is not the music.
                let peak = f64::from(*peaks.get(1)?);
                let mut power: Vec<f64> = blocks.iter().map(|b| b.0).collect();
                power.sort_by(|a, b| b.total_cmp(a));
                let loud = &power[..(power.len() / 5).max(1)];
                let rms = (2.0 * loud.iter().sum::<f64>() / loud.len() as f64).sqrt();
                (rms > 1e-6 && peak > 0.0).then(|| 20.0 * (peak / rms).log10())
            })
            .collect();
        (!each.is_empty()).then(|| (each.iter().sum::<f64>() / each.len() as f64).round().clamp(0.0, 60.0) as u8)
    }

    /// Where the spectrum falls for good, and by how much within half a kilohertz.
    fn cutoff(&self) -> Option<(u32, u8)> {
        if self.looks < 20 {
            return None;
        }
        let hz = |bin: usize| bin as f32 * self.rate as f32 / POINTS as f32;
        // A hundred hertz at a time, in decibels.
        let wide = ((100.0 / hz(1)) as usize).max(1);
        let level: Vec<f32> = self
            .spectrum
            .chunks(wide)
            .map(|c| 10.0 * (c.iter().sum::<f64>() / c.len() as f64 / f64::from(self.looks) + 1e-20).log10() as f32)
            .collect();
        let step = hz(wide);
        // What a treble that is there sounds like at the least: 45 dB under what is around 5 kHz.
        let around = &level[(4_000.0 / step) as usize..(6_000.0 / step) as usize];
        let floor = around.iter().sum::<f32>() / around.len() as f32 - 45.0;
        let near = (500.0 / step) as usize;
        // The steepest fall over 10 kHz after which there is nothing.
        let (at, cliff) = ((10_000.0 / step) as usize..level.len().saturating_sub(near))
            .filter(|&i| level[i + near..].iter().all(|l| *l < level[i.saturating_sub(near)] - 12.0))
            .map(|i| (i, level[i.saturating_sub(near)] - level[i + near]))
            .max_by(|a, b| a.1.total_cmp(&b.1))
            .unwrap_or((0, 0.0));
        if cliff >= 18.0 {
            return Some(((at as f32 * step) as u32, cliff.min(200.0) as u8));
        }
        let last = level.iter().rposition(|l| *l > floor)?;
        Some((((last + 1) as f32 * step) as u32, 0))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn noise(seed: &mut u32) -> f32 {
        *seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
        (*seed >> 8) as f32 / 8_388_608.0 - 1.0
    }

    fn judged(samples: &[f32], channels: usize) -> Quality {
        let mut judge = Judge::new(44_100, channels);
        for piece in samples.chunks(9_999) {
            judge.push(piece);
        }
        judge.finish()
    }

    #[test]
    fn a_steady_sine_has_no_dynamics_and_its_true_peak() {
        // A quarter of the rate, an eighth of a turn off: every sample is 3 dB under the top of the wave.
        let sine: Vec<f32> = (0..44_100 * 20)
            .flat_map(|i| {
                let v = 0.5 * (std::f32::consts::FRAC_PI_2 * i as f32 + std::f32::consts::FRAC_PI_4).sin();
                [v, v]
            })
            .collect();
        let q = judged(&sine, 2);
        assert!((q.peak_db.unwrap() + 6.0).abs() < 0.4, "{q:?}");
        let low: Vec<f32> = (0..44_100 * 20).map(|i| 0.5 * (i as f32 * 0.05).sin()).collect();
        let q = judged(&low, 1);
        assert_eq!((q.dr, q.range), (Some(0), Some(0.0)));
        assert_eq!(judged(&[0.0; 1_000], 1).dr, None);
    }

    #[test]
    fn treble_that_was_cut_is_seen() {
        let mut seed = 7;
        // Noise through a steep low-pass at 16 kHz, and as it was.
        let raw: Vec<f32> = (0..44_100 * 20).map(|_| noise(&mut seed) * 0.3).collect();
        let taps = 255usize;
        let fir: Vec<f32> = (0..taps)
            .map(|i| {
                let x = i as f32 - (taps / 2) as f32;
                let fc = 16_000.0 / 44_100.0;
                let sinc = if x == 0.0 { 2.0 * fc } else { (std::f32::consts::TAU * fc * x).sin() / (std::f32::consts::PI * x) };
                sinc * (0.42 + 0.5 * (std::f32::consts::TAU * x / taps as f32).cos() + 0.08 * (2.0 * std::f32::consts::TAU * x / taps as f32).cos())
            })
            .collect();
        let cut: Vec<f32> = raw.windows(taps).map(|w| w.iter().zip(&fir).map(|(a, b)| a * b).sum()).collect();
        let q = judged(&cut, 1);
        assert!((15_600..=16_400).contains(&q.cutoff_hz.unwrap()) && q.cliff_db.unwrap() > 30, "{q:?}");
        let q = judged(&raw, 1);
        assert!(q.cutoff_hz.unwrap() > 21_500 && q.cliff_db == Some(0), "{q:?}");
    }

    #[test]
    fn the_bits_a_file_really_uses() {
        let mut seed = 3;
        let whole = |by: f32, seed: &mut u32| -> Vec<f32> { (0..50_000).map(|_| (noise(seed) * 0.5 * by).round() / by).collect() };
        assert_eq!(judged(&whole(32_768.0, &mut seed), 2).bits, Some(16));
        assert_eq!(judged(&whole(8_388_608.0, &mut seed), 2).bits, Some(24));
        assert_eq!(judged(&(0..50_000).map(|_| noise(&mut seed) / 3.0).collect::<Vec<_>>(), 2).bits, None);
        assert_eq!(judged(&[0.0; 100], 2).bits, None);
    }
}
