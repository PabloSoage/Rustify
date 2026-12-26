// core_engine/src/metrics/smart.rs
//
// Playlists that make themselves: rules over what has been played, answered again each time one is opened.

use super::memories::shuffled;
use super::stats::Zone;
use super::Event;
use crate::search::fold;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

const DAY_MS: i64 = 86_400_000;

#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Order {
    #[default]
    MostPlayed,
    Recent,
    /// The longest without being played first.
    Oldest,
    /// First heard last: what is new to you.
    Newest,
    Shuffled,
}

/// Every rule that is not 0 or empty has to hold.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Rules {
    pub min_plays: u32,
    pub max_plays: u32,
    /// Played in the last so many days.
    pub played_within: i64,
    /// Not played in the last so many days.
    pub not_played_for: i64,
    /// First heard in the last so many days.
    pub found_within: i64,
    /// Any of these words, by comma, in the artist's name.
    pub artists: String,
    pub longest_min: i64,
    pub shortest_min: i64,
    pub liked_only: bool,
    /// Left out when it is mostly skipped: heard to the end under one time in three.
    pub no_skipped: bool,
    pub order: Order,
    pub most: usize,
}

struct Song<'a> {
    plays: u32,
    starts: u32,
    finished: u32,
    first: i64,
    last: &'a Event,
}

pub fn songs(events: &[Event], rules: &Rules, liked: &HashSet<String>, now: i64) -> Vec<Event> {
    let mut all: HashMap<(String, String), Song> = HashMap::new();
    // Under each id it was played with: liking one of them is liking the song.
    let mut is_liked: HashSet<(String, String)> = HashSet::new();
    for e in events.iter().filter(|e| !e.track_id.is_empty()) {
        let key = (fold(&e.track_name), fold(e.artist_names.first().map_or("", String::as_str)));
        if liked.contains(&e.track_id) {
            is_liked.insert(key.clone());
        }
        let song = all.entry(key).or_insert(Song { plays: 0, starts: 0, finished: 0, first: e.started_at, last: e });
        song.plays += u32::from(e.counted);
        song.starts += 1;
        song.finished += u32::from(e.completed);
        song.first = song.first.min(e.started_at);
        if e.started_at > song.last.started_at {
            song.last = e;
        }
    }
    let artists: Vec<String> = rules.artists.split(',').map(|a| fold(a.trim())).filter(|a| !a.is_empty()).collect();
    let since = |days: i64| now - days * DAY_MS;
    let mut found: Vec<Song> = all
        .into_iter()
        .filter(|(key, s)| {
            let of_artist = || s.last.artist_names.iter().map(|n| fold(n)).any(|n| artists.iter().any(|a| n.contains(a)));
            s.plays > 0
                && s.plays >= rules.min_plays
                && (rules.max_plays == 0 || s.plays <= rules.max_plays)
                && (rules.played_within == 0 || s.last.started_at >= since(rules.played_within))
                && (rules.not_played_for == 0 || s.last.started_at < since(rules.not_played_for))
                && (rules.found_within == 0 || s.first >= since(rules.found_within))
                && (rules.longest_min == 0 || s.last.duration_ms <= rules.longest_min * 60_000)
                && (rules.shortest_min == 0 || s.last.duration_ms >= rules.shortest_min * 60_000)
                && (!rules.no_skipped || s.finished * 3 >= s.starts)
                && (!rules.liked_only || is_liked.contains(key))
                && (artists.is_empty() || of_artist())
        })
        .map(|(_, s)| s)
        .collect();
    let day = (now / DAY_MS) as u64;
    found.sort_by_key(|s| {
        let first = match rules.order {
            Order::MostPlayed => -i64::from(s.plays),
            Order::Recent => -s.last.started_at,
            Order::Oldest => s.last.started_at,
            Order::Newest => -s.first,
            Order::Shuffled => (shuffled(&s.last.track_id, day) >> 1) as i64,
        };
        (first, -s.last.started_at, &s.last.track_id)
    });
    let most = if rules.most == 0 { 100 } else { rules.most.min(1_000) };
    found.iter().take(most).map(|s| s.last.clone()).collect()
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Calendar {
    /// Today, in days since 1970 where the device is.
    pub today: i64,
    /// Listened on each day, oldest first and today last.
    pub minutes: Vec<i64>,
}

/// The last `days` days.
pub fn calendar(events: &[Event], zone: &Zone, now: i64, days: i64) -> Calendar {
    let day_of = |ms: i64| (ms + zone.offset_at(ms)).div_euclid(DAY_MS);
    let (today, days) = (day_of(now), days.clamp(1, 3_660));
    let mut listened: BTreeMap<i64, i64> = BTreeMap::new();
    for e in events {
        *listened.entry(day_of(e.started_at)).or_default() += e.listened_ms;
    }
    let minutes = (today - days + 1..=today).map(|d| listened.get(&d).map_or(0, |ms| (ms + 59_999) / 60_000)).collect();
    Calendar { today, minutes }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: i64 = 1_800_000_000_000;

    fn play(track: &str, days_ago: i64) -> Event {
        Event {
            track_id: track.into(),
            track_name: track.into(),
            artist_names: vec![format!("The {track}s")],
            started_at: NOW - days_ago * DAY_MS,
            listened_ms: 90_000,
            duration_ms: 180_000,
            counted: true,
            completed: true,
            ..Event::default()
        }
    }

    fn found(events: &[Event], rules: Rules) -> String {
        let liked = HashSet::from(["b".to_string()]);
        songs(events, &rules, &liked, NOW).iter().map(|e| e.track_id.as_str()).collect::<Vec<_>>().join(" ")
    }

    #[test]
    fn each_rule_leaves_out_what_does_not_hold() {
        let events = [play("a", 1), play("a", 2), play("a", 300), play("b", 100), play("b", 101), play("c", 5)];
        assert_eq!(found(&events, Rules::default()), "a b c");
        assert_eq!(found(&events, Rules { min_plays: 2, ..Rules::default() }), "a b");
        assert_eq!(found(&events, Rules { max_plays: 2, ..Rules::default() }), "b c");
        assert_eq!(found(&events, Rules { played_within: 7, ..Rules::default() }), "a c");
        assert_eq!(found(&events, Rules { not_played_for: 30, ..Rules::default() }), "b");
        assert_eq!(found(&events, Rules { found_within: 30, ..Rules::default() }), "c");
        assert_eq!(found(&events, Rules { liked_only: true, ..Rules::default() }), "b");
        assert_eq!(found(&events, Rules { artists: "nobody, THE C".into(), ..Rules::default() }), "c");
        assert_eq!(found(&events, Rules { longest_min: 2, ..Rules::default() }), "");
        assert_eq!(found(&events, Rules { shortest_min: 3, most: 1, ..Rules::default() }), "a");
    }

    #[test]
    fn the_order_is_the_one_asked_for() {
        let events = [play("a", 1), play("a", 300), play("b", 100), play("c", 5)];
        let by = |order| found(&events, Rules { order, ..Rules::default() });
        assert_eq!(by(Order::Recent), "a c b");
        assert_eq!(by(Order::Oldest), "b c a");
        assert_eq!(by(Order::Newest), "c b a");
    }

    #[test]
    fn what_is_mostly_skipped_is_left_out() {
        let skipped = Event { completed: false, ..play("s", 1) };
        let events = [skipped.clone(), skipped.clone(), skipped, play("s", 2), play("a", 3)];
        assert_eq!(found(&events, Rules { no_skipped: true, ..Rules::default() }), "a");
    }

    #[test]
    fn the_calendar_ends_today_and_has_every_day() {
        let events = [play("a", 0), play("b", 0), play("c", 2), play("d", 40)];
        assert_eq!(calendar(&events, &Zone::default(), NOW, 4), Calendar { today: NOW / DAY_MS, minutes: vec![0, 2, 0, 3] });
    }
}
