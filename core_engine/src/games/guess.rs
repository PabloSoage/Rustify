// core_engine/src/games/guess.rs
//
// Guess the song: ten of the ones played most, a few seconds of each and four names.

use crate::metrics::Event;
use crate::search::fold;
use serde::Serialize;
use std::collections::HashSet;

const ROUNDS: usize = 10;
const CHOICES: usize = 4;

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Round {
    pub choices: Vec<Event>,
    /// Which of the choices sounds.
    pub right: usize,
    pub start_ms: i64,
}

/// xorshift64*: only has to look like chance.
struct Dice(u64);

impl Dice {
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

/// A game out of `songs`; empty when there are too few to choose among.
pub fn game(songs: Vec<Event>, seed: u64) -> Vec<Round> {
    let mut names = HashSet::new();
    let songs: Vec<Event> = songs.into_iter().filter(|s| !s.track_name.is_empty() && names.insert(fold(&s.track_name))).collect();
    if songs.len() < ROUNDS + CHOICES {
        return Vec::new();
    }
    let mut dice = Dice(seed | 1);
    let mut left: Vec<usize> = (0..songs.len()).collect();
    (0..ROUNDS)
        .map(|_| {
            let song = dice.deal(&mut left);
            let mut others: Vec<usize> = (0..songs.len()).filter(|i| *i != song).collect();
            let mut choices: Vec<Event> = (1..CHOICES).map(|_| songs[dice.deal(&mut others)].clone()).collect();
            let right = dice.below(CHOICES);
            choices.insert(right, songs[song].clone());
            // Past the intro and well before the end: where a song sounds like itself.
            let start_ms = songs[song].duration_ms * (20 + dice.below(35) as i64) / 100;
            Round { choices, right, start_ms }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn songs(n: usize) -> Vec<Event> {
        (0..n).map(|i| Event { track_id: format!("t{i}"), track_name: format!("Song {i}"), duration_ms: 200_000, ..Event::default() }).collect()
    }

    #[test]
    fn every_round_has_its_song_among_four_different_names() {
        for seed in 0..50 {
            let game = game(songs(14), seed);
            assert_eq!(game.iter().map(|r| &r.choices[r.right].track_id).collect::<HashSet<_>>().len(), ROUNDS);
            for round in game {
                assert_eq!(round.choices.iter().map(|c| &c.track_name).collect::<HashSet<_>>().len(), CHOICES);
                assert!((40_000..110_000).contains(&round.start_ms));
            }
        }
    }

    #[test]
    fn a_short_history_is_no_game_nor_is_one_song_many_times() {
        assert!(game(songs(13), 1).is_empty());
        assert!(game([songs(7), songs(7)].concat(), 1).is_empty());
    }
}
