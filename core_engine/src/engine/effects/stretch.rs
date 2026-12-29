//! What the engine asks of [`crate::stretch`].

use super::*;
pub use crate::stretch::*;

/// The pitch as a rate factor: a semitone is a twelfth of an octave.
pub fn pitch_factor(cfg: &EffectsConfig) -> f64 {
    2f64.powf(f64::from(cfg.pitch_semitones) / 12.0)
}

/// What the time-stretch has to do once the pitch has been made by resampling: resampling by `p`
/// already shortens by `p`, so the stretch makes up the rest of the speed.
pub fn tempo_of(cfg: &EffectsConfig) -> f64 {
    f64::from(cfg.speed) / pitch_factor(cfg)
}
