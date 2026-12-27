//! Skip silence

/// Below this on every sample of a chunk, the chunk is silent: media3's threshold (1024 in 16 bits,
/// about -30 dBFS), which is what Android's `skipSilenceEnabled` uses.
pub(super) const SILENCE_LEVEL: f32 = 1024.0 / 32768.0;
/// The unit silence is judged in.
pub(super) const SILENCE_CHUNK_MS: usize = 10;
/// A silence shorter than this is left alone: media3's `DEFAULT_MINIMUM_SILENCE_DURATION_US`.
pub(super) const SILENCE_MINIMUM_MS: usize = 100;
/// One chunk in this many of what follows is kept: media3's `DEFAULT_SILENCE_RETENTION_RATIO`, 0.2.
pub(super) const SILENCE_KEEP_ONE_IN: usize = 5;
/// The most of one silence kept: media3's `DEFAULT_MAX_SILENCE_TO_KEEP_DURATION_US`.
pub(super) const SILENCE_KEEP_MAX_MS: usize = 2_000;

/// Shortens a silent stretch as Android's `skipSilenceEnabled` does: a fifth of it, at most two
/// seconds, so the same setting sounds the same on every platform. Dropping chunks of what is under
/// the threshold rather than media3's fades: what is taken out is too quiet for the joins to show.
#[derive(Debug, Clone, Default)]
pub struct SilenceSkipper {
    /// Frames of silence in a row so far, across blocks.
    silent: usize,
    /// Frames of this silence kept so far.
    kept: usize,
}

impl SilenceSkipper {
    /// Removes the frames to skip from `samples` (interleaved, `channels` wide) and says how many.
    pub fn process(&mut self, samples: &mut Vec<f32>, channels: usize, rate: u32) -> usize {
        let ch = channels.max(1);
        let chunk = (rate as usize * SILENCE_CHUNK_MS / 1000).max(1);
        let minimum = rate as usize * SILENCE_MINIMUM_MS / 1000;
        let most = rate as usize * SILENCE_KEEP_MAX_MS / 1000;
        let frames = samples.len() / ch;
        let mut write = 0usize;
        let mut dropped = 0usize;
        let mut f = 0usize;
        while f < frames {
            let n = chunk.min(frames - f);
            let range = f * ch..(f + n) * ch;
            let quiet = samples[range.clone()].iter().all(|x| x.abs() < SILENCE_LEVEL);
            let kept = if quiet {
                let past = self.silent.saturating_sub(minimum) / chunk;
                let kept = self.silent < minimum || (self.kept < most && past.is_multiple_of(SILENCE_KEEP_ONE_IN));
                self.silent += n;
                if kept {
                    self.kept += n;
                }
                kept
            } else {
                self.reset();
                true
            };
            if kept {
                samples.copy_within(range, write);
                write += n * ch;
            } else {
                dropped += n;
            }
            f += n;
        }
        samples.truncate(write);
        dropped
    }

    pub fn reset(&mut self) {
        self.silent = 0;
        self.kept = 0;
    }
}
