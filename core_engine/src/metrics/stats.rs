// core_engine/src/metrics/stats.rs
//
// The numbers on the Metrics screen, computed where the events are.
//
// They were computed in Kotlin over a `List<JSONObject>` of every event, which was tolerable while
// the history could not exceed 5 000 entries. Without that ceiling — the whole point of 4.0 — a real
// Extended history is a few hundred thousand objects on the UI's heap. Here it is a pass over a
// `Vec<Event>` and what crosses JNI is the summary.
//
// ## Local time without a time-zone database
//
// Hours, weekdays and days are local-time questions, and the core has no tz database. The caller
// passes its zone as a list of offset changes (`ZoneRules` on Android), and the answer is a binary
// search. That keeps DST right for the whole history instead of applying today's offset to 2016.
//
// ## One artist, one row
//
// An imported Spotify history names artists and tracks; the app's own plays carry ids. Keyed as
// given, "Björk" from the import and `7w29UYBi0qsHi5RTcv3lmA` from the app were two rows of the same
// person. Names are folded with `search::fold` and resolved to the id when any play carries one.

use super::Event;
use crate::search::fold;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

const DAY_MS: i64 = 86_400_000;
const TOP_LIMIT: usize = 50;
const RECENT_LIMIT: usize = 40;
/// How many of the top artists and albums get their own most played song: what the recap shows.
const SONG_OF_LIMIT: usize = 5;

/// A zone as the offsets it has had: `(from_ms, offset_ms)`, sorted by `from_ms`.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Zone(pub Vec<(i64, i64)>);

impl Zone {
    pub fn offset_at(&self, ms: i64) -> i64 {
        match self.0.partition_point(|(from, _)| *from <= ms) {
            0 => self.0.first().map(|(_, o)| *o).unwrap_or(0),
            i => self.0[i - 1].1,
        }
    }

    fn local(&self, ms: i64) -> i64 {
        ms.saturating_add(self.offset_at(ms))
    }

    fn local_day(&self, ms: i64) -> i64 {
        self.local(ms).div_euclid(DAY_MS)
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TopRow {
    pub key: String,
    pub name: String,
    pub subtitle: String,
    pub image_url: String,
    pub plays: u32,
    pub ms: i64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct YearPlays {
    pub year: i64,
    pub plays: u32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct Stats {
    pub total_events: usize,
    pub total_plays: u32,
    pub distinct_tracks: usize,
    pub distinct_artists: usize,
    pub distinct_albums: usize,
    pub total_ms: i64,
    pub days_listened: usize,
    pub avg_per_day_min: i64,
    pub completion_rate: u32,
    pub plays_by_hour: Vec<u32>,
    pub ms_by_hour: Vec<i64>,
    /// Monday first.
    pub plays_by_weekday: Vec<u32>,
    pub plays_by_month: Vec<u32>,
    pub plays_by_year: Vec<YearPlays>,
    pub cumulative_min: Vec<i64>,
    pub cumulative_plays: Vec<i64>,
    pub minutes_per_day: Vec<i64>,
    pub top_tracks: Vec<TopRow>,
    pub top_artists: Vec<TopRow>,
    pub top_albums: Vec<TopRow>,
    /// The most played song of each of the first [`SONG_OF_LIMIT`] of `top_artists`, in their order.
    pub top_artist_songs: Vec<TopRow>,
    /// The same for `top_albums`.
    pub top_album_songs: Vec<TopRow>,
    pub recent: Vec<Event>,
    /// Days in a row with at least one counted play, ending today (or yesterday: a streak is not
    /// broken before the day is over).
    pub current_streak_days: u32,
    pub longest_streak_days: u32,
    /// All-time play counts that crossed a milestone, per artist: the stats.fm "records".
    pub milestones: Vec<Milestone>,
    /// The same totals for the period of the same length just before `[from, to)`.
    pub previous_plays: u32,
    pub previous_ms: i64,
}


/// A tier reached by all-time plays of one artist.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Milestone {
    pub key: String,
    pub name: String,
    pub plays: u32,
    /// `bronze` (100), `silver` (250), `gold` (500) or `platinum` (1000).
    pub tier: String,
}

const TIERS: [(u32, &str); 4] = [(1000, "platinum"), (500, "gold"), (250, "silver"), (100, "bronze")];

fn tier_for(plays: u32) -> Option<&'static str> {
    TIERS.iter().find(|(min, _)| plays >= *min).map(|(_, name)| *name)
}

/// Current and longest run of consecutive local days with a counted play.
fn streaks(events: &[Event], zone: &Zone, today: i64) -> (u32, u32) {
    let days: std::collections::BTreeSet<i64> =
        events.iter().filter(|e| e.counted).map(|e| zone.local_day(e.started_at)).collect();
    let (mut longest, mut run, mut prev) = (0u32, 0u32, None::<i64>);
    for &d in &days {
        run = if prev == Some(d - 1) { run + 1 } else { 1 };
        longest = longest.max(run);
        prev = Some(d);
    }
    let current = match prev {
        Some(last) if last >= today - 1 => run,
        _ => 0,
    };
    (current, longest)
}
/// Resolves name-only artists and tracks to the id some other play carries for the same name.
struct Identities {
    artist_by_name: HashMap<String, String>,
    track_by_name: HashMap<String, String>,
}

impl Identities {
    fn of(events: &[Event]) -> Self {
        let mut ids = Identities { artist_by_name: HashMap::new(), track_by_name: HashMap::new() };
        for e in events {
            for (i, name) in e.artist_names.iter().enumerate() {
                if let Some(id) = e.artist_ids.get(i).filter(|id| !id.is_empty()) {
                    ids.artist_by_name.entry(fold(name)).or_insert_with(|| id.clone());
                }
            }
            if !e.track_id.is_empty() {
                ids.track_by_name.entry(Self::track_name_key(e)).or_insert_with(|| e.track_id.clone());
            }
        }
        ids
    }

    fn track_name_key(e: &Event) -> String {
        format!("{}|{}", fold(&e.track_name), e.artist_names.first().map(|a| fold(a)).unwrap_or_default())
    }

    fn track(&self, e: &Event) -> String {
        if !e.track_id.is_empty() {
            return e.track_id.clone();
        }
        let by_name = Self::track_name_key(e);
        self.track_by_name.get(&by_name).cloned().unwrap_or(format!("n:{by_name}"))
    }

    fn artists<'a>(&'a self, e: &'a Event) -> impl Iterator<Item = (String, &'a str)> + 'a {
        e.artist_names.iter().enumerate().map(move |(i, name)| {
            let key = match e.artist_ids.get(i).filter(|id| !id.is_empty()) {
                Some(id) => id.clone(),
                None => {
                    let folded = fold(name);
                    self.artist_by_name.get(&folded).cloned().unwrap_or(format!("n:{folded}"))
                }
            };
            (key, name.as_str())
        })
    }

    fn album(e: &Event) -> Option<String> {
        if !e.album_id.is_empty() {
            Some(e.album_id.clone())
        } else if !e.album_name.trim().is_empty() {
            Some(format!("n:{}", fold(&e.album_name)))
        } else {
            None
        }
    }
}

#[derive(Default)]
struct Acc {
    plays: u32,
    ms: i64,
    at: i64,
    name: String,
    subtitle: String,
    image_url: String,
}

impl Acc {
    fn add(&mut self, e: &Event, name: &str, subtitle: String) {
        self.plays += 1;
        self.ms += e.listened_ms;
        // The newest play names the row, so a renamed track shows its current title.
        if e.started_at >= self.at {
            self.at = e.started_at;
            self.name = name.to_string();
            self.subtitle = subtitle;
            if !e.image_url.is_empty() {
                self.image_url = e.image_url.clone();
            }
        } else if self.image_url.is_empty() {
            self.image_url = e.image_url.clone();
        }
    }
}

fn top(map: HashMap<String, Acc>, limit: usize) -> Vec<TopRow> {
    let mut rows: Vec<TopRow> = map
        .into_iter()
        .map(|(key, a)| TopRow { key, name: a.name, subtitle: a.subtitle, image_url: a.image_url, plays: a.plays, ms: a.ms })
        .collect();
    rows.sort_by(|a, b| b.plays.cmp(&a.plays).then(b.ms.cmp(&a.ms)).then(a.name.cmp(&b.name)));
    rows.truncate(limit);
    rows
}

/// Which list of the "top" tabs.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TopKind {
    Tracks,
    Artists,
    Albums,
}

/// Counted plays grouped by track, artist or album.
fn tally(counted: &[&Event], ids: &Identities, kind: TopKind) -> HashMap<String, Acc> {
    let mut map: HashMap<String, Acc> = HashMap::new();
    for e in counted {
        match kind {
            TopKind::Tracks => map.entry(ids.track(e)).or_default().add(e, &e.track_name, e.artist_names.join(", ")),
            TopKind::Artists => {
                for (key, name) in ids.artists(e) {
                    let mut no_cover = (*e).clone();
                    no_cover.image_url.clear();
                    map.entry(key).or_default().add(&no_cover, name, String::new());
                }
            }
            TopKind::Albums => {
                if let Some(key) = Identities::album(e) {
                    map.entry(key).or_default().add(e, &e.album_name, e.artist_names.join(", "));
                }
            }
        }
    }
    map
}

/// The most played song among the plays each of `rows` is about. Every row has one: it is only there
/// because something of it was played.
fn songs_of(rows: &[TopRow], counted: &[&Event], ids: &Identities, about: impl Fn(&Event, &str) -> bool) -> Vec<TopRow> {
    rows.iter()
        .take(SONG_OF_LIMIT)
        .filter_map(|row| {
            let theirs: Vec<&Event> = counted.iter().copied().filter(|e| about(e, &row.key)).collect();
            top(tally(&theirs, ids, TopKind::Tracks), 1).pop()
        })
        .collect()
}

/// The whole ranking of `[from, to)` as CSV (3.8): every row, not the screen's first 50, for a
/// spreadsheet. RFC 4180 quoting, CRLF, and a BOM so Excel reads the UTF-8 (Japanese titles).
pub fn top_csv(events: &[Event], from: i64, to: i64, kind: TopKind) -> String {
    let ids = Identities::of(events);
    let counted: Vec<&Event> =
        events.iter().filter(|e| e.counted && e.started_at >= from && e.started_at < to).collect();
    let rows = top(tally(&counted, &ids, kind), usize::MAX);
    let header = match kind {
        TopKind::Tracks => "rank,track,artists,plays,minutes,id",
        TopKind::Artists => "rank,artist,plays,minutes,id",
        TopKind::Albums => "rank,album,artists,plays,minutes,id",
    };
    let mut out = format!("\u{feff}{header}\r\n");
    for (i, r) in rows.iter().enumerate() {
        // A name-only key ("n:…") is internal; only real ids are worth a column.
        let id = if r.key.starts_with("n:") { "" } else { r.key.as_str() };
        let mut cells = vec![(i + 1).to_string(), csv_cell(&r.name)];
        if kind != TopKind::Artists {
            cells.push(csv_cell(&r.subtitle));
        }
        cells.extend([r.plays.to_string(), (r.ms / 60_000).to_string(), csv_cell(id)]);
        out.push_str(&cells.join(","));
        out.push_str("\r\n");
    }
    out
}

fn csv_cell(s: &str) -> String {
    // A leading = + - @ is a formula to a spreadsheet: a title is text, never something to run.
    let s = if s.starts_with(['=', '+', '-', '@']) { format!("'{s}") } else { s.to_string() };
    if s.contains([',', '"', '\r', '\n']) {
        format!("\"{}\"", s.replace('"', "\"\""))
    } else {
        s
    }
}

/// Statistics for `[from, to)` over `events` (oldest first, as [`super::load_all`] returns them).
/// The all-time series always cover every event, as the screen has always shown them.
pub fn compute(events: &[Event], from: i64, to: i64, zone: &Zone) -> Stats {
    let ids = Identities::of(events);
    let in_range: Vec<&Event> = events.iter().filter(|e| e.started_at >= from && e.started_at < to).collect();
    let counted: Vec<&Event> = in_range.iter().copied().filter(|e| e.counted).collect();

    let mut stats = Stats {
        total_events: events.len(),
        total_plays: counted.len() as u32,
        total_ms: in_range.iter().map(|e| e.listened_ms).sum(),
        plays_by_hour: vec![0; 24],
        ms_by_hour: vec![0; 24],
        plays_by_weekday: vec![0; 7],
        plays_by_month: vec![0; 12],
        ..Stats::default()
    };

    stats.distinct_tracks = counted.iter().map(|e| ids.track(e)).collect::<HashSet<_>>().len();
    stats.distinct_albums = counted.iter().filter_map(|e| Identities::album(e)).collect::<HashSet<_>>().len();
    stats.distinct_artists =
        counted.iter().flat_map(|e| ids.artists(e).map(|(k, _)| k)).collect::<HashSet<_>>().len();

    let days: HashSet<i64> =
        in_range.iter().filter(|e| e.listened_ms > 0).map(|e| zone.local_day(e.started_at)).collect();
    stats.days_listened = days.len();
    if !days.is_empty() {
        stats.avg_per_day_min = (stats.total_ms / 60_000) / days.len() as i64;
    }

    let mut years: BTreeMap<i64, u32> = BTreeMap::new();
    for e in &counted {
        let local = zone.local(e.started_at);
        let day = local.div_euclid(DAY_MS);
        let (year, month, _) = crate::calendar::civil_from_days(day);
        stats.plays_by_hour[(local.rem_euclid(DAY_MS) / 3_600_000) as usize] += 1;
        // 1970-01-01 was a Thursday: day 0 is index 3 with Monday as 0.
        stats.plays_by_weekday[(day + 3).rem_euclid(7) as usize] += 1;
        stats.plays_by_month[(month - 1) as usize] += 1;
        *years.entry(year).or_default() += 1;
    }
    for e in &in_range {
        let hour = (zone.local(e.started_at).rem_euclid(DAY_MS) / 3_600_000) as usize;
        stats.ms_by_hour[hour] += e.listened_ms;
    }
    stats.plays_by_year = years.into_iter().map(|(year, plays)| YearPlays { year, plays }).collect();

    let completed = counted.iter().filter(|e| e.completed).count() as u32;
    if let Some(rate) = (completed * 100).checked_div(stats.total_plays) {
        stats.completion_rate = rate;
    }

    let mut per_day: BTreeMap<i64, (i64, i64)> = BTreeMap::new();
    for e in events {
        let entry = per_day.entry(zone.local_day(e.started_at)).or_default();
        entry.0 += e.listened_ms;
        if e.counted {
            entry.1 += 1;
        }
    }
    let (mut minutes, mut plays) = (0i64, 0i64);
    for (ms, n) in per_day.values() {
        stats.minutes_per_day.push(ms / 60_000);
        minutes += ms;
        plays += n;
        stats.cumulative_min.push(minutes / 60_000);
        stats.cumulative_plays.push(plays);
    }

    stats.top_tracks = top(tally(&counted, &ids, TopKind::Tracks), TOP_LIMIT);
    stats.top_artists = top(tally(&counted, &ids, TopKind::Artists), TOP_LIMIT);
    stats.top_albums = top(tally(&counted, &ids, TopKind::Albums), TOP_LIMIT);
    stats.top_artist_songs = songs_of(&stats.top_artists, &counted, &ids, |e, key| ids.artists(e).any(|(k, _)| k == key));
    stats.top_album_songs = songs_of(&stats.top_albums, &counted, &ids, |e, key| Identities::album(e).as_deref() == Some(key));

    stats.recent = events.iter().rev().take(RECENT_LIMIT).cloned().collect();

    // Streaks: over the whole history, ending at the range's end ("today" for every range the
    // screen offers).
    let (current, longest) = streaks(events, zone, zone.local_day(to.saturating_sub(1)));
    stats.current_streak_days = current;
    stats.longest_streak_days = longest;

    // Records: all-time, whatever the range — a milestone is not undone by looking at one week.
    let mut all_time: HashMap<String, Acc> = HashMap::new();
    for e in events.iter().filter(|e| e.counted) {
        for (key, name) in ids.artists(e) {
            let mut no_cover = e.clone();
            no_cover.image_url.clear();
            all_time.entry(key).or_default().add(&no_cover, name, String::new());
        }
    }
    let mut milestones: Vec<Milestone> = all_time
        .into_iter()
        .filter_map(|(key, a)| {
            tier_for(a.plays).map(|tier| Milestone { key, name: a.name, plays: a.plays, tier: tier.into() })
        })
        .collect();
    milestones.sort_by(|a, b| b.plays.cmp(&a.plays).then(a.name.cmp(&b.name)));
    milestones.truncate(TOP_LIMIT);
    stats.milestones = milestones;

    // The period just before, of the same length, for "+12 % vs last week". Not for "all time".
    if from > 0 {
        let before = from - (to - from);
        for e in events.iter().filter(|e| e.started_at >= before && e.started_at < from) {
            stats.previous_ms += e.listened_ms;
            if e.counted {
                stats.previous_plays += 1;
            }
        }
    }
    stats
}

#[cfg(test)]
mod tests {
    use super::*;

    fn play(track: &str, artist: (&str, &str), at: i64) -> Event {
        Event {
            track_id: track.into(),
            track_name: format!("Song {track}"),
            artist_ids: if artist.0.is_empty() { vec![] } else { vec![artist.0.into()] },
            artist_names: vec![artist.1.into()],
            started_at: at,
            listened_ms: 180_000,
            counted: true,
            source: "spotify".into(),
            ..Event::default()
        }
    }

    #[test]
    fn an_imported_artist_and_the_same_artist_with_an_id_are_one_row() {
        let events = vec![play("a", ("", "Bjork"), 0), play("b", ("7w29", "Björk"), 1)];
        let stats = compute(&events, 0, i64::MAX, &Zone::default());
        assert_eq!(stats.distinct_artists, 1);
        assert_eq!(stats.top_artists[0].plays, 2);
        assert_eq!(stats.top_artists[0].key, "7w29");
    }

    #[test]
    fn each_top_artist_and_album_comes_with_its_own_most_played_song() {
        let on = |track: &str, artist, album: &str, at| Event { album_name: album.into(), ..play(track, artist, at) };
        let (x, y) = (("x", "X"), ("y", "Y"));
        // X's plays are spread over three songs, so none of them is near the top of the songs.
        let events = vec![
            on("y1", y, "Yes", 0), on("y1", y, "Yes", 1), on("y1", y, "Yes", 2),
            on("x1", x, "One", 3), on("x2", x, "Two", 4), on("x2", x, "Two", 5), on("x3", x, "Two", 6), on("x4", x, "Two", 7),
        ];
        let stats = compute(&events, 0, i64::MAX, &Zone::default());
        let keys = |rows: &[TopRow]| rows.iter().map(|r| r.key.clone()).collect::<Vec<_>>();
        assert_eq!(keys(&stats.top_artists), ["x", "y"]);
        assert_eq!(keys(&stats.top_artist_songs), ["x2", "y1"]);
        assert_eq!(stats.top_albums.iter().map(|r| r.name.as_str()).collect::<Vec<_>>(), ["Two", "Yes", "One"]);
        assert_eq!(keys(&stats.top_album_songs), ["x2", "y1", "x1"]);
    }

    #[test]
    fn hours_and_weekdays_are_local_and_follow_dst() {
        // Madrid: +1 h in winter, +2 h from 2024-03-31T01:00Z.
        let dst = crate::calendar::days_from_civil(2024, 3, 31) * DAY_MS + 3_600_000;
        let zone = Zone(vec![(i64::MIN, 3_600_000), (dst, 7_200_000)]);
        let winter = crate::calendar::days_from_civil(2024, 1, 15) * DAY_MS + 22 * 3_600_000; // Mon 22:00Z
        let summer = crate::calendar::days_from_civil(2024, 7, 15) * DAY_MS + 22 * 3_600_000; // Mon 22:00Z
        let stats = compute(&[play("a", ("x", "X"), winter), play("b", ("x", "X"), summer)], 0, i64::MAX, &zone);
        assert_eq!(stats.plays_by_hour[23], 1, "winter: 22Z is 23 local");
        assert_eq!(stats.plays_by_hour[0], 1, "summer: 22Z is 00 local, the next day");
        assert_eq!(stats.plays_by_weekday[0], 1, "Monday");
        assert_eq!(stats.plays_by_weekday[1], 1, "Tuesday");
    }

    #[test]
    fn the_range_limits_the_totals_but_not_the_all_time_series() {
        let events = vec![play("a", ("x", "X"), 0), play("b", ("x", "X"), 10 * DAY_MS)];
        let stats = compute(&events, 5 * DAY_MS, i64::MAX, &Zone::default());
        assert_eq!(stats.total_plays, 1);
        assert_eq!(stats.cumulative_plays, vec![1, 2]);
        assert_eq!(stats.total_events, 2);
    }

    #[test]
    fn an_uncounted_skip_adds_time_but_not_a_play() {
        let mut skip = play("a", ("x", "X"), 0);
        skip.counted = false;
        skip.listened_ms = 5_000;
        let stats = compute(&[skip], 0, i64::MAX, &Zone::default());
        assert_eq!((stats.total_plays, stats.total_ms), (0, 5_000));
        assert!(stats.top_tracks.is_empty());
    }

    #[test]
    fn a_streak_counts_consecutive_days_and_survives_until_the_day_is_over() {
        let day = |d: i64| d * DAY_MS + 12 * 3_600_000;
        // Days 1-3 in a row, a gap, then 6-7.
        let events: Vec<Event> = [1, 2, 3, 6, 7].iter().map(|&d| play("t", ("x", "X"), day(d))).collect();
        let stats = compute(&events, 0, day(8), &Zone::default());
        assert_eq!(stats.longest_streak_days, 3);
        // Range ends on day 8, last play day 7: still alive.
        assert_eq!(stats.current_streak_days, 2);
        let later = compute(&events, 0, day(10), &Zone::default());
        assert_eq!(later.current_streak_days, 0);
    }

    #[test]
    fn records_are_all_time_tiers_per_artist() {
        let events: Vec<Event> = (0..260).map(|i| play("t", ("a1", "Björk"), i * 1000)).collect();
        // A one-day range: the record is still there.
        let stats = compute(&events, 200_000, 260_000, &Zone::default());
        assert_eq!(stats.milestones.len(), 1);
        assert_eq!(stats.milestones[0].tier, "silver");
        assert_eq!(stats.milestones[0].plays, 260);
    }

    #[test]
    fn the_csv_has_every_row_quoted_and_no_formulas() {
        let mut events: Vec<Event> = (0..60).map(|i| play(&format!("t{i}"), ("x", "X"), i)).collect();
        let mut odd = play("q", ("y", "Earth, Wind & Fire"), 100);
        odd.track_name = "=HYPERLINK(\"a\")".into();
        events.push(odd.clone());
        events.push(odd);
        let csv = top_csv(&events, 0, i64::MAX, TopKind::Tracks);
        let lines: Vec<&str> =
            csv.trim_start_matches('\u{feff}').split("\r\n").filter(|l| !l.is_empty()).collect();
        assert_eq!(lines.len(), 62, "header + 61 tracks, past the screen's 50");
        assert_eq!(lines[1], "1,\"'=HYPERLINK(\"\"a\"\")\",\"Earth, Wind & Fire\",2,6,q");
        let artists = top_csv(&events, 0, i64::MAX, TopKind::Artists);
        assert!(artists.contains("\r\n1,X,60,180,x\r\n"), "{artists}");
    }

    #[test]
    fn the_previous_period_is_the_same_length_just_before() {
        let events = vec![play("a", ("x", "X"), 5 * DAY_MS), play("b", ("x", "X"), 15 * DAY_MS)];
        let stats = compute(&events, 10 * DAY_MS, 20 * DAY_MS, &Zone::default());
        assert_eq!((stats.total_plays, stats.previous_plays), (1, 1));
        assert_eq!(compute(&events, 0, 20 * DAY_MS, &Zone::default()).previous_plays, 0);
    }
}
