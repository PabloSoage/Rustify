//! Configuration — what crosses the bridge, `{"type":"setEffects","effects":{…}}`

use super::*;

/// Every effect, as one document. The caller sends all of it on any change; the engine works out
/// what actually changed and leaves the rest alone.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct EffectsConfig {
    pub eq: EqConfig,
    pub auto_eq: AutoEqConfig,
    pub level: LevelConfig,
    pub stereo: StereoConfig,
    /// The impulse response everything goes through ([`crate::convolve`]), by its path; none is empty.
    pub impulse: String,
    pub fades: FadeConfig,
    /// Playback rate without a change of pitch. Android's slider goes 0.5 to 2; the engine takes
    /// 0.25 to 4.
    pub speed: f32,
    /// Pitch in semitones, independent of the speed. Android's goes -6 to 6; the engine takes ±12.
    pub pitch_semitones: f32,
    /// Android's "skip silence": long silent stretches are cut short (see [`SilenceSkipper`]).
    pub skip_silence: bool,
    /// How much of the voice is heard in a song whose voice was taken out ([`crate::voice`]), 0 to 1.
    pub voice: f32,
    /// And of its drums, its bass and the rest, in one with every part on its own.
    pub drums: f32,
    pub bass: f32,
    pub others: f32,
}

impl Default for EffectsConfig {
    fn default() -> Self {
        EffectsConfig {
            eq: EqConfig::default(),
            auto_eq: AutoEqConfig::default(),
            level: LevelConfig::default(),
            stereo: StereoConfig::default(),
            impulse: String::new(),
            fades: FadeConfig::default(),
            speed: 1.0,
            pitch_semitones: 0.0,
            skip_silence: false,
            voice: 0.0,
            drums: 1.0,
            bass: 1.0,
            others: 1.0,
        }
    }
}

impl EffectsConfig {
    /// How much of each part of a separated song is heard.
    pub fn mix(&self) -> crate::voice::Mix {
        [self.drums, self.bass, self.others, self.voice]
    }

    /// The same settings with every number inside what the engine can do: a NaN from a slider or a
    /// band far past Nyquist must not reach a filter.
    pub fn sanitized(mut self) -> Self {
        self.speed = finite_or(self.speed, 1.0).clamp(0.25, 4.0);
        self.voice = finite_or(self.voice, 0.0).clamp(0.0, 1.0);
        for part in [&mut self.drums, &mut self.bass, &mut self.others] {
            *part = finite_or(*part, 1.0).clamp(0.0, 1.0);
        }
        self.pitch_semitones = finite_or(self.pitch_semitones, 0.0).clamp(-12.0, 12.0);
        self.eq.preamp_db = finite_or(self.eq.preamp_db, 0.0).clamp(-24.0, 24.0);
        for band in &mut self.eq.bands {
            band.freq_hz = finite_or(band.freq_hz, 1000.0).clamp(10.0, 40_000.0);
            band.gain_db = finite_or(band.gain_db, 0.0).clamp(-24.0, 24.0);
            band.q = finite_or(band.q, DEFAULT_Q).clamp(0.05, 50.0);
        }
        for band in &mut self.auto_eq.bands {
            band.cutoff_hz = finite_or(band.cutoff_hz, 1000.0).clamp(10.0, 40_000.0);
            band.gain_db = finite_or(band.gain_db, 0.0).clamp(-24.0, 24.0);
        }
        self.level.preamp_db = finite_or(self.level.preamp_db, 4.0).clamp(-24.0, 24.0);
        self.stereo.balance = self.stereo.balance.clamp(-100, 100);
        self.stereo.width = finite_or(self.stereo.width, 1.0).clamp(0.0, 2.0);
        self.stereo.reverb = finite_or(self.stereo.reverb, 0.0).clamp(0.0, 1.0);
        for gain in self.stereo.ears.as_flattened_mut() {
            *gain = finite_or(*gain, 0.0).clamp(-24.0, 24.0);
        }
        self.fades.pause_ms = self.fades.pause_ms.min(5_000);
        self.fades.between_songs_ms = self.fades.between_songs_ms.min(12_000);
        self.fades.crossfade_ms = self.fades.crossfade_ms.min(12_000);
        self
    }
}

pub(super) fn finite_or(x: f32, default: f32) -> f32 {
    if x.is_finite() {
        x
    } else {
        default
    }
}

/// The user's equaliser: any number of bands, each a peaking or shelving biquad, and a pre-amp.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct EqConfig {
    pub enabled: bool,
    pub preamp_db: f32,
    pub bands: Vec<EqBand>,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct EqBand {
    pub kind: FilterKind,
    /// The centre of a peak, the corner of a shelf.
    pub freq_hz: f32,
    pub gain_db: f32,
    pub q: f32,
}

impl Default for EqBand {
    fn default() -> Self {
        EqBand {
            kind: FilterKind::Peak,
            freq_hz: 1000.0,
            gain_db: 0.0,
            q: DEFAULT_Q,
        }
    }
}

/// The three RBJ cookbook shapes AutoEq uses too. `lowshelf`/`highshelf` (how `autoeq::Kind`
/// spells them) are read as well.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum FilterKind {
    #[default]
    Peak,
    #[serde(alias = "lowshelf")]
    LowShelf,
    #[serde(alias = "highshelf")]
    HighShelf,
}

impl From<autoeq::Kind> for FilterKind {
    fn from(kind: autoeq::Kind) -> Self {
        match kind {
            autoeq::Kind::Peak => FilterKind::Peak,
            autoeq::Kind::LowShelf => FilterKind::LowShelf,
            autoeq::Kind::HighShelf => FilterKind::HighShelf,
        }
    }
}

/// The headphone correction. `peq` is AutoEq's own `ParametricEQ.txt` (what Android keeps per device
/// in `autoeq_profiles`), applied filter by filter at the device's rate. When it is empty, `bands` is
/// used instead: exactly what the core's `autoEqBands` answers, a gain per band given by its upper
/// edge — the shape Android hands `DynamicsProcessing`.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct AutoEqConfig {
    pub enabled: bool,
    pub peq: String,
    pub bands: Vec<GraphicBand>,
}

/// One band of `autoeq::bands`: `{"cutoffHz":…,"gainDb":…}`.
#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct GraphicBand {
    pub cutoff_hz: f32,
    pub gain_db: f32,
}

/// How loud each track plays: Android's `normalize_volume` and `replaygain_*` settings.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct LevelConfig {
    /// Apply the caller's `gainDb` (YouTube's loudness). Off plays every stream as it comes.
    pub normalize: bool,
    pub replay_gain: ReplayGainMode,
    /// Added to the ReplayGain, as Android's `replaygain_preamp_db` (4 dB by default: ReplayGain aims
    /// at -18 LUFS and YouTube at about -14).
    pub preamp_db: f32,
}

impl Default for LevelConfig {
    fn default() -> Self {
        LevelConfig {
            normalize: true,
            replay_gain: ReplayGainMode::Auto,
            preamp_db: 4.0,
        }
    }
}

/// Android's `LocalReplayGain.Mode`. `auto` is album gain while the queue runs through an album
/// (the caller says so with `albumRun` on the load) and track gain otherwise.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ReplayGainMode {
    Off,
    Track,
    Album,
    #[default]
    Auto,
}

/// Android's stereo tools (`StereoTools`), plus a width it does not have.
#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct StereoConfig {
    /// -100 (left only) … 0 … 100 (right only): the side turned away from goes down.
    pub balance: i32,
    pub mono: bool,
    /// A little of each channel, low-passed, in the other ear (Bauer/bs2b, 700 Hz, -4.5 dB).
    pub crossfeed: bool,
    /// The centre cancelled and the bass kept, for karaoke.
    pub voice_reduction: bool,
    /// Mid/side: 0 is mono, 1 as recorded, 2 twice as wide.
    pub width: f32,
    /// A room around the music: 0 none, 1 a cathedral ([`Reverb`]).
    pub reverb: f32,
    /// The music as heard somewhere else ([`Scenes`]).
    pub scene: SceneKind,
    /// What each ear needs at [`EAR_HZ`], in dB, by the hearing test: left, right.
    pub ears: [[f32; 6]; 2],
}

/// Where the hearing test listens, in Hz.
pub const EAR_HZ: [f64; 6] = [250.0, 500.0, 1_000.0, 2_000.0, 4_000.0, 8_000.0];

impl Default for StereoConfig {
    fn default() -> Self {
        StereoConfig {
            balance: 0,
            mono: false,
            crossfeed: false,
            voice_reduction: false,
            width: 1.0,
            reverb: 0.0,
            scene: SceneKind::None,
            ears: [[0.0; 6]; 2],
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct FadeConfig {
    /// The fade on pause and resume (Android's `PauseFade`, 300 ms when on). The same thing
    /// `setFadeMs` sets; whichever arrives last wins.
    pub pause_ms: u32,
    /// Android's "fade between songs" (`TransitionFade`): each song fades in at its start and out at
    /// its end, each fade at most a third of the song. Not an overlap.
    pub between_songs_ms: u32,
    /// A true crossfade, which Android cannot do with one player: the end of a song is mixed with the
    /// start of the next one already preloaded. 0 keeps the plain gapless hand-over.
    pub crossfade_ms: u32,
}

/// The ReplayGain a file declares (`audio::replaygain`), as the caller or the engine read it.
#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct TrackGains {
    pub track_gain_db: Option<f64>,
    pub album_gain_db: Option<f64>,
    pub track_peak: Option<f64>,
    pub album_peak: Option<f64>,
}

impl From<crate::audio::replaygain::ReplayGain> for TrackGains {
    fn from(rg: crate::audio::replaygain::ReplayGain) -> Self {
        TrackGains {
            track_gain_db: rg.track_gain_db,
            album_gain_db: rg.album_gain_db,
            track_peak: rg.track_peak,
            album_peak: rg.album_peak,
        }
    }
}

impl From<crate::audio::loudness::Measured> for TrackGains {
    fn from(m: crate::audio::loudness::Measured) -> Self {
        TrackGains { track_gain_db: Some(m.track_gain_db), track_peak: Some(m.track_peak), ..TrackGains::default() }
    }
}
