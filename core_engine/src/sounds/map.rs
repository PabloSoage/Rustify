// core_engine/src/sounds/map.rs
//
//! The map of one's music: every song a point, with those that sound alike beside it.
//!
//! The hundred numbers of each song's [`crate::feel`] become two as UMAP does it (McInnes et al., 2018), in
//! its simplest form: each song pulls the dozen most like it and pushes others drawn at random, for a while.
//! It starts from the directions along which the songs differ most, or from where they were the last
//! time, so that a map one has learnt does not change its places because of one more song.
//!
//! That leaves islands with a sea between them, and the sea says nothing: they are then brought together as
//! grains are in a heap ([`pack`]), every song with room of its own and a path between one region and the next.
//! There is a map to look at from above and another to turn around, made at the same time.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use super::{Song, Sound};
use crate::cores;
use crate::env::{storage, Env};
use crate::feel::{Feel, SAID, TAGS};

const KEY: &str = "sounds.places";
const NEAR: usize = 12;
/// Of the nearest, those the map tells.
const TOLD: usize = 8;
/// With this many more songs than when it was made, or fewer, it is made anew.
const GROWN: f32 = 0.25;
/// Between songs of two regions, for one between songs of the same.
const PATH: f32 = 1.9;
/// Two songs that follow each other this well are a mix.
const MIXES: f32 = 0.7;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Point {
    pub song: Song,
    /// 0 to 1 all of them, seen from above and to turn around.
    pub at: [f32; 2],
    pub deep: [f32; 3],
    /// How far from it, on either map, there is no song that is shown before this one.
    pub room: [f32; 2],
    pub region: usize,
    pub energy: f32,
    /// Those that sound most like it, the most alike first; indices into the map's.
    pub near: Vec<usize>,
    /// Those of `near` whose tempo and key go with its own.
    pub mixes: Vec<usize>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub bpm: Option<f32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub key: Option<u8>,
}

/// A part of the map, named by what sets it apart from the rest.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Region {
    pub at: [f32; 2],
    pub deep: [f32; 3],
    pub words: Vec<&'static str>,
    pub songs: usize,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct Map {
    pub songs: Vec<Point>,
    pub regions: Vec<Region>,
    /// From one song to the next, on either map.
    pub gap: [f32; 2],
}

/// Where a song was put. `near` are places in the order of the ids.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct Place {
    at: [f32; 2],
    deep: [f32; 3],
    room: [f32; 2],
    region: usize,
    near: Vec<usize>,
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

#[derive(Debug, Default, Serialize, Deserialize)]
struct Kept {
    /// The songs there were when it was made, and not just added to.
    made: usize,
    /// From one song to the next, on either map.
    gap: [f32; 2],
    songs: BTreeMap<String, Place>,
}

/// Draws the map of `songs`, keeping the places of the last one.
pub async fn draw<E: Env>(songs: &[Sound]) -> Map {
    // By their ids: what is kept says who is near whom by its place.
    let mut songs: Vec<&Sound> = songs.iter().collect();
    songs.sort_by(|a, b| a.song.track_id.cmp(&b.song.track_id));
    songs.dedup_by(|a, b| a.song.track_id == b.song.track_id);
    let mut kept: Kept = storage::get_json_or_default::<E, _>(KEY).await;
    let feels: Vec<&Feel> = songs.iter().map(|s| &s.feel).collect();
    let before: Vec<Option<Place>> = songs.iter().map(|s| kept.songs.remove(&s.song.track_id)).collect();
    let known = before.iter().flatten().count();
    let places = if kept.songs.is_empty() && known == songs.len() {
        before.into_iter().flatten().collect()
    } else {
        let few = kept.made as f32 * GROWN;
        let again = kept.made > 0 && known as f32 >= kept.made as f32 - few && songs.len() as f32 <= kept.made as f32 + few;
        let (places, gap) = if again { add(&feels, &before, kept.gap) } else { make(&feels) };
        kept.gap = gap;
        let made = if again { kept.made } else { songs.len() };
        let now = Kept { made, gap, songs: songs.iter().map(|s| s.song.track_id.clone()).zip(places.iter().cloned()).collect() };
        // Not kept, it is drawn again another time.
        let _ = storage::set_json::<E, _>(KEY, Some(&now)).await;
        places
    };
    let regions = regions(&feels, &places);
    let points = songs
        .iter()
        .zip(places)
        .map(|(s, p)| Point {
            song: s.song.clone(),
            at: p.at,
            deep: p.deep,
            room: p.room,
            region: p.region,
            energy: s.feel.energy(),
            mixes: p.near.iter().copied().filter(|n| s.bpm.is_some() && songs[*n].bpm.is_some() && s.followed_by(songs[*n]) >= MIXES).collect(),
            near: p.near,
            bpm: s.bpm,
            key: s.key,
        })
        .collect();
    Map { songs: points, regions, gap: kept.gap }
}

/// The map of `feels`, both of them, one beside the other.
fn make(feels: &[&Feel]) -> (Vec<Place>, [f32; 2]) {
    let near = neighbours(feels);
    let (flat, deep) = both(|| layout::<2>(feels, &near), || layout::<3>(feels, &near));
    let of = parts(&flat);
    settled(flat, deep, of, near, None)
}

/// The map there was with other songs in it: each new one beside those it sounds like, and the rest where they were.
fn add(feels: &[&Feel], before: &[Option<Place>], gap: [f32; 2]) -> (Vec<Place>, [f32; 2]) {
    let near = neighbours(feels);
    let beside = |i: usize| near[i].iter().filter_map(|j| before[*j].as_ref()).take(3);
    let mut dice = Dice(0x9E37_79B9_7F4A_7C15);
    let mut aside = |of: f32| of + 0.01 * (dice.unit() - 0.5);
    let (mut flat, mut deep, mut of) = (Vec::new(), Vec::new(), Vec::new());
    for (i, was) in before.iter().enumerate() {
        flat.push(was.as_ref().map_or_else(|| middle(beside(i).map(|p| &p.at)).map(&mut aside), |p| p.at));
        deep.push(was.as_ref().map_or_else(|| middle(beside(i).map(|p| &p.deep)).map(&mut aside), |p| p.deep));
        of.push(was.as_ref().or_else(|| beside(i).next()).map_or(0, |p| p.region));
    }
    settled(flat, deep, of, near, Some(gap))
}

fn both<A: Send, B: Send>(a: impl FnOnce() -> A, b: impl FnOnce() -> B + Send) -> (A, B) {
    std::thread::scope(|s| {
        let b = s.spawn(b);
        let a = a();
        (a, b.join().unwrap_or_else(|panic| std::panic::resume_unwind(panic)))
    })
}

/// `gap` is that of the map they were on, or nothing when they are just laid out.
fn settled(flat: Vec<[f32; 2]>, deep: Vec<[f32; 3]>, of: Vec<usize>, near: Vec<Vec<usize>>, gap: Option<[f32; 2]>) -> (Vec<Place>, [f32; 2]) {
    let ((flat, flat_gap), (deep, deep_gap)) = both(|| pack(flat, &of, gap.map(|g| g[0])), || pack(deep, &of, gap.map(|g| g[1])));
    let rooms = [room(&flat, &near, flat_gap), room(&deep, &near, deep_gap)];
    let places = near.into_iter().enumerate().map(|(i, mut near)| {
        near.truncate(TOLD);
        Place { at: flat[i], deep: deep[i], room: [rooms[0][i], rooms[1][i]], region: of[i], near }
    });
    (places.collect(), [flat_gap, deep_gap])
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

/// Where the likeness of the songs puts them, in no unit.
fn layout<const D: usize>(feels: &[&Feel], near: &[Vec<usize>]) -> Vec<[f32; D]> {
    let n = feels.len();
    if n < 3 {
        return (0..n).map(|i| std::array::from_fn(|axis| if axis == 0 { i as f32 } else { 0.0 })).collect();
    }
    let mut dice = Dice(0x9E37_79B9_7F4A_7C15);
    // Ten units wide, where the pull and the push below are at home.
    let mut at: Vec<[f32; D]> = principal(feels, &mut dice);
    let rounds = if n > 3_000 { 200 } else { 350 };
    for round in 0..rounds {
        let step = 1.0 - round as f32 / rounds as f32;
        for i in 0..n {
            for (rank, &j) in near[i].iter().enumerate() {
                // The nearest pull in every round, the last of them in one of three.
                if dice.unit() > 1.0 - 0.7 * rank as f32 / NEAR as f32 {
                    continue;
                }
                let (way, d) = between(&at[i], &at[j]);
                let pull = (2.0 / (1.0 + d) * step).min(0.5) * 0.5;
                for axis in 0..D {
                    at[i][axis] -= pull * way[axis];
                    at[j][axis] += pull * way[axis];
                }
                for _ in 0..3 {
                    let k = dice.below(n);
                    if k == i {
                        continue;
                    }
                    let (way, d) = between(&at[i], &at[k]);
                    let push = 2.0 / ((1.0 + d) * (d + 0.01)) * step * 0.1;
                    for axis in 0..D {
                        at[i][axis] += (push * way[axis]).clamp(-0.4, 0.4);
                    }
                }
            }
        }
    }
    at
}

/// From `b` to `a`, and how far that is, squared.
fn between<const D: usize>(a: &[f32; D], b: &[f32; D]) -> ([f32; D], f32) {
    let way: [f32; D] = std::array::from_fn(|axis| a[axis] - b[axis]);
    (way, way.iter().map(|x| x * x).sum())
}

/// Who is beside whom: places by the cell they are in, each cell as wide as the furthest that matters.
struct Cells<const D: usize> {
    wide: f32,
    first: Vec<u32>,
    next: Vec<u32>,
}

const NONE: u32 = u32::MAX;

impl<const D: usize> Cells<D> {
    fn new(n: usize, wide: f32) -> Self {
        Cells { wide, first: vec![NONE; (n * 2).next_power_of_two()], next: vec![NONE; n] }
    }

    fn cell(&self, p: &[f32; D]) -> [i32; D] {
        p.map(|x| (x / self.wide).floor() as i32)
    }

    /// Two cells may share a drawer: whoever looks measures how far it is.
    fn drawer(&self, cell: [i32; D]) -> usize {
        let h = cell.iter().fold(0u32, |h, c| (h ^ *c as u32).wrapping_mul(0x9E37_79B1).rotate_left(13));
        h as usize & (self.first.len() - 1)
    }

    fn put(&mut self, i: usize, p: &[f32; D]) {
        let drawer = self.drawer(self.cell(p));
        self.next[i] = self.first[drawer];
        self.first[drawer] = i as u32;
    }

    fn fill(&mut self, at: &[[f32; D]]) {
        self.first.fill(NONE);
        at.iter().enumerate().for_each(|(i, p)| self.put(i, p));
    }

    fn around(&self, p: &[f32; D], mut each: impl FnMut(usize)) {
        let middle = self.cell(p);
        for turn in 0..3i32.pow(D as u32) {
            let cell: [i32; D] = std::array::from_fn(|axis| middle[axis] + turn / 3i32.pow(axis as u32) % 3 - 1);
            let mut i = self.first[self.drawer(cell)];
            while i != NONE {
                each(i as usize);
                i = self.next[i as usize];
            }
        }
    }
}

/// How far the sixth nearest of each is, of some of them; what is usual among them.
fn gap<const D: usize>(at: &[[f32; D]]) -> f32 {
    if at.len() < 2 {
        return 1.0;
    }
    let mut some: Vec<f32> = (0..at.len())
        .step_by((at.len() / 200).max(1))
        .map(|i| {
            let mut far: Vec<f32> = (0..at.len()).filter(|j| *j != i).map(|j| between(&at[i], &at[j]).1).collect();
            let sixth = 5.min(far.len() - 1);
            far.select_nth_unstable_by(sixth, f32::total_cmp).1.sqrt()
        })
        .collect();
    let middle = some.len() / 2;
    *some.select_nth_unstable_by(middle, f32::total_cmp).1
}

/// The islands of `at` brought together, each song with its room, in a square (or a cube) of 0 to 1. `of` is the region of each.
/// Those that were on a map with this `gap` between songs only make room for the new ones. With them, the gap there is now.
fn pack<const D: usize>(mut at: Vec<[f32; D]>, of: &[usize], gap: Option<f32>) -> (Vec<[f32; D]>, f32) {
    if at.is_empty() {
        return (at, 1.0);
    }
    if let Some(gap) = gap {
        // One unit is the room of a song.
        at.iter_mut().for_each(|p| *p = p.map(|x| x / gap.max(1e-4)));
        heap(&mut at, of, 60, 0.0);
    } else {
        gather(&mut at, of);
        heap(&mut at, of, 60, 0.04);
    }
    // The longest side is the square's, and the middle its middle.
    let ends: [(f32, f32); D] = std::array::from_fn(|axis| at.iter().fold((f32::MAX, f32::MIN), |(low, high), p| (low.min(p[axis]), high.max(p[axis]))));
    let side = ends.iter().map(|(low, high)| high - low).fold(1e-3, f32::max);
    let places = at
        .iter()
        // Four figures are enough to draw, and half the file.
        .map(|p| std::array::from_fn(|axis| ((0.5 + 0.92 * (p[axis] - (ends[axis].0 + ends[axis].1) / 2.0) / side) * 10_000.0).round() / 10_000.0))
        .collect();
    // A map of a song or two would have it all.
    (places, (0.92 / side).min(0.2))
}

/// Each region a heap of its own, and the heaps against each other: all at once, two of them would mix.
fn gather<const D: usize>(at: &mut [[f32; D]], of: &[usize]) {
    let regions = of.iter().max().map_or(0, |r| r + 1);
    let mut heaps: Vec<(Vec<usize>, Vec<[f32; D]>)> = vec![Default::default(); regions];
    at.iter().zip(of).enumerate().for_each(|(i, (p, r))| {
        heaps[*r].0.push(i);
        heaps[*r].1.push(*p);
    });
    let mut middles: Vec<[f32; D]> = heaps.iter().map(|(_, own)| middle(own.iter())).collect();
    let mut wide = vec![0f32; regions];
    for (r, (_, own)) in heaps.iter_mut().enumerate() {
        // Laid out they are closer to each other than they will be: they start with room to spare.
        let unit = gap(own).max(1e-3) * 0.45;
        let centre = middles[r];
        own.iter_mut().for_each(|p| *p = between(p, &centre).0.map(|x| x / unit));
        let alone = vec![0; own.len()];
        heap(own, &alone, 120, 0.12);
        wide[r] = own.iter().map(|p| between(p, &[0.0; D]).1).fold(0.0, f32::max).sqrt() + PATH / 2.0;
    }
    // As far apart as they need to be to begin with, by which is beside which.
    let apart = (0..regions).flat_map(|a| (0..a).map(move |b| (a, b))).map(|(a, b)| (wide[a] + wide[b]) / between(&middles[a], &middles[b]).1.sqrt().max(1e-3)).fold(0.0, f32::max);
    middles.iter_mut().for_each(|m| *m = m.map(|x| x * apart.min(1e6)));
    for round in 0..600 {
        let centre = middle(middles.iter());
        for m in &mut middles {
            let (way, _) = between(m, &centre);
            let pull = 0.03 * (1.0 - round as f32 / 600.0);
            m.iter_mut().zip(way).for_each(|(x, w)| *x -= w * pull);
        }
        for a in 0..regions {
            for b in 0..a {
                let (way, d) = between(&middles[a], &middles[b]);
                let (far, room) = (d.sqrt().max(1e-3), wide[a] + wide[b]);
                if far < room {
                    let by = 0.5 * (room - far) / far;
                    for axis in 0..D {
                        middles[a][axis] += way[axis] * by;
                        middles[b][axis] -= way[axis] * by;
                    }
                }
            }
        }
    }
    for ((mine, own), m) in heaps.iter().zip(&middles) {
        for (i, p) in mine.iter().zip(own) {
            at[*i] = std::array::from_fn(|axis| p[axis] + m[axis]);
        }
    }
}

/// Every song goes to the middle by `pull` and none on top of another, one unit apart, as grains in a heap.
fn heap<const D: usize>(at: &mut [[f32; D]], of: &[usize], rounds: usize, pull: f32) {
    let n = at.len();
    let mut dice = Dice(0x2545_F491_4F6C_DD1D);
    let mut cells = Cells::<D>::new(n, if of.iter().any(|r| *r != of[0]) { PATH } else { 1.0 });
    for round in 0..rounds {
        // The last fifth is only to settle.
        let pull = if round * 5 < rounds * 4 { pull } else { 0.0 };
        let centre = middle(at.iter());
        for p in at.iter_mut() {
            let (way, d) = between(p, &centre);
            let by = (pull / d.sqrt().max(1e-6)).min(0.05);
            p.iter_mut().zip(way).for_each(|(x, w)| *x -= w * by);
        }
        cells.fill(at);
        for i in 0..n {
            let here = at[i];
            cells.around(&here, |j| {
                if j <= i {
                    return;
                }
                let room = if of[i] == of[j] { 1.0 } else { PATH };
                let (mut way, mut d) = between(&at[i], &at[j]);
                if d >= room * room {
                    return;
                }
                if d < 1e-6 {
                    way = std::array::from_fn(|_| dice.unit() - 0.5);
                    d = way.iter().map(|x| x * x).sum::<f32>().max(1e-6);
                }
                let far = d.sqrt();
                let by = 0.45 * (room - far) / far;
                for axis in 0..D {
                    at[i][axis] += way[axis] * by;
                    at[j][axis] -= way[axis] * by;
                }
            });
        }
    }
}

/// The room of each when only some fit: from far, few and spread; closer, more, and those that were there stay.
/// The first are those whom more songs have near.
fn room<const D: usize>(at: &[[f32; D]], near: &[Vec<usize>], gap: f32) -> Vec<f32> {
    let mut known = vec![0u32; at.len()];
    near.iter().flatten().for_each(|j| known[*j] += 1);
    let mut left: Vec<usize> = (0..at.len()).collect();
    left.sort_by_key(|i| std::cmp::Reverse(known[*i]));
    let least = gap * 0.7;
    let mut out = vec![least; at.len()];
    let mut shown: Vec<usize> = Vec::new();
    let mut wide = 0.6;
    while wide > least && !left.is_empty() {
        let mut cells = Cells::<D>::new(at.len(), wide);
        shown.iter().for_each(|i| cells.put(*i, &at[*i]));
        left.retain(|&i| {
            let mut free = true;
            cells.around(&at[i], |j| free &= between(&at[i], &at[j]).1 >= wide * wide);
            if free {
                out[i] = (wide * 10_000.0).round() / 10_000.0;
                cells.put(i, &at[i]);
                shown.push(i);
            }
            !free
        });
        wide /= 1.2;
    }
    out
}

/// The songs along the directions in which they differ most.
fn principal<const D: usize>(feels: &[&Feel], dice: &mut Dice) -> Vec<[f32; D]> {
    let n = feels.len() as f32;
    let mut mean = [0f32; 100];
    for f in feels {
        mean.iter_mut().zip(&f.0).for_each(|(m, x)| *m += f32::from(*x) / n);
    }
    let along = |dir: &[f32; 100], f: &Feel| -> f32 { f.0.iter().zip(&mean).zip(dir).map(|((x, m), d)| (f32::from(*x) - m) * d).sum() };
    let mut dirs: Vec<[f32; 100]> = Vec::new();
    for _ in 0..D {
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
    let mut at: Vec<[f32; D]> = feels.iter().map(|f| std::array::from_fn(|axis| along(&dirs[axis], f))).collect();
    for axis in 0..D {
        let far = at.iter().map(|p| p[axis].abs()).fold(1e-6, f32::max);
        // A little noise: two copies of a song would never part.
        at.iter_mut().for_each(|p| p[axis] = 5.0 + 5.0 * p[axis] / far + 0.01 * (dice.unit() - 0.5));
    }
    at
}

/// Which region each song is in.
fn parts(at: &[[f32; 2]]) -> Vec<usize> {
    let n = at.len();
    if n == 0 {
        return Vec::new();
    }
    // As many as there are colours to tell them.
    let k = (((n as f32).sqrt() / 2.5).round() as usize).clamp(1, 8);
    let far = |a: &[f32; 2], b: &[f32; 2]| between(a, b).1;
    // Each new middle where the music is furthest from the ones there are, twenty rounds of k-means after.
    let mut middles = vec![middle(at.iter())];
    while middles.len() < k {
        let away = |p: &[f32; 2]| middles.iter().map(|m| far(m, p)).fold(f32::MAX, f32::min);
        let next = at.iter().copied().max_by(|a, b| away(a).total_cmp(&away(b))).unwrap_or_default();
        middles.push(next);
    }
    let mut of = vec![0; n];
    for _ in 0..20 {
        for (o, p) in of.iter_mut().zip(at) {
            *o = (0..middles.len()).min_by(|a, b| far(&middles[*a], p).total_cmp(&far(&middles[*b], p))).unwrap_or(0);
        }
        for (r, m) in middles.iter_mut().enumerate() {
            if of.contains(&r) {
                *m = middle(at.iter().zip(&of).filter(|(_, o)| **o == r).map(|(p, _)| p));
            }
        }
    }
    of
}

fn middle<'a, const D: usize>(all: impl Iterator<Item = &'a [f32; D]>) -> [f32; D] {
    let (sum, n) = all.fold(([0f32; D], 0usize), |(s, n), p| (std::array::from_fn(|axis| s[axis] + p[axis]), n + 1));
    sum.map(|x| x / n.max(1) as f32)
}

/// Each region with its name and its middle.
fn regions(feels: &[&Feel], places: &[Place]) -> Vec<Region> {
    let Some(usual) = Feel::middle(feels.iter().copied()) else { return Vec::new() };
    let mut taken: Vec<&str> = Vec::new();
    (0..=places.iter().map(|p| p.region).max().unwrap_or(0))
        .map(|r| {
            let mine = || places.iter().filter(move |p| p.region == r);
            let mut words = Vec::new();
            if let Some(here) = Feel::middle(feels.iter().zip(places).filter(|(_, p)| p.region == r).map(|(f, _)| *f)) {
                let mut said: Vec<(i32, i32, &'static str)> = SAID
                    .iter()
                    .filter_map(|t| TAGS.iter().position(|x| x == t).map(|i| (i32::from(here.0[i]), i32::from(here.0[i]) - i32::from(usual.0[i]), *t)))
                    // Two regions with the same name say nothing: the first keeps it.
                    .filter(|(_, _, t)| !taken.contains(t))
                    .collect();
                said.sort_by_key(|(is, more, _)| std::cmp::Reverse(is + more));
                // Nobody is left without a name, though it be of little.
                words = said.iter().enumerate().filter(|(i, (is, more, _))| *i == 0 || is + more > 12).map(|(_, (_, _, t))| *t).take(2).collect();
            }
            taken.extend(&words);
            Region { at: middle(mine().map(|p| &p.at)), deep: middle(mine().map(|p| &p.deep)), words, songs: mine().count() }
        })
        .collect()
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
                let mut s = sound(&format!("{i:03}"), "A", kinds[i % 4]);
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
        let far = |a: &Point, b: &Point| between(&a.at, &b.at).1.sqrt();
        // Of the five nearest to each point, nearly all are of its kind.
        let mut same = 0;
        for (i, p) in map.songs.iter().enumerate() {
            assert!(p.at.iter().chain(&p.deep).all(|x| (0.0..=1.0).contains(x)));
            assert!(!p.near.contains(&i) && p.near.len() == TOLD);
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
        assert!(again.songs.iter().zip(&more.songs).all(|(a, b)| (a.at, a.deep, &a.near) == (b.at, b.deep, &b.near)));
    }

    #[tokio::test]
    async fn a_map_of_little_is_still_a_map() {
        for n in 0..6 {
            let _guard = crate::env::mock::lock_and_reset();
            let map = draw::<MockEnv>(&library()[..n]).await;
            assert_eq!((map.songs.len(), map.regions.len()), (n, usize::from(n > 0)));
        }
    }

    /// Two islands far apart, as a library of two musics is, come together and every song has its room.
    #[test]
    fn islands_come_together_with_a_path_between() {
        let mut dice = Dice(7);
        let (mut at, mut of) = (Vec::new(), Vec::new());
        for i in 0..600 {
            let island = usize::from(i % 5 == 0);
            at.push([dice.unit() + 40.0 * island as f32, dice.unit() - 25.0 * island as f32]);
            of.push(island);
        }
        let (packed, gap) = pack(at, &of, None);
        let nearest = |i: usize, other: bool| {
            (0..600).filter(|j| *j != i && (of[*j] != of[i]) == other).map(|j| between(&packed[i], &packed[j]).1.sqrt()).fold(f32::MAX, f32::min)
        };
        let free = (0..600).filter(|i| nearest(*i, false) > gap * 0.5).count();
        assert!(free > 570, "nobody on top of another: {free}");
        let across = (0..600).map(|i| nearest(i, true)).fold(f32::MAX, f32::min);
        assert!((gap..gap * 3.0).contains(&across), "a path, and no sea: {across} for {gap}");
        // The heap is about as full as a disc can be.
        assert!(gap * 600f32.sqrt() > 0.7, "{gap}");
        let room = room(&packed, &vec![Vec::new(); 600], gap);
        let shown = |wide: f32| room.iter().filter(|r| **r >= wide).count();
        assert!((3..20).contains(&shown(0.3)) && shown(0.1) > 20 && shown(0.0) == 600, "{} {}", shown(0.3), shown(0.1));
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
            make(&feels);
            println!("{n} songs: neighbours {near:?}, with them the whole {:?}", started.elapsed() - near);
        }
    }
}
