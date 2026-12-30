// core_engine/src/metrics/mod.rs
//
// The listening history: every play, kept, in segments that only grow.
//
// It lived in Kotlin as one `metrics.json`, rewritten whole on every play and cut to the last 5 000
// entries — also after an import. That cut is the reason this module exists. An Extended Streaming
// History from Spotify is tens or hundreds of thousands of plays: it was imported, reported as
// "added N", and reduced to 5 000. And because the cut went by insertion order rather than by date,
// an import appended *behind* the app's own plays and kept the tail of the import — so importing an
// old history deleted the most recent listening, which is the part nobody has a copy of.
//
// ## Shape on disk
//
// One key per calendar year (UTC) of `startedAt`, `metrics.<year>.jsonl`, one event per line, plus
// `metrics.years` listing the years present (storage has no "list keys"). A play is an append to
// one segment. A line that fails to parse is skipped on read — that is what a process death in the
// middle of an append leaves behind, and it must not cost the lines around it.
//
// ## Two timestamps that were wrong, and why fixing them needs care
//
// Spotify's exports say when a stream **ended**: `ts` in the Extended format and `endTime` in the
// legacy one, both UTC. The Kotlin reader stored them as `startedAt`, and read `endTime` in the
// phone's time zone. Both are corrected here — `startedAt = end − played` — and that moves every
// imported event. Re-importing a file that was imported before the fix would then duplicate all of
// it, so the deduplication also recognises events in the old interpretation; see [`ImportKeys`].

pub mod again;
pub mod diary;
pub mod genres;
pub mod origins;
pub mod memories;
pub mod recent;
pub mod smart;
pub mod stats;

use crate::env::{Env, EnvError};
use crate::links::{self, LinkTarget};
use crate::types::id::TrackId;
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

const YEARS_KEY: &str = "metrics.years";

/// A play counts towards statistics at 30 s or half the track, whichever comes first — the rule the
/// Kotlin tracker applies to the app's own plays, and the 30 s Spotify applies to its exports.
pub const COUNT_THRESHOLD_MS: i64 = 30_000;

/// Where an imported event came from. Absent on the app's own plays and on anything imported before
/// 4.0, which is exactly what lets the deduplication tell the old interpretation apart.
pub const ORIGIN_EXTENDED: &str = "spotify-extended";
pub const ORIGIN_LEGACY: &str = "spotify-legacy";
/// Read from the account's "recently played" ([`recent`]): the app never saw it play.
pub const ORIGIN_RECENT: &str = "spotify-recent";
/// Google Takeout's YouTube Music plays: when each began, and not how long it was heard.
pub const ORIGIN_YTM_TAKEOUT: &str = "ytm-takeout";
/// Read from the account's history on YouTube Music: the day of the play, and not its hour.
pub const ORIGIN_YTM_HISTORY: &str = "ytm-history";

/// One play. Field names are the ones `metrics.json` always had, so old files read unchanged.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase", default)]
pub struct Event {
    pub track_id: String,
    pub isrc: String,
    pub track_name: String,
    pub artist_ids: Vec<String>,
    pub artist_names: Vec<String>,
    pub album_id: String,
    pub album_name: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub image_url: String,
    pub duration_ms: i64,
    pub started_at: i64,
    pub listened_ms: i64,
    pub counted: bool,
    pub completed: bool,
    pub source: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub origin: Option<String>,
    /// Heard from a list that is not to count as one's taste: in the history, and in nothing made from it to suggest songs.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub apart: bool,
}

/// The plays since `from_ms` that say what somebody likes.
pub async fn load_taste<E: Env>(from_ms: i64) -> Result<Vec<Event>, EnvError> {
    let mut events = load_since::<E>(from_ms).await?;
    events.retain(|e| !e.apart);
    Ok(events)
}

impl Event {
    fn identity(&self) -> &str {
        if self.track_id.is_empty() {
            &self.track_name
        } else {
            &self.track_id
        }
    }

    fn key_at(&self, started_at: i64) -> String {
        format!("{}|{}|{}", self.identity(), started_at, self.listened_ms)
    }

    /// The key every event has had since the Kotlin tracker: identity, start, time played.
    fn key(&self) -> String {
        self.key_at(self.started_at)
    }

    /// An import made before 4.0: from Spotify, with nothing but what the export carried.
    fn is_pre_4_import(&self) -> bool {
        self.origin.is_none()
            && self.source == "spotify"
            && self.duration_ms == 0
            && self.isrc.is_empty()
            && self.album_id.is_empty()
            && self.artist_ids.is_empty()
    }
}

/// What `import` did, for the message the user reads.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct ImportReport {
    /// Events read from the file that were plays at all.
    pub read: usize,
    pub added: usize,
    /// Already present — the same file twice, or overlapping exports.
    pub duplicates: usize,
}

fn segment_key(year: i64) -> String {
    format!("metrics.{year}.jsonl")
}

fn year_of(ms: i64) -> i64 {
    crate::calendar::civil_from_days(ms.div_euclid(86_400_000)).0
}

async fn years<E: Env>() -> Result<BTreeSet<i64>, EnvError> {
    Ok(match E::get_storage(YEARS_KEY).await? {
        Some(text) => serde_json::from_str(&text).unwrap_or_default(),
        None => BTreeSet::new(),
    })
}

/// Appends events, grouped by year, registering any year not seen before.
async fn append<E: Env>(events: &[Event]) -> Result<(), EnvError> {
    if events.is_empty() {
        return Ok(());
    }
    let mut by_year: BTreeMap<i64, String> = BTreeMap::new();
    for event in events {
        let line = serde_json::to_string(event)?;
        let chunk = by_year.entry(year_of(event.started_at)).or_default();
        chunk.push_str(&line);
        chunk.push('\n');
    }
    let mut known = years::<E>().await?;
    let before = known.len();
    for (year, chunk) in &by_year {
        E::append_storage(&segment_key(*year), chunk).await?;
        known.insert(*year);
    }
    // Registered after the data, so a death in between leaves a segment nobody lists rather than a
    // listed segment with nothing in it. The next append of that year lists it again.
    if known.len() != before {
        E::set_storage(YEARS_KEY, Some(&serde_json::to_string(&known)?)).await?;
    }
    Ok(())
}

/// Records one play of the app's own.
///
/// The statistics are music's: the radio leaves no trace, and an episode only that it was heard.
pub async fn record<E: Env>(event: Event) -> Result<(), EnvError> {
    match event.source.as_str() {
        "radio" => return Ok(()),
        "podcast" if event.completed => {
            let url = event.track_id.strip_prefix("episode:").unwrap_or(&event.track_id);
            return crate::feeds::set_heard::<E>(url, true).await;
        }
        "podcast" => return Ok(()),
        _ => {}
    }
    append::<E>(std::slice::from_ref(&event)).await
}

/// Every event, oldest first.
pub async fn load_all<E: Env>() -> Result<Vec<Event>, EnvError> {
    load_since::<E>(i64::MIN).await
}

/// The events from `from_ms` on, oldest first, without reading the years before it: an imported
/// history can be decades long and Home only asks for the last weeks.
pub async fn load_since<E: Env>(from_ms: i64) -> Result<Vec<Event>, EnvError> {
    let first = if from_ms == i64::MIN { i64::MIN } else { year_of(from_ms) };
    let mut all = Vec::new();
    for year in years::<E>().await?.into_iter().filter(|y| *y >= first) {
        let Some(text) = E::get_storage(&segment_key(year)).await? else {
            continue;
        };
        parse_segment(&text, from_ms, &mut all);
    }
    all.sort_by_key(|e| e.started_at);
    Ok(all)
}

/// The size below which starting threads to parse a year's file costs more than it saves.
const PARSE_ALONE_BELOW: usize = 256 * 1024;

/// A year's file, a play per line, appended to `into`. In pieces at once when it is long: a decade of
/// history is tens of megabytes, and reading it is most of what opening Statistics waits for.
fn parse_segment(text: &str, from_ms: i64, into: &mut Vec<Event>) {
    fn plays(text: &str, from_ms: i64) -> impl Iterator<Item = Event> + '_ {
        text.lines()
            .filter(|line| !line.trim().is_empty())
            .filter_map(|line| serde_json::from_str::<Event>(line).ok())
            .filter(move |e| e.started_at >= from_ms)
    }
    let threads = crate::cores::all().min(8);
    if threads == 1 || text.len() < PARSE_ALONE_BELOW {
        into.extend(plays(text, from_ms));
        return;
    }
    let mut pieces = Vec::with_capacity(threads);
    let mut rest = text;
    for left in (2..=threads).rev() {
        // Cut at the end of the line the even share falls in; a newline is never inside a character.
        let share = rest.len() / left;
        let cut = rest.as_bytes()[share..].iter().position(|b| *b == b'\n').map_or(rest.len(), |n| share + n + 1);
        let (piece, after) = rest.split_at(cut);
        pieces.push(piece);
        rest = after;
    }
    pieces.push(rest);
    std::thread::scope(|scope| {
        let parsed: Vec<_> = pieces.into_iter().map(|piece| scope.spawn(move || plays(piece, from_ms).collect::<Vec<_>>())).collect();
        for piece in parsed {
            into.extend(piece.join().unwrap_or_default());
        }
    });
}

/// How many events there are, without keeping them.
pub async fn count<E: Env>() -> Result<usize, EnvError> {
    Ok(load_all::<E>().await?.len())
}

/// The keys of what is already stored, in both the current interpretation and the pre-4.0 one.
struct ImportKeys {
    exact: HashSet<String>,
    /// `identity|end|played` of the events imported before 4.0 — which stored the *end* of the
    /// stream as `startedAt`, and for legacy files in the phone's time zone.
    pre_4: HashSet<String>,
}

impl ImportKeys {
    fn of(existing: &[Event]) -> Self {
        let mut keys = ImportKeys { exact: HashSet::new(), pre_4: HashSet::new() };
        for e in existing {
            keys.exact.insert(e.key());
            if e.is_pre_4_import() {
                keys.pre_4.insert(e.key());
            }
        }
        keys
    }

    fn contains(&self, event: &Event) -> bool {
        if self.exact.contains(&event.key()) {
            return true;
        }
        let end = event.started_at + event.listened_ms;
        match event.origin.as_deref() {
            // Pre-4.0 stored `ts` itself, in UTC: the end, exactly.
            Some(ORIGIN_EXTENDED) => self.pre_4.contains(&event.key_at(end)),
            // Pre-4.0 stored `endTime` read as local time, so the same end shifted by the phone's
            // offset — a whole number of half hours, between −12 h and +14 h.
            Some(ORIGIN_LEGACY) => (-24..=28)
                .any(|half_hours| self.pre_4.contains(&event.key_at(end + half_hours * 1_800_000))),
            _ => false,
        }
    }

    fn insert(&mut self, event: &Event) {
        self.exact.insert(event.key());
    }
}

/// Imports a history file: Rustify's own events, Spotify's Extended Streaming History, the legacy
/// `StreamingHistory*.json`, or Google Takeout YouTube Music exports (`watch-history.json` /
/// `MyActivity.json`), as a JSON array or an object with an `events` array.
///
/// Nothing is ever dropped to make room. Duplicates — the same file twice, overlapping exports, or
/// the same plays imported before 4.0 — are skipped.
pub async fn import<E: Env>(json_text: &str) -> Result<ImportReport, EnvError> {
    // The entries are found first and parsed one at a time: a decade of history read whole as `Value`
    // took ten times the file's size in memory, 330 MB on a phone for 100,000 plays.
    let items: Vec<&RawValue> = match json_text.trim_start().as_bytes().first() {
        Some(b'[') => serde_json::from_str(json_text)?,
        Some(b'{') => {
            #[derive(Deserialize)]
            struct Container<'a> {
                #[serde(borrow)]
                events: Option<Vec<&'a RawValue>>,
            }
            serde_json::from_str::<Container>(json_text)?
                .events
                .ok_or_else(|| EnvError::Storage("unrecognised history format".into()))?
        }
        _ => return Err(EnvError::Storage("unrecognised history format".into())),
    };
    let mut incoming: Vec<Event> = items.iter().filter_map(|item| normalise(&serde_json::from_str(item.get()).ok()?)).collect();
    let existing = load_all::<E>().await?;

    let read = incoming.len();
    drop_already_synced(&mut incoming, &existing);
    let known = read - incoming.len();
    let mut report = add::<E>(incoming, &existing).await?;
    report.read += known;
    report.duplicates += known;
    Ok(report)
}

/// A Takeout tells the same plays as the account's history ([`ORIGIN_YTM_HISTORY`]), with an hour:
/// as many of a song's plays of a day as are stored from there are left out.
fn drop_already_synced(incoming: &mut Vec<Event>, existing: &[Event]) {
    let day = |e: &Event| (e.track_id.clone(), e.started_at.div_euclid(86_400_000));
    let mut synced: HashMap<(String, i64), usize> = HashMap::new();
    for e in existing.iter().filter(|e| e.origin.as_deref() == Some(ORIGIN_YTM_HISTORY)) {
        *synced.entry(day(e)).or_default() += 1;
    }
    if synced.is_empty() {
        return;
    }
    incoming.retain(|e| {
        let left = (e.origin.as_deref() == Some(ORIGIN_YTM_TAKEOUT)).then(|| synced.get_mut(&day(e))).flatten().filter(|n| **n > 0);
        left.map(|n| *n -= 1).is_none()
    });
}

/// Deduplicates and appends pre-normalised [`Event`]s against an already-loaded slice of `existing`
/// events (avoids reading the full multi-year history twice during incremental syncs).
pub(crate) async fn add_against<E: Env>(
    incoming: Vec<Event>,
    existing: &[Event],
) -> Result<ImportReport, EnvError> {
    add::<E>(incoming, existing).await
}

/// Appends those of `incoming` that `existing` does not have yet.
async fn add<E: Env>(incoming: Vec<Event>, existing: &[Event]) -> Result<ImportReport, EnvError> {
    let mut keys = ImportKeys::of(existing);
    let mut heard = recent::Heard::of(existing, &incoming);
    let mut report = ImportReport { read: incoming.len(), ..ImportReport::default() };
    let mut fresh = Vec::new();
    for event in incoming {
        if keys.contains(&event) || heard.contains(&event) {
            report.duplicates += 1;
            continue;
        }
        keys.insert(&event);
        heard.insert(&event);
        fresh.push(event);
    }
    report.added = fresh.len();
    append::<E>(&fresh).await?;
    Ok(report)
}

/// One history entry, in whichever of the three formats, as an [`Event`]. `None` for anything that is
/// not a track play — podcast episodes in the Extended export have no track name.
pub fn normalise(item: &Value) -> Option<Event> {
    let obj = item.as_object()?;
    let text = |name: &str| obj.get(name).and_then(Value::as_str).unwrap_or("").to_string();
    let number = |name: &str| obj.get(name).and_then(Value::as_i64).unwrap_or(0);

    // Rustify's own: `trackName` plus a field only Rustify writes. The legacy Spotify format also
    // has `trackName`, which is why the name alone does not decide.
    if obj.contains_key("trackName")
        && (obj.contains_key("startedAt") || obj.contains_key("counted") || obj.contains_key("source"))
    {
        let event: Event = serde_json::from_value(item.clone()).ok()?;
        return (!event.track_name.trim().is_empty()).then_some(event);
    }

    if obj.contains_key("endTime") || obj.contains_key("msPlayed") {
        let name = text("trackName");
        if name.trim().is_empty() {
            return None;
        }
        let played = number("msPlayed");
        let end = parse_legacy_end(&text("endTime"))?;
        return Some(spotify_event(name, text("artistName"), String::new(), String::new(), end, played, ORIGIN_LEGACY));
    }

    if obj.contains_key("time") && (obj.contains_key("header") || obj.contains_key("titleUrl") || obj.contains_key("products")) {
        return normalise_takeout(obj);
    }

    let name = text("master_metadata_track_name");
    if name.trim().is_empty() {
        return None;
    }
    let played = number("ms_played");
    let end = parse_iso_utc(&text("ts"))?;
    // Through the shared link parser, not a prefix strip: identity is never read by hand.
    let track_id = match links::parse(&text("spotify_track_uri")) {
        Some(LinkTarget::SpotifyTrack(id)) => id,
        _ => String::new(),
    };
    Some(spotify_event(
        name,
        text("master_metadata_album_artist_name"),
        text("master_metadata_album_album_name"),
        track_id,
        end,
        played,
        ORIGIN_EXTENDED,
    ))
}

fn spotify_event(
    track_name: String,
    artist: String,
    album: String,
    track_id: String,
    end_ms: i64,
    played_ms: i64,
    origin: &str,
) -> Event {
    Event {
        track_id,
        track_name,
        artist_names: if artist.trim().is_empty() { Vec::new() } else { vec![artist] },
        album_name: album,
        started_at: end_ms - played_ms,
        listened_ms: played_ms,
        counted: played_ms >= COUNT_THRESHOLD_MS,
        source: "spotify".into(),
        origin: Some(origin.into()),
        ..Event::default()
    }
}

/// Google Takeout YouTube / YouTube Music (`watch-history.json` / `MyActivity.json`) entry.
fn normalise_takeout(obj: &serde_json::Map<String, Value>) -> Option<Event> {
    if obj
        .get("details")
        .and_then(Value::as_array)
        .is_some_and(|arr| {
            arr.iter()
                .filter_map(|d| d.get("name").and_then(Value::as_str))
                .any(|n| n.to_ascii_lowercase().contains("google ads"))
        })
    {
        return None;
    }

    let header = obj.get("header").and_then(Value::as_str).unwrap_or("");
    let title_url = obj.get("titleUrl").and_then(Value::as_str).unwrap_or("");
    let product_is_ytm = obj
        .get("products")
        .and_then(Value::as_array)
        .is_some_and(|arr| arr.iter().filter_map(Value::as_str).any(|p| p.eq_ignore_ascii_case("YouTube Music")));
    let is_ytm = header.eq_ignore_ascii_case("YouTube Music")
        || product_is_ytm
        || url::Url::parse(title_url)
            .ok()
            .and_then(|u| u.host_str().map(|h| h.eq_ignore_ascii_case("music.youtube.com")))
            .unwrap_or(false);
    if !is_ytm {
        return None;
    }

    let started_at = parse_iso_utc(obj.get("time")?.as_str()?)?;
    let track_name = strip_takeout_title(obj.get("title").and_then(Value::as_str).unwrap_or(""));
    if track_name.is_empty()
        || track_name.starts_with("http://")
        || track_name.starts_with("https://")
        || is_removed_takeout_title(track_name)
    {
        return None;
    }

    let track_id = match links::parse(title_url) {
        Some(LinkTarget::YtmTrack(id)) => TrackId::Ytm(id).to_string(),
        _ => String::new(),
    };

    let mut artist_names = Vec::new();
    let mut artist_ids = Vec::new();
    if let Some(subs) = obj.get("subtitles").and_then(Value::as_array) {
        for sub in subs.iter().filter_map(Value::as_object) {
            let name = strip_topic_suffix(sub.get("name").and_then(Value::as_str).unwrap_or(""));
            if name.is_empty() {
                continue;
            }
            let id = sub
                .get("url")
                .and_then(Value::as_str)
                .and_then(links::parse)
                .and_then(|t| match t {
                    LinkTarget::YtmArtist(id) => Some(id),
                    _ => None,
                })
                .unwrap_or_default();
            artist_names.push(name.to_string());
            artist_ids.push(id);
        }
    }
    if artist_ids.iter().all(String::is_empty) {
        artist_ids.clear();
    }

    Some(Event {
        track_id,
        track_name: track_name.to_string(),
        artist_ids,
        artist_names,
        started_at,
        listened_ms: 0,
        counted: true,
        completed: false,
        source: "ytm".into(),
        origin: Some(ORIGIN_YTM_TAKEOUT.into()),
        ..Event::default()
    })
}

fn is_removed_takeout_title(title: &str) -> bool {
    matches!(
        title.trim().to_ascii_lowercase().as_str(),
        "a video that has been removed"
            | "a private video"
            | "deleted video"
            | "private video"
            | "unavailable video"
            | "ein entferntes video"
            | "ein privates video"
            | "gelöschtes video"
            | "privates video"
            | "video wurde entfernt"
            | "un video que se ha eliminado"
            | "un vídeo que se ha eliminado"
            | "une vidéo qui a été supprimée"
            | "un video rimosso"
    )
}

fn strip_takeout_title(raw: &str) -> &str {
    let t = raw.trim();
    const PREFIXES: &[&str] = &[
        "Watched ",
        "Listened to ",
        "Angesehen: ",
        "Angehört: ",
        "Aufgerufen: ",
        "Has visto ",
        "Viste ",
        "Vous avez regardé ",
        "Hai guardato ",
        "Assistiu a ",
        "Gekeken naar ",
        "Obejrzano: ",
    ];
    for p in PREFIXES {
        if let Some(rest) = t.strip_prefix(p) {
            return rest.trim();
        }
    }
    if let Some(rest) = t.strip_prefix("Du hast dir ").and_then(|r| r.strip_suffix(" angesehen")) {
        return rest.trim();
    }
    if let Some(rest) = t.strip_suffix("を視聴しました") {
        return rest.trim();
    }
    t
}

fn strip_topic_suffix(raw: &str) -> &str {
    let t = raw.trim();
    for suffix in [" - Topic", " - Thema", " - Tema", " - Thème", " - トピック"] {
        if let Some(rest) = t.strip_suffix(suffix) {
            return rest.trim();
        }
    }
    t
}

/// `2024-05-01T12:34:56Z` (with optional fractional seconds, `±HH:MM`, or `±HHMM` offset).
fn parse_iso_utc(text: &str) -> Option<i64> {
    let text = text.trim();
    let (date, rest) = text.split_once('T')?;
    let (time_part, offset_ms) = if let Some(t) = rest.strip_suffix('Z').or_else(|| rest.strip_suffix('z')) {
        (t, 0i64)
    } else {
        let pos = rest.rfind(['+', '-'])?;
        let sign = if rest.as_bytes()[pos] == b'-' { -1i64 } else { 1i64 };
        let tz = &rest[pos + 1..];
        let (oh, om) = if let Some((h, m)) = tz.split_once(':') {
            (h.parse::<i64>().ok()?, m.parse::<i64>().ok()?)
        } else if tz.len() == 4 {
            (tz[..2].parse::<i64>().ok()?, tz[2..].parse::<i64>().ok()?)
        } else {
            return None;
        };
        if !(0..=23).contains(&oh) || !(0..=59).contains(&om) {
            return None;
        }
        let offset = sign * (oh * 60 + om) * 60_000;
        (&rest[..pos], offset)
    };
    let time = time_part.split('.').next()?;
    let mut t = time.split(':').map(|p| p.parse::<i64>().ok());
    let (h, m, s) = (t.next()??, t.next()??, t.next()??);
    if t.next().is_some() || !(0..=23).contains(&h) || !(0..=59).contains(&m) || !(0..=59).contains(&s) {
        return None;
    }
    Some(day_ms(date)? + ((h * 60 + m) * 60 + s) * 1000 - offset_ms)
}

/// `2024-05-01 12:34`, UTC. The legacy export's `endTime`.
fn parse_legacy_end(text: &str) -> Option<i64> {
    let (date, time) = text.trim().split_once(' ')?;
    let (h, m) = time.split_once(':')?;
    let (h, m) = (h.parse::<i64>().ok()?, m.parse::<i64>().ok()?);
    if !(0..=23).contains(&h) || !(0..=59).contains(&m) {
        return None;
    }
    Some(day_ms(date)? + (h * 60 + m) * 60_000)
}

fn days_in_month(y: i64, m: u32) -> u32 {
    match m {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            if (y % 4 == 0 && y % 100 != 0) || y % 400 == 0 {
                29
            } else {
                28
            }
        }
        _ => 0,
    }
}

fn day_ms(date: &str) -> Option<i64> {
    let mut p = date.split('-');
    let y = p.next()?.parse::<i64>().ok()?;
    let m = p.next()?.parse::<u32>().ok()?;
    let d = p.next()?.parse::<u32>().ok()?;
    if p.next().is_some() || !(1..=12).contains(&m) || d == 0 || d > days_in_month(y, m) {
        return None;
    }
    Some(crate::calendar::days_from_civil(y, m, d) * 86_400_000)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};

    fn app_play(id: &str, started_at: i64) -> Event {
        Event {
            track_id: id.into(),
            track_name: format!("song {id}"),
            started_at,
            listened_ms: 200_000,
            counted: true,
            source: "spotify".into(),
            artist_ids: vec!["a".into()],
            duration_ms: 200_000,
            ..Event::default()
        }
    }

    fn extended(uri: &str, ts: &str, ms: i64) -> Value {
        serde_json::json!({
            "ts": ts, "ms_played": ms,
            "master_metadata_track_name": "Joga",
            "master_metadata_album_artist_name": "Björk",
            "master_metadata_album_album_name": "Homogenic",
            "spotify_track_uri": uri,
        })
    }

    #[tokio::test]
    async fn nothing_is_dropped_to_make_room() {
        let _guard = mock::lock_and_reset();
        // Well past the 5 000 the Kotlin store kept.
        let history: Vec<Value> = (0..12_000)
            .map(|i| extended("spotify:track:abc", &format!("2019-01-01T00:00:{:02}Z", i % 60), 60_000 + i))
            .collect();
        let report = import::<MockEnv>(&serde_json::to_string(&history).unwrap()).await.unwrap();
        assert_eq!(report.added, 12_000);
        assert_eq!(count::<MockEnv>().await.unwrap(), 12_000);
    }

    #[tokio::test]
    async fn importing_an_old_history_keeps_the_recent_plays() {
        let _guard = mock::lock_and_reset();
        record::<MockEnv>(app_play("recent", 1_760_000_000_000)).await.unwrap();
        let history: Vec<Value> = (0..6_000)
            .map(|i| extended("spotify:track:old", &format!("2015-03-0{}T10:00:00Z", 1 + i % 9), 40_000 + i))
            .collect();
        import::<MockEnv>(&serde_json::to_string(&history).unwrap()).await.unwrap();
        let all = load_all::<MockEnv>().await.unwrap();
        assert!(all.iter().any(|e| e.track_id == "recent"));
        // Oldest first, whatever order they were written in.
        assert!(all.windows(2).all(|w| w[0].started_at <= w[1].started_at));
    }

    #[tokio::test]
    async fn the_same_file_twice_adds_nothing_the_second_time() {
        let _guard = mock::lock_and_reset();
        let file = serde_json::to_string(&vec![
            extended("spotify:track:a", "2024-05-01T12:00:00Z", 120_000),
            extended("spotify:track:b", "2024-05-01T12:05:00Z", 90_000),
        ])
        .unwrap();
        assert_eq!(import::<MockEnv>(&file).await.unwrap().added, 2);
        let again = import::<MockEnv>(&file).await.unwrap();
        assert_eq!((again.added, again.duplicates), (0, 2));
    }

    #[test]
    fn ts_is_when_the_stream_ended() {
        let event = normalise(&extended("spotify:track:x", "2024-05-01T12:00:00Z", 60_000)).unwrap();
        assert_eq!(event.started_at, parse_iso_utc("2024-05-01T11:59:00Z").unwrap());
        assert_eq!(event.track_id, "x");
        assert_eq!(event.artist_names, vec!["Björk".to_string()]);
    }

    #[test]
    fn legacy_end_time_is_utc() {
        let item = serde_json::json!({"endTime": "2021-02-03 04:05", "msPlayed": 60_000, "trackName": "T", "artistName": "A"});
        let event = normalise(&item).unwrap();
        assert_eq!(event.started_at, parse_iso_utc("2021-02-03T04:04:00Z").unwrap());
        assert_eq!(event.origin.as_deref(), Some(ORIGIN_LEGACY));
    }

    #[tokio::test]
    async fn an_extended_import_from_before_4_0_is_recognised() {
        let _guard = mock::lock_and_reset();
        // What the Kotlin importer wrote: `ts` as `startedAt`, no origin.
        let end = parse_iso_utc("2024-05-01T12:00:00Z").unwrap();
        let old = Event {
            track_id: "x".into(),
            track_name: "Joga".into(),
            started_at: end,
            listened_ms: 60_000,
            counted: true,
            source: "spotify".into(),
            ..Event::default()
        };
        record::<MockEnv>(old).await.unwrap();
        let file = serde_json::to_string(&vec![extended("spotify:track:x", "2024-05-01T12:00:00Z", 60_000)]).unwrap();
        let report = import::<MockEnv>(&file).await.unwrap();
        assert_eq!((report.added, report.duplicates), (0, 1));
    }

    #[tokio::test]
    async fn a_legacy_import_from_before_4_0_in_another_time_zone_is_recognised() {
        let _guard = mock::lock_and_reset();
        // Read as Madrid summer time (UTC+2) by the old importer.
        let end_utc = parse_legacy_end("2021-07-03 10:05").unwrap();
        let old = Event {
            track_name: "T".into(),
            artist_names: vec!["A".into()],
            started_at: end_utc - 2 * 3_600_000,
            listened_ms: 60_000,
            counted: true,
            source: "spotify".into(),
            ..Event::default()
        };
        record::<MockEnv>(old).await.unwrap();
        let item = serde_json::json!([{"endTime": "2021-07-03 10:05", "msPlayed": 60_000, "trackName": "T", "artistName": "A"}]);
        let report = import::<MockEnv>(&item.to_string()).await.unwrap();
        assert_eq!((report.added, report.duplicates), (0, 1));
    }

    #[tokio::test]
    async fn the_apps_own_repeat_plays_are_not_mistaken_for_duplicates() {
        let _guard = mock::lock_and_reset();
        // A song on repeat: same id, same time played, one after the other.
        let first = app_play("loop", 1_700_000_000_000);
        let second = app_play("loop", 1_700_000_000_000 + 200_000);
        let file = serde_json::to_string(&vec![first, second]).unwrap();
        assert_eq!(import::<MockEnv>(&file).await.unwrap().added, 2);
    }

    #[tokio::test]
    async fn a_torn_last_line_costs_only_itself() {
        let _guard = mock::lock_and_reset();
        record::<MockEnv>(app_play("kept", 1_700_000_000_000)).await.unwrap();
        MockEnv::append_storage(&segment_key(2023), "{\"trackId\":\"half").await.unwrap();
        let all = load_all::<MockEnv>().await.unwrap();
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].track_id, "kept");
    }

    #[tokio::test]
    async fn plays_land_in_the_segment_of_their_year() {
        let _guard = mock::lock_and_reset();
        record::<MockEnv>(app_play("a", parse_iso_utc("2023-12-31T23:59:59Z").unwrap())).await.unwrap();
        record::<MockEnv>(app_play("b", parse_iso_utc("2024-01-01T00:00:00Z").unwrap())).await.unwrap();
        let state = mock::state();
        assert!(state.storage.get(&segment_key(2023)).unwrap().contains("\"a\""));
        assert!(state.storage.get(&segment_key(2024)).unwrap().contains("\"b\""));
    }

    #[test]
    fn podcast_episodes_are_not_track_plays() {
        let episode = serde_json::json!({"ts": "2024-05-01T12:00:00Z", "ms_played": 1000,
            "master_metadata_track_name": null, "episode_name": "Ep"});
        assert!(normalise(&episode).is_none());
    }

    fn takeout(header: &str, title: &str, url: &str, artist: &str, channel: &str, time: &str) -> Value {
        serde_json::json!({
            "header": header,
            "title": title,
            "titleUrl": url,
            "subtitles": [{"name": artist, "url": channel}],
            "time": time,
            "products": ["YouTube"],
        })
    }

    #[test]
    fn google_takeout_ytm_parses_localised_multi_artist_and_rejects_invalid_timestamps() {
        let en = takeout(
            "YouTube Music",
            "Watched Joga",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            "Björk - Topic",
            "https://www.youtube.com/channel/UC12345",
            "2024-05-01T12:34:56.789Z",
        );
        let ev = normalise(&en).expect("EN YTM takeout should parse");
        assert_eq!(ev.track_id, "ytm:dQw4w9WgXcQ");
        assert_eq!(ev.track_name, "Joga");
        assert_eq!(ev.artist_names, vec!["Björk"]);
        assert_eq!(ev.artist_ids, vec!["UC12345"]);
        assert_eq!(ev.started_at, parse_iso_utc("2024-05-01T12:34:56Z").unwrap());
        assert_eq!(ev.listened_ms, 0);
        assert!(ev.counted);
        assert_eq!(ev.source, "ytm");
        assert_eq!(ev.origin.as_deref(), Some(ORIGIN_YTM_TAKEOUT));

        // German locale + compact timezone offset + multiple artists + products fallback.
        let de = serde_json::json!({
            "header": "YouTube",
            "title": "Du hast dir 99 Luftballons angesehen",
            "titleUrl": "https://music.youtube.com/watch?v=abcDEF12345",
            "subtitles": [
                {"name": "Nena - Thema", "url": "https://www.youtube.com/channel/UC999"},
                {"name": "Guest Artist", "url": "https://www.youtube.com/channel/UC888"}
            ],
            "time": "2024-07-01T14:00:00+0200",
            "products": ["YouTube Music"],
        });
        let ev_de = normalise(&de).expect("DE YTM takeout should parse");
        assert_eq!(ev_de.track_id, "ytm:abcDEF12345");
        assert_eq!(ev_de.track_name, "99 Luftballons");
        assert_eq!(ev_de.artist_names, vec!["Nena", "Guest Artist"]);
        assert_eq!(ev_de.artist_ids, vec!["UC999", "UC888"]);
        assert_eq!(ev_de.started_at, parse_iso_utc("2024-07-01T12:00:00Z").unwrap());

        // Invalid timestamps must be rejected rather than producing bogus dates.
        assert_eq!(parse_iso_utc("2024-02-30T12:00:00Z"), None);
        assert_eq!(parse_iso_utc("2023-02-29T12:00:00Z"), None);
        assert!(parse_iso_utc("2024-02-29T12:00:00Z").is_some());
        assert_eq!(parse_iso_utc("2024-05-01T25:00:00Z"), None);
        assert_eq!(parse_iso_utc("2024-05-01T12:60:00Z"), None);

        // Regular YouTube video, ad, and removed videos are ignored.
        let regular_yt = takeout(
            "YouTube",
            "Watched Rust Tutorial",
            "https://www.youtube.com/watch?v=vid123",
            "Channel",
            "https://www.youtube.com/channel/UC0",
            "2024-05-01T12:00:00Z",
        );
        assert!(normalise(&regular_yt).is_none());

        let ad = serde_json::json!({
            "header": "YouTube Music",
            "title": "Watched Promo",
            "titleUrl": "https://music.youtube.com/watch?v=ad1",
            "time": "2024-05-01T12:00:00Z",
            "details": [{"name": "From Google Ads"}],
        });
        assert!(normalise(&ad).is_none());

        for removed in [
            "Watched a video that has been removed",
            "Angesehen: Gelöschtes Video",
            "Angesehen: Ein privates Video",
        ] {
            let item = serde_json::json!({
                "header": "YouTube Music",
                "title": removed,
                "time": "2024-05-01T12:00:00Z",
            });
            assert!(normalise(&item).is_none(), "{removed} must be ignored");
        }
    }

    #[tokio::test]
    async fn google_takeout_preserves_same_day_repeat_plays_and_is_idempotent() {
        let _guard = mock::lock_and_reset();
        let file = serde_json::to_string(&vec![
            takeout(
                "YouTube Music",
                "Watched Joga",
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
                "Björk - Topic",
                "https://www.youtube.com/channel/UC1",
                "2024-05-01T10:00:00Z",
            ),
            takeout(
                "YouTube Music",
                "Watched Joga",
                "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
                "Björk - Topic",
                "https://www.youtube.com/channel/UC1",
                "2024-05-01T15:30:00Z",
            ),
        ])
        .unwrap();
        let first = import::<MockEnv>(&file).await.unwrap();
        assert_eq!((first.added, first.duplicates), (2, 0));
        let second = import::<MockEnv>(&file).await.unwrap();
        assert_eq!((second.added, second.duplicates), (0, 2));
    }

    #[tokio::test]
    async fn a_takeout_does_not_count_again_what_the_account_history_brought() {
        let _guard = mock::lock_and_reset();
        let song = |time: &str| {
            let (url, channel) = ("https://music.youtube.com/watch?v=dQw4w9WgXcQ", "https://www.youtube.com/channel/UC1");
            takeout("YouTube Music", "Watched Joga", url, "Björk - Topic", channel, time)
        };
        let mut synced = normalise(&song("2024-05-01T12:00:00Z")).unwrap();
        synced.origin = Some(ORIGIN_YTM_HISTORY.into());
        append::<MockEnv>(&[synced]).await.unwrap();
        let file = serde_json::to_string(&[song("2024-05-01T10:00:00Z"), song("2024-05-01T15:30:00Z"), song("2024-05-02T10:00:00Z")]).unwrap();
        let report = import::<MockEnv>(&file).await.unwrap();
        assert_eq!((report.read, report.added, report.duplicates), (3, 2, 1));
    }
}
