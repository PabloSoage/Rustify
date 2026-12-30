// core_engine/src/metrics/memories.rs
//
// What the history remembers and its owner may not: the songs of this week in other years, and the ones
// played again and again until one day they were not.

use super::Event;
use crate::search::fold;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

const DAY_MS: i64 = 86_400_000;
/// 365.2425 days, so that no calendar is needed to be within a day of the date.
const YEAR_MS: i64 = 31_556_952_000;
/// Each way: a week around the day, or a Tuesday two years ago has two songs.
const AROUND_MS: i64 = DAY_MS * 7 / 2;
/// Played this often, a song was a favourite.
const FAVOURITE: u32 = 6;
/// Not heard for this long, it is forgotten.
const FORGOTTEN_MS: i64 = 180 * DAY_MS;
const PER_ARTIST: usize = 3;
/// The day's forgotten ones are dealt from this many.
const POOL: usize = 200;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Memories {
    pub this_week: Vec<Event>,
    /// The first year `this_week` has something of.
    pub since: i64,
    pub forgotten: Vec<Event>,
    /// This very day of other years, the latest year first.
    pub this_day: Vec<Day>,
}

/// What was heard one day, `years` ago.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Day {
    pub years: i64,
    pub songs: Vec<Event>,
}

struct Song<'a> {
    plays: u32,
    last: &'a Event,
}

/// The songs of `events` by name (one id per service and edition, one song), most played first.
fn songs<'a>(events: impl Iterator<Item = &'a Event>) -> Vec<Song<'a>> {
    let mut all: HashMap<(String, String), Song> = HashMap::new();
    for e in events.filter(|e| e.counted && !e.track_id.is_empty()) {
        let artist = e.artist_names.first().map_or("", String::as_str);
        let song = all.entry((fold(&e.track_name), fold(artist))).or_insert(Song { plays: 0, last: e });
        song.plays += 1;
        if e.started_at > song.last.started_at {
            song.last = e;
        }
    }
    let mut list: Vec<_> = all.into_values().collect();
    list.sort_by(|a, b| b.plays.cmp(&a.plays).then(b.last.started_at.cmp(&a.last.started_at)));
    list
}

pub(super) fn few_of_each<'a>(songs: impl Iterator<Item = &'a Event>, most: usize) -> Vec<Event> {
    let mut of_artist: HashMap<&str, usize> = HashMap::new();
    songs
        .filter(|e| {
            let n = of_artist.entry(e.artist_names.first().map_or("", String::as_str)).or_default();
            *n += 1;
            *n <= PER_ARTIST
        })
        .take(most)
        .cloned()
        .collect()
}

pub fn compute(events: &[Event], now: i64, most: usize) -> Memories {
    let years_ago = |e: &Event| (now - e.started_at + YEAR_MS / 2).div_euclid(YEAR_MS);
    let then = |e: &&Event| {
        let years = years_ago(e);
        years > 0 && (now - years * YEAR_MS - e.started_at).abs() <= AROUND_MS
    };
    let this_week = few_of_each(songs(events.iter().filter(then)).iter().map(|s| s.last), most);
    let oldest = events.iter().filter(then).filter(|e| e.counted).map(|e| e.started_at).min();
    let since = if this_week.is_empty() { None } else { oldest };

    let mut favourites: Vec<_> = songs(events.iter())
        .into_iter()
        .filter(|s| s.plays >= FAVOURITE && now - s.last.started_at > FORGOTTEN_MS)
        .take(POOL)
        .collect();
    // Others each day, and the same all day.
    let day = (now / DAY_MS) as u64;
    favourites.sort_by_key(|s| shuffled(&s.last.track_id, day));
    let forgotten = few_of_each(favourites.iter().map(|s| s.last), most);
    Memories { this_week, since: since.map_or(0, super::year_of), forgotten, this_day: this_day(events, now, most) }
}

/// The same day of the calendar in the years before. The 29th of February is only that of the leap years.
fn this_day(events: &[Event], now: i64, most: usize) -> Vec<Day> {
    let date = |ms: i64| crate::calendar::civil_from_days(ms.div_euclid(DAY_MS));
    let (year, month, day) = date(now);
    let mut by: std::collections::BTreeMap<i64, Vec<&Event>> = std::collections::BTreeMap::new();
    for e in events {
        let (y, m, d) = date(e.started_at);
        if y < year && (m, d) == (month, day) {
            by.entry(year - y).or_default().push(e);
        }
    }
    let days = by.into_iter().map(|(years, heard)| Day { years, songs: few_of_each(songs(heard.into_iter()).iter().map(|s| s.last), most) });
    days.filter(|d| !d.songs.is_empty()).collect()
}

/// FNV-1a: only has to look arbitrary, and be the same on every platform.
pub(super) fn shuffled(id: &str, day: u64) -> u64 {
    id.bytes().chain(day.to_le_bytes()).fold(0xcbf2_9ce4_8422_2325, |h, b| (h ^ u64::from(b)).wrapping_mul(0x0100_0000_01b3))
}

/// The songs a list holds more than once, as groups of places in it: by name and main artist, since the
/// same song has another id on the single, on the album and in each service. A remix, a live take or an
/// instrumental says so in its name, and is another song.
pub fn repeated(songs: &[(String, String)]) -> Vec<Vec<usize>> {
    let mut groups: Vec<Vec<usize>> = Vec::new();
    let mut places: HashMap<(String, String), usize> = HashMap::new();
    for (i, (name, artist)) in songs.iter().enumerate() {
        let key = (plain_name(name), fold(artist));
        if key.0.is_empty() {
            continue;
        }
        let group = *places.entry(key).or_insert_with(|| {
            groups.push(Vec::new());
            groups.len() - 1
        });
        groups[group].push(i);
    }
    groups.retain(|g| g.len() > 1);
    groups
}

/// The name without what does not make it another recording: "(feat. X)", "- Remastered 2011".
pub(super) fn plain_name(name: &str) -> String {
    let same: HashSet<&str> = ["feat", "ft", "featuring", "with", "remaster", "remastered", "explicit", "official", "audio", "video"].into();
    let mut kept = String::new();
    let mut rest = name;
    while let Some(open) = rest.find(['(', '[']) {
        kept.push_str(&rest[..open]);
        let inside = &rest[open + 1..];
        let close = inside.find([')', ']']).unwrap_or(inside.len());
        if !fold(&inside[..close]).split_whitespace().any(|w| same.contains(w)) {
            kept.push(' ');
            kept.push_str(&inside[..close]);
        }
        rest = inside.get(close + 1..).unwrap_or("");
    }
    kept.push_str(rest);
    let mut parts = kept.split(" - ");
    let mut plain = parts.next().unwrap_or("").to_string();
    for part in parts {
        if !fold(part).split_whitespace().any(|w| same.contains(w)) {
            plain.push(' ');
            plain.push_str(part);
        }
    }
    fold(&plain).split_whitespace().collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: i64 = 1_800_000_000_000;

    fn play(track: &str, artist: &str, days_ago: i64) -> Event {
        Event {
            track_id: track.into(),
            track_name: format!("song {track}"),
            artist_names: vec![artist.into()],
            started_at: NOW - days_ago * DAY_MS,
            counted: true,
            ..Event::default()
        }
    }

    fn ids(events: &[Event]) -> Vec<&str> {
        events.iter().map(|e| e.track_id.as_str()).collect()
    }

    #[test]
    fn this_week_is_the_same_days_of_other_years_and_not_this_one() {
        let events = [play("now", "a", 1), play("last year", "b", 366), play("two years", "c", 730), play("two years", "c", 729), play("spring", "d", 200)];
        let m = compute(&events, NOW, 10);
        assert_eq!(ids(&m.this_week), ["two years", "last year"]);
        assert_eq!(m.since, super::super::year_of(NOW - 730 * DAY_MS));
        assert_eq!(compute(&events[..1], NOW, 10), Memories::default());
    }

    #[test]
    fn this_day_is_the_very_date_a_year_at_a_time() {
        // NOW is the 15th of January of 2027; 2024 was a leap year.
        let events = [play("today", "a", 0), play("2026", "b", 365), play("the day before", "c", 366), play("2024", "d", 1096), play("2024 too", "e", 1096)];
        let days = compute(&events, NOW, 10).this_day;
        assert_eq!(days.iter().map(|d| (d.years, d.songs.len())).collect::<Vec<_>>(), [(1, 1), (3, 2)]);
    }

    #[test]
    fn forgotten_was_played_a_lot_and_not_lately() {
        let many = |track: &str, artist: &str, last: i64, times: i64| (0..times).map(|i| play(track, artist, last + i)).collect::<Vec<_>>();
        let events = [many("gone", "a", 300, 8), many("still played", "b", 20, 40), many("heard twice", "c", 400, 2)].concat();
        assert_eq!(ids(&compute(&events, NOW, 10).forgotten), ["gone"]);
    }

    #[test]
    fn the_forgotten_change_by_the_day_and_no_artist_fills_them() {
        let events: Vec<Event> = (0..40).flat_map(|t| (0..6).map(move |i| play(&format!("t{t}"), &format!("a{}", t / 8), 200 + i))).collect();
        let today = compute(&events, NOW, 12).forgotten;
        assert_eq!(today.len(), 12);
        assert_eq!(today, compute(&events, NOW + 1_000, 12).forgotten);
        assert_ne!(ids(&today), ids(&compute(&events, NOW + DAY_MS, 12).forgotten));
    }

    #[test]
    fn a_song_is_repeated_under_another_id_but_not_as_another_version() {
        let songs = |names: &[&str]| repeated(&names.iter().map(|n| (n.to_string(), "Artist".to_string())).collect::<Vec<_>>());
        assert_eq!(songs(&["Song", "Other", "Song (feat. Someone)", "SONG - Remastered 2011"]), [vec![0, 2, 3]]);
        assert!(songs(&["Song", "Song (Live)", "Song - Acoustic", "Song [Remix]", "Song Two"]).is_empty());
        assert!(repeated(&[("Song".into(), "A".into()), ("Song".into(), "B".into())]).is_empty());
    }
}
