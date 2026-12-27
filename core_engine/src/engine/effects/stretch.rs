//! Time-stretch — speed without pitch (WSOLA)

use super::*;

/// Length of each piece of input copied to the output.
pub(super) const SEQUENCE_MS: f64 = 40.0;
/// How much of each piece is crossfaded with the end of the previous one.
pub(super) const OVERLAP_MS: f64 = 10.0;
/// How far past its nominal place a piece may start, to line its waveform up with the previous.
pub(super) const SEEK_MS: f64 = 15.0;
/// Offsets tried in the first pass of the search; the best is refined to the frame.
pub(super) const SEEK_COARSE: usize = 4;

/// Waveform-similarity overlap-add: the output is built from pieces of the input, each taken a little
/// further along than the output has moved (`tempo` times as far), and each nudged to where its start
/// best continues the previous piece's end, so the joins are not heard as a warble. Duration changes
/// by `1 / tempo`; pitch does not change at all.
///
/// The same structure as SoundTouch's TDStretch, which is what most players use.
pub struct Stretch {
    channels: usize,
    tempo: f64,
    seq: usize,
    overlap: usize,
    seek: usize,
    /// Interleaved input not yet used up.
    input: Vec<f32>,
    /// Where the next piece nominally starts, in frames from the start of `input`.
    pos: f64,
    /// The last `overlap` frames of the previous piece, which the next crossfades out of.
    mid: Vec<f32>,
    /// Where in `input` the frame after `mid` is.
    mid_end: usize,
    /// The first piece starts as the input does instead of fading in: what comes before it is being heard.
    continuing: bool,
}

impl Stretch {
    pub fn new(rate: u32, channels: usize, tempo: f64) -> Self {
        let channels = channels.max(1);
        let frames = |ms: f64| ((f64::from(rate) * ms / 1000.0) as usize).max(4);
        let overlap = frames(OVERLAP_MS);
        let seq = frames(SEQUENCE_MS).max(2 * overlap + 1);
        Stretch {
            channels,
            tempo: tempo.clamp(0.1, 10.0),
            seq,
            overlap,
            seek: frames(SEEK_MS),
            input: Vec::new(),
            pos: 0.0,
            mid: vec![0.0; overlap * channels],
            mid_end: 0,
            continuing: false,
        }
    }

    /// One that takes over from the same audio unstretched, without a seam.
    pub fn continuing(rate: u32, channels: usize, tempo: f64) -> Self {
        Stretch { continuing: true, ..Stretch::new(rate, channels, tempo) }
    }

    pub fn tempo(&self) -> f64 {
        self.tempo
    }

    pub fn reset(&mut self) {
        self.input.clear();
        self.pos = 0.0;
        self.mid.fill(0.0);
        self.mid_end = 0;
    }

    /// Takes `input` (interleaved) and appends what is ready to `out`. Holds back about
    /// `SEQUENCE_MS + SEEK_MS` of input until more arrives; [`Stretch::finish`] lets it go.
    pub fn process(&mut self, input: &[f32], out: &mut Vec<f32>) {
        let ch = self.channels;
        let ov = self.overlap;
        self.input.extend_from_slice(input);
        loop {
            let base = self.pos as usize;
            if base + self.seek + self.seq > self.input.len() / ch {
                break;
            }
            if std::mem::take(&mut self.continuing) {
                self.mid.copy_from_slice(&self.input[..ov * ch]);
            }
            let start = base + self.best_offset(base);
            for i in 0..ov {
                // Linear crossfade, the previous piece's continuation out and this piece in.
                let w = (i as f32 + 0.5) / ov as f32;
                for c in 0..ch {
                    let a = self.mid[i * ch + c];
                    let b = self.input[(start + i) * ch + c];
                    out.push(a + (b - a) * w);
                }
            }
            out.extend_from_slice(&self.input[(start + ov) * ch..(start + self.seq - ov) * ch]);
            self.mid
                .copy_from_slice(&self.input[(start + self.seq - ov) * ch..(start + self.seq) * ch]);
            self.mid_end = start + self.seq;
            self.pos += (self.seq - ov) as f64 * self.tempo;
        }
        let used = (self.pos as usize).min(self.input.len() / ch);
        if used > 0 {
            self.input.drain(..used * ch);
            self.pos -= used as f64;
            self.mid_end = self.mid_end.saturating_sub(used);
        }
    }

    /// The end of the stream: what is held back, unstretched (a few tens of milliseconds).
    pub fn finish(&mut self, out: &mut Vec<f32>) {
        out.extend_from_slice(&self.mid);
        let from = self.mid_end.min(self.input.len() / self.channels) * self.channels;
        out.extend_from_slice(&self.input[from..]);
        self.reset();
    }

    /// The offset in `0..seek` at which the input best continues `mid`: normalised cross-correlation,
    /// coarse first and then to the frame around the best.
    fn best_offset(&self, base: usize) -> usize {
        let ch = self.channels;
        let len = self.overlap * ch;
        let score = |off: usize| -> f64 {
            let from = (base + off) * ch;
            let candidate = &self.input[from..from + len];
            let mut corr = 0.0f64;
            let mut energy = 0.0f64;
            for (a, b) in self.mid.iter().zip(candidate) {
                corr += f64::from(*a) * f64::from(*b);
                energy += f64::from(*b) * f64::from(*b);
            }
            if energy <= 1e-12 {
                0.0
            } else {
                corr / energy.sqrt()
            }
        };
        let mut best = 0usize;
        let mut best_score = f64::NEG_INFINITY;
        for off in (0..self.seek).step_by(SEEK_COARSE) {
            let s = score(off);
            if s > best_score {
                best_score = s;
                best = off;
            }
        }
        let lo = best.saturating_sub(SEEK_COARSE - 1);
        let hi = (best + SEEK_COARSE).min(self.seek);
        for off in lo..hi {
            let s = score(off);
            if s > best_score {
                best_score = s;
                best = off;
            }
        }
        best
    }
}

/// The pitch as a rate factor: a semitone is a twelfth of an octave.
pub fn pitch_factor(cfg: &EffectsConfig) -> f64 {
    2f64.powf(f64::from(cfg.pitch_semitones) / 12.0)
}

/// What the time-stretch has to do once the pitch has been made by resampling: resampling by `p`
/// already shortens by `p`, so the stretch makes up the rest of the speed.
pub fn tempo_of(cfg: &EffectsConfig) -> f64 {
    f64::from(cfg.speed) / pitch_factor(cfg)
}
