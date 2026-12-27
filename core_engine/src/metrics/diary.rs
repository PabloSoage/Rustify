// core_engine/src/metrics/diary.rs
//
// The history read three other ways: what one plays at this hour of this kind of day, what was played on
// a given day, and what a single song has been to whoever has it.

use super::memories::{few_of_each, plain_name};
use super::stats::Zone;
use super::Event;
use crate::search::fold;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

const HOUR_MS: i64 = 3_600_000;
const DAY_MS: i64 = 24 * HOUR_MS;
/// How far from the hour a play still says something of it.
const AROUND_H: f64 = 3.0;
/// A play of half a year ago counts half.
const HALF_LIFE_MS: f64 = 180.0 * DAY_MS as f64;
/// What a play on the other kind of day (a working one, a weekend) counts.
const OTHER_KIND: f64 = 0.35;
/// Plays that are taken as given, so that a song heard once, at this hour, is not the hour's own.
const DOUBT: f64 = 3.0;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Moment {
    /// 0 the night, 1 the morning, 2 the afternoon, 3 the evening.
    pub part: u8,
    pub songs: Vec<Event>,
}

fn part_of(hour: i64) -> u8 {
    match hour {
        5..=11 => 1,
        12..=18 => 2,
        19..=23 => 3,
        _ => 0,
    }
}

fn hour_of(local: i64) -> f64 {
    local.rem_euclid(DAY_MS) as f64 / HOUR_MS as f64
}

/// 1970 began on a Thursday. Friday's evening is already the weekend's.
fn weekend(local: i64) -> bool {
    match (local.div_euclid(DAY_MS) + 3).rem_euclid(7) {
        4 => hour_of(local) >= 18.0,
        5 => true,
        6 => hour_of(local) < 20.0,
        _ => false,
    }
}

/// The songs that belong to this hour: played now more than the rest of the day would explain, and not
/// only often. The song of every hour is in all the other lists already.
pub fn moment(events: &[Event], zone: &Zone, now: i64, most: usize) -> Moment {
    struct Song<'a> {
        here: f64,
        all: f64,
        last: &'a Event,
    }
    let local = now + zone.offset_at(now);
    let (hour, free) = (hour_of(local), weekend(local));
    let mut songs: HashMap<(String, String), Song> = HashMap::new();
    let playable = |e: &&Event| e.counted && !e.track_id.is_empty() && !e.track_id.starts_with("n:");
    for e in events.iter().filter(playable) {
        let then = e.started_at + zone.offset_at(e.started_at);
        let apart = (hour_of(then) - hour).abs();
        let apart = apart.min(24.0 - apart);
        let age = 0.5f64.powf((now - e.started_at).max(0) as f64 / HALF_LIFE_MS);
        let near = (1.0 - apart / AROUND_H).max(0.0) * if weekend(then) == free { 1.0 } else { OTHER_KIND };
        let artist = e.artist_names.first().map_or("", String::as_str);
        let song = songs.entry((fold(&e.track_name), fold(artist))).or_insert(Song { here: 0.0, all: 0.0, last: e });
        song.here += near * age;
        song.all += age;
        if e.started_at > song.last.started_at {
            song.last = e;
        }
    }
    let mut found: Vec<(f64, &Event)> =
        songs.into_values().filter(|s| s.here > 0.0).map(|s| (s.here * s.here / (s.all + DOUBT), s.last)).collect();
    found.sort_by(|a, b| b.0.total_cmp(&a.0).then(b.1.started_at.cmp(&a.1.started_at)).then(a.1.track_id.cmp(&b.1.track_id)));
    Moment { part: part_of(hour as i64), songs: few_of_each(found.into_iter().map(|(_, e)| e), most) }
}

/// Everything played on `day` (days since 1970 where the device is), as it was played.
pub fn day(events: &[Event], zone: &Zone, day: i64) -> Vec<Event> {
    let mut of_day: Vec<Event> =
        events.iter().filter(|e| (e.started_at + zone.offset_at(e.started_at)).div_euclid(DAY_MS) == day).cloned().collect();
    of_day.sort_by_key(|e| e.started_at);
    of_day
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Story {
    pub plays: u32,
    pub listened_ms: i64,
    pub first: i64,
    pub last: i64,
    /// Its place among all the songs by plays, from 1; 0 when it was never played.
    pub place: usize,
    /// The most plays in one day, and that day (days since 1970).
    pub best_day_plays: u32,
    pub best_day: i64,
    /// The hour it is most played at.
    pub hour: u8,
    /// Plays of each year, from its first to this one.
    pub years: Vec<(i64, u32)>,
    /// How many songs of its artist have been played, this one among them.
    pub of_artist: usize,
}

/// What the history says of a song: under any id it was played with, and whatever edition.
pub fn story(events: &[Event], zone: &Zone, now: i64, name: &str, artist: &str) -> Story {
    let (name, artist) = (plain_name(name), fold(artist));
    let mut plays_of: HashMap<(String, String), u32> = HashMap::new();
    let mut of_artist: HashSet<String> = HashSet::new();
    let (mut story, mut days, mut hours, mut years) = (Story::default(), BTreeMap::<i64, u32>::new(), [0u32; 24], BTreeMap::<i64, u32>::new());
    for e in events {
        let song = (plain_name(&e.track_name), fold(e.artist_names.first().map_or("", String::as_str)));
        let same_artist = song.1 == artist;
        let this = same_artist && song.0 == name;
        if this {
            story.listened_ms += e.listened_ms;
        }
        if !e.counted {
            continue;
        }
        if same_artist {
            of_artist.insert(song.0.clone());
        }
        if this {
            let local = e.started_at + zone.offset_at(e.started_at);
            story.plays += 1;
            story.first = if story.first == 0 { e.started_at } else { story.first.min(e.started_at) };
            story.last = story.last.max(e.started_at);
            *days.entry(local.div_euclid(DAY_MS)).or_default() += 1;
            hours[hour_of(local) as usize % 24] += 1;
            *years.entry(super::year_of(local)).or_default() += 1;
        }
        *plays_of.entry(song).or_default() += 1;
    }
    if story.plays == 0 {
        return story;
    }
    story.place = 1 + plays_of.values().filter(|n| **n > story.plays).count();
    if let Some((day, plays)) = days.iter().max_by_key(|(day, plays)| (**plays, -**day)) {
        (story.best_day, story.best_day_plays) = (*day, *plays);
    }
    story.hour = (0..24).max_by_key(|h| (hours[*h], std::cmp::Reverse(*h))).unwrap_or(0) as u8;
    let first = years.keys().next().copied().unwrap_or(0);
    let last = super::year_of(now + zone.offset_at(now)).max(first);
    // A clock that was wrong once must not make a list of thousands of years.
    story.years = (first.max(last - 60)..=last).map(|y| (y, years.get(&y).copied().unwrap_or(0))).collect();
    story.of_artist = of_artist.len();
    story
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Friday 2027-01-15, 08:00 UTC.
    const NOW: i64 = 1_800_000_000_000;

    fn play(track: &str, ago_h: i64) -> Event {
        Event {
            track_id: track.into(),
            track_name: track.into(),
            artist_names: vec![format!("The {}s", &track[..1])],
            started_at: NOW - ago_h * HOUR_MS,
            listened_ms: 60_000,
            counted: true,
            ..Event::default()
        }
    }

    #[test]
    fn the_hour_has_its_own_songs() {
        // "m" on working mornings; "n" at night, more often; "x" at every hour.
        let mut events: Vec<Event> = (1..5).map(|d| play("m", d * 24)).collect();
        events.extend((1..20).map(|d| play("n", d * 24 + 10)));
        events.extend((1..40).map(|h| play("x", h * 5)));
        let zone = Zone::default();
        let found = moment(&events, &zone, NOW, 10);
        assert_eq!(found.part, 1);
        assert_eq!(found.songs[0].track_id, "m");
        assert!(found.songs.iter().all(|e| e.track_id != "n"));
        let night = moment(&events, &zone, NOW + 14 * HOUR_MS, 10);
        assert_eq!((night.part, night.songs[0].track_id.as_str()), (3, "n"));
        // The same instant in another zone is another moment.
        assert_eq!(moment(&events, &Zone(vec![(0, -6 * HOUR_MS)]), NOW, 1).part, 0);
        assert!(moment(&[], &zone, NOW, 10).songs.is_empty());
    }

    #[test]
    fn what_cannot_be_played_is_not_offered() {
        assert!(moment(&[Event { track_id: "n:a|b".into(), ..play("m", 24) }], &Zone::default(), NOW, 9).songs.is_empty());
    }

    #[test]
    fn a_day_is_the_devices_and_in_order() {
        let events = [play("b", 9), play("a", 8), play("c", 7), play("z", 40)];
        let today = NOW / DAY_MS;
        let names = |found: Vec<Event>| found.iter().map(|e| e.track_id.clone()).collect::<String>();
        assert_eq!(names(day(&events, &Zone::default(), today)), "ac");
        assert_eq!(names(day(&events, &Zone::default(), today - 1)), "b");
        assert_eq!(names(day(&events, &Zone(vec![(0, HOUR_MS)]), today)), "bac");
    }

    #[test]
    fn a_song_is_the_same_under_another_id_and_edition() {
        let mut other = play("m", 24 * 400);
        other.track_id = "ytm:1".into();
        other.track_name = "M (Remastered 2011)".into();
        let events = [play("m", 1), play("m", 2), other, play("n", 3), Event { counted: false, ..play("m", 4) }];
        let told = story(&events, &Zone::default(), NOW, "m", "the ms");
        assert_eq!((told.plays, told.place, told.best_day_plays, told.of_artist), (3, 1, 2, 1));
        assert_eq!(told.listened_ms, 4 * 60_000);
        assert_eq!(told.years, vec![(2025, 1), (2026, 0), (2027, 2)]);
        assert_eq!((told.first, told.last), (NOW - 24 * 400 * HOUR_MS, NOW - HOUR_MS));
        assert_eq!(story(&events, &Zone::default(), NOW, "nothing", "nobody"), Story::default());
    }
}
