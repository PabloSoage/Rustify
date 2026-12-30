//! Jellyfin as the user's own server (6.0): the same three fields as a Subsonic one, and the same rule for
//! what is a match. It says itself what it is (`/System/Info/Public`), so nobody has to choose.
//!
//! Signing in gives a token that lasts until it is revoked. It is kept while the app runs; one that stopped being
//! good is asked for again once.

use super::{hex, Config, Found, Song, TIMEOUT_MS};
use crate::env::{Env, EnvError, HttpRequest};
use sha2::{Digest, Sha256};

use serde::Deserialize;
use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};

/// What is known of each server address: `None` when it answered that it is not a Jellyfin.
static KNOWN: LazyLock<Mutex<HashMap<String, Option<String>>>> = LazyLock::new(Mutex::default);
/// The session of each account, by [`account`].
static SESSIONS: LazyLock<Mutex<HashMap<Account, Session>>> = LazyLock::new(Mutex::default);

#[derive(Debug, Clone)]
struct Session {
    token: String,
    user_id: String,
}

fn base(cfg: &Config) -> &str {
    cfg.server.trim_end_matches('/')
}

/// Server, user and password. Another password is another session.
type Account = (String, String, String);

fn account(cfg: &Config) -> Account {
    (base(cfg).to_string(), cfg.user.clone(), cfg.password.clone())
}

/// One device per account: Jellyfin ends the earlier session of a device that signs in again. It is told to the server and
/// listed there, so nothing of the password goes in it.
fn device(cfg: &Config) -> String {
    hex(&Sha256::digest(format!("{}\n{}", base(cfg), cfg.user).as_bytes()))[..16].to_string()
}

/// "Jellyfin Server 12.4.0" when that is what is at the address. A server that could not be reached is not remembered
/// as anything.
pub(super) async fn is_one<E: Env>(cfg: &Config) -> Option<String> {
    #[derive(Deserialize)]
    #[serde(rename_all = "PascalCase")]
    struct Info {
        product_name: String,
        #[serde(default)]
        version: String,
    }
    if let Some(known) = crate::locked(&KNOWN).get(base(cfg)) {
        return known.clone();
    }
    let response = E::fetch(HttpRequest::get(format!("{}/System/Info/Public", base(cfg))).timeout_ms(TIMEOUT_MS)).await.ok()?;
    let name = response.is_success().then(|| response.json::<Info>().ok()).flatten();
    let name = name.filter(|i| i.product_name.contains("Jellyfin")).map(|i| format!("{} {}", i.product_name, i.version).trim().to_string());
    // A 5xx may be a server starting up behind its proxy.
    if response.status < 500 {
        crate::locked(&KNOWN).insert(base(cfg).to_string(), name.clone());
    }
    name
}

fn authorization(cfg: &Config, token: Option<&str>) -> String {
    let device = device(cfg);
    let token = token.map(|t| format!(", Token=\"{t}\"")).unwrap_or_default();
    format!("MediaBrowser Client=\"Rustify\", Device=\"Rustify\", DeviceId=\"{device}\", Version=\"{}\"{token}", env!("CARGO_PKG_VERSION"))
}

async fn session<E: Env>(cfg: &Config) -> Result<Session, EnvError> {
    #[derive(Deserialize)]
    #[serde(rename_all = "PascalCase")]
    struct User {
        id: String,
    }
    #[derive(Deserialize)]
    #[serde(rename_all = "PascalCase")]
    struct Answer {
        access_token: String,
        user: User,
    }
    if let Some(s) = crate::locked(&SESSIONS).get(&account(cfg)) {
        return Ok(s.clone());
    }
    let request = HttpRequest::post(format!("{}/Users/AuthenticateByName", base(cfg)))
        .timeout_ms(TIMEOUT_MS)
        .header("Authorization", authorization(cfg, None))
        .body_json(&serde_json::json!({ "Username": cfg.user, "Pw": cfg.password }))?;
    let response = E::fetch(request).await?;
    if matches!(response.status, 400 | 401 | 403) {
        return Err(EnvError::Fetch("Jellyfin: wrong username or password".into()));
    }
    if !response.is_success() {
        return Err(EnvError::Fetch(format!("Jellyfin sign-in: HTTP {}", response.status)));
    }
    let answer: Answer = response.json()?;
    let session = Session { token: answer.access_token, user_id: answer.user.id };
    crate::locked(&SESSIONS).insert(account(cfg), session.clone());
    Ok(session)
}

/// Checks the account; the name and version come from [`is_one`].
pub(super) async fn sign_in<E: Env>(cfg: &Config) -> Result<(), EnvError> {
    crate::locked(&SESSIONS).remove(&account(cfg));
    session::<E>(cfg).await.map(|_| ())
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "PascalCase", default)]
struct Media {
    container: String,
    bitrate: Option<u32>,
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "PascalCase", default)]
struct Item {
    id: String,
    name: String,
    artists: Vec<String>,
    album_artist: Option<String>,
    /// Ten millionths of a second.
    run_time_ticks: Option<i64>,
    media_sources: Vec<Media>,
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "PascalCase", default)]
struct Items {
    items: Vec<Item>,
}

/// The first of the songs called something like `title` that `is_it` says is the one.
pub(super) async fn find<E: Env>(cfg: &Config, title: &str, is_it: impl Fn(&Song) -> bool) -> Result<Option<Found>, EnvError> {
    for again in [false, true] {
        let s = session::<E>(cfg).await?;
        let url = format!(
            "{}/Items?userId={}&searchTerm={}&includeItemTypes=Audio&recursive=true&limit=20&fields=MediaSources",
            base(cfg), urlencoding::encode(&s.user_id), urlencoding::encode(title)
        );
        let response =
            E::fetch(HttpRequest::get(url).timeout_ms(TIMEOUT_MS).header("Authorization", authorization(cfg, Some(&s.token)))).await?;
        if response.status == 401 && !again {
            crate::locked(&SESSIONS).remove(&account(cfg));
            continue;
        }
        if !response.is_success() {
            return Err(EnvError::Fetch(format!("Jellyfin search: HTTP {}", response.status)));
        }
        let items: Items = response.json()?;
        return Ok(items.items.into_iter().find_map(|item| {
            let media = item.media_sources.into_iter().next().unwrap_or_default();
            let artist = if item.artists.is_empty() { item.album_artist.unwrap_or_default() } else { item.artists.join("; ") };
            let song = Song {
                id: item.id,
                title: item.name,
                artist,
                duration: item.run_time_ticks.unwrap_or(0) / 10_000_000,
                // "mp3", or a list of what the container may be called: "mov,mp4,m4a".
                suffix: media.container.split(',').next_back().unwrap_or_default().to_string(),
                bit_rate: media.bitrate.unwrap_or(0) / 1000,
            };
            is_it(&song).then(|| Found {
                // `static`: the stored file, never a transcode. The player asks on its own, so the token goes in it.
                stream_url: format!("{}/Audio/{}/stream?static=true&ApiKey={}", base(cfg), urlencoding::encode(&song.id), s.token),
                id: song.id,
                suffix: song.suffix,
                bit_rate: song.bit_rate,
            })
        }));
    }
    Ok(None)
}

#[cfg(test)]
mod tests {
    use super::super::{find, ping};
    use super::*;

    #[test]
    fn the_device_told_to_the_server_says_nothing_of_the_password() {
        let one = cfg("jf-device");
        let other = Config { password: format!("{}, changed", one.password), ..one.clone() };
        assert_eq!(authorization(&one, None), authorization(&other, None));
        assert_ne!(account(&one), account(&other), "another password is another session");
    }
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    /// The address is the test's own: what is known of a server outlives the test that found it out.
    fn cfg(server: &str) -> Config {
        Config { server: format!("http://{server}:8096/"), user: "me".into(), password: "sesame".into() }
    }

    fn a_jellyfin(server: &str) {
        mock::on_prefix(format!("http://{server}:8096/System/Info/Public"), HttpResponse::ok(r#"{"ProductName":"Jellyfin Server","Version":"12.4.0"}"#));
        mock::on_prefix(format!("http://{server}:8096/Users/AuthenticateByName"), HttpResponse::ok(r#"{"AccessToken":"tok","User":{"Id":"u1"}}"#));
    }

    #[tokio::test]
    async fn it_is_recognised_signed_in_to_and_asked_once() {
        let _guard = mock::lock_and_reset();
        a_jellyfin("jf-find");
        mock::on_prefix(
            "http://jf-find:8096/Items?",
            HttpResponse::ok(
                r#"{"Items":[{"Id":"a","Name":"Jóga","Artists":["Sigur Rós"],"RunTimeTicks":3050000000},
                {"Id":"b","Name":"Jóga (2011 Remaster)","Artists":["Björk"],"RunTimeTicks":3050000000,"MediaSources":[{"Container":"flac","Bitrate":900000}]}]}"#,
            ),
        );
        let cfg = cfg("jf-find");
        assert_eq!(ping::<MockEnv>(&cfg).await.unwrap(), "Jellyfin Server 12.4.0");
        let found = find::<MockEnv>(&cfg, "Jóga", &["Björk".into()], 305_000).await.unwrap().unwrap();
        assert_eq!((found.id.as_str(), found.suffix.as_str(), found.bit_rate), ("b", "flac", 900));
        assert_eq!(found.stream_url, "http://jf-find:8096/Audio/b/stream?static=true&ApiKey=tok");
        let requests = mock::state().requests.clone();
        assert_eq!(requests.iter().filter(|r| r.url.contains("Authenticate")).count(), 1, "one sign-in serves both");
        assert_eq!(requests.iter().filter(|r| r.url.contains("Info/Public")).count(), 1);
        assert!(requests.iter().all(|r| !r.url.contains("sesame")), "the password is never in an address");
    }

    #[tokio::test]
    async fn a_wrong_password_says_so() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("http://jf-wrong:8096/System/Info/Public", HttpResponse::ok(r#"{"ProductName":"Jellyfin Server"}"#));
        mock::on_prefix("http://jf-wrong:8096/Users/", HttpResponse { status: 401, ..HttpResponse::ok("") });
        let e = ping::<MockEnv>(&cfg("jf-wrong")).await.unwrap_err();
        assert!(e.to_string().contains("wrong username or password"), "{e}");
    }
}
