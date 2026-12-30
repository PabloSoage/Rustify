//! How one song goes into the next: a [`Recipe`] of pieces that can be changed one by one.
//!
//! Each song goes through its own half ([`Side`]), which only knows how far the transition has gone. The engine sums the two; on Android
//! each half is in the player of its song. All of it is measured in the transition's own length, usually sixteen beats of the new song.

use serde::{Deserialize, Serialize};
use std::f64::consts::{FRAC_PI_2, PI};

use crate::filters::one_pole;
use crate::reverb::{Reverb, DRY_LOSS};

/// How loud each song is.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Volume {
    /// Both at full level through the middle.
    #[default]
    Through,
    /// Equal power: as loud together as one.
    Cross,
    /// The new one waits low, and takes over at once in the middle.
    Cut,
    /// The new one is there early, and the old one leaves little by little.
    Linger,
}

/// Two kicks and two bass lines at once are what makes a crossfade of two rhythms muddy.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Bass {
    /// One song's at a time, handed over in the middle.
    #[default]
    Swap,
    Both,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Sweep {
    #[default]
    None,
    /// The old song loses its lows until only air is left.
    Rise,
    /// The old one sinks: its highs go.
    Sink,
    /// The new one comes up from under water.
    Open,
}

/// What is left in the air of the old song.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Tail {
    #[default]
    None,
    Echo,
    Room,
}

/// What the old song does just before the middle.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Trick {
    #[default]
    None,
    /// The hand on the record.
    Brake,
    /// A beat again and again, then its half, then its quarter.
    Loop,
}

/// Anything missing is as in the mix there always was.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Recipe {
    pub volume: Volume,
    pub bass: Bass,
    pub sweep: Sweep,
    pub tail: Tail,
    pub trick: Trick,
}

impl Recipe {
    /// For two songs that share nothing.
    pub const PLAIN: Recipe = Recipe { volume: Volume::Cross, bass: Bass::Both, sweep: Sweep::None, tail: Tail::None, trick: Trick::None };
}

/// Under this is the bass.
pub const BASS_HZ: f64 = 180.0;
/// How low the new song waits for the cut.
const WAITING: f64 = 0.45;
/// Where the trick starts, and how many beats the whole lasts.
const TRICK_FROM: f64 = 0.25;
const BEATS: f64 = 16.0;
const BRAKE_S: f64 = 1.3;
/// Of the largest room there is, which alone would cover the new song.
const ROOM: f32 = 0.6;
/// Filters are worked out again every so many frames.
const STEP: usize = 32;

fn part(p: f64, from: f64, to: f64) -> f64 {
    ((p - from) / (to - from)).clamp(0.0, 1.0)
}

impl Volume {
    /// Of the song that leaves and of the one that comes.
    fn at(self, p: f64) -> (f64, f64) {
        let up = |from, to| (part(p, from, to) * FRAC_PI_2).sin();
        let down = |from, to| (part(p, from, to) * FRAC_PI_2).cos();
        match self {
            Volume::Through => (down(0.6, 1.0), up(0.0, 0.4)),
            Volume::Cross => (down(0.0, 1.0), up(0.0, 1.0)),
            Volume::Cut => (down(0.498, 0.502), (up(0.0, 0.3) * WAITING).max(up(0.498, 0.502))),
            Volume::Linger => (down(0.15, 1.0), up(0.0, 0.15)),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Which {
    Leaving,
    Coming,
}

/// A two-pole filter that can be moved while it sounds (Zavalishin's trapezoidal one).
#[derive(Clone, Default)]
struct Moving {
    g: f64,
    a: f64,
    memory: Vec<[f64; 2]>,
}

impl Moving {
    const DAMP: f64 = 1.2;

    fn new(channels: usize) -> Self {
        Moving { memory: vec![[0.0; 2]; channels], ..Moving::default() }
    }

    fn to(&mut self, hz: f64, rate: f64) {
        self.g = (PI * (hz / rate).min(0.45)).tan();
        self.a = 1.0 / (1.0 + self.g * (self.g + Self::DAMP));
    }

    /// What is under the frequency and what is over it.
    fn run(&mut self, channel: usize, x: f64) -> (f64, f64) {
        let [s1, s2] = &mut self.memory[channel];
        let high = (x - *s1 * (self.g + Self::DAMP) - *s2) * self.a;
        let band = self.g * high + *s1;
        let low = self.g * band + *s2;
        *s1 = self.g * high + band;
        *s2 = self.g * band + low;
        (low, high)
    }
}

/// One song's half of a transition.
pub struct Side {
    which: Which,
    recipe: Recipe,
    channels: usize,
    rate: f64,
    len: usize,
    done: usize,
    follow: f32,
    lows: Vec<f32>,
    filter: Moving,
    /// The old song since the trick began.
    kept: Vec<f32>,
    echo: Vec<f32>,
    echo_low: Vec<f32>,
    at: usize,
    room: Option<Box<Reverb>>,
    sent: Vec<f32>,
}

impl Side {
    pub fn new(which: Which, recipe: Recipe, len_frames: usize, channels: usize, rate: u32) -> Self {
        let (len, channels) = (len_frames.max(1), channels.max(1));
        let leaving = which == Which::Leaving;
        // Three quarters of a beat, or as near as it still sounds like an echo.
        let apart = (len as f64 / BEATS * 0.75).clamp(0.12 * f64::from(rate), 0.6 * f64::from(rate)) as usize;
        let room = (leaving && recipe.tail == Tail::Room && channels == 2).then(|| {
            let mut room = Box::new(Reverb::new(rate));
            room.set(1.0);
            room
        });
        Side {
            which,
            recipe,
            channels,
            rate: f64::from(rate.max(1)),
            len,
            done: 0,
            follow: 1.0 - one_pole(BASS_HZ, rate),
            lows: vec![0.0; channels],
            filter: Moving::new(channels),
            kept: Vec::new(),
            echo: if leaving && recipe.tail == Tail::Echo { vec![0.0; apart.max(1) * channels] } else { Vec::new() },
            echo_low: vec![0.0; channels],
            at: 0,
            room,
            sent: Vec::new(),
        }
    }

    pub fn is_done(&self) -> bool {
        self.done >= self.len
    }

    /// Interleaved, in place, from where the last call stopped. Over, the old song is silent and the new one as it is.
    pub fn process(&mut self, buf: &mut [f32]) {
        self.sent.clear();
        for frame in buf.chunks_exact_mut(self.channels) {
            if self.done >= self.len && self.which == Which::Coming {
                return;
            }
            let p = ((self.done as f64 + 0.5) / self.len as f64).min(1.0);
            if self.done.is_multiple_of(STEP) {
                self.sweep(p);
            }
            let (leaving, coming) = self.recipe.volume.at(p);
            let gain = if self.which == Which::Leaving { leaving } else { coming } as f32;
            if self.which == Which::Leaving {
                self.trick(frame, p);
            }
            if self.recipe.bass == Bass::Swap {
                let handed = part(p, 0.45, 0.55) as f32;
                let without = if self.which == Which::Leaving { handed } else { 1.0 - handed };
                for (x, low) in frame.iter_mut().zip(&mut self.lows) {
                    *low += (*x - *low) * self.follow;
                    *x -= *low * without;
                }
            }
            for (c, x) in frame.iter_mut().enumerate() {
                match (self.which, self.recipe.sweep) {
                    (Which::Leaving, Sweep::Rise) if p > 0.2 => {
                        // Faded in, or it is a click where it begins.
                        let (_, high) = self.filter.run(c, f64::from(*x));
                        *x += (high as f32 - *x) * part(p, 0.2, 0.25) as f32;
                    }
                    (Which::Leaving, Sweep::Sink) | (Which::Coming, Sweep::Open) => {
                        let (low, _) = self.filter.run(c, f64::from(*x));
                        let on = if self.which == Which::Leaving { part(p, 0.0, 0.05) } else { 1.0 - part(p, 0.7, 0.8) };
                        *x += (low as f32 - *x) * on as f32;
                    }
                    _ => {}
                }
            }
            // The tail hears the song until it is gone, and is gone itself at the end.
            let (send, wet) = (gain * part(p, 0.2, 0.45) as f32, (part(p, 0.8, 1.0) * FRAC_PI_2).cos() as f32);
            if self.room.is_some() {
                self.sent.extend(frame.iter().map(|x| x * send));
                self.sent.push(wet);
            }
            for (c, x) in frame.iter_mut().enumerate() {
                let dry = *x * gain;
                *x = if self.echo.is_empty() {
                    dry
                } else {
                    let back = self.echo[self.at + c];
                    self.echo_low[c] += (back - self.echo_low[c]) * 0.35;
                    self.echo[self.at + c] = *x * send + self.echo_low[c] * 0.62;
                    dry + back * 0.7 * wet
                };
            }
            if !self.echo.is_empty() {
                self.at = (self.at + self.channels) % self.echo.len();
            }
            self.done += 1;
        }
        self.in_the_room(buf);
    }

    fn in_the_room(&mut self, buf: &mut [f32]) {
        let Some(room) = &mut self.room else { return };
        let mut heard: Vec<f32> = self.sent.as_chunks::<3>().0.iter().flat_map(|[l, r, _]| [*l, *r]).collect();
        room.process(&mut heard);
        // Only what the room adds.
        for ((frame, wet), [l, r, much]) in buf.as_chunks_mut::<2>().0.iter_mut().zip(heard.as_chunks::<2>().0).zip(self.sent.as_chunks::<3>().0) {
            frame[0] += (wet[0] - l * (1.0 - DRY_LOSS)) * much * ROOM;
            frame[1] += (wet[1] - r * (1.0 - DRY_LOSS)) * much * ROOM;
        }
    }

    fn sweep(&mut self, p: f64) {
        let between = |from: f64, to: f64, at: f64| from * (to / from).powf(at);
        let hz = match self.recipe.sweep {
            Sweep::None => return,
            Sweep::Rise => between(30.0, 7_000.0, part(p, 0.2, 0.95)),
            Sweep::Sink => between(16_000.0, 140.0, part(p, 0.0, 0.85)),
            Sweep::Open => between(220.0, 16_000.0, part(p, 0.05, 0.75)),
        };
        self.filter.to(hz, self.rate);
    }

    /// Only up to the middle: after it the song is as it was, under whatever its volume is.
    fn trick(&mut self, frame: &mut [f32], p: f64) {
        let ch = self.channels;
        let beat = ((self.len as f64 / BEATS) as usize).max(8);
        let from = match self.recipe.trick {
            Trick::None => return,
            Trick::Loop => (self.len as f64 * TRICK_FROM) as usize,
            Trick::Brake => self.len / 2 - ((BRAKE_S * self.rate) as usize).min(self.len / 4),
        };
        if p >= 0.5 {
            self.kept = Vec::new();
            return;
        }
        let Some(t) = self.done.checked_sub(from) else { return };
        if self.recipe.trick == Trick::Brake {
            self.kept.extend_from_slice(frame);
            // It slows evenly down to nothing: the place is what is left under a falling line.
            let whole = (self.len / 2 - from).max(1) as f64;
            let t = t as f64;
            let place = t - t * t / (2.0 * whole);
            let (i, between) = (place as usize, place.fract() as f32);
            let slow = (1.0 - t / whole) as f32;
            for (c, x) in frame.iter_mut().enumerate() {
                let (a, b) = (self.kept[i * ch + c], self.kept.get((i + 1) * ch + c).copied().unwrap_or(0.0));
                *x = (a + (b - a) * between) * (slow * 4.0).min(1.0);
            }
            return;
        }
        if t < beat {
            self.kept.extend_from_slice(frame);
        }
        let long = match t / beat {
            0 | 1 => beat,
            2 => beat / 2,
            _ => beat / 4,
        };
        let place = t % long;
        // The end and the beginning of the piece do not meet: both are let down for two thousandths of a second.
        let edge = (self.rate * 0.002).max(1.0) as usize;
        let near = if t < edge { edge } else { place.min(long - 1 - place).min(edge) };
        for (c, x) in frame.iter_mut().enumerate() {
            *x = self.kept.get(place * ch + c).copied().unwrap_or(0.0) * near as f32 / edge as f32;
        }
    }
}

/// Both halves, for who has the two songs in one place.
pub struct Mixer {
    leaving: Side,
    coming: Side,
    old: Vec<f32>,
}

impl Mixer {
    pub fn new(recipe: Recipe, len_frames: usize, channels: usize, rate: u32) -> Self {
        let side = |which| Side::new(which, recipe, len_frames, channels, rate);
        Mixer { leaving: side(Which::Leaving), coming: side(Which::Coming), old: Vec::new() }
    }

    /// Mixes `outgoing` into `incoming` in place, from where the last call stopped. Where `outgoing` is shorter (the old song ended
    /// early), it is silence.
    pub fn mix(&mut self, outgoing: &[f32], incoming: &mut [f32]) {
        self.old.clear();
        self.old.extend(outgoing.iter().copied().chain(std::iter::repeat(0.0)).take(incoming.len()));
        self.leaving.process(&mut self.old);
        self.coming.process(incoming);
        for (x, old) in incoming.iter_mut().zip(&self.old) {
            *x += old;
        }
    }

    pub fn is_done(&self) -> bool {
        self.coming.is_done()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RATE: u32 = 48_000;
    const LEN: usize = RATE as usize * 8;

    fn every() -> Vec<Recipe> {
        let mut all = vec![Recipe::PLAIN];
        for volume in [Volume::Through, Volume::Cross, Volume::Cut, Volume::Linger] {
            for sweep in [Sweep::None, Sweep::Rise, Sweep::Sink, Sweep::Open] {
                for (tail, trick) in [(Tail::None, Trick::Loop), (Tail::Echo, Trick::None), (Tail::Room, Trick::Brake)] {
                    all.push(Recipe { volume, sweep, tail, trick, bass: Bass::Swap });
                }
            }
        }
        all
    }

    fn tone(hz: f64, n: usize) -> Vec<f32> {
        (0..n).flat_map(|i| [(std::f64::consts::TAU * hz * i as f64 / f64::from(RATE)).sin() as f32 * 0.5; 2]).collect()
    }

    fn through(which: Which, recipe: Recipe, song: &[f32], block: usize) -> Vec<f32> {
        let mut side = Side::new(which, recipe, LEN, 2, RATE);
        let mut out = song.to_vec();
        out.chunks_mut(block * 2).for_each(|b| side.process(b));
        out
    }

    fn loud(x: &[f32], at: f64) -> f32 {
        let from = (LEN as f64 * at) as usize * 2;
        (x[from..from + 9_600].iter().map(|v| v * v).sum::<f32>() / 9_600.0).sqrt() / 0.3535
    }

    #[test]
    fn whatever_the_recipe_one_song_goes_and_the_other_is_left_as_it_is() {
        let song = tone(700.0, LEN + 9_600);
        for recipe in every() {
            let (old, new) = (through(Which::Leaving, recipe, &song, 1_024), through(Which::Coming, recipe, &song, 1_024));
            let peak = old.iter().chain(&new).fold(0f32, |m, x| m.max(x.abs()));
            // One note is the worst a room can be given; the limiter comes after.
            assert!(peak < 1.3 && old.iter().chain(&new).all(|x| x.is_finite()), "{recipe:?}: {peak}");
            assert!(loud(&old, 0.0) > 0.6, "{recipe:?} starts as it was: {}", loud(&old, 0.0));
            assert!(old[LEN * 2..].iter().all(|x| x.abs() < 1e-3), "{recipe:?} leaves something behind");
            assert_eq!(new[LEN * 2..], song[LEN * 2..], "{recipe:?}");
            // The last block of the transition is already the song.
            assert!((loud(&new, 0.97) - 1.0).abs() < 0.02, "{recipe:?}: {}", loud(&new, 0.97));
        }
    }

    #[test]
    fn the_size_of_the_blocks_changes_nothing() {
        let song = tone(300.0, LEN);
        for recipe in every() {
            for which in [Which::Leaving, Which::Coming] {
                let (a, b) = (through(which, recipe, &song, 4_096), through(which, recipe, &song, 333));
                assert!(a.iter().zip(&b).all(|(a, b)| (a - b).abs() < 1e-5), "{which:?} {recipe:?}");
            }
        }
    }

    #[test]
    fn nothing_clicks() {
        // The widest step between two samples of the tone alone is 0.02.
        let song = tone(300.0, LEN);
        for recipe in every() {
            for which in [Which::Leaving, Which::Coming] {
                let out = through(which, recipe, &song, 1_024);
                let step = out.windows(3).map(|w| (w[2] - w[0]).abs()).fold(0.0, f32::max);
                assert!(step < 0.07, "{which:?} {recipe:?}: {step}");
            }
        }
    }

    #[test]
    fn each_piece_does_what_it_says() {
        let of = |r: Recipe, which, hz| through(which, r, &tone(hz, LEN), 1_024);
        let still = Recipe { bass: Bass::Both, ..Recipe::default() };
        let rise = Recipe { sweep: Sweep::Rise, ..still };
        assert!(loud(&of(rise, Which::Leaving, 100.0), 0.55) < 0.1 && loud(&of(rise, Which::Leaving, 9_000.0), 0.55) > 0.8);
        let sink = Recipe { sweep: Sweep::Sink, ..still };
        assert!(loud(&of(sink, Which::Leaving, 9_000.0), 0.55) < 0.1 && loud(&of(sink, Which::Leaving, 100.0), 0.5) > 0.7);
        let open = Recipe { sweep: Sweep::Open, volume: Volume::Linger, ..still };
        assert!(loud(&of(open, Which::Coming, 6_000.0), 0.2) < 0.1 && loud(&of(open, Which::Coming, 6_000.0), 0.8) > 0.9);

        let cut = Recipe { volume: Volume::Cut, ..still };
        assert!(loud(&of(cut, Which::Leaving, 500.0), 0.45) > 0.95 && loud(&of(cut, Which::Leaving, 500.0), 0.51) < 1e-6);
        for tail in [Tail::Echo, Tail::Room] {
            let left = loud(&of(Recipe { tail, ..cut }, Which::Leaving, 500.0), 0.51);
            assert!(left > 0.05, "{tail:?} is still in the air: {left}");
        }
        // It goes lower and lower as the record stops.
        let brake = of(Recipe { trick: Trick::Brake, ..cut }, Which::Leaving, 1_000.0);
        let turns = |at: f64| {
            let from = (LEN as f64 * at) as usize;
            (from..from + 2_400).filter(|i| (brake[i * 2] < 0.0) != (brake[i * 2 + 2] < 0.0)).count()
        };
        assert!(turns(0.2) > 98 && turns(0.42) < 80 && turns(0.48) < 40, "{} {} {}", turns(0.2), turns(0.42), turns(0.48));
        // The second beat of the loop is the first one again, whatever the song goes on to do.
        let mut song = tone(500.0, LEN);
        let beat = LEN / 16;
        song[(LEN / 4 + beat) * 2..].fill(0.0);
        let looped = through(Which::Leaving, Recipe { trick: Trick::Loop, ..cut }, &song, 1_024);
        assert!(loud(&looped, 0.25 + 1.2 / 16.0) > 0.9 && loud(&looped, 0.25 + 2.7 / 16.0) > 0.9);
    }

    #[test]
    fn a_recipe_half_written_is_the_usual_with_that_in_it() {
        let r: Recipe = serde_json::from_str(r#"{"sweep":"rise"}"#).unwrap();
        assert_eq!(r, Recipe { sweep: Sweep::Rise, ..Recipe::default() });
        // `TransitionTest` in `:shared` writes this same line.
        let whole = r#"{"volume":"linger","bass":"both","sweep":"open","tail":"room","trick":"brake"}"#;
        let r = Recipe { volume: Volume::Linger, bass: Bass::Both, sweep: Sweep::Open, tail: Tail::Room, trick: Trick::Brake };
        assert_eq!(serde_json::from_str::<Recipe>(whole).unwrap(), r);
        assert_eq!(serde_json::to_string(&r).unwrap(), whole);
    }

    #[test]
    fn short_or_of_one_channel_it_still_goes() {
        for recipe in every() {
            for (len, channels) in [(1, 1), (3, 2), (500, 1), (900, 6)] {
                let mut mixer = Mixer::new(recipe, len, channels, 44_100);
                let mut new = vec![0.5; 1_000 * channels];
                mixer.mix(&vec![0.5; 200 * channels], &mut new);
                assert!(mixer.is_done() && new.iter().all(|x| x.is_finite()));
            }
        }
    }
}
