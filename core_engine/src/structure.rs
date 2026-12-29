// core_engine/src/structure.rs
//
//! The parts of a song: where each starts, which of them are the same one again, and which is most likely the
//! chorus (docs `serie-6.x/04`).
//!
//! It works over bars, or anything as long: each is a vector of what sounds in it. Where what follows is unlike
//! what came before there is a border (Foote, *Automatic audio segmentation using a measure of audio novelty*,
//! 2000: a checkerboard moved along the diagonal of the self-similarity matrix). Parts alike are given the same
//! letter, and the names come from that: what is sung again and again, louder than the rest, is the chorus.

use serde::{Deserialize, Serialize};

/// Bars looked at on each side of a border.
const SIDE: usize = 4;
/// The shortest part, in bars.
const SHORTEST: usize = 4;
/// Two parts at least this alike are the same one again.
const SAME: f32 = 0.82;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Kind {
    Intro,
    Verse,
    Chorus,
    /// Heard once, towards the end.
    Bridge,
    Outro,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Part {
    pub start_ms: u32,
    pub kind: Kind,
    /// Parts with the same number are the same music.
    pub group: u8,
}

/// What sounds in one bar, and how loud it is, in decibels.
#[derive(Debug, Clone, PartialEq)]
pub struct Bar {
    pub start_ms: u32,
    pub sound: Vec<f32>,
    pub loud: f32,
}

/// Every dimension with mean 0 and spread 1 over the song, so that none decides alone; but for those that hardly
/// move, whose spread is only noise.
fn even_out(bars: &[Bar]) -> Vec<Vec<f32>> {
    let dims = bars.iter().map(|b| b.sound.len()).min().unwrap_or(0);
    let n = bars.len() as f32;
    let mut out = vec![vec![0.0; dims + 1]; bars.len()];
    for d in 0..=dims {
        let value = |b: &Bar| if d == dims { b.loud } else { b.sound[d] };
        let mean = bars.iter().map(value).sum::<f32>() / n;
        let spread = (bars.iter().map(|b| (value(b) - mean).powi(2)).sum::<f32>() / n).sqrt();
        // Loudness tells parts apart as much as several notes do.
        let weight = if d == dims { 2.0 } else { 1.0 };
        let spread = spread.max(if d == dims { 1.0 } else { 0.05 });
        for (o, b) in out.iter_mut().zip(bars) {
            o[d] = (value(b) - mean) / spread * weight;
        }
    }
    out
}

/// 1 for the same, 0 for unrelated and -1 for opposite, as a cosine; but two bars near the middle of everything are
/// alike whichever way they lean.
fn alike(a: &[f32], b: &[f32]) -> f32 {
    let (apart, size) = a.iter().zip(b).fold((0.0, 0.0), |(d, s), (x, y)| (d + (x - y).powi(2), s + x * x + y * y));
    1.0 - apart / (size + a.len() as f32 * 0.5)
}

fn mean_of(rows: &[Vec<f32>]) -> Vec<f32> {
    let mut sum = vec![0.0; rows.first().map_or(0, Vec::len)];
    for row in rows {
        sum.iter_mut().zip(row).for_each(|(s, x)| *s += x);
    }
    sum.iter_mut().for_each(|s| *s /= rows.len().max(1) as f32);
    sum
}

/// The bars where a part begins, the first included.
fn borders(rows: &[Vec<f32>]) -> Vec<usize> {
    let n = rows.len();
    let novelty: Vec<f32> = (0..n)
        .map(|i| {
            if i < SIDE || i + SIDE > n {
                return 0.0;
            }
            let block = |a: usize, b: usize| -> f32 {
                (0..SIDE).flat_map(|x| (0..SIDE).map(move |y| (x, y))).map(|(x, y)| alike(&rows[a + x], &rows[b + y])).sum::<f32>()
            };
            (block(i - SIDE, i - SIDE) + block(i, i) - 2.0 * block(i - SIDE, i)) / (SIDE * SIDE) as f32
        })
        .collect();
    let mean = novelty.iter().sum::<f32>() / n.max(1) as f32;
    let spread = (novelty.iter().map(|x| (x - mean).powi(2)).sum::<f32>() / n.max(1) as f32).sqrt();
    let mut peaks: Vec<usize> = (1..n.saturating_sub(1))
        .filter(|&i| novelty[i] > mean + spread * 0.5 && novelty[i] > 0.15 && novelty[i] >= novelty[i - 1] && novelty[i] > novelty[i + 1])
        .collect();
    // The clearest first; none nearer to another than the shortest part.
    peaks.sort_by(|a, b| novelty[*b].total_cmp(&novelty[*a]));
    let mut taken = vec![0usize];
    for p in peaks {
        if n - p >= SHORTEST && taken.iter().all(|t| t.abs_diff(p) >= SHORTEST) {
            taken.push(p);
        }
    }
    taken.sort_unstable();
    taken
}

/// The parts of a song by its bars; `starts`, when somebody already said where each begins. Empty for one too short.
pub fn parts(bars: &[Bar], starts: Option<&[u32]>) -> Vec<Part> {
    if bars.len() < SHORTEST * 2 {
        return Vec::new();
    }
    let rows = even_out(bars);
    let mut at = match starts {
        Some(starts) => {
            let mut at: Vec<usize> =
                starts.iter().map(|s| bars.partition_point(|b| b.start_ms + 40 < *s)).filter(|i| *i < bars.len()).collect();
            at.push(0);
            at.sort_unstable();
            at.dedup();
            at
        }
        None => borders(&rows),
    };
    at.push(bars.len());
    let sounds: Vec<Vec<f32>> = at.windows(2).map(|w| mean_of(&rows[w[0]..w[1]])).collect();
    let loud: Vec<f32> = at.windows(2).map(|w| bars[w[0]..w[1]].iter().map(|b| b.loud).sum::<f32>() / (w[1] - w[0]) as f32).collect();
    let long: Vec<usize> = at.windows(2).map(|w| w[1] - w[0]).collect();

    // Each part goes with the group it is most like, or starts one.
    let mut groups: Vec<Vec<usize>> = Vec::new();
    for i in 0..sounds.len() {
        let near = groups
            .iter()
            .enumerate()
            .map(|(g, of)| (g, of.iter().map(|&j| alike(&sounds[i], &sounds[j])).sum::<f32>() / of.len() as f32))
            .max_by(|a, b| a.1.total_cmp(&b.1));
        match near {
            Some((g, how)) if how >= SAME => groups[g].push(i),
            _ => groups.push(vec![i]),
        }
    }
    let group_of = |i: usize| groups.iter().position(|g| g.contains(&i)).unwrap_or(0);
    let mean = |of: &[usize]| of.iter().map(|&i| loud[i] * long[i] as f32).sum::<f32>() / of.iter().map(|&i| long[i] as f32).sum::<f32>();
    let whole = mean(&(0..sounds.len()).collect::<Vec<_>>());
    // Repeated and louder than the song is; the loudest of those. One that nothing repeats has no chorus to name.
    let chorus = (0..groups.len())
        .filter(|&g| groups[g].len() >= 2 && mean(&groups[g]) > whole)
        .max_by(|&a, &b| mean(&groups[a]).total_cmp(&mean(&groups[b])));
    let count = sounds.len();
    (0..count)
        .map(|i| {
            let group = group_of(i);
            let quiet = loud[i] < whole;
            let kind = if Some(group) == chorus {
                Kind::Chorus
            } else if i == 0 && count > 2 && long[i] <= bars.len() / 5 {
                Kind::Intro
            } else if i + 1 == count && count > 2 && quiet {
                Kind::Outro
            } else if groups[group].len() == 1 && i * 2 > count && chorus.is_some() {
                Kind::Bridge
            } else {
                Kind::Verse
            };
            Part { start_ms: bars[at[i]].start_ms, kind, group: group as u8 }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Eight bars per letter: a different sound for each, and the louder the nearer to `C`.
    fn song(form: &str) -> Vec<Bar> {
        form.chars()
            .flat_map(|c| std::iter::repeat_n(c, 8))
            .enumerate()
            .map(|(i, c)| {
                let wobble = (i * 7 % 5) as f32 * 0.02;
                let sound = (0..12).map(|d| ((c as usize * (d + 3) * 31 % 17) as f32 / 17.0) + wobble).collect();
                Bar { start_ms: i as u32 * 2_000, sound, loud: match c { 'C' => -6.0, 'V' => -12.0, _ => -20.0 } + wobble }
            })
            .collect()
    }

    #[test]
    fn the_parts_of_a_song_are_found_and_named() {
        let parts = parts(&song("IVCVCBCO"), None);
        let starts: Vec<u32> = parts.iter().map(|p| p.start_ms / 16_000).collect();
        assert_eq!(starts, (0..8).collect::<Vec<_>>(), "{parts:?}");
        use Kind::*;
        assert_eq!(parts.iter().map(|p| p.kind).collect::<Vec<_>>(), [Intro, Verse, Chorus, Verse, Chorus, Bridge, Chorus, Outro]);
        assert_eq!((parts[2].group, parts[1].group), (parts[6].group, parts[3].group));
    }

    #[test]
    fn a_border_somebody_said_is_kept() {
        let parts = parts(&song("VCVC"), Some(&[0, 16_010, 32_000, 48_000]));
        assert_eq!(parts.iter().map(|p| p.start_ms).collect::<Vec<_>>(), [0, 16_000, 32_000, 48_000]);
        assert_eq!(parts[1].kind, Kind::Chorus);
    }

    #[test]
    fn what_never_changes_is_one_part() {
        assert_eq!(parts(&song("VVV"), None).len(), 1);
        assert!(parts(&song("V")[..5], None).is_empty());
    }
}
