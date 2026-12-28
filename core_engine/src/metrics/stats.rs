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
use std::borrow::Cow;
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

/// Current and longest run of consecutive days, over the days with a counted play in order.
fn streaks(days: impl Iterator<Item = i64>, today: i64) -> (u32, u32) {
    let (mut longest, mut run, mut prev) = (0u32, 0u32, None::<i64>);
    for d in days {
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

/// A string as a small number: equal strings, equal numbers. A history repeats the same few thousand
/// names a hundred thousand times over; everything below counts numbers and spells each name once.
#[derive(Default)]
struct Interner<'a> {
    numbers: HashMap<Cow<'a, str>, u32>,
    texts: Vec<Cow<'a, str>>,
}

impl<'a> Interner<'a> {
    fn number(&mut self, text: Cow<'a, str>) -> u32 {
        if let Some(n) = self.numbers.get(&text) {
            return *n;
        }
        let n = self.texts.len() as u32;
        self.texts.push(text.clone());
        self.numbers.insert(text, n);
        n
    }
}

/// Names as the number of their folded form, each spelling folded once.
#[derive(Default)]
struct Folds<'a> {
    seen: HashMap<&'a str, u32>,
    folded: Interner<'a>,
}

impl<'a> Folds<'a> {
    fn of(&mut self, name: &'a str) -> u32 {
        if let Some(n) = self.seen.get(name) {
            return *n;
        }
        let n = self.folded.number(Cow::Owned(fold(name)));
        self.seen.insert(name, n);
        n
    }

    fn text(&self, n: u32) -> &str {
        &self.folded.texts[n as usize]
    }
}

const NO_ALBUM: u32 = u32::MAX;

/// Which track, artists and album each event is, as numbers into the three lists of keys. Name-only
/// artists and tracks resolve to the id some other play carries for the same name.
struct Identities<'a> {
    tracks: Vec<u32>,
    /// The artists of event `i` are `artists[artists_from[i]..artists_from[i + 1]]`, as its names are.
    artists: Vec<u32>,
    artists_from: Vec<u32>,
    albums: Vec<u32>,
    track_keys: Vec<Cow<'a, str>>,
    artist_keys: Vec<Cow<'a, str>>,
    album_keys: Vec<Cow<'a, str>>,
}

impl<'a> Identities<'a> {
    fn of(events: &'a [Event]) -> Self {
        let mut folds = Folds::default();
        let mut artist_by_name: HashMap<u32, &'a str> = HashMap::new();
        let mut track_by_name: HashMap<(u32, u32), &'a str> = HashMap::new();
        for e in events {
            for (name, id) in e.artist_names.iter().zip(&e.artist_ids).filter(|(_, id)| !id.is_empty()) {
                let name = folds.of(name);
                artist_by_name.entry(name).or_insert(id);
            }
            if !e.track_id.is_empty() {
                let name = track_name(&mut folds, e);
                track_by_name.entry(name).or_insert(&e.track_id);
            }
        }

        let (mut tracks, mut artists, mut albums) = (Interner::default(), Interner::default(), Interner::default());
        // What a name comes to, once per name rather than once per play.
        let mut track_of: HashMap<(u32, u32), u32> = HashMap::new();
        let mut artist_of: HashMap<u32, u32> = HashMap::new();
        let mut album_of: HashMap<u32, u32> = HashMap::new();
        let mut ids = Identities {
            tracks: Vec::with_capacity(events.len()),
            artists: Vec::with_capacity(events.len()),
            artists_from: Vec::with_capacity(events.len() + 1),
            albums: Vec::with_capacity(events.len()),
            track_keys: Vec::new(),
            artist_keys: Vec::new(),
            album_keys: Vec::new(),
        };
        ids.artists_from.push(0);
        for e in events {
            ids.tracks.push(if e.track_id.is_empty() {
                let name = track_name(&mut folds, e);
                *track_of.entry(name).or_insert_with(|| {
                    tracks.number(match track_by_name.get(&name) {
                        Some(id) => Cow::Borrowed(*id),
                        None => Cow::Owned(format!("n:{}|{}", folds.text(name.0), folds.text(name.1))),
                    })
                })
            } else {
                tracks.number(Cow::Borrowed(&e.track_id))
            });
            for (i, name) in e.artist_names.iter().enumerate() {
                ids.artists.push(match e.artist_ids.get(i).filter(|id| !id.is_empty()) {
                    Some(id) => artists.number(Cow::Borrowed(id)),
                    None => {
                        let name = folds.of(name);
                        *artist_of.entry(name).or_insert_with(|| {
                            artists.number(match artist_by_name.get(&name) {
                                Some(id) => Cow::Borrowed(*id),
                                None => Cow::Owned(format!("n:{}", folds.text(name))),
                            })
                        })
                    }
                });
            }
            ids.artists_from.push(ids.artists.len() as u32);
            ids.albums.push(if !e.album_id.is_empty() {
                albums.number(Cow::Borrowed(&e.album_id))
            } else if !e.album_name.trim().is_empty() {
                let name = folds.of(&e.album_name);
                *album_of.entry(name).or_insert_with(|| albums.number(Cow::Owned(format!("n:{}", folds.text(name)))))
            } else {
                NO_ALBUM
            });
        }
        ids.track_keys = tracks.texts;
        ids.artist_keys = artists.texts;
        ids.album_keys = albums.texts;
        ids
    }

    fn artists(&self, event: usize) -> &[u32] {
        &self.artists[self.artists_from[event] as usize..self.artists_from[event + 1] as usize]
    }

    fn keys(&self, kind: TopKind) -> &[Cow<'a, str>] {
        match kind {
            TopKind::Tracks => &self.track_keys,
            TopKind::Artists => &self.artist_keys,
            TopKind::Albums => &self.album_keys,
        }
    }
}

/// A track's name and its first artist's, folded.
fn track_name<'a>(folds: &mut Folds<'a>, e: &'a Event) -> (u32, u32) {
    (folds.of(&e.track_name), folds.of(e.artist_names.first().map_or("", String::as_str)))
}

/// The plays of one track, artist or album.
#[derive(Clone, Copy, Default)]
struct Acc<'a> {
    plays: u32,
    ms: i64,
    at: i64,
    name: &'a str,
    newest: Option<&'a Event>,
    image_url: &'a str,
}

impl<'a> Acc<'a> {
    fn add(&mut self, e: &'a Event, name: &'a str) {
        self.plays += 1;
        self.ms += e.listened_ms;
        // The newest play names the row, so a renamed track shows its current title.
        let newest = e.started_at >= self.at;
        if newest {
            self.at = e.started_at;
            self.name = name;
            self.newest = Some(e);
        }
        if (newest && !e.image_url.is_empty()) || self.image_url.is_empty() {
            self.image_url = &e.image_url;
        }
    }

    fn row(&self, key: &str, kind: TopKind) -> TopRow {
        // An artist's row has no cover: a play's is its album's.
        let (subtitle, image_url) = match kind {
            TopKind::Artists => (String::new(), String::new()),
            _ => (self.newest.map(|e| e.artist_names.join(", ")).unwrap_or_default(), self.image_url.to_string()),
        };
        TopRow { key: key.to_string(), name: self.name.to_string(), subtitle, image_url, plays: self.plays, ms: self.ms }
    }
}

/// Which list of the "top" tabs.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TopKind {
    Tracks,
    Artists,
    Albums,
}

/// The plays of `counted` (indexes into `events`) for each key of `kind`; the ones without any stay
/// at zero.
fn tally<'a>(events: &'a [Event], counted: &[usize], ids: &Identities, kind: TopKind) -> Vec<Acc<'a>> {
    let mut accs = vec![Acc::default(); ids.keys(kind).len()];
    for &i in counted {
        let e = &events[i];
        match kind {
            TopKind::Tracks => accs[ids.tracks[i] as usize].add(e, &e.track_name),
            TopKind::Artists => {
                for (&artist, name) in ids.artists(i).iter().zip(&e.artist_names) {
                    accs[artist as usize].add(e, name);
                }
            }
            TopKind::Albums => {
                if ids.albums[i] != NO_ALBUM {
                    accs[ids.albums[i] as usize].add(e, &e.album_name);
                }
            }
        }
    }
    accs
}

fn played(accs: &[Acc]) -> usize {
    accs.iter().filter(|a| a.plays > 0).count()
}

/// The numbers of the most played, most first; equal ones by time, then by name.
fn most_played(accs: &[Acc], limit: usize) -> Vec<u32> {
    let order = |a: &u32, b: &u32| {
        let (x, y) = (&accs[*a as usize], &accs[*b as usize]);
        y.plays.cmp(&x.plays).then(y.ms.cmp(&x.ms)).then(x.name.cmp(y.name)).then(a.cmp(b))
    };
    let mut numbers: Vec<u32> = (0..accs.len() as u32).filter(|n| accs[*n as usize].plays > 0).collect();
    if limit < numbers.len() {
        numbers.select_nth_unstable_by(limit, order);
        numbers.truncate(limit);
    }
    numbers.sort_unstable_by(order);
    numbers
}

fn rows(accs: &[Acc], numbers: &[u32], ids: &Identities, kind: TopKind) -> Vec<TopRow> {
    numbers.iter().map(|&n| accs[n as usize].row(&ids.keys(kind)[n as usize], kind)).collect()
}

/// The most played song of each of the first [`SONG_OF_LIMIT`] artists or albums in `numbers`. Every
/// one has a song: it is only there because something of it was played.
fn songs_of(events: &[Event], counted: &[usize], ids: &Identities, numbers: &[u32], kind: TopKind) -> Vec<TopRow> {
    let wanted = &numbers[..numbers.len().min(SONG_OF_LIMIT)];
    let mut songs: Vec<HashMap<u32, Acc>> = vec![HashMap::new(); wanted.len()];
    for &i in counted {
        let about: &[u32] = if kind == TopKind::Albums { std::slice::from_ref(&ids.albums[i]) } else { ids.artists(i) };
        for (slot, number) in wanted.iter().enumerate() {
            if about.contains(number) {
                songs[slot].entry(ids.tracks[i]).or_default().add(&events[i], &events[i].track_name);
            }
        }
    }
    songs
        .iter()
        .filter_map(|songs| {
            let (track, acc) = songs.iter().min_by(|(m, a), (n, b)| {
                b.plays.cmp(&a.plays).then(b.ms.cmp(&a.ms)).then(a.name.cmp(b.name)).then(m.cmp(n))
            })?;
            Some(acc.row(&ids.track_keys[*track as usize], TopKind::Tracks))
        })
        .collect()
}

/// The whole ranking of `[from, to)` as CSV (3.8): every row, not the screen's first 50, for a
/// spreadsheet. RFC 4180 quoting, CRLF, and a BOM so Excel reads the UTF-8 (Japanese titles).
pub fn top_csv(events: &[Event], from: i64, to: i64, kind: TopKind) -> String {
    let ids = Identities::of(events);
    let counted: Vec<usize> =
        (0..events.len()).filter(|&i| events[i].counted && events[i].started_at >= from && events[i].started_at < to).collect();
    let accs = tally(events, &counted, &ids, kind);
    let rows = rows(&accs, &most_played(&accs, usize::MAX), &ids, kind);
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
    let in_range = |e: &Event| e.started_at >= from && e.started_at < to;
    let mut stats = Stats {
        total_events: events.len(),
        plays_by_hour: vec![0; 24],
        ms_by_hour: vec![0; 24],
        plays_by_weekday: vec![0; 7],
        plays_by_month: vec![0; 12],
        ..Stats::default()
    };

    // One pass over the plays. A day's totals are kept while the plays stay on it, which is nearly
    // always, and only then looked up.
    let mut per_day: BTreeMap<i64, (i64, i64)> = BTreeMap::new();
    let mut current = (i64::MIN, 0i64, 0i64);
    let mut close = |(day, ms, plays): (i64, i64, i64)| {
        if day != i64::MIN {
            let entry = per_day.entry(day).or_default();
            entry.0 += ms;
            entry.1 += plays;
        }
    };
    let mut days = HashSet::new();
    let mut timed_days = HashSet::new();
    let mut years: BTreeMap<i64, u32> = BTreeMap::new();
    let (mut counted, mut all_counted, mut completed) = (Vec::new(), Vec::new(), 0u32);
    for (i, e) in events.iter().enumerate() {
        let local = zone.local(e.started_at);
        let day = local.div_euclid(DAY_MS);
        if day != current.0 {
            close(current);
            current = (day, 0, 0);
        }
        current.1 += e.listened_ms;
        if e.counted {
            current.2 += 1;
            all_counted.push(i);
        }
        if !in_range(e) {
            continue;
        }
        // YouTube Music's history tells the day of a play and not its hour.
        let hour = (e.origin.as_deref() != Some(super::ORIGIN_YTM_HISTORY)).then_some((local.rem_euclid(DAY_MS) / 3_600_000) as usize);
        stats.total_ms += e.listened_ms;
        if let Some(hour) = hour {
            stats.ms_by_hour[hour] += e.listened_ms;
        }
        if e.listened_ms > 0 {
            days.insert(day);
            timed_days.insert(day);
        } else if e.counted {
            days.insert(day);
        }
        if e.counted {
            counted.push(i);
            completed += u32::from(e.completed);
            let (year, month, _) = crate::calendar::civil_from_days(day);
            if let Some(hour) = hour {
                stats.plays_by_hour[hour] += 1;
            }
            // 1970-01-01 was a Thursday: day 0 is index 3 with Monday as 0.
            stats.plays_by_weekday[(day + 3).rem_euclid(7) as usize] += 1;
            stats.plays_by_month[(month - 1) as usize] += 1;
            *years.entry(year).or_default() += 1;
        }
    }
    close(current);

    stats.total_plays = counted.len() as u32;
    stats.days_listened = days.len();
    let avg_divisor = if !timed_days.is_empty() { timed_days.len() } else { days.len() };
    if avg_divisor > 0 {
        stats.avg_per_day_min = (stats.total_ms / 60_000) / avg_divisor as i64;
    }
    stats.plays_by_year = years.into_iter().map(|(year, plays)| YearPlays { year, plays }).collect();
    if let Some(rate) = (completed * 100).checked_div(stats.total_plays) {
        stats.completion_rate = rate;
    }
    let (mut minutes, mut plays) = (0i64, 0i64);
    for (ms, n) in per_day.values() {
        stats.minutes_per_day.push(ms / 60_000);
        minutes += ms;
        plays += n;
        stats.cumulative_min.push(minutes / 60_000);
        stats.cumulative_plays.push(plays);
    }

    let tracks = tally(events, &counted, &ids, TopKind::Tracks);
    let artists = tally(events, &counted, &ids, TopKind::Artists);
    let albums = tally(events, &counted, &ids, TopKind::Albums);
    stats.distinct_tracks = played(&tracks);
    stats.distinct_artists = played(&artists);
    stats.distinct_albums = played(&albums);
    let (top_artists, top_albums) = (most_played(&artists, TOP_LIMIT), most_played(&albums, TOP_LIMIT));
    stats.top_tracks = rows(&tracks, &most_played(&tracks, TOP_LIMIT), &ids, TopKind::Tracks);
    stats.top_artists = rows(&artists, &top_artists, &ids, TopKind::Artists);
    stats.top_albums = rows(&albums, &top_albums, &ids, TopKind::Albums);
    stats.top_artist_songs = songs_of(events, &counted, &ids, &top_artists, TopKind::Artists);
    stats.top_album_songs = songs_of(events, &counted, &ids, &top_albums, TopKind::Albums);

    stats.recent = events.iter().rev().take(RECENT_LIMIT).cloned().collect();

    // Streaks: over the whole history, ending at the range's end ("today" for every range the
    // screen offers).
    let with_plays = per_day.iter().filter(|(_, (_, plays))| *plays > 0).map(|(day, _)| *day);
    (stats.current_streak_days, stats.longest_streak_days) = streaks(with_plays, zone.local_day(to.saturating_sub(1)));

    // Records: all-time, whatever the range — a milestone is not undone by looking at one week.
    let all_time = if all_counted.len() == counted.len() { artists } else { tally(events, &all_counted, &ids, TopKind::Artists) };
    stats.milestones = most_played(&all_time, TOP_LIMIT)
        .into_iter()
        .map(|n| (&ids.artist_keys[n as usize], &all_time[n as usize]))
        .filter_map(|(key, a)| {
            tier_for(a.plays).map(|tier| Milestone { key: key.to_string(), name: a.name.to_string(), plays: a.plays, tier: tier.into() })
        })
        .collect();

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

    #[test]
    fn takeout_plays_without_duration_count_days_without_diluting_timed_avg() {
        let takeout_play = Event {
            track_id: "ytm:abc123".into(),
            track_name: "Joga".into(),
            artist_ids: vec!["UC1".into()],
            artist_names: vec!["Björk".into()],
            started_at: 2 * DAY_MS,
            listened_ms: 0,
            counted: true,
            source: "ytm".into(),
            origin: Some(super::super::ORIGIN_YTM_TAKEOUT.into()),
            ..Event::default()
        };
        let timed_play = Event {
            listened_ms: 600_000,
            ..play("sp1", ("a1", "Artist"), 3 * DAY_MS)
        };
        let stats = compute(&[takeout_play, timed_play], 0, 5 * DAY_MS, &Zone::default());
        assert_eq!(stats.total_plays, 2);
        assert_eq!(stats.days_listened, 2);
        assert_eq!(stats.avg_per_day_min, 10);
        assert_eq!(stats.longest_streak_days, 2);
    }
}
