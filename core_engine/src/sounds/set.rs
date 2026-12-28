// core_engine/src/sounds/set.rs
//
//! A session as a DJ plans it: so many minutes, going from calm to lively or as asked, each song following
//! the one before it by key and tempo ([`crate::insight::follows`]).
//!
//! It is a search and not a sort: the songs of the right energy that go well together are seldom the ones that
//! are best one at a time, so the 24 best sessions so far are carried along and each tries many next songs.

use std::collections::HashMap;
use std::rc::Rc;

use serde::{Deserialize, Serialize};

use super::{chance, Sound};

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Shape {
    /// From calm to lively.
    Up,
    Down,
    /// Calm, lively at two thirds and calm again.
    #[default]
    Wave,
    /// The same all through.
    Steady,
}

impl Shape {
    /// The energy wanted at `t`, 0 to 1 of the session, among the songs there are: 0 the calmest, 1 the liveliest.
    pub fn at(self, t: f32) -> f32 {
        match self {
            Shape::Up => 0.08 + 0.87 * t,
            Shape::Down => 0.95 - 0.87 * t,
            Shape::Wave if t < 0.66 => 0.2 + 0.75 * (t / 0.66),
            Shape::Wave => 0.95 - 0.7 * ((t - 0.66) / 0.34),
            Shape::Steady => 0.6,
        }
    }
}

/// How many sessions are carried along.
const BEAM: usize = 24;
/// What two songs share while one goes into the other.
const OVERLAP_MS: i64 = 8_000;
/// No artist again until this many songs later.
const APART: usize = 4;

#[derive(Clone)]
struct Session {
    score: f32,
    length_ms: i64,
    last: Option<(usize, Rc<Before>)>,
}

struct Before {
    song: usize,
    n: usize,
    before: Option<Rc<Before>>,
}

impl Session {
    fn songs(&self) -> Vec<usize> {
        let mut out = Vec::new();
        let mut at = self.last.as_ref().map(|(_, b)| b.clone());
        while let Some(b) = at {
            out.push(b.song);
            at = b.before.clone();
        }
        out.reverse();
        out
    }
}

/// The songs of the session, as indices into `songs`. `fit` is how much each one is wanted (0 to 1), and `first`
/// the one to start with. Shorter than asked when there is not enough music.
pub fn plan(songs: &[Sound], fit: &[f32], minutes: u32, shape: Shape, first: Option<usize>, seed: u64) -> Vec<usize> {
    let whole = i64::from(minutes) * 60_000;
    // Too short for a mix, or longer than a song is.
    let usable: Vec<usize> = (0..songs.len()).filter(|i| Some(*i) == first || (60_000..=900_000).contains(&songs[*i].song.duration_ms)).collect();
    if usable.is_empty() || whole == 0 {
        return Vec::new();
    }
    // Each song's energy as its place among these: a library of ballads has its own lively ones.
    let mut order = usable.clone();
    order.sort_by(|a, b| songs[*a].feel.energy().total_cmp(&songs[*b].feel.energy()));
    let mut place = vec![0f32; songs.len()];
    for (i, song) in order.iter().enumerate() {
        place[*song] = if order.len() > 1 { i as f32 / (order.len() - 1) as f32 } else { 0.5 };
    }
    let artists: Vec<String> = songs.iter().map(|s| s.song.artist()).collect();
    let mut sessions = vec![Session { score: 0.0, length_ms: 0, last: None }];
    if let Some(first) = first {
        let length_ms = songs[first].song.duration_ms;
        sessions = vec![Session { score: 0.0, length_ms, last: Some((first, Rc::new(Before { song: first, n: 1, before: None }))) }];
    }
    let mut done: Option<(f32, Session)> = None;
    loop {
        let mut next: Vec<Session> = Vec::new();
        for session in &sessions {
            let used = session.songs();
            let near: Vec<&str> = used.iter().rev().take(APART).map(|i| artists[*i].as_str()).collect();
            let want = shape.at((session.length_ms as f32 / whole as f32).min(1.0));
            let mut tries: Vec<(f32, usize)> = usable
                .iter()
                .filter(|i| !used.contains(i))
                .map(|&i| {
                    let off = (place[i] - want).abs();
                    let mut score = 1.2 * (1.0 - off * 3.0).max(-1.0) + 1.2 * fit[i] + 0.25 * chance(&songs[i].song.track_id, seed);
                    if let Some((last, _)) = session.last {
                        score += 0.9 * songs[last].followed_by(&songs[i]) + 0.3 * songs[last].feel.like(&songs[i].feel);
                    }
                    if !artists[i].is_empty() && near.contains(&artists[i].as_str()) {
                        score -= 1.5;
                    }
                    // One heard is known; one guessed may be anything.
                    if songs[i].guessed {
                        score -= 0.3;
                    }
                    (score, i)
                })
                .collect();
            tries.sort_by(|a, b| b.0.total_cmp(&a.0));
            for (score, i) in tries.into_iter().take(BEAM) {
                let overlap = if session.last.is_some() { OVERLAP_MS } else { 0 };
                let before = session.last.as_ref().map(|(_, b)| b.clone());
                let n = before.as_ref().map_or(0, |b| b.n) + 1;
                next.push(Session {
                    score: session.score + score,
                    length_ms: session.length_ms + songs[i].song.duration_ms - overlap,
                    last: Some((i, Rc::new(Before { song: i, n, before }))),
                });
            }
        }
        if next.is_empty() {
            // No more music: the best of what there is.
            let best = sessions.into_iter().max_by(|a, b| a.score.total_cmp(&b.score));
            return done.map(|d| d.1).or(best).map(|s| s.songs()).unwrap_or_default();
        }
        // By what each song adds: a session of longer songs has fewer of them.
        let mean = |s: &Session| s.score / s.last.as_ref().map_or(1, |(_, b)| b.n) as f32;
        next.sort_by(|a, b| mean(b).total_cmp(&mean(a)));
        // The same songs in another order are one session, and take no room from others.
        let mut seen: HashMap<Vec<usize>, ()> = HashMap::new();
        next.retain(|s| {
            let mut key = s.songs();
            key.sort_unstable();
            seen.len() < BEAM && seen.insert(key, ()).is_none()
        });
        sessions = Vec::new();
        for session in next {
            let off = (session.length_ms - whole).abs();
            if session.length_ms >= whole - 90_000 {
                // Long enough. Half a minute off is nothing; two are worth another session.
                let score = mean(&session) - off as f32 / 240_000.0;
                if done.as_ref().is_none_or(|(best, _)| score > *best) {
                    done = Some((score, session.clone()));
                }
            }
            if session.length_ms < whole {
                sessions.push(session);
            }
        }
        if sessions.is_empty() {
            return done.map(|(_, s)| s.songs()).unwrap_or_default();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::super::tests::sound;
    use super::*;

    fn library(n: usize) -> Vec<Sound> {
        (0..n)
            .map(|i| {
                let loud = (i as i32 * 200 / n as i32 - 100) as i8;
                let mut s = sound(&format!("{i}"), &format!("Artist {}", i % 17), &[("loud", loud), ("drums", loud), ("soft", -loud), ("quiet", -loud)]);
                s.song.duration_ms = 150_000 + (i as i64 * 37 % 90) * 1_000;
                s.bpm = Some(90.0 + (i * 7 % 50) as f32);
                s.key = Some((i * 5 % 24) as u8);
                s
            })
            .collect()
    }

    #[test]
    fn it_lasts_what_was_asked_and_rises() {
        let songs = library(200);
        let fit = vec![0.5; 200];
        for minutes in [20u32, 45, 90] {
            let set = plan(&songs, &fit, minutes, Shape::Up, None, 1);
            let length: i64 = set.iter().map(|i| songs[*i].song.duration_ms - OVERLAP_MS).sum::<i64>() + OVERLAP_MS;
            assert!((length - i64::from(minutes) * 60_000).abs() < 100_000, "{minutes} min asked, {} s", length / 1000);
            let third = set.len() / 3;
            let mean = |s: &[usize]| s.iter().map(|i| songs[*i].feel.energy()).sum::<f32>() / s.len() as f32;
            let thirds = [&set[..third], &set[third..2 * third], &set[2 * third..]].map(mean);
            assert!(thirds[0] + 0.1 < thirds[1] && thirds[1] + 0.1 < thirds[2], "{minutes}: {thirds:?}");
            let mut once = set.clone();
            once.sort_unstable();
            once.dedup();
            assert_eq!(once.len(), set.len());
            for w in set.windows(3) {
                assert!(w[0] % 17 != w[1] % 17 && w[0] % 17 != w[2] % 17, "an artist twice in a row");
            }
        }
        assert_ne!(plan(&songs, &fit, 45, Shape::Up, None, 1), plan(&songs, &fit, 45, Shape::Up, None, 2), "another one when asked again");
    }

    #[test]
    fn it_starts_where_told_and_takes_what_there_is() {
        let songs = library(5);
        let set = plan(&songs, &[0.5; 5], 60, Shape::Steady, Some(3), 1);
        assert_eq!((set.len(), set[0]), (5, 3));
        assert!(plan(&[], &[], 60, Shape::Up, None, 1).is_empty());
        assert!(plan(&songs, &[0.5; 5], 0, Shape::Up, None, 1).is_empty());
    }

    #[test]
    fn a_wave_comes_back_down() {
        assert!(Shape::Wave.at(0.66) > 0.9 && Shape::Wave.at(0.0) < 0.3 && Shape::Wave.at(1.0) < 0.3);
        assert_eq!(serde_json::to_string(&Shape::Steady).unwrap(), "\"steady\"");
    }
}
