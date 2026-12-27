//! Crossfade

use super::*;

/// Mixes the end of one track into the start of the next over `len` frames, equal-power (cosine out,
/// sine in), so two unrelated songs keep their loudness through the middle.
#[derive(Debug, Clone)]
pub struct Crossfader {
    len: usize,
    done: usize,
    channels: usize,
    /// Set for a mix on the beat: the bass of each song so far, by channel (outgoing, incoming), and how
    /// quickly it follows.
    bass: Option<(Vec<(f32, f32)>, f32)>,
}

/// Under this is the bass, of which a mix on the beat lets only one song's through at a time.
pub(super) const BASS_HZ: f64 = 180.0;

impl Crossfader {
    pub fn new(len_frames: usize, channels: usize) -> Self {
        Crossfader {
            len: len_frames.max(1),
            done: 0,
            channels: channels.max(1),
            bass: None,
        }
    }

    /// As a DJ does it: both songs at full level through the middle, and the bass handed over there. Two
    /// kicks and two bass lines at once are what makes a plain crossfade of two rhythms muddy.
    pub fn on_the_beat(len_frames: usize, channels: usize, rate: u32) -> Self {
        let plain = Crossfader::new(len_frames, channels);
        Crossfader { bass: Some((vec![(0.0, 0.0); plain.channels], 1.0 - one_pole(BASS_HZ, rate))), ..plain }
    }

    /// Mixes `outgoing` into `incoming` in place, frame by frame from where the last call stopped.
    /// Where `outgoing` is shorter (the old track ended early), it is silence.
    pub fn mix(&mut self, outgoing: &[f32], incoming: &mut [f32]) {
        let ch = self.channels;
        if let Some((bass, follow)) = &mut self.bass {
            for (i, frame) in incoming.chunks_exact_mut(ch).enumerate() {
                let p = ((self.done as f64 + 0.5) / self.len as f64).min(1.0);
                let part = |from: f64, to: f64| ((p - from) / (to - from)).clamp(0.0, 1.0);
                let fade_in = (part(0.0, 0.4) * FRAC_PI_2).sin() as f32;
                let fade_out = (part(0.6, 1.0) * FRAC_PI_2).cos() as f32;
                let handed = part(0.45, 0.55) as f32;
                for (c, x) in frame.iter_mut().enumerate() {
                    let old = outgoing.get(i * ch + c).copied().unwrap_or(0.0);
                    let (low_old, low_new) = &mut bass[c];
                    *low_old += (old - *low_old) * *follow;
                    *low_new += (*x - *low_new) * *follow;
                    *x = (*x - *low_new * (1.0 - handed)) * fade_in + (old - *low_old * handed) * fade_out;
                }
                self.done += 1;
            }
            return;
        }
        for (i, frame) in incoming.chunks_exact_mut(ch).enumerate() {
            let p = ((self.done as f64 + 0.5) / self.len as f64).min(1.0) * FRAC_PI_2;
            let (fade_out, fade_in) = (p.cos() as f32, p.sin() as f32);
            for (c, x) in frame.iter_mut().enumerate() {
                let old = outgoing.get(i * ch + c).copied().unwrap_or(0.0);
                *x = *x * fade_in + old * fade_out;
            }
            self.done += 1;
        }
    }

    pub fn is_done(&self) -> bool {
        self.done >= self.len
    }
}
