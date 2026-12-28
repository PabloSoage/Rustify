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
//! - **Bars**: of the four ways to count in fours, the one whose first beats are strongest and where the
//!   harmony changes. Songs in three are counted in four, and nothing that uses the bars minds.
//! - **Key and chords**: a chromagram (12 pitch classes, about ten frames a second), averaged for the key
//!   ([`crate::tonal::key_of`]) and compared with the 24 major and minor triads for the chords, smoothed by
//!   Viterbi so that a passing note is not a chord.

use serde::{Deserialize, Serialize};

use crate::dsp::{self, Kernel};
use crate::env::{storage, Env, EnvError};
use crate::feel::{Ear, Feel};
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
/// What the score of "no chord" is: a flat spectrum matches any triad 0.5, a clean triad above 0.8.
const NO_CHORD: f32 = 0.6;
/// What changing chord costs, in frames' worth of score.
const CHANGE_COST: f32 = 0.8;
/// The chord index that means none.
pub const NONE: u8 = 24;

/// What was heard. Serialised for the app and for the store.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Insight {
    pub duration_ms: u32,
    /// With a clear beat only.
    pub bpm: Option<f32>,
    /// Where each beat falls.
    pub beats: Vec<u32>,
    /// Which of the first four beats starts a bar.
    pub bar: u8,
    /// 0–11 major on C…B, 12–23 minor.
    pub key: Option<u8>,
    /// The loudest moment of each of [`WAVE`] stretches of the song, 0–255.
    pub wave: Vec<u8>,
    /// Each chord's start and which it is, as [`Insight::key`]; [`NONE`] for none.
    pub chords: Vec<(u32, u8)>,
    /// Where it starts to sound, and where what comes after is only its fading out.
    pub starts_ms: u32,
    pub ends_ms: u32,
    /// What it sounds like. None in what was heard before 6.1, which is why such a song is listened to again.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sound: Option<Sound>,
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

/// Fed with a song's PCM, then asked once.
pub struct Listener {
    rate: u32,
    channels: usize,
    tempo: Tempo,
    ear: Ear,
    kernel: Kernel,
    /// Mono samples the chromagram has not taken yet.
    pending: Vec<f32>,
    window: usize,
    /// Pitch class of each FFT bin and its weight; `None` outside [`CHROMA_HZ`].
    classes: Vec<Option<(usize, f32)>>,
    chroma: Vec<[f32; 12]>,
    /// (peak, sum of squares, samples) of each [`LEVEL_MS`].
    levels: Vec<(f32, f32)>,
    level: (f32, f32, usize),
    frames: u64,
}

impl Listener {
    pub fn new(sample_rate: u32, channels: usize) -> Listener {
        let rate = sample_rate.max(8_000);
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
        Listener {
            rate,
            channels: channels.max(1),
            tempo: Tempo::new(rate),
            ear: Ear::new(rate),
            kernel: Kernel::best(),
            pending: Vec::new(),
            window,
            classes,
            chroma: Vec::new(),
            levels: Vec::new(),
            level: (0.0, 0.0, 0),
            frames: 0,
        }
    }

    /// The next interleaved samples, -1..1.
    pub fn push(&mut self, samples: &[f32]) {
        let ch = self.channels as f32;
        let mono: Vec<f32> = samples.chunks_exact(self.channels).map(|f| f.iter().sum::<f32>() / ch).collect();
        self.frames += mono.len() as u64;
        let step = self.rate as usize * LEVEL_MS / 1000;
        for &x in &mono {
            self.level = (self.level.0.max(x.abs()), self.level.1 + x * x, self.level.2 + 1);
            if self.level.2 >= step {
                self.levels.push((self.level.0, self.level.1 / step as f32));
                self.level = (0.0, 0.0, 0);
            }
        }
        self.tempo.push(&mono);
        self.ear.push(&mono);
        self.pending.extend_from_slice(&mono);
        while self.pending.len() >= self.window {
            let power = dsp::power_spectrum(self.kernel, &self.pending[..self.window]);
            let mut frame = [0f32; 12];
            for (p, class) in power.iter().zip(&self.classes) {
                if let Some((pitch, weight)) = class {
                    frame[*pitch] += p.sqrt() * weight;
                }
            }
            self.chroma.push(frame);
            self.pending.drain(..self.window / 2);
        }
    }

    fn duration_ms(&self) -> u32 {
        (self.frames * 1000 / u64::from(self.rate)) as u32
    }

    /// Everything about the song; `None` with under six seconds of it.
    pub fn finish(self) -> Option<Insight> {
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
        let bar = first_of_bar(&beats, &chords);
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
            bar,
            key: tonal::key_of(&sum).filter(|(_, sure)| *sure > 0.3).map(|(key, _)| key as u8),
            wave: self.wave(),
            chords,
            starts_ms,
            ends_ms,
            sound: self.ear.feel().map(Sound::from),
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

    fn chords(&self) -> Vec<(u32, u8)> {
        let n = self.chroma.len();
        if n == 0 {
            return Vec::new();
        }
        let loudest = self.chroma.iter().map(|f| f.iter().sum::<f32>()).fold(0.0, f32::max);
        // Viterbi: staying is free, changing costs the same whichever chord it is to.
        let mut best = [0f32; 25];
        let mut from: Vec<[u8; 25]> = Vec::with_capacity(n);
        for frame in &self.chroma {
            let (top, top_score) = best.iter().copied().enumerate().fold((0, f32::MIN), |a, b| if b.1 > a.1 { b } else { a });
            let norm = frame.iter().map(|x| x * x).sum::<f32>().sqrt();
            let silent = frame.iter().sum::<f32>() < loudest * 0.01 || norm <= 0.0;
            let mut back = [0u8; 25];
            let mut next = [0f32; 25];
            for chord in 0..25usize {
                let fits = if chord == 24 {
                    if silent { 1.0 } else { NO_CHORD }
                } else if silent {
                    0.0
                } else {
                    let (root, third) = (chord % 12, if chord < 12 { 4 } else { 3 });
                    let sum = frame[root] + frame[(root + third) % 12] + frame[(root + 7) % 12];
                    sum / (norm * 3f32.sqrt())
                };
                let (prev, score) = if best[chord] >= top_score - CHANGE_COST { (chord, best[chord]) } else { (top, top_score - CHANGE_COST) };
                back[chord] = prev as u8;
                next[chord] = score + fits;
            }
            best = next;
            from.push(back);
        }
        let mut state = best.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1)).map_or(24, |(i, _)| i);
        let mut path = vec![0u8; n];
        for i in (0..n).rev() {
            path[i] = state as u8;
            state = usize::from(from[i][state]);
        }
        let hop_ms = self.window as f64 / 2.0 * 1000.0 / f64::from(self.rate);
        let mut out: Vec<(u32, u8)> = Vec::new();
        for (i, &chord) in path.iter().enumerate() {
            if out.last().is_none_or(|(_, last)| *last != chord) {
                // A frame hears from its start to two hops later: what is new in it began about its middle.
                let at = if i == 0 { 0.0 } else { (i as f64 + 0.5) * hop_ms };
                out.push((at as u32, chord));
            }
        }
        out
    }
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

/// Which of the first four beats starts a bar.
fn first_of_bar(beats: &[(u32, f32)], chords: &[(u32, u8)]) -> u8 {
    let mut votes = [0f32; 4];
    for (i, (_, strength)) in beats.iter().enumerate() {
        votes[i % 4] += strength / beats.len() as f32 * 4.0;
    }
    if beats.len() > 1 && !chords.is_empty() {
        let half = (beats[1].0.saturating_sub(beats[0].0) / 2).max(1);
        for (at, _) in chords.iter().skip(1) {
            let i = beats.partition_point(|b| b.0 + half < *at);
            if i < beats.len() {
                votes[i % 4] += 4.0 / chords.len() as f32;
            }
        }
    }
    votes.iter().enumerate().max_by(|a, b| a.1.total_cmp(b.1)).map_or(0, |(i, _)| i as u8)
}

/// What a song's files are called by: an id is no file name, and a local one says where the file is.
pub(crate) fn hash_of(track_id: &str) -> String {
    use sha2::Digest;
    sha2::Sha256::digest(track_id.as_bytes())[..12].iter().map(|b| format!("{b:02x}")).collect()
}

fn key_of(track_id: &str) -> String {
    format!("insight.{}", hash_of(track_id))
}

/// What was heard of `track_id`, when it has been listened to.
pub async fn known<E: Env>(track_id: &str) -> Option<Insight> {
    storage::get_json::<E, Insight>(&key_of(track_id)).await.ok().flatten()
}

pub async fn keep<E: Env>(track_id: &str, heard: &Insight) -> Result<(), EnvError> {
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
}

/// Beats a matched mix lasts: four bars.
const MIX_BEATS: usize = 16;
/// The most a song is sped up or slowed down to match.
const MAX_STRETCH: f32 = 0.08;
/// A mix without a common beat is short: two rhythms at once.
const PLAIN_MIX_MS: u32 = 4_000;

/// `None` when either is too short to give up any of itself.
pub fn mix(out: &Insight, into: &Insight) -> Option<Mix> {
    if out.duration_ms < 40_000 || into.duration_ms < 40_000 {
        return None;
    }
    matched(out, into).or_else(|| {
        let length_ms = PLAIN_MIX_MS;
        Some(Mix { out_ms: out.ends_ms.checked_sub(length_ms)?, in_ms: into.starts_ms, length_ms, rate: 1.0 })
    })
}

fn matched(out: &Insight, into: &Insight) -> Option<Mix> {
    // A song at 70 and one at 140 share a beat.
    let ratio = into.bpm? / out.bpm?;
    let (fold, rate) = [1.0f32, 2.0, 0.5].into_iter().map(|f| (f, ratio * f)).find(|(_, r)| (r - 1.0).abs() <= MAX_STRETCH)?;
    // How many of the outgoing song's beats go in the mix, and how long they last as it is played.
    let beats = if fold == 0.5 { MIX_BEATS / 2 } else { MIX_BEATS };
    let bars = |s: &Insight| -> Vec<u32> { s.beats.iter().skip(usize::from(s.bar)).step_by(4).copied().collect() };
    let last = out.beats.partition_point(|b| *b <= out.ends_ms).checked_sub(1)?;
    let start = (0..=last.checked_sub(beats)?).rev().find(|i| i % 4 == usize::from(out.bar))?;
    let out_ms = out.beats[start];
    let in_ms = bars(into).into_iter().find(|b| *b >= into.starts_ms)?;
    // A song that takes its time to have a beat is let in from its start instead.
    if in_ms > into.starts_ms + 15_000 {
        return None;
    }
    let length_ms = ((out.beats[start + beats] - out_ms) as f32 / rate) as u32;
    (2_000..=16_000).contains(&length_ms).then_some(Mix { out_ms, in_ms, length_ms, rate })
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
        l.finish().expect("long enough")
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
        assert_eq!(short.finish(), None);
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
        assert_eq!(m, Mix { out_ms: 166_000, in_ms: 300, length_ms: 4_000, rate: 1.0 });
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
