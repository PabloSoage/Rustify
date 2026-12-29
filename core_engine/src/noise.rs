// core_engine/src/noise.rs
//
//! Sounds to sleep or to concentrate with, under the music or alone, made here: white, pink and brown noise, rain and
//! the sea; and binaural beats, a tone in each ear a few hertz apart. And the tones of the hearing test. The engine's platforms play them on an output of their own; Android and
//! the browser loop the file that is written for them.

use std::f32::consts::TAU;
use std::io;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

pub const RATE: u32 = 44_100;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Kind {
    White,
    Pink,
    Brown,
    Rain,
    Sea,
}

impl Kind {
    pub const ALL: [Kind; 5] = [Kind::White, Kind::Pink, Kind::Brown, Kind::Rain, Kind::Sea];

    fn name(self) -> &'static str {
        match self {
            Kind::White => "white",
            Kind::Pink => "pink",
            Kind::Brown => "brown",
            Kind::Rain => "rain",
            Kind::Sea => "sea",
        }
    }
}

/// Two tones [`Beats::beat_hz`] apart, one in each ear: what is between them is only heard inside the head, and only with
/// headphones. `pulsed` is the kind that needs none: one tone that comes and goes that many times a second.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Beats {
    pub carrier_hz: f32,
    pub beat_hz: f32,
    #[serde(default)]
    pub pulsed: bool,
}

/// What sounds: a noise, the beats or both.
#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Sound {
    pub noise: Option<Kind>,
    pub beats: Option<Beats>,
}

impl Beats {
    const LEVEL: f64 = 0.16;

    /// Hertz that fit a whole number of times in a file, which is how it goes round with no seam. Nobody hears the difference.
    fn whole(hz: f32) -> f64 {
        (f64::from(hz) * f64::from(LOOP_S)).round().max(1.0) / f64::from(LOOP_S)
    }

    fn at(self, frame: u64) -> [f32; 2] {
        let (carrier, beat) = (Self::whole(self.carrier_hz.clamp(40.0, 1_500.0)), Self::whole(self.beat_hz.clamp(0.5, 45.0)));
        let t = (frame % u64::from(LOOP_S * RATE)) as f64 / f64::from(RATE);
        let tone = |hz: f64| ((t * hz * std::f64::consts::TAU).sin() * Self::LEVEL) as f32;
        if self.pulsed {
            let there = (0.5 - 0.5 * (t * beat * std::f64::consts::TAU).cos()) as f32;
            [tone(carrier) * there; 2]
        } else {
            [tone(carrier), tone(carrier + beat)]
        }
    }
}

/// One ear's noise. Two of them, with a seed each, are as wide as the outdoors.
struct Ear {
    seed: u32,
    pink: [f32; 7],
    brown: f32,
    low: f32,
    high: f32,
    /// The drop that falls: how loud, how high, and where in its cycle.
    drop: (f32, f32, f32),
}

impl Ear {
    fn new(seed: u32) -> Self {
        Ear { seed, pink: [0.0; 7], brown: 0.0, low: 0.0, high: 0.0, drop: (0.0, 0.0, 0.0) }
    }

    /// -1..1 (xorshift).
    fn white(&mut self) -> f32 {
        self.seed ^= self.seed << 13;
        self.seed ^= self.seed >> 17;
        self.seed ^= self.seed << 5;
        self.seed as f32 / (u32::MAX / 2) as f32 - 1.0
    }

    /// Paul Kellet's filter: 3 dB less each octave.
    fn pink(&mut self) -> f32 {
        let w = self.white();
        let p = &mut self.pink;
        p[0] = 0.99886 * p[0] + w * 0.0555179;
        p[1] = 0.99332 * p[1] + w * 0.0750759;
        p[2] = 0.96900 * p[2] + w * 0.153_852;
        p[3] = 0.86650 * p[3] + w * 0.3104856;
        p[4] = 0.55000 * p[4] + w * 0.5329522;
        p[5] = -0.7616 * p[5] - w * 0.0168980;
        let out = p.iter().sum::<f32>() + w * 0.5362;
        p[6] = w * 0.115926;
        out * 0.11
    }

    fn brown(&mut self) -> f32 {
        self.brown = (self.brown + self.white() * 0.02) / 1.02;
        self.brown * 3.5
    }

    fn next(&mut self, kind: Kind, at: f32) -> f32 {
        match kind {
            Kind::White => self.white() * 0.35,
            Kind::Pink => self.pink(),
            Kind::Brown => self.brown(),
            Kind::Rain => {
                let w = self.white();
                // What falls far away has no treble, and what falls all round no bass.
                self.low += (w - self.low) * 0.45;
                self.high += (self.low - self.high) * 0.05;
                let far = (self.low - self.high) * 0.32;
                if self.drop.0 < 0.001 && self.white() > 0.9988 {
                    self.drop = (0.05 + 0.18 * self.white().abs(), 900.0 + 2_600.0 * self.white().abs(), 0.0);
                }
                let (loud, hz, phase) = &mut self.drop;
                *phase += *hz / RATE as f32;
                *loud *= 0.9965;
                far + *loud * (*phase * TAU).sin()
            }
            Kind::Sea => {
                // A wave every eleven seconds or so, never the same twice.
                let wave = (0.5 - 0.5 * (at * TAU / 11.3).cos()).powi(3) * (0.75 + 0.25 * (at * TAU / 37.0).sin());
                let w = self.pink();
                self.low += (w - self.low) * (0.04 + 0.5 * wave);
                self.low * (0.35 + 1.5 * wave)
            }
        }
    }
}

pub struct Noise {
    sound: Sound,
    ears: [Ear; 2],
    frame: u64,
}

impl Noise {
    pub fn new(sound: Sound) -> Self {
        Noise { sound, ears: [Ear::new(0x9e37_79b9), Ear::new(0x7f4a_7c15)], frame: 0 }
    }

    /// Stereo, interleaved.
    pub fn fill(&mut self, out: &mut [f32]) {
        for frame in out.as_chunks_mut::<2>().0 {
            let at = (self.frame % (u64::from(RATE) * 11_300)) as f32 / RATE as f32;
            let beats = self.sound.beats.map_or([0.0; 2], |b| b.at(self.frame));
            self.frame += 1;
            for ((x, ear), beat) in frame.iter_mut().zip(&mut self.ears).zip(beats) {
                *x = (self.sound.noise.map_or(0.0, |kind| ear.next(kind, at)) + beat).clamp(-1.0, 1.0);
            }
        }
    }
}

/// How long the file is, and how much of its start is laid over its end for it to go round with no seam.
const LOOP_S: u32 = 34;
const SEAM_S: u32 = 2;

/// A file of `sound` in `dir` to be played round and round, made the first time.
pub fn file(dir: &Path, sound: Sound) -> io::Result<PathBuf> {
    let beats = sound.beats.map(|b| format!("-{:.0}-{:.1}{}", b.carrier_hz, b.beat_hz, if b.pulsed { "p" } else { "" })).unwrap_or_default();
    let path = dir.join(format!("noise-{}{beats}.wav", sound.noise.map_or("none", Kind::name)));
    if path.is_file() {
        return Ok(path);
    }
    std::fs::create_dir_all(dir)?;
    let (whole, seam) = ((LOOP_S * RATE * 2) as usize, (SEAM_S * RATE * 2) as usize);
    let beats = sound.beats;
    let mut sound_of = Noise::new(Sound { beats: None, ..sound });
    let mut sound = vec![0.0; whole + seam];
    sound_of.fill(&mut sound);
    for i in 0..seam {
        // Equal power: the two are not alike.
        let t = i as f32 / seam as f32 * TAU / 4.0;
        sound[i] = sound[i] * t.sin() + sound[whole + i] * t.cos();
    }
    sound.truncate(whole);
    if let Some(beats) = beats {
        for (n, frame) in sound.as_chunks_mut::<2>().0.iter_mut().enumerate() {
            let tones = beats.at(n as u64);
            frame[0] += tones[0];
            frame[1] += tones[1];
        }
    }
    write(&path, &sound, RATE)?;
    Ok(path)
}

/// Written aside and then named: one half made is never played.
pub(crate) fn write(path: &Path, stereo: &[f32], rate: u32) -> io::Result<()> {
    let mut bytes = Vec::with_capacity(44 + stereo.len() * 2);
    let size = stereo.len() as u32 * 2;
    bytes.extend(b"RIFF");
    bytes.extend((36 + size).to_le_bytes());
    bytes.extend(b"WAVEfmt ");
    for word in [16u32, 2 << 16 | 1, rate, rate * 4, 16 << 16 | 4] {
        bytes.extend(word.to_le_bytes());
    }
    bytes.extend(b"data");
    bytes.extend(size.to_le_bytes());
    bytes.extend(stereo.iter().flat_map(|x| ((x.clamp(-1.0, 1.0) * 32_767.0) as i16).to_le_bytes()));
    let made = path.with_extension("part");
    std::fs::write(&made, bytes)?;
    std::fs::rename(made, path)
}

/// A tone of the hearing test, in one ear (0 left, 1 right): three pulses that come in and go out softly.
pub fn tone(dir: &Path, hz: f32, db: f32, ear: usize) -> io::Result<PathBuf> {
    std::fs::create_dir_all(dir)?;
    let path = dir.join(format!("tone-{hz:.0}-{:.0}-{ear}.wav", -db));
    if path.is_file() {
        return Ok(path);
    }
    let level = 10f32.powf(db.min(0.0) / 20.0);
    let (on, off, soft) = (RATE as usize * 3 / 10, RATE as usize * 2 / 10, RATE as usize / 25);
    let mut sound = vec![0.0; (on + off) * 3 * 2];
    for (n, frame) in sound.as_chunks_mut::<2>().0.iter_mut().enumerate() {
        let i = n % (on + off);
        if i < on {
            let shape = (i.min(on - i) as f32 / soft as f32).min(1.0);
            frame[ear.min(1)] = level * shape * (n as f32 * hz / RATE as f32 * TAU).sin();
        }
    }
    write(&path, &sound, RATE)?;
    Ok(path)
}

/// `sound` on an output of its own, at `level` (0 to 1); `None` stops it.
#[cfg(feature = "desktop-audio")]
pub fn play(sound: Option<Sound>, level: f32) -> Result<(), String> {
    use crate::engine::output::{AudioOutput, CpalOutput, Format};
    use crate::engine::ring::ring;
    use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
    use std::sync::{Arc, Mutex};

    struct Playing {
        sound: Sound,
        level: Arc<AtomicU32>,
        stop: Arc<AtomicBool>,
    }
    static NOW: Mutex<Option<Playing>> = Mutex::new(None);

    let mut now = crate::locked(&NOW);
    if let Some(playing) = now.as_ref() {
        playing.level.store(level.to_bits(), Ordering::Relaxed);
        if Some(playing.sound) == sound && !playing.stop.load(Ordering::Relaxed) {
            return Ok(());
        }
    }
    if let Some(playing) = now.take() {
        playing.stop.store(true, Ordering::Relaxed);
    }
    let Some(sound) = sound.filter(|s| s.noise.is_some() || s.beats.is_some()) else { return Ok(()) };
    let (level, stop) = (Arc::new(AtomicU32::new(level.to_bits())), Arc::new(AtomicBool::new(false)));
    let (its_level, its_stop) = (level.clone(), stop.clone());
    let (told, ready) = std::sync::mpsc::channel();
    std::thread::Builder::new()
        .name("noise".into())
        .spawn(move || {
            let (mut producer, consumer) = ring(RATE as usize);
            let mut output = CpalOutput::new();
            let format = match output.start(Format { sample_rate: RATE, channels: 2 }, consumer) {
                Ok(format) => format,
                Err(e) => {
                    its_stop.store(true, Ordering::Relaxed);
                    let _ = told.send(Err(e.to_string()));
                    return;
                }
            };
            let _ = told.send(Ok(()));
            // At another rate it is the same noise a little higher or lower, and nobody can tell.
            let channels = format.channels.max(1);
            let mut noise = Noise::new(sound);
            let (mut two, mut block) = (vec![0.0; 4_096], Vec::new());
            let mut gain = 0.0f32;
            loop {
                let leaving = its_stop.load(Ordering::Relaxed);
                noise.fill(&mut two);
                block.clear();
                let wanted = if leaving { 0.0 } else { f32::from_bits(its_level.load(Ordering::Relaxed)) };
                for frame in two.as_chunks::<2>().0 {
                    gain += (wanted - gain) * 0.000_2;
                    block.extend((0..channels).map(|c| frame.get(c).copied().unwrap_or(0.0) * gain));
                }
                if leaving && gain < 0.002 {
                    break;
                }
                let mut left = block.as_slice();
                while !left.is_empty() {
                    let took = producer.push(left);
                    left = &left[took..];
                    if took == 0 {
                        std::thread::sleep(std::time::Duration::from_millis(20));
                    }
                }
            }
            output.stop();
        })
        .map_err(|e| e.to_string())?;
    ready.recv().map_err(|e| e.to_string())??;
    *now = Some(Playing { sound, level, stop });
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn rms(x: &[f32]) -> f32 {
        (x.iter().map(|x| x * x).sum::<f32>() / x.len() as f32).sqrt()
    }

    #[test]
    fn each_is_heard_and_none_hurts() {
        for kind in Kind::ALL {
            let mut sound = vec![0.0; RATE as usize * 2 * 24];
            Noise::new(Sound { noise: Some(kind), beats: None }).fill(&mut sound);
            let loud = rms(&sound);
            assert!((0.02..0.4).contains(&loud), "{kind:?} {loud}");
            let clipped = sound.iter().filter(|x| x.abs() >= 1.0).count();
            assert!(clipped * 1_000 < sound.len(), "{kind:?} {clipped}");
        }
    }

    #[test]
    fn pink_has_less_treble_than_white_and_brown_less_still() {
        // How much of it is left between a sample and the next.
        let rough = |kind| {
            let mut sound = vec![0.0; RATE as usize * 2 * 4];
            Noise::new(Sound { noise: Some(kind), beats: None }).fill(&mut sound);
            let left: Vec<f32> = sound.iter().step_by(2).copied().collect();
            let steps: Vec<f32> = left.windows(2).map(|w| w[1] - w[0]).collect();
            rms(&steps) / rms(&left)
        };
        let (white, pink, brown) = (rough(Kind::White), rough(Kind::Pink), rough(Kind::Brown));
        assert!(white > pink * 1.3 && pink > brown * 2.0, "{white} {pink} {brown}");
    }

    #[test]
    fn each_ear_has_its_tone_and_the_two_are_the_beat_apart() {
        let crossings = |x: &[f32]| x.windows(2).filter(|w| w[0] <= 0.0 && w[1] > 0.0).count() as i64;
        let mut sound = vec![0.0; (LOOP_S * RATE * 2) as usize];
        let beats = Beats { carrier_hz: 200.0, beat_hz: 10.0, pulsed: false };
        Noise::new(Sound { noise: None, beats: Some(beats) }).fill(&mut sound);
        let ear = |c: usize, sound: &[f32]| -> Vec<f32> { sound.iter().skip(c).step_by(2).copied().collect() };
        let (left, right) = (crossings(&ear(0, &sound)), crossings(&ear(1, &sound)));
        assert!((left - 200 * i64::from(LOOP_S)).abs() <= 1 && (right - left - 10 * i64::from(LOOP_S)).abs() <= 1, "{left} {right}");
        // It ends where it begins.
        assert!((sound[0] - sound[sound.len() - 2]).abs() < 0.01);
        // The pulsed one is the same in both, and quiet between one and the next.
        Noise::new(Sound { noise: None, beats: Some(Beats { pulsed: true, ..beats }) }).fill(&mut sound);
        assert_eq!(ear(0, &sound), ear(1, &sound));
        assert!(rms(&sound[..200]) < 0.01);
    }

    #[test]
    fn a_file_goes_round_and_a_tone_is_in_one_ear() {
        let dir = std::env::temp_dir().join(format!("rustify-noise-{}", std::process::id()));
        let read = |path: &Path| -> Vec<[i16; 2]> {
            let bytes = std::fs::read(path).unwrap();
            assert_eq!((&bytes[..4], &bytes[8..12], &bytes[36..40]), (b"RIFF".as_slice(), b"WAVE".as_slice(), b"data".as_slice()));
            bytes[44..].as_chunks::<4>().0.iter().map(|b| [i16::from_le_bytes([b[0], b[1]]), i16::from_le_bytes([b[2], b[3]])]).collect()
        };
        let sound = read(&file(&dir, Sound { noise: Some(Kind::Brown), beats: None }).unwrap());
        assert_eq!(sound.len(), (LOOP_S * RATE) as usize);
        // Brown noise moves little from a sample to the next: a seam would be seen.
        assert!((i32::from(sound[0][0]) - i32::from(sound.last().unwrap()[0])).abs() < 1_500);
        let tone = read(&tone(&dir, 1_000.0, -20.0, 1).unwrap());
        assert!(tone.iter().all(|f| f[0] == 0));
        let most = tone.iter().map(|f| f[1]).max().unwrap();
        assert!((3_200..3_300).contains(&most), "{most}");
        std::fs::remove_dir_all(dir).unwrap();
    }
}
