// core_engine/src/engine/effects/mod.rs
//
// What Android does with Media3's processors and `audiofx`, done here on the samples the engine
// already has: interleaved `f32`, at the device's rate once they leave the resampler.
//
// Per track, in the track's own time (so a fade knows where in the song it is):
//
//   decode → skip silence → level (ReplayGain or normalisation) × fade between songs
//          → resample (also the pitch) → remix → [crossfade with the next track]
//
// Then once, over whatever the device is about to hear:
//
//   equaliser + AutoEq (one biquad cascade) → impulse response → stereo tools → sound effect → room → time-stretch (speed)
//     → limiter → ring
//
// The pause fade and the anti-click ramps live in the ring (`ring::Consumer::fill`), because they
// have to act on what is already queued, not on what is decoded next.
//
// Nothing here allocates per sample, and nothing is recomputed per sample that only changes when
// the settings do: coefficients are designed on `Chain::configure`, and only if the curve changed.
// What does change with the settings is ramped over [`SMOOTH_MS`], so moving a slider is not a click.

use std::f64::consts::{FRAC_PI_2, PI};

use serde::{Deserialize, Serialize};

use crate::autoeq;
use crate::convolve::{self, Convolver};

/// The Q of the desktop's standard five bands. Android's bands are the device's own; the reference
/// implementation's (AOSP's bundled equaliser) are this wide.
pub const DEFAULT_Q: f32 = 0.96;

mod clicks;
mod config;
mod crossfade;
mod eq;
mod level;
mod reverb;
mod silence;
mod stereo;
mod stretch;

pub use clicks::Clicks;
pub use config::*;
pub use crossfade::*;
pub use eq::*;
pub use level::*;
pub use reverb::*;
pub use crate::filters::*;
pub use crate::limiter::*;
pub use crate::scene::*;
pub use silence::*;
pub use stereo::*;
pub use stretch::*;

/// Equaliser, stereo tools and time-stretch, at the device's format.
pub struct Chain {
    rate: u32,
    channels: usize,
    eq: Equalizer,
    /// What the cascade was designed from, so the same settings again redesign nothing.
    eq_from: Option<(EqConfig, AutoEqConfig)>,
    /// And the file it was made from; one that cannot be read is not tried again.
    impulse: (String, Option<Convolver>),
    stereo: Stereo,
    scenes: Scenes,
    reverb: Reverb,
    stretch: Option<Stretch>,
    limiter: Limiter,
}

impl Chain {
    pub fn new(rate: u32, channels: usize) -> Self {
        let channels = channels.max(1);
        Chain {
            rate,
            channels,
            eq: Equalizer::new(channels, rate),
            eq_from: None,
            impulse: Default::default(),
            stereo: Stereo::new(rate),
            scenes: Scenes::new(rate),
            reverb: Reverb::new(rate),
            stretch: None,
            limiter: Limiter::new(channels, rate),
        }
    }

    /// Takes the settings. Coefficients are designed only when the curve changed; a new tempo
    /// rebuilds the stretch (the player seeks right after, so nothing is lost).
    pub fn configure(&mut self, cfg: &EffectsConfig) {
        let from = (cfg.eq.clone(), cfg.auto_eq.clone());
        if self.eq_from.as_ref() != Some(&from) {
            let (coeffs, preamp_db) = eq_filters(cfg, self.rate);
            self.eq.set(coeffs, preamp_db);
            self.eq_from = Some(from);
        }
        if self.impulse.0 != cfg.impulse {
            let read = std::fs::read(&cfg.impulse).ok().and_then(|bytes| convolve::read(&bytes).ok());
            self.impulse = (cfg.impulse.clone(), read.map(|wav| Convolver::new(&wav, self.rate)));
        }
        self.stereo.set(&cfg.stereo);
        self.scenes.set(cfg.stereo.scene);
        self.reverb.set(cfg.stereo.reverb);
        let tempo = tempo_of(cfg);
        let wanted = (tempo - 1.0).abs() > 1e-6;
        let same = match &self.stretch {
            Some(s) => wanted && (s.tempo() - tempo).abs() < 1e-9,
            None => !wanted,
        };
        if !same {
            self.stretch = wanted.then(|| Stretch::new(self.rate, self.channels, tempo));
        }
    }

    /// Runs `samples` (interleaved at the device's format) through everything; answers what is ready.
    pub fn process(&mut self, mut samples: Vec<f32>) -> Vec<f32> {
        self.eq.process(&mut samples);
        if self.channels == 2 {
            if let Some(convolver) = &mut self.impulse.1 {
                convolver.process(&mut samples);
            }
            self.stereo.process(&mut samples);
            self.scenes.process(&mut samples);
            self.reverb.process(&mut samples);
        }
        let mut ready = match self.stretch.as_mut() {
            Some(stretch) => {
                let mut out = Vec::with_capacity(samples.len() * 2);
                stretch.process(&samples, &mut out);
                out
            }
            None => samples,
        };
        self.limiter.process(&mut ready);
        ready
    }

    /// The stream ended: whatever the stretch still holds.
    pub fn finish(&mut self, out: &mut Vec<f32>) {
        if let Some(stretch) = self.stretch.as_mut() {
            let from = out.len();
            stretch.finish(out);
            self.limiter.process(&mut out[from..]);
        }
    }

    /// A seek or a new track: forget the signal before it.
    pub fn reset(&mut self) {
        self.eq.reset();
        if let Some(convolver) = &mut self.impulse.1 {
            convolver.reset();
        }
        self.stereo.reset();
        self.scenes.reset();
        self.reverb.reset();
        if let Some(stretch) = self.stretch.as_mut() {
            stretch.reset();
        }
        self.limiter.reset();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RATE: u32 = 48_000;

    fn sine(hz: f64, amplitude: f64, frames: usize) -> Vec<f32> {
        (0..frames)
            .map(|i| ((2.0 * PI * hz * i as f64 / f64::from(RATE)).sin() * amplitude) as f32)
            .collect()
    }

    fn peak(x: &[f32]) -> f32 {
        x.iter().fold(0f32, |m, v| m.max(v.abs()))
    }

    /// The level of a signal whatever its frequency: a sampled sine's peak is only its amplitude when
    /// a sample lands on the crest, which at 8 kHz and 48 kHz (six samples a cycle) none may.
    fn rms(x: &[f32]) -> f64 {
        (x.iter().map(|v| f64::from(*v) * f64::from(*v)).sum::<f64>() / x.len() as f64).sqrt()
    }

    fn rising_zero_crossings(x: &[f32]) -> usize {
        x.windows(2).filter(|w| w[0] < 0.0 && w[1] >= 0.0).count()
    }

    fn run_mono(c: &Coeffs, input: &[f32]) -> Vec<f32> {
        let mut state = BiquadState::default();
        input
            .iter()
            .map(|x| state.run(c, f64::from(*x)) as f32)
            .collect()
    }

    #[test]
    fn a_biquad_at_zero_db_is_the_identity() {
        let input = sine(440.0, 0.5, 4_800);
        for kind in [FilterKind::Peak, FilterKind::LowShelf, FilterKind::HighShelf] {
            let c = Coeffs::rbj(kind, 1000.0, 0.0, 0.96, f64::from(RATE));
            let out = run_mono(&c, &input);
            let worst = input
                .iter()
                .zip(&out)
                .fold(0f32, |m, (a, b)| m.max((a - b).abs()));
            assert!(worst < 1e-6, "{kind:?} at 0 dB changed the signal by {worst}");
            assert!(
                Coeffs::design(kind, 1000.0, 0.0, 0.96, f64::from(RATE)).is_none(),
                "a 0 dB band is left out of the cascade"
            );
        }
    }

    #[test]
    fn a_six_db_peak_doubles_a_sine_at_its_centre() {
        let c = Coeffs::design(FilterKind::Peak, 1000.0, 6.0, 1.0, f64::from(RATE)).expect("a filter");
        let out = run_mono(&c, &sine(1000.0, 0.25, RATE as usize));
        let settled = peak(&out[RATE as usize / 2..]);
        let ratio = settled / 0.25;
        assert!((ratio - 1.995).abs() < 0.03, "gain {ratio} at the centre");
        // And leaves a sine far from it alone.
        let far = run_mono(&c, &sine(60.0, 0.25, RATE as usize));
        let ratio = peak(&far[RATE as usize / 2..]) / 0.25;
        assert!((ratio - 1.0).abs() < 0.05, "gain {ratio} four octaves away");
    }

    #[test]
    fn shelves_lift_their_side_and_leave_the_other() {
        let rate = f64::from(RATE);
        let low = Coeffs::design(FilterKind::LowShelf, 200.0, 6.0, 0.7, rate).expect("a filter");
        let high = Coeffs::design(FilterKind::HighShelf, 2000.0, 6.0, 0.7, rate).expect("a filter");
        let half = RATE as usize / 2;
        let gain = |c: &Coeffs, hz: f64| {
            let input = sine(hz, 0.25, RATE as usize);
            rms(&run_mono(c, &input)[half..]) / rms(&input[half..])
        };
        assert!((gain(&low, 20.0) - 1.995).abs() < 0.1);
        assert!((gain(&low, 8000.0) - 1.0).abs() < 0.03);
        assert!((gain(&high, 16000.0) - 1.995).abs() < 0.1);
        assert!((gain(&high, 60.0) - 1.0).abs() < 0.03);
    }

    #[test]
    fn the_equaliser_keeps_channels_apart_and_moves_to_a_new_curve_without_a_jump() {
        let mut eq = Equalizer::new(2, RATE);
        let curve = |db: f64| vec![Coeffs::design(FilterKind::Peak, 1000.0, db, 1.0, f64::from(RATE)).expect("a filter")];
        eq.set(curve(6.0), 0.0);
        // Left a sine, right silence.
        let left = sine(1000.0, 0.25, RATE as usize);
        let mut buf: Vec<f32> = left.iter().flat_map(|x| [*x, 0.0]).collect();
        eq.process(&mut buf);
        let (frames, _) = buf.as_chunks::<2>();
        assert!(frames.iter().all(|f| f[1] == 0.0), "the right channel stayed silent");
        let settled: Vec<f32> = frames[frames.len() / 2..].iter().map(|f| f[0]).collect();
        assert!((peak(&settled) / 0.25 - 1.995).abs() < 0.03);

        // Back to flat: the level falls over the smoothing time, it does not step.
        eq.set(Vec::new(), 0.0);
        let mut more: Vec<f32> = sine(1000.0, 0.25, RATE as usize / 10).iter().flat_map(|x| [*x, 0.0]).collect();
        eq.process(&mut more);
        let lefts: Vec<f32> = more.iter().step_by(2).copied().collect();
        let biggest_step = lefts.windows(2).fold(0f32, |m, w| m.max((w[1] - w[0]).abs()));
        // The sine itself (1 kHz at 0.5 peak) moves up to 0.065 a sample at 48 kHz; switching the
        // curve at once would add a jump of up to 0.25 on top.
        assert!(biggest_step < 0.1, "step {biggest_step}");
        let tail = &lefts[lefts.len() / 2..];
        assert!((peak(tail) / 0.25 - 1.0).abs() < 0.03, "flat again");
    }

    #[test]
    fn autoeq_bands_apply_their_curve() {
        // A flat -6 dB curve, which is what a pre-amp alone looks like through `autoeq::bands`.
        let peq = autoeq::Peq { preamp_db: -6.0, filters: vec![autoeq::Filter { kind: autoeq::Kind::Peak, fc: 1000.0, gain_db: 0.0, q: 1.0 }] };
        let bands: Vec<GraphicBand> = autoeq::bands(&peq, 32)
            .into_iter()
            .map(|b| GraphicBand { cutoff_hz: b.cutoff_hz, gain_db: b.gain_db })
            .collect();
        let (filters, preamp) = graphic_filters(&bands, f64::from(RATE));
        assert!(filters.is_empty(), "a flat curve is all pre-amp");
        assert!((preamp + 6.0).abs() < 0.01);

        // A peak in the profile shows up where it was, through the bands.
        let peq = autoeq::Peq { preamp_db: 0.0, filters: vec![autoeq::Filter { kind: autoeq::Kind::Peak, fc: 1000.0, gain_db: 6.0, q: 1.0 }] };
        let bands: Vec<GraphicBand> = autoeq::bands(&peq, 32)
            .into_iter()
            .map(|b| GraphicBand { cutoff_hz: b.cutoff_hz, gain_db: b.gain_db })
            .collect();
        let cfg = EffectsConfig {
            auto_eq: AutoEqConfig { enabled: true, peq: String::new(), bands },
            ..Default::default()
        };
        let (filters, preamp) = eq_filters(&cfg, RATE);
        let mut eq = Equalizer::new(1, RATE);
        eq.set(filters, preamp);
        let gain_at = |eq: &mut Equalizer, hz: f64| {
            eq.reset();
            let mut buf = sine(hz, 0.1, RATE as usize);
            eq.process(&mut buf);
            peak(&buf[RATE as usize / 2..]) / 0.1
        };
        let centre = 20.0 * gain_at(&mut eq, 1000.0).log10();
        let far = 20.0 * gain_at(&mut eq, 60.0).log10();
        assert!((centre - 6.0).abs() < 1.0, "{centre} dB at the peak");
        assert!(far.abs() < 1.0, "{far} dB away from it");
    }

    #[test]
    fn an_equaliser_that_raises_makes_its_own_room() {
        let up = |freq_hz| EqBand { freq_hz, gain_db: 9.0, q: 0.7, ..Default::default() };
        let mut cfg = EffectsConfig {
            eq: EqConfig { enabled: true, preamp_db: 0.0, bands: vec![up(60.0), up(120.0)] },
            ..Default::default()
        };
        let (filters, preamp) = eq_filters(&cfg, RATE);
        assert!(preamp < -9.5, "two neighbours raise more than either: {preamp}");
        let mut eq = Equalizer::new(1, RATE);
        eq.set(filters, preamp);
        eq.reset();
        for hz in [60.0, 85.0, 120.0] {
            let mut buf = sine(hz, 1.0, RATE as usize);
            eq.process(&mut buf);
            assert!(peak(&buf[RATE as usize / 2..]) <= 1.005, "{hz} Hz is cut");
        }

        // Room left by hand counts, and a curve that only lowers asks for none.
        cfg.eq.preamp_db = -20.0;
        assert_eq!(eq_filters(&cfg, RATE).1, -20.0);
        cfg.eq = EqConfig { enabled: true, preamp_db: 0.0, bands: vec![EqBand { gain_db: -6.0, ..Default::default() }] };
        assert!(eq_filters(&cfg, RATE).1.abs() < 0.01);
    }

    #[test]
    fn the_limiter_keeps_under_full_and_touches_nothing_else() {
        let mut limiter = Limiter::new(2, RATE);
        let under = sine(440.0, 0.99, 9_600);
        let mut buf = under.clone();
        limiter.process(&mut buf);
        assert_eq!(buf, under);

        // Twice too loud for a tenth of a second, in the middle of a quiet stretch.
        let quiet = sine(440.0, 0.3, 48_000);
        let loud = sine(440.0, 2.0, 9_600);
        let mut all: Vec<f32> = [&quiet[..], &loud[..], &quiet[..]].concat();
        for block in all.chunks_mut(4_096) {
            limiter.process(block);
        }
        assert!(peak(&all) <= 1.000_001, "{}", peak(&all));
        assert!(all[..40_000] == quiet[..40_000], "nothing long before it");
        assert!(peak(&all[50_000..57_000]) > 0.95, "no more than it takes");
        assert!(all[100_000..] == quiet[100_000 - 57_600..], "and it lets go");
        // Turned down, not cut: a sine keeps its shape but for its very crests, where a cut one is flat two thirds of the time.
        let flat = all[50_000..57_000].windows(4).filter(|w| w[0].abs() > 0.98 && w[0] == w[2]).count();
        assert!(flat < 140, "{flat} of 7000");
    }

    #[test]
    fn a_level_moves_every_song_and_raises_none_past_full() {
        let at = |gain_db: f32, offset_db: f32| {
            let level = Level { gain_db, ..Default::default() };
            20.0 * level.linear(&LevelConfig { offset_db, ..Default::default() }).log10()
        };
        assert!((at(-6.0, -5.0) + 11.0).abs() < 0.01);
        // Two dB under the reference: nothing to do there, and level with the rest five under it.
        assert_eq!(at(2.0, 0.0), 0.0);
        assert!((at(2.0, -5.0) + 3.0).abs() < 0.01);
        assert_eq!(at(-1.0, 3.0), 0.0);

        let off = LevelConfig { normalize: false, offset_db: -5.0, ..Default::default() };
        assert_eq!(Level { gain_db: -6.0, ..Default::default() }.linear(&off), 1.0);
        let file = Level { replay_gain: Some(TrackGains { track_gain_db: Some(-8.0), ..Default::default() }), ..Default::default() };
        let quiet = LevelConfig { offset_db: -5.0, ..Default::default() };
        assert!((20.0 * file.linear(&quiet).log10() + 9.0).abs() < 0.01, "-8, 4 of pre-amp and the level");
    }

    #[test]
    fn a_parametric_profile_is_used_filter_by_filter() {
        let text = "Preamp: -3.0 dB\nFilter 1: ON PK Fc 1000 Hz Gain 6.0 dB Q 1.00\nFilter 2: ON LSC Fc 105 Hz Gain 0.0 dB Q 0.70";
        let cfg = EffectsConfig {
            auto_eq: AutoEqConfig { enabled: true, peq: text.into(), bands: Vec::new() },
            ..Default::default()
        };
        let (filters, preamp) = eq_filters(&cfg, RATE);
        assert_eq!(filters.len(), 1, "the 0 dB shelf is left out");
        assert_eq!(preamp, -3.0);
        assert_eq!(filters[0], Coeffs::rbj(FilterKind::Peak, 1000.0, 6.0, 1.0, f64::from(RATE)));
    }

    #[test]
    fn mono_of_opposite_channels_is_silence() {
        let mut stereo = Stereo::new(RATE);
        stereo.set(&StereoConfig { mono: true, ..Default::default() });
        stereo.reset(); // straight to the setting, no ramp
        let left = sine(440.0, 0.5, 4_800);
        let mut buf: Vec<f32> = left.iter().flat_map(|x| [*x, -*x]).collect();
        stereo.process(&mut buf);
        assert!(peak(&buf) < 1e-6, "L and -L summed to {}", peak(&buf));
    }

    #[test]
    fn balance_hard_left_mutes_the_right() {
        assert_eq!(balance_gains(-100), (1.0, 0.0));
        assert_eq!(balance_gains(100), (0.0, 1.0));
        assert_eq!(balance_gains(0), (1.0, 1.0));
        assert_eq!(balance_gains(50), (0.5, 1.0));
        let mut stereo = Stereo::new(RATE);
        stereo.set(&StereoConfig { balance: -100, ..Default::default() });
        stereo.reset();
        let mut buf: Vec<f32> = sine(440.0, 0.5, 4_800).iter().flat_map(|x| [*x, *x]).collect();
        stereo.process(&mut buf);
        let (frames, _) = buf.as_chunks::<2>();
        assert!(frames.iter().all(|f| f[1] == 0.0));
        assert!(frames.iter().any(|f| f[0].abs() > 0.4), "the left still plays");
    }

    #[test]
    fn width_zero_is_mono_and_one_leaves_the_signal_alone() {
        let input: Vec<f32> = sine(440.0, 0.5, 4_800).iter().flat_map(|x| [*x, 0.25 * *x]).collect();
        let mut stereo = Stereo::new(RATE);
        stereo.set(&StereoConfig { width: 0.0, ..Default::default() });
        stereo.reset();
        let mut buf = input.clone();
        stereo.process(&mut buf);
        let (frames, _) = buf.as_chunks::<2>();
        assert!(frames.iter().all(|f| (f[0] - f[1]).abs() < 1e-6));
        let mut neutral = Stereo::new(RATE);
        let mut same = input.clone();
        neutral.process(&mut same);
        assert_eq!(same, input);
    }

    #[test]
    fn an_ear_that_needs_more_treble_gets_it_and_the_other_does_not() {
        let mut stereo = Stereo::new(RATE);
        stereo.set(&StereoConfig { ears: [[0.0; 6], [0.0, 0.0, 0.0, 0.0, 6.0, 0.0]], ..Default::default() });
        let mut buf: Vec<f32> = (0..RATE as usize).flat_map(|n| [(n as f32 * 4_000.0 / RATE as f32 * std::f32::consts::TAU).sin() * 0.25; 2]).collect();
        stereo.process(&mut buf);
        let peak = |c: usize| buf.iter().skip(RATE as usize + c).step_by(2).fold(0.0f32, |m, x| m.max(x.abs()));
        assert!((peak(0) - 0.25).abs() < 0.005 && (peak(1) - 0.499).abs() < 0.01, "{} {}", peak(0), peak(1));
    }

    #[test]
    fn a_stereo_toggle_ramps_in() {
        let mut stereo = Stereo::new(RATE);
        stereo.set(&StereoConfig { balance: -100, ..Default::default() });
        let mut buf = vec![1.0f32; 2 * smooth_frames(RATE) * 2];
        stereo.process(&mut buf);
        let rights: Vec<f32> = buf.iter().skip(1).step_by(2).copied().collect();
        assert!(rights.windows(2).all(|w| w[1] <= w[0]), "the right goes down, never up");
        assert!(rights[0] > 0.9, "starting from where it was");
        assert_eq!(*rights.last().expect("frames"), 0.0, "and ending muted");
    }

    #[test]
    fn the_fade_between_songs_ramps_in_and_out_monotonically() {
        let duration = Some(10_000.0);
        let gains: Vec<f32> = (0..=10_000).step_by(10).map(|ms| transition_gain(f64::from(ms), duration, 2_000.0)).collect();
        assert_eq!(gains[0], 0.0);
        assert_eq!(*gains.last().expect("gains"), 0.0);
        let middle = gains.len() / 2;
        assert!(gains[..middle].windows(2).all(|w| w[1] >= w[0]), "fade in rises");
        assert!(gains[middle..].windows(2).all(|w| w[1] <= w[0]), "fade out falls");
        assert_eq!(gains[middle], 1.0);
        // A song shorter than two fades: a third of it each, never silent in the middle.
        assert!((transition_gain(1_500.0, Some(3_000.0), 5_000.0) - 1.0).abs() < 1e-6);
        // No length known: fade in only.
        assert_eq!(transition_gain(60_000.0, None, 2_000.0), 1.0);
        assert_eq!(transition_gain(500.0, Some(10_000.0), 0.0), 1.0, "off");
    }

    #[test]
    fn replay_gain_follows_the_mode_and_never_clips_past_the_peak() {
        let tags = TrackGains { track_gain_db: Some(-8.0), album_gain_db: Some(-4.0), track_peak: Some(0.9), album_peak: Some(0.95) };
        let track = replay_gain_volume(Some(&tags), ReplayGainMode::Track, 0.0, true).expect("a gain");
        assert!((track - 0.398).abs() < 0.001, "{track}");
        let album = replay_gain_volume(Some(&tags), ReplayGainMode::Album, 0.0, false).expect("a gain");
        assert!((album - 0.631).abs() < 0.001, "{album}");
        let auto_in_album = replay_gain_volume(Some(&tags), ReplayGainMode::Auto, 0.0, true).expect("a gain");
        assert_eq!(auto_in_album, album);
        let auto_in_a_mix = replay_gain_volume(Some(&tags), ReplayGainMode::Auto, 0.0, false).expect("a gain");
        assert_eq!(auto_in_a_mix, track);
        // +12 dB of pre-amp would push it over: the peak (and 1.0) stop it.
        let loud = TrackGains { track_gain_db: Some(2.0), track_peak: Some(1.25), ..Default::default() };
        let capped = replay_gain_volume(Some(&loud), ReplayGainMode::Track, 12.0, false).expect("a gain");
        assert!((capped - 0.8).abs() < 1e-6, "{capped}");
        assert_eq!(replay_gain_volume(Some(&tags), ReplayGainMode::Off, 0.0, false), None);
        assert_eq!(replay_gain_volume(None, ReplayGainMode::Track, 0.0, false), None);
    }

    #[test]
    fn a_level_falls_back_to_the_callers_normalisation() {
        let cfg = LevelConfig::default();
        let stream = Level { gain_db: -6.0, ..Default::default() };
        assert!((stream.linear(&cfg) - 0.501).abs() < 0.001);
        let off = LevelConfig { normalize: false, ..cfg };
        assert_eq!(stream.linear(&off), 1.0);
        let tagged = Level { gain_db: -6.0, replay_gain: Some(TrackGains { track_gain_db: Some(-10.0), ..Default::default() }), album_run: false };
        // -10 dB + the 4 dB pre-amp.
        assert!((tagged.linear(&cfg) - 0.501).abs() < 0.001);
    }

    #[test]
    fn wsola_changes_the_duration_by_the_tempo_and_keeps_the_pitch() {
        let input = sine(440.0, 0.5, RATE as usize * 2);
        for tempo in [0.5, 0.8, 1.25, 2.0] {
            let mut stretch = Stretch::new(RATE, 1, tempo);
            let mut out = Vec::new();
            for block in input.chunks(1_153) {
                stretch.process(block, &mut out);
            }
            stretch.finish(&mut out);
            let expected = input.len() as f64 / tempo;
            let slack = 0.1 * f64::from(RATE); // the held-back window, at most
            assert!(
                (out.len() as f64 - expected).abs() < slack,
                "tempo {tempo}: {} frames for {expected}",
                out.len()
            );
            // 440 cycles per second of output, whatever its length.
            let body = &out[RATE as usize / 10..out.len() - RATE as usize / 10];
            let hz = rising_zero_crossings(body) as f64 / (body.len() as f64 / f64::from(RATE));
            assert!((hz - 440.0).abs() < 8.0, "tempo {tempo}: {hz} Hz");
        }
    }

    #[test]
    fn wsola_keeps_stereo_channels_apart() {
        let left = sine(300.0, 0.5, RATE as usize);
        let interleaved: Vec<f32> = left.iter().flat_map(|x| [*x, 0.0]).collect();
        let mut stretch = Stretch::new(RATE, 2, 1.5);
        let mut out = Vec::new();
        stretch.process(&interleaved, &mut out);
        let (frames, _) = out.as_chunks::<2>();
        assert!(frames.iter().all(|f| f[1] == 0.0));
        assert!(frames.iter().any(|f| f[0].abs() > 0.4));
    }

    #[test]
    fn the_tempo_makes_up_what_the_pitch_does_not() {
        let cfg = EffectsConfig { speed: 1.5, pitch_semitones: 12.0, ..Default::default() };
        assert!((pitch_factor(&cfg) - 2.0).abs() < 1e-9);
        assert!((tempo_of(&cfg) - 0.75).abs() < 1e-9, "resampling halves it; the stretch lengthens it back");
        assert!((tempo_of(&EffectsConfig::default()) - 1.0).abs() < 1e-12);
    }

    #[test]
    fn a_silence_keeps_a_fifth_of_itself_as_on_the_phone() {
        let mut skipper = SilenceSkipper::default();
        let sound = sine(440.0, 0.5, 4_800);
        let mut samples = sound.clone();
        samples.extend(std::iter::repeat_n(0.0f32, RATE as usize * 3)); // three seconds of nothing
        samples.extend_from_slice(&sound);
        let total = samples.len();
        let dropped = skipper.process(&mut samples, 1, RATE);
        assert_eq!(samples.len() + dropped, total);
        let gap_ms = (samples.len() - sound.len() * 2) * 1000 / RATE as usize;
        // The first 100 ms whole, then a fifth of the other 2900.
        assert!((660..=700).contains(&gap_ms), "{gap_ms} ms of the gap is left");
    }

    #[test]
    fn a_silence_under_the_minimum_is_left_alone() {
        let mut skipper = SilenceSkipper::default();
        let sound = sine(440.0, 0.5, 4_800);
        let mut short = sound.clone();
        short.extend(std::iter::repeat_n(0.0f32, RATE as usize / 20)); // 50 ms
        short.extend_from_slice(&sound);
        let before = short.len();
        assert_eq!(skipper.process(&mut short, 1, RATE), 0);
        assert_eq!(short.len(), before);
    }

    #[test]
    fn a_very_long_silence_keeps_at_most_two_seconds() {
        let mut skipper = SilenceSkipper::default();
        let mut samples = vec![0.0f32; RATE as usize * 60];
        skipper.process(&mut samples, 1, RATE);
        let kept_ms = samples.len() * 1000 / RATE as usize;
        assert!((2_000..=2_010).contains(&kept_ms), "{kept_ms} ms of a minute is left");
    }

    #[test]
    fn a_crossfade_is_as_long_as_the_incoming_audio_and_continuous() {
        const LEN: usize = 4_800;
        let mut fader = Crossfader::new(LEN, 1);
        // Both tracks hold the same level: equal-power rises in the middle but never jumps.
        let outgoing = [0.5f32; LEN];
        let mut incoming = [0.5f32; LEN + 1_000];
        fader.mix(&outgoing, &mut incoming);
        assert!(fader.is_done());
        assert!((incoming[0] - 0.5).abs() < 0.01, "starts at the old track");
        assert!((incoming[LEN - 1] - 0.5).abs() < 0.01, "ends at the new one");
        assert!(incoming[LEN..].iter().all(|x| *x == 0.5), "after it, the new track alone, all of it");
        let biggest_step = incoming.windows(2).fold(0f32, |m, w| m.max((w[1] - w[0]).abs()));
        assert!(biggest_step < 0.001, "step {biggest_step}");
        // In pieces, the same curve.
        let mut whole = [0.25f32; 1_000];
        Crossfader::new(1_000, 1).mix(&[0.75; 1_000], &mut whole);
        let mut pieces = [0.25f32; 1_000];
        let mut fader = Crossfader::new(1_000, 1);
        let (a, b) = pieces.split_at_mut(300);
        fader.mix(&[0.75; 300], a);
        fader.mix(&[0.75; 700], b);
        assert_eq!(whole, pieces);
    }

    #[test]
    fn the_chain_is_bit_exact_when_nothing_is_on() {
        let mut chain = Chain::new(RATE, 2);
        chain.configure(&EffectsConfig::default());
        let input: Vec<f32> = sine(440.0, 0.5, 4_800).iter().flat_map(|x| [*x, -0.5 * *x]).collect();
        assert_eq!(chain.process(input.clone()), input);
    }

    #[test]
    fn nonsense_settings_are_brought_into_range() {
        let cfg = EffectsConfig {
            speed: f32::NAN,
            pitch_semitones: 40.0,
            stereo: StereoConfig { balance: 900, width: -3.0, ..Default::default() },
            eq: EqConfig { enabled: true, preamp_db: f32::INFINITY, bands: vec![EqBand { gain_db: 90.0, ..Default::default() }] },
            ..Default::default()
        }
        .sanitized();
        assert_eq!(cfg.speed, 1.0);
        assert_eq!(cfg.pitch_semitones, 12.0);
        assert_eq!(cfg.stereo.balance, 100);
        assert_eq!(cfg.stereo.width, 0.0);
        assert_eq!(cfg.eq.preamp_db, 0.0);
        assert_eq!(cfg.eq.bands[0].gain_db, 24.0);
    }

    /// How much of `hz` each song has in a mix on the beat, at 30 % and at 70 % of it.
    fn heard_in_a_mix(hz: f64) -> [(f32, f32); 2] {
        let rate = 48_000u32;
        let n = rate as usize * 2;
        let tone: Vec<f32> = (0..n).map(|i| (std::f64::consts::TAU * hz * i as f64 / f64::from(rate)).sin() as f32).collect();
        let silence = vec![0f32; n];
        let level = |outgoing: &[f32], incoming: &[f32]| {
            let mut mixed = incoming.to_vec();
            let mut mixer = Crossfader::on_the_beat(n, 1, rate);
            mixed.chunks_mut(1_000).zip(outgoing.chunks(1_000)).for_each(|(i, o)| mixer.mix(o, i));
            assert!(mixer.is_done());
            [0.3, 0.7].map(|at| {
                let from = (n as f64 * at) as usize;
                mixed[from..from + 4_800].iter().fold(0f32, |a, x| a.max(x.abs()))
            })
        };
        let (old, new) = (level(&tone, &silence), level(&silence, &tone));
        [(old[0], new[0]), (old[1], new[1])]
    }

    #[test]
    fn a_mix_on_the_beat_hands_the_bass_over() {
        let [(old, new), (old_after, new_after)] = heard_in_a_mix(40.0);
        assert!(old > 0.95 && new < 0.4, "before: {old} and {new}");
        assert!(new_after > 0.95 && old_after < 0.4, "after: {old_after} and {new_after}");
        // What is not bass sounds from both.
        let [(old, new), (old_after, new_after)] = heard_in_a_mix(2_000.0);
        assert!(old > 0.95 && new > 0.85 && old_after > 0.85 && new_after > 0.95);
    }

    #[test]
    fn a_continuing_stretch_starts_as_its_input_does() {
        let tone: Vec<f32> = (0..48_000).map(|i| (i as f32 * 0.05).cos()).collect();
        let mut out = Vec::new();
        Stretch::continuing(48_000, 1, 1.05).process(&tone, &mut out);
        assert!(out[..480].iter().zip(&tone).all(|(a, b)| (a - b).abs() < 1e-3));
    }
}
