//! What the engine's effects and the sound effects ([`crate::scene`]) are both made of. The phone plays through the second without
//! having the first.

use serde::{Deserialize, Serialize};
use std::f64::consts::PI;

/// The three RBJ cookbook shapes AutoEq uses too. `lowshelf`/`highshelf` (how `autoeq::Kind`
/// spells them) are read as well.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum FilterKind {
    #[default]
    Peak,
    #[serde(alias = "lowshelf")]
    LowShelf,
    #[serde(alias = "highshelf")]
    HighShelf,
}

/// A biquad's coefficients, normalised by `a0`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Coeffs {
    pub(crate) b0: f64,
    pub(crate) b1: f64,
    pub(crate) b2: f64,
    pub(crate) a1: f64,
    pub(crate) a2: f64,
}

impl Coeffs {
    /// The filter for one band, or `None` when it would do nothing (0 dB is the identity for all
    /// three shapes, so it is left out of the cascade rather than computed).
    pub fn design(kind: FilterKind, freq_hz: f64, gain_db: f64, q: f64, rate: f64) -> Option<Coeffs> {
        if gain_db.abs() < 0.01 || !freq_hz.is_finite() || !gain_db.is_finite() || rate <= 0.0 {
            return None;
        }
        Some(Coeffs::rbj(kind, freq_hz, gain_db, q, rate))
    }

    /// The RBJ Audio-EQ-Cookbook formulas, as `autoeq.rs` evaluates them, at `rate`. The frequency
    /// is kept below Nyquist, where a band meant for 48 kHz lands on a 44.1 kHz device.
    pub fn rbj(kind: FilterKind, freq_hz: f64, gain_db: f64, q: f64, rate: f64) -> Coeffs {
        let fc = freq_hz.clamp(10.0, rate * 0.45);
        let q = q.clamp(0.05, 50.0);
        let a = 10f64.powf(gain_db / 40.0);
        let w0 = 2.0 * PI * fc / rate;
        let (sin, cos) = w0.sin_cos();
        let alpha = sin / (2.0 * q);
        let sa = 2.0 * a.sqrt() * alpha;
        let [b0, b1, b2, a0, a1, a2] = match kind {
            FilterKind::Peak => [
                1.0 + alpha * a,
                -2.0 * cos,
                1.0 - alpha * a,
                1.0 + alpha / a,
                -2.0 * cos,
                1.0 - alpha / a,
            ],
            FilterKind::LowShelf => [
                a * ((a + 1.0) - (a - 1.0) * cos + sa),
                2.0 * a * ((a - 1.0) - (a + 1.0) * cos),
                a * ((a + 1.0) - (a - 1.0) * cos - sa),
                (a + 1.0) + (a - 1.0) * cos + sa,
                -2.0 * ((a - 1.0) + (a + 1.0) * cos),
                (a + 1.0) + (a - 1.0) * cos - sa,
            ],
            FilterKind::HighShelf => [
                a * ((a + 1.0) + (a - 1.0) * cos + sa),
                -2.0 * a * ((a - 1.0) + (a + 1.0) * cos),
                a * ((a + 1.0) + (a - 1.0) * cos - sa),
                (a + 1.0) - (a - 1.0) * cos + sa,
                2.0 * ((a - 1.0) - (a + 1.0) * cos),
                (a + 1.0) - (a - 1.0) * cos - sa,
            ],
        };
        Coeffs {
            b0: b0 / a0,
            b1: b1 / a0,
            b2: b2 / a0,
            a1: a1 / a0,
            a2: a2 / a0,
        }
    }

    /// The magnitude response at `hz`, in dB: |b(z)| / |a(z)| at z = e^{jw}.
    pub fn response_db(&self, hz: f64, rate: f64) -> f64 {
        let w = 2.0 * PI * hz / rate;
        let (s1, c1) = w.sin_cos();
        let (s2, c2) = (2.0 * w).sin_cos();
        let num_re = self.b0 + self.b1 * c1 + self.b2 * c2;
        let num_im = -(self.b1 * s1 + self.b2 * s2);
        let den_re = 1.0 + self.a1 * c1 + self.a2 * c2;
        let den_im = -(self.a1 * s1 + self.a2 * s2);
        10.0 * ((num_re * num_re + num_im * num_im) / (den_re * den_re + den_im * den_im)).log10()
    }
}

/// One biquad's memory for one channel (direct form I: past inputs and outputs). Being signals and
/// not coefficient-dependent, it can be handed to a redesigned filter without a jump.
#[derive(Debug, Clone, Copy, Default)]
pub struct BiquadState {
    x1: f64,
    x2: f64,
    y1: f64,
    y2: f64,
}

impl BiquadState {
    #[inline]
    pub fn run(&mut self, c: &Coeffs, x: f64) -> f64 {
        let y = c.b0 * x + c.b1 * self.x1 + c.b2 * self.x2 - c.a1 * self.y1 - c.a2 * self.y2;
        // A tail decaying into denormals is slow on x86 and inaudible everywhere.
        let y = if y.abs() < 1e-25 { 0.0 } else { y };
        self.x2 = self.x1;
        self.x1 = x;
        self.y2 = self.y1;
        self.y1 = y;
        y
    }
}

/// How long a change of gain, filter or stereo setting takes to arrive.
pub const SMOOTH_MS: u32 = 20;

/// A value that moves to its target over a number of frames instead of jumping.
#[derive(Debug, Clone, Copy)]
pub struct Ramp {
    value: f32,
    target: f32,
    step: f32,
}

impl Ramp {
    pub fn at(value: f32) -> Self {
        Ramp {
            value,
            target: value,
            step: 0.0,
        }
    }

    /// Heads for `target`, arriving in `frames`.
    pub fn set(&mut self, target: f32, frames: usize) {
        if target == self.target {
            return;
        }
        self.target = target;
        self.step = (target - self.value).abs() / frames.max(1) as f32;
    }

    /// One frame on; the value for that frame.
    #[inline]
    pub fn tick(&mut self) -> f32 {
        if self.value < self.target {
            self.value = (self.value + self.step).min(self.target);
        } else if self.value > self.target {
            self.value = (self.value - self.step).max(self.target);
        }
        self.value
    }

    pub fn value(&self) -> f32 {
        self.value
    }

    pub fn is_settled(&self) -> bool {
        self.value == self.target
    }

    /// Jumps to the target: after a flush there is nothing to be smooth with.
    pub fn settle(&mut self) {
        self.value = self.target;
    }
}

/// One-pole low-pass coefficient for `cutoff_hz` at `rate`.
pub fn one_pole(cutoff_hz: f64, rate: u32) -> f32 {
    (-2.0 * PI * cutoff_hz / f64::from(rate.max(1))).exp() as f32
}

/// [`SMOOTH_MS`] in frames at `rate`.
pub fn smooth_frames(rate: u32) -> usize {
    (rate as usize * SMOOTH_MS as usize / 1000).max(1)
}
