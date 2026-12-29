// core_engine/src/voice/flac.rs
//
//! A FLAC writer for the songs separated here: 16 bits, any number of channels each on its own, the four
//! fixed predictors and one Rice parameter for every 256 samples. A few per cent larger than what the
//! reference encoder does with its linear prediction, and a hundred lines.

use std::io::{self, Read, Seek, SeekFrom, Write};

const BLOCK: usize = 4096;
/// 2⁴ parts of 256 samples.
const PARTITIONS: u32 = 4;

struct Bits {
    out: Vec<u8>,
    held: u64,
    n: u32,
}

impl Bits {
    fn put(&mut self, value: u64, bits: u32) {
        debug_assert!(bits <= 32);
        self.held = self.held << bits | (value & ((1u64 << bits) - 1));
        self.n += bits;
        while self.n >= 8 {
            self.n -= 8;
            self.out.push((self.held >> self.n) as u8);
        }
    }

    fn unary(&mut self, mut zeros: u32) {
        while zeros >= 32 {
            self.put(0, 32);
            zeros -= 32;
        }
        self.put(1, zeros + 1);
    }

    fn align(&mut self) {
        if self.n > 0 {
            self.put(0, 8 - self.n);
        }
    }
}

fn crc8(bytes: &[u8]) -> u8 {
    bytes.iter().fold(0, |crc, b| (0..8).fold(crc ^ b, |c, _| if c & 0x80 != 0 { c << 1 ^ 0x07 } else { c << 1 }))
}

fn crc16(bytes: &[u8]) -> u16 {
    bytes.iter().fold(0, |crc, b| (0..8).fold(crc ^ u16::from(*b) << 8, |c, _| if c & 0x8000 != 0 { c << 1 ^ 0x8005 } else { c << 1 }))
}

pub struct Writer<W: Write + Seek> {
    out: W,
    rate: u32,
    channels: usize,
    /// One queue per channel, of what does not make a block yet.
    waiting: Vec<Vec<i32>>,
    frames: u64,
    samples: u64,
    /// The smallest frame and the largest, in bytes.
    sizes: (u32, u32),
    tagged: bool,
}

impl<W: Write + Seek> Writer<W> {
    pub fn new(mut out: W, rate: u32, channels: usize) -> io::Result<Self> {
        out.write_all(&header(rate, channels, 0, (0, 0)))?;
        Ok(Writer { out, rate, channels, waiting: vec![Vec::new(); channels], frames: 0, samples: 0, sizes: (u32::MAX, 0), tagged: false })
    }

    /// With what it is written after the first block: `TITLE`, `ARTIST` and so on.
    pub fn with_tags(mut out: W, rate: u32, channels: usize, tags: &[(&str, &str)]) -> io::Result<Self> {
        if tags.is_empty() {
            return Self::new(out, rate, channels);
        }
        let mut said = Vec::new();
        let text = |said: &mut Vec<u8>, s: &str| {
            said.extend((s.len() as u32).to_le_bytes());
            said.extend(s.as_bytes());
        };
        text(&mut said, "Rustify");
        said.extend((tags.len() as u32).to_le_bytes());
        tags.iter().for_each(|(k, v)| text(&mut said, &format!("{k}={v}")));
        let mut start = header(rate, channels, 0, (0, 0));
        start[4] = 0;
        out.write_all(&start)?;
        // The last block of metadata, and a comment.
        out.write_all(&(0x8400_0000 | said.len() as u32).to_be_bytes())?;
        out.write_all(&said)?;
        Ok(Writer { out, rate, channels, waiting: vec![Vec::new(); channels], frames: 0, samples: 0, sizes: (u32::MAX, 0), tagged: true })
    }

    /// Interleaved samples, -1..1; what is louder is clipped.
    pub fn write(&mut self, interleaved: &[f32]) -> io::Result<()> {
        for frame in interleaved.chunks_exact(self.channels) {
            for (queue, x) in self.waiting.iter_mut().zip(frame) {
                queue.push((x * 32_767.0).round().clamp(-32_768.0, 32_767.0) as i32);
            }
        }
        while self.waiting[0].len() >= BLOCK {
            self.block(BLOCK)?;
        }
        Ok(())
    }

    pub fn finish(mut self) -> io::Result<()> {
        let left = self.waiting[0].len();
        if left > 0 {
            self.block(left)?;
        }
        // How long it is, now that it is known: without it nobody can seek in it.
        self.out.seek(SeekFrom::Start(0))?;
        // And how large its frames get: Android's player gives its decoder 32 KiB for each when it is not said, and those
        // of eight channels are larger.
        let sizes = if self.frames > 0 { self.sizes } else { (0, 0) };
        let mut start = header(self.rate, self.channels, self.samples, sizes);
        if self.tagged {
            start[4] = 0;
        }
        self.out.write_all(&start)?;
        self.out.flush()
    }

    fn block(&mut self, n: usize) -> io::Result<()> {
        let mut bits = Bits { out: Vec::with_capacity(n * self.channels), held: 0, n: 0 };
        // Sync code, blocks of one size; the size in 16 bits; the rate; independent channels. The rate could be left to
        // the header, but Android's decoder forgets the header when the player seeks and plays nothing from there on.
        let (rate_code, rate_said, rate_bits) = rate_of(self.rate);
        bits.put(0xFFF8, 16);
        bits.put(0x70 | rate_code, 8);
        bits.put((self.channels as u64 - 1) << 4 | 0b1000, 8);
        utf8(&mut bits.out, self.frames);
        bits.put(n as u64 - 1, 16);
        bits.put(rate_said, rate_bits);
        let crc = crc8(&bits.out);
        bits.put(u64::from(crc), 8);
        for queue in &self.waiting {
            subframe(&mut bits, &queue[..n]);
        }
        bits.align();
        let crc = crc16(&bits.out);
        bits.put(u64::from(crc), 16);
        self.out.write_all(&bits.out)?;
        let size = bits.out.len() as u32;
        self.sizes = (self.sizes.0.min(size), self.sizes.1.max(size));
        self.waiting.iter_mut().for_each(|q| drop(q.drain(..n)));
        self.frames += 1;
        self.samples += n as u64;
        Ok(())
    }
}

/// `fLaC` and the one block of metadata that has to be there.
fn header(rate: u32, channels: usize, samples: u64, sizes: (u32, u32)) -> Vec<u8> {
    let mut bits = Bits { out: b"fLaC".to_vec(), held: 0, n: 0 };
    bits.put(0x80, 8); // the last block of metadata, STREAMINFO
    bits.put(34, 24);
    bits.put(BLOCK as u64, 16);
    bits.put(BLOCK as u64, 16);
    bits.put(sizes.0.into(), 24);
    bits.put(sizes.1.into(), 24);
    bits.put(u64::from(rate), 20);
    bits.put(channels as u64 - 1, 3);
    bits.put(15, 5);
    bits.put(samples >> 32, 4);
    bits.put(samples & 0xFFFF_FFFF, 32);
    bits.out.extend([0; 16]); // no MD5
    bits.out
}

/// A sample rate as a frame says it: its code, and what goes at the end of the frame's header in how many bits.
fn rate_of(rate: u32) -> (u64, u64, u32) {
    const KNOWN: [u32; 11] = [88_200, 176_400, 192_000, 8_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000, 96_000];
    match KNOWN.iter().position(|r| *r == rate) {
        Some(i) => (i as u64 + 1, 0, 0),
        None if rate <= 0xFFFF => (0b1101, rate.into(), 16),
        None if rate.is_multiple_of(10) && rate / 10 <= 0xFFFF => (0b1110, u64::from(rate / 10), 16),
        None => (0, 0, 0),
    }
}

/// The frame's number, in UTF-8 as if it were a character.
fn utf8(out: &mut Vec<u8>, n: u64) {
    if n < 0x80 {
        return out.push(n as u8);
    }
    // As many bytes as leave room: 5 bits in the first of two, one less in the first of each more.
    let more = (1..6).find(|m| n < 1 << (6 * m + 6 - m)).unwrap_or(6) as u32;
    out.push((0xFFu32 << (7 - more)) as u8 | (n >> (6 * more)) as u8);
    for i in (0..more).rev() {
        out.push(0x80 | (n >> (6 * i) & 0x3F) as u8);
    }
}

fn subframe(bits: &mut Bits, x: &[i32]) {
    if x.iter().all(|v| *v == x[0]) {
        bits.put(0, 8);
        return bits.put(x[0] as u64, 16);
    }
    // The differences of each order, and the order whose differences are smallest.
    let mut best = (u64::MAX, 0, Vec::new());
    let mut residual: Vec<i64> = x.iter().map(|v| i64::from(*v)).collect();
    for order in 0..=4.min(x.len() - 1) {
        if order > 0 {
            for i in (order..x.len()).rev() {
                residual[i] -= residual[i - 1];
            }
        }
        let size = residual[order..].iter().map(|r| r.unsigned_abs()).sum();
        if size < best.0 {
            best = (size, order, residual[order..].to_vec());
        }
    }
    let (_, order, residual) = best;
    bits.put(8 + order as u64, 7);
    bits.put(0, 1);
    for v in &x[..order] {
        bits.put(*v as u64, 16);
    }
    // Only a whole block divides into parts.
    let partitions = if x.len() == BLOCK { PARTITIONS } else { 0 };
    bits.put(1, 2); // Rice parameters of five bits
    bits.put(u64::from(partitions), 4);
    let part = x.len() >> partitions;
    let mut from = 0;
    for p in 0..1usize << partitions {
        let n = if p == 0 { part - order } else { part };
        let these = &residual[from..from + n];
        from += n;
        let folded = |r: &i64| (r << 1 ^ r >> 63) as u64;
        let mean = these.iter().map(folded).sum::<u64>() / n.max(1) as u64;
        let k = (64 - mean.leading_zeros()).saturating_sub(1).min(30);
        // The two parameters next to the mean's: which one is best depends on how the values spread.
        let cost = |k: u32| these.iter().map(|r| (folded(r) >> k) + u64::from(k) + 1).sum::<u64>();
        let k = if cost(k + 1) < cost(k) { k + 1 } else { k };
        bits.put(u64::from(k), 5);
        for r in these {
            let v = folded(r);
            bits.unary((v >> k) as u32);
            bits.put(v, k);
        }
    }
}

struct BitsIn<R: Read> {
    from: R,
    held: u64,
    n: u32,
}

impl<R: Read> BitsIn<R> {
    fn get(&mut self, bits: u32) -> io::Result<u64> {
        while self.n < bits {
            let mut byte = [0];
            self.from.read_exact(&mut byte)?;
            self.held = self.held << 8 | u64::from(byte[0]);
            self.n += 8;
        }
        self.n -= bits;
        Ok(self.held >> self.n & ((1u64 << bits) - 1))
    }

    fn signed16(&mut self) -> io::Result<i64> {
        Ok(i64::from(self.get(16)? as u16 as i16))
    }

    fn zeros(&mut self) -> io::Result<u64> {
        let mut zeros = 0;
        while self.get(1)? == 0 {
            zeros += 1;
        }
        Ok(zeros)
    }

    /// Undoes [`subframe`].
    fn subframe(&mut self, n: usize, out: &mut Vec<i64>) -> io::Result<()> {
        out.clear();
        let kind = self.get(8)? >> 1;
        if kind == 0 {
            let v = self.signed16()?;
            out.resize(n, v);
            return Ok(());
        }
        let order = match kind {
            8..=12 => kind as usize - 8,
            _ => return Err(not_ours()),
        };
        for _ in 0..order {
            let v = self.signed16()?;
            out.push(v);
        }
        if self.get(2)? != 1 {
            return Err(not_ours());
        }
        let partitions = self.get(4)? as u32;
        for p in 0..1usize << partitions {
            let k = self.get(5)? as u32;
            for _ in if p == 0 { order } else { 0 }..n >> partitions {
                let v = self.zeros()? << k | self.get(k)?;
                let r = (v >> 1) as i64 ^ -((v & 1) as i64);
                let back = |i: usize| out[out.len() - i];
                let x = match order {
                    0 => r,
                    1 => r + back(1),
                    2 => r + 2 * back(1) - back(2),
                    3 => r + 3 * back(1) - 3 * back(2) + back(3),
                    _ => r + 4 * back(1) - 6 * back(2) + 4 * back(3) - back(4),
                };
                out.push(x);
            }
        }
        Ok(())
    }
}

fn not_ours() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "not a file written here")
}

/// Reads what [`Writer`] writes, and nothing else: the phone's core has no decoder.
pub struct Reader<R: Read> {
    bits: BitsIn<R>,
    channels: usize,
    rate: u32,
    left: u64,
    one: Vec<i64>,
}

impl<R: Read> Reader<R> {
    pub fn new(from: R) -> io::Result<Self> {
        let mut bits = BitsIn { from, held: 0, n: 0 };
        let mut start = [0; 42];
        bits.from.read_exact(&mut start)?;
        // STREAMINFO is all the metadata there is.
        if &start[..5] != b"fLaC\x80" {
            return Err(not_ours());
        }
        Ok(Reader {
            bits,
            channels: usize::from(start[20] >> 1 & 7) + 1,
            rate: u32::from_be_bytes([0, start[18], start[19], start[20]]) >> 4,
            left: u64::from(start[21] & 15) << 32 | u64::from(u32::from_be_bytes([start[22], start[23], start[24], start[25]])),
            one: Vec::with_capacity(BLOCK),
        })
    }

    pub fn channels(&self) -> usize {
        self.channels
    }

    pub fn rate(&self) -> u32 {
        self.rate
    }

    /// The next block, interleaved, in place of what `out` had; false at the end.
    pub fn next(&mut self, out: &mut Vec<f32>) -> io::Result<bool> {
        if self.left == 0 {
            return Ok(false);
        }
        let bits = &mut self.bits;
        if bits.get(16)? != 0xFFF8 {
            return Err(not_ours());
        }
        let rate_code = bits.get(8)? & 15;
        bits.get(8)?;
        let number = bits.get(8)? as u8;
        for _ in 1..number.leading_ones().max(1) {
            bits.get(8)?;
        }
        let n = bits.get(16)? as usize + 1;
        bits.get(if rate_code >= 0b1100 { 24 } else { 8 })?;
        out.clear();
        out.resize(n * self.channels, 0.0);
        for channel in 0..self.channels {
            bits.subframe(n, &mut self.one)?;
            for (frame, x) in out.chunks_exact_mut(self.channels).zip(&self.one) {
                frame[channel] = *x as f32 / 32_767.0;
            }
        }
        // The bits up to a whole byte, and the frame's sum.
        bits.n -= bits.n % 8;
        bits.get(16)?;
        self.left = self.left.saturating_sub(n as u64);
        Ok(true)
    }
}

/// Copies two channels of a file written by [`Writer`], those from `first`, to a file of their own.
pub fn pair_of<W: Write + Seek>(file: impl Read, first: usize, out: W) -> io::Result<()> {
    let mut reader = Reader::new(file)?;
    let channels = reader.channels();
    if first + 2 > channels {
        return Err(not_ours());
    }
    let mut writer = Writer::new(out, reader.rate(), 2)?;
    let (mut block, mut pair) = (Vec::new(), Vec::new());
    while reader.next(&mut block)? {
        pair.clear();
        pair.extend(block.chunks_exact(channels).flat_map(|f| [f[first], f[first + 1]]));
        writer.write(&pair)?;
    }
    writer.finish()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn written(samples: &[f32], rate: u32, channels: usize) -> Vec<u8> {
        let mut out = io::Cursor::new(Vec::new());
        let mut w = Writer::new(&mut out, rate, channels).unwrap();
        samples.chunks(1_001 * channels).for_each(|c| w.write(c).unwrap());
        w.finish().unwrap();
        out.into_inner()
    }

    #[test]
    fn a_frame_number_is_written_as_utf8() {
        for n in [0u32, 0x7F, 0x80, 0x7FF, 0x800, 0xFFFF, 0x1_0000] {
            let mut out = Vec::new();
            utf8(&mut out, u64::from(n));
            assert_eq!(out, char::from_u32(n).unwrap().to_string().into_bytes(), "{n:x}");
        }
    }

    /// Android's decoder plays silence after a seek in a file whose frames leave their rate to the header.
    #[test]
    fn every_frame_says_its_own_rate() {
        for (rate, code, end) in [(44_100, 9, vec![]), (48_000, 10, vec![]), (12_345, 13, vec![0x30, 0x39]), (384_000, 14, vec![0x96, 0])] {
            let bytes = written(&[0.5; 2 * 3 * BLOCK], rate, 2);
            // After `fLaC` and the 38 bytes of STREAMINFO: sync, sizes, channels, number, block size and then the rate.
            assert_eq!(bytes[44] & 0x0F, code, "{rate}");
            assert_eq!(&bytes[49..49 + end.len()], end, "{rate}");
            assert_eq!(crc8(&bytes[42..49 + end.len()]), bytes[49 + end.len()], "{rate}");
        }
    }

    #[test]
    fn the_header_says_how_large_the_frames_are() {
        let mut seed = 7u32;
        let noise: Vec<f32> = (0..BLOCK * 2 * 8)
            .map(|_| {
                seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
                (seed >> 16) as f32 / 32_768.0 - 1.0
            })
            .collect();
        let bytes = written(&noise, 44_100, 8);
        let said = |at: usize| u32::from_be_bytes([0, bytes[at], bytes[at + 1], bytes[at + 2]]) as usize;
        let (least, most) = (said(12), said(15));
        assert_eq!(least + most, bytes.len() - 42);
        assert!(most > 32_768, "{most}");
        assert_eq!(&written(&[], 44_100, 8)[12..18], [0; 6]);
    }

    #[test]
    fn two_channels_come_out_as_they_went_in() {
        // A long one, so that the frames' numbers take two bytes; -32 768 cannot come from a sample of -1.
        let mut seed = 7u32;
        let samples: Vec<f32> = (0..BLOCK * 130 + 77)
            .flat_map(|i| {
                seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
                let noise = ((seed >> 16 & 0x7FFF) as f32 - 16_000.0).round() / 32_767.0;
                let tone = ((i as f32 * 0.03).sin() * 20_000.0).round() / 32_767.0;
                [0.0, 1.0, noise, tone, tone, noise, -1.0, 0.0]
            })
            .collect();
        let whole = written(&samples, 44_100, 8);
        for first in [0, 2, 4, 6] {
            let mut out = io::Cursor::new(Vec::new());
            pair_of(&whole[..], first, &mut out).unwrap();
            let two: Vec<f32> = samples.chunks(8).flat_map(|f| [f[first], f[first + 1]]).collect();
            assert!(out.into_inner() == written(&two, 44_100, 2), "from {first}");
        }
        assert!(pair_of(&whole[..], 7, io::Cursor::new(Vec::new())).is_err());
        assert!(pair_of(&whole[..5_000], 0, io::Cursor::new(Vec::new())).is_err());
    }

    #[cfg(feature = "engine")]
    #[test]
    fn what_it_is_called_is_written_too() {
        let mut out = io::Cursor::new(Vec::new());
        let mut w = Writer::with_tags(&mut out, 44_100, 2, &[("TITLE", "J\u{f3}ga"), ("ARTIST", "Bj\u{f6}rk")]).unwrap();
        w.write(&[0.25; 20_000]).unwrap();
        w.finish().unwrap();
        let bytes = out.into_inner();
        let has = |s: &str| bytes.windows(s.len()).any(|w| w == s.as_bytes());
        assert!(has("TITLE=J\u{f3}ga") && has("ARTIST=Bj\u{f6}rk"));
        let mut decoder = crate::engine::decode::Decoder::open(Box::new(io::Cursor::new(bytes)), Some("flac")).unwrap();
        assert_eq!((decoder.channels(), decoder.duration_ms()), (2, Some(226)));
        assert_eq!(decoder.next_block().unwrap().unwrap().samples[0], 0.25);
    }

    #[cfg(feature = "engine")]
    #[test]
    fn what_is_written_is_read_back_exactly() {
        // Noise, silence, a full-scale square wave and a tone: every kind of subframe.
        let mut seed = 1u32;
        let samples: Vec<f32> = (0..30_000)
            .flat_map(|i| {
                seed = seed.wrapping_mul(1_103_515_245).wrapping_add(12_345);
                let noise = (seed >> 16) as f32 / 32_768.0 - 1.0;
                [noise, 0.0, if i / 50 % 2 == 0 { 1.0 } else { -1.0 }, (i as f32 * 0.05).sin() * 0.7]
            })
            .collect();
        let bytes = written(&samples, 44_100, 4);
        assert!(bytes.len() < samples.len() * 2 * 2 / 3, "{} bytes", bytes.len());
        let mut decoder = crate::engine::decode::Decoder::open(Box::new(io::Cursor::new(bytes)), Some("flac")).unwrap();
        assert_eq!((decoder.channels(), decoder.duration_ms()), (4, Some(680)));
        let mut back = Vec::new();
        while let Some(block) = decoder.next_block().unwrap() {
            back.extend(block.samples);
        }
        assert_eq!(back.len(), samples.len());
        let off = back.iter().zip(&samples).map(|(a, b)| (a - b).abs()).fold(0.0, f32::max);
        assert!(off < 1.0 / 16_000.0, "{off}");
    }
}
