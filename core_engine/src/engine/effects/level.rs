//! Level — one gain per track

use super::*;

/// What decides one track's level: the caller's normalisation and the file's own ReplayGain.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct Level {
    pub gain_db: f32,
    pub replay_gain: Option<TrackGains>,
    pub album_run: bool,
}

impl Level {
    /// Android's rule: a file's ReplayGain where it has one and it is on, the caller's
    /// normalisation otherwise.
    pub fn linear(&self, cfg: &LevelConfig) -> f32 {
        if let Some(v) = replay_gain_volume(
            self.replay_gain.as_ref(),
            cfg.replay_gain,
            cfg.preamp_db,
            self.album_run,
        ) {
            return v;
        }
        if cfg.normalize {
            crate::engine::player::db_to_linear(self.gain_db)
        } else {
            1.0
        }
    }
}

/// `LocalReplayGain.volumeFor`: the album gain in album mode and the track gain otherwise, each
/// falling back to the other, plus the pre-amp; capped by the peak (the clip guard) and at 1, floored
/// at 0.1 so a bad tag cannot make a song inaudible. `None` when there is nothing to apply.
pub fn replay_gain_volume(
    tags: Option<&TrackGains>,
    mode: ReplayGainMode,
    preamp_db: f32,
    album_run: bool,
) -> Option<f32> {
    let tags = tags?;
    if mode == ReplayGainMode::Off {
        return None;
    }
    let album = mode == ReplayGainMode::Album || (mode == ReplayGainMode::Auto && album_run);
    let (gain, peak) = if album {
        (
            tags.album_gain_db.or(tags.track_gain_db),
            tags.album_peak.or(tags.track_peak),
        )
    } else {
        (
            tags.track_gain_db.or(tags.album_gain_db),
            tags.track_peak.or(tags.album_peak),
        )
    };
    let mut linear = 10f64.powf((gain? + f64::from(preamp_db)) / 20.0);
    if let Some(p) = peak.filter(|p| *p > 0.0) {
        linear = linear.min(1.0 / p);
    }
    Some((linear as f32).clamp(0.1, 1.0))
}

/// `TransitionFade.gain`: the multiplier at `position_ms` of a song `duration_ms` long, fading over
/// `fade_ms` at each end. A song shorter than two fades gets fades of a third of its length, so it is
/// never silent in the middle. Unknown length: fade in only.
pub fn transition_gain(position_ms: f64, duration_ms: Option<f64>, fade_ms: f64) -> f32 {
    if fade_ms <= 0.0 {
        return 1.0;
    }
    let duration = duration_ms.filter(|d| *d > 0.0);
    let fade = match duration {
        Some(d) => fade_ms.min(d / 3.0),
        None => fade_ms,
    };
    if fade <= 0.0 {
        return 1.0;
    }
    let fade_in = (position_ms / fade).clamp(0.0, 1.0);
    let fade_out = duration.map_or(1.0, |d| ((d - position_ms) / fade).clamp(0.0, 1.0));
    fade_in.min(fade_out) as f32
}

/// A value that moves to its target over a number of frames instead of jumping.
#[derive(Debug, Clone, Copy)]
pub struct Ramp {
    value: f32,
    target: f32,
    step: f32,
}

impl Ramp {
    pub fn at(value: f32) -> Self {
        Ramp {
            value,
            target: value,
            step: 0.0,
        }
    }

    /// Heads for `target`, arriving in `frames`.
    pub fn set(&mut self, target: f32, frames: usize) {
        if target == self.target {
            return;
        }
        self.target = target;
        self.step = (target - self.value).abs() / frames.max(1) as f32;
    }

    /// One frame on; the value for that frame.
    #[inline]
    pub fn tick(&mut self) -> f32 {
        if self.value < self.target {
            self.value = (self.value + self.step).min(self.target);
        } else if self.value > self.target {
            self.value = (self.value - self.step).max(self.target);
        }
        self.value
    }

    pub fn value(&self) -> f32 {
        self.value
    }

    pub fn is_settled(&self) -> bool {
        self.value == self.target
    }

    /// Jumps to the target: after a flush there is nothing to be smooth with.
    pub fn settle(&mut self) {
        self.value = self.target;
    }
}

/// [`SMOOTH_MS`] in frames at `rate`.
pub fn smooth_frames(rate: u32) -> usize {
    (rate as usize * SMOOTH_MS as usize / 1000).max(1)
}
