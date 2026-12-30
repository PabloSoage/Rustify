//! Biquads — the equaliser and AutoEq

use super::*;

/// A chain of biquads with its own memory per channel.
#[derive(Debug, Clone)]
pub(super) struct Cascade {
    coeffs: Vec<Coeffs>,
    /// `channels × coeffs.len()`, channel by channel.
    states: Vec<BiquadState>,
}

impl Cascade {
    fn new(coeffs: Vec<Coeffs>, channels: usize) -> Self {
        let states = vec![BiquadState::default(); coeffs.len() * channels];
        Cascade { coeffs, states }
    }

    #[inline]
    fn run(&mut self, channel: usize, x: f64) -> f64 {
        let n = self.coeffs.len();
        let states = &mut self.states[channel * n..(channel + 1) * n];
        let mut y = x;
        for (state, c) in states.iter_mut().zip(&self.coeffs) {
            y = state.run(c, y);
        }
        y
    }

    fn reset(&mut self) {
        self.states.fill(BiquadState::default());
    }
}

/// The equaliser and AutoEq, as one cascade with one pre-amp. A new curve does not replace the old
/// one at once: both run for [`SMOOTH_MS`] and the output crossfades from one to the other.
pub struct Equalizer {
    channels: usize,
    smooth: usize,
    current: Cascade,
    previous: Option<Cascade>,
    /// 0 → 1 while moving from `previous` to `current`.
    blend: Ramp,
    preamp: Ramp,
}

impl Equalizer {
    pub fn new(channels: usize, rate: u32) -> Self {
        let channels = channels.max(1);
        Equalizer {
            channels,
            smooth: smooth_frames(rate),
            current: Cascade::new(Vec::new(), channels),
            previous: None,
            blend: Ramp::at(1.0),
            preamp: Ramp::at(1.0),
        }
    }

    /// A new curve and pre-amp. The same curve again only moves the pre-amp.
    pub fn set(&mut self, coeffs: Vec<Coeffs>, preamp_db: f32) {
        self.preamp
            .set(crate::engine::player::db_to_linear(preamp_db), self.smooth);
        if coeffs == self.current.coeffs {
            return;
        }
        let mut next = Cascade::new(coeffs, self.channels);
        if next.coeffs.len() == self.current.coeffs.len() {
            next.states.clone_from(&self.current.states);
        }
        self.previous = Some(std::mem::replace(&mut self.current, next));
        self.blend = Ramp::at(0.0);
        self.blend.set(1.0, self.smooth);
    }

    fn is_bypassed(&self) -> bool {
        self.current.coeffs.is_empty()
            && self.previous.is_none()
            && self.preamp.is_settled()
            && self.preamp.value() == 1.0
    }

    pub fn process(&mut self, buf: &mut [f32]) {
        if self.is_bypassed() {
            return;
        }
        for frame in buf.chunks_exact_mut(self.channels) {
            let gain = f64::from(self.preamp.tick());
            let blend = if self.previous.is_some() {
                f64::from(self.blend.tick())
            } else {
                1.0
            };
            for (c, x) in frame.iter_mut().enumerate() {
                let input = f64::from(*x);
                let mut y = self.current.run(c, input);
                if let Some(old) = self.previous.as_mut() {
                    let was = old.run(c, input);
                    y = was + (y - was) * blend;
                }
                *x = (y * gain) as f32;
            }
            if self.previous.is_some() && self.blend.is_settled() {
                self.previous = None;
            }
        }
    }

    /// After a seek or a new track: no ringing from what came before, and no ramp left half done.
    pub fn reset(&mut self) {
        self.current.reset();
        self.previous = None;
        self.blend = Ramp::at(1.0);
        self.preamp.settle();
    }
}

/// Rounds of the fit in [`graphic_filters`], and how much of what is missing each round corrects.
pub(super) const FIT_ROUNDS: usize = 16;
pub(super) const FIT_STEP: f64 = 0.7;

/// AutoEq's graphic bands as peaking filters: each centred between its lower and upper edge and as
/// wide as the band, so that the cascade passes through every band's gain at that band's centre.
///
/// Neighbouring peaks overlap, so giving each filter its band's gain overshoots a broad bump by half
/// again (the classic graphic-equaliser error). The gains are therefore fitted: a few rounds of
/// correcting each one by what the whole cascade still misses at its centre. The bands' mean becomes
/// a pre-amp and the filters carry only the difference. Answers the filters and that pre-amp.
pub fn graphic_filters(bands: &[GraphicBand], rate: f64) -> (Vec<Coeffs>, f32) {
    if bands.is_empty() {
        return (Vec::new(), 0.0);
    }
    let mean = bands.iter().map(|b| b.gain_db).sum::<f32>() / bands.len() as f32;
    // (centre, Q, target): `autoeq::bands` starts its first band at 20 Hz.
    let mut lower = 20.0f64;
    let mut shape = Vec::with_capacity(bands.len());
    for band in bands {
        let upper = f64::from(band.cutoff_hz).max(lower * 1.01);
        let ratio = upper / lower;
        // A band `ratio` wide (2^N for N octaves) has Q = sqrt(2^N) / (2^N - 1).
        shape.push((
            (lower * upper).sqrt(),
            ratio.sqrt() / (ratio - 1.0),
            f64::from(band.gain_db - mean),
        ));
        lower = upper;
    }
    let build = |gains: &[f64]| -> Vec<Coeffs> {
        shape
            .iter()
            .zip(gains)
            .map(|((centre, q, _), g)| Coeffs::rbj(FilterKind::Peak, *centre, *g, *q, rate))
            .collect()
    };
    let mut gains: Vec<f64> = shape.iter().map(|s| s.2).collect();
    for _ in 0..FIT_ROUNDS {
        let filters = build(&gains);
        for (gain, (centre, _, target)) in gains.iter_mut().zip(&shape) {
            let got: f64 = filters.iter().map(|f| f.response_db(*centre, rate)).sum();
            *gain = (*gain + FIT_STEP * (target - got)).clamp(-30.0, 30.0);
        }
    }
    let out: Vec<Coeffs> = shape
        .iter()
        .zip(&gains)
        .filter_map(|((centre, q, _), g)| Coeffs::design(FilterKind::Peak, *centre, *g, *q, rate))
        .collect();
    (out, mean)
}

/// The whole cascade for `cfg` at `rate`: the equaliser's bands, then AutoEq's filters (its
/// parametric EQ when there is one, its graphic bands when not), and the sum of their pre-amps.
pub fn eq_filters(cfg: &EffectsConfig, rate: u32) -> (Vec<Coeffs>, f32) {
    let rate = f64::from(rate);
    let mut coeffs = Vec::new();
    let mut preamp = 0.0f32;
    if cfg.eq.enabled {
        preamp += cfg.eq.preamp_db;
        coeffs.extend(cfg.eq.bands.iter().filter_map(|b| {
            Coeffs::design(
                b.kind,
                f64::from(b.freq_hz),
                f64::from(b.gain_db),
                f64::from(b.q),
                rate,
            )
        }));
    }
    if cfg.auto_eq.enabled {
        match autoeq::parse(&cfg.auto_eq.peq) {
            Ok(peq) => {
                preamp += peq.preamp_db as f32;
                coeffs.extend(
                    peq.filters
                        .iter()
                        .filter_map(|f| Coeffs::design(f.kind.into(), f.fc, f.gain_db, f.q, rate)),
                );
            }
            // No profile text (or not one AutoEq wrote): the bands, when there are any.
            Err(_) => {
                let (filters, mean) = graphic_filters(&cfg.auto_eq.bands, rate);
                preamp += mean;
                coeffs.extend(filters);
            }
        }
    }
    // Its own profile already leaves AutoEq the room it needs.
    if cfg.eq.enabled {
        preamp -= (preamp + highest_db(&coeffs, rate)).max(0.0);
    }
    (coeffs, preamp)
}

/// The most the whole cascade raises anything, in dB, and never under 0. Neighbouring bands add up, so
/// it is more than the highest of them; what goes past full scale is cut, and heard as distortion.
pub fn highest_db(coeffs: &[Coeffs], rate: f64) -> f32 {
    const STEPS: i32 = 160;
    let top = 20_000f64.min(rate * 0.49);
    let highest = (0..=STEPS)
        .map(|i| 10.0 * (top / 10.0).powf(f64::from(i) / f64::from(STEPS)))
        .map(|hz| coeffs.iter().map(|c| c.response_db(hz, rate)).sum::<f64>())
        .fold(0.0, f64::max);
    highest as f32
}
