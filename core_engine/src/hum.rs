// core_engine/src/hum.rs
//
//! The song somebody hums, among those whose voice was taken out once: that is what has a melody written down. Hummed in any
//! key, faster or slower, from any point of it.

use serde::Serialize;

use crate::cores;
use crate::env::Env;
use crate::voice::{singing, Singing};

/// A note each so long is enough to know a melody by, and there is a fourth of the work.
const STEP_MS: usize = 200;
/// Less than this of a melody is any song's.
const LEAST: usize = 3_000 / STEP_MS;

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Hummed {
    pub track_id: String,
    /// 0 to 1.
    pub like: f32,
    /// Where in the song.
    pub at_ms: u32,
}

/// The note of each step in semitones, and which step it was: where nobody sings is not there.
fn melody(notes: &[u16], step_ms: usize) -> Vec<(f32, u32)> {
    let by = (STEP_MS / step_ms.max(1)).max(1);
    notes
        .chunks(by)
        .enumerate()
        .filter_map(|(i, some)| {
            let mut sung: Vec<u16> = some.iter().copied().filter(|n| *n > 0).collect();
            sung.sort_unstable();
            (sung.len() * 2 > some.len()).then(|| (f32::from(sung[sung.len() / 2]) / 100.0, i as u32))
        })
        .collect()
}

/// How far `hum` is from the stretch of `song` it is most like, in semitones a note, and where that begins: the octave does
/// not count, and one of the two may go up to twice as fast.
fn nearest(hum: &[(f32, u32)], song: &[(f32, u32)]) -> Option<(f32, u32)> {
    if song.len() < hum.len() / 2 {
        return None;
    }
    let mut best: Option<(f32, u32)> = None;
    for shift in 0..24 {
        let shift = shift as f32 / 2.0;
        let cost = |h: f32, s: f32| ((h + shift - s + 6.0).rem_euclid(12.0) - 6.0).abs().min(3.0);
        // What it costs to have come here, and where it began. Two rows back for whoever goes twice as fast.
        let start: Vec<(f32, u32)> = song.iter().map(|(s, at)| (cost(hum[0].0, *s), *at)).collect();
        let (mut before, mut last) = (vec![(f32::INFINITY, 0); song.len()], start);
        for (h, _) in &hum[1..] {
            let mut now = vec![(f32::INFINITY, 0); song.len()];
            for j in 1..song.len() {
                let mut from = last[j - 1];
                if j > 1 && last[j - 2].0 + 0.3 < from.0 {
                    from = (last[j - 2].0 + 0.3, last[j - 2].1);
                }
                if before[j - 1].0 + 0.3 < from.0 {
                    from = (before[j - 1].0 + 0.3, before[j - 1].1);
                }
                now[j] = (from.0 + cost(*h, song[j].0), from.1);
            }
            before = std::mem::replace(&mut last, now);
        }
        for end in last {
            if best.is_none_or(|b| end.0 < b.0) {
                best = Some(end);
            }
        }
    }
    best.filter(|b| b.0.is_finite()).map(|(cost, at)| (cost / hum.len() as f32, at))
}

/// Those of `songs` most like what was hummed, best first. `notes` as [`Singing::notes`], one every `step_ms`.
pub async fn find<E: Env>(notes: &[u16], step_ms: usize, songs: Vec<String>, most: usize) -> Vec<Hummed> {
    let hum = melody(notes, step_ms);
    if hum.len() < LEAST {
        return Vec::new();
    }
    let mut known: Vec<(String, Singing)> = Vec::new();
    for id in songs {
        if let Some(sung) = singing::<E>(&id).await.filter(|s| !s.notes.is_empty()) {
            known.push((id, sung));
        }
    }
    let mut found: Vec<Hummed> = cores::each(&known, cores::to_spare(), |(id, sung)| {
        let step = if sung.step_ms == 0 { crate::voice::LEVEL_MS } else { sung.step_ms as usize };
        let (off, at) = nearest(&hum, &melody(&sung.notes, step))?;
        Some(Hummed { track_id: id.clone(), like: (1.0 - off / 1.5).clamp(0.0, 1.0), at_ms: at * STEP_MS as u32 })
    })
    .into_iter()
    .flatten()
    .collect();
    found.sort_by(|a, b| b.like.total_cmp(&a.like));
    found.truncate(most);
    found
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Each note held for so many steps of 50 ms.
    fn sung(notes: &[u16], steps: usize) -> Vec<u16> {
        notes.iter().flat_map(|n| std::iter::repeat_n(*n * 100, steps)).collect()
    }

    #[test]
    fn a_melody_is_known_in_another_key_and_faster() {
        let tune = [60, 62, 64, 65, 67, 67, 69, 69, 67, 65, 64, 62, 60, 64, 62, 60];
        let other = [60, 60, 63, 63, 58, 58, 61, 61, 56, 60, 63, 58, 61, 56, 60, 60];
        let mut song = sung(&other[..8], 10);
        song.extend(vec![0; 40]);
        song.extend(sung(&tune, 10));
        let hum: Vec<u16> = sung(&tune, 7).iter().map(|n| n + 500).collect();
        let hum = melody(&hum, 50);
        let (off, at) = nearest(&hum, &melody(&song, 50)).unwrap();
        let (wrong, _) = nearest(&hum, &melody(&sung(&other, 20), 50)).unwrap();
        assert!(off < 0.5 && wrong > off * 1.8, "{off} {wrong}");
        assert!((5_000..7_500).contains(&(at * STEP_MS as u32)), "{at}");
    }
}
