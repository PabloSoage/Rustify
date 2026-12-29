// core_engine/src/youtube/account.rs
//
// The person's own YouTube Music account (optional): their library, and likes and playlists written
// back to it.
//
// ## Two halves
//
// - **Reading** goes through `rustypipe`, which already maps the library's answers, with a client of
//   its own: the shared one keeps its state in a file, and the cookie would be written there in clear.
//   This one has no storage at all.
// - **Writing** is ours, through `Env`: `rustypipe` only reads. It is what the site itself posts, as
//   the site (`WEB_REMIX`), signed with the hash the site signs with (`SAPISIDHASH`).
//
// ## What the cookie touches
//
// It is the whole Google account, so it stays in memory here, is handed over by the app from the
// system's secret store at each start, and goes to `music.youtube.com` and nowhere else. Resolving and
// playing audio never use it: a listener with an account plays exactly what one without it plays, and
// nothing they play is tied to the account by this module.

use super::models::*;
use super::ytmusic::{bounded, map_album_slim, map_artist_item, map_playlist_item, map_track};
use crate::env::{Env, EnvError, HttpRequest, Method};
use crate::errors::{Classify, ErrorKind};
use rustypipe::client::{RustyPipe, RustyPipeQuery};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha1::{Digest, Sha1};
use std::collections::HashMap;
use std::fmt;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const ORIGIN: &str = "https://music.youtube.com";
/// Chromium desktop UA matching WebView2/Android WebView so Google does not flag a browser-family
/// mismatch between login cookies and subsequent API requests.
const USER_AGENT: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
/// "Only what is needed", said to the EU's consent page, the same as rustypipe says it. Without an answer
/// `music.youtube.com` redirects there, and that page has no `LOGGED_IN`: the session read as expired.
const CONSENT_COOKIE: &str = "SOCS=CAISAiAD";
/// Used until the site's own page says which one it runs.
const CLIENT_VERSION: &str = "1.20261201.01.00";
const TIMEOUT_MS: u64 = 15_000;
/// The most songs read from the account at once: a page is a hundred, and each is a request.
const LIKED_MAX: usize = 1_000;
const SHELF_MAX: usize = 200;
const HISTORY_MAX: usize = 200;
/// Short-lived cache for `FEmusic_history` so Home and history sync share one network request.
const HISTORY_CACHE_TTL: Duration = Duration::from_secs(5 * 60);

#[derive(Debug, Clone, PartialEq)]
pub enum AccountError {
    /// No cookie, or one the site no longer honours.
    SignedOut,
    Network(String),
    Status(u16),
    Unexpected(String),
}

impl fmt::Display for AccountError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            AccountError::SignedOut => write!(f, "YouTube Music: not signed in"),
            AccountError::Network(e) => write!(f, "YouTube Music: network: {e}"),
            AccountError::Status(s) => write!(f, "YouTube Music: HTTP {s}"),
            AccountError::Unexpected(e) => write!(f, "YouTube Music: {e}"),
        }
    }
}

impl std::error::Error for AccountError {}

impl Classify for AccountError {
    fn kind(&self) -> ErrorKind {
        match self {
            AccountError::SignedOut => ErrorKind::Auth,
            AccountError::Network(_) => ErrorKind::Transient,
            AccountError::Status(429) => ErrorKind::RateLimited,
            AccountError::Status(s) if (500..600).contains(s) => ErrorKind::Transient,
            AccountError::Status(_) | AccountError::Unexpected(_) => ErrorKind::Permanent,
        }
    }
}

impl From<EnvError> for AccountError {
    fn from(e: EnvError) -> Self {
        match e {
            EnvError::Fetch(_) => AccountError::Network(e.message()),
            e => AccountError::Unexpected(e.message()),
        }
    }
}

struct Account {
    cookie: String,
    sapisid: String,
    client_version: String,
    /// Which of the browser's signed-in accounts this is (`X-Goog-AuthUser`).
    session_index: String,
    /// A brand account's channel (`X-Goog-PageId`), when the person uses one.
    page_id: Option<String>,
}

struct CachedHistory {
    cookie: String,
    /// Minutes east of UTC its days were read with.
    offset: i16,
    fetched_at: Instant,
    items: Vec<rustypipe::model::HistoryItem<rustypipe::model::TrackItem>>,
}

static ACCOUNT: Mutex<Option<Arc<Account>>> = Mutex::new(None);
/// The reading half and the cookie it was made for: made on the first read, since it asks the site for
/// the session once more. Async mutex prevents concurrent startup calls from racing auth setup.
static READER_PIPE: tokio::sync::Mutex<Option<(String, RustyPipe)>> = tokio::sync::Mutex::const_new(None);
/// Shared short-TTL cache of `music_history` for Home + `sync_history`.
static HISTORY_CACHE: Mutex<Option<CachedHistory>> = Mutex::new(None);

fn current() -> Result<Arc<Account>, AccountError> {
    ACCOUNT.lock().unwrap_or_else(|e| e.into_inner()).clone().ok_or(AccountError::SignedOut)
}

/// The cookies the site needs, out of whatever was pasted: a `Cookie:` header with or without its name,
/// or the lines of a cookies.txt.
pub fn normalise(pasted: &str) -> Option<String> {
    let text = pasted.trim();
    let joined = if text.contains('\t') {
        let of = |site: &str| {
            text.lines()
                .filter(|l| !l.starts_with('#') || l.starts_with("#HttpOnly_"))
                .filter_map(|l| {
                    let f: Vec<&str> = l.split('\t').collect();
                    (f.len() >= 7 && is_of(f[0].trim_start_matches("#HttpOnly_"), site))
                        .then(|| format!("{}={}", f[5].trim(), f[6].trim()))
                })
                .collect::<Vec<_>>()
                .join("; ")
        };
        let mut ours = of("youtube.com");
        // Signed in, with the key kept on google.com only: it is the same value there.
        if sapisid(&ours).is_none() && ["LOGIN_INFO=", "SID=", "__Secure-3PSID="].iter().any(|n| value_of(&ours, n).is_some()) {
            if let Some(key) = sapisid(&of("google.com")) {
                ours.push_str(&format!("; __Secure-3PAPISID={key}"));
            }
        }
        ours
    } else {
        let bare = match text.get(..7) {
            Some(name) if name.eq_ignore_ascii_case("cookie:") => &text[7..],
            _ => text,
        };
        bare.split(';').map(str::trim).filter(|c| c.contains('=')).collect::<Vec<_>>().join("; ")
    };
    // A header with a line break in it is two headers.
    (sapisid(&joined).is_some() && !joined.contains(['\r', '\n'])).then_some(joined)
}

/// Whether a cookie's `domain` is [site] or something under it.
fn is_of(domain: &str, site: &str) -> bool {
    let domain = domain.trim_start_matches('.');
    domain == site || domain.strip_suffix(site).is_some_and(|rest| rest.ends_with('.'))
}

/// The value after [name], which carries its `=`.
fn value_of(cookie: &str, name: &str) -> Option<String> {
    cookie.split(';').find_map(|c| c.trim().strip_prefix(name)).filter(|v| !v.is_empty()).map(str::to_owned)
}

fn sapisid(cookie: &str) -> Option<String> {
    value_of(cookie, "SAPISID=").or_else(|| value_of(cookie, "__Secure-3PAPISID="))
}

fn authorization(sapisid: &str, now_secs: i64) -> String {
    let digest = Sha1::digest(format!("{now_secs} {sapisid} {ORIGIN}").as_bytes());
    let hex: String = digest.iter().map(|b| format!("{b:02x}")).collect();
    format!("SAPISIDHASH {now_secs}_{hex}")
}

/// The value of `"key":"…"` (or a bare number or word) in the page's configuration.
fn config<'a>(page: &'a str, key: &str) -> Option<&'a str> {
    let at = page.find(&format!("\"{key}\":"))? + key.len() + 3;
    let rest = &page[at..];
    match rest.strip_prefix('"') {
        Some(text) => text.split('"').next(),
        None => rest.split([',', '}']).next(),
    }
    .filter(|v| !v.is_empty())
}

/// Short-lived Google rotation cookies that expire quickly (hours) while master auth cookies
/// (`SAPISID`, `SID`, `__Secure-*PSID`, `LOGIN_INFO`) stay valid for months.
const ROTATION_COOKIES: &[&str] = &[
    "__Secure-1PSIDTS",
    "__Secure-3PSIDTS",
    "SIDCC",
    "__Secure-1PSIDCC",
    "__Secure-3PSIDCC",
];

const ROTATE_COOKIES_URL: &str = "https://accounts.google.com/RotateCookies";

/// Merges any `Set-Cookie` headers from an HTTP response into an existing `Cookie` header string,
/// updating short-lived rotation cookies without dropping valid master auth cookies.
fn merge_set_cookies(cookie: &str, headers: &[(String, String)]) -> String {
    let mut pairs: Vec<(String, String)> = cookie
        .split(';')
        .filter_map(|part| {
            let (k, v) = part.trim().split_once('=')?;
            let k = k.trim();
            if k.is_empty() {
                None
            } else {
                Some((k.to_string(), v.trim().to_string()))
            }
        })
        .collect();
    let mut changed = false;
    for (hname, hval) in headers {
        if !hname.eq_ignore_ascii_case("set-cookie") {
            continue;
        }
        let first = hval.split(';').next().unwrap_or("").trim();
        let Some((name, val)) = first.split_once('=') else { continue };
        let name = name.trim();
        let val = val.trim();
        if name.is_empty() || name.contains(['\r', '\n']) || val.contains(['\r', '\n']) {
            continue;
        }
        let expired = val.is_empty()
            || val.eq_ignore_ascii_case("deleted")
            || hval.to_ascii_lowercase().contains("max-age=0");
        if expired {
            if ROTATION_COOKIES.iter().any(|r| r.eq_ignore_ascii_case(name)) {
                let before = pairs.len();
                pairs.retain(|(k, _)| k != name);
                if pairs.len() != before {
                    changed = true;
                }
            }
            continue;
        }
        if let Some((_, existing)) = pairs.iter_mut().find(|(k, _)| k == name) {
            if existing != val {
                *existing = val.to_string();
                changed = true;
            }
        } else {
            pairs.push((name.to_string(), val.to_string()));
            changed = true;
        }
    }
    if !changed {
        return cookie.to_string();
    }
    pairs.into_iter().map(|(k, v)| format!("{k}={v}")).collect::<Vec<_>>().join("; ")
}

/// Drops expired short-lived rotation cookies so `music.youtube.com` can re-authenticate using the
/// long-lived master auth cookies (`SAPISID`, `SID`, `__Secure-*PSID`, `LOGIN_INFO`).
fn strip_stale_rotation_cookies(cookie: &str) -> String {
    cookie
        .split(';')
        .filter_map(|part| {
            let trimmed = part.trim();
            let (k, _) = trimmed.split_once('=')?;
            let k = k.trim();
            if ROTATION_COOKIES.iter().any(|r| r.eq_ignore_ascii_case(k)) {
                None
            } else {
                Some(trimmed)
            }
        })
        .collect::<Vec<_>>()
        .join("; ")
}

/// Calls Google's standard `RotateCookies` endpoint to refresh short-lived `*PSIDTS` cookies.
async fn rotate_cookies<E: Env>(cookie: &str) -> Option<String> {
    let req = HttpRequest::post(ROTATE_COOKIES_URL)
        .header("User-Agent", USER_AGENT)
        .header("Origin", ORIGIN)
        .header("Referer", format!("{ORIGIN}/"))
        .header("Content-Type", "application/json")
        .header("Cookie", cookie.to_string())
        .body_bytes(br#"[000,"-0000000000000000000"]"#.to_vec())
        .timeout_ms(TIMEOUT_MS);
    let resp = E::fetch(req).await.ok()?;
    let merged = merge_set_cookies(cookie, &resp.headers);
    (merged != cookie).then_some(merged)
}

/// Who the account is, for Settings to say.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct YtmAccount {
    pub name: String,
    pub handle: String,
    pub image_url: String,
    /// Present when Google rotated/refreshed cookies during sign-in so the app can persist them.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub refreshed_cookie: Option<String>,
}

async fn fetch_home_page<E: Env>(cookie: &str) -> Result<(String, String), AccountError> {
    let cookie_with_consent = if value_of(cookie, "SOCS=").is_some() {
        cookie.to_string()
    } else {
        format!("{cookie}; {CONSENT_COOKIE}")
    };
    let req = HttpRequest::new(Method::Get, format!("{ORIGIN}/"))
        .header("User-Agent", USER_AGENT)
        .header("Cookie", cookie_with_consent)
        .header("Accept-Language", "en")
        .timeout_ms(TIMEOUT_MS);
    let resp = E::fetch(req).await?;
    if !resp.is_success() {
        return Err(AccountError::Status(resp.status));
    }
    let updated_cookie = merge_set_cookies(cookie, &resp.headers);
    Ok((resp.text(), updated_cookie))
}

/// Signs in with `cookie`: asks the site whether it still knows it, automatically rotates
/// short-lived Google `*PSIDTS` cookies when needed, and answers who it is.
pub async fn sign_in<E: Env>(cookie: &str) -> Result<YtmAccount, AccountError> {
    let original = normalise(cookie).ok_or(AccountError::SignedOut)?;
    let (mut page, mut active_cookie) = fetch_home_page::<E>(&original).await?;

    if config(&page, "LOGGED_IN") != Some("true") {
        // Short-lived `__Secure-*PSIDTS` cookies often expire overnight while master auth cookies
        // are still valid: rotate via Google's endpoint first, then retry once without stale tokens.
        if let Some(rotated) = rotate_cookies::<E>(&active_cookie).await {
            if let Ok((p, c)) = fetch_home_page::<E>(&rotated).await {
                page = p;
                active_cookie = c;
            }
        }
        if config(&page, "LOGGED_IN") != Some("true") {
            let stripped = strip_stale_rotation_cookies(&active_cookie);
            if stripped != active_cookie && sapisid(&stripped).is_some() {
                if let Ok((p, c)) = fetch_home_page::<E>(&stripped).await {
                    page = p;
                    active_cookie = c;
                }
            }
        }
    }

    if config(&page, "LOGGED_IN") != Some("true") {
        return Err(AccountError::SignedOut);
    }
    let key = sapisid(&active_cookie).ok_or(AccountError::SignedOut)?;
    // "<channel>||<user>" for a brand account, "<user>||" for the person's own.
    let page_id = config(&page, "DATASYNC_ID")
        .and_then(|id| id.split_once("||"))
        .filter(|(_, user)| !user.is_empty())
        .map(|(channel, _)| channel.to_string());
    let account = Arc::new(Account {
        sapisid: key,
        client_version: config(&page, "INNERTUBE_CLIENT_VERSION").unwrap_or(CLIENT_VERSION).to_string(),
        session_index: config(&page, "SESSION_INDEX").unwrap_or("0").to_string(),
        page_id,
        cookie: active_cookie.clone(),
    });
    let (menu, menu_headers) = post_with_headers::<E>(&account, "account/account_menu", json!({})).await?;
    let final_cookie = merge_set_cookies(&active_cookie, &menu_headers);
    let final_account = if final_cookie != active_cookie {
        Arc::new(Account {
            sapisid: sapisid(&final_cookie).unwrap_or_else(|| account.sapisid.clone()),
            client_version: account.client_version.clone(),
            session_index: account.session_index.clone(),
            page_id: account.page_id.clone(),
            cookie: final_cookie.clone(),
        })
    } else {
        account
    };
    let changed = ACCOUNT
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .as_ref()
        .is_none_or(|prev| prev.cookie != final_account.cookie);
    *ACCOUNT.lock().unwrap_or_else(|e| e.into_inner()) = Some(final_account);
    if changed {
        *HISTORY_CACHE.lock().unwrap_or_else(|e| e.into_inner()) = None;
        *READER_PIPE.lock().await = None;
    }
    let mut info = who(&menu);
    if final_cookie != original {
        info.refreshed_cookie = Some(final_cookie);
    }
    Ok(info)
}

pub fn sign_out() {
    *ACCOUNT.lock().unwrap_or_else(|e| e.into_inner()) = None;
    *HISTORY_CACHE.lock().unwrap_or_else(|e| e.into_inner()) = None;
    if let Ok(mut guard) = READER_PIPE.try_lock() {
        *guard = None;
    }
}

pub fn is_signed_in() -> bool {
    ACCOUNT.lock().unwrap_or_else(|e| e.into_inner()).is_some()
}

/// The first object named `key` anywhere in `value`.
fn find<'a>(value: &'a Value, key: &str) -> Option<&'a Value> {
    match value {
        Value::Object(map) => map.get(key).or_else(|| map.values().find_map(|v| find(v, key))),
        Value::Array(items) => items.iter().find_map(|v| find(v, key)),
        _ => None,
    }
}

fn who(menu: &Value) -> YtmAccount {
    let Some(header) = find(menu, "activeAccountHeaderRenderer") else { return YtmAccount::default() };
    let text = |v: &Value| {
        v["runs"][0]["text"].as_str().or_else(|| v["simpleText"].as_str()).unwrap_or_default().to_string()
    };
    YtmAccount {
        name: text(&header["accountName"]),
        handle: text(&header["channelHandle"]),
        image_url: header["accountPhoto"]["thumbnails"]
            .as_array()
            .and_then(|t| t.last())
            .and_then(|t| t["url"].as_str())
            .unwrap_or_default()
            .to_string(),
        refreshed_cookie: None,
    }
}

async fn post<E: Env>(account: &Account, path: &str, body: Value) -> Result<Value, AccountError> {
    let (val, _) = post_with_headers::<E>(account, path, body).await?;
    Ok(val)
}

async fn post_with_headers<E: Env>(
    account: &Account,
    path: &str,
    mut body: Value,
) -> Result<(Value, Vec<(String, String)>), AccountError> {
    body["context"] = json!({
        "client": { "clientName": "WEB_REMIX", "clientVersion": account.client_version, "hl": "en" },
    });
    let mut req = HttpRequest::new(Method::Post, format!("{ORIGIN}/youtubei/v1/{path}?prettyPrint=false"))
        .header("User-Agent", USER_AGENT)
        .header("Origin", ORIGIN)
        .header("Referer", format!("{ORIGIN}/"))
        .header("Cookie", account.cookie.clone())
        .header("Authorization", authorization(&account.sapisid, E::now_ms() / 1000))
        .header("X-Goog-AuthUser", account.session_index.clone())
        .header("X-YouTube-Client-Name", "67")
        .header("X-YouTube-Client-Version", account.client_version.clone())
        .timeout_ms(TIMEOUT_MS)
        .body_json(&body)?;
    if let Some(page) = &account.page_id {
        req = req.header("X-Goog-PageId", page.clone());
    }
    let answer = E::fetch(req).await?;
    match answer.status {
        401 | 403 => Err(AccountError::SignedOut),
        s if !(200..300).contains(&s) => Err(AccountError::Status(s)),
        _ => {
            let headers = answer.headers.clone();
            Ok((answer.json::<Value>().unwrap_or(Value::Null), headers))
        }
    }
}

// ─── Reading ─────────────────────────────────────────────────────────────────────────────────────

fn read_error(e: rustypipe::error::Error) -> AccountError {
    match e {
        rustypipe::error::Error::Auth(_) => AccountError::SignedOut,
        rustypipe::error::Error::Http(e) => AccountError::Network(e.to_string()),
        rustypipe::error::Error::HttpStatus(s, _) => AccountError::Status(s),
        e => AccountError::Unexpected(e.to_string()),
    }
}

/// A `rustypipe` query signed in as the account. The client is made once per cookie and keeps nothing
/// on disk (`no_storage`): the shared one would write the cookie in its cache file.
async fn reader() -> Result<RustyPipeQuery, AccountError> {
    let account = current()?;
    let mut guard = READER_PIPE.lock().await;
    if let Some((cookie, rp)) = guard.as_ref() {
        if cookie == &account.cookie {
            return Ok(rp.query().authenticated());
        }
    }
    let rp = RustyPipe::builder().no_storage().no_reporter().build_with_client(crate::proxy::through(reqwest::Client::builder())).map_err(read_error)?;
    bounded("user_auth_set_cookie", rp.user_auth_set_cookie(account.cookie.clone()))
        .await
        .ok_or_else(|| AccountError::Network("timed out".into()))?
        .map_err(read_error)?;
    *guard = Some((account.cookie.clone(), rp.clone()));
    Ok(rp.query().authenticated())
}

/// The account's recent `FEmusic_history`, newest first, kept five minutes per cookie: Home and the
/// statistics ask for the same page. `offset` is the clock its days are told in; `None` takes any.
async fn fetch_history_items(offset: Option<i16>) -> Result<Vec<rustypipe::model::HistoryItem<rustypipe::model::TrackItem>>, AccountError> {
    let account = current()?;
    if let Some(cached) = HISTORY_CACHE.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
        let same_days = offset.is_none_or(|o| o == cached.offset);
        if cached.cookie == account.cookie && same_days && cached.fetched_at.elapsed() < HISTORY_CACHE_TTL {
            return Ok(cached.items.clone());
        }
    }
    let offset = offset.unwrap_or(0);
    let q = reader().await?.timezone(zone_name(offset), offset);
    let mut history = bounded("music_history", q.music_history())
        .await
        .ok_or_else(|| AccountError::Network("timed out".into()))?
        .map_err(read_error)?;
    let _ = bounded("music_history more", history.extend_limit(&q, HISTORY_MAX)).await;
    let items = history.items;
    *HISTORY_CACHE.lock().unwrap_or_else(|e| e.into_inner()) = Some(CachedHistory {
        cookie: account.cookie.clone(),
        offset,
        fetched_at: Instant::now(),
        items: items.clone(),
    });
    Ok(items)
}

/// A zone with that offset all year. The sign of `Etc/GMT` is the other way round.
fn zone_name(offset: i16) -> String {
    match offset {
        o if o == 0 || o % 60 != 0 => "UTC".into(),
        o => format!("Etc/GMT{:+}", -o / 60),
    }
}

/// Recent YTM account history tracks for Home personalisation (reuses the short-TTL history cache).
/// Returns an empty list when signed out or unreachable so Home never fails on account errors.
pub(crate) async fn recent_history_tracks() -> Vec<YtmTrack> {
    if !is_signed_in() {
        return Vec::new();
    }
    fetch_history_items(None)
        .await
        .map(|items| items.iter().map(|h| map_track(&h.item)).collect())
        .unwrap_or_default()
}

/// Brings into the listening history what the account played in YouTube Music's own apps, today and
/// yesterday, each play once however often it is asked. `zone` is the listener's clock.
///
/// The site tells the day of a play and never the hour, and only of the last two: everything older
/// sits under "This week", "Last week" or a month. A play put on a guessed day would come back the
/// next time under another one and be counted again, so those are left for a Takeout export.
pub async fn sync_history<E: Env>(zone: &crate::metrics::stats::Zone) -> Result<crate::metrics::ImportReport, AccountError> {
    let now = E::now_ms();
    let offset = zone.offset_at(now);
    let today = (now + offset).div_euclid(DAY_MS);
    let items = fetch_history_items(Some((offset / 60_000) as i16)).await?;
    let candidates: Vec<crate::metrics::Event> = items.iter().filter_map(|h| history_item_to_event(h, today)).collect();
    let Some(oldest) = candidates.iter().map(|e| e.started_at).min() else {
        return Ok(crate::metrics::ImportReport::default());
    };
    let existing = crate::metrics::load_since::<E>(oldest - DAY_MS).await?;
    let (to_add, skipped) = reconcile_daily_plays(candidates, &existing, zone);
    let mut report = crate::metrics::add_against::<E>(to_add, &existing).await?;
    report.read += skipped;
    report.duplicates += skipped;
    Ok(report)
}

const DAY_MS: i64 = 86_400_000;

/// Of `candidates`, those the store does not have: a song listed `k` times under a day of which `m`
/// are stored, from here or from a Takeout, brings `k - m`. What Rustify played itself does not count
/// among them: it plays signed out, and never reaches the account's history.
fn reconcile_daily_plays(
    candidates: Vec<crate::metrics::Event>,
    existing: &[crate::metrics::Event],
    zone: &crate::metrics::stats::Zone,
) -> (Vec<crate::metrics::Event>, usize) {
    let mut stored: HashMap<(String, i64), usize> = HashMap::new();
    for e in existing.iter().filter(|e| !e.track_id.is_empty()) {
        let day = match e.origin.as_deref() {
            Some(crate::metrics::ORIGIN_YTM_HISTORY) => e.started_at.div_euclid(DAY_MS),
            Some(crate::metrics::ORIGIN_YTM_TAKEOUT) => (e.started_at + zone.offset_at(e.started_at)).div_euclid(DAY_MS),
            _ => continue,
        };
        *stored.entry((e.track_id.clone(), day)).or_default() += 1;
    }

    let mut seen: HashMap<(String, i64), usize> = HashMap::new();
    let mut kept = Vec::new();
    let mut skipped = 0;
    for mut event in candidates {
        let key = (event.track_id.clone(), event.started_at.div_euclid(DAY_MS));
        let slot = seen.entry(key.clone()).or_default();
        if *slot < stored.get(&key).copied().unwrap_or(0) {
            skipped += 1;
        } else {
            // Told apart by a second, or the store would take the repeats for one play.
            event.started_at += *slot as i64 * 1_000;
            kept.push(event);
        }
        *slot += 1;
    }
    (kept, skipped)
}

/// A line of the history as a play, if it is of `today` or the day before (days since 1970).
fn history_item_to_event(
    h: &rustypipe::model::HistoryItem<rustypipe::model::TrackItem>,
    today: i64,
) -> Option<crate::metrics::Event> {
    let t = &h.item;
    if t.name.trim().is_empty() || t.id.trim().is_empty() {
        return None;
    }
    let d = h.playback_date?;
    let day = crate::calendar::days_from_civil(d.year() as i64, u8::from(d.month()) as u32, d.day() as u32);
    if day != today && day != today - 1 {
        return None;
    }
    let (album_id, album_name) = t.album.as_ref().map(|a| (a.id.clone(), a.name.clone())).unwrap_or_default();
    let duration_ms = i64::from(t.duration.unwrap_or(0)) * 1000;
    Some(crate::metrics::Event {
        track_id: crate::types::id::TrackId::Ytm(t.id.clone()).to_string(),
        track_name: t.name.clone(),
        artist_ids: t.artists.iter().map(|a| a.id.clone().unwrap_or_default()).collect(),
        artist_names: t.artists.iter().map(|a| a.name.clone()).collect(),
        album_id,
        album_name,
        image_url: t.cover.last().map(|c| c.url.clone()).unwrap_or_default(),
        duration_ms,
        // Noon in UTC is the same day in nearly every zone. The hour is not known: `stats` leaves it out.
        started_at: day * DAY_MS + DAY_MS / 2,
        listened_ms: duration_ms,
        counted: true,
        completed: false,
        source: "ytm".into(),
        origin: Some(crate::metrics::ORIGIN_YTM_HISTORY.into()),
        ..crate::metrics::Event::default()
    })
}

/// The account's library, in the shapes the app's YouTube Music screens already draw.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct YtmAccountLibrary {
    pub tracks: Vec<YtmTrack>,
    pub albums: Vec<YtmAlbumSlim>,
    pub artists: Vec<YtmArtistItem>,
    pub playlists: Vec<YtmPlaylist>,
    /// What could not be read this time, by name: that part of the library is unknown, not empty.
    pub missing: Vec<String>,
}

pub async fn library() -> Result<YtmAccountLibrary, AccountError> {
    let q = reader().await?;
    let (tracks, albums, artists, playlists) = tokio::join!(
        async {
            let mut liked = match bounded("music_liked_tracks", q.music_liked_tracks()).await {
                Some(Ok(p)) => p.tracks,
                Some(Err(e)) => return Err(read_error(e)),
                None => return Err(AccountError::Network("timed out".into())),
            };
            // Each page is a request of its own: what one of them fails to bring does not lose the others.
            let _ = tokio::time::timeout(std::time::Duration::from_secs(60), liked.extend_limit(&q, LIKED_MAX)).await;
            Ok(liked.items)
        },
        async {
            let mut p = match bounded("music_saved_albums", q.music_saved_albums()).await {
                Some(Ok(p)) => p,
                Some(Err(e)) => return Err(read_error(e)),
                None => return Err(AccountError::Network("timed out".into())),
            };
            let _ = bounded("music_saved_albums more", p.extend_limit(&q, SHELF_MAX)).await;
            Ok(p.items)
        },
        async {
            let mut p = match bounded("music_saved_artists", q.music_saved_artists()).await {
                Some(Ok(p)) => p,
                Some(Err(e)) => return Err(read_error(e)),
                None => return Err(AccountError::Network("timed out".into())),
            };
            let _ = bounded("music_saved_artists more", p.extend_limit(&q, SHELF_MAX)).await;
            Ok(p.items)
        },
        async {
            let mut p = match bounded("music_saved_playlists", q.music_saved_playlists()).await {
                Some(Ok(p)) => p,
                Some(Err(e)) => return Err(read_error(e)),
                None => return Err(AccountError::Network("timed out".into())),
            };
            let _ = bounded("music_saved_playlists more", p.extend_limit(&q, SHELF_MAX)).await;
            Ok(p.items)
        },
    );
    // Auth expiration must surface as SignedOut rather than being masked as a network error.
    for err in [tracks.as_ref().err(), albums.as_ref().err(), artists.as_ref().err(), playlists.as_ref().err()]
        .into_iter()
        .flatten()
    {
        if *err == AccountError::SignedOut {
            return Err(AccountError::SignedOut);
        }
    }
    let missing: Vec<String> = [
        ("tracks", tracks.is_err()),
        ("albums", albums.is_err()),
        ("artists", artists.is_err()),
        ("playlists", playlists.is_err()),
    ]
    .into_iter()
    .filter(|(_, gone)| *gone)
    .map(|(name, _)| name.to_string())
    .collect();
    if missing.len() == 4 {
        return Err(AccountError::Network("the library did not answer".into()));
    }
    Ok(YtmAccountLibrary {
        tracks: tracks.unwrap_or_default().iter().map(map_track).collect(),
        albums: albums.unwrap_or_default().iter().map(map_album_slim).collect(),
        artists: artists.unwrap_or_default().iter().map(map_artist_item).collect(),
        // "Liked music" and "Episodes for later" are lists of the site's own, shown elsewhere.
        playlists: playlists
            .unwrap_or_default()
            .iter()
            .filter(|p| p.id != "LM" && p.id != "SE")
            .map(map_playlist_item)
            .collect(),
        missing,
    })
}

/// One of the account's playlists, private ones included, whole.
pub async fn playlist(id: &str) -> Result<YtmPlaylist, AccountError> {
    let q = reader().await?;
    let mut pl = bounded("account playlist", q.music_playlist(id))
        .await
        .ok_or_else(|| AccountError::Network("timed out".into()))?
        .map_err(read_error)?;
    let _ = tokio::time::timeout(std::time::Duration::from_secs(60), pl.tracks.extend_limit(&q, LIKED_MAX)).await;
    Ok(YtmPlaylist {
        playlist_id: pl.id.clone(),
        title: pl.name.clone(),
        author: pl.channel.as_ref().map(|c| c.name.clone()),
        thumbnail_url: pl.thumbnail.first().map(|t| t.url.clone()).unwrap_or_default(),
        tracks: pl.tracks.items.iter().map(map_track).collect(),
    })
}

// ─── Writing ─────────────────────────────────────────────────────────────────────────────────────

/// A playlist's id without the `VL` its page's id has.
fn bare(playlist: &str) -> &str {
    playlist.strip_prefix("VL").unwrap_or(playlist)
}

pub async fn like<E: Env>(video_id: &str, liked: bool) -> Result<(), AccountError> {
    let path = if liked { "like/like" } else { "like/removelike" };
    post::<E>(&*current()?, path, json!({ "target": { "videoId": video_id } })).await.map(|_| ())
}

/// Makes a private playlist holding `video_ids`; answers its id.
pub async fn create_playlist<E: Env>(title: &str, video_ids: &[String]) -> Result<String, AccountError> {
    let body = json!({ "title": title, "privacyStatus": "PRIVATE", "videoIds": video_ids });
    let answer = post::<E>(&*current()?, "playlist/create", body).await?;
    answer["playlistId"].as_str().map(str::to_owned).ok_or_else(|| AccountError::Unexpected("no playlist was made".into()))
}

pub async fn add_to_playlist<E: Env>(playlist: &str, video_ids: &[String]) -> Result<(), AccountError> {
    if video_ids.is_empty() {
        return Ok(());
    }
    // Without the option, a song already there turns the whole edit into a question for the person.
    let actions: Vec<Value> = video_ids
        .iter()
        .map(|id| json!({ "action": "ACTION_ADD_VIDEO", "addedVideoId": id, "dedupeOption": "DEDUPE_OPTION_SKIP" }))
        .collect();
    let body = json!({ "playlistId": bare(playlist), "actions": actions });
    let answer = post::<E>(&*current()?, "browse/edit_playlist", body).await?;
    // It says no in the payload, with a 200.
    match answer["status"].as_str() {
        Some("STATUS_SUCCEEDED") => Ok(()),
        status => Err(AccountError::Unexpected(format!("the playlist was not changed ({})", status.unwrap_or("no status")))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    const COOKIE: &str = "SID=a; SAPISID=secret/one; HSID=b";
    const PAGE: &str = r#"ytcfg.set({"LOGGED_IN":true,"SESSION_INDEX":"1","DATASYNC_ID":"chan||user","INNERTUBE_CLIENT_VERSION":"1.2026.9"})"#;
    const MENU: &str = r#"{"actions":[{"x":{"header":{"activeAccountHeaderRenderer":{
        "accountName":{"runs":[{"text":"Someone"}]},"channelHandle":{"runs":[{"text":"@someone"}]},
        "accountPhoto":{"thumbnails":[{"url":"s"},{"url":"l"}]}}}}}]}"#;

    #[test]
    fn a_cookie_is_read_however_it_was_pasted() {
        assert_eq!(normalise(&format!("Cookie: {COOKIE}")).as_deref(), Some(COOKIE));
        let file = "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t1\tSAPISID\tabc\n#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t1\tHSID\tb\n.example.com\tTRUE\t/\tTRUE\t1\tother\tno\n";
        assert_eq!(normalise(file).as_deref(), Some("SAPISID=abc; HSID=b"));
        assert_eq!(normalise("SID=a"), None, "without SAPISID nothing can be signed");
        assert_eq!(normalise("SAPISID=a\r\nX-Evil: 1"), None);
        // An account whose key is on google.com only, and one that is only somebody visiting.
        let split = ".youtube.com\tTRUE\t/\tTRUE\t0\tLOGIN_INFO\tx\n.google.com\tTRUE\t/\tTRUE\t0\t__Secure-3PAPISID\tk\n";
        assert_eq!(normalise(split).as_deref(), Some("LOGIN_INFO=x; __Secure-3PAPISID=k"));
        assert_eq!(normalise(&split.replace("LOGIN_INFO", "PREF")), None);
        assert_eq!(normalise(&split.replace(".google.com", ".notgoogle.com")), None);
    }

    #[test]
    fn the_signature_is_the_sites_own() {
        // sha1("1700000000 abc https://music.youtube.com")
        let signed = authorization("abc", 1_700_000_000);
        assert!(signed.starts_with("SAPISIDHASH 1700000000_"));
        assert_eq!(signed.len(), "SAPISIDHASH 1700000000_".len() + 40);
        assert_ne!(signed, authorization("abd", 1_700_000_000));
    }

    #[tokio::test]
    async fn signing_in_says_who_it_is_and_writes_go_as_that_account() {
        let _guard = mock::lock_and_reset();
        mock::on_url("https://music.youtube.com/", HttpResponse::ok(PAGE));
        mock::on_prefix("https://music.youtube.com/youtubei/v1/account/account_menu", HttpResponse::ok(MENU));
        mock::on_prefix("https://music.youtube.com/youtubei/v1/like/like", HttpResponse::ok("{}"));
        mock::on_prefix("https://music.youtube.com/youtubei/v1/browse/edit_playlist", HttpResponse::ok(r#"{"status":"STATUS_FAILED"}"#));

        let who = sign_in::<MockEnv>(COOKIE).await.unwrap();
        assert_eq!((who.name.as_str(), who.handle.as_str(), who.image_url.as_str()), ("Someone", "@someone", "l"));

        like::<MockEnv>("dQw4w9WgXcQ", true).await.unwrap();
        let sent = mock::state().requests.iter().find(|r| r.url.contains("like/like")).cloned().unwrap();
        let header = |n: &str| sent.headers.iter().find(|(k, _)| k == n).map(|(_, v)| v.clone());
        assert_eq!(header("X-Goog-AuthUser").as_deref(), Some("1"));
        assert_eq!(header("X-Goog-PageId").as_deref(), Some("chan"));
        assert!(header("Authorization").unwrap().starts_with("SAPISIDHASH "));

        // A refusal arrives as a 200.
        assert!(add_to_playlist::<MockEnv>("VLPL1", &["a".into()]).await.is_err());

        sign_out();
        assert_eq!(like::<MockEnv>("x", true).await, Err(AccountError::SignedOut));
    }

    #[tokio::test]
    async fn a_cookie_the_site_no_longer_knows_is_signed_out() {
        let _guard = mock::lock_and_reset();
        mock::on_url("https://music.youtube.com/", HttpResponse::ok(r#"{"LOGGED_IN":false}"#));
        assert_eq!(sign_in::<MockEnv>(COOKIE).await, Err(AccountError::SignedOut));
        assert!(!is_signed_in());
    }

    #[test]
    fn merge_and_strip_rotation_cookies_keep_master_auth_intact() {
        let base = "SAPISID=master_key; SID=master_sid; __Secure-1PSIDTS=old_ts; SIDCC=old_cc";
        let headers = vec![
            ("Set-Cookie".into(), "__Secure-1PSIDTS=fresh_ts; Path=/; Secure; HttpOnly".into()),
            ("set-cookie".into(), "__Secure-3PSIDTS=fresh_3ts; Path=/; Secure".into()),
            ("Set-Cookie".into(), "SIDCC=deleted; Max-Age=0".into()),
        ];
        let merged = merge_set_cookies(base, &headers);
        assert!(merged.contains("SAPISID=master_key"));
        assert!(merged.contains("SID=master_sid"));
        assert!(merged.contains("__Secure-1PSIDTS=fresh_ts"));
        assert!(merged.contains("__Secure-3PSIDTS=fresh_3ts"));
        assert!(!merged.contains("old_ts"));
        assert!(!merged.contains("SIDCC="));

        let stripped = strip_stale_rotation_cookies(&merged);
        assert!(stripped.contains("SAPISID=master_key"));
        assert!(stripped.contains("SID=master_sid"));
        assert!(!stripped.contains("PSIDTS"));
    }

    #[tokio::test]
    async fn sign_in_rotates_expired_psidts_cookie_and_returns_refreshed_cookie() {
        let _guard = mock::lock_and_reset();
        let stale = "SAPISID=secret/key; __Secure-1PSID=master_1p; __Secure-1PSIDTS=expired_ts";

        // 1. When music.youtube.com returns a rotated Set-Cookie header during sign-in, it is returned.
        let mut ok_home = HttpResponse::ok(
            r#"{"LOGGED_IN":true,"INNERTUBE_CLIENT_VERSION":"1.20261201","SESSION_INDEX":"0"}"#,
        );
        ok_home.headers.push((
            "Set-Cookie".into(),
            "__Secure-1PSIDTS=fresh_from_home; Path=/; Secure; HttpOnly".into(),
        ));
        mock::on_url("https://music.youtube.com/", ok_home);
        mock::on_url(
            "https://music.youtube.com/youtubei/v1/account/account_menu?prettyPrint=false",
            HttpResponse::ok(r#"{"activeAccountHeaderRenderer":{"accountName":{"simpleText":"Ada"}}}"#),
        );
        let who = sign_in::<MockEnv>(stale).await.expect("sign-in with refreshed header should succeed");
        assert_eq!(who.name, "Ada");
        let refreshed = who.refreshed_cookie.expect("refreshed cookie should be returned");
        assert!(refreshed.contains("__Secure-1PSIDTS=fresh_from_home"));
        assert!(refreshed.contains("SAPISID=secret/key"));
        sign_out();

        // 2. When music.youtube.com reports LOGGED_IN:false, sign_in calls RotateCookies and retries
        //    with the fresh cookie (and then once more with stale rotation cookies stripped).
        {
            let mut st = mock::state();
            st.responses.clear();
            st.requests.clear();
        }
        mock::on_url("https://music.youtube.com/", HttpResponse::ok(r#"{"LOGGED_IN":false}"#));
        let mut rotate_resp = HttpResponse::ok(r#"["-1"]"#);
        rotate_resp.headers.push((
            "Set-Cookie".into(),
            "__Secure-1PSIDTS=fresh_from_rotate; Path=/; Secure; HttpOnly".into(),
        ));
        mock::on_url(ROTATE_COOKIES_URL, rotate_resp);
        assert_eq!(sign_in::<MockEnv>(stale).await, Err(AccountError::SignedOut));

        let reqs = mock::state().requests.clone();
        assert!(reqs.iter().any(|r| r.url == ROTATE_COOKIES_URL));
        let home_cookies: Vec<&str> = reqs
            .iter()
            .filter(|r| r.url == "https://music.youtube.com/")
            .filter_map(|r| r.headers.iter().find(|(k, _)| k.eq_ignore_ascii_case("cookie")).map(|(_, v)| v.as_str()))
            .collect();
        assert!(home_cookies.iter().any(|c| c.contains("__Secure-1PSIDTS=fresh_from_rotate")));
        assert!(home_cookies.iter().any(|c| !c.contains("PSIDTS") && c.contains("SAPISID=secret/key")));
    }

    #[test]
    fn history_reconcile_preserves_same_day_repeats_and_is_idempotent() {
        let item: rustypipe::model::HistoryItem<rustypipe::model::TrackItem> = serde_json::from_value(json!({
            "item": {
                "id": "dQw4w9WgXcQ",
                "name": "Never Gonna Give You Up",
                "duration": 213,
                "cover": [],
                "artists": [{"id": "UC1", "name": "Rick Astley"}],
                "album": {"id": "MPREb_1", "name": "Whenever You Need Somebody"},
                "artist_id": null,
                "view_count": null,
                "track_type": "track",
                "track_nr": null,
                "by_va": false
            },
            "playback_date": "2025-05-10",
            "playback_date_txt": "May 2025"
        }))
        .expect("valid HistoryItem json");
        let today = crate::calendar::days_from_civil(2025, 5, 10);
        let zone = crate::metrics::stats::Zone::default();
        let ev = history_item_to_event(&item, today).expect("valid track should map");
        assert_eq!(history_item_to_event(&item, today + 1).as_ref(), Some(&ev), "the same play, a day later");
        assert!(history_item_to_event(&item, today + 2).is_none(), "\"This week\" is no day");
        let mut undated = item.clone();
        undated.playback_date = None;
        assert!(history_item_to_event(&undated, today).is_none());
        assert_eq!(ev.track_id, "ytm:dQw4w9WgXcQ");
        assert_eq!(ev.duration_ms, 213_000);
        assert_eq!(ev.listened_ms, 213_000);
        assert_eq!(ev.source, "ytm");
        assert_eq!(ev.origin.as_deref(), Some(crate::metrics::ORIGIN_YTM_HISTORY));

        // Two genuine plays on the same day in YTM must both be kept with distinct timestamps.
        let (first_batch, skipped1) = reconcile_daily_plays(vec![ev.clone(), ev.clone()], &[], &zone);
        assert_eq!((first_batch.len(), skipped1), (2, 0));
        assert_ne!(first_batch[0].started_at, first_batch[1].started_at);

        // Re-syncing the exact same 2 plays must be idempotent (0 kept, 2 skipped).
        let (resync, skipped2) = reconcile_daily_plays(vec![ev.clone(), ev.clone()], &first_batch, &zone);
        assert_eq!((resync.len(), skipped2), (0, 2));

        // A third play on the same day adds only the 1 new play.
        let (third, skipped3) = reconcile_daily_plays(vec![ev.clone(), ev.clone(), ev.clone()], &first_batch, &zone);
        assert_eq!((third.len(), skipped3), (1, 2));

        // A local Rustify app play (origin == None) on the same day does not suppress official YTM plays.
        let mut local_app_play = ev.clone();
        local_app_play.origin = None;
        let (with_local, skipped_local) = reconcile_daily_plays(vec![ev], &[local_app_play], &zone);
        assert_eq!((with_local.len(), skipped_local), (1, 0));
    }
}
