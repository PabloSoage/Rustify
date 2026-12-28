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
//! step by construction, wherever one seeks. The engine, Android and the browser each fold it with the same
//! sum ([`fold`]).

pub mod flac;

use std::collections::BTreeMap;
use std::fs::File;
use std::io::BufWriter;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};

use crate::dsp::{self, Kernel};
use crate::env::{storage, Env, EnvError, HttpRequest};
use crate::locked;
use crate::nn::{self, Net};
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
/// The network answers four sources, two channels, two parts each; the voice is the last.
const VOICE: usize = 12;

/// Every this many milliseconds, how loud the voice is.
pub const LEVEL_MS: usize = 50;

/// A 32-bit phone takes several times what the song lasts, and has not the memory.
pub const POSSIBLE: bool = cfg!(target_pointer_width = "64");

/// The ending that says a file has the four channels of this module.
pub const ENDING: &str = ".sing.flac";

const MODEL_FILE: &str = "scnet-1.onnx";
const MODEL_SHA256: &str = "98228931494151762a1c4ab1ec7899a894b1f81fd4a509921a9d2f9bacc50845";
/// The same bytes in two places: Rustify's own release, and where the conversion was published.
const MODEL_URLS: [&str; 2] = [
    "https://huggingface.co/audiojs/scnet/resolve/e71bcdb42bce1d62b7fae25ba90fcbcf90f73f46/scnet.int8.onnx",
    "https://github.com/PabloSoage/Rustify/releases/download/v6.1.0-beta/scnet.int8.onnx",
];

/// Four channels as two: the accompaniment and as much of the voice as asked, 0 to 1.
pub fn fold([l, r, vl, vr]: &[f32; 4], voice: f32) -> [f32; 2] {
    [l + vl * voice, r + vr * voice]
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

/// The song's file in `dir`.
pub fn song_path(dir: &Path, track_id: &str) -> PathBuf {
    dir.join(format!("{}{ENDING}", crate::insight::hash_of(track_id)))
}

/// How loud the voice is every [`LEVEL_MS`], 0 to 255: what says when each word of a line is sung.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Singing {
    pub step_ms: u32,
    pub levels: Vec<u8>,
    /// The file it came from, when it was one: how loud to play it is written there.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub came_from: Option<String>,
}

fn levels_key(track_id: &str) -> String {
    format!("singing.{}", crate::insight::hash_of(track_id))
}

/// `None` for a song not separated yet.
pub async fn singing<E: Env>(track_id: &str) -> Option<Singing> {
    storage::get_json::<E, Singing>(&levels_key(track_id)).await.ok().flatten()
}

/// The file whose voice was taken out into the one at `uri`; `None` when it was a stream.
#[cfg(feature = "engine")]
pub async fn came_from<E: Env>(uri: &str) -> Option<String> {
    let hash = uri.strip_suffix(ENDING)?.rsplit(['/', '\\']).next()?;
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
    resampler: Resampler,
    channels: usize,
    /// The song from where the next segment starts, one queue per channel.
    song: [Vec<f32>; 2],
    /// The end of the voice of the segment before, shared with the next one.
    before: [Vec<f32>; 2],
    /// `None` once finished.
    out: Option<flac::Writer<BufWriter<File>>>,
    part: PathBuf,
    path: PathBuf,
    levels: Vec<u8>,
    /// Samples written, per channel.
    written: u64,
}

fn io(e: std::io::Error) -> String {
    format!("the song without its voice: {e}")
}

impl Separator {
    pub fn new(net: Arc<Net>, rate: u32, channels: usize, path: &Path) -> Result<Separator, String> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir).map_err(io)?;
        }
        let part = path.with_extension("part");
        let file = BufWriter::new(File::create(&part).map_err(io)?);
        Ok(Separator {
            net,
            kernel: Kernel::best(),
            resampler: Resampler::new(rate.max(8_000), RATE, 2),
            channels: channels.max(1),
            song: Default::default(),
            before: Default::default(),
            out: Some(flac::Writer::new(file, RATE, 4).map_err(io)?),
            part,
            path: path.to_path_buf(),
            levels: Vec::new(),
            written: 0,
        })
    }

    /// The next interleaved samples. Every ten seconds of them it takes as long as the network does.
    pub fn push(&mut self, samples: &[f32]) -> Result<(), String> {
        let mut stereo = Vec::new();
        remix(samples, self.channels, 2, &mut stereo);
        let mut at_rate = Vec::new();
        self.resampler.process(&stereo, &mut at_rate);
        for frame in at_rate.as_chunks::<2>().0 {
            self.song[0].push(frame[0]);
            self.song[1].push(frame[1]);
        }
        while self.song[0].len() >= SEGMENT {
            self.segment(SEGMENT - SHARED)?;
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
        if left > 0 {
            self.segment(left)?;
        }
        if let Some(out) = self.out.take() {
            out.finish().map_err(io)?;
        }
        std::fs::rename(&self.part, &self.path).map_err(io)?;
        Ok(Singing { step_ms: LEVEL_MS as u32, levels: std::mem::take(&mut self.levels), came_from: None })
    }

    /// Separates the next segment, filled with silence when there is less left, and writes its first `keep` samples.
    fn segment(&mut self, keep: usize) -> Result<(), String> {
        let have = self.song[0].len().min(SEGMENT);
        let mut voice = voice_of(&self.net, self.kernel, [&self.song[0][..have], &self.song[1][..have]])?;
        for (new, old) in voice.iter_mut().zip(&self.before) {
            for (i, (n, o)) in new.iter_mut().zip(old).enumerate() {
                let x = (i as f32 + 0.5) / old.len() as f32;
                *n = o * (1.0 - x) + *n * x;
            }
        }
        let mut four = Vec::with_capacity(keep * 4);
        for (i, (&vl, &vr)) in voice[0].iter().zip(&voice[1]).take(keep).enumerate() {
            four.extend([self.song[0][i] - vl, self.song[1][i] - vr, vl, vr]);
        }
        if let Some(out) = &mut self.out {
            out.write(&four).map_err(io)?;
        }
        self.written += keep as u64;
        let step = RATE as usize * LEVEL_MS / 1000;
        for piece in four.chunks(step * 4) {
            let power = piece.as_chunks::<4>().0.iter().map(|f| f[2] * f[2] + f[3] * f[3]).sum::<f32>() / (piece.len() / 2) as f32;
            // In decibels, from -50 up: a voice is heard the same whether it is a loud one or not.
            self.levels.push(((10.0 * power.max(1e-9).log10() + 50.0) * 5.1).clamp(0.0, 255.0) as u8);
        }
        for (channel, (old, new)) in self.song.iter_mut().zip(self.before.iter_mut().zip(voice)) {
            channel.drain(..keep);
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

/// The voice in up to [`SEGMENT`] samples of two channels.
fn voice_of(net: &Net, kernel: Kernel, song: [&[f32]; 2]) -> Result<[Vec<f32>; 2], String> {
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
    let voice = answer.first().filter(|a| a.len() == 16 * BINS * FRAMES).ok_or("the network answered something else")?;
    let voice = &voice[VOICE * BINS * FRAMES..];
    let mut out = [vec![0f32; SEGMENT + POINTS], vec![0f32; SEGMENT + POINTS]];
    for t in 0..FRAMES {
        let of = |part: usize, k: usize| voice[(part * BINS + k) * FRAMES + t] * scale;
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
    let have = song[0].len();
    Ok(out.map(|o| {
        // The windows are flat, so what overlaps is counted: four of them everywhere but at the ends.
        (0..have)
            .map(|i| {
                let at = i + POINTS / 2;
                let first = (at + 1).saturating_sub(POINTS).div_ceil(HOP);
                let count = (at / HOP).min(FRAMES - 1) + 1 - first;
                o[at] / count as f32
            })
            .collect()
    }))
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

pub fn progress(dir: &Path, track_id: &str) -> Progress {
    let path = song_path(dir, track_id);
    if path.is_file() {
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
    let _ = std::fs::remove_file(song_path(dir, track_id));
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
    pub fn start(dir: &Path, track_id: &str, rate: u32, channels: usize) -> Result<Option<Work>, String> {
        {
            let mut jobs = locked(&JOBS);
            if jobs.get(track_id).is_some_and(|j| j.error.is_none()) {
                return Ok(None);
            }
            jobs.insert(track_id.to_string(), Job::default());
        }
        let mut work = Work { track_id: track_id.to_string(), came_from: None, separator: None };
        let made = net(dir).and_then(|net| Separator::new(net, rate, channels, &song_path(dir, track_id)));
        match made {
            Ok(separator) => {
                work.separator = Some(separator);
                Ok(Some(work))
            }
            Err(e) => Err(work.failed(e)),
        }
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
    let net = Arc::new(Net::from_bytes(bytes, nn::spare_threads()).map_err(|e| e.to_string())?);
    *kept = Arc::downgrade(&net);
    Ok(net)
}

/// Decodes `uri` and separates it, on this thread; after whatever song is being separated, since two at once
/// would take the memory of two.
#[cfg(feature = "engine")]
pub fn separate<E: Env + 'static>(dir: &Path, track_id: &str, uri: &str) -> Result<(), String> {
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
    let Some(mut work) = Work::start(dir, track_id, rate, channels)? else { return Ok(()) };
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
        assert_eq!(fold(&[0.1, 0.2, 0.4, -0.4], 0.5), [0.3, 0.0]);
        assert_eq!(fold(&[0.1, 0.2, 0.4, -0.4], 0.0), [0.1, 0.2]);
    }

    #[test]
    fn the_songs_sung_longest_ago_go_first() {
        let dir = std::env::temp_dir().join(format!("rustify-sing-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        for (i, id) in ["a", "b", "c"].iter().enumerate() {
            let path = song_path(&dir, id);
            std::fs::write(&path, [0; 100]).unwrap();
            let at = std::time::UNIX_EPOCH + std::time::Duration::from_secs(1_000 + i as u64);
            File::options().append(true).open(&path).unwrap().set_modified(at).unwrap();
        }
        std::fs::write(dir.join(MODEL_FILE), [0; 500]).unwrap();
        touch(&song_path(&dir, "a"));
        assert_eq!(trim(&dir, 250), 200);
        assert!(song_path(&dir, "a").exists() && !song_path(&dir, "b").exists() && has_model(&dir));
        assert_eq!(progress(&dir, "a").state, "ready");
        assert_eq!(progress(&dir, "b").state, "none");
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
