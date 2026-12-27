// server/src/mcp.rs
//
// MCP for AI agents, on the server (docs serie-4.x/34). The player is the page someone has open, not
// this process, so an agent's message is handed to that page and the page's answer handed back: the
// tools are the very ones the desktop serves (`mcp/McpTools.kt`).
//
//   agent  -- POST /mcp, Bearer token -->  server  <-- GET /api/mcp/next (long poll) --  page
//                                                  <-- POST /api/mcp/answer/{id} ------
//
// Off until the interface turns it on. `/mcp` is outside the session (an agent has no cookie) and
// opens with its own token and nothing else; everything under `/api/mcp` needs the session. A page
// on another site cannot send the token, and one that tries is refused by its `Origin` first.

use std::collections::{HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, PoisonError};
use std::time::{Duration, Instant};

use axum::body::Bytes;
use axum::extract::{Path as UrlPath, Query, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::{json, Value};
use tokio::sync::{oneshot, Notify};

use crate::{auth, App};

const TOKEN_FILE: &str = "mcp-token";
/// How long a page's request for work is held open.
const POLL: Duration = Duration::from_secs(25);
/// A page not heard from for this long is closed.
const GONE: Duration = Duration::from_secs(40);
/// How long the page has to answer.
const CALL: Duration = Duration::from_secs(60);
const MAX_WAITING: usize = 32;
pub const MAX_BODY: usize = 1024 * 1024;

/// The page the agents are talking to. One at a time: two would each do half of what was asked.
struct Holder {
    page: String,
    playing: bool,
    seen: Instant,
}

#[derive(Default)]
struct Relay {
    holder: Option<Holder>,
    pending: VecDeque<(u64, String)>,
    waiting: HashMap<u64, oneshot::Sender<String>>,
}

impl Relay {
    fn open(&self) -> bool {
        self.holder.as_ref().is_some_and(|h| h.seen.elapsed() < GONE)
    }

    /// Whether `page` is the one to answer. It stays the first to ask until it goes away, unless
    /// another is playing and it is not: that is the one with the music.
    fn claim(&mut self, page: &str, playing: bool) -> bool {
        let mine = match &self.holder {
            Some(h) if self.open() => h.page == page || (playing && !h.playing),
            _ => true,
        };
        if mine {
            self.holder = Some(Holder { page: page.to_string(), playing, seen: Instant::now() });
        }
        mine
    }
}

pub struct Mcp {
    file: PathBuf,
    token: Mutex<Option<String>>,
    relay: Mutex<Relay>,
    arrived: Notify,
    next_id: AtomicU64,
}

impl Mcp {
    pub fn load(data: &Path) -> Self {
        let file = data.join(TOKEN_FILE);
        let token = std::fs::read_to_string(&file).ok().map(|t| t.trim().to_string()).filter(|t| !t.is_empty());
        Mcp { file, token: Mutex::new(token), relay: Mutex::default(), arrived: Notify::new(), next_id: AtomicU64::new(1) }
    }

    fn token(&self) -> Option<String> {
        self.token.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }

    /// On makes a new token, off forgets it: whoever had the old one is out either way.
    fn set(&self, enabled: bool) -> std::io::Result<()> {
        let mut token = self.token.lock().unwrap_or_else(PoisonError::into_inner);
        if enabled == token.is_some() {
            return Ok(());
        }
        if enabled {
            let new = auth::random_text()?;
            auth::write_private(&self.file, &new)?;
            *token = Some(new);
        } else {
            std::fs::remove_file(&self.file)?;
            *token = None;
        }
        Ok(())
    }

    fn state(&self) -> Value {
        let token = self.token();
        json!({ "enabled": token.is_some(), "token": token })
    }

    /// Hands `message` to the page and waits for what it says; `None` when no page is there or it did
    /// not answer in time.
    async fn ask(&self, message: String) -> Option<String> {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let answer = {
            let mut relay = self.relay.lock().unwrap_or_else(PoisonError::into_inner);
            if !relay.open() || relay.waiting.len() >= MAX_WAITING {
                return None;
            }
            let (tell, answer) = oneshot::channel();
            relay.waiting.insert(id, tell);
            relay.pending.push_back((id, message));
            answer
        };
        self.arrived.notify_waiters();
        let answer = tokio::time::timeout(CALL, answer).await;
        let mut relay = self.relay.lock().unwrap_or_else(PoisonError::into_inner);
        relay.waiting.remove(&id);
        relay.pending.retain(|(waiting, _)| *waiting != id);
        answer.ok()?.ok()
    }

    /// The next message for `page`, waiting for one up to [`POLL`].
    async fn next(&self, page: &str, playing: bool) -> Option<(u64, String)> {
        let deadline = tokio::time::Instant::now() + POLL;
        loop {
            // Registered before looking, or a message that arrives in between would wait for the next poll.
            let arrived = self.arrived.notified();
            tokio::pin!(arrived);
            arrived.as_mut().enable();
            {
                let mut relay = self.relay.lock().unwrap_or_else(PoisonError::into_inner);
                if relay.claim(page, playing) {
                    if let Some(message) = relay.pending.pop_front() {
                        return Some(message);
                    }
                }
            }
            if tokio::time::timeout_at(deadline, arrived).await.is_err() {
                return None;
            }
        }
    }

    fn answer(&self, id: u64, text: String) -> bool {
        let waiting = self.relay.lock().unwrap_or_else(PoisonError::into_inner).waiting.remove(&id);
        waiting.is_some_and(|tell| tell.send(text).is_ok())
    }
}

fn json_body(status: StatusCode, body: String) -> Response {
    (status, [(header::CONTENT_TYPE, "application/json"), (header::CACHE_CONTROL, "no-store")], body).into_response()
}

/// `GET /api/mcp`: whether it is on, and the token for the agent's configuration.
pub async fn state(State(app): State<App>) -> Response {
    json_body(StatusCode::OK, app.mcp.state().to_string())
}

/// `POST /api/mcp` `{"enabled": bool}`.
pub async fn set(State(app): State<App>, body: Bytes) -> Response {
    let Some(enabled) = serde_json::from_slice::<Value>(&body).ok().and_then(|v| v.get("enabled")?.as_bool()) else {
        return StatusCode::BAD_REQUEST.into_response();
    };
    match app.mcp.set(enabled) {
        Ok(()) => state(State(app)).await,
        Err(e) => {
            tracing::warn!("the MCP token could not be written: {e}");
            StatusCode::INTERNAL_SERVER_ERROR.into_response()
        }
    }
}

/// `GET /api/mcp/next?page=…&playing=…`: what an agent sent, for the page to answer; 204 when nothing came.
pub async fn next(State(app): State<App>, Query(query): Query<HashMap<String, String>>) -> Response {
    let Some(page) = query.get("page").filter(|p| !p.is_empty() && p.len() <= 64) else {
        return StatusCode::BAD_REQUEST.into_response();
    };
    if app.mcp.token().is_none() {
        return StatusCode::GONE.into_response();
    }
    match app.mcp.next(page, query.get("playing").is_some_and(|p| p == "true")).await {
        Some((id, message)) => json_body(StatusCode::OK, json!({ "id": id, "message": message }).to_string()),
        None => StatusCode::NO_CONTENT.into_response(),
    }
}

/// `POST /api/mcp/answer/{id}`: the page's answer, empty for a notification.
pub async fn answer(State(app): State<App>, UrlPath(id): UrlPath<u64>, body: String) -> Response {
    if app.mcp.answer(id, body) { StatusCode::NO_CONTENT } else { StatusCode::NOT_FOUND }.into_response()
}

/// A program sends no `Origin`; a page of this same server may. Any other page is refused.
fn own_origin(headers: &HeaderMap) -> bool {
    let Some(origin) = headers.get(header::ORIGIN) else { return true };
    let host = headers.get(header::HOST).and_then(|h| h.to_str().ok()).unwrap_or("");
    origin.to_str().ok().and_then(|o| o.split_once("://")).is_some_and(|(_, from)| !host.is_empty() && from == host)
}

/// `POST /mcp`: an agent's JSON-RPC message (MCP's Streamable HTTP, without streams or sessions).
pub async fn serve(State(app): State<App>, headers: HeaderMap, body: String) -> Response {
    let Some(token) = app.mcp.token() else { return StatusCode::NOT_FOUND.into_response() };
    if !own_origin(&headers) {
        return StatusCode::FORBIDDEN.into_response();
    }
    let offered = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.strip_prefix("Bearer "))
        .unwrap_or("");
    if !auth::same(offered.trim().as_bytes(), token.as_bytes()) {
        return (StatusCode::UNAUTHORIZED, [(header::WWW_AUTHENTICATE, "Bearer")]).into_response();
    }
    let id = serde_json::from_str::<Value>(&body).ok().and_then(|v| v.get("id").cloned()).filter(|id| !id.is_null());
    match app.mcp.ask(body).await {
        Some(answer) if answer.is_empty() => StatusCode::ACCEPTED.into_response(),
        Some(answer) => json_body(StatusCode::OK, answer),
        // A notification nobody heard needs no answer.
        None if id.is_none() => StatusCode::ACCEPTED.into_response(),
        None => {
            let message = "No Rustify page is open: open this server in a browser, which is where the music plays";
            let error = json!({ "jsonrpc": "2.0", "id": id, "error": { "code": -32000, "message": message } });
            json_body(StatusCode::OK, error.to_string())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    fn relay(name: &str) -> Arc<Mcp> {
        let dir = std::env::temp_dir().join(format!("rustify-mcp-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let _ = std::fs::remove_file(dir.join(TOKEN_FILE));
        Arc::new(Mcp::load(&dir))
    }

    #[test]
    fn it_is_off_until_turned_on_and_each_time_has_a_new_token() {
        let mcp = relay("token");
        assert_eq!(mcp.state()["enabled"], false);
        mcp.set(true).unwrap();
        let first = mcp.token().unwrap();
        assert_eq!(Mcp::load(mcp.file.parent().unwrap()).token(), Some(first.clone()), "it survives a restart");
        mcp.set(false).unwrap();
        assert!(mcp.token().is_none() && !mcp.file.exists());
        mcp.set(true).unwrap();
        assert_ne!(mcp.token().unwrap(), first);
    }

    #[tokio::test]
    async fn a_message_goes_to_the_page_and_its_answer_back() {
        let mcp = relay("round");
        assert!(mcp.ask("nobody".into()).await.is_none(), "no page, no waiting");
        let page = {
            let mcp = mcp.clone();
            tokio::spawn(async move {
                let (id, message) = mcp.next("p1", false).await.unwrap();
                assert_eq!(message, "hello");
                assert!(mcp.answer(id, "hi".into()));
                assert!(!mcp.answer(id, "again".into()), "answered once");
            })
        };
        while !mcp.relay.lock().unwrap_or_else(PoisonError::into_inner).open() {
            tokio::task::yield_now().await;
        }
        assert_eq!(mcp.ask("hello".into()).await.as_deref(), Some("hi"));
        page.await.unwrap();
    }

    #[test]
    fn one_page_answers_and_the_one_with_the_music_is_it() {
        let mut relay = Relay::default();
        assert!(relay.claim("a", false));
        assert!(!relay.claim("b", false));
        assert!(relay.claim("b", true));
        assert!(!relay.claim("a", false));
        assert!(!relay.claim("a", true), "both playing: it stays where it was");
        assert!(relay.claim("b", false));
    }

    #[test]
    fn another_sites_page_is_refused() {
        let with = |origin: Option<&str>| {
            let mut headers = HeaderMap::new();
            headers.insert(header::HOST, "nas.home:8484".parse().unwrap());
            if let Some(o) = origin {
                headers.insert(header::ORIGIN, o.parse().unwrap());
            }
            own_origin(&headers)
        };
        assert!(with(None) && with(Some("http://nas.home:8484")));
        assert!(!with(Some("https://evil.example")) && !with(Some("null")));
    }
}
