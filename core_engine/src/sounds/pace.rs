//! Songs for one's own steps, and the same recording kept twice (`02` E1, G14).

use super::{Song, Sound};
use crate::env::Env;
use crate::insight;
use serde::Serialize;
use std::collections::{BTreeMap, HashMap};

/// How far a song is sped up or slowed down to meet a step, as a part of its speed: more than this is heard.
pub const STRETCH: f32 = 0.08;

#[derive(Debug, Serialize)]
pub struct Paced<'a> {
    pub song: &'a super::Song,
    pub bpm: f32,
    /// What makes a step fall on its beat, or on every other one.
    pub speed: f32,
}

/// The speed that makes `bpm` meet `steps` a minute: a step on each beat, on every other beat, or two steps on each.
pub fn speed_for(bpm: f32, steps: f32) -> Option<f32> {
    [1.0, 2.0, 0.5]
        .into_iter()
        .map(|f| steps / (bpm * f))
        .filter(|speed| speed.is_finite() && (speed - 1.0).abs() <= STRETCH)
        .min_by(|a, b| (a - 1.0).abs().total_cmp(&(b - 1.0).abs()))
}

/// Of the songs listened to, those that meet `steps` a minute: the ones that need least changing first, in bands of two
/// per cent, and within one the liveliest.
pub fn for_steps(songs: &[Sound], steps: f32, most: usize) -> Vec<Paced<'_>> {
    let mut found: Vec<(i32, f32, Paced)> = songs
        .iter()
        .filter(|s| !s.guessed)
        .filter_map(|s| {
            let bpm = s.bpm?;
            let speed = speed_for(bpm, steps)?;
            let band = ((speed - 1.0).abs() * 50.0) as i32;
            Some((band, s.feel.energy(), Paced { song: &s.song, bpm, speed }))
        })
        .collect();
    found.sort_by(|a, b| a.0.cmp(&b.0).then(b.1.total_cmp(&a.1)));
    found.truncate(most);
    found.into_iter().map(|(_, _, p)| p).collect()
}

/// Two copies of one recording last the same but for the silence at their ends.
const SAME_LENGTH_MS: i64 = 2_500;
/// How alike in character two songs are to be looked at closer, and how alike their loudness runs when they are one. Of 104
/// whole songs and what 96 kbit/s made of them, moved and quieter, the least were 0.845 and 0.847; two different ones never
/// passed 0.74.
const SAME_FEEL: f32 = 0.84;
const SAME_WAVE: f32 = 0.8;

/// The songs that are the same recording under more than one id, by how they sound: each group, the longest first.
pub async fn twins<E: Env>() -> Vec<Vec<Song>> {
    let songs = super::all::<E>().await;
    let pairs = alike(&songs);
    let mut waves: HashMap<&str, Option<Wave>> = HashMap::new();
    for i in pairs.iter().flat_map(|(a, b)| [*a, *b]) {
        let id = songs[i].song.track_id.as_str();
        if !waves.contains_key(id) {
            waves.insert(id, insight::known::<E>(id).await.map(|k| Wave { ms: k.duration_ms as f32, loud: k.wave }).filter(|w| !w.loud.is_empty() && w.ms > 0.0));
        }
    }
    let mut group_of: Vec<usize> = (0..songs.len()).collect();
    fn root(of: &mut [usize], mut i: usize) -> usize {
        while of[i] != i {
            of[i] = of[of[i]];
            i = of[i];
        }
        i
    }
    for (a, b) in pairs {
        let wave_of = |i: usize| waves[songs[i].song.track_id.as_str()].as_ref();
        let (Some(x), Some(y)) = (wave_of(a), wave_of(b)) else { continue };
        if x.like(y) >= SAME_WAVE {
            let (x, y) = (root(&mut group_of, a), root(&mut group_of, b));
            group_of[x.max(y)] = x.min(y);
        }
    }
    let mut groups: BTreeMap<usize, Vec<Song>> = BTreeMap::new();
    for (i, s) in songs.iter().enumerate() {
        groups.entry(root(&mut group_of, i)).or_default().push(s.song.clone());
    }
    let mut out: Vec<_> = groups.into_values().filter(|g| g.len() > 1).collect();
    out.iter_mut().for_each(|g| g.sort_by_key(|s| std::cmp::Reverse(s.duration_ms)));
    out.sort_by(|a, b| b.len().cmp(&a.len()).then_with(|| a[0].track_name.cmp(&b[0].track_name)));
    out
}

/// The pairs worth a closer look: as long as each other and of the same character.
fn alike(songs: &[Sound]) -> Vec<(usize, usize)> {
    let mut by_length: Vec<usize> = (0..songs.len()).filter(|i| !songs[*i].guessed && songs[*i].song.duration_ms > 0).collect();
    by_length.sort_by_key(|i| songs[*i].song.duration_ms);
    let mut out = Vec::new();
    for (n, i) in by_length.iter().enumerate() {
        let a = &songs[*i];
        out.extend(
            by_length[n + 1..]
                .iter()
                .take_while(|j| songs[**j].song.duration_ms - a.song.duration_ms <= SAME_LENGTH_MS)
                .filter(|j| a.song.track_id != songs[**j].song.track_id && a.feel.like(&songs[**j].feel) >= SAME_FEEL)
                .map(|j| (*i, *j)),
        );
    }
    out
}

/// How loud a song is all along it ([`insight::Insight::wave`]).
struct Wave {
    ms: f32,
    loud: Vec<u8>,
}

impl Wave {
    fn at(&self, ms: f32) -> f32 {
        let i = ms / self.ms * self.loud.len() as f32 - 0.5;
        let of = |i: f32| if i < 0.0 { 0.0 } else { self.loud.get(i as usize).copied().map_or(0.0, f32::from) };
        let (before, past) = (i.floor(), i - i.floor());
        of(before) * (1.0 - past) + of(before + 1.0) * past
    }

    /// How much the two rise and fall together, with one moved up to [`SAME_LENGTH_MS`]. Not at the ends: most songs start and
    /// finish in silence.
    fn like(&self, other: &Wave) -> f32 {
        let long = self.ms.min(other.ms);
        let steps = self.loud.len() * 2;
        let times: Vec<f32> = (steps / 20..steps - steps / 20).map(|k| (k as f32 + 0.5) * long / steps as f32).collect();
        let mine: Vec<f32> = times.iter().map(|t| self.at(*t)).collect();
        let most = SAME_LENGTH_MS / 50;
        (-most..=most)
            .map(|lag| together(&mine, &times.iter().map(|t| other.at(t + lag as f32 * 50.0)).collect::<Vec<_>>()))
            .fold(-1.0, f32::max)
    }
}

/// The correlation of two series.
fn together(a: &[f32], b: &[f32]) -> f32 {
    let n = a.len().max(1) as f32;
    let (ma, mb) = (a.iter().sum::<f32>() / n, b.iter().sum::<f32>() / n);
    let (mut ab, mut aa, mut bb) = (0.0, 0.0, 0.0);
    for (x, y) in a.iter().zip(b) {
        let (x, y) = (x - ma, y - mb);
        ab += x * y;
        aa += x * x;
        bb += y * y;
    }
    ab / (aa * bb).sqrt().max(1.0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::feel::Feel;

    fn sound(id: &str, bpm: f32, ms: i64, feel: i8) -> Sound {
        let mut f = Feel([10; 100]);
        for (i, x) in f.0.iter_mut().enumerate() {
            *x = ((i as i32 * i32::from(feel)) % 97 - 48) as i8;
        }
        Sound {
            song: Song { track_id: id.into(), track_name: id.into(), duration_ms: ms, ..Default::default() },
            feel: f,
            bpm: Some(bpm),
            key: Some(3),
            guessed: false,
        }
    }

    #[test]
    fn a_step_falls_on_the_beat_or_every_other_one() {
        assert_eq!(speed_for(160.0, 160.0), Some(1.0));
        assert_eq!(speed_for(80.0, 160.0), Some(1.0));
        assert!((speed_for(172.0, 165.0).unwrap() - 0.959).abs() < 0.001);
        assert_eq!(speed_for(120.0, 160.0), None);
        assert_eq!(speed_for(0.0, 160.0), None);
    }

    #[test]
    fn the_songs_that_need_least_changing_come_first() {
        let songs = [sound("far", 150.0, 1, 3), sound("exact", 160.0, 1, 5), sound("half", 80.5, 1, 7), sound("no", 120.0, 1, 9)];
        let ids: Vec<_> = for_steps(&songs, 160.0, 10).iter().map(|p| p.song.track_id.clone()).collect();
        assert_eq!(ids.len(), 3);
        assert_eq!(ids[2], "far");
    }

    #[test]
    fn copies_are_looked_at_closer_and_other_songs_are_not() {
        let mut other = sound("another", 97.0, 200_000, 3);
        other.key = Some(5);
        let songs = [
            sound("a", 120.0, 200_000, 3), sound("a again", 120.5, 201_800, 3), sound("b", 120.0, 200_500, 11),
            sound("a, live", 120.0, 260_000, 3), other,
        ];
        assert_eq!(alike(&songs), [(0, 4), (0, 1), (4, 1)]);
    }

    #[test]
    fn a_copy_moved_and_quieter_runs_as_the_first_and_another_song_does_not() {
        let song = |seed: u32, ms: f32, moved: f32, gain: f32| {
            let loud = (0..240).map(|i| {
                let t = (i as f32 + 0.5) / 240.0 * ms - moved;
                if t < 0.0 { 0 } else { ((((t / 8_000.0) as u32 + 1).wrapping_mul(seed) >> 7) % 200) as u8 }
            });
            Wave { ms, loud: loud.map(|x| (f32::from(x) * gain) as u8).collect() }
        };
        let one = song(2_654_435_761, 200_000.0, 0.0, 1.0);
        assert!(one.like(&song(2_654_435_761, 201_500.0, 1_500.0, 0.7)) > SAME_WAVE);
        assert!(one.like(&song(1_597_334_677, 200_000.0, 0.0, 1.0)) < SAME_WAVE);
    }
}
