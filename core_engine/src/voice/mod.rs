// core_engine/src/voice/mod.rs
//
//! Taking the voice out of a song, to sing it (docs `serie-6.x/01`).
//!
//! The network is SCNet (Tong et al., *Sparse Compression Network for Music Source Separation*, ICASSP 2024;
//! MIT, weights included), 13 MB, fetched once and checked against its SHA-256. It hears the song eleven
//! seconds at a time, as the real and imaginary parts of its spectrogram, and answers those of its voice; what
//! is left of the song without it is the accompaniment.
//!
//! What comes out is **one file with four channels**: the accompaniment's two and the voice's two. The player
//! mixes them as it goes, so how much of the voice is heard is a slider and not another file, and both are in
//! step by construction, wherever one seeks. To practise, it is **eight** ([`PARTS_ENDING`]): drums, bass, the
//! rest and the voice, two each, which is as many as FLAC holds. The rest is what the other three leave of the
//! song, so all of them together are the song again. The engine, Android and the browser each fold either with
//! the same sum ([`fold`]).

pub mod flac;
pub mod mashup;

use std::collections::BTreeMap;
use std::fs::File;
use std::io::BufWriter;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};

use crate::cores;
use crate::dsp::{self, Kernel};
use crate::env::{storage, Env, EnvError, HttpRequest};
use crate::locked;
use crate::nn::Net;
use crate::pitch;
use crate::resample::{remix, Resampler};

/// What the network was trained at, and what is written.
pub const RATE: u32 = 44_100;
const POINTS: usize = 4_096;
const HOP: usize = 1_024;
const BINS: usize = POINTS / 2 + 1;
/// Frames of the spectrogram it takes, and the samples they are.
const FRAMES: usize = 476;
const SEGMENT: usize = (FRAMES - 1) * HOP;
/// Two segments share this much, and go from one to the other over it: at its edges the network hears only
/// one side of what there is.
const SHARED: usize = RATE as usize;
/// What a segment takes while it is separated.
const EACH_BYTES: u64 = 550_000_000;
/// Threads for each: with more, most of them wait.
const THREADS_EACH: usize = 2;
/// The network answers four sources (drums, bass, the rest, the voice), two channels, two parts each.
const DRUMS: usize = 0;
const BASS: usize = 1;
const VOICE: usize = 3;

/// Every this many milliseconds, how loud the voice is.
pub const LEVEL_MS: usize = 50;
const VOICE_BY: usize = 4;

/// A 32-bit phone takes several times what the song lasts, and has not the memory.
pub const POSSIBLE: bool = cfg!(target_pointer_width = "64");

/// The ending that says a file has the channels of this module: four, or the eight of [`PARTS_ENDING`].
pub const ENDING: &str = ".sing.flac";
/// The ending of those with every part on its own. It ends as [`ENDING`] does, so that whoever asks for that finds both.
pub const PARTS_ENDING: &str = ".parts.sing.flac";

const MODEL_FILE: &str = "scnet-1.onnx";
const MODEL_SHA256: &str = "98228931494151762a1c4ab1ec7899a894b1f81fd4a509921a9d2f9bacc50845";
/// The same bytes in two places: Rustify's own release, and where the conversion was published.
const MODEL_URLS: [&str; 2] = [
    "https://huggingface.co/audiojs/scnet/resolve/e71bcdb42bce1d62b7fae25ba90fcbcf90f73f46/scnet.int8.onnx",
    "https://github.com/PabloSoage/Rustify/releases/download/v6.1.0-beta/scnet.int8.onnx",
];

/// How much of each part is heard, 0 to 1: drums, bass, the rest and the voice.
pub type Mix = [f32; 4];

/// A frame of a separated song as two channels. Of the four-channel ones only the voice comes apart.
pub fn fold(frame: &[f32], mix: &Mix) -> [f32; 2] {
    match *frame {
        [l, r, vl, vr] => [l + vl * mix[3], r + vr * mix[3]],
        _ => frame.as_chunks::<2>().0.iter().zip(mix).fold([0.0; 2], |sum, (x, m)| [sum[0] + x[0] * m, sum[1] + x[1] * m]),
    }
}

pub fn model_path(dir: &Path) -> PathBuf {
    dir.join(MODEL_FILE)
}

/// Whether the network is in `dir` already.
pub fn has_model(dir: &Path) -> bool {
    model_path(dir).is_file()
}

/// Brings the network to `dir` when it is not there. A file that is not the one expected is never kept.
pub async fn fetch_model<E: Env>(dir: &Path) -> Result<(), EnvError> {
    if has_model(dir) {
        return Ok(());
    }
    let mut last = EnvError::Fetch("nowhere to get it from".into());
    for url in MODEL_URLS {
        match E::fetch(HttpRequest::get(url).timeout_ms(120_000)).await {
            Ok(answer) if answer.is_success() => {
                use sha2::Digest;
                let sum: String = sha2::Sha256::digest(&answer.body).iter().map(|b| format!("{b:02x}")).collect();
                if sum != MODEL_SHA256 {
                    last = EnvError::Other("the voice model is not the one expected".into());
                    continue;
                }
                let write = || {
                    std::fs::create_dir_all(dir)?;
                    let part = dir.join(format!("{MODEL_FILE}.part"));
                    std::fs::write(&part, &answer.body)?;
                    std::fs::rename(&part, model_path(dir))
                };
                return write().map_err(|e| EnvError::Storage(e.to_string()));
            }
            Ok(answer) => last = EnvError::Fetch(format!("the voice model: {}", answer.status)),
            Err(e) => last = e,
        }
    }
    Err(last)
}

/// The song's file in `dir`: with every part on its own, or the voice and the rest.
pub fn song_path(dir: &Path, track_id: &str, parts: bool) -> PathBuf {
    dir.join(format!("{}{}", crate::insight::hash_of(track_id), if parts { PARTS_ENDING } else { ENDING }))
}

/// The song's file there is. The one with every part serves for singing too.
pub fn made(dir: &Path, track_id: &str, parts: bool) -> Option<PathBuf> {
    let whole = song_path(dir, track_id, true);
    if whole.is_file() {
        return Some(whole);
    }
    Some(song_path(dir, track_id, false)).filter(|p| !parts && p.is_file())
}

/// One part of a song taken apart (drums, bass, the rest, the voice) as a stereo file of its own, beside the song's: whoever
/// asked for it takes it from there and deletes it.
pub fn part_alone(dir: &Path, track_id: &str, part: usize) -> Result<PathBuf, String> {
    let whole = song_path(dir, track_id, true);
    let to = dir.join(format!("{}.{part}.alone{ENDING}", crate::insight::hash_of(track_id)));
    let write = || {
        let from = std::io::BufReader::with_capacity(1 << 20, std::fs::File::open(&whole)?);
        flac::pair_of(from, part * 2, std::io::BufWriter::new(std::fs::File::create(&to)?))
    };
    write().map_err(|e: std::io::Error| {
        let _ = std::fs::remove_file(&to);
        e.to_string()
    })?;
    Ok(to)
}

/// How loud the voice is every [`LEVEL_MS`], 0 to 255: what says when each word of a line is sung.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Singing {
    pub step_ms: u32,
    pub levels: Vec<u8>,
    /// The note it sings then, in hundredths of a MIDI number; 0 for none. Empty in what was separated before 6.2.
    pub notes: Vec<u16>,
    /// The file it came from, when it was one: how loud to play it is written there.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub came_from: Option<String>,
}

impl Singing {
    /// Whether somebody sings in most of a stretch; none where the voice was never told apart.
    pub fn sings(&self, from_ms: u32, to_ms: u32) -> Option<bool> {
        let step = if self.step_ms == 0 { LEVEL_MS as u32 } else { self.step_ms };
        let from = (from_ms / step) as usize;
        let to = (to_ms / step) as usize;
        let stretch = self.levels.get(from..to.min(self.levels.len()))?;
        (!stretch.is_empty()).then(|| stretch.iter().filter(|l| **l >= mashup::LOUD).count() * 3 > stretch.len())
    }
}

fn levels_key(track_id: &str) -> String {
    format!("singing.{}", crate::insight::hash_of(track_id))
}

pub async fn keep_singing<E: Env>(track_id: &str, singing: &Singing) -> Result<(), EnvError> {
    storage::set_json::<E, _>(&levels_key(track_id), Some(singing)).await
}

/// `None` for a song not separated yet.
pub async fn singing<E: Env>(track_id: &str) -> Option<Singing> {
    storage::get_json::<E, Singing>(&levels_key(track_id)).await.ok().flatten()
}

/// The file whose voice was taken out into the one at `uri`; `None` when it was a stream.
#[cfg(feature = "engine")]
pub async fn came_from<E: Env>(uri: &str) -> Option<String> {
    let hash = uri.strip_suffix(PARTS_ENDING).or_else(|| uri.strip_suffix(ENDING))?.rsplit(['/', '\\']).next()?;
    storage::get_json::<E, Singing>(&format!("singing.{hash}")).await.ok().flatten()?.came_from
}

/// Lets go of the songs heard longest ago until `dir` takes no more than `most` bytes; answers what it takes.
pub fn trim(dir: &Path, most: u64) -> u64 {
    let mut songs: Vec<(std::time::SystemTime, u64, PathBuf)> = std::fs::read_dir(dir)
        .into_iter()
        .flatten()
        .flatten()
        .filter(|f| f.file_name().to_string_lossy().ends_with(ENDING))
        .filter_map(|f| f.metadata().ok().map(|m| (m.modified().unwrap_or(std::time::UNIX_EPOCH), m.len(), f.path())))
        .collect();
    songs.sort();
    let mut total = songs.iter().map(|s| s.1).sum();
    for (_, size, path) in songs {
        if total <= most {
            break;
        }
        if std::fs::remove_file(path).is_ok() {
            total -= size;
        }
    }
    total
}

/// Says the song has just been sung, for [`trim`].
pub fn touch(path: &Path) {
    let _ = File::options().append(true).open(path).and_then(|f| f.set_modified(std::time::SystemTime::now()));
}

/// Separates a song as its samples arrive, writing as it goes.
pub struct Separator {
    net: Arc<Net>,
    kernel: Kernel,
    /// How many segments are separated side by side.
    at_once: usize,
    resampler: Resampler,
    channels: usize,
    /// The song from where the next segment starts, one queue per channel.
    song: [Vec<f32>; 2],
    /// Which of the network's sources are written on their own; the voice is the last.
    sources: &'static [usize],
    /// The end of each of them in the segment before, shared with the next one: two channels per source.
    before: Vec<Vec<f32>>,
    /// `None` once finished.
    out: Option<flac::Writer<BufWriter<File>>>,
    part: PathBuf,
    path: PathBuf,
    levels: Vec<u8>,
    /// The voice alone, at a quarter of the rate: all that a melody needs.
    voice: Vec<f32>,
    /// Samples written, per channel.
    written: u64,
}

fn io(e: std::io::Error) -> String {
    format!("the song without its voice: {e}")
}

impl Separator {
    pub fn new(net: Arc<Net>, rate: u32, channels: usize, path: &Path, parts: bool) -> Result<Separator, String> {
        let sources: &[usize] = if parts { &[DRUMS, BASS, VOICE] } else { &[VOICE] };
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir).map_err(io)?;
        }
        let part = path.with_extension("part");
        let file = BufWriter::new(File::create(&part).map_err(io)?);
        Ok(Separator {
            net,
            kernel: Kernel::best(),
            at_once: at_once(),
            resampler: Resampler::new(rate.max(8_000), RATE, 2),
            channels: channels.max(1),
            song: Default::default(),
            sources,
            before: vec![Vec::new(); sources.len() * 2],
            out: Some(flac::Writer::new(file, RATE, (sources.len() + 1) * 2).map_err(io)?),
            part,
            path: path.to_path_buf(),
            levels: Vec::new(),
            voice: Vec::new(),
            written: 0,
        })
    }

    /// The next interleaved samples. Every ten seconds of them, by [`at_once`], it takes as long as the network does.
    pub fn push(&mut self, samples: &[f32]) -> Result<(), String> {
        let mut stereo = Vec::new();
        remix(samples, self.channels, 2, &mut stereo);
        let mut at_rate = Vec::new();
        self.resampler.process(&stereo, &mut at_rate);
        for frame in at_rate.as_chunks::<2>().0 {
            self.song[0].push(frame[0]);
            self.song[1].push(frame[1]);
        }
        const KEPT: usize = SEGMENT - SHARED;
        // The first by itself: whoever waits sees that it has begun.
        let mut ready = if self.written == 0 { 1 } else { self.at_once };
        while self.song[0].len() >= SEGMENT + KEPT * (ready - 1) {
            self.segments(&vec![KEPT; ready])?;
            ready = self.at_once;
        }
        Ok(())
    }

    /// How much of the song is separated.
    pub fn done_ms(&self) -> u64 {
        self.written * 1000 / u64::from(RATE)
    }

    pub fn finish(mut self) -> Result<Singing, String> {
        let left = self.song[0].len();
        if self.written == 0 && left < RATE as usize {
            return Err("nothing to sing".into());
        }
        // What is left may be several segments, the last of them filled with silence.
        let mut keep = vec![SEGMENT - SHARED; left.saturating_sub(SEGMENT).div_ceil(SEGMENT - SHARED)];
        let rest = left - keep.len() * (SEGMENT - SHARED);
        if rest > 0 {
            keep.push(rest);
        }
        for some in keep.chunks(self.at_once) {
            self.segments(some)?;
        }
        if let Some(out) = self.out.take() {
            out.finish().map_err(io)?;
        }
        std::fs::rename(&self.part, &self.path).map_err(io)?;
        let notes = pitch::notes(&self.voice, RATE / VOICE_BY as u32, LEVEL_MS);
        Ok(Singing { step_ms: LEVEL_MS as u32, levels: std::mem::take(&mut self.levels), notes, came_from: None })
    }

    /// Separates the next segments side by side, filled with silence when there is less left, and writes the first
    /// `keep` samples of each, which is where the next one starts.
    fn segments(&mut self, keep: &[usize]) -> Result<(), String> {
        let (net, kernel, sources) = (&self.net, self.kernel, self.sources);
        let song = &self.song;
        let starts: Vec<usize> = keep.iter().scan(0, |at, k| Some(std::mem::replace(at, *at + k))).collect();
        let answers: Vec<Result<Vec<Vec<f32>>, String>> = std::thread::scope(|s| {
            let working: Vec<_> = starts
                .iter()
                .map(|&from| {
                    let to = (from + SEGMENT).min(song[0].len());
                    s.spawn(move || apart(net, kernel, [&song[0][from..to], &song[1][from..to]], sources))
                })
                .collect();
            working.into_iter().map(|w| w.join().unwrap_or_else(|_| Err("a segment was lost".into()))).collect()
        });
        for (apart, keep) in answers.into_iter().zip(keep) {
            self.write(apart?, *keep)?;
        }
        Ok(())
    }

    /// The next segment, `apart` already: joined to the one before, and its first `keep` samples written.
    fn write(&mut self, mut apart: Vec<Vec<f32>>, keep: usize) -> Result<(), String> {
        for (new, old) in apart.iter_mut().zip(&self.before) {
            for (i, (n, o)) in new.iter_mut().zip(old).enumerate() {
                let x = (i as f32 + 0.5) / old.len() as f32;
                *n = o * (1.0 - x) + *n * x;
            }
        }
        // What none of them is goes just before the voice.
        let width = apart.len() + 2;
        let mut all = Vec::with_capacity(keep * width);
        for i in 0..keep {
            let rest = |c: usize| self.song[c][i] - apart.iter().skip(c).step_by(2).map(|a| a[i]).sum::<f32>();
            let (others, voice) = apart.split_at(apart.len() - 2);
            all.extend(others.iter().map(|a| a[i]));
            all.extend([rest(0), rest(1), voice[0][i], voice[1][i]]);
        }
        if let Some(out) = &mut self.out {
            out.write(&all).map_err(io)?;
        }
        self.written += keep as u64;
        // A segment is whole quarters of a sample but for the last one.
        self.voice.extend(all.chunks_exact(VOICE_BY * width).map(|four| {
            four.chunks_exact(width).map(|f| f[width - 2] + f[width - 1]).sum::<f32>() / (2 * VOICE_BY) as f32
        }));
        let step = RATE as usize * LEVEL_MS / 1000;
        for piece in all.chunks(step * width) {
            let frames = piece.chunks_exact(width);
            let count = frames.len();
            let power = frames.map(|f| f[width - 2] * f[width - 2] + f[width - 1] * f[width - 1]).sum::<f32>() / (count * 2) as f32;
            // In decibels, from -50 up: a voice is heard the same whether it is a loud one or not.
            self.levels.push(((10.0 * power.max(1e-9).log10() + 50.0) * 5.1).clamp(0.0, 255.0) as u8);
        }
        for channel in &mut self.song {
            channel.drain(..keep);
        }
        for (old, new) in self.before.iter_mut().zip(apart) {
            *old = new[keep..(keep + SHARED).min(new.len())].to_vec();
        }
        Ok(())
    }
}

impl Drop for Separator {
    fn drop(&mut self) {
        // Closed first, or Windows does not let go of it. After [`Separator::finish`] there is none.
        self.out = None;
        let _ = std::fs::remove_file(&self.part);
    }
}

/// Segments side by side, by the cores and the memory to spare. One on iOS, which ends an app that takes a gigabyte.
fn at_once() -> usize {
    if cfg!(target_os = "ios") {
        return 1;
    }
    let by_cores = cores::to_spare().div_ceil(THREADS_EACH);
    by_cores.min(cores::that_fit(EACH_BYTES).unwrap_or(4)).clamp(1, 4)
}

/// The asked `sources` in up to [`SEGMENT`] samples of two channels: the two of the first, the two of the next…
fn apart(net: &Net, kernel: Kernel, song: [&[f32]; 2], sources: &[usize]) -> Result<Vec<Vec<f32>>, String> {
    // Both channels in one transform: one is its real part and the other its imaginary one.
    let at = |c: usize, i: isize| -> f32 {
        // The song continues mirrored at both ends, as the network was trained.
        let last = SEGMENT as isize - 1;
        let i = if i < 0 { -i } else if i > last { 2 * last - i } else { i };
        song[c].get(i as usize).copied().unwrap_or(0.0)
    };
    let scale = 1.0 / (POINTS as f32).sqrt();
    let mut input = vec![0f32; 4 * BINS * FRAMES];
    let mut re = vec![0f32; POINTS];
    let mut im = vec![0f32; POINTS];
    for t in 0..FRAMES {
        let from = (t * HOP) as isize - (POINTS / 2) as isize;
        for i in 0..POINTS {
            re[i] = at(0, from + i as isize) * scale;
            im[i] = at(1, from + i as isize) * scale;
        }
        dsp::transform(kernel, &mut re, &mut im, false);
        for k in 0..BINS {
            let j = (POINTS - k) % POINTS;
            let left = ((re[k] + re[j]) / 2.0, (im[k] - im[j]) / 2.0);
            let right = ((im[k] + im[j]) / 2.0, (re[j] - re[k]) / 2.0);
            for (part, x) in [left.0, left.1, right.0, right.1].into_iter().enumerate() {
                input[(part * BINS + k) * FRAMES + t] = x;
            }
        }
    }
    let answer = net.run([1, 4, BINS, FRAMES], input).map_err(|e| e.to_string())?;
    let answer = answer.first().filter(|a| a.len() == 16 * BINS * FRAMES).ok_or("the network answered something else")?;
    Ok(sources.iter().flat_map(|s| sound_of(&answer[s * 4 * BINS * FRAMES..], kernel, song[0].len())).collect())
}

/// `have` samples of the two channels whose spectrogram is `source`.
fn sound_of(source: &[f32], kernel: Kernel, have: usize) -> [Vec<f32>; 2] {
    let scale = 1.0 / (POINTS as f32).sqrt();
    let mut re = vec![0f32; POINTS];
    let mut im = vec![0f32; POINTS];
    let mut out = [vec![0f32; SEGMENT + POINTS], vec![0f32; SEGMENT + POINTS]];
    for t in 0..FRAMES {
        let of = |part: usize, k: usize| source[(part * BINS + k) * FRAMES + t] * scale;
        for k in 0..BINS {
            let (lr, li, rr, ri) = (of(0, k), of(1, k), of(2, k), of(3, k));
            re[k] = lr - ri;
            im[k] = li + rr;
            if k > 0 && k < POINTS / 2 {
                re[POINTS - k] = lr + ri;
                im[POINTS - k] = rr - li;
            }
        }
        dsp::transform(kernel, &mut re, &mut im, true);
        for i in 0..POINTS {
            out[0][t * HOP + i] += re[i];
            out[1][t * HOP + i] += im[i];
        }
    }
    out.map(|o| {
        // The windows are flat, so what overlaps is counted: four of them everywhere but at the ends.
        (0..have)
            .map(|i| {
                let at = i + POINTS / 2;
                let first = (at + 1).saturating_sub(POINTS).div_ceil(HOP);
                let count = (at / HOP).min(FRAMES - 1) + 1 - first;
                o[at] / count as f32
            })
            .collect()
    })
}

/// How a song being separated is going, for the screen.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Progress {
    /// `none`, `working`, `ready` or `failed`.
    pub state: &'static str,
    pub done_ms: u64,
    pub path: Option<String>,
    pub error: Option<String>,
}

#[derive(Default)]
struct Job {
    done_ms: u64,
    error: Option<String>,
    stop: bool,
}

/// The songs being separated and those that could not be, by id.
static JOBS: Mutex<BTreeMap<String, Job>> = Mutex::new(BTreeMap::new());

pub fn progress(dir: &Path, track_id: &str, parts: bool) -> Progress {
    if let Some(path) = made(dir, track_id, parts) {
        return Progress { state: "ready", path: Some(path.to_string_lossy().into_owned()), ..Default::default() };
    }
    match locked(&JOBS).get(track_id) {
        Some(Job { error: Some(e), .. }) => Progress { state: "failed", error: Some(e.clone()), ..Default::default() },
        Some(job) => Progress { state: "working", done_ms: job.done_ms, ..Default::default() },
        None => Progress { state: "none", ..Default::default() },
    }
}

/// Gives up on the song, if it was being separated, and forgets that it failed.
pub fn stop(track_id: &str) {
    let mut jobs = locked(&JOBS);
    match jobs.get_mut(track_id) {
        Some(job) if job.error.is_none() => job.stop = true,
        _ => drop(jobs.remove(track_id)),
    }
}

/// Drops the song without its voice, and when it is sung: another recording is played now.
pub async fn forget<E: Env>(dir: &Path, track_id: &str) {
    stop(track_id);
    for parts in [false, true] {
        let _ = std::fs::remove_file(song_path(dir, track_id, parts));
    }
    let _ = storage::set_json::<E, Singing>(&levels_key(track_id), None).await;
}

/// One song being separated, whoever decodes it: the engine or Android.
pub struct Work {
    track_id: String,
    /// [`Singing::came_from`].
    pub came_from: Option<String>,
    separator: Option<Separator>,
}

impl Work {
    /// `Ok(None)` when the song is being separated already.
    pub fn start(dir: &Path, track_id: &str, rate: u32, channels: usize, parts: bool) -> Result<Option<Work>, String> {
        {
            let mut jobs = locked(&JOBS);
            if jobs.get(track_id).is_some_and(|j| j.error.is_none()) {
                return Ok(None);
            }
            jobs.insert(track_id.to_string(), Job::default());
        }
        let mut work = Work { track_id: track_id.to_string(), came_from: None, separator: None };
        let made = net(dir).and_then(|net| Separator::new(net, rate, channels, &song_path(dir, track_id, parts), parts));
        match made {
            Ok(separator) => {
                work.separator = Some(separator);
                Ok(Some(work))
            }
            Err(e) => Err(work.failed(e)),
        }
    }

    /// One done by somebody else (`far`), which only tells how it goes. `None` when the song is being separated already.
    pub fn elsewhere(track_id: &str) -> Option<Work> {
        let mut jobs = locked(&JOBS);
        if jobs.get(track_id).is_some_and(|j| j.error.is_none()) {
            return None;
        }
        jobs.insert(track_id.to_string(), Job::default());
        Some(Work { track_id: track_id.to_string(), came_from: None, separator: None })
    }

    /// As much of the song as is done; `false` when it was told to stop.
    pub fn told(&self, done_ms: u64) -> bool {
        locked(&JOBS).get_mut(&self.track_id).is_some_and(|job| {
            job.done_ms = done_ms;
            !job.stop
        })
    }

    fn failed(&self, error: String) -> String {
        if let Some(job) = locked(&JOBS).get_mut(&self.track_id) {
            job.error = Some(error.clone());
        }
        error
    }

    /// `false` when it was told to stop: there is no use in going on.
    pub fn push(&mut self, samples: &[f32]) -> Result<bool, String> {
        let Some(separator) = &mut self.separator else { return Ok(false) };
        if let Err(e) = separator.push(samples) {
            return Err(self.failed(e));
        }
        let done = separator.done_ms();
        Ok(locked(&JOBS).get_mut(&self.track_id).is_some_and(|job| {
            job.done_ms = done;
            !job.stop
        }))
    }

    /// The song is over: its file is there and its voice's levels are kept.
    pub fn finish<E: Env>(mut self) -> Result<(), String> {
        let Some(separator) = self.separator.take() else { return Ok(()) };
        match separator.finish() {
            Ok(mut singing) => {
                singing.came_from = self.came_from.take();
                let _ = crate::get_runtime().block_on(storage::set_json::<E, _>(&levels_key(&self.track_id), Some(&singing)));
                Ok(())
            }
            Err(e) => Err(self.failed(e)),
        }
    }

    /// The song could not be decoded: said, so that nobody waits for it.
    pub fn give_up(self, why: &str) {
        self.failed(why.to_string());
    }
}

impl Drop for Work {
    fn drop(&mut self) {
        let mut jobs = locked(&JOBS);
        // A failure stays to be told; anything else is over.
        if jobs.get(&self.track_id).is_some_and(|j| j.error.is_none()) {
            jobs.remove(&self.track_id);
        }
        crate::memory::give_back_soon();
    }
}

/// The network, kept while something is using it: it takes 60 MB, and 500 while it runs.
fn net(dir: &Path) -> Result<Arc<Net>, String> {
    static NET: Mutex<std::sync::Weak<Net>> = Mutex::new(std::sync::Weak::new());
    let mut kept = locked(&NET);
    if let Some(net) = kept.upgrade() {
        return Ok(net);
    }
    let bytes = std::fs::read(model_path(dir)).map_err(|_| "the voice model is not here".to_string())?;
    let crews = at_once();
    let net = Arc::new(Net::from_bytes(bytes, crews, (cores::to_spare() / crews).max(1)).map_err(|e| e.to_string())?);
    *kept = Arc::downgrade(&net);
    Ok(net)
}

/// Decodes `uri` and separates it, on this thread; after whatever song is being separated, since two at once
/// would take the memory of two.
#[cfg(feature = "engine")]
pub fn separate<E: Env + 'static>(dir: &Path, track_id: &str, uri: &str, parts: bool) -> Result<(), String> {
    use crate::engine::{decode::Decoder, source};
    static ONE: Mutex<()> = Mutex::new(());
    let _one = locked(&ONE);
    let opened = source::open::<E>(uri).and_then(|(source, hint)| Decoder::open(source, hint.as_deref()));
    let mut decoder = match opened {
        Ok(decoder) => decoder,
        Err(e) => {
            locked(&JOBS).insert(track_id.to_string(), Job { error: Some(e.to_string()), ..Default::default() });
            return Err(e.to_string());
        }
    };
    let mut block = decoder.next_block();
    // From the sound itself: the header of a mono AAC in an MP4 says two channels, and its copy lasted half.
    let (rate, channels) = match &block {
        Ok(Some(first)) => (first.sample_rate, first.channels),
        _ => (decoder.sample_rate(), decoder.channels()),
    };
    let Some(mut work) = Work::start(dir, track_id, rate, channels, parts)? else { return Ok(()) };
    work.came_from = (!uri.starts_with("http")).then(|| uri.to_string());
    loop {
        match block {
            Ok(Some(samples)) => {
                if !work.push(&samples.samples)? {
                    return Ok(());
                }
                block = decoder.next_block();
            }
            Ok(None) => return work.finish::<E>(),
            Err(e) => {
                work.give_up(&e.to_string());
                return Err(e.to_string());
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_voice_is_as_loud_as_one_asks() {
        assert_eq!(fold(&[0.1, 0.2, 0.4, -0.4], &[1.0, 1.0, 1.0, 0.5]), [0.3, 0.0]);
        // Without its parts there is only the voice to take out.
        assert_eq!(fold(&[0.1, 0.2, 0.4, -0.4], &[0.0; 4]), [0.1, 0.2]);
    }

    #[test]
    fn every_part_is_as_loud_as_one_asks() {
        let frame = [1.0, 2.0, 4.0, 8.0, 16.0, 32.0, 64.0, 128.0];
        assert_eq!(fold(&frame, &[1.0; 4]), [85.0, 170.0]);
        assert_eq!(fold(&frame, &[1.0, 0.0, 0.0, 0.0]), [1.0, 2.0]);
        assert_eq!(fold(&frame, &[0.0, 0.5, 0.0, 1.0]), [66.0, 132.0]);
    }

    #[test]
    fn a_song_in_parts_serves_to_sing_but_not_the_other_way_round() {
        let dir = std::env::temp_dir().join(format!("rustify-parts-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(song_path(&dir, "a", false), [0]).unwrap();
        assert_eq!((progress(&dir, "a", false).state, progress(&dir, "a", true).state), ("ready", "none"));
        std::fs::write(song_path(&dir, "b", true), [0]).unwrap();
        assert_eq!((progress(&dir, "b", false).state, progress(&dir, "b", true).state), ("ready", "ready"));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn the_songs_sung_longest_ago_go_first() {
        let dir = std::env::temp_dir().join(format!("rustify-sing-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        for (i, id) in ["a", "b", "c"].iter().enumerate() {
            let path = song_path(&dir, id, false);
            std::fs::write(&path, [0; 100]).unwrap();
            let at = std::time::UNIX_EPOCH + std::time::Duration::from_secs(1_000 + i as u64);
            File::options().append(true).open(&path).unwrap().set_modified(at).unwrap();
        }
        std::fs::write(dir.join(MODEL_FILE), [0; 500]).unwrap();
        touch(&song_path(&dir, "a", false));
        assert_eq!(trim(&dir, 250), 200);
        assert!(song_path(&dir, "a", false).exists() && !song_path(&dir, "b", false).exists() && has_model(&dir));
        assert_eq!(progress(&dir, "a", false).state, "ready");
        assert_eq!(progress(&dir, "b", false).state, "none");
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
