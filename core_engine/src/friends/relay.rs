// core_engine/src/friends/relay.rs
//
// A connection to a relay: it keeps the envelopes for me until I am there to take them, and takes mine for others. It comes
// back by itself when it drops, and tells who I am (NIP-42) only to a relay that asks before giving or taking.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;

use serde_json::{json, Value};
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::TcpStream;
use tokio::sync::{mpsc, oneshot};
use tokio::task::JoinHandle;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::WebSocketStream;

use super::nostr::{Event, Me, AUTH, PASSING, WRAP};

fn note(text: &str) {
    use crate::env::Env;
    crate::env::android::AndroidEnv::log(crate::env::LogLevel::Info, "friends", text);
}

const RETRY: Duration = Duration::from_secs(3);
/// While it cannot be reached at all: a phone in a tunnel should not wake its radio every three seconds.
const RETRY_MAX: Duration = Duration::from_secs(60);
const OPEN_WITHIN: Duration = Duration::from_secs(10);
const PING: Duration = Duration::from_secs(45);
/// An envelope is a text of 64 KiB at most, twice wrapped.
const MOST_BYTES: usize = 512 * 1024;
/// A relay gives the newest few hundred and no more: after this many, there may be older ones to ask for.
const PAGE: usize = 100;
/// Envelopes are dated up to two days before they are sent.
const BEFORE: u64 = 2 * 86_400 + 3_600;

pub enum Heard {
    Open(String),
    Closed(String),
    Envelope(Box<Event>),
}

struct Post {
    event: Event,
    taken: oneshot::Sender<bool>,
}

pub struct Relay {
    post: mpsc::Sender<Post>,
    task: JoinHandle<()>,
}

impl Drop for Relay {
    fn drop(&mut self) {
        self.task.abort();
    }
}

/// `wss://…` as relays are written; `ws://` only for one of my own, in my house.
pub fn address(text: &str, mine: bool) -> Option<String> {
    let url = url::Url::parse(text.trim()).ok()?;
    let safe = url.scheme() == "wss" || mine && url.scheme() == "ws";
    (safe && url.host().is_some() && url.username().is_empty() && text.len() <= 200).then(|| url.to_string().trim_end_matches('/').to_string())
}

impl Relay {
    /// `since`, when it is one of mine: from when what is for me is asked for, in seconds; 0 for all there is.
    pub fn open(url: String, me: Arc<Me>, since: Option<Arc<AtomicU64>>, heard: mpsc::Sender<Heard>) -> Self {
        let (post, posts) = mpsc::channel(64);
        Self { post, task: tokio::spawn(run(url, me, since, heard, posts)) }
    }

    /// Whether the relay says it has it.
    pub async fn post(&self, event: Event, within: Duration) -> bool {
        let (taken, answer) = oneshot::channel();
        if self.post.try_send(Post { event, taken }).is_err() {
            return false;
        }
        matches!(tokio::time::timeout(within, answer).await, Ok(Ok(true)))
    }
}

async fn run(url: String, me: Arc<Me>, since: Option<Arc<AtomicU64>>, heard: mpsc::Sender<Heard>, mut posts: mpsc::Receiver<Post>) {
    let mut wait = RETRY;
    loop {
        match tokio::time::timeout(OPEN_WITHIN, connect(&url)).await {
            Ok(Ok(socket)) => {
                wait = RETRY;
                if heard.send(Heard::Open(url.clone())).await.is_err() {
                    return;
                }
                let why = talk(socket, &url, &me, since.as_deref(), &heard, &mut posts).await;
                note(&format!("relay {url}: {why}"));
                let _ = heard.send(Heard::Closed(url.clone())).await;
            }
            Ok(Err(e)) => note(&format!("relay {url}: {e}")),
            Err(_) => note(&format!("relay {url}: no answer")),
        }
        tokio::time::sleep(wait).await;
        wait = (wait * 2).min(RETRY_MAX);
    }
}

trait Wire: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Wire for T {}

async fn connect(url: &str) -> Result<WebSocketStream<Box<dyn Wire>>, String> {
    let parsed = url::Url::parse(url).map_err(|e| e.to_string())?;
    let host = parsed.host_str().ok_or("no host")?.to_string();
    let port = parsed.port_or_known_default().ok_or("no port")?;
    let tcp = TcpStream::connect((host.trim_matches(['[', ']']), port)).await.map_err(|e| e.to_string())?;
    let _ = tcp.set_nodelay(true);
    let wire: Box<dyn Wire> = if parsed.scheme() == "wss" {
        let name = rustls::pki_types::ServerName::try_from(host).map_err(|e| e.to_string())?;
        let tls = tokio_rustls::TlsConnector::from(Arc::new(crate::jam::session::tls_config()));
        Box::new(tls.connect(name, tcp).await.map_err(|e| e.to_string())?)
    } else {
        Box::new(tcp)
    };
    let config = tokio_tungstenite::tungstenite::protocol::WebSocketConfig::default().max_message_size(Some(MOST_BYTES)).max_frame_size(Some(MOST_BYTES));
    tokio_tungstenite::client_async_with_config(url, wire, Some(config)).await.map(|(socket, _)| socket).map_err(|e| e.to_string())
}

/// Until it ends, and why.
async fn talk(mut socket: WebSocketStream<Box<dyn Wire>>, url: &str, me: &Me, since: Option<&AtomicU64>, heard: &mpsc::Sender<Heard>, posts: &mut mpsc::Receiver<Post>) -> String {
    use futures_util::{SinkExt, StreamExt};

    let ask = |since: &AtomicU64| {
        let mut filter = json!({ "kinds": [WRAP, PASSING], "#p": [me.id] });
        let from = since.load(Ordering::Relaxed);
        if from > BEFORE {
            filter["since"] = json!(from - BEFORE);
        }
        Message::text(json!(["REQ", "me", filter]).to_string())
    };
    if let Some(since) = since {
        if let Err(e) = socket.send(ask(since)).await {
            return e.to_string();
        }
    }
    // Of what is given at the start: how many in this page, and the date of the oldest.
    let (mut given, mut oldest, mut asked_until) = (0, u64::MAX, u64::MAX);
    let mut waiting: HashMap<String, Post> = HashMap::new();
    let mut challenge = String::new();
    // Said who I am, or about to: once for each challenge.
    let mut told = false;
    let mut ping = tokio::time::interval(PING);
    ping.reset();
    let mut quiet = 0;
    loop {
        let mut say = Vec::new();
        tokio::select! {
            post = posts.recv() => {
                let Some(post) = post else { return "no longer wanted".into() };
                waiting.retain(|_, p| !p.taken.is_closed());
                say.push(Message::text(json!(["EVENT", post.event]).to_string()));
                waiting.insert(post.event.id.clone(), post);
            }
            _ = ping.tick() => {
                quiet += 1;
                if quiet > 2 {
                    return "gone quiet".into();
                }
                say.push(Message::Ping(Vec::new().into()));
            }
            message = socket.next() => {
                quiet = 0;
                let text = match message {
                    Some(Ok(Message::Text(text))) => text,
                    Some(Ok(Message::Close(_))) | None => return "closed".into(),
                    Some(Ok(_)) => continue,
                    Some(Err(e)) => return e.to_string(),
                };
                let Ok(Value::Array(said)) = serde_json::from_str::<Value>(&text) else { continue };
                let word = |i: usize| said.get(i).and_then(Value::as_str).unwrap_or_default();
                let mut wants_name = false;
                match word(0) {
                    "EVENT" => {
                        if let Some(event) = said.get(2).and_then(|e| serde_json::from_value::<Event>(e.clone()).ok()) {
                            given += 1;
                            oldest = oldest.min(event.created_at);
                            if heard.send(Heard::Envelope(Box::new(event))).await.is_err() {
                                return "nobody listens".into();
                            }
                        }
                    }
                    "EOSE" if word(1) == "me" || word(1) == "old" => {
                        if given >= PAGE && oldest < asked_until {
                            asked_until = oldest;
                            let mut filter = json!({ "kinds": [WRAP], "#p": [me.id], "until": oldest });
                            let from = since.map_or(0, |s| s.load(Ordering::Relaxed)).saturating_sub(BEFORE);
                            if from > 0 {
                                filter["since"] = json!(from);
                            }
                            say.push(Message::text(json!(["REQ", "old", filter]).to_string()));
                        } else if word(1) == "old" {
                            say.push(Message::text(r#"["CLOSE","old"]"#));
                        }
                        given = 0;
                    }
                    "OK" => {
                        let taken = said.get(2).and_then(Value::as_bool).unwrap_or(false);
                        // `duplicate:` is having it already.
                        if taken || !word(3).starts_with("auth-required") {
                            if let Some(post) = waiting.remove(word(1)) {
                                let _ = post.taken.send(taken || word(3).starts_with("duplicate"));
                            }
                        } else {
                            wants_name = true;
                        }
                    }
                    "CLOSED" => wants_name = word(2).starts_with("auth-required"),
                    "AUTH" => {
                        challenge = word(1).to_string();
                        told = false;
                        // One of mine is going to ask anyway before it gives me what is for me.
                        wants_name = since.is_some();
                    }
                    "NOTICE" => note(&format!("relay {url} says: {}", word(1))),
                    _ => {}
                }
                if wants_name && !told && !challenge.is_empty() {
                    told = true;
                    let tags = vec![vec!["relay".into(), url.into()], vec!["challenge".into(), challenge.clone()]];
                    say.push(Message::text(json!(["AUTH", me.sign(super::now_s(), AUTH, tags, String::new())]).to_string()));
                    // And again what it had refused.
                    say.extend(since.map(ask));
                    say.extend(waiting.values().map(|p| Message::text(json!(["EVENT", p.event]).to_string())));
                }
            }
        }
        for message in say {
            if let Err(e) = socket.send(message).await {
                return e.to_string();
            }
        }
    }
}

/// A relay for the tests: keeps what it is given, and gives each only what is for them.
#[cfg(test)]
pub mod fake {
    use super::*;
    use futures_util::{SinkExt, StreamExt};
    use std::sync::Mutex;
    use tokio::sync::broadcast;

    pub struct Fake {
        pub url: String,
        pub kept: Arc<Mutex<Vec<Event>>>,
        task: JoinHandle<()>,
    }

    impl Drop for Fake {
        fn drop(&mut self) {
            self.task.abort();
        }
    }

    /// With `asks`, whoever has not proved who they are gets nothing and leaves nothing.
    pub async fn open(asks: bool) -> Fake {
        open_at("127.0.0.1:0", asks).await
    }

    pub async fn open_at(at: &str, asks: bool) -> Fake {
        let door = tokio::net::TcpListener::bind(at).await.unwrap();
        let url = format!("ws://{}", door.local_addr().unwrap());
        let kept: Arc<Mutex<Vec<Event>>> = Arc::default();
        let (all, _) = broadcast::channel::<Event>(256);
        let (k, u) = (kept.clone(), url.clone());
        let task = tokio::spawn(async move {
            while let Ok((tcp, _)) = door.accept().await {
                tokio::spawn(serve(tcp, k.clone(), all.clone(), asks, u.clone()));
            }
        });
        Fake { url, kept, task }
    }

    async fn serve(tcp: TcpStream, kept: Arc<Mutex<Vec<Event>>>, all: broadcast::Sender<Event>, asks: bool, url: String) {
        let Ok(mut socket) = tokio_tungstenite::accept_async(tcp).await else { return };
        let mut news = all.subscribe();
        let (mut who, mut wants) = (None::<String>, None::<String>);
        if asks {
            let _ = socket.send(Message::text(r#"["AUTH","prove it"]"#)).await;
        }
        loop {
            let mut say: Vec<Value> = Vec::new();
            tokio::select! {
                event = news.recv() => match event {
                    Ok(e) if wants.is_some() && e.tag("p") == wants.as_deref() => say.push(json!(["EVENT", "me", e])),
                    Ok(_) => {}
                    Err(_) => return,
                },
                message = socket.next() => {
                    let text = match message {
                        Some(Ok(Message::Text(text))) => text,
                        Some(Ok(Message::Ping(_) | Message::Pong(_))) => continue,
                        _ => return,
                    };
                    let said: Vec<Value> = serde_json::from_str(&text).unwrap();
                    match said[0].as_str().unwrap() {
                        "AUTH" => {
                            let e: Event = serde_json::from_value(said[1].clone()).unwrap();
                            let good = e.is_signed() && e.kind == AUTH && e.tag("challenge") == Some("prove it") && e.tag("relay") == Some(url.as_str());
                            who = good.then_some(e.pubkey);
                            say.push(json!(["OK", e.id, good, ""]));
                        }
                        "REQ" if asks && who.is_none() => say.push(json!(["CLOSED", "me", "auth-required: who are you?"])),
                        "REQ" => {
                            let me = said[2]["#p"][0].as_str().unwrap().to_string();
                            let since = said[2]["since"].as_u64().unwrap_or(0);
                            let until = said[2]["until"].as_u64().unwrap_or(u64::MAX);
                            let mut old: Vec<Event> = kept.lock().unwrap().iter().filter(|e| e.tag("p") == Some(me.as_str()) && (since..=until).contains(&e.created_at)).cloned().collect();
                            if old.len() > PAGE {
                                old.sort_by_key(|e| std::cmp::Reverse(e.created_at));
                                old.truncate(PAGE);
                            }
                            say.extend(old.iter().map(|e| json!(["EVENT", said[1], e])));
                            say.push(json!(["EOSE", said[1]]));
                            wants = Some(me);
                        }
                        "EVENT" => {
                            let e: Event = serde_json::from_value(said[1].clone()).unwrap();
                            if asks && who.is_none() {
                                say.push(json!(["OK", e.id, false, "auth-required: who are you?"]));
                            } else {
                                assert!(e.is_signed());
                                say.push(json!(["OK", e.id, true, ""]));
                                if e.kind == WRAP {
                                    kept.lock().unwrap().push(e.clone());
                                }
                                let _ = all.send(e);
                            }
                        }
                        _ => {}
                    }
                }
            }
            for s in say {
                if socket.send(Message::text(s.to_string())).await.is_err() {
                    return;
                }
            }
        }
    }
}
