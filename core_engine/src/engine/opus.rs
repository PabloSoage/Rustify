// core_engine/src/engine/opus.rs
//
//! Opus for Symphonia, which reads its containers (Ogg, WebM) and does not decode it. The decoder is `opuscule`,
//! libopus's in safe Rust: measured against libopus 1.6 over songs and speech it differs by rounding (80 dB down),
//! at some 700 times the speed of the music.

use opuscule::{Decoder as Stream, MsDecoder, SampleRate};
use symphonia::core::audio::{AsAudioBufferRef, AudioBuffer, AudioBufferRef, Channels, Signal, SignalSpec};
use symphonia::core::codecs::{CodecDescriptor, CodecParameters, Decoder, DecoderOptions, FinalizeResult, CODEC_TYPE_OPUS};
use symphonia::core::errors::{decode_error, unsupported_error, Result};
use symphonia::core::formats::Packet;
use symphonia::core::support_codec;

pub const RATE: u32 = 48_000;
/// The longest packet: 120 ms.
const LONGEST: usize = 5_760;
/// The shortest: 2.5 ms, of which all the others are multiples.
pub const SHORTEST: u64 = 120;
/// What a decoder hears before a place for that place to sound as it should: twice the 80 ms RFC 7845 §4.6 asks for,
/// which left a pure tone 0.07 off after a seek; so it is 0.005.
pub const SETTLES_MS: u64 = 160;

/// `OpusHead` (RFC 7845 §5.1), which WebM carries as the codec's private data.
struct Head {
    channels: usize,
    skip: u16,
    gain: f32,
    streams: usize,
    coupled: usize,
    mapping: Vec<u8>,
}

impl Head {
    fn read(bytes: &[u8]) -> Option<Head> {
        if bytes.len() < 19 || !bytes.starts_with(b"OpusHead") {
            return None;
        }
        let channels = usize::from(bytes[9]);
        let (streams, coupled, mapping) = match bytes[18] {
            0 if (1..=2).contains(&channels) => (1, channels - 1, vec![0, 1][..channels].to_vec()),
            1 if (1..=8).contains(&channels) => (usize::from(*bytes.get(19)?), usize::from(*bytes.get(20)?), bytes.get(21..21 + channels)?.to_vec()),
            _ => return None,
        };
        let gain = f32::from(i16::from_le_bytes([bytes[16], bytes[17]])) / 256.0;
        Some(Head { channels, skip: u16::from_le_bytes([bytes[10], bytes[11]]), gain: 10f32.powf(gain / 20.0), streams, coupled, mapping })
    }
}

/// How many frames come out before the song begins, which nobody is to hear.
pub fn lead(params: &CodecParameters) -> u64 {
    if params.codec != CODEC_TYPE_OPUS {
        return 0;
    }
    params.extra_data.as_deref().and_then(Head::read).map_or(0, |h| h.skip.into())
}

pub struct Opus {
    params: CodecParameters,
    layout: MsDecoder,
    streams: Vec<Stream>,
    gain: f32,
    channels: usize,
    interleaved: Vec<f32>,
    out: AudioBuffer<f32>,
}

impl Opus {
    fn fresh(layout: &MsDecoder) -> Vec<Stream> {
        (0..layout.nb_streams()).map(|s| Stream::new(SampleRate::Hz48000, layout.stream_channels(s))).collect()
    }
}

impl Decoder for Opus {
    fn try_new(params: &CodecParameters, _: &DecoderOptions) -> Result<Self> {
        let count = params.channels.map_or(2, |c| c.count());
        let head = match params.extra_data.as_deref() {
            Some(bytes) => Head::read(bytes),
            None => Some(Head { channels: count, skip: 0, gain: 1.0, streams: 1, coupled: count.saturating_sub(1), mapping: vec![0, 1] }),
        };
        let Some(head) = head else { return unsupported_error("opus: this kind of header") };
        let Ok(layout) = MsDecoder::new(head.channels, head.streams, head.coupled, &head.mapping) else { return unsupported_error("opus: its channels") };
        // Which speaker each is matters to nobody after this; how many there are does.
        let channels = params.channels.filter(|c| c.count() == head.channels).or_else(|| Channels::from_bits((1 << head.channels) - 1));
        let Some(speakers) = channels else { return unsupported_error("opus: its channels") };
        let mut params = params.clone();
        params.with_sample_rate(RATE).with_channels(speakers);
        Ok(Opus {
            streams: Self::fresh(&layout),
            layout,
            gain: head.gain,
            channels: head.channels,
            interleaved: vec![0.0; LONGEST * head.channels],
            out: AudioBuffer::new(LONGEST as u64, SignalSpec::new(RATE, speakers)),
            params,
        })
    }

    fn supported_codecs() -> &'static [CodecDescriptor] {
        &[support_codec!(CODEC_TYPE_OPUS, "opus", "Opus")]
    }

    fn reset(&mut self) {
        self.streams = Self::fresh(&self.layout);
    }

    fn codec_params(&self) -> &CodecParameters {
        &self.params
    }

    fn decode(&mut self, packet: &Packet) -> Result<AudioBufferRef<'_>> {
        self.out.clear();
        // An empty one would be taken for a lost one, and made up.
        if packet.buf().is_empty() {
            return decode_error("opus: an empty packet");
        }
        let Ok(frames) = self.layout.decode(&mut self.streams, Some(packet.buf()), &mut self.interleaved, false) else {
            return decode_error("opus: a broken packet");
        };
        self.out.render_reserved(Some(frames));
        for channel in 0..self.channels {
            for (to, from) in self.out.chan_mut(channel).iter_mut().zip(self.interleaved[channel..].iter().step_by(self.channels)) {
                *to = from * self.gain;
            }
        }
        self.out.trim(packet.trim_start() as usize, packet.trim_end() as usize);
        Ok(self.out.as_audio_buffer_ref())
    }

    fn finalize(&mut self) -> FinalizeResult {
        FinalizeResult::default()
    }

    fn last_decoded(&self) -> AudioBufferRef<'_> {
        self.out.as_audio_buffer_ref()
    }
}
