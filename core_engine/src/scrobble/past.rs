// core_engine/src/scrobble/past.rs
//
//! Everything somebody ever scrobbled, brought into the history: from Last.fm and from ListenBrainz, page by page. What
//! Rustify counted itself, or came from another export, is not counted twice.

use std::collections::HashMap;
use std::sync::Mutex;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::env::{Env, EnvError, HttpRequest};
use crate::locked;
use crate::metrics::{self, Event};
use crate::search::fold;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum From {
    LastFm,
    ListenBrainz,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Progress {
    pub running: bool,
    pub read: usize,
    /// How many there are, once it is known.
    pub total: usize,
    pub added: usize,
    pub duplicates: usize,
    pub done: bool,
    pub error: Option<String>,
    #[serde(skip)]
    stop: bool,
}

static NOW: Mutex<Option<Progress>> = Mutex::new(None);

pub fn progress() -> Progress {
    locked(&NOW).clone().unwrap_or_default()
}

/// What was read by then is kept.
pub fn stop() {
    if let Some(now) = locked(&NOW).as_mut() {
        now.stop = true;
    }
}

/// Neither says how long it was heard. A song of nobody knows what length counts as one of three minutes and a half.
const UNKNOWN_MS: i64 = 210_000;
/// Two tellings of one play are never further apart: one says when it began and the other when it ended.
const SAME_MS: i64 = 12 * 60_000;
const TRIES: u32 = 4;

/// Starts on a thread of its own; false while another goes on.
pub fn start<E: Env + 'static>(from: From, user: String, key: String) -> bool {
    {
        let mut now = locked(&NOW);
        if now.as_ref().is_some_and(|n| n.running) {
            return false;
        }
        *now = Some(Progress { running: true, ..Default::default() });
    }
    let begun = std::thread::Builder::new().name("scrobbles".into()).spawn(move || {
        let ended = crate::get_runtime().block_on(bring::<E>(from, &user, &key));
        if let Some(now) = locked(&NOW).as_mut() {
            now.running = false;
            now.done = ended.is_ok();
            now.error = ended.err().map(|e| e.to_string());
        }
    });
    begun.is_ok()
}

async fn bring<E: Env>(from: From, user: &str, key: &str) -> Result<(), EnvError> {
    let mut all: Vec<Event> = Vec::new();
    let mut page = 1u32;
    let mut before: Option<i64> = None;
    let mut broken = None;
    loop {
        let request = match from {
            From::LastFm => HttpRequest::get(format!(
                "https://ws.audioscrobbler.com/2.0/?method=user.getrecenttracks&format=json&limit=200&page={page}&user={}&api_key={}",
                urlencoding::encode(user),
                urlencoding::encode(key)
            )),
            From::ListenBrainz => {
                let before = before.map(|b| format!("&max_ts={b}")).unwrap_or_default();
                let request = HttpRequest::get(format!("https://api.listenbrainz.org/1/user/{}/listens?count=1000{before}", urlencoding::encode(user)));
                if key.is_empty() { request } else { request.header("Authorization", format!("Token {key}")) }
            }
        };
        let answer = match asked::<E>(request).await {
            Ok(answer) => answer,
            // What there is by now is worth keeping, and saying that it is not all.
            Err(e) => {
                broken = Some(e);
                break;
            }
        };
        let (events, total, more) = match from {
            From::LastFm => last_fm(&answer),
            From::ListenBrainz => listen_brainz(&answer),
        };
        let oldest = events.iter().map(|e| e.started_at / 1_000).min();
        let stuck = from == From::ListenBrainz && oldest.is_some() && oldest == before;
        all.extend(events);
        before = oldest;
        page += 1;
        let stopped = match locked(&NOW).as_mut() {
            Some(now) => {
                now.read = all.len();
                now.total = now.total.max(total);
                now.stop
            }
            None => true,
        };
        if !more || stuck || stopped || oldest.is_none() {
            break;
        }
    }
    let (added, duplicates) = keep::<E>(all).await?;
    if let Some(now) = locked(&NOW).as_mut() {
        now.added = added;
        now.duplicates = duplicates;
    }
    broken.map_or(Ok(()), Err)
}

/// Last.fm answers 500 now and then in the middle of a long list: asked again, it goes on.
async fn asked<E: Env>(request: HttpRequest) -> Result<Value, EnvError> {
    let mut last = EnvError::Other("nobody answered".into());
    for turn in 0..TRIES {
        if turn > 0 {
            tokio::time::sleep(std::time::Duration::from_secs(1 << turn)).await;
        }
        match E::fetch(request.clone().header("User-Agent", "Rustify").timeout_ms(30_000)).await {
            Ok(answer) if answer.is_success() => return answer.json(),
            Ok(answer) => {
                let why = answer.json::<Value>().ok().and_then(|v| v["message"].as_str().or(v["error"].as_str()).map(str::to_string));
                last = EnvError::Other(why.unwrap_or_else(|| format!("it answered {}", answer.status)));
                // Nobody by that name, or a key that is not one: it will not change.
                if matches!(answer.status, 400..=404) {
                    break;
                }
            }
            Err(e) => last = e,
        }
    }
    Err(last)
}

fn event(title: &str, artist: &str, album: &str, at_s: i64, length_ms: i64, isrc: &str, origin: &str) -> Option<Event> {
    if title.trim().is_empty() || at_s <= 0 {
        return None;
    }
    Some(Event {
        track_name: title.into(),
        artist_names: if artist.trim().is_empty() { vec![] } else { vec![artist.into()] },
        album_name: album.into(),
        isrc: isrc.into(),
        duration_ms: length_ms,
        started_at: at_s * 1_000,
        listened_ms: if length_ms > 0 { length_ms } else { UNKNOWN_MS },
        counted: true,
        source: origin.into(),
        origin: Some(origin.into()),
        ..Event::default()
    })
}

fn number(v: &Value) -> i64 {
    v.as_i64().or_else(|| v.as_str()?.parse().ok()).unwrap_or(0)
}

/// The events of a page, how many there are in all, and whether there is another page.
fn last_fm(answer: &Value) -> (Vec<Event>, usize, bool) {
    let recent = &answer["recenttracks"];
    // One alone comes on its own and not in a list.
    let one = recent["track"].is_object().then(|| vec![recent["track"].clone()]);
    let tracks = one.as_ref().or(recent["track"].as_array());
    let text = |v: &Value| v["#text"].as_str().or(v["name"].as_str()).unwrap_or_default().to_string();
    let events = tracks.into_iter().flatten().filter_map(|t| {
        // What plays now has no date.
        event(t["name"].as_str()?, &text(&t["artist"]), &text(&t["album"]), number(&t["date"]["uts"]), 0, "", "lastfm")
    });
    let about = &recent["@attr"];
    (events.collect(), number(&about["total"]) as usize, number(&about["page"]) < number(&about["totalPages"]))
}

fn listen_brainz(answer: &Value) -> (Vec<Event>, usize, bool) {
    let listens = answer["payload"]["listens"].as_array();
    let count = listens.map_or(0, Vec::len);
    let events = listens.into_iter().flatten().filter_map(|l| {
        let (song, more) = (&l["track_metadata"], &l["track_metadata"]["additional_info"]);
        let length = match number(&more["duration_ms"]) {
            0 => number(&more["duration"]) * 1_000,
            ms => ms,
        };
        let text = |v: &Value| v.as_str().unwrap_or_default().to_string();
        event(song["track_name"].as_str()?, &text(&song["artist_name"]), &text(&song["release_name"]), number(&l["listened_at"]), length, &text(&more["isrc"]), "listenbrainz")
    });
    (events.collect(), 0, count > 0)
}

/// Those the history does not have: a play of the same song around the same time is the same play.
async fn keep<E: Env>(mut incoming: Vec<Event>) -> Result<(usize, usize), EnvError> {
    let Some(oldest) = incoming.iter().map(|e| e.started_at).min() else { return Ok((0, 0)) };
    let song = |e: &Event| fold(&e.track_name);
    let mut heard: HashMap<String, Vec<i64>> = HashMap::new();
    let existing = metrics::load_since::<E>(oldest - SAME_MS).await?;
    for e in &existing {
        heard.entry(song(e)).or_default().push(e.started_at);
    }
    heard.values_mut().for_each(|v| v.sort_unstable());
    let read = incoming.len();
    incoming.retain(|e| {
        !heard.get(&song(e)).is_some_and(|times| {
            let from = times.partition_point(|t| *t < e.started_at - SAME_MS);
            times.get(from).is_some_and(|t| *t <= e.started_at + SAME_MS)
        })
    });
    incoming.sort_by_key(|e| e.started_at);
    let report = metrics::add_against::<E>(incoming, &existing).await?;
    Ok((report.added, read - report.added))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    #[tokio::test]
    async fn all_the_pages_come_and_what_was_there_is_not_counted_twice() {
        let _guard = mock::lock_and_reset();
        *locked(&NOW) = Some(Progress { running: true, ..Default::default() });
        let own = Event { track_id: "x".into(), track_name: "Jóga".into(), artist_names: vec!["Björk".into()], started_at: 1_600_000_000_000, listened_ms: 200_000, counted: true, ..Default::default() };
        metrics::add_against::<MockEnv>(vec![own], &[]).await.unwrap();
        let page = |n: u32, tracks: &str| {
            mock::on_url(
                format!("https://ws.audioscrobbler.com/2.0/?method=user.getrecenttracks&format=json&limit=200&page={n}&user=a%20b&api_key=k"),
                HttpResponse::ok(format!(r#"{{"recenttracks":{{"track":{tracks},"@attr":{{"page":"{n}","totalPages":"2","total":"3"}}}}}}"#)),
            );
        };
        page(1, r##"[{"name":"Now","artist":{"#text":"X"},"@attr":{"nowplaying":"true"}},
            {"name":"Joga","artist":{"#text":"Björk"},"album":{"#text":"Homogenic"},"date":{"uts":"1600000200"}},
            {"name":"Hunter","artist":{"#text":"Björk"},"album":{"#text":"Homogenic"},"date":{"uts":"1500000000"}}]"##);
        page(2, r##"{"name":"Joga","artist":{"#text":"Björk"},"album":{"#text":""},"date":{"uts":"1400000000"}}"##);
        bring::<MockEnv>(From::LastFm, "a b", "k").await.unwrap();
        let now = progress();
        assert_eq!((now.read, now.total, now.added, now.duplicates), (3, 3, 2, 1));
        assert_eq!(metrics::count::<MockEnv>().await.unwrap(), 3);
        *locked(&NOW) = None;
    }

    #[test]
    fn a_listen_of_listenbrainz_brings_its_length() {
        let answer = serde_json::json!({"payload": {"count": 1, "listens": [{"listened_at": 1_600_000_000, "track_metadata": {
            "track_name": "Jóga", "artist_name": "Björk", "release_name": "Homogenic", "additional_info": {"duration_ms": 305_000, "isrc": "GB"}}}]}});
        let (events, _, more) = listen_brainz(&answer);
        assert!(more);
        assert_eq!((events[0].duration_ms, events[0].listened_ms, events[0].isrc.as_str()), (305_000, 305_000, "GB"));
        assert!(!listen_brainz(&serde_json::json!({"payload": {"listens": []}})).2);
    }
}
