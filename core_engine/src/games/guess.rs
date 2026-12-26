// core_engine/src/games/guess.rs
//
// Guess the song: ten of the ones played most, a few seconds of each and four names.

use super::Dice;
use crate::metrics::Event;
use crate::search::fold;
use serde::Serialize;
use std::collections::HashSet;

const ROUNDS: usize = 10;
/// More rounds than are played, for the songs that turn out not to sound.
const SPARE: usize = 6;
const CHOICES: usize = 4;

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Round {
    pub choices: Vec<Event>,
    /// Which of the choices sounds.
    pub right: usize,
    pub start_ms: i64,
}

/// A game out of `songs`: its rounds and, after them, the spare ones. Empty when there are too few to choose among.
pub fn game(songs: Vec<Event>, seed: u64) -> Vec<Round> {
    let mut names = HashSet::new();
    let songs: Vec<Event> = songs.into_iter().filter(|s| !s.track_name.is_empty() && names.insert(fold(&s.track_name))).collect();
    if songs.len() < ROUNDS + CHOICES {
        return Vec::new();
    }
    let mut dice = Dice::new(seed);
    let mut left: Vec<usize> = (0..songs.len()).collect();
    (0..(ROUNDS + SPARE).min(songs.len()))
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
            assert_eq!(game.iter().map(|r| &r.choices[r.right].track_id).collect::<HashSet<_>>().len(), 14, "no song twice");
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
