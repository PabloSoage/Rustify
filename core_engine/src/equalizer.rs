//! The equaliser: a row of filters with one pre-amp, and the points somebody put in it by hand.
//!
//! The engine runs it with the rest of its effects; Android, whose own equaliser has the bands the phone was made with, through
//! `JniCore.Tuner`.

use crate::filters::{smooth_frames, BiquadState, Coeffs, FilterKind, Ramp};
use serde::{Deserialize, Serialize};

/// The Q of the desktop's standard five bands. Android's bands are the device's own; the reference
/// implementation's (AOSP's bundled equaliser) are this wide.
pub const DEFAULT_Q: f32 = 0.96;

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct EqBand {
    pub kind: FilterKind,
    /// The centre of a peak, the corner of a shelf.
    pub freq_hz: f32,
    pub gain_db: f32,
    pub q: f32,
}

impl Default for EqBand {
    fn default() -> Self {
        EqBand {
            kind: FilterKind::Peak,
            freq_hz: 1000.0,
            gain_db: 0.0,
            q: DEFAULT_Q,
        }
    }
}

impl EqBand {
    /// Inside what a filter can do, whatever a file or a slider said.
    pub fn keep_within(&mut self) {
        let or = |x: f32, default: f32| if x.is_finite() { x } else { default };
        self.freq_hz = or(self.freq_hz, 1000.0).clamp(10.0, 40_000.0);
        self.gain_db = or(self.gain_db, 0.0).clamp(-24.0, 24.0);
        self.q = or(self.q, DEFAULT_Q).clamp(0.05, 50.0);
    }

    /// None when it changes nothing.
    pub fn design(&self, rate: f64) -> Option<Coeffs> {
        Coeffs::design(self.kind, f64::from(self.freq_hz), f64::from(self.gain_db), f64::from(self.q), rate)
    }
}

/// A chain of biquads with its own memory per channel.
#[derive(Debug, Clone)]
struct Cascade {
    coeffs: Vec<Coeffs>,
    /// `channels × coeffs.len()`, channel by channel.
    states: Vec<BiquadState>,
}

impl Cascade {
    fn new(coeffs: Vec<Coeffs>, channels: usize) -> Self {
        let states = vec![BiquadState::default(); coeffs.len() * channels];
        Cascade { coeffs, states }
    }

    #[inline]
    fn run(&mut self, channel: usize, x: f64) -> f64 {
        let n = self.coeffs.len();
        let states = &mut self.states[channel * n..(channel + 1) * n];
        let mut y = x;
        for (state, c) in states.iter_mut().zip(&self.coeffs) {
            y = state.run(c, y);
        }
        y
    }

    fn reset(&mut self) {
        self.states.fill(BiquadState::default());
    }
}

/// The equaliser and AutoEq, as one cascade with one pre-amp. A new curve does not replace the old
/// one at once: both run for [`SMOOTH_MS`] and the output crossfades from one to the other.
pub struct Equalizer {
    channels: usize,
    smooth: usize,
    current: Cascade,
    previous: Option<Cascade>,
    /// 0 → 1 while moving from `previous` to `current`.
    blend: Ramp,
    preamp: Ramp,
}

impl Equalizer {
    pub fn new(channels: usize, rate: u32) -> Self {
        let channels = channels.max(1);
        Equalizer {
            channels,
            smooth: smooth_frames(rate),
            current: Cascade::new(Vec::new(), channels),
            previous: None,
            blend: Ramp::at(1.0),
            preamp: Ramp::at(1.0),
        }
    }

    /// A new curve and pre-amp. The same curve again only moves the pre-amp.
    pub fn set(&mut self, coeffs: Vec<Coeffs>, preamp_db: f32) {
        self.preamp
            .set(10f32.powf(preamp_db / 20.0), self.smooth);
        if coeffs == self.current.coeffs {
            return;
        }
        let mut next = Cascade::new(coeffs, self.channels);
        if next.coeffs.len() == self.current.coeffs.len() {
            next.states.clone_from(&self.current.states);
        }
        self.previous = Some(std::mem::replace(&mut self.current, next));
        self.blend = Ramp::at(0.0);
        self.blend.set(1.0, self.smooth);
    }

    fn is_bypassed(&self) -> bool {
        self.current.coeffs.is_empty()
            && self.previous.is_none()
            && self.preamp.is_settled()
            && self.preamp.value() == 1.0
    }

    pub fn process(&mut self, buf: &mut [f32]) {
        if self.is_bypassed() {
            return;
        }
        for frame in buf.chunks_exact_mut(self.channels) {
            let gain = f64::from(self.preamp.tick());
            let blend = if self.previous.is_some() {
                f64::from(self.blend.tick())
            } else {
                1.0
            };
            for (c, x) in frame.iter_mut().enumerate() {
                let input = f64::from(*x);
                let mut y = self.current.run(c, input);
                if let Some(old) = self.previous.as_mut() {
                    let was = old.run(c, input);
                    y = was + (y - was) * blend;
                }
                *x = (y * gain) as f32;
            }
            if self.previous.is_some() && self.blend.is_settled() {
                self.previous = None;
            }
        }
    }

    /// After a seek or a new track: no ringing from what came before, and no ramp left half done.
    pub fn reset(&mut self) {
        self.current.reset();
        self.previous = None;
        self.blend = Ramp::at(1.0);
        self.preamp.settle();
    }
}

/// The most the whole cascade raises anything, in dB, and never under 0. Neighbouring bands add up, so
/// it is more than the highest of them; what goes past full scale is cut, and heard as distortion.
pub fn highest_db(coeffs: &[Coeffs], rate: f64) -> f32 {
    const STEPS: i32 = 160;
    let top = 20_000f64.min(rate * 0.49);
    let highest = (0..=STEPS)
        .map(|i| 10.0 * (top / 10.0).powf(f64::from(i) / f64::from(STEPS)))
        .map(|hz| coeffs.iter().map(|c| c.response_db(hz, rate)).sum::<f64>())
        .fold(0.0, f64::max);
    highest as f32
}

/// The points of the fine equaliser over interleaved stereo, for who has no engine around it.
pub struct Tuner {
    rate: u32,
    points: String,
    equalizer: Equalizer,
}

impl Tuner {
    pub fn new(rate: u32) -> Self {
        Tuner { rate, points: String::new(), equalizer: Equalizer::new(2, rate) }
    }

    /// `points` is a list of [`EqBand`] as JSON; what is none is no points. It makes its own room, as the engine's does.
    pub fn set(&mut self, points: &str) {
        if points == self.points {
            return;
        }
        self.points = points.to_owned();
        let mut bands: Vec<EqBand> = serde_json::from_str(points).unwrap_or_default();
        bands.iter_mut().for_each(EqBand::keep_within);
        let rate = f64::from(self.rate);
        let coeffs: Vec<Coeffs> = bands.iter().filter_map(|b| b.design(rate)).collect();
        let room = highest_db(&coeffs, rate);
        self.equalizer.set(coeffs, -room);
    }

    pub fn process(&mut self, buf: &mut [f32]) {
        self.equalizer.process(buf);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RATE: u32 = 48_000;

    fn level(tuner: &mut Tuner, hz: f64) -> f64 {
        let mut x: Vec<f32> = (0..RATE as usize)
            .flat_map(|i| [((2.0 * std::f64::consts::PI * hz * i as f64 / f64::from(RATE)).sin() * 0.5) as f32; 2])
            .collect();
        tuner.process(&mut x);
        let late = &x[RATE as usize..];
        20.0 * ((late.iter().map(|v| f64::from(*v).powi(2)).sum::<f64>() / late.len() as f64).sqrt() / 0.5 * 2f64.sqrt()).log10()
    }

    #[test]
    fn a_point_moves_what_is_there_and_nothing_goes_over() {
        let mut tuner = Tuner::new(RATE);
        tuner.set(r#"[{"kind":"peak","freqHz":1000,"gainDb":-9,"q":2}]"#);
        assert!((level(&mut tuner, 1000.0) + 9.0).abs() < 0.2 && level(&mut tuner, 100.0).abs() < 0.2);
        // Raised, the rest comes down instead: full scale is the top.
        tuner.set(r#"[{"kind":"peak","freqHz":1000,"gainDb":9,"q":2}]"#);
        assert!(level(&mut tuner, 1000.0).abs() < 0.3 && (level(&mut tuner, 100.0) + 9.0).abs() < 0.3);
    }

    #[test]
    fn what_is_no_list_of_points_changes_nothing() {
        let mut tuner = Tuner::new(RATE);
        for text in ["", "{}", "[{\"freqHz\":\"x\"}]"] {
            tuner.set(text);
            assert!(level(&mut tuner, 1000.0).abs() < 0.01, "{text}");
        }
    }
}
