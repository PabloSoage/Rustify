// core_engine/src/recognize.rs
//
// What song is this: twelve seconds of microphone to a fingerprint, and the fingerprint to Shazam. The
// recording never leaves the device; what is sent is where the spectrum peaks, which no sound can be
// made from again.
//
// The fingerprint is Shazam's own, as the SongRec project (GPL-3.0) worked it out and documented it: an
// FFT of 2048 every 128 samples at 16 kHz, the peaks that stand out among their neighbours in time and
// frequency, in four bands, delta-encoded.

use crate::env::{Env, EnvError, HttpRequest};
use crate::feeds;
use base64::Engine as _;
use serde::Serialize;
use serde_json::{json, Value};

pub const RATE: u32 = 16_000;
const SIZE: usize = 2_048;
const BINS: usize = SIZE / 2 + 1;
const HOP: usize = 128;
/// Spectra kept to look around a peak: a ring, so its size is a power of two.
const KEPT: usize = 256;
const BANDS: usize = 4;

#[derive(Clone, Copy)]
struct Peak {
    pass: u32,
    magnitude: u16,
    bin: u16,
}

/// Power spectra, by the fast Fourier transform.
struct Fft {
    window: Vec<f32>,
    turns: Vec<(f32, f32)>,
}

impl Fft {
    fn new() -> Self {
        let circle = |i: usize, n: usize| 2.0 * std::f64::consts::PI * i as f64 / n as f64;
        Fft {
            window: (1..=SIZE).map(|i| (0.5 - 0.5 * circle(i, SIZE + 1).cos()) as f32).collect(),
            turns: (0..SIZE / 2).map(|i| (circle(i, SIZE).cos() as f32, -circle(i, SIZE).sin() as f32)).collect(),
        }
    }

    fn power(&self, samples: impl Iterator<Item = f32>) -> [f32; BINS] {
        let mut a = vec![(0f32, 0f32); SIZE];
        for (i, (sample, window)) in samples.zip(&self.window).enumerate() {
            a[i.reverse_bits() >> (usize::BITS - SIZE.trailing_zeros())].0 = sample * window;
        }
        let mut half = 1;
        while half < SIZE {
            for block in a.chunks_exact_mut(half * 2) {
                let (low, high) = block.split_at_mut(half);
                for (k, (x, y)) in low.iter_mut().zip(high).enumerate() {
                    let (c, s) = self.turns[k * (SIZE / 2 / half)];
                    let turned = (y.0 * c - y.1 * s, y.0 * s + y.1 * c);
                    *y = (x.0 - turned.0, x.1 - turned.1);
                    *x = (x.0 + turned.0, x.1 + turned.1);
                }
            }
            half *= 2;
        }
        std::array::from_fn(|i| ((a[i].0 * a[i].0 + a[i].1 * a[i].1) / (1 << 17) as f32).max(1e-10))
    }
}

/// The peaks of mono 16-bit audio at [`RATE`], by band.
fn peaks(samples: &[i16]) -> [Vec<Peak>; BANDS] {
    let fft = Fft::new();
    let mut heard = [0f32; SIZE];
    let mut spectra = vec![[0f32; BINS]; KEPT];
    // The same, each value raised to the highest near it: what a peak has to stand above.
    let mut spread = vec![[0f32; BINS]; KEPT];
    let mut found: [Vec<Peak>; BANDS] = Default::default();
    for (n, hop) in samples.as_chunks::<HOP>().0.iter().enumerate() {
        let at = n * HOP % SIZE;
        for (slot, sample) in heard[at..at + HOP].iter_mut().zip(hop) {
            *slot = *sample as f32;
        }
        let from = (n + 1) * HOP % SIZE;
        let now = fft.power(heard[from..].iter().chain(&heard[..from]).copied());
        spectra[n % KEPT] = now;
        let mut wide = now;
        for i in 0..BINS - 2 {
            wide[i] = now[i].max(now[i + 1]).max(now[i + 2]);
        }
        spread[n % KEPT] = wide;
        for (i, value) in wide.iter().enumerate() {
            let mut highest = *value;
            for back in [1, 3, 6] {
                let before = &mut spread[(n + KEPT - back) % KEPT][i];
                highest = highest.max(*before);
                *before = highest;
            }
        }
        // `done` spectra so far; the one judged is 45 before the last, with as many after it to compare.
        let done = n + 1;
        if done < 46 {
            continue;
        }
        let ago = |back: i64| (done as i64 + back).rem_euclid(KEPT as i64) as usize;
        let (judged, near) = (&spectra[ago(-46)], &spread[ago(-49)]);
        for bin in 10..=1_014usize {
            let value = judged[bin];
            if value < 1.0 / 64.0 || value < near[bin - 1] {
                continue;
            }
            let beside = [-10i32, -7, -4, -3, 1, 2, 5, 8].iter().all(|o| value > near[(bin as i32 + o) as usize]);
            let around = || {
                [-53i64, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249].iter().all(|o| value > spread[ago(*o)][bin - 1])
            };
            if !beside || !around() {
                continue;
            }
            let loud = |v: f32| v.max(1.0 / 64.0).ln() * 1_477.3 + 6_144.0;
            let (peak, before, after) = (loud(value), loud(judged[bin - 1]), loud(judged[bin + 1]));
            let sharp = peak * 2.0 - before - after;
            let exact = (bin as i32 * 64 + ((after - before) * 32.0 / sharp) as i32) as u16;
            let band = match (exact as f32 * (RATE as f32 / 2.0 / 1_024.0 / 64.0)) as i32 {
                250..=519 => 0,
                520..=1_449 => 1,
                1_450..=3_499 => 2,
                3_500..=5_500 => 3,
                _ => continue,
            };
            found[band].push(Peak { pass: done as u32 - 46, magnitude: peak as u16, bin: exact });
        }
    }
    found
}

/// The fingerprint as it is sent, or `None` when there was nothing to hear.
pub fn signature(samples: &[i16]) -> Option<Vec<u8>> {
    let found = peaks(samples);
    if found.iter().map(Vec::len).sum::<usize>() < 5 {
        return None;
    }
    let mut body = Vec::new();
    for (band, peaks) in found.iter().enumerate().filter(|(_, p)| !p.is_empty()) {
        let (mut bytes, mut pass) = (Vec::new(), 0);
        for peak in peaks {
            if peak.pass - pass >= 255 {
                bytes.push(255);
                bytes.extend(peak.pass.to_le_bytes());
                pass = peak.pass;
            }
            bytes.push((peak.pass - pass) as u8);
            bytes.extend(peak.magnitude.to_le_bytes());
            bytes.extend(peak.bin.to_le_bytes());
            pass = peak.pass;
        }
        body.extend((0x6003_0040 + band as u32).to_le_bytes());
        body.extend((bytes.len() as u32).to_le_bytes());
        bytes.resize(bytes.len().next_multiple_of(4), 0);
        body.extend(bytes);
    }
    let size = body.len() as u32 + 8;
    let length = samples.len() as u32 + (RATE as f32 * 0.24) as u32;
    let mut out = Vec::new();
    // Magic, checksum (below), size, magic, three zeros, the sample rate's code, two zeros, length, fixed.
    for word in [0xcafe_2580, 0, size, 0x9411_9c00, 0, 0, 0, 3 << 27, 0, 0, length, (15 << 19) + 0x40000, 0x4000_0000, size] {
        out.extend(u32::to_le_bytes(word));
    }
    out.extend(body);
    let checksum = crc32fast::hash(&out[8..]);
    out[4..8].copy_from_slice(&checksum.to_le_bytes());
    Some(out)
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Found {
    pub title: String,
    pub artist: String,
    pub isrc: String,
    pub image: String,
}

/// Fingerprints heard with no network, to ask about when there is one. On this device only.
const WAITING: &str = "songs_waiting";
const MOST_WAITING: usize = 50;

#[derive(Debug, Clone, Default, PartialEq, Serialize, serde::Deserialize)]
#[serde(default)]
struct Waiting {
    at: i64,
    ms: u64,
    signature: String,
}

/// What [`recognize`] found out.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Answer {
    pub song: Option<Found>,
    /// Nobody could be asked: it is kept for later.
    pub waiting: bool,
}

/// The song in `samples`, noted in the history. With `keep`, one that cannot be asked about now waits.
pub async fn recognize<E: Env>(samples: &[i16], keep: bool) -> Result<Answer, EnvError> {
    let Some(signature) = signature(samples) else { return Ok(Answer::default()) };
    let heard = Waiting {
        at: E::now_ms(),
        ms: samples.len() as u64 * 1_000 / RATE as u64,
        signature: base64::engine::general_purpose::STANDARD.encode(signature),
    };
    match ask::<E>(&heard).await {
        Ok(song) => {
            if let Some(song) = &song {
                feeds::know::<E>(song, heard.at).await?;
            }
            Ok(Answer { song, waiting: false })
        }
        Err(EnvError::Fetch(_)) if keep => {
            let mut all = waiting::<E>().await?;
            all.push(heard);
            let extra = all.len().saturating_sub(MOST_WAITING);
            all.drain(..extra);
            E::set_storage(WAITING, Some(&serde_json::to_string(&all)?)).await?;
            Ok(Answer { song: None, waiting: true })
        }
        Err(e) => Err(e),
    }
}

/// The song in `samples`, for whoever keeps it elsewhere: nothing is noted and nothing waits.
pub async fn who<E: Env>(samples: &[i16]) -> Result<Option<Found>, EnvError> {
    let Some(signature) = signature(samples) else { return Ok(None) };
    let signature = base64::engine::general_purpose::STANDARD.encode(signature);
    ask::<E>(&Waiting { at: E::now_ms(), ms: samples.len() as u64 * 1_000 / RATE as u64, signature }).await
}

async fn waiting<E: Env>() -> Result<Vec<Waiting>, EnvError> {
    Ok(E::get_storage(WAITING).await?.and_then(|text| serde_json::from_str(&text).ok()).unwrap_or_default())
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct History {
    pub songs: Vec<feeds::Known>,
    pub waiting: usize,
}

/// What has been recognised, newest first; with `retry`, after asking about what was waiting.
pub async fn history<E: Env>(retry: bool) -> Result<History, EnvError> {
    let mut left = waiting::<E>().await?;
    if retry && !left.is_empty() {
        let before = left.len();
        while let Some(heard) = left.first() {
            match ask::<E>(heard).await {
                Ok(Some(song)) => feeds::know::<E>(&song, heard.at).await?,
                Ok(None) => {}
                // Still nobody to ask.
                Err(_) => break,
            }
            left.remove(0);
        }
        if left.len() != before {
            E::set_storage(WAITING, Some(&serde_json::to_string(&left)?)).await?;
        }
    }
    Ok(History { songs: feeds::load::<E>().await?.known(), waiting: left.len() })
}

async fn ask<E: Env>(heard: &Waiting) -> Result<Option<Found>, EnvError> {
    let mut random = [0u8; 32];
    getrandom::getrandom(&mut random).map_err(|e| EnvError::Other(e.to_string()))?;
    let id = |b: &[u8]| {
        let hex: String = b.iter().map(|b| format!("{b:02X}")).collect();
        format!("{}-{}-4{}-A{}-{}", &hex[..8], &hex[8..12], &hex[13..16], &hex[17..20], &hex[20..])
    };
    // New ones each time: nothing ties one question to the next.
    let url = format!(
        "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/{}/{}?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3",
        id(&random[..16]),
        id(&random[16..])
    );
    let body = json!({
        "geolocation": { "altitude": 0, "latitude": 0, "longitude": 0 },
        "signature": {
            "samplems": heard.ms,
            "timestamp": heard.at,
            "uri": format!("data:audio/vnd.shazam.sig;base64,{}", heard.signature),
        },
        "timestamp": heard.at,
        "timezone": "Etc/UTC",
    });
    let request = HttpRequest::post(url)
        .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 13; Pixel 7 Build/TQ3A.230805.001)")
        .header("Content-Language", "en_US")
        .timeout_ms(20_000)
        .body_json(&body)?;
    let answer = E::fetch(request).await?;
    if !answer.is_success() {
        return Err(EnvError::Other(format!("the recogniser answered {}", answer.status)));
    }
    Ok(found(&answer.json()?))
}

fn found(answer: &Value) -> Option<Found> {
    let track = answer.get("track")?;
    let text = |v: &Value| v.as_str().unwrap_or_default().to_string();
    let found = Found { title: text(&track["title"]), artist: text(&track["subtitle"]), isrc: text(&track["isrc"]), image: text(&track["images"]["coverart"]) };
    (!found.title.is_empty()).then_some(found)
}

/// 16-bit little-endian samples in base64, as the platforms hand a recording over.
pub fn samples_in(base64: &str) -> Result<Vec<i16>, String> {
    let bytes = base64::engine::general_purpose::STANDARD.decode(base64).map_err(|e| e.to_string())?;
    Ok(bytes.as_chunks::<2>().0.iter().map(|b| i16::from_le_bytes(*b)).collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Two tones that come and go, so there are peaks in time as well as in frequency.
    fn tones() -> Vec<i16> {
        (0..RATE as usize * 6)
            .map(|i| {
                let t = i as f32 / RATE as f32;
                let beat = (1.0 - (t * 2.0).fract()).powi(3);
                let wave = (t * 440.0 * std::f32::consts::TAU).sin() + (t * 2_000.0 * std::f32::consts::TAU).sin();
                (wave * beat * 9_000.0) as i16
            })
            .collect()
    }

    #[test]
    fn the_transform_finds_a_tone_in_its_bin() {
        let wave = |i: usize| (i as f32 * 100.0 * std::f32::consts::TAU / SIZE as f32).cos() * 1_000.0;
        let power = Fft::new().power((0..SIZE).map(wave));
        let top = (0..BINS).max_by(|a, b| power[*a].total_cmp(&power[*b]));
        assert_eq!(top, Some(100));
    }

    #[test]
    fn peaks_are_at_the_tones() {
        let found = peaks(&tones());
        let hz = |p: &Peak| p.bin as f32 * RATE as f32 / 2.0 / 1_024.0 / 64.0;
        assert!(!found[0].is_empty() && found[0].iter().any(|p| (hz(p) - 440.0).abs() < 4.0));
        assert!(!found[2].is_empty() && found[2].iter().any(|p| (hz(p) - 2_000.0).abs() < 4.0));
    }

    #[test]
    fn the_header_says_what_follows_and_silence_is_no_song() {
        let bytes = signature(&tones()).unwrap();
        let word = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
        assert_eq!((word(0), word(12), word(8) as usize), (0xcafe_2580, 0x9411_9c00, bytes.len() - 48));
        assert_eq!(word(4), crc32fast::hash(&bytes[8..]));
        assert_eq!(signature(&vec![0; RATE as usize * 5]), None);
    }

    #[test]
    fn an_answer_without_a_track_is_nobody_knows() {
        assert_eq!(found(&json!({ "matches": [] })), None);
        let song = found(&json!({ "track": { "title": "T", "subtitle": "A", "isrc": "I", "images": { "coverart": "u" } } })).unwrap();
        assert_eq!((song.title.as_str(), song.artist.as_str(), song.image.as_str()), ("T", "A", "u"));
    }

    #[tokio::test]
    async fn heard_with_no_network_waits_and_is_named_later() {
        use crate::env::mock::{lock_and_reset, on_prefix, state, MockEnv};
        let _guard = lock_and_reset();
        let answer = recognize::<MockEnv>(&tones(), true).await;
        assert_eq!(answer.unwrap(), Answer { song: None, waiting: true });
        let early = state().now_ms;
        assert_eq!(history::<MockEnv>(true).await.unwrap().waiting, 1);
        on_prefix("https://amp.shazam.com/", crate::env::HttpResponse { status: 200, headers: vec![], body: br#"{"track":{"title":"T","subtitle":"A"}}"#.to_vec() });
        state().now_ms += 60_000;
        let after = history::<MockEnv>(true).await.unwrap();
        assert_eq!((after.waiting, after.songs.len()), (0, 1));
        assert_eq!((after.songs[0].title.as_str(), after.songs[0].at), ("T", early));
        // Heard again: the same row, brought up.
        assert!(recognize::<MockEnv>(&tones(), true).await.unwrap().song.is_some());
        let songs = history::<MockEnv>(false).await.unwrap().songs;
        assert_eq!((songs.len(), songs[0].at), (1, early + 60_000));
        feeds::forget::<MockEnv>(&songs[0].id).await.unwrap();
        assert!(history::<MockEnv>(false).await.unwrap().songs.is_empty());
    }

    /// `RUSTIFY_SONG=<raw s16le mono 16 kHz file> cargo test live_song -- --ignored --nocapture`
    #[tokio::test]
    #[ignore = "network: asks Shazam itself"]
    async fn live_song() {
        let bytes = std::fs::read(std::env::var("RUSTIFY_SONG").unwrap()).unwrap();
        let samples: Vec<i16> = bytes.as_chunks::<2>().0.iter().map(|b| i16::from_le_bytes(*b)).collect();
        println!("{:?}", recognize::<crate::env::android::AndroidEnv>(&samples, false).await);
    }
}
