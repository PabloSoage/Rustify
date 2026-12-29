// core_engine/src/audio/loudness.rs
//
// How loud a file is (ITU-R BS.1770-4 / EBU R128 integrated loudness), for the files no tagger measured.
//
// `replaygain` reads what a tagger wrote; without tags a quiet rip and a modern master play a dozen dB
// apart. This is the same measurement those tools make: the K weighting (a shelf for the head and a
// high-pass), the power of 400 ms blocks overlapping by three quarters, and two gates so that silence
// and quiet passages do not make a song read as quiet.
//
// Who decodes differs: the engine's own decoder on the desktop and iOS (`engine::measured`), MediaCodec
// on Android, whose `.so` carries no decoder. Both push interleaved PCM here.

use serde::{Deserialize, Serialize};

/// ReplayGain 2's reference, the one the tags `replaygain` reads are written against.
const REFERENCE_LUFS: f64 = -18.0;
const ABSOLUTE_GATE_LUFS: f64 = -70.0;
const RELATIVE_GATE_LU: f64 = -10.0;
/// A step is 100 ms and a block four of them.
const STEPS_PER_BLOCK: usize = 4;

/// A track gain, as a tagger would have written it.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Measured {
    pub track_gain_db: f64,
    pub track_peak: f64,
}

#[derive(Clone, Copy)]
struct Biquad {
    b: [f64; 3],
    a: [f64; 2],
}

/// The K weighting at any sample rate: BS.1770 gives its coefficients at 48 kHz only.
fn k_weighting(rate: f64) -> [Biquad; 2] {
    let shelf = {
        let k = (std::f64::consts::PI * 1_681.974_450_955_533 / rate).tan();
        let q = 0.707_175_236_955_419_6;
        let vh = 10f64.powf(3.999_843_853_973_347 / 20.0);
        let vb = vh.powf(0.499_666_774_154_541_6);
        let a0 = 1.0 + k / q + k * k;
        Biquad {
            b: [(vh + vb * k / q + k * k) / a0, 2.0 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0],
            a: [2.0 * (k * k - 1.0) / a0, (1.0 - k / q + k * k) / a0],
        }
    };
    let high_pass = {
        let k = (std::f64::consts::PI * 38.135_470_876_024_44 / rate).tan();
        let q = 0.500_327_037_323_877_3;
        let a0 = 1.0 + k / q + k * k;
        Biquad { b: [1.0, -2.0, 1.0], a: [2.0 * (k * k - 1.0) / a0, (1.0 - k / q + k * k) / a0] }
    };
    [shelf, high_pass]
}

/// Transposed direct form II, one state per filter.
#[derive(Clone, Copy, Default)]
struct State([[f64; 2]; 2]);

impl State {
    fn run(&mut self, filters: &[Biquad; 2], x: f64) -> f64 {
        let mut v = x;
        for (f, z) in filters.iter().zip(self.0.iter_mut()) {
            let y = f.b[0] * v + z[0];
            z[0] = f.b[1] * v - f.a[0] * y + z[1];
            z[1] = f.b[2] * v - f.a[1] * y;
            v = y;
        }
        v
    }
}

/// The centre and the fronts count as they are, the surrounds 1.5 dB more and the LFE nothing (5.1 in
/// the order every decoder here answers: L R C LFE Ls Rs).
fn weight(channel: usize, channels: usize) -> f64 {
    match (channels, channel) {
        (6.., 3) => 0.0,
        (6.., 4..) => 1.41,
        _ => 1.0,
    }
}

/// Fed interleaved PCM (-1..1) in pieces of any size.
pub struct Meter {
    filters: [Biquad; 2],
    states: Vec<State>,
    weights: Vec<f64>,
    step_len: usize,
    in_step: usize,
    energy: f64,
    /// Mean weighted power of each 100 ms: ten numbers per second of music.
    steps: Vec<f64>,
    peak: f32,
    /// What did not complete a frame.
    rest: Vec<f32>,
}

impl Meter {
    pub fn new(sample_rate: u32, channels: usize) -> Self {
        let channels = channels.max(1);
        let rate = sample_rate.max(8_000);
        Meter {
            filters: k_weighting(f64::from(rate)),
            states: vec![State::default(); channels],
            weights: (0..channels).map(|c| weight(c, channels)).collect(),
            step_len: rate as usize / 10,
            in_step: 0,
            energy: 0.0,
            steps: Vec::new(),
            peak: 0.0,
            rest: Vec::new(),
        }
    }

    pub fn push(&mut self, samples: &[f32]) {
        let channels = self.states.len();
        let mut samples = samples;
        if !self.rest.is_empty() {
            let take = (channels - self.rest.len()).min(samples.len());
            self.rest.extend_from_slice(&samples[..take]);
            samples = &samples[take..];
            if self.rest.len() < channels {
                return;
            }
            let frame = std::mem::take(&mut self.rest);
            self.frame(&frame);
        }
        let frames = samples.chunks_exact(channels);
        let left = frames.remainder();
        for frame in frames {
            self.frame(frame);
        }
        self.rest.extend_from_slice(left);
    }

    fn frame(&mut self, frame: &[f32]) {
        for ((&x, state), &w) in frame.iter().zip(&mut self.states).zip(&self.weights) {
            // A broken file's NaN would stay in the filter for good.
            let x = if x.is_finite() { x } else { 0.0 };
            self.peak = self.peak.max(x.abs());
            let y = state.run(&self.filters, f64::from(x));
            self.energy += w * y * y;
        }
        self.in_step += 1;
        if self.in_step == self.step_len {
            self.steps.push(self.energy / self.step_len as f64);
            self.energy = 0.0;
            self.in_step = 0;
        }
    }

    /// Integrated loudness in LUFS; `None` with under 400 ms, or nothing above the absolute gate.
    pub fn lufs(&self) -> Option<f64> {
        let loudness = |power: f64| -0.691 + 10.0 * power.log10();
        let blocks: Vec<f64> = self
            .steps
            .windows(STEPS_PER_BLOCK)
            .map(|w| w.iter().sum::<f64>() / STEPS_PER_BLOCK as f64)
            .filter(|p| loudness(*p) > ABSOLUTE_GATE_LUFS)
            .collect();
        let mean = |p: &[f64]| (!p.is_empty()).then(|| p.iter().sum::<f64>() / p.len() as f64);
        let gate = loudness(mean(&blocks)?) + RELATIVE_GATE_LU;
        let loud: Vec<f64> = blocks.into_iter().filter(|p| loudness(*p) > gate).collect();
        mean(&loud).map(loudness)
    }

    /// Loudness range in LU (EBU Tech 3342): between the quiet tenth and the loud twentieth of its 3 s stretches.
    pub fn range(&self) -> Option<f64> {
        let loudness = |power: f64| -0.691 + 10.0 * power.log10();
        let stretches: Vec<f64> =
            self.steps.windows(30).map(|w| w.iter().sum::<f64>() / 30.0).filter(|p| loudness(*p) > ABSOLUTE_GATE_LUFS).collect();
        let gate = loudness(stretches.iter().sum::<f64>() / stretches.len().max(1) as f64) - 20.0;
        let mut loud: Vec<f64> = stretches.into_iter().map(loudness).filter(|l| *l > gate).collect();
        loud.sort_by(f64::total_cmp);
        let at = |share: f64| loud.get(((loud.len().max(1) - 1) as f64 * share).round() as usize).copied();
        Some(at(0.95)? - at(0.10)?)
    }

    pub fn measured(&self) -> Option<Measured> {
        let gain = REFERENCE_LUFS - self.lufs()?;
        Some(Measured {
            track_gain_db: (gain * 100.0).round() / 100.0,
            track_peak: (f64::from(self.peak) * 1e6).round() / 1e6,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine(rate: u32, channels: usize, hz: f64, db: f64, seconds: f64) -> Vec<f32> {
        let amp = 10f64.powf(db / 20.0);
        (0..(f64::from(rate) * seconds) as usize)
            .flat_map(|i| {
                let v = (amp * (std::f64::consts::TAU * hz * i as f64 / f64::from(rate)).sin()) as f32;
                std::iter::repeat_n(v, channels)
            })
            .collect()
    }

    fn lufs_of(rate: u32, channels: usize, pcm: &[f32]) -> f64 {
        let mut m = Meter::new(rate, channels);
        // Pieces that never match a frame, as a decoder's can.
        for piece in pcm.chunks(1_001) {
            m.push(piece);
        }
        m.lufs().unwrap()
    }

    /// EBU Tech 3341, case 1 and 2: a 1 kHz stereo sine at -23 and -33 dBFS reads as many LUFS.
    #[test]
    fn a_reference_sine_reads_as_ebu_says_at_every_rate() {
        for rate in [44_100, 48_000, 96_000] {
            for db in [-23.0, -33.0] {
                let got = lufs_of(rate, 2, &sine(rate, 2, 1_000.0, db, 5.0));
                assert!((got - db).abs() < 0.1, "{rate} Hz, {db} dBFS: {got}");
            }
        }
        // One channel is half the power.
        let mono = lufs_of(48_000, 1, &sine(48_000, 1, 997.0, 0.0, 5.0));
        assert!((mono + 3.01).abs() < 0.1, "{mono}");
    }

    /// EBU Tech 3341, case 3: the quiet parts at both ends are gated out.
    #[test]
    fn quiet_passages_and_silence_do_not_make_a_song_quiet() {
        let mut pcm = sine(48_000, 2, 1_000.0, -36.0, 10.0);
        pcm.extend(sine(48_000, 2, 1_000.0, -23.0, 60.0));
        pcm.extend(sine(48_000, 2, 1_000.0, -36.0, 10.0));
        pcm.extend(vec![0.0; 48_000 * 2 * 20]);
        let got = lufs_of(48_000, 2, &pcm);
        assert!((got + 23.0).abs() < 0.1, "{got}");
    }

    #[test]
    fn the_gain_reaches_replaygains_reference_and_the_peak_is_the_samples() {
        let mut m = Meter::new(44_100, 2);
        m.push(&sine(44_100, 2, 1_000.0, -8.0, 3.0));
        let got = m.measured().unwrap();
        assert!((got.track_gain_db + 10.0).abs() < 0.1, "{got:?}");
        assert!((got.track_peak - 0.398).abs() < 0.001, "{got:?}");
    }

    #[test]
    fn silence_and_a_blip_have_no_loudness() {
        let mut m = Meter::new(44_100, 2);
        m.push(&vec![0.0; 44_100 * 4]);
        assert_eq!(m.measured(), None);
        let mut m = Meter::new(44_100, 2);
        m.push(&sine(44_100, 2, 1_000.0, -8.0, 0.2));
        m.push(&[f32::NAN, 0.1]);
        assert_eq!(m.measured(), None);
    }
}
