// core_engine/src/session.rs
//
//! A long recording taken as the songs it is made of: a DJ's set, a concert, the side of a tape. Who plays in it is asked
//! every so often, its silences are noted, a `.cue` can say it all; and it can be cut into a file for each.

use std::fs::File;
use std::io::BufWriter;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use serde::{Deserialize, Serialize};

use crate::env::{storage, Env, EnvError};
use crate::locked;
use crate::recognize::{self, Found};
use crate::resample::{remix, Resampler};
use crate::voice::flac;

/// One song of the recording.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Chapter {
    pub start_ms: u32,
    pub title: String,
    pub artist: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub isrc: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub image: String,
}

fn key_of(track_id: &str) -> String {
    format!("session.{}", crate::insight::hash_of(track_id))
}

pub async fn chapters<E: Env>(track_id: &str) -> Vec<Chapter> {
    storage::get_json::<E, Vec<Chapter>>(&key_of(track_id)).await.ok().flatten().unwrap_or_default()
}

pub async fn keep<E: Env>(track_id: &str, chapters: &[Chapter]) -> Result<(), EnvError> {
    storage::set_json::<E, _>(&key_of(track_id), if chapters.is_empty() { None } else { Some(&chapters) }).await
}

/// How often it is asked what plays, and what is listened to each time.
const EVERY_MS: u32 = 40_000;
const LOOK_MS: u32 = 12_000;
/// Between one question and the next: nobody likes to be asked all at once.
const PAUSE_MS: u64 = 700;

/// Who was heard at each moment.
type Heard = Vec<(u32, Option<Found>)>;

/// The songs from who was heard at each moment. One heard once between two of another is a mistake or a sample.
pub fn songs(heard: &[(u32, Option<Found>)]) -> Vec<Chapter> {
    let same = |a: &Found, b: &Found| a.title.eq_ignore_ascii_case(&b.title) && a.artist.eq_ignore_ascii_case(&b.artist);
    let known: Vec<(usize, u32, &Found)> = heard.iter().enumerate().filter_map(|(i, (at, f))| Some((i, *at, f.as_ref()?))).collect();
    let mut out: Vec<(usize, Chapter, &Found)> = Vec::new();
    for (n, (i, at, found)) in known.iter().enumerate() {
        let last = out.last();
        if let Some((_, _, before)) = last {
            if same(before, found) {
                continue;
            }
            if known.get(n + 1).is_some_and(|(_, _, after)| same(before, after)) {
                continue;
            }
        }
        // It began somewhere between the look before and this one.
        let start_ms = if *i == 0 { 0 } else { heard[i - 1].0 / 2 + at / 2 };
        let chapter = Chapter { start_ms, title: found.title.clone(), artist: found.artist.clone(), isrc: found.isrc.clone(), image: found.image.clone() };
        out.push((*i, chapter, found));
    }
    out.into_iter().map(|(_, c, _)| c).collect()
}

/// Each start moved to a silence nearby, where there is one.
pub fn snapped(mut chapters: Vec<Chapter>, silences: &[u32]) -> Vec<Chapter> {
    for c in chapters.iter_mut().skip(1) {
        if let Some(s) = silences.iter().min_by_key(|s| s.abs_diff(c.start_ms)).filter(|s| s.abs_diff(c.start_ms) <= EVERY_MS) {
            c.start_ms = *s;
        }
    }
    chapters.dedup_by_key(|c| c.start_ms);
    chapters
}

/// Where sound comes back after having gone.
struct Silences {
    rate: u32,
    channels: usize,
    /// (samples, sum of squares) of the block that goes on.
    block: (usize, f64),
    at: u64,
    quiet: u32,
    found: Vec<u32>,
}

/// Quieter than this, in blocks of so many ms, for as long as this.
const QUIET: f64 = 0.0025;
const BLOCK_MS: u32 = 20;
const SILENCE_MS: u32 = 700;
/// Two songs do not start closer than this.
const SHORTEST_MS: u32 = 25_000;

impl Silences {
    fn push(&mut self, samples: &[f32]) {
        let whole = (self.rate * BLOCK_MS / 1_000) as usize * self.channels;
        for x in samples {
            self.block.0 += 1;
            self.block.1 += f64::from(*x) * f64::from(*x);
            if self.block.0 < whole {
                continue;
            }
            let loud = (self.block.1 / whole as f64).sqrt() >= QUIET;
            self.block = (0, 0.0);
            if !loud {
                self.quiet += BLOCK_MS;
            } else {
                let at = self.at as u32;
                if self.quiet >= SILENCE_MS && at > SHORTEST_MS && self.found.last().is_none_or(|l| at - l > SHORTEST_MS) {
                    self.found.push(at);
                }
                self.quiet = 0;
            }
            self.at += u64::from(BLOCK_MS);
        }
    }
}

/// How it goes, for a screen.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Progress {
    pub running: bool,
    pub done_ms: u32,
    /// Found so far.
    pub chapters: Vec<Chapter>,
    /// The files written, when it is being cut.
    pub files: Vec<String>,
    pub error: Option<String>,
    #[serde(skip)]
    stop: bool,
}

static NOW: Mutex<Option<(String, Progress)>> = Mutex::new(None);

pub fn progress(track_id: &str) -> Progress {
    locked(&NOW).as_ref().filter(|n| n.0 == track_id).map(|n| n.1.clone()).unwrap_or_default()
}

pub fn stop() {
    if let Some((_, now)) = locked(&NOW).as_mut() {
        now.stop = true;
    }
}

/// What is asked of it: with `cuts` it is cut there, into `dir`; without, it is listened to.
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Ask {
    pub track_id: String,
    pub album: String,
    pub dir: String,
    pub cuts: Vec<Chapter>,
}

enum Doing {
    Listening {
        silences: Silences,
        to_16k: Resampler,
        mono: Vec<f32>,
        ready: Vec<f32>,
        /// The look that goes on, and when the next one starts.
        look: Vec<i16>,
        next_ms: u32,
        asks: Option<std::sync::mpsc::Sender<(u32, Vec<i16>)>>,
        asker: Option<std::thread::JoinHandle<Heard>>,
        passed: u64,
    },
    Cutting {
        /// The one being written, and which it is.
        out: Option<flac::Writer<BufWriter<File>>>,
        n: usize,
        written: Vec<PathBuf>,
    },
}

/// A recording going through, whoever decodes it.
pub struct Work {
    ask: Ask,
    rate: u32,
    channels: usize,
    frames: u64,
    doing: Doing,
}

impl Work {
    /// `None` while another goes through.
    pub fn start<E: Env + 'static>(ask: Ask, rate: u32, channels: usize) -> Option<Work> {
        let mut now = locked(&NOW);
        if now.as_ref().is_some_and(|n| n.1.running) {
            return None;
        }
        *now = Some((ask.track_id.clone(), Progress { running: true, ..Default::default() }));
        drop(now);
        let doing = if ask.cuts.is_empty() {
            let (asks, asked) = std::sync::mpsc::channel::<(u32, Vec<i16>)>();
            let id = ask.track_id.clone();
            let asker = std::thread::Builder::new().name("session".into()).spawn(move || who_plays::<E>(&id, asked)).ok()?;
            Doing::Listening {
                silences: Silences { rate, channels, block: (0, 0.0), at: 0, quiet: 0, found: Vec::new() },
                to_16k: Resampler::new(rate, recognize::RATE, 1),
                mono: Vec::new(),
                ready: Vec::new(),
                look: Vec::new(),
                // Not from its first second: that is often applause.
                next_ms: 6_000,
                asks: Some(asks),
                asker: Some(asker),
                passed: 0,
            }
        } else {
            Doing::Cutting { out: None, n: 0, written: Vec::new() }
        };
        Some(Work { ask, rate, channels, frames: 0, doing })
    }

    /// Interleaved samples, -1..1; false when it was told to stop.
    pub fn push(&mut self, samples: &[f32]) -> Result<bool, String> {
        match &mut self.doing {
            Doing::Listening { silences, to_16k, mono, ready, look, next_ms, asks, passed, .. } => {
                silences.push(samples);
                mono.clear();
                ready.clear();
                remix(samples, self.channels, 1, mono);
                to_16k.process(mono, ready);
                for x in ready.iter() {
                    let ms = (*passed * 1_000 / u64::from(recognize::RATE)) as u32;
                    *passed += 1;
                    if ms < *next_ms {
                        continue;
                    }
                    look.push((x * 32_767.0).clamp(-32_768.0, 32_767.0) as i16);
                    if look.len() >= (LOOK_MS / 1_000 * recognize::RATE) as usize {
                        if let Some(asks) = asks {
                            let _ = asks.send((*next_ms, std::mem::take(look)));
                        }
                        *next_ms += EVERY_MS;
                    }
                }
            }
            Doing::Cutting { out, n, written } => {
                let mut left = samples;
                let mut at = self.frames;
                while !left.is_empty() {
                    let start = |i: usize| self.ask.cuts.get(i).map(|c| u64::from(c.start_ms) * u64::from(self.rate) / 1_000);
                    if start(*n).is_some_and(|s| s <= at) {
                        if let Some(done) = out.take() {
                            done.finish().map_err(|e| e.to_string())?;
                        }
                        let path = file_of(&self.ask, *n);
                        *out = Some(writer(&path, &self.ask, *n, self.rate, self.channels).map_err(|e| format!("{}: {e}", path.display()))?);
                        written.push(path);
                        *n += 1;
                        continue;
                    }
                    let frames = (left.len() / self.channels) as u64;
                    let until = start(*n).map_or(frames, |s| (s - at).min(frames));
                    let (these, rest) = left.split_at(until as usize * self.channels);
                    if let Some(out) = out {
                        out.write(these).map_err(|e| e.to_string())?;
                    }
                    left = if until == 0 { &[] } else { rest };
                    at += until;
                }
            }
        }
        self.frames += (samples.len() / self.channels) as u64;
        let done = (self.frames * 1_000 / u64::from(self.rate)) as u32;
        Ok(locked(&NOW).as_mut().is_some_and(|(_, now)| {
            now.done_ms = done;
            !now.stop
        }))
    }

    /// The recording is over. What was heard of it is kept.
    pub fn finish<E: Env>(mut self) -> Result<(), String> {
        let ended = match &mut self.doing {
            Doing::Listening { silences, asks, asker, .. } => {
                asks.take();
                let heard = asker.take().and_then(|a| a.join().ok()).unwrap_or_default();
                let mut found = snapped(songs(&heard), &silences.found);
                if found.is_empty() {
                    // Nobody knew any: at least where each starts.
                    found = std::iter::once(0).chain(silences.found.iter().copied()).map(|start_ms| Chapter { start_ms, ..Default::default() }).collect();
                }
                if found.len() > 1 || !found[0].title.is_empty() {
                    let _ = crate::get_runtime().block_on(keep::<E>(&self.ask.track_id, &found));
                }
                told(|now| now.chapters = found);
                Ok(())
            }
            Doing::Cutting { out, written, .. } => {
                let files = written.iter().map(|p| p.to_string_lossy().into_owned()).collect();
                told(|now| now.files = files);
                out.take().map_or(Ok(()), |o| o.finish()).map_err(|e| e.to_string())
            }
        };
        ended.map_err(|e| self.failed(e))
    }

    fn failed(&self, why: String) -> String {
        told(|now| now.error = Some(why.clone()));
        why
    }

    pub fn give_up(self, why: &str) {
        self.failed(why.into());
    }
}

impl Drop for Work {
    fn drop(&mut self) {
        // Half a file is not a song.
        if let Doing::Cutting { out: Some(_), written, .. } = &self.doing {
            if let Some(last) = written.last() {
                let _ = std::fs::remove_file(last);
            }
        }
        told(|now| now.running = false);
    }
}

fn told(change: impl FnOnce(&mut Progress)) {
    if let Some((_, now)) = locked(&NOW).as_mut() {
        change(now);
    }
}

fn who_plays<E: Env>(track_id: &str, asked: std::sync::mpsc::Receiver<(u32, Vec<i16>)>) -> Heard {
    let mut heard = Vec::new();
    let mut unanswered = 0;
    for (at, samples) in asked {
        if progress(track_id).stop {
            break;
        }
        // Three times without an answer, and there is no network: the silences will have to do.
        let found = if unanswered >= 3 { Ok(None) } else { crate::get_runtime().block_on(recognize::who::<E>(&samples)) };
        unanswered = if found.is_err() { unanswered + 1 } else { unanswered };
        heard.push((at, found.unwrap_or_default()));
        let so_far = songs(&heard);
        told(|now| now.chapters = so_far);
        std::thread::sleep(std::time::Duration::from_millis(PAUSE_MS));
    }
    heard
}

/// `03 - Title.flac`, with nothing in it a file system refuses.
fn file_of(ask: &Ask, n: usize) -> PathBuf {
    let cut = &ask.cuts[n];
    let name = [cut.artist.as_str(), cut.title.as_str()].iter().filter(|s| !s.is_empty()).copied().collect::<Vec<_>>().join(" - ");
    let name: String = name.chars().map(|c| if c.is_control() || "\\/:*?\"<>|".contains(c) { '_' } else { c }).take(120).collect();
    let name = name.trim_end_matches(['.', ' ']);
    Path::new(&ask.dir).join(if name.is_empty() { format!("{:02}.flac", n + 1) } else { format!("{:02} - {name}.flac", n + 1) })
}

fn writer(path: &Path, ask: &Ask, n: usize, rate: u32, channels: usize) -> std::io::Result<flac::Writer<BufWriter<File>>> {
    std::fs::create_dir_all(&ask.dir)?;
    // Never over a file that was there.
    let file = File::options().write(true).create_new(true).open(path)?;
    let cut = &ask.cuts[n];
    let number = (n + 1).to_string();
    let tags = [("TITLE", cut.title.as_str()), ("ARTIST", &cut.artist), ("ALBUM", &ask.album), ("ISRC", &cut.isrc), ("TRACKNUMBER", &number)];
    flac::Writer::with_tags(BufWriter::new(file), rate, channels, &tags.into_iter().filter(|t| !t.1.is_empty()).collect::<Vec<_>>())
}

/// Decodes `uri` for [`Work`], on this thread.
#[cfg(feature = "engine")]
pub fn go_through<E: Env + 'static>(ask: Ask, uri: &str) -> Result<(), String> {
    use crate::engine::{decode::Decoder, source};
    let id = ask.track_id.clone();
    let failed = |why: String| {
        *locked(&NOW) = Some((id.clone(), Progress { error: Some(why.clone()), ..Default::default() }));
        why
    };
    let (source, hint) = source::open::<E>(uri).map_err(|e| failed(e.to_string()))?;
    let mut decoder = Decoder::open(source, hint.as_deref()).map_err(|e| failed(e.to_string()))?;
    let mut work: Option<Work> = None;
    loop {
        match decoder.next_block() {
            Ok(Some(block)) => {
                if work.is_none() {
                    work = Work::start::<E>(ask.clone(), block.sample_rate, block.channels);
                }
                let Some(work) = &mut work else { return Err("another goes through".into()) };
                match work.push(&block.samples) {
                    Ok(true) => {}
                    Ok(false) => return Ok(()),
                    Err(e) => return Err(work.failed(e)),
                }
            }
            Ok(None) => return work.map_or(Err("no sound".into()), |w| w.finish::<E>()),
            Err(e) => {
                let e = e.to_string();
                match work {
                    Some(work) => work.give_up(&e),
                    None => drop(failed(e.clone())),
                }
                return Err(e);
            }
        }
    }
}

/// The songs a `.cue` tells of.
pub fn read_cue(text: &str) -> Vec<Chapter> {
    let unquoted = |s: &str| s.trim().trim_matches('"').to_string();
    let mut out: Vec<Chapter> = Vec::new();
    let mut by = String::new();
    // Between a TRACK and the next; before the first, what is said is of the whole.
    let mut track = false;
    let mut timed = false;
    for line in text.trim_start_matches('\u{feff}').lines() {
        let (word, rest) = line.trim().split_once(char::is_whitespace).unwrap_or((line.trim(), ""));
        match word.to_ascii_uppercase().as_str() {
            "TRACK" => {
                if track && !timed {
                    out.pop();
                }
                track = true;
                timed = false;
                out.push(Chapter { artist: by.clone(), ..Default::default() });
            }
            "TITLE" if track => if let Some(c) = out.last_mut() { c.title = unquoted(rest) },
            "PERFORMER" if track => if let Some(c) = out.last_mut() { c.artist = unquoted(rest) },
            "PERFORMER" => by = unquoted(rest),
            "ISRC" => if let Some(c) = out.last_mut() { c.isrc = unquoted(rest) },
            "INDEX" => {
                let Some((n, at)) = rest.trim().split_once(char::is_whitespace) else { continue };
                // 00 is the gap before the song, and 01 the song.
                let parts: Vec<u32> = at.trim().split(':').filter_map(|p| p.parse().ok()).collect();
                if let (Ok(1), [m, s, f], Some(c)) = (n.parse::<u32>(), parts.as_slice(), out.last_mut()) {
                    c.start_ms = (m.saturating_mul(60).saturating_add(*s)).saturating_mul(1_000).saturating_add(f * 1_000 / 75);
                    timed = true;
                }
            }
            _ => {}
        }
    }
    if track && !timed {
        out.pop();
    }
    out.sort_by_key(|c| c.start_ms);
    out
}

/// A `.cue` for the recording in `file`.
pub fn write_cue(file: &str, title: &str, chapters: &[Chapter]) -> String {
    let safe = |s: &str| s.replace(['"', '\n', '\r'], "'");
    let mut out = format!("TITLE \"{}\"\nFILE \"{}\" WAVE\n", safe(title), safe(file));
    for (i, c) in chapters.iter().enumerate() {
        let frames = u64::from(c.start_ms) * 75 / 1_000;
        out += &format!("  TRACK {:02} AUDIO\n    TITLE \"{}\"\n    PERFORMER \"{}\"\n", i + 1, safe(&c.title), safe(&c.artist));
        out += &format!("    INDEX 01 {:02}:{:02}:{:02}\n", frames / 75 / 60, frames / 75 % 60, frames % 75);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn found(title: &str) -> Option<Found> {
        Some(Found { title: title.into(), artist: "X".into(), ..Default::default() })
    }

    #[test]
    fn who_was_heard_becomes_the_songs() {
        let heard: Vec<_> = [found("a"), found("a"), None, found("a"), found("b"), found("c"), found("b"), None, found("d")]
            .into_iter().enumerate().map(|(i, f)| (6_000 + i as u32 * 40_000, f)).collect();
        let list = songs(&heard);
        assert_eq!(list.iter().map(|c| c.title.as_str()).collect::<Vec<_>>(), ["a", "b", "d"], "c was a mistake");
        assert_eq!(list[0].start_ms, 0);
        assert_eq!(list[1].start_ms, 146_000);
        assert_eq!(snapped(list, &[150_000, 900_000])[1].start_ms, 150_000);
    }

    #[test]
    fn a_cue_goes_out_and_comes_back() {
        let list = vec![
            Chapter { start_ms: 0, title: "One".into(), artist: "A".into(), ..Default::default() },
            Chapter { start_ms: 3_723_040, title: "Two".into(), artist: "B".into(), ..Default::default() },
        ];
        assert_eq!(read_cue(&write_cue("set.mp3", "Set", &list)), list);
        let other = "\u{feff}PERFORMER \"DJ\"\r\nFILE \"x.wav\" WAVE\r\n  TRACK 01 AUDIO\r\n    TITLE \"T\"\r\n    INDEX 00 00:00:00\r\n    INDEX 01 00:02:37\r\n  TRACK 02 AUDIO\r\n    TITLE \"No time\"\r\n";
        assert_eq!(read_cue(other), [Chapter { start_ms: 2_493, title: "T".into(), artist: "DJ".into(), ..Default::default() }]);
        assert!(read_cue("nothing of the kind").is_empty());
    }

    /// Two tones with a second of silence between them, cut where the second starts.
    #[test]
    fn a_recording_is_cut_where_it_is_told() {
        let _guard = crate::env::mock::lock_and_reset();
        use crate::env::mock::MockEnv;
        let dir = std::env::temp_dir().join(format!("rustify-cut-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        const RATE: u32 = 8_000;
        let tone = |hz: f32, s: u32| (0..RATE * s).flat_map(move |i| [(i as f32 * hz * std::f32::consts::TAU / RATE as f32).sin() * 0.4; 2]);
        let whole: Vec<f32> = tone(300.0, 30).chain(std::iter::repeat_n(0.0, RATE as usize * 2)).chain(tone(500.0, 31)).collect();
        let mut silences = Silences { rate: RATE, channels: 2, block: (0, 0.0), at: 0, quiet: 0, found: Vec::new() };
        whole.chunks(999).for_each(|c| silences.push(c));
        assert_eq!(silences.found, [31_000]);
        let cuts = vec![Chapter { title: "A/B?".into(), ..Default::default() }, Chapter { start_ms: 31_000, title: "Two".into(), artist: "X".into(), ..Default::default() }];
        let ask = Ask { track_id: "s".into(), dir: dir.to_string_lossy().into(), cuts, album: "Live".into() };
        let mut work = Work::start::<MockEnv>(ask.clone(), RATE, 2).unwrap();
        assert!(Work::start::<MockEnv>(ask.clone(), RATE, 2).is_none(), "one at a time");
        for c in whole.chunks(4_096) {
            assert!(work.push(c).unwrap());
        }
        work.finish::<MockEnv>().unwrap();
        let state = progress("s");
        assert_eq!((state.running, state.done_ms, state.files.len()), (false, 62_000, 2));
        assert!(state.files[0].ends_with("01 - A_B_.flac"), "{:?}", state.files);
        let size = |i: usize| std::fs::metadata(&state.files[i]).unwrap().len();
        assert!(size(0) > 10_000 && size(1) > 10_000);
        // What is there is never written over.
        let mut again = Work::start::<MockEnv>(ask, RATE, 2).unwrap();
        assert!(again.push(&whole[..4_096]).is_err());
        drop(again);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
