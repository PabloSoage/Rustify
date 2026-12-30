// core_engine/src/insight.rs
//
//! What a song is made of, from listening to it once: its tempo and where each beat falls, the bars, its
//! key, its chords, how loud each moment is, and where another song could take over from it (docs
//! `serie-6.x/00`).
//!
//! It is one pass over the PCM, fed in pieces of any size as they are decoded: the desktop and iOS decode
//! with the engine, Android with MediaCodec. What comes out is a few kilobytes, kept per song, so a song is
//! listened to once.
//!
//! - **Beats**: the onset curve and tempo of [`crate::tempo`], then dynamic programming over it (Ellis, *Beat
//!   Tracking by Dynamic Programming*, 2007): the sequence of beats that falls on the strongest onsets while
//!   keeping close to the tempo. A single phase for the whole song would drift: a tempo off by 0.05 BPM is a
//!   tenth of a second out after four minutes.
//! - **Bars**: in threes or in fours, as the accents repeat: a strong onset, or the harmony changing
//!   ([`count_bars`]).
//! - **Key and chords**: a chromagram (12 pitch classes, about ten frames a second), averaged for the key
//!   ([`crate::tonal::key_of`]) and compared with triads, sevenths and the like for the chords, smoothed by
//!   Viterbi so that a passing note is not a chord.
//! - **Parts**: [`crate::structure`].
//!
//! Until a song has been listened to there is what Spotify says of it ([`crate::spotify::analysis`]), in this same
//! shape and marked [`Insight::told`]: right away, but of its own recording, which may start a moment sooner or
//! later than the one that plays. So nothing is mixed by it.

use serde::{Deserialize, Serialize};

use crate::cores;
use crate::dsp::{self, Kernel};
use crate::env::{storage, Env, EnvError};
use crate::feel::{Ear, Feel};
use crate::quality::{Judge, Quality};
use crate::structure::{self, Bar, Part};
use crate::tempo::Tempo;
use crate::tonal;

/// Bars of the drawn waveform.
pub const WAVE: usize = 240;
/// The level is kept every this many milliseconds.
const LEVEL_MS: usize = 50;
/// A beat below this confidence is no beat (noise scores about 1.1, `tempo`'s tests).
const MIN_CONFIDENCE: f32 = 2.0;
/// How strongly the beats hold to the tempo.
const TIGHTNESS: f32 = 60.0;
/// The chromagram's range: below, a bin is wider than a semitone; above, it is mostly overtones.
const CHROMA_HZ: std::ops::RangeInclusive<f32> = 100.0..=2_000.0;
/// How many bins on each side a peak is compared with.
const NEAR: usize = 6;
/// What the score of "no chord" is: a flat spectrum matches any triad 0.5, a clean triad above 0.8.
const NO_CHORD: f32 = 0.6;
/// What changing chord costs, in frames' worth of score.
const CHANGE_COST: f32 = 0.8;
/// The chord index that means none.
pub const NONE: u8 = 24;
/// Stretches of the spectrum whose loudness tells one part of a song from another, and where each ends.
const BANDS: usize = 4;
const BAND_ENDS_HZ: [f32; BANDS] = [150.0, 800.0, 4_000.0, 20_000.0];

/// What was heard. Serialised for the app and for the store.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Insight {
    pub duration_ms: u32,
    /// With a clear beat only.
    pub bpm: Option<f32>,
    /// Where each beat falls.
    pub beats: Vec<u32>,
    /// Which of the first beats starts a bar.
    pub bar: u8,
    /// Beats in a bar; none in what was heard before 6.2, counted in fours.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub meter: Option<u8>,
    /// Where each bar starts.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub bars: Vec<u32>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub parts: Vec<Part>,
    /// 0–11 major on C…B, 12–23 minor.
    pub key: Option<u8>,
    /// The loudest moment of each of [`WAVE`] stretches of the song, 0–255.
    pub wave: Vec<u8>,
    /// Each chord's start and which it is: as [`Insight::key`], [`NONE`] for none, and from 25 on, by twelves from C,
    /// 7, maj7, m7, sus2, sus4, dim and aug.
    pub chords: Vec<(u32, u8)>,
    /// Where it starts to sound, and where what comes after is only its fading out.
    pub starts_ms: u32,
    pub ends_ms: u32,
    /// What it sounds like. None in what was heard before 6.1, which is why such a song is listened to again.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sound: Option<Sound>,
    /// How well it is recorded. None in what was heard before 6.2.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub quality: Option<Quality>,
    /// It was not listened to: this is what Spotify says of it.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub told: bool,
}

impl Insight {
    /// Whether it was listened to for all there is to hear now: what was before 6.2 had no bars nor parts.
    pub fn is_whole(&self) -> bool {
        self.sound.is_some() && self.meter.is_some() && !self.told
    }
}

/// [`crate::feel`], and what follows from it for a screen.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Sound {
    pub feel: Feel,
    /// 0 to 1, calm to lively and dark to bright.
    pub energy: f32,
    pub valence: f32,
    /// What one would say of it, of [`crate::feel::SAID`].
    pub words: Vec<String>,
}

impl From<Feel> for Sound {
    fn from(feel: Feel) -> Sound {
        let words = feel.words(4).into_iter().map(String::from).collect();
        Sound { energy: feel.energy(), valence: feel.valence(), words, feel }
    }
}

/// The notes and the bands of a frame.
type Heard = ([f32; 12], [f32; BANDS]);

/// How much is listened to at once: enough for starting threads to cost nothing.
const TOGETHER_S: usize = 10;

fn hear_frame(kernel: Kernel, samples: &[f32], classes: &[Option<(usize, f32)>], band_of: &[usize]) -> Heard {
    let power = dsp::power_spectrum(kernel, samples);
    let mut frame = [0f32; 12];
    // A note is a peak that stands over what is around it; a drum or a breath is everything at once, and with it counted
    // a song with a loud kit had no chords at all.
    for (k, class) in classes.iter().enumerate() {
        let Some((pitch, weight)) = class else { continue };
        if k < NEAR || k + NEAR >= power.len() || power[k] < power[k - 1] || power[k] < power[k + 1] {
            continue;
        }
        let around = power[k - NEAR..=k + NEAR].iter().sum::<f32>() - power[k - 1] - power[k] - power[k + 1];
        let stands = power[k].sqrt() - 2.0 * (around / (2 * NEAR - 2) as f32).sqrt();
        if stands > 0.0 {
            frame[*pitch] += stands * weight;
        }
    }
    let mut bands = [0f32; BANDS];
    for (p, band) in power.iter().zip(band_of) {
        if let Some(b) = bands.get_mut(*band) {
            *b += p;
        }
    }
    (frame, bands)
}

/// Fed with a song's PCM, then asked once. What it is fed is heard behind, by several cores, while whoever feeds it
/// decodes the next.
pub struct Listener {
    rate: u32,
    channels: usize,
    /// Samples not listened to yet, as they came.
    waiting: Vec<f32>,
    /// `None` only while [`Listener::behind`] has it.
    listening: Option<Box<Listening>>,
    behind: Option<std::thread::JoinHandle<Box<Listening>>>,
}

impl Listener {
    pub fn new(sample_rate: u32, channels: usize) -> Listener {
        let rate = sample_rate.max(8_000);
        Listener { rate, channels: channels.max(1), waiting: Vec::new(), listening: Some(Box::new(Listening::new(rate, channels.max(1)))), behind: None }
    }

    /// The next interleaved samples, -1..1.
    pub fn push(&mut self, samples: &[f32]) {
        self.waiting.extend_from_slice(samples);
        if self.waiting.len() < self.rate as usize * self.channels * TOGETHER_S {
            return;
        }
        let Some(mut listening) = self.back() else { return };
        let samples = std::mem::take(&mut self.waiting);
        if cores::to_spare() > 1 {
            self.behind = Some(std::thread::spawn(move || {
                listening.push(&samples);
                listening
            }));
        } else {
            listening.push(&samples);
            self.listening = Some(listening);
        }
    }

    /// Once it has heard all it was given; `None` if it broke down over it.
    fn back(&mut self) -> Option<Box<Listening>> {
        match self.behind.take() {
            Some(behind) => behind.join().ok(),
            None => self.listening.take(),
        }
    }

    /// Everything about the song; `None` with under six seconds of it. `meter`, when it is known how many beats a bar has.
    pub fn finish(mut self, meter: Option<u8>) -> Option<Insight> {
        let mut listening = self.back()?;
        listening.push(&self.waiting);
        listening.finish(meter)
    }
}

struct Listening {
    rate: u32,
    channels: usize,
    judge: Judge,
    tempo: Tempo,
    ear: Ear,
    kernel: Kernel,
    /// Mono samples the chromagram has not taken yet.
    pending: Vec<f32>,
    window: usize,
    /// Pitch class of each FFT bin and its weight; `None` outside [`CHROMA_HZ`].
    classes: Vec<Option<(usize, f32)>>,
    chroma: Vec<[f32; 12]>,
    /// Which of [`BAND_ENDS_HZ`] each FFT bin is in, and how loud each was with every frame of the chromagram.
    band_of: Vec<usize>,
    bands: Vec<[f32; BANDS]>,
    /// (peak, sum of squares, samples) of each [`LEVEL_MS`].
    levels: Vec<(f32, f32)>,
    level: (f32, f32, usize),
    frames: u64,
}

impl Listening {
    fn new(rate: u32, channels: usize) -> Listening {
        // About 0.18 s, so that a bin is narrower than a semitone from 100 Hz up.
        let window = ((rate as f32 * 0.17) as usize).next_power_of_two();
        let bin = rate as f32 / window as f32;
        let classes = (0..window / 2)
            .map(|k| {
                let hz = k as f32 * bin;
                CHROMA_HZ.contains(&hz).then(|| {
                    let midi = 69.0 + 12.0 * (hz / 440.0).log2();
                    let near = midi.round();
                    ((near as i32).rem_euclid(12) as usize, 1.0 - 2.0 * (midi - near).abs())
                })
            })
            .collect();
        Listening {
            rate,
            channels,
            judge: Judge::new(rate, channels),
            tempo: Tempo::new(rate),
            ear: Ear::new(rate),
            kernel: Kernel::best(),
            pending: Vec::new(),
            window,
            classes,
            chroma: Vec::new(),
            band_of: (0..window / 2).map(|k| BAND_ENDS_HZ.iter().position(|end| (k as f32 * bin) < *end).unwrap_or(BANDS)).collect(),
            bands: Vec::new(),
            levels: Vec::new(),
            level: (0.0, 0.0, 0),
            frames: 0,
        }
    }

    /// The next interleaved samples, some seconds of them: its beat, how it sounds, how well it is recorded and its
    /// notes, each by itself and the last in several stretches.
    fn push(&mut self, samples: &[f32]) {
        let ch = self.channels as f32;
        let mono: Vec<f32> = samples.chunks_exact(self.channels).map(|f| f.iter().sum::<f32>() / ch).collect();
        let mono = mono.as_slice();
        self.frames += mono.len() as u64;
        let step = self.rate as usize * LEVEL_MS / 1000;
        for &x in mono {
            self.level = (self.level.0.max(x.abs()), self.level.1 + x * x, self.level.2 + 1);
            if self.level.2 >= step {
                self.levels.push((self.level.0, self.level.1 / step as f32));
                self.level = (0.0, 0.0, 0);
            }
        }
        self.pending.extend_from_slice(mono);
        let step = self.window / 2;
        let ready = if self.pending.len() < self.window { 0 } else { (self.pending.len() - self.window) / step + 1 };
        let (tempo, ear, judge) = (&mut self.tempo, &mut self.ear, &mut self.judge);
        let (kernel, window, pending, classes, band_of) = (self.kernel, self.window, &self.pending, &self.classes, &self.band_of);
        let spare = cores::to_spare();
        let frames: Vec<usize> = (0..ready).collect();
        let stretches: Vec<&[usize]> = frames.chunks(ready.div_ceil(spare).max(1)).collect();
        let hear = |some: &&[usize]| -> Vec<Heard> {
            some.iter().map(|i| hear_frame(kernel, &pending[i * step..i * step + window], classes, band_of)).collect()
        };
        let heard = std::thread::scope(|s| {
            if spare > 1 {
                s.spawn(|| tempo.push(mono));
                s.spawn(|| ear.push(mono));
                s.spawn(|| judge.push(samples));
            } else {
                tempo.push(mono);
                ear.push(mono);
                judge.push(samples);
            }
            cores::each(&stretches, spare.saturating_sub(3), hear)
        });
        for (frame, bands) in heard.into_iter().flatten() {
            self.chroma.push(frame);
            self.bands.push(bands);
        }
        self.pending.drain(..ready * step);
    }

    fn duration_ms(&self) -> u32 {
        (self.frames * 1000 / u64::from(self.rate)) as u32
    }

    /// See [`Listener::finish`].
    fn finish(self, meter: Option<u8>) -> Option<Insight> {
        let duration_ms = self.duration_ms();
        if duration_ms < 6_000 {
            return None;
        }
        let (starts_ms, ends_ms) = self.sounding(duration_ms);
        let chords = self.chords();
        let tempo = self.tempo.estimate().filter(|e| e.confidence >= MIN_CONFIDENCE);
        let beats = tempo.map(|t| track_beats(&self.tempo, t.bpm)).unwrap_or_default();
        // The beats say the tempo better than the autocorrelation that led to them.
        let bpm = tempo.map(|t| steady_bpm(&beats).unwrap_or(t.bpm));
        // What makes a beat the first of its bar: that it is struck, and that the harmony changes there.
        let notes: Vec<[f32; 12]> = beats
            .iter()
            .enumerate()
            .map(|(i, b)| self.notes(b.0, beats.get(i + 1).map_or(duration_ms, |n| n.0)))
            .collect();
        let struck = beats.iter().map(|b| b.1).sum::<f32>() / beats.len().max(1) as f32;
        let accents: Vec<f32> = (0..beats.len())
            .map(|i| {
                let moved = if i == 0 { 0.0 } else { 1.0 - notes[i].iter().zip(&notes[i - 1]).map(|(a, b)| a * b).sum::<f32>() };
                (beats[i].1 / struck.max(1e-6)).min(3.0) + moved * 6.0
            })
            .collect();
        let (meter, first) = count_bars(&accents, meter);
        let bars: Vec<u32> = first.iter().map(|i| beats[*i].0).collect();
        let parts = self.parts(&bars, duration_ms);
        let mut sum = [0f32; 12];
        for frame in &self.chroma {
            // Each moment counts the same, however loud.
            let top = frame.iter().cloned().fold(0.0, f32::max);
            if top > 1e-4 {
                sum.iter_mut().zip(frame).for_each(|(s, v)| *s += v / top);
            }
        }
        Some(Insight {
            duration_ms,
            bpm,
            beats: beats.iter().map(|b| b.0).collect(),
            bar: first.first().map_or(0, |i| *i as u8),
            meter: Some(meter),
            bars,
            parts,
            told: false,
            key: tonal::key_of(&sum).filter(|(_, sure)| *sure > 0.3).map(|(key, _)| key as u8),
            wave: self.wave(),
            chords,
            starts_ms,
            ends_ms,
            sound: self.ear.feel().map(Sound::from),
            quality: Some(self.judge.finish()),
        })
    }

    fn wave(&self) -> Vec<u8> {
        let n = self.levels.len();
        if n == 0 {
            return Vec::new();
        }
        let peaks: Vec<f32> = (0..WAVE)
            .map(|i| {
                let from = i * n / WAVE;
                let to = ((i + 1) * n / WAVE).max(from + 1).min(n);
                // The mean of the loud moments rather than the one peak: a mastered song peaks everywhere.
                let slice = &self.levels[from.min(n - 1)..to];
                (slice.iter().map(|l| l.1).sum::<f32>() / slice.len() as f32).sqrt()
            })
            .collect();
        let top = peaks.iter().cloned().fold(0.0, f32::max);
        peaks.iter().map(|p| if top > 0.0 { (p / top * 255.0).round() as u8 } else { 0 }).collect()
    }

    /// Where the song starts to sound and where its body ends.
    fn sounding(&self, duration_ms: u32) -> (u32, u32) {
        let mut sorted: Vec<f32> = self.levels.iter().map(|l| l.1).collect();
        if sorted.is_empty() {
            return (0, duration_ms);
        }
        sorted.sort_by(f32::total_cmp);
        let usual = sorted[sorted.len() * 3 / 4];
        // Squares: 1e-3 is 30 dB under the usual level, 0.06 about 12.
        let first = self.levels.iter().position(|l| l.1 > usual * 1e-3).unwrap_or(0);
        // A second at a time, so one last cymbal does not hold the end.
        let second = 1000 / LEVEL_MS;
        let last = self
            .levels
            .chunks(second)
            .rposition(|c| c.iter().map(|l| l.1).sum::<f32>() / c.len() as f32 > usual * 0.06)
            .map_or(self.levels.len(), |i| ((i + 1) * second).min(self.levels.len()));
        ((first * LEVEL_MS) as u32, ((last * LEVEL_MS) as u32).min(duration_ms))
    }

    /// The middle of the frames of the chromagram, in milliseconds each.
    fn hop_ms(&self) -> f64 {
        self.window as f64 / 2.0 * 1000.0 / f64::from(self.rate)
    }

    fn chords(&self) -> Vec<(u32, u8)> {
        let hop_ms = self.hop_ms();
        let mut out: Vec<(u32, u8)> = Vec::new();
        for (i, chord) in chords_of(&self.chroma).into_iter().enumerate() {
            if out.last().is_none_or(|(_, last)| *last != chord) {
                // A frame hears from its start to two hops later: what is new in it began about its middle.
                let at = if i == 0 { 0.0 } else { (i as f64 + 0.5) * hop_ms };
                out.push((at as u32, chord));
            }
        }
        out
    }

    /// The notes sounding from one moment to the next, each moment counting the same however loud.
    fn notes(&self, from_ms: u32, to_ms: u32) -> [f32; 12] {
        let hop = self.hop_ms();
        let from = ((f64::from(from_ms) / hop) as usize).min(self.chroma.len());
        let to = ((f64::from(to_ms) / hop) as usize).clamp(from, self.chroma.len());
        let mut sum = [0f32; 12];
        for frame in &self.chroma[from..to] {
            sum.iter_mut().zip(frame).for_each(|(s, x)| *s += x);
        }
        let size = sum.iter().map(|x| x * x).sum::<f32>().sqrt().max(1e-9);
        sum.map(|x| x / size)
    }

    fn parts(&self, bars: &[u32], duration_ms: u32) -> Vec<Part> {
        // Without a beat, every two seconds are a bar.
        let every: Vec<u32> = if bars.len() >= 8 { bars.to_vec() } else { (0..duration_ms / 2_000).map(|i| i * 2_000).collect() };
        let hop = self.hop_ms();
        let bars: Vec<Bar> = every
            .iter()
            .enumerate()
            .map(|(i, &start_ms)| {
                let end = every.get(i + 1).copied().unwrap_or(duration_ms).max(start_ms + 1);
                let mut sound = self.notes(start_ms, end).to_vec();
                let from = ((f64::from(start_ms) / hop) as usize).min(self.bands.len());
                let to = ((f64::from(end) / hop) as usize).clamp(from, self.bands.len());
                for band in 0..BANDS {
                    let mean = self.bands[from..to].iter().map(|b| b[band]).sum::<f32>() / (to - from).max(1) as f32;
                    sound.push((mean + 1e-9).log10());
                }
                let levels = &self.levels[(start_ms as usize / LEVEL_MS).min(self.levels.len())..(end as usize / LEVEL_MS).min(self.levels.len())];
                let power = levels.iter().map(|l| l.1).sum::<f32>() / levels.len().max(1) as f32;
                Bar { start_ms, sound, loud: 10.0 * (power + 1e-6).log10() }
            })
            .collect();
        structure::parts(&bars, None)
    }
}

/// How the chord of each number is built: semitones over its root, and what it costs to say it rather than a plain
/// triad, which is what most songs are made of; more with four notes, which any noise has more of.
const SHAPES: [(&[usize], f32); 9] = [
    (&[0, 4, 7], 0.0),
    (&[0, 3, 7], 0.0),
    (&[0, 4, 7, 10], 0.07),
    (&[0, 4, 7, 11], 0.07),
    (&[0, 3, 7, 10], 0.07),
    (&[0, 2, 7], 0.05),
    (&[0, 5, 7], 0.05),
    (&[0, 3, 6], 0.03),
    (&[0, 4, 8], 0.05),
];
const CHORDS: usize = SHAPES.len() * 12 + 1;

/// The chord sounding in each frame, by its number ([`Insight::chords`]).
fn chords_of(frames: &[[f32; 12]]) -> Vec<u8> {
    let loudest = frames.iter().map(|f| f.iter().sum::<f32>()).fold(0.0, f32::max);
    // Viterbi: staying is free, changing costs the same whichever chord it is to.
    let mut best = [0f32; CHORDS];
    let mut from: Vec<[u8; CHORDS]> = Vec::with_capacity(frames.len());
    for frame in frames {
        let (top, top_score) = best.iter().copied().enumerate().fold((0, f32::MIN), |a, b| if b.1 > a.1 { b } else { a });
        let norm = frame.iter().map(|x| x * x).sum::<f32>().sqrt();
        let silent = frame.iter().sum::<f32>() < loudest * 0.01 || norm <= 0.0;
        let mut back = [0u8; CHORDS];
        let mut next = [0f32; CHORDS];
        for chord in 0..CHORDS {
            let fits = if chord == usize::from(NONE) {
                if silent { 1.0 } else { NO_CHORD }
            } else if silent {
                0.0
            } else {
                // None is in the middle, where it was when there were only triads.
                let place = if chord > usize::from(NONE) { chord - 1 } else { chord };
                let (shape, costs) = SHAPES[place / 12];
                let sum: f32 = shape.iter().map(|s| frame[(place % 12 + s) % 12]).sum();
                sum / (norm * (shape.len() as f32).sqrt()) - costs
            };
            let (prev, score) = if best[chord] >= top_score - CHANGE_COST { (chord, best[chord]) } else { (top, top_score - CHANGE_COST) };
            back[chord] = prev as u8;
            next[chord] = score + fits;
        }
        best = next;
        from.push(back);
    }
    let mut state = best.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1)).map_or(usize::from(NONE), |(i, _)| i);
    let mut path = vec![0u8; frames.len()];
    for i in (0..frames.len()).rev() {
        path[i] = state as u8;
        state = usize::from(from[i][state]);
    }
    path
}

/// The chords of a song told in moments, each with when it starts, its notes and how loud it is.
pub(crate) fn chords_at(moments: &[(u32, [f32; 12], f32)], duration_ms: u32) -> Vec<(u32, u8)> {
    /// As often as [`Listener`] looks.
    const EVERY_MS: u32 = 93;
    let mut at = 0;
    let frames: Vec<[f32; 12]> = (0..if moments.is_empty() { 0 } else { duration_ms / EVERY_MS })
        .map(|i| {
            while moments.get(at + 1).is_some_and(|m| m.0 <= i * EVERY_MS) {
                at += 1;
            }
            // Their loudest note is always 1 there, which would make a chord of any noise.
            moments[at].1.map(|x| x * x * moments[at].2)
        })
        .collect();
    let mut out: Vec<(u32, u8)> = Vec::new();
    for (i, chord) in chords_of(&frames).into_iter().enumerate() {
        if out.last().is_none_or(|(_, last)| *last != chord) {
            out.push((i as u32 * EVERY_MS, chord));
        }
    }
    out
}

/// How many beats a bar has, three or four, and where each bar starts. `accents` is how much each beat stands out.
/// The accents repeat with the bar; and a song that drops or adds a beat is followed, because the bars are counted
/// along it and not from its start.
fn count_bars(accents: &[f32], known: Option<u8>) -> (u8, Vec<usize>) {
    if accents.len() < 12 {
        let meter = known.unwrap_or(4).max(1);
        return (meter, (0..accents.len()).step_by(usize::from(meter)).collect());
    }
    let mean = accents.iter().sum::<f32>() / accents.len() as f32;
    let spread = (accents.iter().map(|x| (x - mean).powi(2)).sum::<f32>() / accents.len() as f32).sqrt().max(1e-6);
    // One crash is not to weigh as much as a whole verse.
    let accents: Vec<f32> = accents.iter().map(|x| ((x - mean) / spread).clamp(-2.0, 2.0)).collect();
    let again = |every: usize| {
        let pairs = accents.len().saturating_sub(every);
        accents.iter().zip(&accents[every..]).map(|(a, b)| a * b).sum::<f32>() / pairs.max(1) as f32
    };
    let (threes, fours) = (again(3) + again(6), again(4) + again(8));
    let meter = known.map_or(if threes > fours + 0.1 { 3 } else { 4 }, |m| usize::from(m).clamp(2, 7));
    // Viterbi over which beat of the bar each one is; to lose count costs.
    const LOST: f32 = 6.0;
    let gain = |phase: usize, x: f32| if phase == 0 { x } else { -x / (meter - 1) as f32 };
    let mut best = vec![0f32; meter];
    let mut from: Vec<Vec<usize>> = Vec::with_capacity(accents.len());
    for x in &accents {
        let (top, top_score) = best.iter().copied().enumerate().fold((0, f32::MIN), |a, b| if b.1 > a.1 { b } else { a });
        let (mut back, mut next) = (vec![0; meter], vec![0.0; meter]);
        for phase in 0..meter {
            let counted = (phase + meter - 1) % meter;
            let (prev, score) = if best[counted] >= top_score - LOST { (counted, best[counted]) } else { (top, top_score - LOST) };
            back[phase] = prev;
            next[phase] = score + gain(phase, *x);
        }
        best = next;
        from.push(back);
    }
    let mut phase = best.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1)).map_or(0, |(i, _)| i);
    let mut bars = Vec::new();
    for i in (0..accents.len()).rev() {
        if phase == 0 {
            bars.push(i);
        }
        phase = from[i][phase];
    }
    bars.reverse();
    (meter as u8, bars)
}

/// Each beat's time and how strong the onset there is.
fn track_beats(tempo: &Tempo, bpm: f32) -> Vec<(u32, f32)> {
    let (mut onsets, fps) = tempo.onset_curve();
    let n = onsets.len();
    let mean = onsets.iter().sum::<f32>() / n.max(1) as f32;
    let spread = (onsets.iter().map(|x| (x - mean).powi(2)).sum::<f32>() / n.max(1) as f32).sqrt();
    if spread <= 0.0 {
        return Vec::new();
    }
    onsets.iter_mut().for_each(|x| *x /= spread);
    let period = 60.0 / bpm * fps;
    let (near, far) = ((period / 2.0).round().max(1.0) as usize, (period * 2.0).round() as usize);
    let cost: Vec<f32> = (near..=far).map(|lag| -TIGHTNESS * (lag as f32 / period).ln().powi(2)).collect();
    let mut score = onsets.clone();
    let mut back = vec![usize::MAX; n];
    for i in near..n {
        let mut top = (0.0f32, usize::MAX);
        for (c, lag) in cost.iter().zip(near..=far) {
            if lag > i {
                break;
            }
            let s = score[i - lag] + c;
            if s > top.0 {
                top = (s, i - lag);
            }
        }
        score[i] += top.0;
        back[i] = top.1;
    }
    // The last beat is the best-scored of the last two periods.
    let tail = n.saturating_sub(far);
    let mut at = (tail..n).max_by(|&a, &b| score[a].total_cmp(&score[b])).unwrap_or(usize::MAX);
    let mut beats = Vec::new();
    while at != usize::MAX {
        beats.push((tempo.onset_ms(at), onsets[at]));
        at = back[at];
    }
    beats.reverse();
    beats
}

/// The tempo the beats keep: the slope of their times, over the stretch where they are regular.
fn steady_bpm(beats: &[(u32, f32)]) -> Option<f32> {
    let mut gaps: Vec<f32> = beats.windows(2).map(|w| (w[1].0 - w[0].0) as f32).collect();
    if gaps.len() < 8 {
        return None;
    }
    gaps.sort_by(f32::total_cmp);
    let middle = gaps[gaps.len() / 2];
    // The mean of those near the median: the median alone is a whole number of analysis hops.
    let regular: Vec<f32> = gaps.into_iter().filter(|g| (g - middle).abs() < middle * 0.06).collect();
    let mean = regular.iter().sum::<f32>() / regular.len() as f32;
    (mean > 0.0).then(|| (600_000.0 / mean).round() / 10.0)
}

/// What a song's files are called by: an id is no file name, and a local one says where the file is.
pub(crate) fn hash_of(track_id: &str) -> String {
    use sha2::Digest;
    sha2::Sha256::digest(track_id.as_bytes())[..12].iter().map(|b| format!("{b:02x}")).collect()
}

fn key_of(track_id: &str) -> String {
    format!("insight.{}", hash_of(track_id))
}

pub(crate) fn told_key(track_id: &str) -> String {
    format!("told.{}", hash_of(track_id))
}

/// How many beats a bar of the song has by what Spotify says, if it was asked: it has heard more waltzes.
pub async fn told_meter<E: Env>(track_id: &str) -> Option<u8> {
    storage::get_json::<E, Insight>(&told_key(track_id)).await.ok().flatten()?.meter
}

/// What was heard of `track_id`, when it has been listened to.
pub async fn known<E: Env>(track_id: &str) -> Option<Insight> {
    storage::get_json::<E, Insight>(&key_of(track_id)).await.ok().flatten()
}

pub async fn keep<E: Env>(track_id: &str, heard: &Insight) -> Result<(), EnvError> {
    crate::memory::give_back_soon();
    storage::set_json::<E, Insight>(&key_of(track_id), Some(heard)).await
}

/// A song as Android decodes it: listened to and its loudness measured in the same pass.
pub struct Hearing {
    pub meter: crate::audio::loudness::Meter,
    pub listener: Listener,
}

impl Hearing {
    pub fn new(sample_rate: u32, channels: usize) -> Hearing {
        Hearing { meter: crate::audio::loudness::Meter::new(sample_rate, channels), listener: Listener::new(sample_rate, channels) }
    }

    pub fn push(&mut self, samples: &[f32]) {
        self.meter.push(samples);
        self.listener.push(samples);
    }
}

/// How to go from one song to the next as a DJ would.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Mix {
    /// Where in the song that ends the mix starts.
    pub out_ms: u32,
    /// Where in the next one it comes in.
    pub in_ms: u32,
    /// How long both sound.
    pub length_ms: u32,
    /// How much faster the one that ends plays meanwhile, for its beats to fall on the other's; 1 when they
    /// are not matched.
    pub rate: f32,
    /// In which way; the usual one when it does not say.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub how: Option<crate::transition::Recipe>,
}

/// Beats a matched mix lasts: four bars.
const MIX_BEATS: usize = 16;
/// The most a song is sped up or slowed down to match.
const MAX_STRETCH: f32 = 0.08;
/// A mix without a common beat is short: two rhythms at once.
const PLAIN_MIX_MS: u32 = 4_000;

/// How much of a song may go unheard for a better place to leave it, or to come into the next one.
const GIVE_UP_MS: u32 = 40_000;

/// Whether somebody sings in most of a stretch, where that is known.
pub type Sings<'a> = &'a dyn Fn(u32, u32) -> Option<bool>;

/// `None` when either is too short to give up any of itself. [`Sings`] of each keep two voices from sounding at once.
pub fn mix(out: &Insight, into: &Insight, sings: [Sings; 2]) -> Option<Mix> {
    if out.duration_ms < 40_000 || into.duration_ms < 40_000 {
        return None;
    }
    matched(out, into, sings).or_else(|| {
        let length_ms = PLAIN_MIX_MS;
        Some(Mix { out_ms: out.ends_ms.checked_sub(length_ms)?, in_ms: into.starts_ms, length_ms, rate: 1.0, how: None })
    })
}

fn matched(out: &Insight, into: &Insight, sings: [Sings; 2]) -> Option<Mix> {
    // A song at 70 and one at 140 share a beat.
    let ratio = into.bpm? / out.bpm?;
    let (fold, rate) = [1.0f32, 2.0, 0.5].into_iter().map(|f| (f, ratio * f)).find(|(_, r)| (r - 1.0).abs() <= MAX_STRETCH)?;
    // How many of the outgoing song's beats go in the mix, and how long they last as it is played.
    let beats = if fold == 0.5 { MIX_BEATS / 2 } else { MIX_BEATS };
    let counted = |s: &Insight| usize::from(s.meter.unwrap_or(4)).max(1);
    // A waltz over a march falls together once every twelve beats.
    if counted(out) != counted(into) {
        return None;
    }
    let bars = |s: &Insight| -> Vec<u32> {
        if !s.bars.is_empty() {
            return s.bars.clone();
        }
        s.beats.iter().skip(usize::from(s.bar)).step_by(4).copied().collect()
    };
    // Whole bars, the four of a song in four being the four of one in three.
    let beats = beats / 4 * counted(out);
    let firsts = bars(out);
    let last = out.beats.partition_point(|b| *b <= out.ends_ms).checked_sub(1)?;
    let latest = (0..=last.checked_sub(beats)?).rev().find(|i| firsts.binary_search(&out.beats[*i]).is_ok())?;
    let first = bars(into).into_iter().find(|b| *b >= into.starts_ms)?;
    // A song that takes its time to have a beat is let in from its start instead.
    if first > into.starts_ms + 15_000 {
        return None;
    }
    // Never more than an eighth of a song is given up.
    let give_up = |s: &Insight| GIVE_UP_MS.min(s.duration_ms / 8);
    let starts_a_part = |s: &Insight, at: u32| s.parts.iter().skip(1).any(|p| p.start_ms.abs_diff(at) < 400);
    let outs = (0..=latest).rev().filter(|i| firsts.binary_search(&out.beats[*i]).is_ok()).map(|i| (out.beats[i], ((out.beats[i + beats] - out.beats[i]) as f32 / rate) as u32));
    let outs = outs.take_while(|(at, _)| *at + give_up(out) >= out.beats[latest]);
    let ins: Vec<u32> = bars(into).into_iter().filter(|b| (first..=first + give_up(into)).contains(b)).collect();
    // As late as it can be and from the start, unless leaving at a part's end, letting the next one's enter as the mix
    // ends, or not having two people sing at once is worth what is lost.
    let mut best: Option<(f32, Mix)> = None;
    for (out_ms, length_ms) in outs {
        for &in_ms in &ins {
            let lost = (out.beats[latest] - out_ms) + (in_ms - first);
            let mut worth = -(lost as f32) / 20_000.0;
            if starts_a_part(out, out_ms) {
                worth += 1.0;
            }
            if starts_a_part(into, in_ms + length_ms) {
                worth += 1.0;
            }
            let both = (sings[0])(out_ms, out_ms + (length_ms as f32 * rate) as u32).zip((sings[1])(in_ms, in_ms + length_ms));
            if both == Some((true, true)) {
                worth -= 2.5;
            }
            if best.as_ref().is_none_or(|b| worth > b.0) {
                best = Some((worth, Mix { out_ms, in_ms, length_ms, rate, how: None }));
            }
        }
    }
    best.map(|b| b.1).filter(|m| (2_000..=16_000).contains(&m.length_ms))
}

/// How well one key follows another, 0–1: the same, its relative and its neighbours on the circle of fifths
/// go together; the rest clash more the further round they are.
pub fn harmony(a: u8, b: u8) -> f32 {
    // Where a key is on the circle, a minor one with its relative major.
    let place = |k: u8| -> i32 { (if k < 12 { i32::from(k) } else { i32::from(k) - 12 + 3 } * 7).rem_euclid(12) };
    let apart = (place(a) - place(b)).rem_euclid(12);
    let apart = apart.min(12 - apart);
    match (apart, (a < 12) == (b < 12)) {
        (0, true) => 1.0,
        (0, false) | (1, true) => 0.9,
        (1, false) | (2, true) => 0.6,
        (n, _) => (0.5 - n as f32 * 0.08).max(0.0),
    }
}

/// How well `b` follows `a`, 0–1: by key and by tempo, a song at half or twice the beat counting as the same.
pub fn follows(a: &Insight, b: &Insight) -> f32 {
    let keys = a.key.zip(b.key).map_or(0.5, |(x, y)| harmony(x, y));
    let tempos = a.bpm.zip(b.bpm).map_or(0.3, |(x, y)| {
        let off = [1.0f32, 2.0, 0.5].iter().map(|f| (y * f / x).ln().abs()).fold(f32::MAX, f32::min);
        (1.0 - off * 4.0).max(0.0)
    });
    (keys + tempos * 1.2) / 2.2
}

/// The order that flows best from the first song on: each next one the closest in key, tempo and how loud it
/// starts. Answers the indices; the songs nobody has listened to keep their places at the end, in order.
pub fn flowing_order(songs: &[Option<Insight>]) -> Vec<usize> {
    let mut left: Vec<usize> = (0..songs.len()).filter(|i| songs[*i].is_some()).collect();
    let mut order = Vec::with_capacity(songs.len());
    if !left.is_empty() {
        order.push(left.remove(0));
    }
    while !left.is_empty() {
        let last = songs[order[order.len() - 1]].as_ref();
        let score = |i: usize| -> f32 {
            last.zip(songs[i].as_ref()).map_or(0.0, |(a, b)| follows(a, b))
        };
        let best = left.iter().enumerate().fold((0, f32::MIN), |top, (at, &i)| if score(i) > top.1 { (at, score(i)) } else { top }).0;
        order.push(left.remove(best));
    }
    order.extend((0..songs.len()).filter(|i| songs[*i].is_none()));
    order
}

/// Listens to a whole file, keeping nothing; `None` when it cannot be read or is too short.
#[cfg(feature = "engine")]
pub fn hear_file(path: &str) -> Option<Insight> {
    use crate::engine::{decode::Decoder, source};
    let (source, hint) = source::open::<crate::env::android::AndroidEnv>(path).ok()?;
    let mut decoder = Decoder::open(source, hint.as_deref()).ok()?;
    let mut listener: Option<Listener> = None;
    while let Ok(Some(block)) = decoder.next_block() {
        listener.get_or_insert_with(|| Listener::new(block.sample_rate, block.channels)).push(&block.samples);
    }
    listener?.finish(None)
}

#[cfg(test)]
mod tests {
    use super::*;

    const RATE: u32 = 44_100;

    /// Four chords, one a bar, over a kick on each beat with the bar's first louder; `lead` ms of silence first.
    fn song(bpm: f32, chords: &[u8], seconds: f32, lead: f32) -> Vec<f32> {
        let beat = 60.0 / bpm;
        (0..(seconds * RATE as f32) as usize)
            .map(|i| {
                let t = i as f32 / RATE as f32 - lead / 1000.0;
                if t < 0.0 {
                    return 0.0;
                }
                let n = (t / beat) as usize;
                let phase = t - n as f32 * beat;
                let kick = (std::f32::consts::TAU * 55.0 * phase).sin() * (-phase * 40.0).exp() * if n.is_multiple_of(4) { 0.6 } else { 0.35 };
                let chord = chords[(n / 4) % chords.len()];
                let third = if chord < 12 { 4 } else { 3 };
                let notes: f32 = [0, third, 7]
                    .iter()
                    .map(|s| 440.0 * 2f32.powf((60.0 + f32::from(chord % 12) + *s as f32 - 69.0) / 12.0))
                    .map(|hz| (1..4).map(|h| (std::f32::consts::TAU * hz * h as f32 * t).sin() / (h * h) as f32).sum::<f32>())
                    .sum();
                kick + notes * 0.08
            })
            .collect()
    }

    fn heard(samples: &[f32]) -> Insight {
        let mut l = Listener::new(RATE, 2);
        let stereo: Vec<f32> = samples.iter().flat_map(|x| [*x, *x]).collect();
        stereo.chunks(4_098).for_each(|c| l.push(c));
        l.finish(None).expect("long enough")
    }

    #[test]
    fn a_bar_has_the_beats_its_accents_say() {
        let accents = |every: usize, n: usize| -> Vec<f32> { (0..n).map(|i| if i % every == 1 { 1.0 } else { 0.4 + (i * 7 % 5) as f32 * 0.05 }).collect() };
        assert_eq!(count_bars(&accents(3, 90), None).0, 3);
        let (meter, bars) = count_bars(&accents(4, 90), None);
        assert_eq!((meter, &bars[..3]), (4, &[1, 5, 9][..]));
        // A beat too many halfway: the count goes on from there.
        let mut late = accents(4, 40);
        late.push(0.4);
        late.extend(accents(4, 40));
        let (_, bars) = count_bars(&late, None);
        assert!(bars.contains(&37) && bars.contains(&42) && bars.contains(&78), "{bars:?}");
        assert_eq!(count_bars(&accents(4, 90), Some(3)).0, 3);
    }

    #[test]
    fn a_seventh_is_told_from_a_triad() {
        let frame = |notes: &[usize]| std::array::from_fn(|n| if notes.contains(&n) { 1.0 } else { 0.05 });
        let named = |notes: &[usize]| chords_of(&[frame(notes); 12])[6];
        assert_eq!(named(&[0, 4, 7]), 0);
        assert_eq!(named(&[7, 11, 2, 5]), 25 + 7);
        assert_eq!(named(&[9, 0, 4, 7]), 25 + 2 * 12 + 9);
        assert_eq!(named(&[11, 2, 5]), 25 + 5 * 12 + 11);
    }

    #[test]
    fn the_beats_fall_where_the_drum_does() {
        for bpm in [96.0f32, 120.0, 128.5] {
            let s = heard(&song(bpm, &[0, 7, 21, 5], 60.0, 500.0));
            assert!((s.bpm.unwrap() - bpm).abs() < 0.4, "{bpm} read as {:?}", s.bpm);
            let beat = 60_000.0 / bpm;
            // Away from the ends, where there is a beat on either side to hold to.
            for b in s.beats.iter().filter(|b| (2_000..58_000).contains(*b)) {
                let off = (*b as f32 - 500.0).rem_euclid(beat);
                let off = off.min(beat - off);
                assert!(off < 25.0, "{bpm}: a beat at {b} is {off} ms off");
            }
            let first = s.beats[usize::from(s.bar)] as f32 - 500.0;
            let bar = (first / beat).round() as i32;
            assert_eq!(bar.rem_euclid(4), 0, "{bpm}: the bar starts at beat {bar}");
        }
    }

    #[test]
    fn the_key_and_the_chords_are_named() {
        // C, G, Am, F: C major.
        let s = heard(&song(120.0, &[0, 7, 21, 5], 32.0, 0.0));
        assert_eq!(s.key, Some(0));
        let named: Vec<u8> = s.chords.iter().map(|c| c.1).filter(|c| *c != NONE).collect();
        assert_eq!(&named[..8], &[0, 7, 21, 5, 0, 7, 21, 5]);
        for (i, (at, _)) in s.chords.iter().filter(|c| c.1 != NONE).enumerate() {
            assert!((*at as i32 - i as i32 * 2_000).abs() < 200, "chord {i} at {at}");
        }
    }

    #[test]
    fn silence_and_a_fade_out_are_not_the_body() {
        let mut samples = song(120.0, &[0, 5], 60.0, 1_500.0);
        let n = samples.len();
        let fade = 12 * RATE as usize;
        for (i, x) in samples[n - fade..].iter_mut().enumerate() {
            *x *= (1.0 - i as f32 / fade as f32).powi(3);
        }
        let s = heard(&samples);
        assert!((1_400..1_700).contains(&s.starts_ms), "starts at {}", s.starts_ms);
        assert!((49_000..57_000).contains(&s.ends_ms), "ends at {}", s.ends_ms);
        assert_eq!(s.wave.len(), WAVE);
        assert!(s.wave[WAVE / 2] > 150 && s.wave[WAVE - 1] < 20 && s.wave[0] < 20);
    }

    #[test]
    fn noise_has_no_beat_and_little_has_no_answer() {
        let mut seed = 7u32;
        let noise: Vec<f32> = (0..RATE * 20)
            .map(|_| {
                seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12345);
                ((seed >> 16) as f32 / 32_768.0 - 1.0) * 0.3
            })
            .collect();
        let s = heard(&noise);
        assert_eq!((s.bpm, s.beats.len()), (None, 0));
        assert!(s.chords.iter().all(|c| c.1 == NONE), "{:?}", s.chords);
        let mut short = Listener::new(RATE, 1);
        short.push(&noise[..RATE as usize * 3]);
        assert_eq!(short.finish(None), None);
    }

    fn mix(out: &Insight, into: &Insight) -> Option<Mix> {
        super::mix(out, into, [&|_, _| None, &|_, _| None])
    }

    #[test]
    fn a_mix_leaves_where_a_part_ends_and_never_has_two_voices() {
        use crate::structure::{Kind, Part};
        let part = |start_ms, kind| Part { start_ms, kind, group: 0 };
        let mut a = made(Some(120.0), 0, 0);
        let b = made(Some(120.0), 0, 0);
        let plain = mix(&a, &b).unwrap();
        // The outro starts four bars before where it would have left.
        a.parts = vec![part(0, Kind::Intro), part(plain.out_ms - 8_000, Kind::Outro)];
        assert_eq!(mix(&a, &b).unwrap().out_ms, plain.out_ms - 8_000);
        // The next song's verse comes in just as the mix ends.
        let mut c = made(Some(120.0), 0, 0);
        c.parts = vec![part(0, Kind::Intro), part(16_000, Kind::Verse)];
        let m = mix(&a, &c).unwrap();
        assert_eq!(m.in_ms + m.length_ms, 16_000);
        // Somebody sings to the end of one and from the start of the other: one of the two waits.
        a.parts.clear();
        let ends = |from: u32, to: u32| Some(from.max(plain.out_ms - 12_000) < to.min(200_000));
        let begins = |from: u32, _: u32| Some(from < 60_000);
        let m = super::mix(&a, &b, [&ends, &begins]).unwrap();
        assert!(m.out_ms + m.length_ms <= plain.out_ms - 12_000, "{m:?}");
    }

    fn made(bpm: Option<f32>, bar: u8, key: u8) -> Insight {
        let beats = bpm.map(|b| (0..(180_000.0 * b / 60_000.0) as u32).map(|i| (i as f32 * 60_000.0 / b) as u32).collect()).unwrap_or_default();
        Insight { duration_ms: 180_000, bpm, beats, bar, key: Some(key), starts_ms: 300, ends_ms: 170_000, ..Default::default() }
    }

    #[test]
    fn a_mix_starts_on_both_songs_bars_and_matches_their_beats() {
        let (a, b) = (made(Some(120.0), 1, 0), made(Some(126.0), 2, 0));
        let m = mix(&a, &b).unwrap();
        assert!((m.rate - 1.05).abs() < 1e-3);
        assert_eq!((m.out_ms / 500) % 4, 1);
        assert!(m.out_ms + 8_000 <= a.ends_ms && m.out_ms + 10_500 > a.ends_ms, "{m:?}");
        assert_eq!(m.in_ms, b.beats[2]);
        // Sixteen beats of the second song.
        assert!((m.length_ms as f32 - 16.0 * 60_000.0 / 126.0).abs() < 5.0, "{m:?}");
        // Half the tempo is the same beat.
        assert!((mix(&made(Some(140.0), 0, 0), &made(Some(70.0), 0, 0)).unwrap().rate - 1.0).abs() < 1e-3);
    }

    #[test]
    fn songs_that_share_no_beat_are_mixed_briefly_and_short_ones_not_at_all() {
        let m = mix(&made(Some(100.0), 0, 0), &made(Some(130.0), 0, 0)).unwrap();
        assert_eq!(m, Mix { out_ms: 166_000, in_ms: 300, length_ms: 4_000, rate: 1.0, how: None });
        assert_eq!(mix(&made(None, 0, 0), &made(None, 0, 0)).unwrap().rate, 1.0);
        let jingle = Insight { duration_ms: 20_000, ..Default::default() };
        assert_eq!(mix(&jingle, &made(None, 0, 0)), None);
    }

    #[tokio::test]
    async fn what_was_heard_is_kept_by_song() {
        let _guard = crate::env::mock::lock_and_reset();
        use crate::env::mock::MockEnv;
        let song = made(Some(120.0), 1, 21);
        assert_eq!(known::<MockEnv>("local:content://a/1").await, None);
        keep::<MockEnv>("local:content://a/1", &song).await.unwrap();
        assert_eq!(known::<MockEnv>("local:content://a/1").await, Some(song));
        assert_eq!(known::<MockEnv>("local:content://a/2").await, None);
    }

    #[test]
    fn songs_in_neighbouring_keys_and_tempos_follow_each_other() {
        // C major goes with A minor and G major; F sharp major is across the circle.
        assert_eq!(harmony(0, 0), 1.0);
        assert_eq!(harmony(0, 21), harmony(0, 7));
        assert!(harmony(0, 6) < 0.1);
        let songs = [made(Some(120.0), 0, 0), made(Some(170.0), 0, 6), made(Some(122.0), 0, 7), made(Some(118.0), 0, 21)].map(Some);
        let mut songs = songs.to_vec();
        songs.insert(1, None);
        let order = flowing_order(&songs);
        assert_eq!(order[0], 0);
        assert_eq!(&order[3..], &[2, 1], "the odd one last, then the unheard one");
        assert!(flowing_order(&[]).is_empty());
    }
}
