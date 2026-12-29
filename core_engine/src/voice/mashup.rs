// core_engine/src/voice/mashup.rs
//
//! The voice of one song over the music of another: its beats moved onto the other's one by one, its key to the nearest
//! that goes with it. Both were taken apart before (`super`), so nothing here decodes but what this module wrote.

use std::fs::File;
use std::io::{self, BufReader, BufWriter};
use std::path::{Path, PathBuf};

use super::{fold, made, Singing, LEVEL_MS, RATE};
use crate::insight::{harmony, hash_of, Insight};
use crate::resample::Resampler;
use crate::stretch::Stretch;

/// What a song is made of here.
pub struct Song<'a> {
    pub id: &'a str,
    pub heard: &'a Insight,
    pub sung: &'a Singing,
}

/// The voice played faster or slower than this sounds like a machine.
const MOST: f64 = 1.35;
/// As loud as somebody singing, of 255.
pub const LOUD: u8 = 40;
/// Voice let in before the bar it starts in: what is sung before the beat.
const PICKUP_BEATS: f64 = 2.0;

/// The semitones to move key `voice` for it to go with `base`: the fewest that make it.
pub fn shift(voice: Option<u8>, base: Option<u8>) -> i32 {
    let (Some(voice), Some(base)) = (voice, base) else { return 0 };
    let moved = |n: i32| (i32::from(voice % 12) + n).rem_euclid(12) as u8 + voice / 12 * 12;
    (-6..=6).max_by(|a, b| {
        let worth = |n: i32| harmony(moved(n), base) - n.abs() as f32 * 0.06;
        worth(*a).total_cmp(&worth(*b))
    }).unwrap_or(0)
}

/// Where each beat is, in seconds, with what is before the first and after the last counted on at the same pace.
struct Beats<'a>(&'a [u32]);

impl Beats<'_> {
    fn pace(&self) -> f64 {
        f64::from(self.0[self.0.len() - 1] - self.0[0]) / (self.0.len() - 1) as f64
    }

    fn at(&self, beat: f64) -> f64 {
        let last = self.0.len() - 1;
        let ms = if beat <= 0.0 {
            f64::from(self.0[0]) + beat * self.pace()
        } else if beat >= last as f64 {
            f64::from(self.0[last]) + (beat - last as f64) * self.pace()
        } else {
            let i = beat as usize;
            f64::from(self.0[i]) + (beat - i as f64) * f64::from(self.0[i + 1] - self.0[i])
        };
        ms / 1_000.0
    }

    fn beat_at(&self, seconds: f64) -> f64 {
        let ms = seconds * 1_000.0;
        let last = self.0.len() - 1;
        let i = self.0.partition_point(|b| f64::from(*b) <= ms);
        if i == 0 {
            (ms - f64::from(self.0[0])) / self.pace()
        } else if i > last {
            last as f64 + (ms - f64::from(self.0[last])) / self.pace()
        } else {
            (i - 1) as f64 + (ms - f64::from(self.0[i - 1])) / f64::from((self.0[i] - self.0[i - 1]).max(1))
        }
    }
}

/// The beat that starts the bar where somebody begins to sing; the first bar's in a song without a voice.
fn sung_from(song: &Song) -> Option<usize> {
    let loud = |w: &[u8]| w.iter().filter(|l| **l >= LOUD).count() * 2 >= w.len();
    // Half a second of it, and not a breath.
    let window = 500 / LEVEL_MS;
    let step = if song.sung.step_ms == 0 { LEVEL_MS as u32 } else { song.sung.step_ms };
    let begins = song.sung.levels.windows(window).position(loud).map_or(0, |i| i as u32 * step);
    let bars = &song.heard.bars;
    // A voice just before a bar is a pickup of that bar.
    let bar = bars.iter().rev().find(|b| **b <= begins + 400).or(bars.first())?;
    song.heard.beats.binary_search(bar).ok()
}

/// How the voice's beats fall on the base's.
#[derive(Debug, PartialEq)]
struct Plan {
    /// Where each starts, in its own beats.
    voice: f64,
    base: f64,
    /// Beats of the voice for each of the base's: a song at 70 goes over one at 140.
    each: f64,
}

fn plan(voice: &Song, base: &Song) -> Result<Plan, &'static str> {
    let enough = |s: &Song| s.heard.beats.len() > 16;
    if !enough(voice) || !enough(base) {
        return Err("no beat");
    }
    let (v, b) = (Beats(&voice.heard.beats), Beats(&base.heard.beats));
    let ratio = v.pace() / b.pace();
    let each = [1.0, 0.5, 2.0].into_iter().min_by(|x: &f64, y: &f64| (ratio * x).ln().abs().total_cmp(&(ratio * y).ln().abs())).unwrap_or(1.0);
    if !(1.0 / MOST..=MOST).contains(&(ratio * each)) {
        return Err("too far apart in tempo");
    }
    let from = sung_from(voice).zip(sung_from(base)).ok_or("no bars")?;
    Ok(Plan { voice: from.0 as f64, base: from.1 as f64, each })
}

/// Where the mashup of these two is, made or not.
pub fn path_of(dir: &Path, voice: &str, base: &str) -> PathBuf {
    dir.join(format!("{}.mashup.flac", hash_of(&format!("{voice} over {base}"))))
}

/// Writes it to [`path_of`]; `told` hears how much of it is done, 0 to 1, and stops it by answering false.
pub fn make(dir: &Path, voice: &Song, base: &Song, mut told: impl FnMut(f32) -> bool) -> Result<PathBuf, String> {
    let plan = plan(voice, base)?;
    let to = path_of(dir, voice.id, base.id);
    let part = to.with_extension("part");
    let open = |id: &str| -> Result<super::flac::Reader<BufReader<File>>, String> {
        let path = made(dir, id, false).ok_or("not taken apart yet")?;
        File::open(path).and_then(|f| super::flac::Reader::new(BufReader::with_capacity(1 << 20, f))).map_err(|e| e.to_string())
    };
    let mut singer = Singer::new(open(voice.id)?, voice, base, plan);
    let mut music = open(base.id)?;
    let mut write = || -> io::Result<bool> {
        let mut out = super::flac::Writer::new(BufWriter::new(File::create(&part)?), RATE, 2)?;
        // Both as loud as each other, and with room for the two of them.
        let lufs = |s: &Song| s.heard.quality.as_ref().and_then(|q| q.lufs).unwrap_or(-12.0);
        let louder = 10f32.powf(((lufs(base) - lufs(voice)) / 20.0).clamp(-0.6, 0.6));
        let (mut block, mut sung, mut mixed) = (Vec::new(), Vec::new(), Vec::new());
        let whole = f64::from(base.heard.duration_ms.max(1)) / 1_000.0 * f64::from(RATE);
        let mut done = 0;
        let channels = music.channels();
        while music.next(&mut block)? {
            let frames = block.len() / channels;
            sung.clear();
            singer.sing(frames, &mut sung)?;
            mixed.clear();
            for (frame, voice) in block.chunks_exact(channels).zip(sung.as_chunks::<2>().0) {
                let under = fold(frame, &[1.0, 1.0, 1.0, 0.0]);
                mixed.extend([0, 1].map(|c| soft((under[c] + voice[c] * louder) * 0.8)));
            }
            out.write(&mixed)?;
            done += frames;
            if !told((done as f64 / whole) as f32) {
                return Ok(false);
            }
        }
        out.finish().map(|()| true)
    };
    let ended = write().map_err(|e| e.to_string()).and_then(|whole| {
        if whole { std::fs::rename(&part, &to).map_err(|e| e.to_string()) } else { Err("stopped".into()) }
    });
    if ended.is_err() {
        let _ = std::fs::remove_file(&part);
    }
    ended.map(|()| to)
}

/// Untouched up to 0.8, and from there rounded so that it never passes 1.
fn soft(x: f32) -> f32 {
    const KNEE: f32 = 0.8;
    let over = x.abs() - KNEE;
    if over <= 0.0 { x } else { x.signum() * (KNEE + (1.0 - KNEE) * (over / (1.0 - KNEE)).tanh()) }
}

/// The voice alone, each stretch of it as long as the base's beats say.
struct Singer<'a, R: io::Read> {
    from: super::flac::Reader<R>,
    voice: Beats<'a>,
    base: Beats<'a>,
    plan: Plan,
    pitch: Resampler,
    factor: f64,
    stretch: Stretch,
    /// Seconds of the voice read, and of the base written.
    read: f64,
    /// What is ready, from `written` on.
    ready: std::collections::VecDeque<f32>,
    ended: bool,
    begun: bool,
}

impl<'a, R: io::Read> Singer<'a, R> {
    fn new(from: super::flac::Reader<R>, voice: &Song<'a>, base: &Song<'a>, plan: Plan) -> Self {
        let factor = 2f64.powf(f64::from(shift(voice.heard.key, base.heard.key)) / 12.0);
        Singer {
            from,
            voice: Beats(&voice.heard.beats),
            base: Beats(&base.heard.beats),
            plan,
            pitch: Resampler::new((f64::from(RATE) * factor).round() as u32, RATE, 2),
            factor,
            stretch: Stretch::new(RATE, 2, 1.0),
            read: 0.0,
            ready: Default::default(),
            ended: false,
            begun: false,
        }
    }

    /// When the base should be playing what the voice sings at `seconds`.
    fn falls(&self, seconds: f64) -> f64 {
        self.base.at(self.plan.base + (self.voice.beat_at(seconds) - self.plan.voice) / self.plan.each)
    }

    /// `frames` more of the voice, or silence where it does not sing.
    fn sing(&mut self, frames: usize, out: &mut Vec<f32>) -> io::Result<()> {
        let rate = f64::from(RATE);
        let starts = self.voice.at(self.plan.voice - PICKUP_BEATS);
        let (mut block, mut two, mut turned, mut done) = (Vec::new(), Vec::new(), Vec::new(), Vec::new());
        while !self.ended && self.ready.len() < frames * 2 {
            if !self.from.next(&mut block)? {
                self.ended = true;
                done.clear();
                self.stretch.finish(&mut done);
                self.ready.extend(&done);
                break;
            }
            let channels = self.from.channels();
            let n = block.len() / channels;
            let (a, b) = (self.read, self.read + n as f64 / rate);
            self.read = b;
            let to = self.falls(b);
            // Before it is to come in, or before the base has begun.
            if b <= starts || self.falls(a) < 0.0 {
                continue;
            }
            if !self.begun {
                self.begun = true;
                self.ready.extend(std::iter::repeat_n(0.0, (self.falls(a) * rate) as usize * 2));
            }
            two.clear();
            two.extend(block.chunks_exact(channels).flat_map(|f| [f[channels - 2], f[channels - 1]]));
            turned.clear();
            self.pitch.process(&two, &mut turned);
            self.stretch.set_tempo((b - a) / self.factor / (to - self.falls(a)).max(1e-3));
            done.clear();
            self.stretch.process(&turned, &mut done);
            self.ready.extend(&done);
        }
        let have = self.ready.len().min(frames * 2);
        out.extend(self.ready.drain(..have));
        out.resize(frames * 2, 0.0);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn heard(bpm: f64, key: u8, seconds: u32) -> Insight {
        let beats: Vec<u32> = (0..).map(|i| (500.0 + f64::from(i) * 60_000.0 / bpm) as u32).take_while(|b| *b < seconds * 1_000).collect();
        Insight { duration_ms: seconds * 1_000, bpm: Some(bpm as f32), bars: beats.iter().step_by(4).copied().collect(), beats, meter: Some(4), key: Some(key), ..Default::default() }
    }

    /// The levels of a voice that starts to sing in bar `from`.
    fn sung(song: &Insight, from: usize) -> Singing {
        let starts = song.bars[from] as usize / LEVEL_MS;
        Singing { step_ms: LEVEL_MS as u32, levels: (0..song.duration_ms as usize / LEVEL_MS).map(|i| if i >= starts { 200 } else { 0 }).collect(), ..Default::default() }
    }

    #[test]
    fn a_voice_moves_as_little_as_it_needs_to() {
        assert_eq!(shift(Some(0), Some(0)), 0);
        assert_eq!(shift(Some(0), Some(21)), 0, "C over A minor");
        assert_eq!(shift(Some(0), Some(1)), 1);
        assert!(shift(Some(0), Some(6)).abs() <= 6);
        assert_eq!(shift(None, Some(3)), 0);
    }

    /// Clicks on the voice's beats have to fall on the base's, all through the song and with the key moved.
    #[test]
    fn the_voice_falls_on_the_other_songs_beats() {
        let dir = std::env::temp_dir().join(format!("rustify-mashup-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let (v, b) = (heard(100.0, 0, 60), heard(116.0, 1, 60));
        let write = |id: &str, song: &Insight, voice: bool| {
            let mut w = super::super::flac::Writer::new(File::create(super::super::song_path(&dir, id, false)).unwrap(), RATE, 4).unwrap();
            let mut samples = vec![0f32; song.duration_ms as usize * RATE as usize / 1_000 * 4];
            if voice {
                for beat in &song.beats {
                    let at = *beat as usize * RATE as usize / 1_000;
                    for i in 0..2_000 {
                        let x = (i as f32 * 0.1).sin() * 0.6 * (1.0 - i as f32 / 2_000.0);
                        if let Some(frame) = samples.get_mut((at + i) * 4..(at + i) * 4 + 4) {
                            frame[2] = x;
                            frame[3] = x;
                        }
                    }
                }
            }
            w.write(&samples).unwrap();
            w.finish().unwrap();
        };
        write("v", &v, true);
        write("b", &b, false);
        let (sv, sb) = (sung(&v, 2), sung(&b, 4));
        let path = make(&dir, &Song { id: "v", heard: &v, sung: &sv }, &Song { id: "b", heard: &b, sung: &sb }, |_| true).unwrap();
        let mut reader = super::super::flac::Reader::new(BufReader::new(File::open(&path).unwrap())).unwrap();
        let (mut block, mut left) = (Vec::new(), Vec::new());
        while reader.next(&mut block).unwrap() {
            left.extend(block.iter().step_by(2).copied());
        }
        assert!((left.len() as i64 - 60 * i64::from(RATE)).abs() < 5_000, "as long as the base: {}", left.len());
        // Where each click starts.
        let mut clicks = Vec::new();
        let mut quiet = 0;
        for (i, x) in left.iter().enumerate() {
            if x.abs() > 0.12 {
                if quiet > 6_000 {
                    clicks.push(i as f64 * 1_000.0 / f64::from(RATE));
                }
                quiet = 0;
            } else {
                quiet += 1;
            }
        }
        assert!(clicks.len() > 70, "{}", clicks.len());
        let off = |c: f64| b.beats.iter().map(|x| (f64::from(*x) - c).abs()).fold(f64::MAX, f64::min);
        let worst = clicks.iter().map(|c| off(*c)).fold(0.0, f64::max);
        assert!(worst < 45.0, "{worst} ms off");
        // The bar it is sung from is the one the other is.
        assert!((clicks[0] - f64::from(b.bars[4]) + 2.0 * 60_000.0 / 116.0).abs() < 60.0, "{}", clicks[0]);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn songs_too_far_apart_are_refused_and_half_the_tempo_is_not() {
        let songs = [heard(100.0, 0, 60), heard(143.0, 0, 60), heard(52.0, 0, 60)];
        let levels = songs.each_ref().map(|s| sung(s, 1));
        let song = |i: usize| Song { id: "x", heard: &songs[i], sung: &levels[i] };
        assert!(plan(&song(0), &song(1)).is_err());
        assert_eq!(plan(&song(0), &song(2)).unwrap().each, 2.0);
        assert_eq!(plan(&song(2), &song(0)).unwrap().each, 0.5);
    }
}
