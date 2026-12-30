//! Spotify Connect: what plays on the account's other devices, driving it, and being one of them.
//!
//! A web socket (the *dealer*) says what changes, and gives the id that every request carries. Written and read as the web player does,
//! in JSON, because the session is the web player's. As one of the devices, Rustify is told which song to play and finds it in
//! its own sources: Spotify's audio is never asked for. Off until somebody turns it on.

use std::collections::VecDeque;
use std::io::Read;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use base64::{engine::general_purpose::STANDARD, Engine};
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::task::JoinHandle;
use tokio_tungstenite::tungstenite::Message;

use crate::env::{Env, LogLevel, Method};
use crate::locked;
use crate::spotify::client::{get_spotify_client, SpotifyClient, SpotifyError, SpotifyResult};

type Real = crate::env::android::AndroidEnv;

const DEALER: &str = "wss://dealer.spotify.com/";
const API: &str = "/connect-state/v1";
const RETRY: Duration = Duration::from_secs(3);
const RETRY_MAX: Duration = Duration::from_secs(120);
const OPEN_WITHIN: Duration = Duration::from_secs(15);
const PING: Duration = Duration::from_secs(30);
/// What a message may weigh once opened.
const MOST_BYTES: u64 = 2 * 1024 * 1024;
/// Songs of the queue told to the others, each way.
const TOLD: usize = 50;

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Config {
    pub name: String,
    /// Forty hexadecimal digits, the same every time.
    pub id: String,
    /// `COMPUTER`, `SMARTPHONE`, `TABLET`, `TV`…
    pub kind: String,
    /// Whether to appear in the others' lists, or only to look and drive.
    pub receive: bool,
    #[serde(default)]
    pub dealer: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Device {
    pub id: String,
    pub name: String,
    pub kind: String,
    /// 0 to 1, and null where it is not told or cannot be changed.
    pub volume: Option<f32>,
    pub active: bool,
    pub me: bool,
    pub can_play: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Playing {
    pub uri: String,
    pub context: String,
    pub title: String,
    pub artist: String,
    pub image: String,
    /// Where it was when the server said so.
    pub position_ms: i64,
    pub duration_ms: i64,
    pub paused: bool,
    pub shuffle: bool,
    pub repeat: Repeat,
    pub next: Vec<String>,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Repeat {
    #[default]
    Off,
    All,
    One,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct View {
    pub devices: Vec<Device>,
    pub playing: Option<Playing>,
}

/// What another device asks of this one.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Order {
    /// `play`, `pause`, `resume`, `next`, `previous`, `seek`, `options`, `add`, `queue` or `volume`.
    pub what: String,
    pub context: String,
    /// The song to begin with, when it names one.
    pub uri: String,
    pub index: Option<u64>,
    pub tracks: Vec<String>,
    pub position_ms: i64,
    pub paused: bool,
    pub shuffle: Option<bool>,
    pub repeat: Option<Repeat>,
    pub volume: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(tag = "event", rename_all = "camelCase")]
pub enum News {
    Open,
    Closed { why: String },
    Changed { view: View },
    Asked { order: Order },
}

/// What this device plays, as the app says it.
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Mine {
    /// It is the one the account listens on; false gives it up.
    pub active: bool,
    pub uri: String,
    pub context: String,
    pub position_ms: i64,
    pub duration_ms: i64,
    pub paused: bool,
    pub shuffle: bool,
    pub repeat: Repeat,
    pub previous: Vec<String>,
    pub next: Vec<String>,
    pub volume: f32,
}

/// Whole numbers of 64 bits travel as text in this JSON.
fn number(v: &Value) -> i64 {
    v.as_i64().or_else(|| v.as_str()?.parse().ok()).or_else(|| v.as_f64().map(|f| f as i64)).unwrap_or(0)
}

fn text(v: &Value) -> &str {
    v.as_str().unwrap_or_default()
}

fn volume_of(v: &Value) -> f32 {
    (number(v) as f32 / 65_535.0).clamp(0.0, 1.0)
}

/// Only what Spotify has: a song of the phone or of another service says nothing to the others.
fn is_song(uri: &str) -> bool {
    let id = uri.strip_prefix("spotify:track:").or_else(|| uri.strip_prefix("spotify:episode:"));
    id.is_some_and(|id| id.len() == 22 && id.bytes().all(|b| b.is_ascii_alphanumeric()))
}

fn songs(list: &Value) -> Vec<String> {
    list.as_array().into_iter().flatten().map(|t| text(&t["uri"])).filter(|u| is_song(u)).take(TOLD).map(str::to_owned).collect()
}

fn repeat_of(options: &Value) -> Option<Repeat> {
    let (one, all) = (options["repeating_track"].as_bool(), options["repeating_context"].as_bool());
    match (one, all) {
        (Some(true), _) => Some(Repeat::One),
        (_, Some(true)) => Some(Repeat::All),
        (None, None) => None,
        _ => Some(Repeat::Off),
    }
}

/// What the server says of all of the account's devices (its *cluster*).
fn view(cluster: &Value, me: &str) -> View {
    let active = text(&cluster["active_device_id"]);
    let devices = cluster["device"].as_object().or_else(|| cluster["devices"].as_object()).into_iter().flatten();
    let mut devices: Vec<Device> = devices
        .filter(|(id, d)| *id == me || d["capabilities"]["hidden"] != true && d["is_offline"] != true)
        .map(|(id, d)| Device {
            id: id.clone(),
            name: text(&d["name"]).to_owned(),
            kind: text(&d["device_type"]).to_owned(),
            volume: (d["capabilities"]["disable_volume"] != true && number(&d["capabilities"]["volume_steps"]) != 0).then(|| volume_of(&d["volume"])),
            active: id == active,
            me: id == me,
            can_play: d["can_play"] == true && d["capabilities"]["can_be_player"] != false,
        })
        .collect();
    devices.sort_by(|a, b| b.active.cmp(&a.active).then_with(|| a.name.cmp(&b.name)));
    let p = &cluster["player_state"];
    let track = &p["track"];
    let playing = (!text(&track["uri"]).is_empty()).then(|| {
        let paused = p["is_paused"] == true || p["is_playing"] != true;
        let since = number(&cluster["server_timestamp_ms"]) - number(&p["timestamp"]);
        let moved = if paused || !(0..86_400_000).contains(&since) { 0 } else { (since as f64 * p["playback_speed"].as_f64().unwrap_or(1.0)) as i64 };
        let duration = number(&p["duration"]);
        let end = if duration > 0 { duration } else { i64::MAX };
        let about = &track["metadata"];
        Playing {
            uri: text(&track["uri"]).to_owned(),
            context: text(&p["context_uri"]).to_owned(),
            title: text(&about["title"]).to_owned(),
            artist: text(&about["artist_name"]).to_owned(),
            image: ["image_large_url", "image_url", "image_small_url"].iter().map(|k| picture(text(&about[k]))).find(|u| !u.is_empty()).unwrap_or_default(),
            position_ms: (number(&p["position_as_of_timestamp"]).max(0) + moved).min(end),
            duration_ms: duration,
            paused,
            shuffle: p["options"]["shuffling_context"] == true,
            repeat: repeat_of(&p["options"]).unwrap_or_default(),
            next: songs(&p["next_tracks"]),
        }
    });
    View { devices, playing }
}

fn picture(uri: &str) -> String {
    match uri.strip_prefix("spotify:image:") {
        Some(id) if id.bytes().all(|b| b.is_ascii_hexdigit()) => format!("https://i.scdn.co/image/{id}"),
        _ if uri.starts_with("https://") => uri.to_owned(),
        _ => String::new(),
    }
}

/// The order in a command, or none where it is not one we know. `now` is what the account was playing: passing the music here says
/// little more than that.
fn order(command: &Value, now: Option<&Playing>) -> Option<Order> {
    let value = &command["value"];
    let mut order = Order::default();
    let what = match text(&command["endpoint"]) {
        "play" => {
            let options = &command["options"];
            let skip = &options["skip_to"];
            order.context = text(&command["context"]["uri"]).to_owned();
            order.tracks = command["context"]["pages"].as_array().into_iter().flatten().flat_map(|p| songs(&p["tracks"])).collect();
            order.uri = text(&skip["track_uri"]).to_owned();
            order.index = skip["track_index"].as_u64();
            order.position_ms = number(&options["seek_to"]).max(0);
            order.paused = options["initially_paused"] == true;
            order.shuffle = options["player_options_override"]["shuffling_context"].as_bool();
            order.repeat = repeat_of(&options["player_options_override"]);
            "play"
        }
        "transfer" => {
            let now = now.filter(|p| is_song(&p.uri))?;
            order.context.clone_from(&now.context);
            order.uri.clone_from(&now.uri);
            order.tracks = std::iter::once(&now.uri).chain(&now.next).cloned().collect();
            order.position_ms = now.position_ms;
            order.paused = match text(&command["options"]["restore_paused"]) {
                "pause" => true,
                "resume" => false,
                _ => now.paused,
            };
            order.shuffle = Some(now.shuffle);
            order.repeat = Some(now.repeat);
            "play"
        }
        "pause" => "pause",
        "resume" => "resume",
        "skip_next" => {
            order.uri = text(&command["track"]["uri"]).to_owned();
            "next"
        }
        "skip_prev" => "previous",
        "seek_to" => {
            order.position_ms = number(if value.is_null() { &command["position"] } else { value }).max(0);
            "seek"
        }
        "set_shuffling_context" => {
            order.shuffle = Some(value.as_bool()?);
            "options"
        }
        "set_repeating_context" => {
            order.repeat = Some(if value.as_bool()? { Repeat::All } else { Repeat::Off });
            "options"
        }
        "set_repeating_track" => {
            order.repeat = Some(if value.as_bool()? { Repeat::One } else { Repeat::Off });
            "options"
        }
        "set_options" => {
            order.shuffle = command["shuffling_context"].as_bool();
            order.repeat = repeat_of(command);
            "options"
        }
        "add_to_queue" => {
            order.uri = Some(text(&command["track"]["uri"])).filter(|u| is_song(u))?.to_owned();
            "add"
        }
        "set_queue" => {
            order.tracks = songs(&command["next_tracks"]);
            "queue"
        }
        _ => return None,
    };
    order.what = what.to_owned();
    Some(order)
}

/// A payload, which comes as it is or as base64, compressed or not.
fn opened(payload: &Value) -> Option<Vec<u8>> {
    let Some(coded) = payload.as_str() else {
        return payload.is_object().then(|| payload.to_string().into_bytes());
    };
    let raw = STANDARD.decode(coded).ok()?;
    if !raw.starts_with(&[0x1f, 0x8b]) {
        return Some(raw);
    }
    let mut out = Vec::new();
    flate2::read::GzDecoder::new(&raw[..]).take(MOST_BYTES + 1).read_to_end(&mut out).ok()?;
    (out.len() as u64 <= MOST_BYTES).then_some(out)
}

/// The volume asked for: JSON, or the first field of the message the other players are sent.
fn asked_volume(bytes: &[u8]) -> Option<f32> {
    if let Ok(v) = serde_json::from_slice::<Value>(bytes) {
        return Some(volume_of(&v["volume"]));
    }
    let (&tag, rest) = bytes.split_first()?;
    if tag != 0x08 {
        // Zero is not written.
        return Some(0.0);
    }
    let mut value = 0u64;
    for (i, byte) in rest.iter().take(4).enumerate() {
        value |= u64::from(byte & 0x7f) << (7 * i);
        if byte & 0x80 == 0 {
            return Some((value as f32 / 65_535.0).clamp(0.0, 1.0));
        }
    }
    None
}

/// Who commanded last, so that they know it was heard.
#[derive(Default)]
struct Heard {
    by: String,
    number: i64,
}

pub struct Session<E: Env> {
    config: Config,
    spotify: &'static SpotifyClient<E>,
    dealer: String,
    /// The id of this connection; empty while there is none.
    connection: Mutex<String>,
    seen: Mutex<View>,
    mine: Mutex<Mine>,
    since: Mutex<i64>,
    heard: Mutex<Heard>,
    said: AtomicU32,
    news: Mutex<VecDeque<News>>,
    notify: tokio::sync::Notify,
    task: Mutex<Option<JoinHandle<()>>>,
}

impl<E: Env> Session<E> {
    pub fn open(config: Config, spotify: &'static SpotifyClient<E>) -> Result<Arc<Self>, String> {
        if config.id.len() != 40 || !config.id.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err("not a device id".into());
        }
        let session = Arc::new(Session {
            dealer: config.dealer.clone().unwrap_or_else(|| DEALER.into()),
            config,
            spotify,
            connection: Mutex::default(),
            seen: Mutex::default(),
            mine: Mutex::default(),
            since: Mutex::default(),
            heard: Mutex::default(),
            said: AtomicU32::new(0),
            news: Mutex::default(),
            notify: tokio::sync::Notify::new(),
            task: Mutex::default(),
        });
        let task = tokio::spawn(session.clone().run());
        *locked(&session.task) = Some(task);
        Ok(session)
    }

    /// Who only looks is registered hidden, as the web player's own pages are.
    fn id(&self) -> String {
        if self.config.receive { self.config.id.clone() } else { format!("hobs_{}", &self.config.id[..35]) }
    }

    fn tell(&self, news: News) {
        let mut all = locked(&self.news);
        // Only the last look matters; orders are all kept.
        if !matches!(news, News::Asked { .. }) {
            all.retain(|n| std::mem::discriminant(n) != std::mem::discriminant(&news));
        }
        if all.len() >= 64 {
            all.pop_front();
        }
        all.push_back(news);
        drop(all);
        self.notify.notify_one();
    }

    pub async fn poll(&self, timeout_ms: u64) -> Vec<News> {
        if locked(&self.news).is_empty() {
            let _ = tokio::time::timeout(Duration::from_millis(timeout_ms), self.notify.notified()).await;
        }
        let news = locked(&self.news).drain(..).collect();
        news
    }

    async fn token(&self) -> SpotifyResult<String> {
        match self.spotify.access_token() {
            Err(SpotifyError::TokenExpired) => {
                self.spotify.refresh_token().await?;
                self.spotify.access_token()
            }
            token => token,
        }
    }

    /// Once: a command sent twice is a song skipped twice.
    async fn ask(&self, method: Method, path: &str, body: Option<Value>) -> SpotifyResult<Value> {
        let connection = locked(&self.connection).clone();
        if connection.is_empty() {
            return Err(SpotifyError::NetworkError("not connected".into()));
        }
        let token = self.token().await?;
        let mut req = self.spotify.spclient_request(method, &format!("{API}/{path}"), &token).header("X-Spotify-Connection-Id", connection);
        if let Some(body) = body {
            req = req.body_json(&body)?;
        }
        let res = E::fetch(req).await?;
        if !res.is_success() {
            return Err(SpotifyError::ApiError(res.status, res.text()));
        }
        Ok(res.json().unwrap_or(Value::Null))
    }

    fn look(&self, cluster: &Value) {
        let now = view(cluster, &self.id());
        if now == View::default() && !cluster.is_object() {
            return;
        }
        locked(&self.seen).clone_from(&now);
        self.tell(News::Changed { view: now });
    }

    fn body(&self, reason: &str) -> Value {
        let mine = locked(&self.mine).clone();
        let heard = locked(&self.heard);
        let receive = self.config.receive;
        let now = E::now_ms();
        let song = |uri: &String| json!({ "uri": uri, "provider": "context" });
        let state = if mine.uri.is_empty() {
            json!({})
        } else {
            json!({
                "timestamp": now.to_string(),
                "context_uri": if mine.context.is_empty() { &mine.uri } else { &mine.context },
                "track": song(&mine.uri),
                "playback_id": format!("{:032x}", *locked(&self.since)),
                "playback_speed": 1.0,
                "position_as_of_timestamp": mine.position_ms.to_string(),
                "duration": mine.duration_ms.to_string(),
                "is_playing": true,
                "is_paused": mine.paused,
                "options": {
                    "shuffling_context": mine.shuffle,
                    "repeating_context": mine.repeat == Repeat::All,
                    "repeating_track": mine.repeat == Repeat::One,
                },
                "prev_tracks": mine.previous.iter().filter(|u| is_song(u)).map(song).collect::<Vec<_>>(),
                "next_tracks": mine.next.iter().filter(|u| is_song(u)).take(TOLD).map(song).collect::<Vec<_>>(),
            })
        };
        let mut body = json!({
            "member_type": "CONNECT_STATE",
            "put_state_reason": reason,
            "message_id": self.said.fetch_add(1, Ordering::Relaxed) + 1,
            "client_side_timestamp": now.to_string(),
            "is_active": receive && mine.active,
            "device": {
                "device_info": {
                    "can_play": receive,
                    "volume": (mine.volume.clamp(0.0, 1.0) * 65_535.0).round() as u32,
                    "name": self.config.name,
                    "device_id": self.id(),
                    "device_type": self.config.kind,
                    "device_software_version": env!("CARGO_PKG_VERSION"),
                    "brand": "Rustify",
                    "model": "Rustify",
                    "capabilities": {
                        "can_be_player": receive,
                        "hidden": !receive,
                        "is_controllable": receive,
                        "is_observable": true,
                        "needs_full_player_state": true,
                        "command_acks": receive,
                        "volume_steps": if receive { 64 } else { 0 },
                        "supported_types": ["audio/track", "audio/episode"],
                        "supports_command_request": true,
                        "supports_transfer_command": receive,
                        "supports_set_options_command": receive,
                        "supports_gzip_pushes": true,
                        "supports_playlist_v2": true,
                    },
                },
                "player_state": state,
            },
        });
        if mine.active {
            body["started_playing_at"] = json!(locked(&self.since).to_string());
        }
        if !heard.by.is_empty() {
            body["last_command_sent_by_device_id"] = json!(heard.by);
            body["last_command_message_id"] = json!(heard.number);
        }
        body
    }

    async fn put(&self, reason: &str) -> SpotifyResult<()> {
        let cluster = self.ask(Method::Put, &format!("devices/{}", self.id()), Some(self.body(reason))).await?;
        self.look(&cluster);
        Ok(())
    }

    /// What this device plays now. Nothing is told by one who only looks.
    pub async fn publish(&self, mut mine: Mine) -> SpotifyResult<()> {
        if !self.config.receive {
            return Ok(());
        }
        // A song the others cannot name: here something else is being listened to.
        mine.active &= is_song(&mine.uri);
        let was = std::mem::replace(&mut *locked(&self.mine), mine.clone());
        if mine.active && !was.active {
            *locked(&self.since) = E::now_ms();
        }
        if !mine.active && !was.active {
            return Ok(());
        }
        self.put(if mine.active { "PLAYER_STATE_CHANGED" } else { "BECAME_INACTIVE" }).await
    }

    /// Asks something of the device `to`: `transfer` (from the one that plays), `volume`, or one of its orders.
    pub async fn send(&self, to: &str, asked: &Value) -> SpotifyResult<()> {
        if to.is_empty() || !to.bytes().all(|b| b.is_ascii_alphanumeric() || b"_-".contains(&b)) {
            return Err(SpotifyError::InternalError("not a device".into()));
        }
        let me = self.id();
        let value = &asked["value"];
        let command = match text(&asked["what"]) {
            "transfer" => {
                let from = locked(&self.seen).devices.iter().find(|d| d.active).map_or(me, |d| d.id.clone());
                let body = json!({ "transfer_options": { "restore_paused": if asked["paused"] == true { "pause" } else { "resume" } } });
                return self.ask(Method::Post, &format!("connect/transfer/from/{from}/to/{to}"), Some(body)).await.map(drop);
            }
            "volume" => {
                let volume = (value.as_f64().unwrap_or(0.0).clamp(0.0, 1.0) * 65_535.0).round() as u32;
                return self.ask(Method::Put, &format!("connect/volume/from/{me}/to/{to}"), Some(json!({ "volume": volume }))).await.map(drop);
            }
            "pause" => json!({ "endpoint": "pause" }),
            "resume" => json!({ "endpoint": "resume" }),
            "next" => json!({ "endpoint": "skip_next" }),
            "previous" => json!({ "endpoint": "skip_prev" }),
            "seek" => json!({ "endpoint": "seek_to", "value": number(value).max(0) }),
            "shuffle" => json!({ "endpoint": "set_shuffling_context", "value": value == true }),
            "add" => json!({ "endpoint": "add_to_queue", "track": { "uri": value } }),
            "play" => json!({
                "endpoint": "play",
                "context": { "uri": asked["context"], "url": format!("context://{}", text(&asked["context"])) },
                "options": { "skip_to": { "track_uri": value }, "seek_to": number(&asked["positionMs"]) },
            }),
            other => return Err(SpotifyError::InternalError(format!("not something to ask: {other}"))),
        };
        self.ask(Method::Post, &format!("player/command/from/{me}/to/{to}"), Some(json!({ "command": command }))).await.map(drop)
    }

    async fn run(self: Arc<Self>) {
        let mut wait = RETRY;
        loop {
            let why = match self.connected().await {
                Ok(()) => {
                    wait = RETRY;
                    "closed".to_owned()
                }
                Err(SpotifyError::NotAuthenticated) => "signed out".to_owned(),
                Err(e) => e.to_string(),
            };
            let was = std::mem::take(&mut *locked(&self.connection));
            // The address of the socket carries the session: it is in no message of ours, and never in this one.
            E::log(LogLevel::Info, "connect", &why);
            if !was.is_empty() || wait == RETRY {
                self.tell(News::Closed { why });
            }
            tokio::time::sleep(wait).await;
            wait = (wait * 2).min(RETRY_MAX);
        }
    }

    /// One connection, from its beginning to its end.
    async fn connected(&self) -> SpotifyResult<()> {
        let gone = |why: &str| SpotifyError::NetworkError(why.to_owned());
        let token = self.token().await?;
        let address = url::Url::parse_with_params(&self.dealer, [("access_token", token.as_str())]).map_err(|_| gone("no address"))?;
        let socket = tokio::time::timeout(OPEN_WITHIN, crate::friends::relay::connect(address.as_str())).await;
        let mut socket = socket.map_err(|_| gone("no answer"))?.map_err(|_| gone("the dealer refused"))?;
        let mut ping = tokio::time::interval(PING);
        ping.reset();
        let mut quiet = 0;
        loop {
            let message = tokio::select! {
                _ = ping.tick() => {
                    quiet += 1;
                    if quiet > 2 {
                        return Err(gone("gone quiet"));
                    }
                    socket.send(Message::text(r#"{"type":"ping"}"#)).await.map_err(|_| gone("cut"))?;
                    continue;
                }
                message = socket.next() => message,
            };
            quiet = 0;
            let said: Value = match message {
                Some(Ok(Message::Text(text))) => match serde_json::from_str(&text) {
                    Ok(said) => said,
                    Err(_) => continue,
                },
                Some(Ok(Message::Close(_))) | None => return Ok(()),
                Some(Ok(_)) => continue,
                Some(Err(_)) => return Err(gone("cut")),
            };
            match text(&said["type"]) {
                "message" => {
                    let id = text(&said["headers"]["Spotify-Connection-Id"]);
                    if id.is_empty() {
                        self.told(&said).await;
                    } else {
                        id.clone_into(&mut locked(&self.connection));
                        self.put("NEW_CONNECTION").await?;
                        self.tell(News::Open);
                    }
                }
                "request" => {
                    let done = self.asked(&said);
                    let answer = json!({ "type": "reply", "key": said["key"], "payload": { "success": done } });
                    socket.send(Message::text(answer.to_string())).await.map_err(|_| gone("cut"))?;
                }
                "ping" => socket.send(Message::text(r#"{"type":"pong"}"#)).await.map_err(|_| gone("cut"))?,
                _ => {}
            }
        }
    }

    async fn told(&self, said: &Value) {
        let about = text(&said["uri"]);
        let payload = opened(&said["payloads"][0]);
        if about.starts_with("hm://connect-state/v1/cluster") {
            let update = payload.and_then(|p| serde_json::from_slice::<Value>(&p).ok()).filter(|u| u["cluster"].is_object());
            match update {
                Some(update) => self.look(&update["cluster"]),
                // Not in JSON, as it is for the other players: then it is only a word that something changed.
                None => {
                    if let Ok(cluster) = self.ask(Method::Get, &format!("cluster?device_id={}", self.id()), None).await {
                        self.look(&cluster);
                    }
                }
            }
        } else if about.starts_with("hm://connect-state/v1/connect/volume") {
            if let Some(volume) = payload.and_then(|p| asked_volume(&p)).filter(|_| self.config.receive) {
                self.tell(News::Asked { order: Order { what: "volume".into(), volume, ..Order::default() } });
            }
        }
    }

    /// Whether it will be done.
    fn asked(&self, said: &Value) -> bool {
        let about = text(&said["message_ident"]);
        if about.ends_with("/ping") {
            return true;
        }
        if !self.config.receive || !about.ends_with("/player/command") {
            return false;
        }
        let payload = &said["payload"];
        let body = match payload.get("compressed") {
            Some(coded) => opened(coded).and_then(|b| serde_json::from_slice(&b).ok()),
            None => Some(payload.clone()),
        };
        let Some(body): Option<Value> = body else { return false };
        let Some(order) = order(&body["command"], locked(&self.seen).playing.as_ref()) else {
            E::log(LogLevel::Info, "connect", &format!("an order not known: {}", text(&body["command"]["endpoint"])));
            return false;
        };
        *locked(&self.heard) = Heard { by: text(&body["sent_by_device_id"]).to_owned(), number: number(&body["message_id"]) };
        self.tell(News::Asked { order });
        true
    }

    async fn leave(&self) {
        if let Some(task) = locked(&self.task).take() {
            task.abort();
        }
        let _ = tokio::time::timeout(Duration::from_secs(4), self.ask(Method::Delete, &format!("devices/{}", self.id()), None)).await;
        locked(&self.connection).clear();
    }
}

static SESSION: Mutex<Option<Arc<Session<Real>>>> = Mutex::new(None);

fn current() -> Result<Arc<Session<Real>>, SpotifyError> {
    locked(&SESSION).clone().ok_or_else(|| SpotifyError::NetworkError("not connected".into()))
}

pub async fn join(config: Config) -> Result<(), String> {
    leave().await;
    *locked(&SESSION) = Some(Session::open(config, get_spotify_client())?);
    Ok(())
}

pub async fn poll(timeout_ms: u64) -> Vec<News> {
    match current() {
        Ok(session) => session.poll(timeout_ms).await,
        Err(_) => Vec::new(),
    }
}

pub async fn publish(mine: Mine) -> SpotifyResult<()> {
    current()?.publish(mine).await
}

pub async fn send(to: &str, asked: &Value) -> SpotifyResult<()> {
    current()?.send(to, asked).await
}

pub async fn leave() {
    let before = locked(&SESSION).take();
    if let Some(before) = before {
        before.leave().await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    const SONG: &str = "spotify:track:3zOYmiNOuyDL0ClxJcEJ0T";
    const OTHER: &str = "spotify:track:0000000000000000000001";

    fn cluster() -> Value {
        json!({
            "active_device_id": "phone",
            "server_timestamp_ms": "12000",
            "device": {
                "phone": { "name": "Phone", "device_type": "SMARTPHONE", "can_play": true, "volume": 65535, "capabilities": { "volume_steps": 64 } },
                "tv": { "name": "A television", "device_type": "TV", "can_play": true, "capabilities": { "disable_volume": true, "volume_steps": 64 } },
                "hobs_x": { "name": "Web Player", "capabilities": { "hidden": true } },
            },
            "player_state": {
                "timestamp": "10000", "position_as_of_timestamp": "5000", "duration": "200000", "is_playing": true, "playback_speed": 1.0,
                "context_uri": "spotify:album:x",
                "track": { "uri": SONG, "metadata": { "title": "A song", "artist_name": "Somebody", "image_url": "spotify:image:ab67" } },
                "next_tracks": [{ "uri": OTHER }, { "uri": "spotify:delimiter" }],
                "options": { "shuffling_context": true, "repeating_context": true, "repeating_track": false },
            },
        })
    }

    #[test]
    fn the_others_are_read() {
        let v = view(&cluster(), "me");
        assert_eq!(v.devices.iter().map(|d| (d.id.as_str(), d.active, d.volume)).collect::<Vec<_>>(), [("phone", true, Some(1.0)), ("tv", false, None)]);
        let p = v.playing.unwrap();
        assert_eq!((p.position_ms, p.paused, p.shuffle, p.repeat), (7000, false, true, Repeat::All));
        assert_eq!((p.image.as_str(), p.next), ("https://i.scdn.co/image/ab67", vec![OTHER.to_owned()]));
        assert_eq!(view(&json!({}), "me"), View::default());
    }

    #[test]
    fn orders_are_read_and_what_is_not_one_is_refused() {
        let play = order(&json!({ "endpoint": "play", "context": { "uri": "spotify:album:x", "pages": [{ "tracks": [{ "uri": SONG }] }] },
            "options": { "skip_to": { "track_uri": SONG, "track_index": 3 }, "seek_to": 4120, "player_options_override": { "repeating_track": true } } }), None).unwrap();
        assert_eq!((play.what.as_str(), play.uri.as_str(), play.index, play.position_ms, play.repeat), ("play", SONG, Some(3), 4120, Some(Repeat::One)));
        assert_eq!(play.tracks, [SONG]);

        let now = view(&cluster(), "me").playing;
        let here = order(&json!({ "endpoint": "transfer", "data": "…" }), now.as_ref()).unwrap();
        assert_eq!((here.what.as_str(), here.uri.as_str(), here.position_ms, here.paused), ("play", SONG, 7000, false));
        assert_eq!(here.tracks, [SONG, OTHER]);
        assert_eq!(order(&json!({ "endpoint": "transfer" }), None), None, "nothing was playing");

        assert_eq!(order(&json!({ "endpoint": "seek_to", "value": "900" }), None).unwrap().position_ms, 900);
        assert_eq!(order(&json!({ "endpoint": "set_shuffling_context" }), None), None);
        assert_eq!(order(&json!({ "endpoint": "add_to_queue", "track": { "uri": "spotify:local:a:b:c:1" } }), None), None);
        assert_eq!(order(&json!({ "endpoint": "something_new" }), None), None);
    }

    #[test]
    fn a_payload_is_opened_however_it_comes() {
        use std::io::Write;
        let mut gz = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        gz.write_all(b"{\"a\":1}").unwrap();
        let packed = STANDARD.encode(gz.finish().unwrap());
        for payload in [json!({ "a": 1 }), json!(STANDARD.encode("{\"a\":1}")), json!(packed)] {
            assert_eq!(opened(&payload).unwrap(), b"{\"a\":1}");
        }
        assert_eq!(opened(&json!("not base64!")), None);
        assert_eq!(asked_volume(br#"{"volume":65535}"#), Some(1.0));
        assert_eq!(asked_volume(&[0x08, 0xff, 0xff, 0x03, 0x2a]), Some(1.0));
        assert_eq!(asked_volume(&[0x2a, 0x00]), Some(0.0));
        assert_eq!(asked_volume(&[0x08, 0xff, 0xff, 0xff, 0xff, 0xff]), None);
    }

    fn requests() -> Vec<(Method, String, Value)> {
        let state = mock::state();
        state.requests.iter().map(|r| (r.method, r.url.replace("https://spclient.wg.spotify.com/connect-state/v1/", ""), r.body.as_deref().and_then(|b| serde_json::from_slice(b).ok()).unwrap_or_default())).collect()
    }

    /// A dealer that says hello, then each of `says`, and gives back what it is answered.
    async fn dealer(says: Vec<Value>) -> (String, tokio::sync::mpsc::Receiver<Value>) {
        let door = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("ws://{}/", door.local_addr().unwrap());
        let (heard, answers) = tokio::sync::mpsc::channel(8);
        tokio::spawn(async move {
            let (tcp, _) = door.accept().await.unwrap();
            let mut socket = tokio_tungstenite::accept_async(tcp).await.unwrap();
            let hello = json!({ "type": "message", "uri": "hm://pusher/v1/connections/x", "headers": { "Spotify-Connection-Id": "abc" } });
            for say in std::iter::once(hello).chain(says) {
                socket.send(Message::text(say.to_string())).await.unwrap();
            }
            while let Some(Ok(Message::Text(text))) = socket.next().await {
                let _ = heard.send(serde_json::from_str(&text).unwrap()).await;
            }
        });
        (url, answers)
    }

    fn config(dealer: String, receive: bool) -> Config {
        Config { name: "Kitchen".into(), id: "0123456789abcdef0123456789abcdef01234567".into(), kind: "COMPUTER".into(), receive, dealer: Some(dealer) }
    }

    async fn until(session: &Session<MockEnv>, mut good: impl FnMut(&News) -> bool) -> News {
        for _ in 0..50 {
            if let Some(news) = session.poll(200).await.into_iter().find(&mut good) {
                return news;
            }
        }
        panic!("it was never said");
    }

    #[tokio::test]
    async fn it_appears_obeys_and_says_what_it_plays() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://spclient.wg.spotify.com/connect-state/v1/", HttpResponse::ok(cluster().to_string()));
        let command = json!({ "message_id": 7, "sent_by_device_id": "phone", "command": { "endpoint": "pause" } });
        let (url, mut answers) = dealer(vec![
            json!({ "type": "request", "key": "k1", "message_ident": "hm://connect-state/v1/player/command", "payload": { "compressed": STANDARD.encode(command.to_string()) } }),
            json!({ "type": "request", "key": "k2", "message_ident": "hm://connect-state/v1/player/command", "payload": { "command": { "endpoint": "dance" } } }),
        ]).await;
        let session = Session::open(config(url, true), Box::leak(Box::new(SpotifyClient::<MockEnv>::signed_in("t")))).unwrap();
        assert_eq!(answers.recv().await.unwrap(), json!({ "type": "reply", "key": "k1", "payload": { "success": true } }));
        assert_eq!(answers.recv().await.unwrap()["payload"]["success"], false);
        let News::Asked { order } = until(&session, |n| matches!(n, News::Asked { .. })).await else { unreachable!() };
        assert_eq!(order.what, "pause");

        session.publish(Mine { active: true, uri: SONG.into(), position_ms: 10, next: vec![OTHER.into(), "local:x".into()], volume: 0.5, ..Mine::default() }).await.unwrap();
        let sent = requests();
        assert_eq!((sent[0].0, sent[0].1.as_str()), (Method::Put, "devices/0123456789abcdef0123456789abcdef01234567"));
        assert_eq!(sent[0].2["device"]["device_info"]["capabilities"]["hidden"], false);
        let last = &sent.last().unwrap().2;
        assert_eq!((&last["is_active"], &last["last_command_message_id"]), (&json!(true), &json!(7)));
        assert_eq!(last["device"]["player_state"]["track"]["uri"], SONG);
        assert_eq!(last["device"]["player_state"]["next_tracks"].as_array().unwrap().len(), 1);

        // Then a song of its own that Spotify does not have: it is no longer the one that plays.
        session.publish(Mine { active: true, uri: "local:x".into(), ..Mine::default() }).await.unwrap();
        assert_eq!(requests().last().unwrap().2["put_state_reason"], "BECAME_INACTIVE");
        session.leave().await;
        assert_eq!(requests().last().unwrap().0, Method::Delete);
    }

    #[tokio::test]
    async fn who_only_looks_is_hidden_and_drives_the_others_once() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://spclient.wg.spotify.com/connect-state/v1/devices/", HttpResponse::ok(cluster().to_string()));
        mock::on_prefix("https://spclient.wg.spotify.com/connect-state/v1/player/", HttpResponse { status: 502, headers: vec![], body: vec![] });
        mock::on_prefix("https://spclient.wg.spotify.com/connect-state/v1/connect/", HttpResponse::ok("{}"));
        let (url, _answers) = dealer(vec![]).await;
        let session = Session::open(config(url, false), Box::leak(Box::new(SpotifyClient::<MockEnv>::signed_in("t")))).unwrap();
        until(&session, |n| matches!(n, News::Open)).await;
        let me = "hobs_0123456789abcdef0123456789abcdef012";
        assert!(session.send("phone", &json!({ "what": "next" })).await.is_err());
        session.send("tv", &json!({ "what": "transfer" })).await.unwrap();
        session.send("phone", &json!({ "what": "volume", "value": 0.5 })).await.unwrap();
        assert!(session.send("../x", &json!({ "what": "next" })).await.is_err());
        session.publish(Mine { active: true, uri: SONG.into(), ..Mine::default() }).await.unwrap();
        let sent = requests();
        assert_eq!(sent.iter().map(|r| r.1.clone()).collect::<Vec<_>>(), [
            format!("devices/{me}"),
            format!("player/command/from/{me}/to/phone"),
            "connect/transfer/from/phone/to/tv".into(),
            format!("connect/volume/from/{me}/to/phone"),
        ]);
        assert_eq!(sent[0].2["device"]["device_info"]["capabilities"]["hidden"], true);
        session.leave().await;
    }
}
