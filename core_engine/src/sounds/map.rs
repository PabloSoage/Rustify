// core_engine/src/sounds/map.rs
//
//! The map of one's music: every song a point, with those that sound alike beside it.
//!
//! The hundred numbers of each song's [`crate::feel`] become two as UMAP does it (McInnes et al., 2018), in
//! its simplest form: each song pulls the dozen most like it and pushes others drawn at random, for a while.
//! It starts from the two directions along which the songs differ most, or from where they were the last
//! time, so that a map one has learnt does not change its places because of one more song.

use std::collections::{BTreeMap, HashMap};

use serde::Serialize;

use super::{Song, Sound};
use crate::cores;
use crate::env::{storage, Env};
use crate::feel::{Feel, SAID, TAGS};

const KEY: &str = "sounds.map";
const NEAR: usize = 12;
/// Of the songs, this many are where they were or it is made anew.
const SAME: f32 = 0.8;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Point {
    pub song: Song,
    /// 0 to 1 both.
    pub x: f32,
    pub y: f32,
    pub region: usize,
    pub energy: f32,
}

/// A part of the map, named by what sets it apart from the rest.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Region {
    pub x: f32,
    pub y: f32,
    pub words: Vec<&'static str>,
    pub songs: usize,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct Map {
    pub songs: Vec<Point>,
    pub regions: Vec<Region>,
}

struct Dice(u64);

impl Dice {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }

    fn below(&mut self, n: usize) -> usize {
        (self.next() >> 11) as usize % n.max(1)
    }

    fn unit(&mut self) -> f32 {
        (self.next() >> 40) as f32 / (1u32 << 24) as f32
    }
}

/// Draws the map of `songs`, keeping the places of the last one.
pub async fn draw<E: Env>(songs: &[Sound]) -> Map {
    let was: HashMap<String, (f32, f32)> = storage::get_json_or_default::<E, _>(KEY).await;
    let feels: Vec<&Feel> = songs.iter().map(|s| &s.feel).collect();
    let before: Vec<Option<(f32, f32)>> = songs.iter().map(|s| was.get(&s.song.track_id).copied()).collect();
    let places = if was.len() == songs.len() && before.iter().all(Option::is_some) {
        before.into_iter().flatten().collect()
    } else {
        let places = layout(&feels, &before);
        let now: BTreeMap<&str, (f32, f32)> = songs.iter().zip(&places).map(|(s, p)| (s.song.track_id.as_str(), *p)).collect();
        // Not kept, it is drawn again another time.
        let _ = storage::set_json::<E, _>(KEY, Some(&now)).await;
        places
    };
    let (of, regions) = regions(&feels, &places);
    let points = songs
        .iter()
        .zip(places)
        .zip(of)
        .map(|((s, (x, y)), region)| Point { song: s.song.clone(), x, y, region, energy: s.feel.energy() })
        .collect();
    Map { songs: points, regions }
}

/// Each song's nearest, the nearest first.
fn neighbours(feels: &[&Feel]) -> Vec<Vec<usize>> {
    let all: Vec<usize> = (0..feels.len()).collect();
    cores::each(&all, cores::to_spare(), |&i| {
        let mut near: Vec<(f32, usize)> = (0..feels.len()).filter(|j| *j != i).map(|j| (feels[i].like(feels[j]), j)).collect();
        let n = NEAR.min(near.len());
        if n < near.len() {
            near.select_nth_unstable_by(n, |a, b| b.0.total_cmp(&a.0));
            near.truncate(n);
        }
        near.sort_by(|a, b| b.0.total_cmp(&a.0));
        near.into_iter().map(|(_, j)| j).collect()
    })
}

/// Where each song goes, 0 to 1 each way.
fn layout(feels: &[&Feel], before: &[Option<(f32, f32)>]) -> Vec<(f32, f32)> {
    let n = feels.len();
    if n < 3 {
        return (0..n).map(|i| ((i as f32 + 1.0) / (n as f32 + 1.0), 0.5)).collect();
    }
    let near = neighbours(feels);
    let mut dice = Dice(0x9E37_79B9_7F4A_7C15);
    let known = before.iter().flatten().count();
    let again = known as f32 >= n as f32 * SAME;
    // Ten units wide, where the pull and the push below are at home.
    let mut at: Vec<[f32; 2]> = if again {
        (0..n)
            .map(|i| {
                before[i].or_else(|| near[i].iter().find_map(|j| before[*j])).map_or([5.0, 5.0], |(x, y)| {
                    let aside = if before[i].is_some() { 0.0 } else { 0.1 };
                    [x * 10.0 + aside * (dice.unit() - 0.5), y * 10.0 + aside * (dice.unit() - 0.5)]
                })
            })
            .collect()
    } else {
        principal(feels, &mut dice)
    };
    let (rounds, speed) = if again { (30, 0.15) } else { (if n > 3_000 { 200 } else { 350 }, 1.0) };
    for round in 0..rounds {
        let step = speed * (1.0 - round as f32 / rounds as f32);
        for i in 0..n {
            for (rank, &j) in near[i].iter().enumerate() {
                // The nearest pull in every round, the last of them in one of three.
                if dice.unit() > 1.0 - 0.7 * rank as f32 / NEAR as f32 {
                    continue;
                }
                let (dx, dy) = (at[i][0] - at[j][0], at[i][1] - at[j][1]);
                let pull = (2.0 / (1.0 + dx * dx + dy * dy) * step).min(0.5);
                at[i][0] -= pull * dx * 0.5;
                at[i][1] -= pull * dy * 0.5;
                at[j][0] += pull * dx * 0.5;
                at[j][1] += pull * dy * 0.5;
                for _ in 0..3 {
                    let k = dice.below(n);
                    if k == i {
                        continue;
                    }
                    let (dx, dy) = (at[i][0] - at[k][0], at[i][1] - at[k][1]);
                    let d = dx * dx + dy * dy;
                    let push = 2.0 / ((1.0 + d) * (d + 0.01)) * step * 0.1;
                    at[i][0] += (push * dx).clamp(-0.4, 0.4);
                    at[i][1] += (push * dy).clamp(-0.4, 0.4);
                }
            }
        }
    }
    // To the whole of the square; the very few that end far away wait at its edge.
    let mut out = vec![(0f32, 0f32); n];
    for axis in 0..2 {
        let mut sorted: Vec<f32> = at.iter().map(|p| p[axis]).collect();
        sorted.sort_by(f32::total_cmp);
        let (low, high) = (sorted[n / 100], sorted[n - 1 - n / 100]);
        for (o, p) in out.iter_mut().zip(&at) {
            let v = 0.04 + 0.92 * ((p[axis] - low) / (high - low).max(1e-6)).clamp(0.0, 1.0);
            // Four figures are enough to draw, and half the file.
            let v = (v * 10_000.0).round() / 10_000.0;
            if axis == 0 { o.0 = v } else { o.1 = v }
        }
    }
    out
}

/// The songs along the two directions in which they differ most.
fn principal(feels: &[&Feel], dice: &mut Dice) -> Vec<[f32; 2]> {
    let n = feels.len() as f32;
    let mut mean = [0f32; 100];
    for f in feels {
        mean.iter_mut().zip(&f.0).for_each(|(m, x)| *m += f32::from(*x) / n);
    }
    let along = |dir: &[f32; 100], f: &Feel| -> f32 { f.0.iter().zip(&mean).zip(dir).map(|((x, m), d)| (f32::from(*x) - m) * d).sum() };
    let mut dirs: Vec<[f32; 100]> = Vec::new();
    for _ in 0..2 {
        let mut dir = [0f32; 100];
        dir.iter_mut().for_each(|d| *d = dice.unit() - 0.5);
        for _ in 0..20 {
            let mut next = [0f32; 100];
            for f in feels {
                let a = along(&dir, f);
                next.iter_mut().zip(&f.0).zip(&mean).for_each(|((o, x), m)| *o += a * (f32::from(*x) - m));
            }
            for other in &dirs {
                let shared: f32 = next.iter().zip(other).map(|(a, b)| a * b).sum();
                next.iter_mut().zip(other).for_each(|(a, b)| *a -= shared * b);
            }
            let size = next.iter().map(|x| x * x).sum::<f32>().sqrt().max(1e-6);
            dir = next.map(|x| x / size);
        }
        dirs.push(dir);
    }
    let mut at: Vec<[f32; 2]> = feels.iter().map(|f| [along(&dirs[0], f), along(&dirs[1], f)]).collect();
    for axis in 0..2 {
        let far = at.iter().map(|p| p[axis].abs()).fold(1e-6, f32::max);
        // A little noise: two copies of a song would never part.
        at.iter_mut().for_each(|p| p[axis] = 5.0 + 5.0 * p[axis] / far + 0.01 * (dice.unit() - 0.5));
    }
    at
}

/// Which region each song is in, and the regions.
fn regions(feels: &[&Feel], places: &[(f32, f32)]) -> (Vec<usize>, Vec<Region>) {
    let n = places.len();
    if n == 0 {
        return Default::default();
    }
    let k = (((n as f32).sqrt() / 2.5).round() as usize).clamp(1, 9);
    let far = |a: (f32, f32), b: (f32, f32)| (a.0 - b.0).powi(2) + (a.1 - b.1).powi(2);
    // Each new middle where the music is furthest from the ones there are, twenty rounds of k-means after.
    let mut middles = vec![(places.iter().map(|p| p.0).sum::<f32>() / n as f32, places.iter().map(|p| p.1).sum::<f32>() / n as f32)];
    while middles.len() < k {
        let away = |p: &(f32, f32)| middles.iter().map(|m| far(*m, *p)).fold(f32::MAX, f32::min);
        let next = places.iter().copied().max_by(|a, b| away(a).total_cmp(&away(b))).unwrap_or((0.5, 0.5));
        middles.push(next);
    }
    let nearest = |middles: &[(f32, f32)], p: (f32, f32)| (0..middles.len()).min_by(|a, b| far(middles[*a], p).total_cmp(&far(middles[*b], p))).unwrap_or(0);
    let mut of = vec![0; n];
    for _ in 0..20 {
        let mut sums = vec![(0f32, 0f32, 0usize); middles.len()];
        for (o, p) in of.iter_mut().zip(places) {
            *o = nearest(&middles, *p);
            let s = &mut sums[*o];
            *s = (s.0 + p.0, s.1 + p.1, s.2 + 1);
        }
        for (m, s) in middles.iter_mut().zip(sums) {
            if s.2 > 0 {
                *m = (s.0 / s.2 as f32, s.1 / s.2 as f32);
            }
        }
    }
    let usual = Feel::middle(feels.iter().copied());
    let mut taken: Vec<&str> = Vec::new();
    let regions = middles
        .iter()
        .enumerate()
        .map(|(r, m)| {
            let mine: Vec<&Feel> = feels.iter().zip(&of).filter(|(_, o)| **o == r).map(|(f, _)| *f).collect();
            let songs = mine.len();
            let mut words: Vec<(i32, &'static str)> = Vec::new();
            if let (Some(here), Some(usual)) = (Feel::middle(mine), &usual) {
                words = SAID
                    .iter()
                    .filter_map(|t| TAGS.iter().position(|x| x == t).map(|i| (i32::from(here.0[i]) + i32::from(here.0[i]) - i32::from(usual.0[i]), *t)))
                    .filter(|(x, _)| *x > 12)
                    .collect();
                words.sort_by_key(|(x, _)| std::cmp::Reverse(*x));
            }
            // Two regions with the same name say nothing: the first keeps it.
            let words: Vec<&'static str> = words.into_iter().map(|(_, t)| t).filter(|t| !taken.contains(t)).take(2).collect();
            taken.extend(words.first());
            Region { x: m.0, y: m.1, words, songs }
        })
        .collect();
    (of, regions)
}

#[cfg(test)]
mod tests {
    use super::super::tests::sound;
    use super::*;
    use crate::env::mock::MockEnv;

    fn library() -> Vec<Sound> {
        let kinds: [&[(&str, i8)]; 4] = [
            &[("metal", 90), ("loud", 80), ("hard rock", 60)],
            &[("jazz", 90), ("mellow", 40), ("piano", 40)],
            &[("techno", 90), ("electronic", 80), ("dance", 60)],
            &[("folk", 90), ("acoustic", 80), ("soft", 50)],
        ];
        let mut dice = Dice(7);
        (0..120)
            .map(|i| {
                let mut s = sound(&format!("{i}"), "A", kinds[i % 4]);
                s.feel.0.iter_mut().for_each(|x| *x = x.saturating_add((dice.below(30) as i8) - 15));
                s
            })
            .collect()
    }

    #[tokio::test]
    async fn what_sounds_alike_is_together_and_stays_where_it_was() {
        let _guard = crate::env::mock::lock_and_reset();
        let songs = library();
        let map = draw::<MockEnv>(&songs[..116]).await;
        let far = |a: &Point, b: &Point| ((a.x - b.x).powi(2) + (a.y - b.y).powi(2)).sqrt();
        // Of the five nearest to each point, nearly all are of its kind.
        let mut same = 0;
        for (i, p) in map.songs.iter().enumerate() {
            assert!((0.0..=1.0).contains(&p.x) && (0.0..=1.0).contains(&p.y));
            let mut others: Vec<usize> = (0..map.songs.len()).filter(|j| *j != i).collect();
            others.sort_by(|a, b| far(p, &map.songs[*a]).total_cmp(&far(p, &map.songs[*b])));
            same += others[..5].iter().filter(|j| *j % 4 == i % 4).count();
        }
        assert!(same * 100 / (116 * 5) > 95, "{same}");
        assert_eq!(map.regions.iter().map(|r| r.songs).sum::<usize>(), 116);
        let names: Vec<&str> = map.regions.iter().filter_map(|r| r.words.first().copied()).collect();
        assert!(["metal", "jazz", "techno", "folk"].iter().all(|n| names.contains(n)), "{names:?}");

        // Four more songs: the rest hardly move, and the new ones go with their own.
        let more = draw::<MockEnv>(&songs).await;
        let moved = map.songs.iter().zip(&more.songs).map(|(a, b)| far(a, b)).sum::<f32>() / 116.0;
        assert!(moved < 0.06, "{moved}");
        for i in 116..120 {
            let near = (0..116).min_by(|a, b| far(&more.songs[i], &more.songs[*a]).total_cmp(&far(&more.songs[i], &more.songs[*b]))).unwrap();
            assert_eq!(near % 4, i % 4);
        }
        // Nothing new, nothing moves.
        let again = draw::<MockEnv>(&songs).await;
        assert!(again.songs.iter().zip(&more.songs).all(|(a, b)| (a.x, a.y) == (b.x, b.y)));
    }

    #[tokio::test]
    async fn a_map_of_little_is_still_a_map() {
        for n in 0..6 {
            let _guard = crate::env::mock::lock_and_reset();
            let map = draw::<MockEnv>(&library()[..n]).await;
            assert_eq!((map.songs.len(), map.regions.len()), (n, usize::from(n > 0)));
        }
    }

    #[test]
    #[ignore = "a measure: cargo test --release … how_long_a -- --ignored --nocapture"]
    fn how_long_a_large_library_takes() {
        for n in [1_000usize, 6_000] {
            let mut dice = Dice(7);
            let feels: Vec<Feel> = (0..n).map(|_| Feel(std::array::from_fn(|_| dice.next() as i8))).collect();
            let feels: Vec<&Feel> = feels.iter().collect();
            let started = std::time::Instant::now();
            neighbours(&feels);
            let near = started.elapsed();
            layout(&feels, &vec![None; n]);
            println!("{n} songs: neighbours {near:?}, with them the whole {:?}", started.elapsed() - near);
        }
    }
}
