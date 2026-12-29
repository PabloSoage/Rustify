//! Stereo tools

use super::*;

/// Gains of (left, right) for a balance in -100…100, as Android's `StereoTools.balanceGains`.
pub fn balance_gains(balance: i32) -> (f32, f32) {
    let b = balance.clamp(-100, 100) as f32 / 100.0;
    let left = if b > 0.0 { 1.0 - b } else { 1.0 };
    let right = if b < 0.0 { 1.0 + b } else { 1.0 };
    (left, right)
}

/// One-pole low-pass coefficient for `cutoff_hz` at `rate`.
pub(super) fn one_pole(cutoff_hz: f64, rate: u32) -> f32 {
    (-2.0 * PI * cutoff_hz / f64::from(rate.max(1))).exp() as f32
}

/// `StereoTools.process` over interleaved stereo, with each switch ramped rather than flipped: a
/// toggle fades its effect in or out over [`SMOOTH_MS`] instead of clicking.
pub struct Stereo {
    smooth: usize,
    a_cross: f32,
    a_bass: f32,
    cross_l: f32,
    cross_r: f32,
    bass: f32,
    voice: Ramp,
    mono: Ramp,
    crossfeed: Ramp,
    width: Ramp,
    left: Ramp,
    right: Ramp,
    rate: u32,
    ears: [[f32; 6]; 2],
    filters: [[(Coeffs, BiquadState); 6]; 2],
}

/// The filters of one ear, those of a flat one included: they keep what they remember when the gains change.
fn ear(gains: [f32; 6], rate: u32, was: Option<&[(Coeffs, BiquadState); 6]>) -> [(Coeffs, BiquadState); 6] {
    std::array::from_fn(|i| {
        let coeffs = Coeffs::rbj(FilterKind::Peak, EAR_HZ[i], f64::from(gains[i]), 1.1, f64::from(rate));
        (coeffs, was.map_or_else(BiquadState::default, |w| w[i].1))
    })
}

/// -4.5 dB, the crossfeed's level.
pub(super) const CROSSFEED_GAIN: f32 = 0.595_662;

impl Stereo {
    pub fn new(rate: u32) -> Self {
        Stereo {
            smooth: smooth_frames(rate),
            a_cross: one_pole(700.0, rate),
            a_bass: one_pole(200.0, rate),
            cross_l: 0.0,
            cross_r: 0.0,
            bass: 0.0,
            voice: Ramp::at(0.0),
            mono: Ramp::at(0.0),
            crossfeed: Ramp::at(0.0),
            width: Ramp::at(1.0),
            left: Ramp::at(1.0),
            right: Ramp::at(1.0),
            rate,
            ears: [[0.0; 6]; 2],
            filters: [ear([0.0; 6], rate, None); 2],
        }
    }

    pub fn set(&mut self, cfg: &StereoConfig) {
        let on = |b: bool| if b { 1.0 } else { 0.0 };
        let (left, right) = balance_gains(cfg.balance);
        let n = self.smooth;
        self.voice.set(on(cfg.voice_reduction), n);
        self.mono.set(on(cfg.mono), n);
        self.crossfeed.set(on(cfg.crossfeed), n);
        self.width.set(cfg.width, n);
        self.left.set(left, n);
        self.right.set(right, n);
        if self.ears != cfg.ears {
            self.ears = cfg.ears;
            self.filters = std::array::from_fn(|c| ear(cfg.ears[c], self.rate, Some(&self.filters[c])));
        }
    }

    fn is_bypassed(&self) -> bool {
        let at = |r: &Ramp, v: f32| r.is_settled() && r.value() == v;
        at(&self.voice, 0.0)
            && at(&self.mono, 0.0)
            && at(&self.crossfeed, 0.0)
            && at(&self.width, 1.0)
            && at(&self.left, 1.0)
            && at(&self.right, 1.0)
            && self.ears == [[0.0; 6]; 2]
    }

    /// Processes interleaved stereo in place.
    pub fn process(&mut self, buf: &mut [f32]) {
        if self.is_bypassed() {
            return;
        }
        for frame in buf.as_chunks_mut::<2>().0 {
            let (mut l, mut r) = (frame[0], frame[1]);
            let voice = self.voice.tick();
            if voice > 0.0 {
                let mid = (l + r) * 0.5;
                self.bass = self.a_bass * self.bass + (1.0 - self.a_bass) * mid;
                let side = (l - r) * 0.5;
                l += (side + self.bass - l) * voice;
                r += (-side + self.bass - r) * voice;
            }
            let mono = self.mono.tick();
            if mono > 0.0 {
                let m = (l + r) * 0.5;
                l += (m - l) * mono;
                r += (m - r) * mono;
            }
            let width = self.width.tick();
            if width != 1.0 {
                let mid = (l + r) * 0.5;
                let side = (l - r) * 0.5 * width;
                l = mid + side;
                r = mid - side;
            }
            let crossfeed = self.crossfeed.tick();
            if crossfeed > 0.0 {
                self.cross_l = self.a_cross * self.cross_l + (1.0 - self.a_cross) * l;
                self.cross_r = self.a_cross * self.cross_r + (1.0 - self.a_cross) * r;
                // Normalised so a centred (mono) signal keeps its level at low frequencies.
                let nl = (l + CROSSFEED_GAIN * self.cross_r) / (1.0 + CROSSFEED_GAIN);
                let nr = (r + CROSSFEED_GAIN * self.cross_l) / (1.0 + CROSSFEED_GAIN);
                l += (nl - l) * crossfeed;
                r += (nr - r) * crossfeed;
            }
            frame[0] = l * self.left.tick();
            frame[1] = r * self.right.tick();
            if self.ears != [[0.0; 6]; 2] {
                for (x, filters) in frame.iter_mut().zip(&mut self.filters) {
                    *x = filters.iter_mut().fold(f64::from(*x), |x, (c, state)| state.run(c, x)) as f32;
                }
            }
        }
    }

    pub fn reset(&mut self) {
        self.cross_l = 0.0;
        self.cross_r = 0.0;
        self.bass = 0.0;
        self.filters.as_flattened_mut().iter_mut().for_each(|f| f.1 = BiquadState::default());
        for ramp in [
            &mut self.voice,
            &mut self.mono,
            &mut self.crossfeed,
            &mut self.width,
            &mut self.left,
            &mut self.right,
        ] {
            ramp.settle();
        }
    }
}
