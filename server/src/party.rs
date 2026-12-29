// server/src/party.rs
//
// A party's list: whoever is at home reads a code with their phone, looks for songs and votes for the ones of the others, and
// what has most votes plays next in the page that opened it. No account and no app for the guests.
//
// `/party` and what hangs from it need no session but the party's own key, which is in the code, lasts as long as the party and
// opens nothing else: a guest searches and asks for what a search answered, and that is all.

use std::collections::{HashMap, HashSet, VecDeque};
use std::net::SocketAddr;
use std::sync::Mutex;
use std::time::Instant;

use axum::extract::{ConnectInfo, Query, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{Html, IntoResponse, Response};
use axum::Json;
use serde_json::{json, Value};

use crate::App;

/// Songs asked for that wait, in all and of one guest.
const MOST: usize = 200;
const MOST_EACH: usize = 8;
/// Searches of one address in a minute.
const SEARCHES: usize = 20;
/// Songs a search answered that can still be asked for.
const KNOWN: usize = 3_000;

struct Wish {
    song: Value,
    by: String,
    votes: HashSet<String>,
    order: u64,
}

#[derive(Default)]
struct Open {
    key: String,
    wishes: HashMap<String, Wish>,
    known: HashMap<String, Value>,
    known_order: VecDeque<String>,
    searches: HashMap<String, VecDeque<Instant>>,
    now: Value,
    count: u64,
}

#[derive(Default)]
pub struct Party(Mutex<Option<Open>>);

impl Party {
    fn with<T>(&self, key: &str, work: impl FnOnce(&mut Open) -> T) -> Option<T> {
        let mut open = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let open = open.as_mut().filter(|o| crate::auth::same(o.key.as_bytes(), key.as_bytes()))?;
        Some(work(open))
    }

    fn hosted<T>(&self, work: impl FnOnce(&mut Open) -> T) -> Option<T> {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).as_mut().map(work)
    }
}

impl Open {
    /// Most voted first; of those as voted, whoever asked before.
    fn list(&self, guest: &str) -> Vec<Value> {
        let mut all: Vec<(&String, &Wish)> = self.wishes.iter().collect();
        all.sort_by_key(|(_, w)| (std::cmp::Reverse(w.votes.len()), w.order));
        all.into_iter()
            .map(|(id, w)| json!({ "id": id, "song": w.song, "votes": w.votes.len(), "mine": w.votes.contains(guest) }))
            .collect()
    }

    fn may_search(&mut self, who: &str) -> bool {
        // Nobody keeps thousands of addresses in a living room.
        if self.searches.len() > 1_000 {
            self.searches.clear();
        }
        let times = self.searches.entry(who.to_string()).or_default();
        while times.front().is_some_and(|t| t.elapsed().as_secs() >= 60) {
            times.pop_front();
        }
        if times.len() >= SEARCHES {
            return false;
        }
        times.push_back(Instant::now());
        true
    }

    fn remember(&mut self, songs: &[Value]) {
        for song in songs {
            let Some(id) = song["id"].as_str() else { continue };
            if self.known.insert(id.to_string(), song.clone()).is_none() {
                self.known_order.push_back(id.to_string());
            }
        }
        while self.known_order.len() > KNOWN {
            if let Some(old) = self.known_order.pop_front() {
                self.known.remove(&old);
            }
        }
    }

    /// Asked for once more is a vote; voted again, the vote is taken back.
    fn vote(&mut self, id: &str, guest: &str) -> Result<(), StatusCode> {
        if let Some(wish) = self.wishes.get_mut(id) {
            if !wish.votes.remove(guest) {
                wish.votes.insert(guest.to_string());
            } else if wish.votes.is_empty() {
                self.wishes.remove(id);
            }
            return Ok(());
        }
        let song = self.known.get(id).cloned().ok_or(StatusCode::NOT_FOUND)?;
        if self.wishes.len() >= MOST || self.wishes.values().filter(|w| w.by == guest).count() >= MOST_EACH {
            return Err(StatusCode::TOO_MANY_REQUESTS);
        }
        self.count += 1;
        self.wishes.insert(id.to_string(), Wish { song, by: guest.to_string(), votes: HashSet::from([guest.to_string()]), order: self.count });
        Ok(())
    }
}

/// What a guest calls itself: a name its page made up, and kept short.
fn guest(q: &HashMap<String, String>) -> String {
    q.get("g").map(String::as_str).unwrap_or_default().chars().filter(char::is_ascii_alphanumeric).take(24).collect()
}

fn key(q: &HashMap<String, String>) -> &str {
    q.get("k").map(String::as_str).unwrap_or_default()
}

const OVER: (StatusCode, &str) = (StatusCode::GONE, "the party is over");

/// `/party?k=…`: the guests' page.
pub async fn page() -> Html<&'static str> {
    Html(include_str!("party.html"))
}

pub async fn state(State(app): State<App>, Query(q): Query<HashMap<String, String>>) -> Response {
    let guest = guest(&q);
    match app.party.with(key(&q), |open| json!({ "now": open.now, "songs": open.list(&guest) })) {
        Some(state) => Json(state).into_response(),
        None => OVER.into_response(),
    }
}

pub async fn search(State(app): State<App>, ConnectInfo(peer): ConnectInfo<SocketAddr>, Query(q): Query<HashMap<String, String>>) -> Response {
    let words: String = q.get("q").map(|w| w.trim().chars().take(100).collect()).unwrap_or_default();
    match app.party.with(key(&q), |open| open.may_search(&peer.ip().to_string())) {
        None => return OVER.into_response(),
        Some(false) => return StatusCode::TOO_MANY_REQUESTS.into_response(),
        Some(true) if words.is_empty() => return Json(json!([])).into_response(),
        Some(true) => {}
    }
    let answer = app.core.call("searchYtMusic", json!({ "query": words }).to_string()).await;
    let songs = songs_of(&serde_json::from_str(&answer).unwrap_or_default());
    app.party.with(key(&q), |open| open.remember(&songs));
    Json(songs).into_response()
}

/// Of what the core found, what a guest is shown and the page that plays needs.
fn songs_of(found: &Value) -> Vec<Value> {
    let tracks = found["tracks"].as_array().into_iter().flatten();
    tracks
        .filter(|t| t["video_id"].as_str().is_some_and(|id| !id.is_empty()))
        .take(20)
        .map(|t| {
            let artists: Vec<&str> = t["artists"].as_array().into_iter().flatten().filter_map(|a| a["name"].as_str()).collect();
            json!({ "id": t["video_id"], "title": t["title"], "artist": artists.join(", "), "cover": t["thumbnail_url"], "seconds": t["duration_sec"] })
        })
        .collect()
}

pub async fn vote(State(app): State<App>, Query(q): Query<HashMap<String, String>>) -> Response {
    let guest = guest(&q);
    if guest.len() < 8 {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let id = q.get("id").cloned().unwrap_or_default();
    match app.party.with(key(&q), |open| open.vote(&id, &guest)) {
        None => OVER.into_response(),
        Some(Err(why)) => why.into_response(),
        Some(Ok(())) => state(State(app), Query(q)).await,
    }
}

fn address(headers: &HeaderMap, only_here: bool, key: &str) -> Option<String> {
    Some(format!("{}/party?k={key}", reached_at(headers, only_here)?))
}

/// Where others reach this server: as the page that asks did, unless that was by a name only this machine knows and
/// it answers to others ([`crate::Inner::only_here`]).
pub fn reached_at(headers: &HeaderMap, only_here: bool) -> Option<String> {
    let host = headers.get(header::HOST)?.to_str().ok()?;
    let (name, port) = host.rsplit_once(':').filter(|(_, p)| p.chars().all(|c| c.is_ascii_digit())).map_or((host, ""), |(n, p)| (n, p));
    let secure = headers.get("x-forwarded-proto").is_some_and(|p| p == "https");
    let name = if !only_here && matches!(name, "localhost" | "127.0.0.1" | "[::1]") { own_address()?.to_string() } else { name.to_string() };
    let port = if port.is_empty() { String::new() } else { format!(":{port}") };
    Some(format!("{}://{name}{port}", if secure { "https" } else { "http" }))
}

/// This machine's address at home: the one it would go out by. Nothing is sent.
fn own_address() -> Option<std::net::IpAddr> {
    let socket = std::net::UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("192.0.2.1:9").ok()?;
    socket.local_addr().ok().map(|a| a.ip()).filter(|ip| !ip.is_loopback() && !ip.is_unspecified())
}

/// The code to read with a phone, a row of ones and zeros a line.
pub fn code(text: &str) -> Vec<String> {
    let Ok(qr) = qrcodegen::QrCode::encode_text(text, qrcodegen::QrCodeEcc::Medium) else { return Vec::new() };
    (0..qr.size()).map(|y| (0..qr.size()).map(|x| if qr.get_module(x, y) { '1' } else { '0' }).collect()).collect()
}

/// `POST /api/party {open?, took?, now?}`, with a session: opens or ends it, takes the songs that went into the queue off the
/// list, and says what plays. Answers how it is.
pub async fn host(State(app): State<App>, headers: HeaderMap, Json(asked): Json<Value>) -> Response {
    match asked["open"].as_bool() {
        Some(true) => {
            let Ok(key) = crate::auth::random_text() else { return StatusCode::INTERNAL_SERVER_ERROR.into_response() };
            let mut open = app.party.0.lock().unwrap_or_else(|e| e.into_inner());
            if open.is_none() {
                *open = Some(Open { key: key.chars().take(22).collect(), ..Default::default() });
            }
        }
        Some(false) => *app.party.0.lock().unwrap_or_else(|e| e.into_inner()) = None,
        None => {}
    }
    let state = app.party.hosted(|open| {
        for id in asked["took"].as_array().into_iter().flatten().filter_map(Value::as_str) {
            open.wishes.remove(id);
        }
        if asked["now"].is_string() {
            open.now = asked["now"].clone();
        }
        let address = address(&headers, app.only_here, &open.key);
        json!({ "open": true, "address": address, "code": address.as_deref().map(code), "songs": open.list("") })
    });
    Json(state.unwrap_or_else(|| json!({ "open": false, "songs": [] }))).into_response()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn open() -> Open {
        let mut open = Open { key: "k".into(), ..Default::default() };
        let songs: Vec<Value> = (0..20).map(|n| json!({ "id": format!("s{n}"), "title": "x" })).collect();
        open.remember(&songs);
        open
    }

    #[test]
    fn the_most_voted_goes_first_and_a_vote_can_be_taken_back() {
        let mut party = open();
        party.vote("s1", "ana").unwrap();
        party.vote("s2", "ana").unwrap();
        party.vote("s2", "bea").unwrap();
        let ids = |p: &Open| p.list("bea").iter().map(|s| s["id"].as_str().unwrap().to_string()).collect::<Vec<_>>();
        assert_eq!(ids(&party), ["s2", "s1"]);
        assert_eq!(party.list("bea")[0]["mine"], true);
        party.vote("s1", "ana").unwrap();
        assert_eq!(ids(&party), ["s2"]);
    }

    #[test]
    fn a_guest_asks_only_for_what_was_found_and_for_a_few() {
        let mut party = open();
        assert_eq!(party.vote("other", "ana"), Err(StatusCode::NOT_FOUND));
        for n in 0..MOST_EACH {
            party.vote(&format!("s{n}"), "ana").unwrap();
        }
        assert_eq!(party.vote("s15", "ana"), Err(StatusCode::TOO_MANY_REQUESTS));
        assert!((0..SEARCHES).all(|_| party.may_search("a")) && !party.may_search("a") && party.may_search("b"));
    }

    #[test]
    fn only_the_key_opens_it() {
        let party = Party(Mutex::new(Some(open())));
        assert!(party.with("k", |_| ()).is_some());
        assert!(party.with("", |_| ()).is_none() && party.with("kk", |_| ()).is_none());
        assert!(Party::default().with("", |_| ()).is_none());
    }

    #[test]
    fn the_code_says_how_the_page_was_reached() {
        let mut headers = HeaderMap::new();
        headers.insert(header::HOST, "nas.lan:8484".parse().unwrap());
        assert_eq!(address(&headers, false, "ab").as_deref(), Some("http://nas.lan:8484/party?k=ab"));
        headers.insert(header::HOST, "127.0.0.1:8484".parse().unwrap());
        assert_eq!(reached_at(&headers, true).as_deref(), Some("http://127.0.0.1:8484"));
        assert!(code("http://nas.lan:8484/party?k=ab").len() >= 21);
    }
}
