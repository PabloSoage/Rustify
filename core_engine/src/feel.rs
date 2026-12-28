// core_engine/src/feel.rs
//
//! What a song sounds like: rock or jazz, calm or a party, sung or not. It is asked of a small network that
//! learnt it from two hundred thousand songs people had tagged (musicnn, Pons & Serra, 2019; ISC licence),
//! which is part of the core: 1.6 MB, nothing to download and nothing sent anywhere.
//!
//! The network has two halves, trained on the Million Song Dataset's Last.fm tags (genres, moods, decades)
//! and on MagnaTagATune's (instruments, voices, fast and slow). It hears eight three-second pieces of the
//! song through 96 mel bands, and what is kept is the mean of its answers, each against how it answers to
//! music in general ([`USUAL`]): "house" is never said with much certainty, so a little is a lot.

use serde::{Deserialize, Serialize};

use crate::cores;
use crate::dsp::{self, Kernel};
use crate::nn::{Net, NetError};

/// The tags, in the order the network answers them: 50 of the Million Song Dataset, 50 of MagnaTagATune.
#[rustfmt::skip]
pub const TAGS: [&str; 100] = [
    "rock", "pop", "alternative", "indie", "electronic", "female vocalists", "dance", "00s", "alternative rock", "jazz",
    "beautiful", "metal", "chillout", "male vocalists", "classic rock", "soul", "indie rock", "mellow", "electronica", "80s",
    "folk", "90s", "chill", "instrumental", "punk", "oldies", "blues", "hard rock", "ambient", "acoustic",
    "experimental", "female vocalist", "guitar", "hip-hop", "70s", "party", "country", "easy listening", "sexy", "catchy",
    "funk", "electro", "heavy metal", "progressive rock", "60s", "rnb", "indie pop", "sad", "house", "happy",
    "guitar (heard)", "classical", "slow", "techno", "strings", "drums", "electronic (heard)", "rock (heard)", "fast", "piano",
    "ambient (heard)", "beat", "violin", "vocal", "synth", "female", "indian", "opera", "male", "singing",
    "vocals", "no vocals", "harpsichord", "loud", "quiet", "flute", "woman", "male vocal", "no vocal", "pop (heard)",
    "soft", "sitar", "solo", "man", "classic", "choir", "voice", "new age", "dance (heard)", "male voice",
    "female vocal", "beats", "harp", "cello", "no voice", "weird", "country (heard)", "metal (heard)", "female voice", "choral",
];

/// How the network answers each tag over a thousand songs of ten genres: the mean and the spread, in logits.
/// `tools/feel/calibrate.py` prints it.
#[rustfmt::skip]
const USUAL: [(f32, f32); 100] = [
    (-2.35, 1.05), (-2.69, 1.27), (-3.50, 0.88), (-3.36, 1.06), (-3.48, 1.63), (-3.00, 0.94), (-4.19, 1.77), (-4.77, 0.74), (-4.80, 1.19), (-3.15, 2.11),
    (-4.86, 0.85), (-5.60, 1.81), (-4.66, 1.30), (-4.73, 0.65), (-4.00, 1.42), (-3.57, 1.64), (-4.68, 1.21), (-4.98, 0.95), (-4.77, 1.48), (-3.76, 1.47),
    (-4.11, 1.50), (-4.24, 0.83), (-5.21, 0.96), (-3.95, 1.45), (-4.65, 1.90), (-4.30, 1.54), (-3.90, 1.77), (-5.22, 1.71), (-5.18, 1.52), (-5.06, 1.29),
    (-4.43, 1.07), (-5.09, 0.84), (-4.86, 1.10), (-5.25, 2.37), (-4.26, 1.32), (-5.62, 1.08), (-4.84, 2.13), (-5.03, 1.26), (-5.71, 1.12), (-5.52, 0.70),
    (-4.42, 1.58), (-5.41, 1.79), (-6.03, 1.93), (-4.56, 1.37), (-4.68, 1.49), (-5.35, 1.92), (-5.19, 1.15), (-5.93, 0.94), (-5.77, 1.89), (-5.92, 0.64),
    (-1.57, 1.52), (-4.63, 2.50), (-3.09, 1.28), (-3.55, 2.10), (-3.65, 1.60), (-2.45, 1.23), (-3.50, 1.57), (-2.77, 2.07), (-2.53, 1.28), (-3.62, 1.29),
    (-5.16, 1.21), (-3.35, 1.59), (-4.59, 2.08), (-2.39, 1.21), (-3.92, 1.31), (-2.67, 1.33), (-3.87, 1.29), (-6.65, 2.20), (-3.46, 1.60), (-2.77, 1.18),
    (-2.82, 1.18), (-3.40, 0.44), (-6.09, 1.79), (-4.05, 1.54), (-5.39, 1.64), (-5.55, 1.79), (-3.04, 1.41), (-3.44, 1.66), (-3.52, 0.44), (-2.67, 1.80),
    (-4.57, 1.32), (-5.08, 1.34), (-4.78, 1.12), (-3.86, 1.74), (-6.50, 2.18), (-7.14, 1.50), (-3.36, 1.12), (-5.43, 1.03), (-5.13, 1.74), (-3.90, 1.55),
    (-3.46, 1.44), (-4.82, 1.51), (-6.94, 1.80), (-6.86, 2.12), (-4.21, 0.48), (-4.86, 0.99), (-3.93, 1.80), (-6.05, 1.81), (-3.83, 1.35), (-7.52, 1.42),
];

/// What makes a song lively and what makes it calm, and the same for bright and dark.
const LIVELY: [&str; 13] = ["loud", "fast", "metal", "punk", "party", "dance", "beat", "drums", "techno", "rock (heard)", "hard rock", "dance (heard)", "electro"];
const CALM: [&str; 12] = ["soft", "quiet", "slow", "ambient", "mellow", "acoustic", "sad", "beautiful", "classical", "easy listening", "ambient (heard)", "piano"];
const BRIGHT: [&str; 9] = ["happy", "party", "catchy", "dance", "funk", "fast", "pop", "house", "60s"];
const DARK: [&str; 9] = ["sad", "slow", "ambient", "beautiful", "mellow", "weird", "experimental", "ambient (heard)", "quiet"];
const SUNG: [&str; 7] = ["singing", "vocals", "vocal", "male vocal", "female vocal", "voice", "man"];
const PLAYED: [&str; 4] = ["no vocals", "no vocal", "no voice", "instrumental"];

/// What a song sounds like: each of [`TAGS`] in spreads from the usual, 32 to one. Kept as text, 136 letters.
#[derive(Debug, Clone, PartialEq)]
pub struct Feel(pub [i8; 100]);

impl Feel {
    fn of(answers: &[f32; 100]) -> Feel {
        let mut out = [0i8; 100];
        for ((o, x), (mean, spread)) in out.iter_mut().zip(answers).zip(USUAL) {
            *o = ((x - mean) / spread * 32.0).round().clamp(-127.0, 127.0) as i8;
        }
        Feel(out)
    }

    /// How much more than usual the song is `tag`, in spreads.
    pub fn tag(&self, tag: &str) -> f32 {
        TAGS.iter().position(|t| *t == tag).map_or(0.0, |i| f32::from(self.0[i]) / 32.0)
    }

    fn mean(&self, tags: &[&str]) -> f32 {
        tags.iter().map(|t| self.tag(t)).sum::<f32>() / tags.len() as f32
    }

    /// From very calm, 0, to very lively, 1; half of all songs are on each side of 0.5.
    pub fn energy(&self) -> f32 {
        share((self.mean(&LIVELY) - self.mean(&CALM)) / 1.34)
    }

    /// From dark to bright, the same way.
    pub fn valence(&self) -> f32 {
        share((self.mean(&BRIGHT) - self.mean(&DARK)) / 1.05)
    }

    /// Whether somebody sings: over 0 rather yes.
    pub fn sung(&self) -> f32 {
        self.mean(&SUNG) - self.mean(&PLAYED)
    }

    /// How alike two songs sound, -1 to 1.
    pub fn like(&self, other: &Feel) -> f32 {
        let dot = |a: &[i8; 100], b: &[i8; 100]| a.iter().zip(b).map(|(x, y)| i32::from(*x) * i32::from(*y)).sum::<i32>() as f32;
        dot(&self.0, &other.0) / (dot(&self.0, &self.0) * dot(&other.0, &other.0)).sqrt().max(1.0)
    }

    /// What several sound like together.
    pub fn middle<'a>(all: impl IntoIterator<Item = &'a Feel>) -> Option<Feel> {
        let mut sum = [0i32; 100];
        let mut n = 0;
        for feel in all {
            sum.iter_mut().zip(&feel.0).for_each(|(s, x)| *s += i32::from(*x));
            n += 1;
        }
        (n > 0).then(|| Feel(sum.map(|s| (s / n) as i8)))
    }

    /// The words that say it best, the strongest first: genres and moods, what a person would say.
    pub fn words(&self, most: usize) -> Vec<&'static str> {
        let mut said: Vec<(i8, &'static str)> =
            SAID.iter().filter_map(|t| TAGS.iter().position(|x| x == t).map(|i| (self.0[i], *t))).filter(|(x, _)| *x > 16).collect();
        said.sort_by_key(|(x, _)| std::cmp::Reverse(*x));
        said.into_iter().take(most).map(|(_, t)| t).collect()
    }
}

/// The tags that are worth telling somebody; the app has them in its languages.
pub const SAID: [&str; 38] = [
    "rock", "pop", "alternative", "indie", "electronic", "dance", "jazz", "metal", "chillout", "soul", "mellow", "folk", "punk", "oldies",
    "blues", "hard rock", "ambient", "acoustic", "experimental", "hip-hop", "party", "country", "funk", "electro", "progressive rock", "rnb",
    "sad", "house", "happy", "classical", "techno", "strings", "piano", "opera", "choral", "new age", "instrumental", "guitar",
];

/// The normal distribution's: what share of the songs is under `z` spreads.
fn share(z: f32) -> f32 {
    1.0 / (1.0 + (-1.702 * z).exp())
}

impl Serialize for Feel {
    fn serialize<S: serde::Serializer>(&self, to: S) -> Result<S::Ok, S::Error> {
        use base64::Engine;
        to.serialize_str(&base64::engine::general_purpose::STANDARD.encode(self.0.map(|x| x as u8)))
    }
}

impl<'de> Deserialize<'de> for Feel {
    fn deserialize<D: serde::Deserializer<'de>>(from: D) -> Result<Feel, D::Error> {
        use base64::Engine;
        use serde::de::Error;
        let text = String::deserialize(from)?;
        let bytes = base64::engine::general_purpose::STANDARD.decode(text).map_err(D::Error::custom)?;
        let bytes: [u8; 100] = bytes.try_into().map_err(|_| D::Error::custom("not a hundred tags"))?;
        Ok(Feel(bytes.map(|x| x as i8)))
    }
}

/// The network, `tools/feel/convert.py`'s output.
static MODEL: &[u8] = include_bytes!("../models/musicnn.onnx");

const MELS: usize = 96;
/// Frames of each piece, three seconds.
const PIECE: usize = 187;
/// How many pieces of a song are heard.
const PIECES: usize = 8;
/// Pieces kept of the spectrogram, spread over the song: past this, every other one is let go and only half
/// of what follows is taken. Four megabytes at most, however long the song.
const KEPT: usize = 32;
/// What it was trained with: 16 kHz, windows of 512 samples every 256.
const RATE: f64 = 16_000.0;
const WINDOW: f64 = 512.0;
const HOP: f64 = 256.0;

/// The song's mel spectrogram, taken as it is decoded.
pub struct Ear {
    kernel: Kernel,
    points: usize,
    window: Vec<f32>,
    /// Each band's first bin and its weights.
    bank: Vec<(usize, Vec<f32>)>,
    hop: f64,
    pending: Vec<f32>,
    /// Where the next frame starts in `pending`.
    at: f64,
    /// Frames gone by, and the pieces kept: one of every `stride`.
    frame: usize,
    stride: usize,
    pieces: Vec<Vec<f32>>,
}

impl Ear {
    pub fn new(sample_rate: u32) -> Ear {
        // At the song's own rate, with the same span of time and of frequency: no resampling.
        let ratio = f64::from(sample_rate.max(8_000)) / RATE;
        let length = (WINDOW * ratio).round() as usize;
        let points = length.next_power_of_two();
        let bin = f64::from(sample_rate.max(8_000)) / points as f64;
        let scale = (WINDOW / length as f64).powi(2) * bin / (RATE / WINDOW);
        let tau = std::f64::consts::TAU;
        Ear {
            kernel: Kernel::best(),
            points,
            window: (0..length).map(|i| (0.5 - 0.5 * (tau * i as f64 / length as f64).cos()) as f32).collect(),
            bank: bank(bin, points / 2, scale),
            hop: HOP * ratio,
            pending: Vec::new(),
            at: 0.0,
            frame: 0,
            stride: 1,
            pieces: Vec::new(),
        }
    }

    /// Mono samples, -1..1.
    pub fn push(&mut self, mono: &[f32]) {
        self.pending.extend_from_slice(mono);
        while self.at as usize + self.window.len() <= self.pending.len() {
            if (self.frame / PIECE).is_multiple_of(self.stride) {
                let from = self.at as usize;
                let power = dsp::power_padded(self.kernel, &self.pending[from..from + self.window.len()], &self.window, self.points);
                if self.frame.is_multiple_of(PIECE) {
                    if self.pieces.len() == KEPT {
                        let mut i = 0;
                        self.pieces.retain(|_| {
                            i += 1;
                            i % 2 == 1
                        });
                        self.stride *= 2;
                    }
                    self.pieces.push(Vec::with_capacity(PIECE * MELS));
                }
                if let Some(piece) = self.pieces.last_mut() {
                    piece.extend(self.bank.iter().map(|(first, weights)| {
                        let energy: f32 = power[*first..].iter().zip(weights).map(|(p, w)| p * w).sum();
                        (10_000.0 * energy + 1.0).log10()
                    }));
                }
            }
            self.frame += 1;
            self.at += self.hop;
        }
        let done = (self.at as usize).min(self.pending.len());
        self.pending.drain(..done);
        self.at -= done as f64;
    }

    /// The network's answers, as [`TAGS`], before any calibrating; none for under three seconds.
    pub fn answers(&self) -> Result<Option<[f32; 100]>, NetError> {
        let whole = self.pieces.iter().filter(|p| p.len() == PIECE * MELS).count();
        if whole == 0 {
            return Ok(None);
        }
        let pieces = PIECES.min(whole);
        // Spread from a little after the beginning to a little before the end.
        let these: Vec<usize> = (0..pieces).map(|i| ((i as f32 + 0.5) / pieces as f32 * whole as f32) as usize).collect();
        let net = net()?;
        let mut sum = [0f32; 100];
        for out in cores::each(&these, cores::to_spare(), |i| net.run([1, 1, PIECE, MELS], self.pieces[*i].clone())) {
            let out = out?;
            // [`crate::nn`] answers in the order of the file: the two sets of tags, then the layer before them.
            for (s, p) in sum.iter_mut().zip(out[0].iter().chain(&out[1])) {
                *s += p.clamp(1e-6, 1.0 - 1e-6);
            }
        }
        Ok(Some(sum.map(|s| {
            let p = s / pieces as f32;
            (p / (1.0 - p)).ln()
        })))
    }

    /// What the song sounds like; `None` for under three seconds of it.
    pub fn feel(&self) -> Option<Feel> {
        match self.answers() {
            Ok(answers) => answers.map(|a| Feel::of(&a)),
            Err(e) => {
                <crate::env::android::AndroidEnv as crate::env::Env>::log(crate::env::LogLevel::Warn, "Feel", &e.to_string());
                None
            }
        }
    }
}

fn net() -> Result<&'static Net, NetError> {
    static NET: std::sync::OnceLock<Result<Net, NetError>> = std::sync::OnceLock::new();
    NET.get_or_init(|| Net::from_static(MODEL, cores::to_spare(), 1)).as_ref().map_err(Clone::clone)
}

/// Slaney's mel bands up to 8 kHz, each with area one, as the network's training had them (librosa's).
fn bank(bin: f64, bins: usize, scale: f64) -> Vec<(usize, Vec<f32>)> {
    const LINEAR: f64 = 200.0 / 3.0;
    let step = 6.4f64.ln() / 27.0;
    let mel = |hz: f64| if hz < 1_000.0 { hz / LINEAR } else { 15.0 + (hz / 1_000.0).ln() / step };
    let hz = |mel: f64| if mel < 15.0 { mel * LINEAR } else { 1_000.0 * ((mel - 15.0) * step).exp() };
    let edges: Vec<f64> = (0..MELS + 2).map(|i| hz(mel(RATE / 2.0) * i as f64 / (MELS + 1) as f64)).collect();
    edges
        .windows(3)
        .map(|e| {
            let first = (e[0] / bin).ceil() as usize;
            let last = ((e[2] / bin).floor() as usize).min(bins - 1);
            let weights = (first..=last)
                .map(|k| {
                    let f = k as f64 * bin;
                    let up = (f - e[0]) / (e[1] - e[0]);
                    let down = (e[2] - f) / (e[2] - e[1]);
                    (up.min(down).max(0.0) * 2.0 / (e[2] - e[0]) * scale) as f32
                })
                .collect();
            (first, weights)
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_word_is_a_tag() {
        for word in LIVELY.iter().chain(&CALM).chain(&BRIGHT).chain(&DARK).chain(&SUNG).chain(&PLAYED).chain(&SAID) {
            assert!(TAGS.contains(word), "{word}");
        }
    }

    #[test]
    fn a_feel_travels_as_text() {
        let mut feel = Feel([0; 100]);
        feel.0[0] = -127;
        feel.0[99] = 64;
        let text = serde_json::to_string(&feel).unwrap();
        assert_eq!(text.len(), 138);
        assert_eq!(serde_json::from_str::<Feel>(&text).unwrap(), feel);
        assert!(serde_json::from_str::<Feel>("\"AAAA\"").is_err());
    }

    fn with(tags: &[(&str, i8)]) -> Feel {
        let mut feel = Feel([0; 100]);
        for (tag, x) in tags {
            feel.0[TAGS.iter().position(|t| t == tag).unwrap()] = *x;
        }
        feel
    }

    #[test]
    fn lively_calm_and_alike() {
        let metal = with(&[("metal", 96), ("loud", 90), ("fast", 64), ("rock", 60), ("quiet", -60), ("soft", -80)]);
        let lullaby = with(&[("quiet", 96), ("soft", 80), ("slow", 64), ("piano", 90), ("drums", -60), ("beat", -60)]);
        assert!(metal.energy() > 0.65 && lullaby.energy() < 0.35, "{} {}", metal.energy(), lullaby.energy());
        assert!(metal.like(&metal) > 0.999 && metal.like(&lullaby) < 0.0);
        assert_eq!(metal.words(2), ["metal", "rock"]);
        assert_eq!(Feel::middle([&metal, &metal]), Some(metal));
        assert_eq!(Feel::middle([]), None);
    }

    /// A tone and a noisy beat, at two rates: the same thing is heard at both, however it is fed.
    #[test]
    fn the_rate_a_song_was_recorded_at_does_not_change_what_it_sounds_like() {
        let song = |rate: u32| -> Vec<f32> {
            let mut seed = 7u32;
            (0..rate as usize * 12)
                .map(|i| {
                    let t = i as f32 / rate as f32;
                    let mut hit = 0.0;
                    if t % 0.5 < 0.05 {
                        seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
                        hit = ((seed >> 16) as f32 / 32_768.0 - 1.0) * 0.3;
                    }
                    (std::f32::consts::TAU * 220.0 * t).sin() * 0.3 + hit
                })
                .collect()
        };
        let heard = |rate: u32, block: usize| {
            let mut ear = Ear::new(rate);
            song(rate).chunks(block).for_each(|c| ear.push(c));
            ear.feel().unwrap()
        };
        let a = heard(44_100, 1_152);
        assert_eq!(a, heard(44_100, 44_100));
        assert!(a.like(&heard(48_000, 960)) > 0.97);
        let mut short = Ear::new(44_100);
        short.push(&vec![0.1; 44_100]);
        assert_eq!(short.feel(), None);
    }

    #[test]
    fn a_long_song_keeps_as_much_as_a_short_one() {
        let mut ear = Ear::new(16_000);
        for _ in 0..60 * 20 {
            ear.push(&[0.0; 16_000]);
        }
        assert!(ear.pieces.len() <= KEPT && ear.pieces.len() >= KEPT / 2 && ear.stride == 16, "{} {}", ear.pieces.len(), ear.stride);
        assert!(ear.feel().is_some());
    }
}
