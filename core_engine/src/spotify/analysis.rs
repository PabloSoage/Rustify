// core_engine/src/spotify/analysis.rs
//
//! What Spotify knows a song is made of: its bars and beats, key, tempo, how many beats there are in a bar, its
//! sections, and what sounds every quarter of a second. Its own players ask `audio-attributes` for it, and it
//! answers without an account.
//!
//! It is read into an [`Insight`], the shape of what Rustify hears by itself, for a song not listened to yet: 400 KB
//! of it once, a few when kept. It is about Spotify's recording, not about the one that plays, so it is marked
//! [`Insight::told`] and nothing is mixed by it.

use serde_json::Value;

use super::client::{SpotifyClient, SpotifyResult};
use crate::env::{storage, Env};
use crate::insight::{self, Insight, WAVE};
use crate::structure::{self, Bar};

impl<E: Env> SpotifyClient<E> {
    /// What Spotify says of the song, kept once asked. `None` when it has not analysed it.
    pub async fn get_track_analysis(&self, id: &str) -> SpotifyResult<Option<Insight>> {
        if let Ok(Some(kept)) = storage::get_json::<E, Insight>(&insight::told_key(id)).await {
            return Ok(Some(kept));
        }
        let answer = self.spclient_get(&format!("/audio-attributes/v1/audio-analysis/{id}?format=json")).await?;
        let told = read(&answer);
        if let Some(told) = &told {
            // Not kept, it is asked again another time.
            let _ = storage::set_json::<E, Insight>(&insight::told_key(id), Some(told)).await;
        }
        Ok(told)
    }
}

/// `start` of each of a list, in milliseconds.
fn starts(list: &Value) -> Vec<u32> {
    list.as_array().into_iter().flatten().filter_map(|x| ms(&x["start"])).collect()
}

fn ms(seconds: &Value) -> Option<u32> {
    seconds.as_f64().filter(|s| (0.0..36_000.0).contains(s)).map(|s| (s * 1000.0).round() as u32)
}

/// A quarter of a second or so of the song in which the same sounds.
struct Moment {
    start_ms: u32,
    /// 0 to 1.
    loud: f32,
    notes: [f32; 12],
    timbre: Vec<f32>,
}

fn moments(answer: &Value) -> Vec<Moment> {
    let twelve = |x: &Value| x.as_array().map(|a| a.iter().map(|v| v.as_f64().unwrap_or(0.0) as f32).collect::<Vec<f32>>()).filter(|a| a.len() == 12);
    answer["segments"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|s| {
            Some(Moment {
                start_ms: ms(&s["start"])?,
                loud: 10f32.powf(s["loudness_max"].as_f64()? as f32 / 20.0).clamp(0.0, 1.0),
                notes: twelve(&s["pitches"])?.try_into().ok()?,
                timbre: twelve(&s["timbre"])?,
            })
        })
        .collect()
}

fn read(answer: &Value) -> Option<Insight> {
    let track = &answer["track"];
    let duration_ms = ms(&track["duration"]).filter(|d| *d > 6_000)?;
    let sure = |what: &str, least: f64| track[what].as_f64().is_some_and(|c| c >= least);
    let moments = moments(answer);
    // Spotify's 1 is what it says when it could not tell.
    let meter = track["time_signature"].as_u64().filter(|m| (2..=7).contains(m)).map(|m| m as u8);
    let (beats, bars) = (starts(&answer["beats"]), starts(&answer["bars"]));
    let bar = bars.first().map_or(0, |first| beats.partition_point(|b| b + 20 < *first).min(6)) as u8;
    let at_bar = |bars: &[u32]| -> Vec<Bar> {
        bars.iter()
            .enumerate()
            .filter_map(|(i, &start_ms)| {
                let end = bars.get(i + 1).copied().unwrap_or(duration_ms);
                let from = moments.partition_point(|m| m.start_ms < start_ms);
                let to = moments.partition_point(|m| m.start_ms < end).max(from + 1).min(moments.len());
                let inside = moments.get(from..to).filter(|m| !m.is_empty())?;
                let n = inside.len() as f32;
                let mut sound = vec![0f32; 24];
                for m in inside {
                    sound.iter_mut().zip(m.notes.iter().chain(&m.timbre)).for_each(|(s, x)| *s += x / n);
                }
                Some(Bar { start_ms, sound, loud: 20.0 * (inside.iter().map(|m| m.loud).sum::<f32>() / n + 1e-4).log10() })
            })
            .collect()
    };
    let sections = starts(&answer["sections"]);
    Some(Insight {
        duration_ms,
        bpm: track["tempo"].as_f64().filter(|t| *t > 0.0).map(|t| (t * 10.0).round() as f32 / 10.0),
        parts: structure::parts(&at_bar(&bars), (sections.len() > 1).then_some(&sections)),
        meter,
        beats,
        bar,
        bars,
        // Its mode is 1 for major, and its keys count from C as ours do.
        key: track["key"].as_u64().filter(|k| *k < 12 && sure("key_confidence", 0.15)).map(|k| k as u8 + if track["mode"] == 0 { 12 } else { 0 }),
        wave: wave(&moments, duration_ms),
        chords: insight::chords_at(&moments.iter().map(|m| (m.start_ms, m.notes, m.loud)).collect::<Vec<_>>(), duration_ms),
        starts_ms: ms(&track["end_of_fade_in"]).unwrap_or(0),
        ends_ms: ms(&track["start_of_fade_out"]).unwrap_or(duration_ms),
        sound: None,
        quality: None,
        told: true,
    })
}

fn wave(moments: &[Moment], duration_ms: u32) -> Vec<u8> {
    if moments.is_empty() {
        return Vec::new();
    }
    let levels: Vec<f32> = (0..WAVE as u64)
        .map(|i| {
            let at = |i: u64| (i * u64::from(duration_ms) / WAVE as u64) as u32;
            // What sounds when the stretch begins began before it.
            let from = moments.partition_point(|m| m.start_ms <= at(i)).saturating_sub(1);
            let to = moments.partition_point(|m| m.start_ms < at(i + 1)).max(from + 1);
            let slice = &moments[from..to.min(moments.len())];
            slice.iter().map(|m| m.loud).sum::<f32>() / slice.len().max(1) as f32
        })
        .collect();
    let top = levels.iter().copied().fold(0.0, f32::max);
    levels.iter().map(|l| if top > 0.0 { (l / top * 255.0).round() as u8 } else { 0 }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    /// A waltz at 120, a bar of C and one of A minor, in A minor.
    fn answer() -> Value {
        let every = |step: f64, n: usize| (0..n).map(|i| json!({"start": 0.5 + i as f64 * step, "duration": step, "confidence": 0.8})).collect::<Vec<_>>();
        let segments: Vec<Value> = (0..240)
            .map(|i| {
                let notes: Vec<f64> = (0..12).map(|n| if (if i / 6 % 2 == 0 { [0, 4, 7] } else { [9, 0, 4] }).contains(&n) { 1.0 } else { 0.05 }).collect();
                json!({"start": 0.5 + f64::from(i) * 0.25, "duration": 0.25, "loudness_max": if i < 120 { -20.0 } else { -6.0 }, "pitches": notes, "timbre": vec![f64::from(i / 120); 12]})
            })
            .collect();
        json!({
            "track": {"duration": 61.0, "tempo": 120.04, "time_signature": 3, "key": 9, "mode": 0, "key_confidence": 0.7, "end_of_fade_in": 0.4, "start_of_fade_out": 58.5},
            "beats": every(0.5, 120), "bars": every(1.5, 40), "sections": [{"start": 0.0}, {"start": 30.5}], "segments": segments,
        })
    }

    #[test]
    fn what_spotify_says_is_read_as_what_one_hears() {
        let told = read(&answer()).unwrap();
        assert_eq!((told.bpm, told.meter, told.key, told.bar), (Some(120.0), Some(3), Some(21), 0));
        assert_eq!((told.beats.len(), told.bars.len(), told.bars[1], told.starts_ms, told.ends_ms), (120, 40, 2_000, 400, 58_500));
        assert!(told.told && !told.is_whole());
        let chords: Vec<u8> = told.chords.iter().map(|c| c.1).filter(|c| *c != insight::NONE).take(4).collect();
        assert_eq!(chords, [0, 21, 0, 21]);
        assert_eq!((told.wave.len(), told.wave[200]), (WAVE, 255));
        assert!(told.wave[60] < 80, "{}", told.wave[60]);
        assert_eq!(told.parts.iter().map(|p| p.start_ms).collect::<Vec<_>>(), [500, 30_500]);
    }

    #[test]
    fn an_answer_with_nothing_in_it_is_no_analysis() {
        assert_eq!(read(&json!({})), None);
        assert!(read(&json!({"track": {"duration": 60.0}})).is_some_and(|t| t.beats.is_empty() && t.wave.is_empty() && t.meter.is_none()));
    }
}
