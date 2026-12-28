//! The metronome: a click on each beat of a song, over it. Where each falls is known by the song's own time, so it is
//! right whatever the speed, after any seek and round a loop.

use serde::{Deserialize, Serialize};

/// `{"type":"setClicks","token":…,"clicks":{…}}`
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Clicks {
    /// When each beat is, in the song's milliseconds, in order.
    pub beats: Vec<u32>,
    /// How each sounds: 0 a beat, 1 the first of a bar, 2 one half as strong. A beat past the end of these is a 0.
    pub kinds: Vec<u8>,
    /// How loud, 0 to 1.
    pub level: f32,
    /// Until here only the clicks are heard: a bar counted in.
    pub silent_until_ms: u32,
}

/// How long one rings.
const RINGS_MS: f64 = 45.0;

/// (hertz, how loud) of each kind; `ClickTrack.kt` and `WebAudioGraph.kt` sound the same ones.
const SOUNDS: [(f64, f64); 3] = [(1_000.0, 0.7), (1_600.0, 1.0), (1_250.0, 0.85)];

impl Clicks {
    /// Puts them over interleaved `samples`, which start at `from_ms` of the song.
    pub fn over(&self, samples: &mut [f32], channels: usize, rate: u32, from_ms: f64) {
        let rate = f64::from(rate.max(1));
        let frames = samples.len() / channels.max(1);
        let to_ms = from_ms + frames as f64 * 1000.0 / rate;
        let silent = ((f64::from(self.silent_until_ms) - from_ms) * rate / 1000.0).clamp(0.0, frames as f64) as usize;
        samples[..silent * channels].fill(0.0);
        let first = self.beats.partition_point(|b| f64::from(*b) + RINGS_MS <= from_ms);
        for (i, &beat) in self.beats.iter().enumerate().skip(first) {
            let beat = f64::from(beat);
            if beat >= to_ms {
                break;
            }
            let (hz, loud) = SOUNDS[usize::from(self.kinds.get(i).copied().unwrap_or(0)).min(2)];
            let start = ((beat - from_ms) * rate / 1000.0).max(0.0) as usize;
            let end = (((beat + RINGS_MS - from_ms) * rate / 1000.0) as usize).min(frames);
            for (n, frame) in samples.chunks_exact_mut(channels).enumerate().take(end).skip(start) {
                let t = (from_ms - beat) / 1000.0 + n as f64 / rate;
                // Up in a millisecond, which is what keeps it from tearing, and down like wood.
                let shape = (t * 1000.0).clamp(0.0, 1.0) * (-t * 90.0).exp();
                let x = ((std::f64::consts::TAU * hz * t).sin() * shape * loud) as f32 * self.level;
                frame.iter_mut().for_each(|s| *s += x);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_click_sounds_the_same_whatever_the_blocks_it_falls_in() {
        let clicks = Clicks { beats: vec![100, 600, 1_100], kinds: vec![1, 0], level: 0.5, silent_until_ms: 50 };
        let mut whole = vec![0.25f32; 48_000 * 2 * 3 / 2];
        clicks.over(&mut whole, 2, 48_000, 0.0);
        let mut pieces = vec![0.25f32; whole.len()];
        for (i, piece) in pieces.chunks_mut(1_000 * 2).enumerate() {
            clicks.over(piece, 2, 48_000, i as f64 * 1_000.0 / 48.0);
        }
        assert!(whole.iter().zip(&pieces).all(|(a, b)| (a - b).abs() < 1e-3));
        // Silent while it is counted in, and touched only where a beat is.
        assert!(whole[..48 * 50 * 2].iter().all(|x| *x == 0.0));
        assert!(whole[48 * 200 * 2..48 * 599 * 2].iter().all(|x| *x == 0.25));
        let loudest = |ms: usize| whole[48 * ms * 2..48 * (ms + 40) * 2].iter().fold(0f32, |m, x| m.max((x - 0.25).abs()));
        assert!(loudest(100) > loudest(600) && loudest(600) > 0.1);
    }
}
