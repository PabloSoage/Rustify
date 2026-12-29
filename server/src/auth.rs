// server/src/auth.rs
//
// Nothing without a session (docs serie-4.x/28 §5), and nothing to copy around to get one:
//
// - At this very machine a page is let in as it is (`opened_here`): whoever sits here can read the
//   server's data directory anyway.
// - Anywhere else it is an account, a name and a password, made on the first visit from this machine
//   or the home network (`may_make_account`). The browser's password manager remembers it, and a
//   session lasts a year and survives restarts (kept in `sessions`), so each device asks once.
// - `--token` / `RUSTIFY_TOKEN`, when given, is accepted too: for scripts and for a server whose
//   first visit can only come from outside.
//
// One account for now: the core behind this is one Spotify session. Several people each with their
// own library needs a core per person (docs serie-4.x/28 §5).

use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use argon2::password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString};
use argon2::Argon2;
use axum::extract::{ConnectInfo, Request, State};
use axum::http::{header, HeaderMap, HeaderValue, StatusCode};
use axum::middleware::Next;
use axum::response::{Html, IntoResponse, Response};
use axum::Form;
use base64::Engine as _;

use crate::App;

pub const COOKIE: &str = "rustify_session";
const ACCOUNT_FILE: &str = "account.json";
const SESSIONS_FILE: &str = "sessions";
/// Chrome keeps no cookie longer than 400 days; a year is under that everywhere.
const SESSION_DAYS: u64 = 365;
const MIN_PASSWORD: usize = 8;

/// 32 random bytes as base64url: unguessable, and safe in a cookie as it is.
pub fn random_text() -> std::io::Result<String> {
    let mut bytes = [0u8; 32];
    getrandom::getrandom(&mut bytes).map_err(|e| std::io::Error::other(e.to_string()))?;
    Ok(base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(bytes))
}

#[cfg(unix)]
pub fn write_private(path: &Path, text: &str) -> std::io::Result<()> {
    use std::io::Write as _;
    use std::os::unix::fs::OpenOptionsExt as _;
    let mut file = std::fs::OpenOptions::new().write(true).create(true).truncate(true).mode(0o600).open(path)?;
    file.write_all(text.as_bytes())
}

#[cfg(not(unix))]
pub fn write_private(path: &Path, text: &str) -> std::io::Result<()> {
    std::fs::write(path, text)
}

fn now_secs() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/// The one account: its name and the Argon2id hash of its password, in `account.json`.
#[derive(Clone)]
pub struct Account {
    file: Option<PathBuf>,
    kept: Arc<Mutex<Option<(String, String)>>>,
}

impl Account {
    pub fn load(data: &Path) -> Self {
        let file = data.join(ACCOUNT_FILE);
        let kept = std::fs::read_to_string(&file)
            .ok()
            .and_then(|text| serde_json::from_str::<serde_json::Value>(&text).ok())
            .and_then(|v| Some((v.get("user")?.as_str()?.to_string(), v.get("hash")?.as_str()?.to_string())));
        Account { file: Some(file), kept: Arc::new(Mutex::new(kept)) }
    }

    #[cfg(test)]
    fn in_memory() -> Self {
        Account { file: None, kept: Arc::new(Mutex::new(None)) }
    }

    pub fn exists(&self) -> bool {
        self.kept.lock().map(|k| k.is_some()).unwrap_or(false)
    }

    pub fn user(&self) -> Option<String> {
        self.kept.lock().ok()?.as_ref().map(|(user, _)| user.clone())
    }

    /// Makes it, unless there is one already: the first to come may, the second may not.
    fn make(&self, user: &str, password: &str) -> std::io::Result<bool> {
        let mut salt = [0u8; 16];
        getrandom::getrandom(&mut salt).map_err(|e| std::io::Error::other(e.to_string()))?;
        let salt = SaltString::encode_b64(&salt).map_err(|e| std::io::Error::other(e.to_string()))?;
        let hash = Argon2::default()
            .hash_password(password.as_bytes(), &salt)
            .map_err(|e| std::io::Error::other(e.to_string()))?
            .to_string();
        let Ok(mut kept) = self.kept.lock() else { return Ok(false) };
        if kept.is_some() {
            return Ok(false);
        }
        if let Some(file) = &self.file {
            write_private(file, &serde_json::json!({ "user": user, "hash": hash }).to_string())?;
        }
        *kept = Some((user.to_string(), hash));
        Ok(true)
    }

    fn check(&self, user: &str, password: &str) -> bool {
        let Some((name, hash)) = self.kept.lock().ok().and_then(|k| k.clone()) else { return false };
        let Ok(parsed) = PasswordHash::new(&hash) else { return false };
        // The name is not a secret; the password is what Argon2 compares.
        name.eq_ignore_ascii_case(user.trim()) && Argon2::default().verify_password(password.as_bytes(), &parsed).is_ok()
    }
}

/// The sessions handed out, each with when it ends, kept in `sessions` so a restart keeps them.
#[derive(Clone, Default)]
pub struct Sessions {
    file: Option<PathBuf>,
    open: Arc<Mutex<HashMap<String, u64>>>,
}

impl Sessions {
    pub fn load(data: &Path) -> Self {
        let file = data.join(SESSIONS_FILE);
        let now = now_secs();
        let open = std::fs::read_to_string(&file)
            .unwrap_or_default()
            .lines()
            .filter_map(|line| line.split_once(' '))
            .filter_map(|(id, ends)| Some((id.to_string(), ends.parse::<u64>().ok()?)))
            .filter(|(_, ends)| *ends > now)
            .collect();
        Sessions { file: Some(file), open: Arc::new(Mutex::new(open)) }
    }

    fn save(&self, open: &HashMap<String, u64>) {
        if let Some(file) = &self.file {
            let text: String = open.iter().map(|(id, ends)| format!("{id} {ends}\n")).collect();
            if let Err(e) = write_private(file, &text) {
                tracing::warn!("could not keep the sessions in {}: {e}", file.display());
            }
        }
    }

    fn open(&self) -> std::io::Result<String> {
        let id = random_text()?;
        if let Ok(mut open) = self.open.lock() {
            let now = now_secs();
            open.retain(|_, ends| *ends > now);
            open.insert(id.clone(), now + SESSION_DAYS * 24 * 3600);
            self.save(&open);
        }
        Ok(id)
    }

    fn contains(&self, id: &str) -> bool {
        self.open.lock().map(|open| open.get(id).is_some_and(|ends| *ends > now_secs())).unwrap_or(false)
    }

    fn close(&self, id: &str) {
        if let Ok(mut open) = self.open.lock() {
            if open.remove(id).is_some() {
                self.save(&open);
            }
        }
    }
}

/// Wrong passwords in a row, from one address, before it has to wait.
const FREE_TRIES: u32 = 5;
const LONGEST_WAIT: Duration = Duration::from_secs(15 * 60);

/// What stands between the sign-in form and someone trying passwords: an address that keeps getting it
/// wrong waits, longer each time, and only a couple of passwords are hashed at once whoever asks, since
/// Argon2 takes 19 MiB and a slice of a NAS's processor each time by design.
#[derive(Clone)]
pub struct Guard {
    hashing: Arc<tokio::sync::Semaphore>,
    wrong: Arc<Mutex<HashMap<IpAddr, (u32, Instant)>>>,
}

impl Default for Guard {
    fn default() -> Self {
        Guard { hashing: Arc::new(tokio::sync::Semaphore::new(2)), wrong: Arc::default() }
    }
}

impl Guard {
    /// How long after the last of [wrong] mistakes the next try is heard.
    fn wait_after(wrong: u32) -> Duration {
        match wrong.checked_sub(FREE_TRIES) {
            None => Duration::ZERO,
            Some(past) => Duration::from_secs(30u64 << past.min(5)).min(LONGEST_WAIT),
        }
    }

    fn must_wait(&self, who: IpAddr, now: Instant) -> bool {
        self.wrong.lock().is_ok_and(|w| w.get(&who).is_some_and(|(n, last)| now.duration_since(*last) < Self::wait_after(*n)))
    }

    fn got_wrong(&self, who: IpAddr, now: Instant) {
        if let Ok(mut wrong) = self.wrong.lock() {
            // An hour quiet and it is forgotten, which also bounds what this keeps.
            wrong.retain(|_, (_, last)| now.duration_since(*last) < Duration::from_secs(3600));
            let entry = wrong.entry(who).or_insert((0, now));
            *entry = (entry.0 + 1, now);
        }
    }

    fn got_right(&self, who: IpAddr) {
        if let Ok(mut wrong) = self.wrong.lock() {
            wrong.remove(&who);
        }
    }

    /// Runs [work], a password's hash, off the threads that answer everyone else.
    async fn hash<T: Send + 'static>(&self, work: impl FnOnce() -> T + Send + 'static) -> Option<T> {
        let _turn = self.hashing.acquire().await.ok()?;
        tokio::task::spawn_blocking(work).await.ok()
    }
}

/// Whose tries these are. Behind a reverse proxy at home everyone comes from its address, so it is the
/// last one it says it forwards; from anywhere else what the header says is the visitor's own word.
fn visitor(peer: IpAddr, headers: &HeaderMap) -> IpAddr {
    let peer = peer.to_canonical();
    if !home_network(peer) {
        return peer;
    }
    headers
        .get_all("x-forwarded-for")
        .iter()
        .next_back()
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.rsplit(',').next()?.trim().parse::<IpAddr>().ok())
        .map_or(peer, |ip| ip.to_canonical())
}

/// Whether a form was sent by our own page. Making the account needs no secret, so without this any page
/// open in a browser at home could make it, with a password of its choosing, on a server just installed.
fn from_our_page(headers: &HeaderMap) -> bool {
    let text = |name: &str| headers.get(name).and_then(|v| v.to_str().ok());
    if let Some(site) = text("sec-fetch-site") {
        return matches!(site, "same-origin" | "none");
    }
    match text("origin") {
        // Not a browser's form: they all say it on a POST.
        None => true,
        Some(origin) => origin.split_once("://").is_some_and(|(_, at)| text("host").is_some_and(|host| host.eq_ignore_ascii_case(at))),
    }
}

/// Equal without saying, through the time it took, how much of it was.
pub fn same(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

fn session_of(headers: &HeaderMap) -> Option<String> {
    headers
        .get_all(header::COOKIE)
        .iter()
        .filter_map(|v| v.to_str().ok())
        .flat_map(|v| v.split(';'))
        .filter_map(|pair| pair.trim().split_once('='))
        .find(|(name, _)| *name == COOKIE)
        .map(|(_, value)| value.to_string())
}

fn session_cookie(app: &App, id: &str) -> String {
    let secure = if app.secure_cookies { "; Secure" } else { "" };
    format!("{COOKIE}={id}; Path=/; HttpOnly; SameSite=Strict; Max-Age={}{secure}", SESSION_DAYS * 24 * 3600)
}

fn peer_of(request_extensions: &axum::http::Extensions) -> Option<IpAddr> {
    request_extensions.get::<ConnectInfo<SocketAddr>>().map(|ConnectInfo(peer)| peer.ip().to_canonical())
}

/// No reverse proxy in between: one on this machine makes everyone look local, and names whom it
/// forwards.
fn proxied(headers: &HeaderMap) -> bool {
    ["forwarded", "x-forwarded-for", "x-real-ip"].iter().any(|name| headers.contains_key(*name))
}

/// Whether a page is being opened by someone at this very machine, who can read the server's data
/// directory anyway: asking them for anything is all cost. All of it must hold —
///
/// - the connection comes from loopback, through no proxy;
/// - the browser asked for this machine by a loopback name (`Host`), which a DNS-rebinding page
///   cannot fake: its requests carry the attacker's name;
/// - it is a page typed or opened here, not a request another site's page made (`Sec-Fetch-Site`).
///
/// The API is never let in this way, only the page: the session it gets is a `SameSite=Strict`
/// cookie, which a request from another site does not carry, so no other site can use it.
fn opened_here(request: &Request) -> bool {
    let headers = request.headers();
    let host = headers.get(header::HOST).and_then(|v| v.to_str().ok()).unwrap_or("");
    let site = headers.get("sec-fetch-site").and_then(|v| v.to_str().ok());
    let from_here = matches!(site, None | Some("none") | Some("same-origin"));
    peer_of(request.extensions()).is_some_and(|ip| ip.is_loopback())
        && !proxied(headers)
        && loopback_host(host)
        && from_here
        && !request.uri().path().starts_with("/api/")
}

/// `127.0.0.1:8484`, `localhost`, `[::1]:8484`: a loopback name, with or without a port.
fn loopback_host(host: &str) -> bool {
    let name = if let Some(rest) = host.strip_prefix('[') {
        rest.split(']').next().unwrap_or("")
    } else {
        host.rsplit_once(':').map_or(host, |(name, _)| name)
    };
    name.eq_ignore_ascii_case("localhost") || name.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback())
}

/// The home network: who may make the account when there is none. Someone out on the internet
/// reaching a fresh server first would otherwise own it.
fn home_network(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => v4.is_loopback() || v4.is_private() || v4.is_link_local(),
        IpAddr::V6(v6) => {
            let first = v6.segments()[0];
            v6.is_loopback() || (first & 0xfe00) == 0xfc00 || (first & 0xffc0) == 0xfe80
        }
    }
}

fn may_make_account(extensions: &axum::http::Extensions, headers: &HeaderMap) -> bool {
    !proxied(headers) && peer_of(extensions).is_some_and(home_network)
}

/// Lets through what needs no session (`/healthz`, `/login`, `/drive-callback.html`, `/mcp`, `/party`, `/pair`, `/rest`) and what has one, and gives one to a
/// page opened at this machine (unless `--password-on-this-machine`); the API answers 401 to
/// anything else and a page is sent to the login.
pub async fn require(State(app): State<App>, request: Request, next: Next) -> Response {
    let path = request.uri().path().to_string();
    // drive-callback.html is a static page with nothing in it but a script that hands Google's answer
    // to the tab that asked; it arrives from the https redirect page, a navigation from another
    // site, which carries no SameSite=Strict cookie.
    // `/mcp` has its own token (mcp.rs): an agent has no session.
    // A party's guests have its key (party.rs), and no session.
    // `/pair` wants a code made by a page with a session, and `/rest` its own password (subsonic.rs).
    if path == "/pair" || path.starts_with("/rest/") || path == "/healthz" || path == "/party" || path.starts_with("/party/") || path == "/mcp" || path == "/login" || path == "/drive-callback.html" {
        return next.run(request).await;
    }
    if session_of(request.headers()).is_some_and(|id| app.sessions.contains(&id)) {
        return next.run(request).await;
    }
    if app.trust_this_machine && opened_here(&request) {
        if let Ok(id) = app.sessions.open() {
            let cookie = HeaderValue::from_str(&session_cookie(&app, &id));
            let mut response = next.run(request).await;
            if let Ok(cookie) = cookie {
                response.headers_mut().append(header::SET_COOKIE, cookie);
            }
            return response;
        }
    }
    if path.starts_with("/api/") {
        StatusCode::UNAUTHORIZED.into_response()
    } else {
        (StatusCode::SEE_OTHER, [(header::LOCATION, "/login")]).into_response()
    }
}

/// The page's language, from what the browser asks for: one of the interface's.
fn language(headers: &HeaderMap) -> Lang {
    let wanted = headers.get(header::ACCEPT_LANGUAGE).and_then(|v| v.to_str().ok()).unwrap_or("");
    for tag in wanted.split(',') {
        match tag.trim().get(..2).map(|t| t.to_ascii_lowercase()).as_deref() {
            Some("es") => return Lang::Es,
            Some("ja") => return Lang::Ja,
            Some("en") => return Lang::En,
            Some("pt") => return Lang::Pt,
            Some("fr") => return Lang::Fr,
            Some("de") => return Lang::De,
            Some("it") => return Lang::It,
            Some("ru") => return Lang::Ru,
            Some("zh") => return Lang::Zh,
            Some("pl") => return Lang::Pl,
            Some("tr") => return Lang::Tr,
            Some("id" | "in") => return Lang::Id,
            _ => {}
        }
    }
    Lang::En
}

pub async fn login_page(State(app): State<App>, request: Request) -> Response {
    let lang = language(request.headers());
    let form = if app.account.exists() {
        Screen::SignIn
    } else if may_make_account(request.extensions(), request.headers()) {
        Screen::Make
    } else {
        Screen::OnlyAtHome
    };
    Html(page(lang, form, None)).into_response()
}

pub async fn login(
    State(app): State<App>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Form(form): Form<HashMap<String, String>>,
) -> Response {
    let lang = language(&headers);
    let user = form.get("user").map(|u| u.trim()).unwrap_or("");
    let password = form.get("password").map(String::as_str).unwrap_or("");
    let token = form.get("token").map(|t| t.trim()).unwrap_or("");
    let who = visitor(peer.ip(), &headers);
    if app.guard.must_wait(who, Instant::now()) {
        return (StatusCode::TOO_MANY_REQUESTS, Html(page(lang, Screen::SignIn, Some(Problem::Wait)))).into_response();
    }
    let by_token = app.token.as_deref().is_some_and(|t| !token.is_empty() && same(token.as_bytes(), t.as_bytes()));

    let admitted = if by_token {
        true
    } else if !app.account.exists() {
        // The first visit makes the account, from the home network only.
        let mut extensions = axum::http::Extensions::new();
        extensions.insert(ConnectInfo(peer));
        if !may_make_account(&extensions, &headers) || !from_our_page(&headers) {
            return (StatusCode::FORBIDDEN, Html(page(lang, Screen::OnlyAtHome, None))).into_response();
        }
        let repeated = form.get("repeat").map(String::as_str).unwrap_or("");
        if user.is_empty() || password.chars().count() < MIN_PASSWORD {
            return (StatusCode::BAD_REQUEST, Html(page(lang, Screen::Make, Some(Problem::TooShort)))).into_response();
        }
        if password != repeated {
            return (StatusCode::BAD_REQUEST, Html(page(lang, Screen::Make, Some(Problem::NotRepeated)))).into_response();
        }
        let (account, user, password) = (app.account.clone(), user.to_string(), password.to_string());
        match app.guard.hash(move || account.make(&user, &password)).await {
            Some(Ok(made)) => made,
            None => return StatusCode::INTERNAL_SERVER_ERROR.into_response(),
            Some(Err(e)) => {
                tracing::warn!("could not keep the account: {e}");
                return StatusCode::INTERNAL_SERVER_ERROR.into_response();
            }
        }
    } else {
        let (account, user, password) = (app.account.clone(), user.to_string(), password.to_string());
        app.guard.hash(move || account.check(&user, &password)).await.unwrap_or(false)
    };
    if !admitted {
        app.guard.got_wrong(who, Instant::now());
        tokio::time::sleep(Duration::from_millis(500)).await;
        return (StatusCode::UNAUTHORIZED, Html(page(lang, Screen::SignIn, Some(Problem::Wrong)))).into_response();
    }
    app.guard.got_right(who);
    let Ok(id) = app.sessions.open() else {
        return StatusCode::INTERNAL_SERVER_ERROR.into_response();
    };
    let cookie = session_cookie(&app, &id);
    (StatusCode::SEE_OTHER, [(header::LOCATION, "/".to_string()), (header::SET_COOKIE, cookie)]).into_response()
}

/// How long the code that brings an app in is good for, and how many wrong ones end it.
const PAIR_FOR: Duration = Duration::from_secs(300);
const PAIR_TRIES: u32 = 5;
/// Nothing that is read as something else, since it may be typed.
const PAIR_LETTERS: &[u8; 32] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

/// The code an app is let in with once, instead of the password.
#[derive(Default)]
pub struct Pairing(Mutex<Option<(String, Instant, u32)>>);

impl Pairing {
    fn make(&self) -> std::io::Result<String> {
        let mut bytes = [0u8; 8];
        getrandom::getrandom(&mut bytes).map_err(|e| std::io::Error::other(e.to_string()))?;
        let code: String = bytes.iter().map(|b| char::from(PAIR_LETTERS[usize::from(b % 32)])).collect();
        *self.0.lock().unwrap_or_else(|e| e.into_inner()) = Some((code.clone(), Instant::now(), 0));
        Ok(code)
    }

    /// Good once.
    fn take(&self, said: &str, now: Instant) -> bool {
        let mut kept = self.0.lock().unwrap_or_else(|e| e.into_inner());
        let Some((code, made, wrong)) = kept.as_mut() else { return false };
        let right = same(said.trim().to_ascii_uppercase().as_bytes(), code.as_bytes());
        *wrong += 1;
        let good = right && now.duration_since(*made) < PAIR_FOR;
        if right || *wrong >= PAIR_TRIES || now.duration_since(*made) >= PAIR_FOR {
            *kept = None;
        }
        good
    }
}

/// `POST /api/pair`, with a session: a code for an app, and what its camera reads.
pub async fn pair_code(State(app): State<App>, headers: HeaderMap) -> Response {
    let Ok(code) = app.pairing.make() else { return StatusCode::INTERNAL_SERVER_ERROR.into_response() };
    let address = crate::party::reached_at(&headers, app.only_here);
    let link = address.as_deref().map(|at| url::form_urlencoded::Serializer::new("rustify://server?".to_string()).append_pair("at", at).append_pair("code", &code).finish());
    axum::Json(serde_json::json!({
        "code": code, "address": address, "link": link, "drawn": link.as_deref().map(crate::party::code), "seconds": PAIR_FOR.as_secs(),
    }))
    .into_response()
}

/// `POST /pair {code}`: the session of the app that says it.
pub async fn pair(State(app): State<App>, ConnectInfo(peer): ConnectInfo<SocketAddr>, headers: HeaderMap, body: axum::body::Bytes) -> Response {
    let who = visitor(peer.ip(), &headers);
    if app.guard.must_wait(who, Instant::now()) {
        return StatusCode::TOO_MANY_REQUESTS.into_response();
    }
    let said: serde_json::Value = serde_json::from_slice(&body).unwrap_or_default();
    if !app.pairing.take(said["code"].as_str().unwrap_or_default(), Instant::now()) {
        app.guard.got_wrong(who, Instant::now());
        tokio::time::sleep(Duration::from_millis(500)).await;
        return StatusCode::UNAUTHORIZED.into_response();
    }
    app.guard.got_right(who);
    match app.sessions.open() {
        Ok(session) => axum::Json(serde_json::json!({ "session": session })).into_response(),
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    }
}

pub async fn logout(State(app): State<App>, headers: HeaderMap) -> Response {
    if let Some(id) = session_of(&headers) {
        app.sessions.close(&id);
    }
    let cookie = format!("{COOKIE}=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0");
    (StatusCode::SEE_OTHER, [(header::LOCATION, "/login".to_string()), (header::SET_COOKIE, cookie)]).into_response()
}

#[derive(Clone, Copy)]
enum Lang {
    En,
    Es,
    Ja,
    Pt,
    Fr,
    De,
    It,
    Ru,
    Zh,
    Pl,
    Tr,
    Id,
}

#[derive(Clone, Copy, PartialEq)]
enum Screen {
    /// There is an account: its name and password.
    SignIn,
    /// There is none yet: make it.
    Make,
    /// There is none, and this visit comes from outside the home network.
    OnlyAtHome,
}

#[derive(Clone, Copy)]
enum Problem {
    Wrong,
    Wait,
    TooShort,
    NotRepeated,
}

struct Words {
    html_lang: &'static str,
    user: &'static str,
    password: &'static str,
    repeat: &'static str,
    enter: &'static str,
    make: &'static str,
    make_intro: &'static str,
    only_at_home: &'static str,
    wrong: &'static str,
    wait: &'static str,
    too_short: &'static str,
    not_repeated: &'static str,
}

fn words(lang: Lang) -> Words {
    match lang {
        Lang::En => Words {
            html_lang: "en",
            user: "Name",
            password: "Password",
            repeat: "Password again",
            enter: "Sign in",
            make: "Create the account",
            make_intro: "First time here: choose a name and a password. You will be asked for them once on each other phone or computer; on this one, never.",
            only_at_home: "This server has no account yet. Create it from a device on the same network as the server.",
            wrong: "That name and password do not match.",
            wait: "Too many wrong tries from here. Wait a while and try again.",
            too_short: "Choose a name, and a password of at least 8 characters.",
            not_repeated: "The two passwords are not the same.",
        },
        Lang::Es => Words {
            html_lang: "es",
            user: "Nombre",
            password: "Contraseña",
            repeat: "Repite la contraseña",
            enter: "Entrar",
            make: "Crear la cuenta",
            make_intro: "Primera vez: elige un nombre y una contraseña. Se pedirán una sola vez en cada otro móvil u ordenador; en este, nunca.",
            only_at_home: "Este servidor aún no tiene cuenta. Créala desde un dispositivo en la misma red que el servidor.",
            wrong: "Ese nombre y esa contraseña no coinciden.",
            wait: "Demasiados intentos fallidos desde aquí. Espera un rato y vuelve a probar.",
            too_short: "Elige un nombre y una contraseña de al menos 8 caracteres.",
            not_repeated: "Las dos contraseñas no son iguales.",
        },
        Lang::Ja => Words {
            html_lang: "ja",
            user: "名前",
            password: "パスワード",
            repeat: "パスワード（確認）",
            enter: "ログイン",
            make: "アカウントを作成",
            make_intro: "初めての方へ: 名前とパスワードを決めてください。ほかのスマホやパソコンでは一度だけ聞かれます。このパソコンでは聞かれません。",
            only_at_home: "このサーバーにはまだアカウントがありません。サーバーと同じネットワークの端末から作成してください。",
            wrong: "名前とパスワードが一致しません。",
            wait: "間違いが続きました。しばらく待ってからもう一度お試しください。",
            too_short: "名前と、8 文字以上のパスワードを決めてください。",
            not_repeated: "2 つのパスワードが一致しません。",
        },
        Lang::Pt => Words {
            html_lang: "pt-BR",
            user: "Nome",
            password: "Senha",
            repeat: "Repita a senha",
            enter: "Entrar",
            make: "Criar a conta",
            make_intro: "Primeira vez aqui: escolha um nome e uma senha. Eles serão pedidos uma única vez em cada outro celular ou computador; neste, nunca.",
            only_at_home: "Este servidor ainda não tem conta. Crie-a em um dispositivo na mesma rede que o servidor.",
            wrong: "Esse nome e essa senha não conferem.",
            wait: "Muitas tentativas erradas a partir daqui. Espere um pouco e tente de novo.",
            too_short: "Escolha um nome e uma senha de pelo menos 8 caracteres.",
            not_repeated: "As duas senhas não são iguais.",
        },
        Lang::Fr => Words {
            html_lang: "fr",
            user: "Nom",
            password: "Mot de passe",
            repeat: "Répétez le mot de passe",
            enter: "Se connecter",
            make: "Créer le compte",
            make_intro: "Première visite : choisissez un nom et un mot de passe. Ils seront demandés une seule fois sur chaque autre téléphone ou ordinateur ; sur celui-ci, jamais.",
            only_at_home: "Ce serveur n'a pas encore de compte. Créez-le depuis un appareil du même réseau que le serveur.",
            wrong: "Ce nom et ce mot de passe ne correspondent pas.",
            wait: "Trop d'essais incorrects depuis cet appareil. Attendez un peu et réessayez.",
            too_short: "Choisissez un nom et un mot de passe d'au moins 8 caractères.",
            not_repeated: "Les deux mots de passe ne sont pas identiques.",
        },
        Lang::De => Words {
            html_lang: "de",
            user: "Name",
            password: "Passwort",
            repeat: "Passwort wiederholen",
            enter: "Anmelden",
            make: "Konto erstellen",
            make_intro: "Zum ersten Mal hier: Wähle einen Namen und ein Passwort. Auf jedem anderen Handy oder Computer wirst du einmal danach gefragt, auf diesem nie.",
            only_at_home: "Dieser Server hat noch kein Konto. Erstelle es von einem Gerät im selben Netz wie der Server.",
            wrong: "Name und Passwort stimmen nicht überein.",
            wait: "Zu viele falsche Versuche von hier. Warte eine Weile und versuche es erneut.",
            too_short: "Wähle einen Namen und ein Passwort mit mindestens 8 Zeichen.",
            not_repeated: "Die beiden Passwörter sind nicht gleich.",
        },
        Lang::It => Words {
            html_lang: "it",
            user: "Nome",
            password: "Password",
            repeat: "Ripeti la password",
            enter: "Accedi",
            make: "Crea l'account",
            make_intro: "Prima volta qui: scegli un nome e una password. Verranno chiesti una sola volta su ogni altro telefono o computer; su questo, mai.",
            only_at_home: "Questo server non ha ancora un account. Crealo da un dispositivo nella stessa rete del server.",
            wrong: "Il nome e la password non corrispondono.",
            wait: "Troppi tentativi errati da qui. Aspetta un po' e riprova.",
            too_short: "Scegli un nome e una password di almeno 8 caratteri.",
            not_repeated: "Le due password non sono uguali.",
        },
        Lang::Ru => Words {
            html_lang: "ru",
            user: "Имя",
            password: "Пароль",
            repeat: "Повторите пароль",
            enter: "Войти",
            make: "Создать аккаунт",
            make_intro: "Вы здесь впервые: придумайте имя и пароль. На каждом другом телефоне или компьютере их спросят один раз, на этом — никогда.",
            only_at_home: "У этого сервера ещё нет аккаунта. Создайте его с устройства в той же сети, что и сервер.",
            wrong: "Имя и пароль не совпадают.",
            wait: "Слишком много неверных попыток. Подождите немного и попробуйте снова.",
            too_short: "Придумайте имя и пароль не короче 8 символов.",
            not_repeated: "Пароли не совпадают.",
        },
        Lang::Zh => Words {
            html_lang: "zh-CN",
            user: "名称",
            password: "密码",
            repeat: "再次输入密码",
            enter: "登录",
            make: "创建账号",
            make_intro: "首次使用：请设置名称和密码。在其他手机或电脑上只会询问一次，在这台设备上不会询问。",
            only_at_home: "此服务器还没有账号。请使用与服务器在同一网络中的设备创建。",
            wrong: "名称和密码不匹配。",
            wait: "错误次数过多。请稍候再试。",
            too_short: "请设置名称，以及至少 8 个字符的密码。",
            not_repeated: "两次输入的密码不一致。",
        },
        Lang::Pl => Words {
            html_lang: "pl",
            user: "Nazwa",
            password: "Hasło",
            repeat: "Powtórz hasło",
            enter: "Zaloguj się",
            make: "Utwórz konto",
            make_intro: "Pierwszy raz tutaj: wybierz nazwę i hasło. Na każdym innym telefonie lub komputerze trzeba będzie je podać raz, na tym nigdy.",
            only_at_home: "Ten serwer nie ma jeszcze konta. Utwórz je z urządzenia w tej samej sieci co serwer.",
            wrong: "Ta nazwa i hasło do siebie nie pasują.",
            wait: "Za dużo błędnych prób z tego miejsca. Poczekaj chwilę i spróbuj ponownie.",
            too_short: "Wybierz nazwę i hasło o długości co najmniej 8 znaków.",
            not_repeated: "Hasła nie są takie same.",
        },
        Lang::Tr => Words {
            html_lang: "tr",
            user: "Ad",
            password: "Parola",
            repeat: "Parolayı yinele",
            enter: "Giriş yap",
            make: "Hesabı oluştur",
            make_intro: "İlk kez buradasın: bir ad ve parola seç. Diğer her telefon veya bilgisayarda bir kez sorulur; bunda asla.",
            only_at_home: "Bu sunucunun henüz hesabı yok. Sunucuyla aynı ağdaki bir cihazdan oluştur.",
            wrong: "Bu ad ve parola eşleşmiyor.",
            wait: "Buradan çok fazla yanlış deneme yapıldı. Biraz bekleyip yeniden dene.",
            too_short: "Bir ad ve en az 8 karakterlik bir parola seç.",
            not_repeated: "İki parola aynı değil.",
        },
        Lang::Id => Words {
            html_lang: "id",
            user: "Nama",
            password: "Kata sandi",
            repeat: "Ulangi kata sandi",
            enter: "Masuk",
            make: "Buat akun",
            make_intro: "Pertama kali di sini: pilih nama dan kata sandi. Keduanya ditanyakan sekali di tiap ponsel atau komputer lain; di sini, tidak pernah.",
            only_at_home: "Server ini belum punya akun. Buat dari perangkat di jaringan yang sama dengan server.",
            wrong: "Nama dan kata sandi itu tidak cocok.",
            wait: "Terlalu banyak percobaan salah dari sini. Tunggu sebentar lalu coba lagi.",
            too_short: "Pilih nama, dan kata sandi minimal 8 karakter.",
            not_repeated: "Kedua kata sandi tidak sama.",
        },
    }
}

fn page(lang: Lang, form: Screen, problem: Option<Problem>) -> String {
    let w = words(lang);
    let error = match problem {
        None => String::new(),
        Some(Problem::Wrong) => format!("<p class=\"error\">{}</p>", w.wrong),
        Some(Problem::Wait) => format!("<p class=\"error\">{}</p>", w.wait),
        Some(Problem::TooShort) => format!("<p class=\"error\">{}</p>", w.too_short),
        Some(Problem::NotRepeated) => format!("<p class=\"error\">{}</p>", w.not_repeated),
    };
    let body = match form {
        Screen::OnlyAtHome => format!("<p>{}</p>", w.only_at_home),
        Screen::SignIn => format!(
            r#"<input name="user" autocomplete="username" placeholder="{user}" autofocus required>
<input name="password" type="password" autocomplete="current-password" placeholder="{password}" required>
<button type="submit">{enter}</button>"#,
            user = w.user,
            password = w.password,
            enter = w.enter,
        ),
        Screen::Make => format!(
            r#"<small>{intro}</small>
<input name="user" autocomplete="username" placeholder="{user}" autofocus required>
<input name="password" type="password" autocomplete="new-password" placeholder="{password}" minlength="{min}" required>
<input name="repeat" type="password" autocomplete="new-password" placeholder="{repeat}" minlength="{min}" required>
<button type="submit">{make}</button>"#,
            intro = w.make_intro,
            user = w.user,
            password = w.password,
            repeat = w.repeat,
            make = w.make,
            min = MIN_PASSWORD,
        ),
    };
    format!(
        r#"<!doctype html>
<html lang="{lang}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Rustify</title>
<link rel="icon" href="/icon-192.png" type="image/png">
<style>
:root {{ color-scheme: dark; }}
body {{ margin: 0; min-height: 100vh; display: grid; place-items: center; background: #121212; color: #f5f5f5; font: 16px system-ui, sans-serif; }}
form {{ width: min(360px, calc(100vw - 32px)); display: grid; gap: 12px; }}
input, button {{ font: inherit; padding: 12px 14px; border-radius: 10px; border: 1px solid #333; background: #1e1e1e; color: inherit; }}
button {{ background: #1db954; color: #000; border: 0; font-weight: 600; cursor: pointer; }}
.error {{ color: #ff6b6b; margin: 0; }}
small {{ color: #9a9a9a; }}
</style></head>
<body><form method="post" action="/login">
<h1>Rustify</h1>
{error}
{body}
</form></body></html>"#,
        lang = w.html_lang,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_pairing_code_is_good_once_for_a_while_and_not_guessed() {
        let (pairing, now) = (Pairing::default(), Instant::now());
        assert!(!pairing.take("", now), "none was made");
        let code = pairing.make().unwrap();
        assert!(!pairing.take("AAAA", now));
        assert!(pairing.take(&format!(" {} ", code.to_lowercase()), now));
        assert!(!pairing.take(&code, now));
        let code = pairing.make().unwrap();
        assert!(!pairing.take(&code, now + PAIR_FOR + Duration::from_secs(1)));
        let code = pairing.make().unwrap();
        for _ in 0..PAIR_TRIES {
            assert!(!pairing.take("nope", now));
        }
        assert!(!pairing.take(&code, now));
    }

    #[test]
    fn comparison_needs_every_byte() {
        assert!(same(b"abc", b"abc"));
        assert!(!same(b"abc", b"abd"));
        assert!(!same(b"abc", b"ab"));
    }

    #[test]
    fn the_session_cookie_is_found_among_others() {
        let mut headers = HeaderMap::new();
        headers.insert(header::COOKIE, HeaderValue::from_static("theme=dark; rustify_session=xyz; other=1"));
        assert_eq!(session_of(&headers).as_deref(), Some("xyz"));
        headers.insert(header::COOKIE, HeaderValue::from_static("rustify_sessionx=no"));
        assert_eq!(session_of(&headers), None);
    }

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("rustify-server-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn a_closed_session_no_longer_opens_and_an_open_one_survives_a_restart() {
        let dir = temp_dir("sessions");
        let sessions = Sessions::load(&dir);
        let kept = sessions.open().unwrap();
        let closed = sessions.open().unwrap();
        sessions.close(&closed);
        let restarted = Sessions::load(&dir);
        assert!(restarted.contains(&kept));
        assert!(!restarted.contains(&closed));
        assert!(!restarted.contains("made-up"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn the_account_is_made_once_and_its_password_is_checked() {
        let account = Account::in_memory();
        assert!(!account.exists());
        assert!(account.make("Pablo", "hells bells").unwrap());
        assert!(!account.make("Someone", "else's password").unwrap(), "a second account must not replace the first");
        assert!(account.check("pablo", "hells bells"));
        assert!(!account.check("pablo", "hells belle"));
        assert!(!account.check("someone", "hells bells"));
    }

    #[test]
    fn the_account_is_kept_hashed() {
        let dir = temp_dir("account");
        assert!(Account::load(&dir).make("pablo", "hells bells").unwrap());
        let text = std::fs::read_to_string(dir.join(ACCOUNT_FILE)).unwrap();
        assert!(!text.contains("hells bells"));
        assert!(Account::load(&dir).check("pablo", "hells bells"));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn loopback_names_with_or_without_a_port() {
        for host in ["127.0.0.1:8484", "127.0.0.1", "localhost:8484", "LOCALHOST", "[::1]:8484", "[::1]"] {
            assert!(loopback_host(host), "{host}");
        }
        for host in ["", "192.168.1.10:8484", "evil.example:8484", "localhost.evil.example", "127.0.0.1.nip.io"] {
            assert!(!loopback_host(host), "{host}");
        }
    }

    fn page_request(peer: &str, host: &str, extra: &[(&str, &str)], path: &str) -> Request {
        let mut builder = axum::http::Request::builder().uri(path).header(header::HOST, host);
        for (name, value) in extra {
            builder = builder.header(*name, *value);
        }
        let mut request = builder.body(axum::body::Body::empty()).unwrap();
        request.extensions_mut().insert(ConnectInfo(peer.parse::<SocketAddr>().unwrap()));
        request
    }

    #[test]
    fn only_a_page_opened_at_this_machine_is_let_in_as_it_is() {
        let here = "127.0.0.1:50000";
        assert!(opened_here(&page_request(here, "127.0.0.1:8484", &[], "/")));
        assert!(opened_here(&page_request(here, "localhost:8484", &[("sec-fetch-site", "none")], "/")));
        // From the network, through a proxy, by another name, from another site's page, or the API.
        assert!(!opened_here(&page_request("192.168.1.20:50000", "127.0.0.1:8484", &[], "/")));
        assert!(!opened_here(&page_request(here, "127.0.0.1:8484", &[("x-forwarded-for", "192.168.1.20")], "/")));
        assert!(!opened_here(&page_request(here, "evil.example:8484", &[], "/")));
        assert!(!opened_here(&page_request(here, "127.0.0.1:8484", &[("sec-fetch-site", "cross-site")], "/")));
        assert!(!opened_here(&page_request(here, "127.0.0.1:8484", &[], "/api/call/getUserProfile")));
    }

    #[test]
    fn the_account_is_made_from_home_only() {
        for ip in ["127.0.0.1", "192.168.1.20", "10.0.0.5", "172.16.3.4", "169.254.1.1", "::1", "fd00::1", "fe80::1", "::ffff:192.168.1.20"] {
            assert!(home_network(ip.parse::<IpAddr>().unwrap().to_canonical()), "{ip}");
        }
        for ip in ["8.8.8.8", "2001:4860:4860::8888", "100.64.0.1"] {
            assert!(!home_network(ip.parse::<IpAddr>().unwrap().to_canonical()), "{ip}");
        }
    }

    #[test]
    fn the_page_speaks_the_browsers_language() {
        let mut headers = HeaderMap::new();
        headers.insert(header::ACCEPT_LANGUAGE, HeaderValue::from_static("es-ES,es;q=0.9,en;q=0.8"));
        assert!(page(language(&headers), Screen::SignIn, None).contains("Contraseña"));
        headers.insert(header::ACCEPT_LANGUAGE, HeaderValue::from_static("ko-KR,ja;q=0.8"));
        assert!(page(language(&headers), Screen::SignIn, None).contains("パスワード"));
        for (tag, word) in [("pt-BR", "Senha"), ("fr-CA", "Mot de passe"), ("de", "Passwort"), ("it-IT", "Ripeti"), ("ru-RU", "Пароль"), ("zh-CN", "密码"), ("pl-PL", "Hasło"), ("tr", "Parola"), ("id-ID", "Kata sandi")] {
            headers.insert(header::ACCEPT_LANGUAGE, HeaderValue::from_static(tag));
            assert!(page(language(&headers), Screen::Make, None).contains(word), "{tag}");
        }
        assert!(page(language(&HeaderMap::new()), Screen::SignIn, None).contains("Password"));
    }

    #[test]
    fn whoever_keeps_getting_it_wrong_waits_and_nobody_else_does() {
        let (guard, now) = (Guard::default(), Instant::now());
        let (them, me): (IpAddr, IpAddr) = ("203.0.113.9".parse().unwrap(), "192.168.1.5".parse().unwrap());
        for _ in 0..FREE_TRIES - 1 {
            guard.got_wrong(them, now);
            assert!(!guard.must_wait(them, now));
        }
        guard.got_wrong(them, now);
        assert!(guard.must_wait(them, now));
        assert!(!guard.must_wait(me, now));
        assert!(!guard.must_wait(them, now + Duration::from_secs(31)));
        guard.got_wrong(them, now + Duration::from_secs(31));
        assert!(guard.must_wait(them, now + Duration::from_secs(80)));
        assert_eq!(Guard::wait_after(u32::MAX), LONGEST_WAIT);
        guard.got_right(them);
        assert!(!guard.must_wait(them, now + Duration::from_secs(80)));
    }

    #[test]
    fn a_proxy_at_home_names_the_visitor_and_a_stranger_cannot() {
        let mut headers = HeaderMap::new();
        headers.insert("x-forwarded-for", HeaderValue::from_static("1.1.1.1, 203.0.113.9"));
        let ip = |s: &str| s.parse::<IpAddr>().unwrap();
        assert_eq!(visitor(ip("172.17.0.1"), &headers), ip("203.0.113.9"));
        assert_eq!(visitor(ip("198.51.100.7"), &headers), ip("198.51.100.7"));
        assert_eq!(visitor(ip("192.168.1.5"), &HeaderMap::new()), ip("192.168.1.5"));
    }

    #[test]
    fn the_account_is_made_from_our_own_page_only() {
        let with = |pairs: &[(&'static str, &'static str)]| {
            let mut h = HeaderMap::new();
            for (k, v) in pairs {
                h.insert(*k, HeaderValue::from_static(v));
            }
            from_our_page(&h)
        };
        assert!(with(&[("host", "192.168.1.5:8484"), ("origin", "http://192.168.1.5:8484")]));
        assert!(with(&[("host", "nas:8484")]));
        assert!(with(&[("sec-fetch-site", "same-origin"), ("origin", "https://nas"), ("host", "upstream")]));
        assert!(!with(&[("host", "192.168.1.5:8484"), ("origin", "https://evil.example")]));
        assert!(!with(&[("host", "192.168.1.5:8484"), ("origin", "null")]));
        assert!(!with(&[("sec-fetch-site", "cross-site")]));
    }
}
