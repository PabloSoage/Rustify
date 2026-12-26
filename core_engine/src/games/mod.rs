// core_engine/src/games/mod.rs
//
// The minigames' rules: the song of the day (`tundle`) and guessing one's own songs (`guess`).

pub mod guess;
pub mod tundle;

/// xorshift64*: only has to look like chance.
struct Dice(u64);

impl Dice {
    fn new(seed: u64) -> Self {
        Dice(seed | 1)
    }

    fn below(&mut self, n: usize) -> usize {
        self.0 ^= self.0 >> 12;
        self.0 ^= self.0 << 25;
        self.0 ^= self.0 >> 27;
        ((self.0.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 33) % n as u64) as usize
    }

    fn deal(&mut self, from: &mut Vec<usize>) -> usize {
        let at = self.below(from.len());
        from.swap_remove(at)
    }
}
