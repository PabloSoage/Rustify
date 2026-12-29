//! Songs for one's own steps, and the same recording kept twice (`02` E1, G14).

use super::Sound;
use serde::Serialize;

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
/// How alike two copies are, when their tempo or their key agree too. Of 30 recordings and what 64 kbit/s made of them, 29
/// were found like this, and one pair in 11 145 of different ones, whose lengths differed.
const SAME_FEEL: f32 = 0.93;

/// Songs that are the same recording under more than one id, by how they sound: each group, the longest first.
pub fn twins(songs: &[Sound]) -> Vec<Vec<&super::Song>> {
    let mut by_length: Vec<&Sound> = songs.iter().filter(|s| !s.guessed && s.song.duration_ms > 0).collect();
    by_length.sort_by_key(|s| s.song.duration_ms);
    let mut group_of: Vec<usize> = (0..by_length.len()).collect();
    fn root(of: &mut [usize], mut i: usize) -> usize {
        while of[i] != i {
            of[i] = of[of[i]];
            i = of[i];
        }
        i
    }
    for (i, a) in by_length.iter().enumerate() {
        for (j, b) in by_length.iter().enumerate().skip(i + 1) {
            if b.song.duration_ms - a.song.duration_ms > SAME_LENGTH_MS {
                break;
            }
            let same_beat = match (a.bpm, b.bpm) {
                (Some(x), Some(y)) => [1.0, 2.0, 0.5].iter().any(|f| (x * f / y - 1.0).abs() < 0.01),
                _ => false,
            };
            if (same_beat || (a.key.is_some() && a.key == b.key)) && a.song.track_id != b.song.track_id && a.feel.like(&b.feel) >= SAME_FEEL {
                let (x, y) = (root(&mut group_of, i), root(&mut group_of, j));
                group_of[x.max(y)] = x.min(y);
            }
        }
    }
    let mut groups: std::collections::BTreeMap<usize, Vec<&super::Song>> = Default::default();
    for (i, s) in by_length.iter().enumerate() {
        groups.entry(root(&mut group_of, i)).or_default().push(&s.song);
    }
    let mut out: Vec<_> = groups.into_values().filter(|g| g.len() > 1).collect();
    out.sort_by(|a, b| b.len().cmp(&a.len()).then_with(|| a[0].track_name.cmp(&b[0].track_name)));
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::feel::Feel;
    use crate::sounds::Song;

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
    fn copies_are_found_and_other_songs_are_not() {
        let mut other = sound("another", 97.0, 200_000, 3);
        other.key = Some(5);
        let songs = [
            sound("a", 120.0, 200_000, 3), sound("a again", 120.5, 201_800, 3), sound("b", 120.0, 200_500, 11),
            sound("a, live", 120.0, 260_000, 3), other,
        ];
        let groups = twins(&songs);
        assert_eq!(groups.len(), 1);
        assert_eq!(groups[0].iter().map(|s| s.track_id.as_str()).collect::<Vec<_>>(), ["a", "a again"]);
    }
}
