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
use std::fmt;
use std::sync::{Arc, Mutex};

const ORIGIN: &str = "https://music.youtube.com";
const USER_AGENT: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";
/// Used until the site's own page says which one it runs.
const CLIENT_VERSION: &str = "1.20261201.01.00";
const TIMEOUT_MS: u64 = 15_000;
/// The most songs read from the account at once: a page is a hundred, and each is a request.
const LIKED_MAX: usize = 1_000;
const SHELF_MAX: usize = 200;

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

static ACCOUNT: Mutex<Option<Arc<Account>>> = Mutex::new(None);
/// The reading half and the cookie it was made for: made on the first read, since it asks the site for
/// the session once more.
static READER_PIPE: Mutex<Option<(String, RustyPipe)>> = Mutex::new(None);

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

/// Who the account is, for Settings to say.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct YtmAccount {
    pub name: String,
    pub handle: String,
    pub image_url: String,
}

/// Signs in with `cookie`: asks the site whether it still knows it, and answers who it is.
pub async fn sign_in<E: Env>(cookie: &str) -> Result<YtmAccount, AccountError> {
    let cookie = normalise(cookie).ok_or(AccountError::SignedOut)?;
    let sapisid = sapisid(&cookie).ok_or(AccountError::SignedOut)?;
    let req = HttpRequest::new(Method::Get, format!("{ORIGIN}/"))
        .header("User-Agent", USER_AGENT)
        .header("Cookie", cookie.clone())
        .header("Accept-Language", "en")
        .timeout_ms(TIMEOUT_MS);
    let page = E::fetch(req).await?;
    if !page.is_success() {
        return Err(AccountError::Status(page.status));
    }
    let page = page.text();
    if config(&page, "LOGGED_IN") != Some("true") {
        return Err(AccountError::SignedOut);
    }
    // "<channel>||<user>" for a brand account, "<user>||" for the person's own.
    let page_id = config(&page, "DATASYNC_ID")
        .and_then(|id| id.split_once("||"))
        .filter(|(_, user)| !user.is_empty())
        .map(|(channel, _)| channel.to_string());
    let account = Arc::new(Account {
        sapisid,
        client_version: config(&page, "INNERTUBE_CLIENT_VERSION").unwrap_or(CLIENT_VERSION).to_string(),
        session_index: config(&page, "SESSION_INDEX").unwrap_or("0").to_string(),
        page_id,
        cookie,
    });
    let menu = post::<E>(&account, "account/account_menu", json!({})).await?;
    *ACCOUNT.lock().unwrap_or_else(|e| e.into_inner()) = Some(account);
    Ok(who(&menu))
}

pub fn sign_out() {
    *ACCOUNT.lock().unwrap_or_else(|e| e.into_inner()) = None;
    *READER_PIPE.lock().unwrap_or_else(|e| e.into_inner()) = None;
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
    }
}

async fn post<E: Env>(account: &Account, path: &str, mut body: Value) -> Result<Value, AccountError> {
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
        _ => Ok(answer.json::<Value>().unwrap_or(Value::Null)),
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
    let known = READER_PIPE.lock().unwrap_or_else(|e| e.into_inner()).clone();
    if let Some((cookie, rp)) = known {
        if cookie == account.cookie {
            return Ok(rp.query().authenticated());
        }
    }
    let rp = RustyPipe::builder().no_storage().no_reporter().build().map_err(read_error)?;
    bounded("user_auth_set_cookie", rp.user_auth_set_cookie(account.cookie.clone()))
        .await
        .ok_or_else(|| AccountError::Network("timed out".into()))?
        .map_err(read_error)?;
    *READER_PIPE.lock().unwrap_or_else(|e| e.into_inner()) = Some((account.cookie.clone(), rp.clone()));
    Ok(rp.query().authenticated())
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
            let mut liked = bounded("music_liked_tracks", q.music_liked_tracks()).await?.map_err(read_error).ok()?.tracks;
            // Each page is a request of its own: what one of them fails to bring does not lose the others.
            let _ = tokio::time::timeout(std::time::Duration::from_secs(60), liked.extend_limit(&q, LIKED_MAX)).await;
            Some(liked.items)
        },
        async {
            let mut p = bounded("music_saved_albums", q.music_saved_albums()).await?.ok()?;
            let _ = bounded("music_saved_albums more", p.extend_limit(&q, SHELF_MAX)).await;
            Some(p.items)
        },
        async {
            let mut p = bounded("music_saved_artists", q.music_saved_artists()).await?.ok()?;
            let _ = bounded("music_saved_artists more", p.extend_limit(&q, SHELF_MAX)).await;
            Some(p.items)
        },
        async {
            let mut p = bounded("music_saved_playlists", q.music_saved_playlists()).await?.ok()?;
            let _ = bounded("music_saved_playlists more", p.extend_limit(&q, SHELF_MAX)).await;
            Some(p.items)
        },
    );
    let missing: Vec<String> = [
        ("tracks", tracks.is_none()),
        ("albums", albums.is_none()),
        ("artists", artists.is_none()),
        ("playlists", playlists.is_none()),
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
}
