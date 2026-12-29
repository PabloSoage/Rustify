// core_engine/src/engine/decode.rs
//
// From bytes to interleaved `f32` PCM, through Symphonia.
//
// What Symphonia reads here: FLAC, MP3, AAC and ALAC in MP4/M4A, Vorbis in Ogg, WAV/PCM, and the
// Matroska/WebM container, whose Opus (YouTube's best audio, itag 251) is decoded by [`super::opus`].

use std::io::ErrorKind as IoErrorKind;
use std::sync::OnceLock;

use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{CodecRegistry, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use symphonia::core::units::{Time, TimeBase};

use super::{opus, EngineError};

fn codecs() -> &'static CodecRegistry {
    static ALL: OnceLock<CodecRegistry> = OnceLock::new();
    ALL.get_or_init(|| {
        let mut all = CodecRegistry::new();
        symphonia::default::register_enabled_codecs(&mut all);
        all.register_all::<opus::Opus>();
        all
    })
}

/// What `read` answers, or an error where it panics: Symphonia's WebM reader does, given a broken file.
fn careful<T>(read: impl FnOnce() -> Result<T, EngineError>) -> Result<T, EngineError> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(read)).unwrap_or_else(|_| Err(EngineError::Decode("a broken file".into())))
}

/// A block of decoded audio at the track's own rate and channel count.
#[derive(Debug, Clone, PartialEq)]
pub struct Block {
    pub samples: Vec<f32>,
    pub sample_rate: u32,
    pub channels: usize,
}

pub struct Decoder {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn symphonia::core::codecs::Decoder>,
    track_id: u32,
    sample_rate: u32,
    channels: usize,
    /// What the container counts time in, when it is not frames (WebM's milliseconds).
    time_base: Option<TimeBase>,
    /// In what the container counts, when it says.
    length: Option<u64>,
    /// Frames before the first of the song, that only the decoder needs.
    lead: u64,
    /// Frames before this one, counted from the song's first, are decoded but not returned.
    skip_until: Option<i64>,
    /// Reused between packets so a track does not allocate per block.
    scratch: Option<SampleBuffer<f32>>,
}

impl Decoder {
    /// Opens `source`. `hint` is a file extension or MIME type when one is known; probing works
    /// without it, it is just faster and less ambiguous with it.
    pub fn open(source: Box<dyn MediaSource>, hint: Option<&str>) -> Result<Self, EngineError> {
        careful(|| Self::read_header(source, hint))
    }

    fn read_header(source: Box<dyn MediaSource>, hint: Option<&str>) -> Result<Self, EngineError> {
        let stream = MediaSourceStream::new(source, Default::default());
        let mut probe_hint = Hint::new();
        if let Some(h) = hint {
            if h.contains('/') {
                probe_hint.mime_type(h);
            } else {
                probe_hint.with_extension(h);
            }
        }
        let format_options = FormatOptions {
            // Encoder delay and padding trimmed, so an album plays without a gap between tracks.
            enable_gapless: true,
            ..Default::default()
        };
        let probed = symphonia::default::get_probe()
            .format(&probe_hint, stream, &format_options, &MetadataOptions::default())
            .map_err(|e| EngineError::Unsupported(format!("unrecognised stream: {e}")))?;
        let format = probed.format;

        let track = format
            .tracks()
            .iter()
            .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or_else(|| EngineError::Unsupported("no audio track".into()))?;
        let params = track.codec_params.clone();
        let track_id = track.id;
        let decoder = codecs()
            .make(&params, &DecoderOptions::default())
            .map_err(|e| EngineError::Unsupported(format!("codec not supported: {e}")))?;
        let sample_rate = params
            .sample_rate
            .ok_or_else(|| EngineError::Unsupported("no sample rate".into()))?;
        let channels = params.channels.map(|c| c.count()).unwrap_or(2).max(1);

        let lead = opus::lead(&params);

        Ok(Decoder {
            format,
            decoder,
            track_id,
            sample_rate,
            channels,
            time_base: params.time_base,
            length: params.n_frames,
            lead,
            skip_until: (lead > 0).then_some(0),
            scratch: None,
        })
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    /// As the container's header has it. A mono AAC in an MP4 says two: what counts is each [`Block`]'s.
    pub fn channels(&self) -> usize {
        self.channels
    }

    /// The length, when the container states it.
    pub fn duration_ms(&self) -> Option<u64> {
        self.length
            .map(|length| self.frames_of(length).saturating_sub(self.lead) * 1000 / self.sample_rate.max(1) as u64)
    }

    /// A time of the container's, in frames.
    fn frames_of(&self, ts: u64) -> u64 {
        match self.time_base {
            Some(base) if u64::from(base.denom) != u64::from(base.numer) * u64::from(self.sample_rate) && base.denom > 0 => {
                let frames = (u128::from(ts) * u128::from(base.numer) * u128::from(self.sample_rate) / u128::from(base.denom)) as u64;
                // WebM rounds to the millisecond, and Opus is cut every two and a half.
                if self.lead > 0 { (frames + opus::SHORTEST / 2) / opus::SHORTEST * opus::SHORTEST } else { frames }
            }
            _ => ts,
        }
    }

    /// The next block, `Ok(None)` at the end.
    ///
    /// A packet that fails to decode is skipped rather than ending the track: one corrupt frame in
    /// an MP3 is a click, not a reason to stop.
    pub fn next_block(&mut self) -> Result<Option<Block>, EngineError> {
        careful(|| self.read_block())
    }

    fn read_block(&mut self) -> Result<Option<Block>, EngineError> {
        loop {
            let packet = match self.format.next_packet() {
                Ok(packet) => packet,
                Err(SymphoniaError::IoError(e)) if e.kind() == IoErrorKind::UnexpectedEof => {
                    return Ok(None)
                }
                Err(SymphoniaError::ResetRequired) => {
                    // A chained stream changed its parameters. Rare for music; treat as the end
                    // rather than guess at a new decoder.
                    return Ok(None);
                }
                Err(e) => return Err(EngineError::Decode(e.to_string())),
            };
            if packet.track_id() != self.track_id {
                continue;
            }
            let starts = self.frames_of(packet.ts()) as i64 - self.lead as i64;
            let lasts = self.frames_of(packet.dur()) as i64;
            let decoded = match self.decoder.decode(&packet) {
                Ok(decoded) => decoded,
                Err(SymphoniaError::DecodeError(_)) => continue,
                Err(SymphoniaError::IoError(e)) if e.kind() == IoErrorKind::UnexpectedEof => {
                    return Ok(None)
                }
                Err(e) => return Err(EngineError::Decode(e.to_string())),
            };
            let spec = *decoded.spec();
            let frames = decoded.frames();
            if frames == 0 {
                continue;
            }
            let needs_new = self
                .scratch
                .as_ref()
                .is_none_or(|b| b.capacity() < decoded.capacity());
            if needs_new {
                self.scratch = Some(SampleBuffer::<f32>::new(decoded.capacity() as u64, spec));
            }
            let Some(scratch) = self.scratch.as_mut() else {
                continue;
            };
            scratch.copy_interleaved_ref(decoded);
            let channels = spec.channels.count().max(1);
            let mut samples = scratch.samples().to_vec();

            // Trim what precedes an accurate seek's target inside this packet.
            if let Some(target) = self.skip_until {
                // A WebM says when each packet is, and seldom how long.
                if starts + if lasts > 0 { lasts } else { frames as i64 } <= target {
                    continue;
                }
                if starts < target {
                    let drop_frames = ((target - starts) as usize).min(frames);
                    samples.drain(..drop_frames * channels);
                }
                self.skip_until = None;
            }
            if samples.is_empty() {
                continue;
            }
            return Ok(Some(Block {
                samples,
                sample_rate: spec.rate,
                channels,
            }));
        }
    }

    /// Seeks to `position_ms`. Answers where it actually landed, in milliseconds.
    pub fn seek(&mut self, position_ms: u64) -> Result<u64, EngineError> {
        careful(|| self.seek_to(position_ms))
    }

    fn seek_to(&mut self, position_ms: u64) -> Result<u64, EngineError> {
        // Opus is heard from a little before.
        let from = if self.lead > 0 { position_ms.saturating_sub(opus::SETTLES_MS) } else { position_ms };
        let time = Time::new(from / 1000, (from % 1000) as f64 / 1000.0);
        let seeked = self
            .format
            .seek(
                SeekMode::Accurate,
                SeekTo::Time {
                    time,
                    track_id: Some(self.track_id),
                },
            )
            .map_err(|e| EngineError::Decode(format!("seek failed: {e}")))?;
        self.decoder.reset();
        let rate = u64::from(self.sample_rate.max(1));
        let lands = if self.lead > 0 { position_ms * rate / 1000 } else { self.frames_of(seeked.required_ts) };
        self.skip_until = Some(lands as i64);
        Ok(lands * 1000 / rate)
    }
}

/// Decodes an audio file into a standard 16-bit PCM WAV file.
pub fn decode_to_wav<E: crate::env::Env + 'static>(src_path: &str, dst_path: &str) -> Result<(), EngineError> {
    let (source, hint) = super::source::open::<E>(src_path)?;
    let mut decoder = Decoder::open(source, hint.as_deref())?;
    let mut sample_rate = decoder.sample_rate();
    let mut channels = decoder.channels() as u16;

    let mut all_samples: Vec<i16> = Vec::new();
    while let Ok(Some(block)) = decoder.next_block() {
        // What the header says is not always so: see [`Decoder::channels`].
        (sample_rate, channels) = (block.sample_rate, block.channels as u16);
        for s in block.samples {
            let clamped = s.clamp(-1.0, 1.0);
            all_samples.push((clamped * 32_767.0) as i16);
        }
    }

    if all_samples.is_empty() {
        return Err(EngineError::Unsupported("empty audio".into()));
    }

    let data_len = (all_samples.len() * 2) as u32;
    let mut out = Vec::with_capacity(44 + data_len as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data_len).to_le_bytes());
    out.extend_from_slice(b"WAVEfmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes()); // PCM format
    out.extend_from_slice(&channels.to_le_bytes());
    out.extend_from_slice(&sample_rate.to_le_bytes());
    let byte_rate = sample_rate * channels as u32 * 2;
    out.extend_from_slice(&byte_rate.to_le_bytes());
    let block_align = channels * 2;
    out.extend_from_slice(&block_align.to_le_bytes());
    out.extend_from_slice(&16u16.to_le_bytes()); // bits per sample
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_len.to_le_bytes());
    for s in all_samples {
        out.extend_from_slice(&s.to_le_bytes());
    }

    std::fs::write(dst_path, out).map_err(|e| EngineError::Open(e.to_string()))?;
    Ok(())
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::io::Cursor;

    /// A 16-bit PCM WAV in memory: `seconds` of a sine on every channel.
    pub(crate) fn wav(rate: u32, channels: u16, seconds: f64, hz: f64) -> Vec<u8> {
        let frames = (rate as f64 * seconds) as u32;
        let data_len = frames * channels as u32 * 2;
        let mut out = Vec::with_capacity(44 + data_len as usize);
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&(36 + data_len).to_le_bytes());
        out.extend_from_slice(b"WAVEfmt ");
        out.extend_from_slice(&16u32.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes()); // PCM
        out.extend_from_slice(&channels.to_le_bytes());
        out.extend_from_slice(&rate.to_le_bytes());
        out.extend_from_slice(&(rate * channels as u32 * 2).to_le_bytes());
        out.extend_from_slice(&(channels * 2).to_le_bytes());
        out.extend_from_slice(&16u16.to_le_bytes());
        out.extend_from_slice(b"data");
        out.extend_from_slice(&data_len.to_le_bytes());
        for i in 0..frames {
            let x = (2.0 * std::f64::consts::PI * hz * i as f64 / rate as f64).sin() * 0.5;
            let s = (x * i16::MAX as f64) as i16;
            for _ in 0..channels {
                out.extend_from_slice(&s.to_le_bytes());
            }
        }
        out
    }

    fn open(bytes: Vec<u8>) -> Decoder {
        Decoder::open(Box::new(Cursor::new(bytes)), Some("wav")).expect("a valid WAV opens")
    }

    fn drain(d: &mut Decoder) -> Vec<f32> {
        let mut all = Vec::new();
        while let Some(block) = d.next_block().expect("decodes") {
            all.extend(block.samples);
        }
        all
    }

    #[test]
    fn a_wav_decodes_to_every_frame_it_holds() {
        let mut d = open(wav(44_100, 2, 1.0, 440.0));
        assert_eq!(d.sample_rate(), 44_100);
        assert_eq!(d.channels(), 2);
        assert_eq!(d.duration_ms(), Some(1000));
        let samples = drain(&mut d);
        assert_eq!(samples.len(), 44_100 * 2);
        let peak = samples.iter().fold(0f32, |m, x| m.max(x.abs()));
        assert!((peak - 0.5).abs() < 0.01, "peak {peak}");
    }

    #[test]
    fn seeking_lands_where_asked_and_returns_only_what_follows() {
        let mut d = open(wav(48_000, 1, 2.0, 440.0));
        let landed = d.seek(1500).expect("seeks");
        assert_eq!(landed, 1500);
        let rest = drain(&mut d);
        assert_eq!(rest.len(), 24_000, "exactly the last half second");
    }

    #[test]
    fn garbage_is_unsupported_not_a_panic() {
        let err = Decoder::open(Box::new(Cursor::new(vec![7u8; 4096])), None)
            .err()
            .expect("refused");
        assert!(matches!(err, EngineError::Unsupported(_)), "{err:?}");
    }

    /// The same second and a half of two tones, as YouTube wraps it and as a file of one's own is.
    #[test]
    fn opus_is_heard_whole_in_both_its_containers() {
        for (bytes, kind) in [(&include_bytes!("../../tests/fixtures/tones.webm")[..], "webm"), (&include_bytes!("../../tests/fixtures/tones.opus")[..], "opus")] {
            let open = || Decoder::open(Box::new(Cursor::new(bytes)), Some(kind)).unwrap();
            let mut d = open();
            assert_eq!((d.sample_rate(), d.channels()), (48_000, 2), "{kind}");
            assert!(d.duration_ms().unwrap().abs_diff(1_500) <= 21, "{kind} {:?}", d.duration_ms());
            let all = drain(&mut d);
            assert!((all.len() / 2).abs_diff(72_000) < 1_000, "{kind}: {}", all.len() / 2);
            // 440 Hz to the left and 660 to the right, at the same half of the scale as they went in, from the first moment.
            for (channel, hz) in [(0, 440.0f64), (1, 660.0)] {
                let off = (4_800..60_000).map(|i| (f64::from(all[i * 2 + channel]) - (std::f64::consts::TAU * hz * i as f64 / 48_000.0).sin() * 0.5).abs()).fold(0.0, f64::max);
                assert!(off < 0.05, "{kind} {hz}: {off}");
            }
            let mut d = open();
            assert_eq!(d.seek(1_000).unwrap(), 1_000);
            let rest = drain(&mut d);
            assert_eq!(rest.len(), all.len() - 96_000, "{kind}");
            let off = rest.iter().zip(&all[96_000..]).map(|(a, b)| (a - b).abs()).fold(0.0, f32::max);
            assert!(off < 0.02, "{kind}: {off} after a seek");
        }
    }

    /// Whatever comes from the network, a song that is not one ends and does not bring the app down.
    #[test]
    fn a_broken_opus_is_skipped() {
        let whole = include_bytes!("../../tests/fixtures/tones.webm");
        let mut seed = 11u32;
        for _ in 0..150 {
            let mut bytes = whole.to_vec();
            for _ in 0..40 {
                seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
                let at = 600 + (seed >> 8) as usize % (bytes.len() - 600);
                bytes[at] = (seed >> 3) as u8;
            }
            if let Ok(mut d) = Decoder::open(Box::new(Cursor::new(bytes)), Some("webm")) {
                while let Ok(Some(block)) = d.next_block() {
                    assert!(block.samples.iter().all(|x| x.is_finite()));
                }
            }
        }
    }

    /// A second of mono AAC whose MP4 says two channels, as nearly every encoder writes it.
    #[test]
    fn a_mono_song_in_an_mp4_lasts_what_it_lasts() {
        let mut d = open(include_bytes!("../../tests/fixtures/mono.m4a").to_vec());
        assert_eq!(d.channels(), 2, "the header");
        let (mut frames, mut channels) = (0, 0);
        while let Some(block) = d.next_block().unwrap() {
            channels = block.channels;
            frames += block.samples.len() / block.channels;
        }
        assert_eq!(channels, 1);
        assert!((44_100..47_000).contains(&frames), "{frames}");
        let dst = std::env::temp_dir().join(format!("mono_{}.wav", std::process::id()));
        let src = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures/mono.m4a");
        decode_to_wav::<crate::env::mock::MockEnv>(src, dst.to_str().unwrap()).unwrap();
        assert_eq!(open(std::fs::read(&dst).unwrap()).channels(), 1);
        let _ = std::fs::remove_file(dst);
    }

    #[test]
    fn decode_to_wav_writes_playable_pcm_wav() {
        let tmp = std::env::temp_dir();
        let id = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos();
        let src = tmp.join(format!("input_{id}.wav"));
        let dst = tmp.join(format!("output_{id}.wav"));
        std::fs::write(&src, wav(44_100, 2, 0.5, 440.0)).unwrap();
        decode_to_wav::<crate::env::mock::MockEnv>(src.to_str().unwrap(), dst.to_str().unwrap()).unwrap();
        assert!(dst.is_file());
        let mut d = open(std::fs::read(&dst).unwrap());
        assert_eq!(d.sample_rate(), 44_100);
        assert_eq!(d.channels(), 2);
        assert!(!drain(&mut d).is_empty());
        let _ = std::fs::remove_file(src);
        let _ = std::fs::remove_file(dst);
    }
}
