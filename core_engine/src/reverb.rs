//! Reverb: a room around the music.
//!
//! A feedback delay network (Jot and Chaigne, 1991): eight delay lines that feed each other through a Householder matrix,
//! which loses nothing, so how long the sound lasts is only what each line is turned down by. A low-pass in every loop makes
//! the highs die first, as air and walls do. Android's `Reverb` is the same arithmetic: a setting sounds alike on both.

use crate::filters::{one_pole, smooth_frames, Ramp};

const LINES: usize = 8;
/// Milliseconds, without a common measure, so that the echoes do not fall on top of each other.
const DELAYS_MS: [f64; LINES] = [29.7, 37.1, 41.1, 43.7, 50.3, 56.9, 61.7, 68.3];
/// Until the sound is 60 dB down.
const LASTS_S: f64 = 2.4;
const DAMPING_HZ: f64 = 4_500.0;
/// What the room does not answer: bass that lasts two seconds is mud.
const FLOOR_HZ: f64 = 180.0;
/// The room at full, against the music.
const WET: f32 = 0.9;
/// How far the music steps back at full.
pub(crate) const DRY_LOSS: f32 = 0.35;

struct Line {
    buf: Vec<f32>,
    at: usize,
    gain: f32,
    low: f32,
}

/// Over interleaved stereo, in place.
pub struct Reverb {
    smooth: usize,
    amount: Ramp,
    lines: [Line; LINES],
    damping: f32,
    floor: f32,
    bass: [f32; 2],
}

impl Reverb {
    pub fn new(rate: u32) -> Self {
        Reverb {
            smooth: smooth_frames(rate),
            amount: Ramp::at(0.0),
            lines: DELAYS_MS.map(|ms| Line {
                buf: vec![0.0; ((ms / 1000.0 * f64::from(rate)) as usize).max(1)],
                at: 0,
                gain: 10f64.powf(-3.0 * ms / 1000.0 / LASTS_S) as f32,
                low: 0.0,
            }),
            damping: one_pole(DAMPING_HZ, rate),
            floor: one_pole(FLOOR_HZ, rate),
            bass: [0.0; 2],
        }
    }

    /// 0 is no room, 1 a cathedral.
    pub fn set(&mut self, amount: f32) {
        self.amount.set(amount.clamp(0.0, 1.0), self.smooth);
    }

    pub fn process(&mut self, buf: &mut [f32]) {
        if self.amount.is_settled() && self.amount.value() == 0.0 {
            return;
        }
        for frame in buf.as_chunks_mut::<2>().0 {
            let amount = self.amount.tick();
            let mut input = [0.0; 2];
            for side in 0..2 {
                self.bass[side] = self.floor * self.bass[side] + (1.0 - self.floor) * frame[side];
                input[side] = (frame[side] - self.bass[side]) * 0.5;
            }
            let mut out = [0f32; LINES];
            for (o, line) in out.iter_mut().zip(&mut self.lines) {
                line.low = self.damping * line.low + (1.0 - self.damping) * line.buf[line.at];
                *o = line.low * line.gain;
            }
            let shared = out.iter().sum::<f32>() * 2.0 / LINES as f32;
            let mut room = [0f32; 2];
            for (i, (o, line)) in out.iter().zip(&mut self.lines).enumerate() {
                // Even lines hear the left and odd ones the right; the matrix spreads them to both.
                line.buf[line.at] = input[i % 2] + o - shared;
                line.at = (line.at + 1) % line.buf.len();
                room[i % 2] += if i % 4 < 2 { *o } else { -*o };
            }
            for side in 0..2 {
                frame[side] = frame[side] * (1.0 - DRY_LOSS * amount) + room[side] * WET * amount;
            }
        }
        if self.amount.is_settled() && self.amount.value() == 0.0 {
            self.reset();
        }
    }

    pub fn reset(&mut self) {
        self.amount.settle();
        self.bass = [0.0; 2];
        for line in &mut self.lines {
            line.buf.fill(0.0);
            line.low = 0.0;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RATE: u32 = 48_000;

    fn room(amount: f32) -> Reverb {
        let mut r = Reverb::new(RATE);
        r.set(amount);
        r.amount.settle();
        r
    }

    fn level(x: &[f32]) -> f64 {
        (x.iter().map(|v| f64::from(*v).powi(2)).sum::<f64>() / x.len() as f64).sqrt()
    }

    /// Half a second of noise, then silence until `seconds`.
    fn burst(seconds: usize) -> Vec<f32> {
        let mut seed = 1u32;
        (0..RATE as usize * 2 * seconds)
            .map(|i| {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                if i < RATE as usize { (seed >> 16) as f32 / 65_536.0 - 0.5 } else { 0.0 }
            })
            .collect()
    }

    #[test]
    fn without_it_nothing_changes() {
        let mut x = burst(1);
        let before = x.clone();
        room(0.0).process(&mut x);
        assert_eq!(x, before);
    }

    #[test]
    fn it_lasts_and_it_dies() {
        let mut x = burst(6);
        room(1.0).process(&mut x);
        let at = |s: f64| level(&x[(s * f64::from(RATE) * 2.0) as usize..][..RATE as usize / 5]);
        assert!(at(0.6) > 0.01, "a room is heard after the sound: {}", at(0.6));
        assert!(at(1.0) < at(0.6) && at(2.0) < at(1.0) * 0.5);
        assert!(at(5.5) < 1e-4, "and it ends: {}", at(5.5));
        assert!(x.iter().all(|v| v.abs() < 1.5), "peak {}", x.iter().fold(0f32, |m, v| m.max(v.abs())));
    }

    #[test]
    fn one_side_is_heard_on_both() {
        let mut x: Vec<f32> = burst(2).chunks(2).flat_map(|f| [f[0], 0.0]).collect();
        room(0.5).process(&mut x);
        let right: Vec<f32> = x.iter().skip(1).step_by(2).copied().collect();
        assert!(level(&right[..RATE as usize]) > 0.005);
    }

    #[test]
    fn the_level_of_music_stays_about_the_same() {
        let mut seed = 7u32;
        let music: Vec<f32> = (0..RATE as usize * 8)
            .map(|_| {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                ((seed >> 16) as f32 / 65_536.0 - 0.5) * 0.5
            })
            .collect();
        for amount in [0.3, 0.6, 1.0] {
            let mut x = music.clone();
            room(amount).process(&mut x);
            let change = 20.0 * (level(&x[RATE as usize * 4..]) / level(&music)).log10();
            assert!(change.abs() < 3.0, "{amount}: {change} dB");
        }
    }

    #[test]
    fn a_seek_forgets_the_room() {
        let mut r = room(1.0);
        r.process(&mut burst(1));
        r.reset();
        let mut silence = vec![0.0; 9_600];
        r.process(&mut silence);
        assert!(silence.iter().all(|v| *v == 0.0));
    }
}
