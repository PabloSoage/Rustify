//! Sound effects: the music as heard somewhere else. Under water, down a telephone, off a worn cassette, with an echo, or
//! as if several played it.
//! And, for podcasts and books, the voice brought forward.
//!
//! Android plays through the same code (`JniCore.Scene`), so an effect sounds alike everywhere but the web, which has its own nodes.

use crate::filters::{smooth_frames, BiquadState, Coeffs, FilterKind, Ramp};
use serde::{Deserialize, Serialize};
use std::f64::consts::PI;

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum SceneKind {
    #[default]
    None,
    Underwater,
    Phone,
    Lofi,
    Echo,
    /// Two more players on each side, never quite in time or in tune with the first.
    Chorus,
    /// Speech that is understood on a bus: no rumble, its consonants up, and who whispers as loud as who shouts.
    Speech,
}

impl SceneKind {
    pub fn named(name: &str) -> Self {
        serde_json::from_value(serde_json::Value::from(name)).unwrap_or_default()
    }
}

/// A Butterworth low- or high-pass: `rbj` only has the shapes of an equaliser.
fn pass(high: bool, freq_hz: f64, rate: u32) -> Coeffs {
    let rate = f64::from(rate.max(1));
    let (sin, cos) = (2.0 * PI * freq_hz.clamp(10.0, rate * 0.45) / rate).sin_cos();
    let alpha = sin / std::f64::consts::SQRT_2;
    let a0 = 1.0 + alpha;
    let b1 = if high { -(1.0 + cos) } else { 1.0 - cos };
    let b0 = b1.abs() / 2.0;
    Coeffs { b0: b0 / a0, b1: b1 / a0, b2: b0 / a0, a1: -2.0 * cos / a0, a2: (1.0 - alpha) / a0 }
}

/// One side of a delay line, read between two samples.
struct Tape {
    buf: Vec<f32>,
    at: usize,
}

impl Tape {
    fn new(seconds: f64, rate: u32) -> Self {
        Tape { buf: vec![0.0; (seconds * f64::from(rate)) as usize + 2], at: 0 }
    }

    fn write(&mut self, x: f32) {
        self.at = (self.at + 1) % self.buf.len();
        self.buf[self.at] = x;
    }

    /// What was written `behind` samples ago.
    fn read(&self, behind: f64) -> f32 {
        let whole = behind as usize;
        let part = (behind - whole as f64) as f32;
        let of = |n: usize| self.buf[(self.at + self.buf.len() - n) % self.buf.len()];
        of(whole) * (1.0 - part) + of(whole + 1) * part
    }
}

/// Each voice of the chorus: seconds behind, how far it drifts from there, how often, and where in its turn it starts.
const CHORUS: [[[f64; 4]; 2]; 2] = [
    [[0.013, 0.0024, 0.43, 0.0], [0.021, 0.0031, 0.61, 0.35]],
    [[0.015, 0.0027, 0.37, 0.5], [0.023, 0.0029, 0.71, 0.85]],
];
/// The longest that a voice of it is behind.
const CHORUS_S: f64 = 0.03;
const CHORUS_WET: f32 = 0.42;
const CHORUS_DRY: f32 = 0.8;
const ECHO_S: f64 = 0.36;
const ECHO_FEEDS: f32 = 0.42;
const ECHO_WET: f32 = 0.5;
/// Where a voice starts to be held back, by how much of what is over it, and what all of it is raised by afterwards.
const SPEECH_OVER_DB: f32 = -26.0;
const SPEECH_KEEPS: f32 = 1.0 / 3.0;
const SPEECH_UP_DB: f32 = 9.0;
const SPEECH_RISE_S: f32 = 0.004;
const SPEECH_FALL_S: f32 = 0.18;
/// How far a worn cassette goes from its speed: seconds either way, slowly and in a tremble.
const WOW_S: f64 = 0.0016;
const FLUTTER_S: f64 = 0.000_08;

struct Scene {
    kind: SceneKind,
    rate: f64,
    /// In a row, each with what it remembers of both sides.
    filters: Vec<(Coeffs, [BiquadState; 2])>,
    tapes: Option<[Tape; 2]>,
    frames: u64,
    seed: u32,
    /// Of the last click of dust.
    dust: f32,
    /// How loud the voice is by now.
    loud: f32,
}

impl Scene {
    fn new(kind: SceneKind, rate: u32) -> Self {
        let filters = match kind {
            SceneKind::None | SceneKind::Echo | SceneKind::Chorus => vec![],
            SceneKind::Underwater => vec![pass(false, 420.0, rate), pass(false, 600.0, rate)],
            SceneKind::Phone => vec![pass(true, 420.0, rate), pass(true, 300.0, rate), pass(false, 3_000.0, rate), pass(false, 3_400.0, rate)],
            SceneKind::Lofi => vec![pass(true, 90.0, rate), pass(false, 4_200.0, rate)],
            SceneKind::Speech => vec![
                pass(true, 95.0, rate),
                Coeffs::rbj(FilterKind::Peak, 280.0, -2.5, 0.9, f64::from(rate.max(1))),
                Coeffs::rbj(FilterKind::Peak, 3_000.0, 5.0, 0.8, f64::from(rate.max(1))),
            ],
        };
        let tape = match kind {
            SceneKind::Lofi => Some(2.0 * (WOW_S + FLUTTER_S)),
            SceneKind::Echo => Some(ECHO_S),
            SceneKind::Chorus => Some(CHORUS_S),
            _ => None,
        };
        Scene {
            kind,
            rate: f64::from(rate.max(1)),
            filters: filters.into_iter().map(|c| (c, Default::default())).collect(),
            tapes: tape.map(|s| [Tape::new(s, rate), Tape::new(s, rate)]),
            frames: 0,
            seed: 0x9E37_79B9,
            dust: 0.0,
            loud: 0.0,
        }
    }

    fn noise(&mut self) -> f32 {
        self.seed ^= self.seed << 13;
        self.seed ^= self.seed >> 17;
        self.seed ^= self.seed << 5;
        self.seed as f32 / u32::MAX as f32 * 2.0 - 1.0
    }

    fn frame(&mut self, dry: [f32; 2]) -> [f32; 2] {
        let t = self.frames as f64 / self.rate;
        self.frames += 1;
        let wave = |hz: f64| (2.0 * PI * hz * t).sin();
        let mut x = dry;
        if self.kind == SceneKind::Phone {
            x = [(x[0] + x[1]) * 0.5; 2];
        }
        for (coeffs, state) in &mut self.filters {
            for side in 0..2 {
                x[side] = state[side].run(coeffs, f64::from(x[side])) as f32;
            }
        }
        match self.kind {
            SceneKind::None => dry,
            SceneKind::Underwater => {
                // It sways from one side to the other, slowly.
                let sway = 0.18 * wave(0.13) as f32;
                [x[0] * 1.5 * (1.0 + sway), x[1] * 1.5 * (1.0 - sway)]
            }
            // A small loudspeaker driven hard; the gain gives back what the filters took.
            SceneKind::Phone => x.map(|v| (v * 2.6).tanh() * 0.62),
            SceneKind::Lofi => {
                let behind = (WOW_S * (1.0 + wave(0.55)) + FLUTTER_S * (1.0 + wave(6.3))) * self.rate;
                let (hiss, chance) = (self.noise() * 0.0016, self.noise());
                self.dust = if chance > 0.999_92 { self.noise() * 0.09 } else { self.dust * 0.72 };
                if let Some(tapes) = &mut self.tapes {
                    for side in 0..2 {
                        tapes[side].write(x[side]);
                        x[side] = tapes[side].read(behind);
                    }
                }
                x.map(|v| (v * 1.35).tanh() * 0.92 + hiss + self.dust)
            }
            SceneKind::Speech => {
                let now = x[0].abs().max(x[1].abs());
                let within = if now > self.loud { SPEECH_RISE_S } else { SPEECH_FALL_S };
                self.loud += (now - self.loud) * (1.0 / (within * self.rate as f32)).min(1.0);
                let over = (20.0 * self.loud.max(1e-6).log10() - SPEECH_OVER_DB).max(0.0);
                let gain = 10f32.powf((SPEECH_UP_DB - over * (1.0 - SPEECH_KEEPS)) / 20.0);
                // A first syllable gets through before it is held back.
                x.map(|v| (v * gain).clamp(-0.98, 0.98))
            }
            SceneKind::Chorus => {
                let Some(tapes) = &mut self.tapes else { return dry };
                for side in 0..2 {
                    tapes[side].write(dry[side]);
                    let voices: f32 = CHORUS[side]
                        .iter()
                        .map(|[behind, drift, hz, from]| {
                            let turn = (2.0 * PI * (hz * t + from)).sin();
                            tapes[side].read((behind + drift * turn) * self.rate)
                        })
                        .sum();
                    x[side] = dry[side] * CHORUS_DRY + voices * CHORUS_WET;
                }
                x
            }
            SceneKind::Echo => {
                if let Some([left, right]) = &mut self.tapes {
                    let behind = ECHO_S * self.rate - 1.0;
                    let back = [left.read(behind), right.read(behind)];
                    // From side to side: what the left repeats goes to the right.
                    left.write((dry[0] + dry[1]) * 0.5 + back[1] * ECHO_FEEDS);
                    right.write(back[0] * ECHO_FEEDS);
                    return [dry[0] * 0.88 + back[0] * ECHO_WET, dry[1] * 0.88 + back[1] * ECHO_WET / ECHO_FEEDS * 0.8];
                }
                dry
            }
        }
    }
}

/// The effect that is on, and the last one while it leaves. Over interleaved stereo, in place.
pub struct Scenes {
    rate: u32,
    kind: SceneKind,
    now: Option<(Scene, Ramp)>,
    leaving: Option<(Scene, Ramp)>,
}

impl Scenes {
    pub fn new(rate: u32) -> Self {
        Scenes { rate, kind: SceneKind::None, now: None, leaving: None }
    }

    pub fn set(&mut self, kind: SceneKind) {
        if kind == self.kind {
            return;
        }
        self.kind = kind;
        // Longer than a slider: it is another place, not another level.
        let frames = smooth_frames(self.rate) * 8;
        if let Some((scene, mut amount)) = self.now.take() {
            amount.set(0.0, frames);
            self.leaving = Some((scene, amount));
        }
        self.now = (kind != SceneKind::None).then(|| {
            let mut amount = Ramp::at(0.0);
            amount.set(1.0, frames);
            (Scene::new(kind, self.rate), amount)
        });
    }

    pub fn is_idle(&self) -> bool {
        self.now.is_none() && self.leaving.is_none()
    }

    pub fn process(&mut self, buf: &mut [f32]) {
        if self.is_idle() {
            return;
        }
        for frame in buf.as_chunks_mut::<2>().0 {
            let dry = *frame;
            let mut left = 1.0;
            let mut out = [0f32; 2];
            for (scene, amount) in [&mut self.leaving, &mut self.now].into_iter().flatten() {
                let share = amount.tick();
                let wet = scene.frame(dry);
                left -= share;
                out = [out[0] + wet[0] * share, out[1] + wet[1] * share];
            }
            *frame = [out[0] + dry[0] * left, out[1] + dry[1] * left];
        }
        if self.leaving.as_ref().is_some_and(|(_, amount)| amount.is_settled()) {
            self.leaving = None;
        }
    }

    /// Another place in the song: nothing of the last one is to be heard.
    pub fn reset(&mut self) {
        self.leaving = None;
        if let Some((scene, amount)) = &mut self.now {
            *scene = Scene::new(self.kind, self.rate);
            amount.settle();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RATE: u32 = 48_000;
    const ALL: [SceneKind; 6] = [SceneKind::Chorus, SceneKind::Underwater, SceneKind::Phone, SceneKind::Lofi, SceneKind::Echo, SceneKind::Speech];

    fn on(kind: SceneKind) -> Scenes {
        let mut s = Scenes::new(RATE);
        s.set(kind);
        s.reset();
        s
    }

    fn sine(hz: f64, seconds: f64) -> Vec<f32> {
        (0..(seconds * f64::from(RATE)) as usize)
            .flat_map(|i| [((2.0 * PI * hz * i as f64 / f64::from(RATE)).sin() * 0.4) as f32; 2])
            .collect()
    }

    fn level(x: &[f32]) -> f64 {
        (x.iter().map(|v| f64::from(*v).powi(2)).sum::<f64>() / x.len() as f64).sqrt()
    }

    /// How much of a tone is left, once the filters have settled.
    fn left(kind: SceneKind, hz: f64) -> f64 {
        let mut x = sine(hz, 1.0);
        let half = x.len() / 2;
        let before = level(&x[half..]);
        on(kind).process(&mut x);
        level(&x[half..]) / before
    }

    #[test]
    fn without_one_nothing_changes() {
        let mut x = sine(440.0, 0.1);
        let before = x.clone();
        on(SceneKind::None).process(&mut x);
        assert_eq!(x, before);
    }

    #[test]
    fn each_keeps_what_it_should_of_the_sound() {
        assert!(left(SceneKind::Underwater, 120.0) > 1.0 && left(SceneKind::Underwater, 4_000.0) < 0.02);
        assert!(left(SceneKind::Phone, 80.0) < 0.05 && left(SceneKind::Phone, 1_000.0) > 0.6 && left(SceneKind::Phone, 9_000.0) < 0.1);
        assert!(left(SceneKind::Lofi, 300.0) > 0.8 && left(SceneKind::Lofi, 14_000.0) < 0.2);
    }

    #[test]
    fn the_echo_comes_back_and_dies() {
        let mut x = sine(500.0, 0.1);
        x.resize(RATE as usize * 2 * 5, 0.0);
        on(SceneKind::Echo).process(&mut x);
        let at = |s: f64| level(&x[(s * f64::from(RATE)) as usize * 2..][..RATE as usize / 10]);
        assert!(at(0.2) < 1e-6, "silence until it comes back");
        assert!(at(ECHO_S + 0.02) > 0.05 && at(ECHO_S * 3.0 + 0.02) < at(ECHO_S + 0.02));
        assert!(at(4.8) < 1e-3, "and it ends: {}", at(4.8));
    }

    #[test]
    fn a_voice_is_brought_forward_and_evened_out() {
        let at = |hz: f64, loud: f32| {
            let mut x: Vec<f32> = sine(hz, 1.0).iter().map(|v| v / 0.4 * loud).collect();
            on(SceneKind::Speech).process(&mut x);
            level(&x[x.len() / 2..])
        };
        assert!(at(40.0, 0.03) < 0.03 * 0.5, "no rumble");
        assert!(at(3_000.0, 0.01) > at(500.0, 0.01) * 1.4, "its consonants");
        let (whisper, shout) = (at(500.0, 0.02), at(500.0, 0.8));
        assert!(whisper > 0.02 * 0.7 * 2.0, "who whispers is raised");
        assert!(shout / whisper < 12.0, "40 to 1 before, now {}", shout / whisper);
    }

    #[test]
    fn a_change_does_not_click_and_nothing_is_too_loud() {
        for from in ALL {
            for to in ALL.into_iter().chain([SceneKind::None]) {
                let mut s = on(from);
                let mut x = sine(200.0, 0.5);
                s.process(&mut x);
                let mut y = sine(200.0, 0.5);
                s.set(to);
                s.process(&mut y);
                assert!(y.iter().all(|v| v.abs() < 1.1), "{from:?} to {to:?} is too loud");
                let step = |v: &[f32]| v.as_chunks::<2>().0.windows(2).map(|w| (w[1][0] - w[0][0]).abs()).fold(0f32, f32::max);
                assert!(step(&y[..RATE as usize / 5]) < 0.13, "{from:?} to {to:?} clicks: {}", step(&y[..RATE as usize / 5]));
            }
        }
    }

    #[test]
    fn a_chorus_spreads_a_note_and_the_two_sides_differ() {
        let mut x: Vec<f32> = (0..RATE as usize * 4)
            .flat_map(|i| [((2.0 * PI * 440.0 * i as f64 / f64::from(RATE)).sin() * 0.4) as f32; 2])
            .collect();
        on(SceneKind::Chorus).process(&mut x);
        let late = &x[RATE as usize * 2..];
        let apart = late.as_chunks::<2>().0.iter().map(|[l, r]| (l - r).abs()).fold(0f32, f32::max);
        assert!(apart > 0.1, "one side is not the other: {apart}");
        // The voices come and go against the note, so its loudness beats.
        let loud: Vec<f32> = late.chunks(RATE as usize / 10).map(|c| c.iter().fold(0f32, |m, v| m.max(v.abs()))).collect();
        let (most, least) = (loud.iter().fold(0f32, |m, v| m.max(*v)), loud.iter().fold(9f32, |m, v| m.min(*v)));
        assert!(most > least * 1.3 && most < 0.7, "{least} to {most}");
    }

    #[test]
    fn a_name_nobody_knows_is_none() {
        assert_eq!(SceneKind::named("lofi"), SceneKind::Lofi);
        assert_eq!(SceneKind::named("space"), SceneKind::None);
    }
}
