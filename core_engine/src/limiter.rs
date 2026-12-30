//! Limiter — what would go past full scale, turned down instead of cut

/// How fast it lets go again: the time to come most of the way back.
const RELEASE_MS: f64 = 120.0;
/// How long a full turn down takes; what is needed is less, and takes its share of it.
const ATTACK_MS: f64 = 5.0;

/// The last step before what plays, which cuts at full scale: a room, a sound effect or two songs at once can add up
/// to more than that. Android has it too, through the JNI; the web has the browser's own compressor.
///
/// It looks ahead only inside each block, so it holds nothing back and no position moves. Where a peak
/// opens a block there is nothing before it to come down over, and it comes down at once. While nothing
/// goes past, the samples are left exactly as they are.
pub struct Limiter {
    channels: usize,
    release: f32,
    attack: f32,
    gain: f32,
    gains: Vec<f32>,
}

impl Limiter {
    pub fn new(channels: usize, rate: u32) -> Self {
        let frames = |ms: f64| (f64::from(rate) * ms / 1000.0).max(1.0);
        Limiter {
            channels: channels.max(1),
            release: (1.0 - (-3.0 / frames(RELEASE_MS)).exp()) as f32,
            attack: (1.0 / frames(ATTACK_MS)) as f32,
            gain: 1.0,
            gains: Vec::new(),
        }
    }

    /// `buf`, interleaved, in place.
    pub fn process(&mut self, buf: &mut [f32]) {
        if self.gain == 1.0 && buf.iter().all(|x| x.abs() <= 1.0) {
            return;
        }
        self.gains.clear();
        for frame in buf.chunks_exact(self.channels) {
            let peak = frame.iter().fold(1f32, |m, x| m.max(x.abs()));
            let back = self.gain + (1.0 - self.gain) * self.release;
            self.gain = if back > 0.9999 { 1.0 } else { back }.min(1.0 / peak);
            self.gains.push(self.gain);
        }
        let mut next = 1f32;
        for gain in self.gains.iter_mut().rev() {
            *gain = gain.min(next + self.attack);
            next = *gain;
        }
        for (frame, gain) in buf.chunks_exact_mut(self.channels).zip(&self.gains) {
            for x in frame {
                *x *= gain;
            }
        }
    }

    pub fn reset(&mut self) {
        self.gain = 1.0;
    }
}
