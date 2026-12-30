//! Biquads — the equaliser and AutoEq

use super::*;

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

