// core_engine/src/convolve.rs
//
//! A room, a pair of speakers or a headphone correction, taken from a recording of how it answers to a click: an impulse
//! response in a `.wav` (or an `.irs`, which is the same), of one channel, of two, or of four (left and right as each speaker
//! reaches each ear). The song is convolved with it a block at a time, in the domain of frequencies.

use crate::dsp::{transform, Kernel};
use crate::resample::Resampler;

/// Frames at once: also how late the sound comes out, 21 ms at 48 kHz.
const BLOCK: usize = 1_024;
const POINTS: usize = BLOCK * 2;
const BINS: usize = BLOCK + 1;
/// Longer than any room one would listen in; what is over it is left out.
const LONGEST_S: usize = 4;

#[derive(Debug, Clone, PartialEq)]
pub struct Wav {
    pub rate: u32,
    pub channels: usize,
    /// Interleaved.
    pub samples: Vec<f32>,
}

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct About {
    pub ms: u64,
    pub channels: usize,
    pub rate: u32,
}

/// A `.wav` of whole numbers (16, 24 or 32 bits) or of floating point ones.
pub fn read(bytes: &[u8]) -> Result<Wav, String> {
    let bad = |what: &str| Err(format!("not an impulse response: {what}"));
    if bytes.get(..4) != Some(b"RIFF") || bytes.get(8..12) != Some(b"WAVE") {
        return bad("not a WAV file");
    }
    let word = |b: &[u8]| usize::from(u16::from_le_bytes([b[0], b[1]]));
    let mut form = None;
    let mut rest = &bytes[12..];
    while let Some((head, body)) = rest.split_at_checked(8) {
        let said = u32::from_le_bytes([head[4], head[5], head[6], head[7]]) as usize;
        let chunk = &body[..said.min(body.len())];
        match &head[..4] {
            b"fmt " if chunk.len() >= 16 => {
                // In the extended form, the real one opens the identifier at 24.
                let kind = if word(chunk) == 0xFFFE && chunk.len() >= 26 { word(&chunk[24..]) } else { word(chunk) };
                let rate = u32::from_le_bytes([chunk[4], chunk[5], chunk[6], chunk[7]]);
                form = Some((kind, word(&chunk[2..]), rate, word(&chunk[14..])));
            }
            b"data" => {
                let Some((kind, channels, rate, bits)) = form else { return bad("no format") };
                if !matches!(channels, 1 | 2 | 4) || !(8_000..=768_000).contains(&rate) {
                    return bad("one, two or four channels");
                }
                let samples: Vec<f32> = match (kind, bits) {
                    (1, 16) => chunk.as_chunks::<2>().0.iter().map(|b| f32::from(i16::from_le_bytes(*b)) / 32_768.0).collect(),
                    (1, 24) => chunk.as_chunks::<3>().0.iter().map(|b| i32::from_le_bytes([0, b[0], b[1], b[2]]) as f32 / 2_147_483_648.0).collect(),
                    (1, 32) => chunk.as_chunks::<4>().0.iter().map(|b| i32::from_le_bytes(*b) as f32 / 2_147_483_648.0).collect(),
                    (3, 32) => chunk.as_chunks::<4>().0.iter().map(|b| f32::from_le_bytes(*b)).collect(),
                    (3, 64) => chunk.as_chunks::<8>().0.iter().map(|b| f64::from_le_bytes(*b) as f32).collect(),
                    _ => return bad("compressed"),
                };
                if samples.len() < channels || samples.iter().any(|x| !x.is_finite()) || samples.iter().all(|x| *x == 0.0) {
                    return bad("empty");
                }
                return Ok(Wav { rate, channels, samples });
            }
            _ => {}
        }
        rest = body.get(said + said % 2..).unwrap_or(&[]);
    }
    bad("no sound")
}

pub fn about(bytes: &[u8]) -> Result<About, String> {
    let wav = read(bytes)?;
    let frames = wav.samples.len() / wav.channels;
    Ok(About { ms: frames as u64 * 1_000 / u64::from(wav.rate), channels: wav.channels, rate: wav.rate })
}

/// Half a spectrum, block after block.
#[derive(Clone)]
struct Spectra {
    re: Vec<f32>,
    im: Vec<f32>,
}

impl Spectra {
    fn new(blocks: usize) -> Self {
        Spectra { re: vec![0.0; blocks * BINS], im: vec![0.0; blocks * BINS] }
    }
}

/// `into += a × b`, one block of each.
fn add_product(into: (&mut [f32], &mut [f32]), a: (&[f32], &[f32]), b: (&[f32], &[f32])) {
    for ((((or, oi), ar), ai), (br, bi)) in into.0.iter_mut().zip(into.1).zip(a.0).zip(a.1).zip(b.0.iter().zip(b.1)) {
        *or += ar * br - ai * bi;
        *oi += ar * bi + ai * br;
    }
}

pub struct Convolver {
    kernel: Kernel,
    blocks: usize,
    /// From each side to each ear: left to left, left to right, right to left, right to right. Without crossing, two are none.
    paths: [Option<Spectra>; 4],
    /// The spectra of the last blocks of each side, in a circle.
    heard: [Spectra; 2],
    now: usize,
    /// Interleaved: the block before and the one that fills up; what is ready.
    before: Vec<f32>,
    filling: Vec<f32>,
    ready: Vec<f32>,
    at: usize,
}

impl Convolver {
    /// For stereo at `rate`.
    pub fn new(wav: &Wav, rate: u32) -> Self {
        let kernel = Kernel::best();
        let mut samples = wav.samples[..wav.samples.len().min(LONGEST_S * wav.rate as usize * wav.channels)].to_vec();
        if wav.rate != rate {
            let mut resampler = Resampler::new(wav.rate, rate, wav.channels);
            // Silence after it, for the resampler to give all it holds.
            samples.resize(samples.len() + 256 * wav.channels, 0.0);
            let mut out = Vec::new();
            resampler.process(&samples, &mut out);
            samples = out;
        }
        let blocks = (samples.len() / wav.channels).div_ceil(BLOCK).max(1);
        let channel = |c: usize| {
            let mut spectra = Spectra::new(blocks);
            let one: Vec<f32> = samples.iter().skip(c).step_by(wav.channels).copied().collect();
            for (n, block) in one.chunks(BLOCK).enumerate() {
                let (mut re, mut im) = (vec![0.0; POINTS], vec![0.0; POINTS]);
                re[..block.len()].copy_from_slice(block);
                transform(kernel, &mut re, &mut im, false);
                spectra.re[n * BINS..(n + 1) * BINS].copy_from_slice(&re[..BINS]);
                spectra.im[n * BINS..(n + 1) * BINS].copy_from_slice(&im[..BINS]);
            }
            spectra
        };
        let mut paths = match wav.channels {
            1 => [Some(channel(0)), None, None, Some(channel(0))],
            2 => [Some(channel(0)), None, None, Some(channel(1))],
            _ => [Some(channel(0)), Some(channel(1)), Some(channel(2)), Some(channel(3))],
        };
        // No frequency comes out louder than it went in: what is corrected is the balance, and nothing clips.
        let loudest = loudest(kernel, &samples, wav.channels);
        // The inverse transform is not divided by its points; here, once.
        let scale = 1.0 / (loudest.max(1e-6) * POINTS as f32);
        for path in paths.iter_mut().flatten() {
            path.re.iter_mut().chain(&mut path.im).for_each(|x| *x *= scale);
        }
        Convolver {
            kernel,
            blocks,
            paths,
            heard: [Spectra::new(blocks), Spectra::new(blocks)],
            now: 0,
            before: vec![0.0; BLOCK * 2],
            filling: vec![0.0; BLOCK * 2],
            ready: vec![0.0; BLOCK * 2],
            at: 0,
        }
    }

    pub fn reset(&mut self) {
        for spectra in &mut self.heard {
            spectra.re.fill(0.0);
            spectra.im.fill(0.0);
        }
        self.before.fill(0.0);
        self.ready.fill(0.0);
        self.at = 0;
    }

    /// Interleaved stereo in place: as much as goes in comes out, [`BLOCK`] frames late.
    pub fn process(&mut self, mut samples: &mut [f32]) {
        while !samples.is_empty() {
            let n = samples.len().min(self.filling.len() - self.at);
            let (these, after) = samples.split_at_mut(n);
            self.filling[self.at..self.at + n].copy_from_slice(these);
            these.copy_from_slice(&self.ready[self.at..self.at + n]);
            self.at += n;
            if self.at == self.filling.len() {
                self.block();
                self.at = 0;
            }
            samples = after;
        }
    }

    fn block(&mut self) {
        // Both sides in one transform, one as the real part and the other as the imaginary one.
        let mut re = Vec::with_capacity(POINTS);
        let mut im = Vec::with_capacity(POINTS);
        for frame in self.before.as_chunks::<2>().0.iter().chain(self.filling.as_chunks::<2>().0) {
            re.push(frame[0]);
            im.push(frame[1]);
        }
        std::mem::swap(&mut self.before, &mut self.filling);
        transform(self.kernel, &mut re, &mut im, false);
        self.now = (self.now + self.blocks - 1) % self.blocks;
        let from = self.now * BINS;
        let [left, right] = &mut self.heard;
        for k in 0..BINS {
            let mirror = (POINTS - k) % POINTS;
            left.re[from + k] = (re[k] + re[mirror]) / 2.0;
            left.im[from + k] = (im[k] - im[mirror]) / 2.0;
            right.re[from + k] = (im[k] + im[mirror]) / 2.0;
            right.im[from + k] = (re[mirror] - re[k]) / 2.0;
        }
        let mut ears = [(vec![0f32; BINS], vec![0f32; BINS]), (vec![0f32; BINS], vec![0f32; BINS])];
        for (n, path) in self.paths.iter().enumerate() {
            let Some(path) = path else { continue };
            let (side, ear) = (&self.heard[n / 2], &mut ears[n % 2]);
            for block in 0..self.blocks {
                let h = (self.now + block) % self.blocks * BINS;
                let p = block * BINS;
                add_product((&mut ear.0, &mut ear.1), (&side.re[h..h + BINS], &side.im[h..h + BINS]), (&path.re[p..p + BINS], &path.im[p..p + BINS]));
            }
        }
        let [(lr, li), (rr, ri)] = &ears;
        for k in 0..BINS {
            re[k] = lr[k] - ri[k];
            im[k] = li[k] + rr[k];
            if (1..BLOCK).contains(&k) {
                re[POINTS - k] = lr[k] + ri[k];
                im[POINTS - k] = rr[k] - li[k];
            }
        }
        transform(self.kernel, &mut re, &mut im, true);
        for (out, (l, r)) in self.ready.as_chunks_mut::<2>().0.iter_mut().zip(re[BLOCK..].iter().zip(&im[BLOCK..])) {
            *out = [*l, *r];
        }
    }
}

/// The most any frequency is raised by, in either ear, with both sides playing the same.
fn loudest(kernel: Kernel, samples: &[f32], channels: usize) -> f32 {
    let n = (samples.len() / channels).next_power_of_two().max(POINTS);
    let spectrum = |c: usize| {
        let (mut re, mut im) = (vec![0.0; n], vec![0.0; n]);
        for (to, x) in re.iter_mut().zip(samples.iter().skip(c).step_by(channels)) {
            *to = *x;
        }
        transform(kernel, &mut re, &mut im, false);
        re.iter().zip(&im).take(n / 2 + 1).map(|(r, i)| r.hypot(*i)).collect::<Vec<f32>>()
    };
    let all: Vec<Vec<f32>> = (0..channels).map(spectrum).collect();
    let most = |a: &[f32], b: Option<&Vec<f32>>| a.iter().enumerate().map(|(k, x)| x + b.map_or(0.0, |b| b[k])).fold(0f32, f32::max);
    match channels {
        4 => most(&all[0], Some(&all[2])).max(most(&all[1], Some(&all[3]))),
        _ => all.iter().map(|a| most(a, None)).fold(0f32, f32::max),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wav(kind: u16, bits: u16, channels: u16, rate: u32, data: &[u8]) -> Vec<u8> {
        let mut out = b"RIFF\0\0\0\0WAVEfmt \x10\0\0\0".to_vec();
        out.extend(kind.to_le_bytes());
        out.extend(channels.to_le_bytes());
        out.extend(rate.to_le_bytes());
        out.extend([0; 6]);
        out.extend(bits.to_le_bytes());
        out.extend(b"LIST\x03\0\0\0abc\0data");
        out.extend((data.len() as u32).to_le_bytes());
        out.extend(data);
        out
    }

    fn noise(n: usize) -> Vec<f32> {
        let mut x = 0x9E37_79B9u32;
        (0..n)
            .map(|_| {
                x ^= x << 13;
                x ^= x >> 17;
                x ^= x << 5;
                (x >> 8) as f32 / (1u32 << 24) as f32 - 0.5
            })
            .collect()
    }

    /// By the definition, to compare with.
    fn slowly(x: &[f32], h: &[f32]) -> Vec<f32> {
        (0..x.len()).map(|n| h.iter().enumerate().take(n + 1).map(|(k, h)| h * x[n - k]).sum()).collect()
    }

    #[test]
    fn it_is_what_the_definition_says_and_a_block_late() {
        let answer = Wav { rate: 48_000, channels: 4, samples: noise(4 * 2_500) };
        let song = noise(2 * 9_000);
        let mut out = song.clone();
        let mut convolver = Convolver::new(&answer, 48_000);
        // In pieces of every size, as they come.
        let mut rest = out.as_mut_slice();
        for size in [2, 700, 4_096, 34, 2_048].into_iter().cycle() {
            let (these, after) = rest.split_at_mut(size.min(rest.len()));
            convolver.process(these);
            rest = after;
            if rest.is_empty() {
                break;
            }
        }
        let one = |of: &[f32], c: usize, step: usize| of.iter().skip(c).step_by(step).copied().collect::<Vec<f32>>();
        let scale = 1.0 / loudest(Kernel::best(), &answer.samples, 4);
        for ear in 0..2 {
            let from_left = slowly(&one(&song, 0, 2), &one(&answer.samples, ear, 4));
            let from_right = slowly(&one(&song, 1, 2), &one(&answer.samples, 2 + ear, 4));
            let got = one(&out, ear, 2);
            for n in 0..9_000 - BLOCK {
                let want = (from_left[n] + from_right[n]) * scale;
                assert!((got[n + BLOCK] - want).abs() < 2e-4, "{ear} {n}: {} and not {want}", got[n + BLOCK]);
            }
        }
    }

    #[test]
    fn a_click_leaves_the_song_as_it_is() {
        let mut click = vec![0.0; 300];
        click[0] = 0.25;
        let song = noise(6_000);
        let mut out = song.clone();
        Convolver::new(&Wav { rate: 44_100, channels: 1, samples: click }, 44_100).process(&mut out);
        assert!(out[BLOCK * 2..].iter().zip(&song).all(|(a, b)| (a - b).abs() < 1e-5));
    }

    #[test]
    fn a_file_at_another_rate_is_brought_to_the_songs() {
        let mut click = vec![0.0; 4_410];
        click[441] = 1.0;
        let mut out = vec![0.0; 2 * 4_096];
        out[0] = 1.0;
        Convolver::new(&Wav { rate: 44_100, channels: 1, samples: click }, 48_000).process(&mut out);
        let top = (0..4_096).max_by(|a, b| out[a * 2].abs().total_cmp(&out[b * 2].abs())).unwrap();
        // 10 ms later, and what a block takes.
        assert!(top.abs_diff(BLOCK + 480) <= 40, "{top}");
    }

    #[test]
    fn files_of_every_kind_are_read_and_others_refused() {
        let half = wav(1, 16, 1, 48_000, &16_384i16.to_le_bytes());
        assert_eq!(read(&half).unwrap(), Wav { rate: 48_000, channels: 1, samples: vec![0.5] });
        assert_eq!(read(&wav(1, 24, 1, 44_100, &[0, 0, 0x40])).unwrap().samples, [0.5]);
        assert_eq!(read(&wav(3, 32, 2, 44_100, &[0.5f32.to_le_bytes(), (-0.5f32).to_le_bytes()].concat())).unwrap().samples, [0.5, -0.5]);
        assert_eq!(about(&half).unwrap(), About { ms: 0, channels: 1, rate: 48_000 });
        for bad in [b"ID3".to_vec(), wav(1, 16, 3, 48_000, &[1; 6]), wav(85, 0, 2, 48_000, &[1; 8]), wav(1, 16, 1, 48_000, &[0; 4]), half[..30].to_vec()] {
            assert!(read(&bad).is_err());
        }
    }
}
