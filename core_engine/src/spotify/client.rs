// core_engine/src/spotify/client.rs
//
// Central Spotify client — Hybrid GraphQL + REST approach.
// Auth uses open.spotify.com (NOT the official REST API).
// Data operations use BOTH GraphQL (for pagination/IDs) and REST (for details)
// exactly replicating the spotify-gql-client behavior.

use serde::{de::DeserializeOwned, Serialize};
use serde_json::Value;
use std::collections::HashMap;
use std::marker::PhantomData;
use std::sync::{OnceLock, RwLock};
use totp_rs::{Algorithm, Secret, TOTP};

use crate::env::android::AndroidEnv;
use crate::env::{storage, Env, EnvError, HttpRequest, HttpResponse, LogLevel, Method};
use crate::spotify::models::*;

pub use super::gql_parse::*;
pub use super::web_player::*;
use super::web_player::{web_player_nuance, StoredNuance, NUANCE_FRESH_MS, NUANCE_KEY};

// =============================================================================
// GLOBAL SINGLETON
// =============================================================================

/// The process-wide Spotify client.
///
/// **There is no lock around it, and that is the point.** Until 3.1 this was an
/// `OnceLock<RwLock<SpotifyClient>>`, and `login`, `refresh_token` and `restore_session` each took
/// the *write* guard and then `.await`ed a network round-trip while holding it. Every other bridge
/// takes a read guard, so for the whole duration of a slow token restore — ten seconds on a bad
/// connection — every other call into the engine was parked on that lock. Including
/// `isSpotifyAuthenticatedNative`, which reads one `Option` and is called from the main thread at
/// startup, and `setLanguageNative`, and `getSpotifyHashesNative`.
///
/// That is the app not responding while the app still works: the UI thread is stuck on a mutex
/// behind a socket, but every coroutine already dispatched keeps running. It matches the report in
/// §7.1 of the plan exactly — "you can use the app but the home screen does not load".
///
/// The fix is not "be careful not to hold the guard across an await". It is to have no guard to
/// hold: the mutable session lives behind its own small `RwLock` *inside* the client (as the token
/// cache, the hashes and the cache dir already did), every method takes `&self`, and the guards are
/// held for the few instructions it takes to read or replace an `Option`. Nothing here can block on
/// anything that touches the network, because nothing here holds a lock while it does.
pub static SPOTIFY_CLIENT: OnceLock<SpotifyClient> = OnceLock::new();

pub fn get_spotify_client() -> &'static SpotifyClient {
    SPOTIFY_CLIENT.get_or_init(SpotifyClient::new)
}

// =============================================================================
// ERROR TYPE
// =============================================================================

#[derive(Debug)]
pub enum SpotifyError {
    NotAuthenticated,
    TokenExpired,
    ApiError(u16, String),
    NetworkError(String),
    ParseError(String),
    InternalError(String),
}

impl std::fmt::Display for SpotifyError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            SpotifyError::NotAuthenticated => write!(f, "User not authenticated"),
            SpotifyError::TokenExpired => write!(f, "Access token expired"),
            SpotifyError::ApiError(status, msg) => write!(f, "API error {}: {}", status, msg),
            SpotifyError::NetworkError(msg) => write!(f, "Network error: {}", msg),
            SpotifyError::ParseError(msg) => write!(f, "Parse error: {}", msg),
            SpotifyError::InternalError(msg) => write!(f, "Internal error: {}", msg),
        }
    }
}

impl std::error::Error for SpotifyError {}

// `From<reqwest::Error>` was removed in 3.0: nothing in this layer can produce one any more. The
// Spotify client no longer knows which HTTP stack it is talking through — `EnvError` is what it
// sees, and `AndroidEnv` is the only place `reqwest` still appears.

impl From<serde_json::Error> for SpotifyError {
    fn from(e: serde_json::Error) -> Self {
        SpotifyError::ParseError(e.to_string())
    }
}

impl From<EnvError> for SpotifyError {
    fn from(e: EnvError) -> Self {
        match e {
            // A failed `fetch` is a transport failure by definition: an HTTP error status is a
            // *successful* fetch and arrives in `HttpResponse::status`.
            EnvError::Fetch(m) => SpotifyError::NetworkError(m),
            EnvError::Serde(m) => SpotifyError::ParseError(m),
            EnvError::Storage(m) | EnvError::Other(m) => SpotifyError::InternalError(m),
        }
    }
}

pub type SpotifyResult<T> = Result<T, SpotifyError>;

// =============================================================================
// GQL REQUEST TYPES
// =============================================================================

#[derive(Debug, Serialize)]
pub struct GqlRequest {
    pub variables: Value,
    #[serde(rename = "operationName")]
    pub operation_name: String,
    pub extensions: GqlExtensions,
}

#[derive(Debug, Serialize)]
pub struct GqlExtensions {
    #[serde(rename = "persistedQuery")]
    pub persisted_query: GqlPersistedQuery,
}

#[derive(Debug, Serialize)]
pub struct GqlPersistedQuery {
    pub version: u32,
    #[serde(rename = "sha256Hash")]
    pub sha256_hash: String,
}

// =============================================================================
// SPOTIFY CLIENT
// =============================================================================

/// Treat a token as expired this long before it really is, so a request that is valid when it is
/// built is still valid when it lands.
const ACCESS_TOKEN_MARGIN_MS: u64 = 30_000;

/// GraphQL operations that read the public catalogue and so can run on the anonymous token.
///
/// A list of what is allowed rather than of what is not: an operation added later without thinking
/// about it keeps requiring a session, which fails loudly, instead of silently running anonymous.
const PUBLIC_GQL_OPERATIONS: &[&str] = &[
    "fetchPlaylist",
    "getAlbum",
    "getTrack",
    "queryArtistOverview",
    "queryTrackCreditsGroupedModal",
    "searchAlbums",
    "searchArtists",
    "searchDesktop",
    "searchPlaylists",
    "searchTracks",
];

/// Longest `Retry-After` worth waiting out inside a request. See [`SpotifyClient::send_with_retry`].
const MAX_RETRY_AFTER: std::time::Duration = std::time::Duration::from_secs(3);

const SPOTIFY_API_BASE: &str = "https://api.spotify.com/v1";
const SPOTIFY_GQL_BASE: &str = "https://api-partner.spotify.com/pathfinder/v2/query";
const SPCLIENT_BASE: &str = "https://spclient.wg.spotify.com";

/// GitHub gist containing the TOTP nuance (shared secret + version).
const NUANCE_GIST_URL: &str = "https://api.github.com/gists/22ed9c6ba463899e933427f7de1f0eef";

/// Spotify server time endpoint for TOTP synchronization.
const SERVER_TIME_URL: &str = "https://open.spotify.com/api/server-time";

/// The user agent every Spotify request presents.
///
/// A `&'static str` rather than a `String`: it used to be built once when the `reqwest::Client` was
/// constructed, and since requests became plain data it is stamped on **every** one — so returning
/// an owned `String` meant an allocation per request for a constant.
///
/// Keep it within a few versions of the current Chrome (4.3 moved it from 122, two years stale):
/// a browser that old is itself a signal to an anti-abuse system.
pub(super) fn generate_user_agent() -> &'static str {
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
}

/// How long the GQL hash scraper may take. Generous because it pulls the web-player bundle, which is
/// several megabytes, and then a series of chunks — but bounded, because it runs at login.
pub(super) const SCRAPE_TIMEOUT_MS: u64 = 30_000;

/// How long any single Spotify request may take before it is abandoned. Was a client-wide setting
/// on the old `reqwest::Client`; now stamped on every request by [`SpotifyClient::base_request`].
const REQUEST_TIMEOUT_MS: u64 = 15_000;

/// The Spotify client, generic over its platform.
///
/// `E` **defaults to [`AndroidEnv`]**, which is what makes this a small change rather than a
/// rewrite: every existing mention of `SpotifyClient` still means `SpotifyClient<AndroidEnv>` and
/// keeps compiling. A test writes `SpotifyClient::<MockEnv>::new()` and gets a client that touches
/// no network at all.
///
/// `PhantomData<fn() -> E>` rather than `PhantomData<E>`: the function-pointer form is `Send + Sync`
/// whatever `E` is, and this struct lives inside a `RwLock` in a `static`.
pub struct SpotifyClient<E: Env = AndroidEnv> {
    /// The signed-in user, behind its own lock so that changing it never means locking the client.
    /// See [`SPOTIFY_CLIENT`] for what that used to cost.
    session: RwLock<Session>,
    /// The anonymous web-player token and its expiry (ms), for public reads without a session.
    anonymous_token: RwLock<Option<(String, u64)>>,
    /// The `client-token` the web player sends to `spclient`, and when it expires (ms).
    pub(crate) client_token: RwLock<Option<(String, u64)>>,
    gql_hashes: RwLock<HashMap<String, String>>,
    /// One reading of the web player at a time: it is a hundred scripts, and at a first start the
    /// warm-up and the first request that needs a hash both wanted it. Only readings wait here.
    hash_reading: tokio::sync::Semaphore,
    cache_dir: RwLock<Option<String>>,
    accept_language: RwLock<Option<String>>,
    _env: PhantomData<fn() -> E>,
}

/// The mutable half of a signed-in session.
///
/// One struct rather than two fields so that the rule about it can be stated once: **the guard on
/// this is never held across an `await`.** Read what you need, drop the guard, do the network, take
/// the guard again to store the result.
#[derive(Debug, Default, Clone)]
struct Session {
    credentials: Option<SpotifyCredentials>,
    sp_dc: Option<String>,
}

impl<E: Env> SpotifyClient<E> {
    pub fn new() -> Self {
        Self {
            session: RwLock::new(Session::default()),
            anonymous_token: RwLock::new(None),
            client_token: RwLock::new(None),
            gql_hashes: RwLock::new(HashMap::new()),
            hash_reading: tokio::sync::Semaphore::new(1),
            cache_dir: RwLock::new(None),
            accept_language: RwLock::new(None),
            _env: PhantomData,
        }
    }

    /// A client with a session that does not expire, for the tests of what needs an account.
    #[cfg(test)]
    pub(crate) fn signed_in(token: &str) -> Self {
        let client = Self::new();
        client.session.write().unwrap_or_else(std::sync::PoisonError::into_inner).credentials = Some(SpotifyCredentials {
            client_id: "c".into(),
            access_token: token.into(),
            expiration: u64::MAX / 2,
            is_anonymous: false,
        });
        client
    }

    pub fn set_accept_language(&self, lang: &str) {
        *self.accept_language.write().unwrap_or_else(std::sync::PoisonError::into_inner) = Some(lang.to_string());
    }

    /// Every outgoing request starts here.
    ///
    /// The user agent and the timeout used to be baked into a single `reqwest::Client`, so they
    /// applied by construction. `Env::fetch` is deliberately unopinionated — a platform layer has no
    /// business knowing that Spotify wants to be talked to like a desktop browser — so those live
    /// here instead, in the one place that does know.
    pub(crate) fn base_request(&self, method: Method, url: impl Into<String>) -> HttpRequest {
        let mut req = HttpRequest::new(method, url)
            .header("User-Agent", generate_user_agent())
            .timeout_ms(REQUEST_TIMEOUT_MS);
        if let Some(lang) = self.accept_language.read().unwrap_or_else(std::sync::PoisonError::into_inner).clone() {
            req = req.header("Accept-Language", lang);
        }
        req
    }

    // =========================================================================
    // AUTHENTICATION
    // =========================================================================
    //
    // Every method here takes `&self`. That is not a style choice — see [`SPOTIFY_CLIENT`]. The
    // rule these all obey: **the session guard is never held across an `await`.** Take what is
    // needed, drop the guard, do the network, take the guard again to store the answer.

    pub async fn login_with_sp_dc(&self, sp_dc: &str) -> SpotifyResult<LoginResult> {
        // Stored before the request so a `refresh_token` racing this one has something to work
        // with, and dropped immediately: the fetch below is the ten-second part.
        {
            let mut session = self.session.write().unwrap_or_else(std::sync::PoisonError::into_inner);
            session.sp_dc = Some(sp_dc.to_string());
        }

        match self.fetch_access_token(sp_dc).await {
            Ok(creds) => {
                self.session.write().unwrap_or_else(std::sync::PoisonError::into_inner).credentials = Some(creds.clone());
                Ok(LoginResult {
                    success: true,
                    user: None,
                    error: None,
                    access_token: Some(creds.access_token),
                    expiration: Some(creds.expiration),
                })
            }
            Err(e) => {
                *self.session.write().unwrap_or_else(std::sync::PoisonError::into_inner) = Session::default();
                Ok(LoginResult {
                    success: false,
                    user: None,
                    error: Some(e.to_string()),
                    access_token: None,
                    expiration: None,
                })
            }
        }
    }

    pub async fn refresh_token(&self) -> SpotifyResult<()> {
        let sp_dc = self
            .session
            .read()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .sp_dc
            .clone()
            .ok_or(SpotifyError::NotAuthenticated)?;

        let creds = self.fetch_access_token(&sp_dc).await?;
        self.session.write().unwrap_or_else(std::sync::PoisonError::into_inner).credentials = Some(creds);
        Ok(())
    }

    pub fn is_authenticated(&self) -> bool {
        let session = self.session.read().unwrap_or_else(std::sync::PoisonError::into_inner);
        match &session.credentials {
            Some(creds) => self.now_ms() < creds.expiration,
            None => false,
        }
    }

    pub fn is_expired(&self) -> bool {
        !self.is_authenticated()
    }

    pub fn logout(&self) {
        *self.session.write().unwrap_or_else(std::sync::PoisonError::into_inner) = Session::default();
    }

    pub async fn restore_session(
        &self,
        sp_dc: &str,
        access_token: Option<&str>,
        expiration: Option<u64>,
    ) -> SpotifyResult<LoginResult> {
        {
            let mut session = self.session.write().unwrap_or_else(std::sync::PoisonError::into_inner);
            session.sp_dc = if sp_dc.is_empty() {
                None
            } else {
                Some(sp_dc.to_string())
            };
        }

        if let (Some(token), Some(exp)) = (access_token, expiration) {
            // A cached token with a minute to live is the whole reason this path exists: it makes
            // start-up free instead of a network round-trip on every launch.
            if self.now_ms() + 60_000 < exp {
                let creds = SpotifyCredentials {
                    client_id: String::new(),
                    access_token: token.to_string(),
                    expiration: exp,
                    is_anonymous: false,
                };
                self.session.write().unwrap_or_else(std::sync::PoisonError::into_inner).credentials = Some(creds);
                return Ok(LoginResult {
                    success: true,
                    user: None,
                    error: None,
                    access_token: Some(token.to_string()),
                    expiration: Some(exp),
                });
            }
        }

        self.login_with_sp_dc(sp_dc).await
    }

    /// The clock, through [`Env`] rather than `SystemTime`.
    ///
    /// The point of the abstraction: a test can wind this forward and watch a token expire without
    /// waiting an hour. `max(0)` because the trait speaks `i64` (a clock can be set before the
    /// epoch) and every comparison here is against a `u64` timestamp from Spotify.
    pub(crate) fn now_ms(&self) -> u64 {
        E::now_ms().max(0) as u64
    }

    // =========================================================================
    // AUTH INTERNAL HELPERS
    // =========================================================================

    async fn fetch_access_token(&self, sp_dc: &str) -> SpotifyResult<SpotifyCredentials> {
        self.fetch_web_player_token(Some(sp_dc)).await
    }

    /// A web-player token: the user's with `sp_dc`, an **anonymous** one without it.
    ///
    /// The anonymous one is what open.spotify.com uses before anyone signs in, and it reads public
    /// metadata — albums, artists, playlists, search — which is all the app needs without a session.
    async fn fetch_web_player_token(&self, sp_dc: Option<&str>) -> SpotifyResult<SpotifyCredentials> {
        // Fetch nuance and server time concurrently to speed up login
        let (nuance_res, server_time_res) = tokio::join!(
            self.fetch_nuance(),
            self.fetch_server_time()
        );

        let nuance = nuance_res?;
        let server_time = server_time_res?;
        let totp_code = self.generate_totp(&nuance.s, server_time)?;
        self.request_token(sp_dc, &totp_code, nuance.v).await
    }

    /// The TOTP secret the token endpoint wants, from the most trustworthy source that answers.
    ///
    /// It used to come only from a third party's gist: if that changed, vanished or GitHub
    /// rate-limited the phone, nobody could sign in. The web player carries the secret in its own
    /// bundle (`ej=[{secret:…,version:N}]`, measured identical to the gist on 2026-10-20), so that is
    /// the first source now. Order: one stored from the bundle in the last week → the bundle → the
    /// gist → the last one that worked, however old.
    async fn fetch_nuance(&self) -> SpotifyResult<TotpNuance> {
        let stored = storage::get_json::<E, StoredNuance>(NUANCE_KEY).await.ok().flatten();
        if let Some(s) = &stored {
            if E::now_ms() - s.fetched_at < NUANCE_FRESH_MS {
                return Ok(TotpNuance { v: s.v, s: s.s.clone() });
            }
        }
        match web_player_nuance::<E>().await {
            Ok(n) => {
                let record = StoredNuance { v: n.v, s: n.s.clone(), fetched_at: E::now_ms() };
                let _ = storage::set_json::<E, StoredNuance>(NUANCE_KEY, Some(&record)).await;
                return Ok(n);
            }
            Err(e) => E::log(LogLevel::Warn, "Spotify", &format!("TOTP from the web player failed: {e}")),
        }
        match self.gist_nuance().await {
            Ok(n) => Ok(n),
            Err(e) => match stored {
                Some(s) => Ok(TotpNuance { v: s.v, s: s.s }),
                None => Err(e),
            },
        }
    }

    async fn gist_nuance(&self) -> SpotifyResult<TotpNuance> {
        let req = self
            .base_request(Method::Get, NUANCE_GIST_URL)
            .header("Accept", "application/vnd.github.v3+json");
        let res = E::fetch(req).await?;

        if !res.is_success() {
            return Err(SpotifyError::ApiError(
                res.status,
                "Failed to fetch TOTP nuance from GitHub".into()
            ));
        }

        let gist: Value = res.json()?;

        let content_str = gist["files"]["nuances.json"]["content"]
            .as_str()
            .ok_or(SpotifyError::ParseError("Missing nuances.json in gist".into()))?;

        let mut nuances: Vec<TotpNuance> = serde_json::from_str(content_str)
            .map_err(|e| SpotifyError::ParseError(format!("Failed to parse nuances: {}", e)))?;

        nuances.sort_by_key(|n| std::cmp::Reverse(n.v));
        nuances.into_iter().next()
            .ok_or(SpotifyError::ParseError("No nuances found in gist".into()))
    }

    async fn fetch_server_time(&self) -> SpotifyResult<u64> {
        let res = E::fetch(self.base_request(Method::Get, SERVER_TIME_URL)).await?;

        if !res.is_success() {
            return Err(SpotifyError::ApiError(
                res.status,
                "Failed to fetch server time".into()
            ));
        }

        let time_resp: ServerTimeResponse = res.json()
            .map_err(|e| SpotifyError::ParseError(format!("Failed to parse server time: {}", e)))?;

        Ok(time_resp.server_time)
    }

    fn generate_totp(&self, secret_b32: &str, timestamp_seconds: u64) -> SpotifyResult<String> {
        let secret_bytes = Secret::Encoded(secret_b32.to_string())
            .to_bytes()
            .map_err(|e| SpotifyError::InternalError(format!("Failed to decode TOTP secret: {}", e)))?;

        let totp = TOTP::new(
            Algorithm::SHA1,
            6,
            1,
            30,
            secret_bytes,
        ).map_err(|e| SpotifyError::InternalError(format!("Failed to create TOTP: {}", e)))?;

        Ok(totp.generate(timestamp_seconds))
    }

    async fn request_token(&self, sp_dc: Option<&str>, totp: &str, totp_ver: u32) -> SpotifyResult<SpotifyCredentials> {
        // `transport` is what the page asks with a session, `init` what it asks before one exists.
        let reason = if sp_dc.is_some() { "transport" } else { "init" };
        let url = format!(
            "https://open.spotify.com/api/token?reason={}&productType=web-player&totp={}&totpServer={}&totpVer={}",
            reason, totp, totp, totp_ver
        );

        let mut req = self
            .base_request(Method::Get, url.as_str())
            .header("App-Platform", "WebPlayer");
        if let Some(sp_dc) = sp_dc {
            let clean_sp_dc = sp_dc.trim_start_matches("sp_dc=").trim_end_matches(';');
            req = req.header("Cookie", format!("sp_dc={};", clean_sp_dc));
        }
        let res = E::fetch(req).await?;

        if !res.is_success() {
            return Err(SpotifyError::ApiError(res.status, format!("Token request failed: {}", res.text())));
        }

        let creds: SpotifyCredentials = res.json()
            .map_err(|e| SpotifyError::ParseError(format!("Failed to parse token response: {}", e)))?;

        if creds.access_token.len() < 100 {
            E::log(
                LogLevel::Warn,
                "Spotify",
                &format!(
                    "access token is only {} chars (expected ~374); auth may not work",
                    creds.access_token.len()
                ),
            );
        }

        Ok(creds)
    }

    // =========================================================================
    // =========================================================================
    // ANONYMOUS TOKEN (public reads without a session)
    // =========================================================================

    pub fn set_cache_dir(&self, path: &str) {
        *self.cache_dir.write().unwrap_or_else(std::sync::PoisonError::into_inner) = Some(path.to_string());
        if let Err(e) = self.load_hashes_from_disk() {
            E::log(LogLevel::Info, "Spotify", &format!("Failed to load hashes from disk cache: {}", e));
        }
    }

    // `clone_http()` was removed in 3.0. It existed so other modules could borrow this client's
    // `reqwest::Client`; there is no client to borrow now — callers use `E::fetch` directly, which
    // is the same HTTP stack without the coupling.

    pub fn update_gql_hashes(&self, new_hashes: HashMap<String, String>) {
        {
            let mut cache = self.gql_hashes.write().unwrap_or_else(std::sync::PoisonError::into_inner);
            *cache = new_hashes;
        }
        // They were read out of megabytes of bundles.
        crate::memory::give_back_soon();
        if let Err(e) = self.save_hashes_to_disk() {
            E::log(LogLevel::Info, "Spotify", &format!("Failed to save hashes to disk cache: {}", e));
        }
    }

    /// Returns a snapshot of the current GQL operation hashes cache.
    pub fn get_gql_hashes_snapshot(&self) -> HashMap<String, String> {
        self.gql_hashes.read().unwrap_or_else(std::sync::PoisonError::into_inner).clone()
    }


    fn get_hashes_file_path(&self) -> Option<std::path::PathBuf> {
        let dir = self.cache_dir.read().unwrap_or_else(std::sync::PoisonError::into_inner);
        dir.as_ref().map(|d| std::path::Path::new(d).join("spotify_gql_hashes.json"))
    }

    pub fn load_hashes_from_disk(&self) -> Result<(), Box<dyn std::error::Error>> {
        if let Some(path) = self.get_hashes_file_path() {
            if path.exists() {
                let file = std::fs::File::open(path)?;
                let reader = std::io::BufReader::new(file);
                let loaded_hashes: HashMap<String, String> = serde_json::from_reader(reader)?;
                let mut cache = self.gql_hashes.write().unwrap_or_else(std::sync::PoisonError::into_inner);
                *cache = loaded_hashes;
                E::log(LogLevel::Info, "Spotify", &format!("Loaded {} GQL operation hashes from disk cache", cache.len()));
            }
        }
        Ok(())
    }

    pub fn save_hashes_to_disk(&self) -> Result<(), Box<dyn std::error::Error>> {
        if let Some(path) = self.get_hashes_file_path() {
            let file = std::fs::File::create(path)?;
            let writer = std::io::BufWriter::new(file);
            let cache = self.gql_hashes.read().unwrap_or_else(std::sync::PoisonError::into_inner);
            serde_json::to_writer_pretty(writer, &*cache)?;
            E::log(LogLevel::Info, "Spotify", &format!("Saved {} GQL operation hashes to disk cache", cache.len()));
        }
        Ok(())
    }

    /// The anonymous web-player token, cached until shortly before it expires.
    ///
    /// Replaces a client-credentials grant made with another application's id and secret, written
    /// in this file. Those could be revoked by their owner at any moment — taking every public read
    /// down with them — and publishing them was not ours to do. The page itself reads public data
    /// with this token before anyone signs in; so do we.
    pub async fn fetch_anonymous_token(&self) -> SpotifyResult<String> {
        {
            let token_lock = self.anonymous_token.read().unwrap_or_else(std::sync::PoisonError::into_inner);
            if let Some((ref token, expiration)) = *token_lock {
                if self.now_ms() + ACCESS_TOKEN_MARGIN_MS < expiration {
                    return Ok(token.clone());
                }
            }
        }

        let creds = self.fetch_web_player_token(None).await?;
        *self.anonymous_token.write().unwrap_or_else(std::sync::PoisonError::into_inner) =
            Some((creds.access_token.clone(), creds.expiration));
        Ok(creds.access_token)
    }

    /// The token for a **read**: the user's when signed in, the anonymous one when nobody is.
    ///
    /// Only `NotAuthenticated` falls back. An expired user token stays an error, because that error
    /// is what makes the Kotlin side refresh the session; reading with an anonymous token instead
    /// would quietly turn a personal Home into a public one and never repair the session.
    async fn read_token(&self) -> SpotifyResult<String> {
        match self.access_token() {
            Ok(token) => Ok(token),
            Err(SpotifyError::NotAuthenticated) => self.fetch_anonymous_token().await,
            Err(other) => Err(other),
        }
    }

    // =========================================================================
    // REST API (api.spotify.com/v1)
    // =========================================================================

    /// Get the current access token string.
    ///
    /// Refuses to hand out a token that has already expired. That sounds obvious, and it was not
    /// what this did: it returned whatever was stored, so every request kept presenting a dead
    /// token and coming back `401 Missing/invalid/expired access token` — including
    /// `api_get`, which has a fallback token for public data that could never be
    /// reached, because this returned `Ok` and the fallback only runs on `Err`.
    ///
    /// The margin is for the request that is fine when it is built and expired by the time it
    /// arrives.
    /// Returns an owned `String` rather than a `&str` since 3.1: the token lives behind the session
    /// lock now, and handing out a reference into it would mean handing out the guard's lifetime.
    /// Every caller already wrote `.to_string()` anyway.
    /// The `clientId` the signed-in session's token was issued for. `client-token` is asked for it.
    pub(crate) fn session_client_id(&self) -> Option<String> {
        let session = self.session.read().unwrap_or_else(std::sync::PoisonError::into_inner);
        session.credentials.as_ref().map(|c| c.client_id.clone()).filter(|id| !id.is_empty())
    }

    pub fn access_token(&self) -> SpotifyResult<String> {
        let session = self.session.read().unwrap_or_else(std::sync::PoisonError::into_inner);
        let creds = session
            .credentials
            .as_ref()
            .ok_or(SpotifyError::NotAuthenticated)?;
        if self.now_ms() + ACCESS_TOKEN_MARGIN_MS >= creds.expiration {
            return Err(SpotifyError::TokenExpired);
        }
        Ok(creds.access_token.clone())
    }

    /// Check if response was successful, extract error body if not.
    fn check_response_success(res: HttpResponse) -> SpotifyResult<HttpResponse> {
        if !res.is_success() {
            return Err(SpotifyError::ApiError(res.status, res.text()));
        }
        Ok(res)
    }

    /// Send a request with automatic retries on transient network failures and
    /// rate-limiting / 5xx responses (E10 RC-3). Up to 3 attempts with exponential
    /// backoff (400ms, 800ms, 1600ms). Honours `Retry-After` when present.
    /// AUTH/401 and other permanent errors are returned immediately so the caller
    /// can refresh the session or surface the error.
    ///
    /// Takes the request **by value** now that a request is plain data. The old signature took a
    /// closure building a `reqwest::RequestBuilder` because a builder cannot be reused, and every
    /// caller carried a `try_clone().unwrap_or_else(|| …rebuild the whole thing…)` to work around
    /// it. Cloning a struct needs no fallback path, so five of those disappeared.
    async fn send_with_retry(&self, req: HttpRequest) -> SpotifyResult<HttpResponse> {
        let mut delay = std::time::Duration::from_millis(400);
        for attempt in 0..3u32 {
            match E::fetch(req.clone()).await {
                Ok(r) => {
                    let code = r.status;
                    if code == 429 || (500..600).contains(&code) {
                        if attempt == 2 {
                            return Ok(r);
                        }
                        let wait = r
                            .header("retry-after")
                            .and_then(|v| v.parse::<u64>().ok())
                            .map(std::time::Duration::from_secs)
                            .unwrap_or(delay);
                        // Honouring an arbitrarily long `Retry-After` blocks the caller for as long
                        // as Spotify feels like, and a rate limit measured in tens of seconds is not
                        // something to wait out inside a tap: the UI sat frozen with no feedback for
                        // a minute and then showed a 429 anyway. Past the cap, hand the response
                        // back now so the caller can say "rate limited, try again shortly" while it
                        // still means something.
                        if wait > MAX_RETRY_AFTER {
                            return Ok(r);
                        }
                        tokio::time::sleep(wait).await;
                        delay *= 2;
                        continue;
                    }
                    return Ok(r);
                }
                Err(e) => {
                    // Every `Err` from `fetch` is a transport failure — timeout, DNS, connection
                    // refused — because an HTTP error status comes back as `Ok`. The old code had to
                    // sort `reqwest::Error` into transient and permanent kinds; there is nothing
                    // left to sort, so all of them are worth one more attempt.
                    if attempt == 2 {
                        return Err(SpotifyError::from(e));
                    }
                    tokio::time::sleep(delay).await;
                    delay *= 2;
                }
            }
        }
        unreachable!()
    }

    /// Sends, retries, and rejects an error status — the three steps every REST call repeated.
    pub(crate) async fn send_checked(&self, req: HttpRequest) -> SpotifyResult<HttpResponse> {
        let res = self.send_with_retry(req).await?;
        Self::check_response_success(res)
    }

    pub async fn api_get<T: DeserializeOwned>(&self, path: &str) -> SpotifyResult<T> {
        let token = self.read_token().await?;
        let url = format!("{}{}", SPOTIFY_API_BASE, path);

        let req = self.base_request(Method::Get, url).bearer(&token);
        let res = self.send_checked(req).await?;
        res.json()
            .map_err(|e| SpotifyError::ParseError(format!("api_get parse error: {}", e)))
    }

    /// GET on Spotify's internal service host, as the web player calls it (4.3).
    ///
    /// The routes come from the official clients (docs `serie-4.x/04`); which ones answer the
    /// anonymous token was measured, not assumed — `inspiredby-mix` does, `color-lyrics` does not.
    /// [`Self::read_token`] decides which token goes, so a signed-in user's own is used when there is
    /// one and an expired session still surfaces as `TokenExpired`.
    pub async fn spclient_get(&self, path: &str) -> SpotifyResult<Value> {
        let token = self.read_token().await?;
        let req = self
            .base_request(Method::Get, format!("{}{}", SPCLIENT_BASE, path))
            .bearer(&token)
            .header("App-Platform", "WebPlayer")
            .header("Accept", "application/json")
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/");
        let res = self.send_checked(req).await?;
        res.json()
            .map_err(|e| SpotifyError::ParseError(format!("spclient parse error: {}", e)))
    }

    /// [`Self::spclient_get`] with a JSON body, for the routes the official clients POST to
    /// (`playlistextender` is one, and it answers the anonymous token — measured 2026-10-20).
    pub async fn spclient_post(&self, path: &str, body: &Value) -> SpotifyResult<Value> {
        let token = self.read_token().await?;
        let req = self
            .base_request(Method::Post, format!("{}{}", SPCLIENT_BASE, path))
            .bearer(&token)
            .header("App-Platform", "WebPlayer")
            .header("Accept", "application/json")
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .body_json(body)?;
        let res = self.send_checked(req).await?;
        res.json()
            .map_err(|e| SpotifyError::ParseError(format!("spclient parse error: {}", e)))
    }

    /// Writes are **user-scoped**, so there is deliberately no anonymous fallback here.
    ///
    /// The anonymous token can read public metadata, which is why [`api_get`] falls back to one. It cannot
    /// touch a user's library: `POST /playlists/{id}/tracks` with one comes back 400/403, which the
    /// Kotlin retry layer classifies as permanent and gives up on — "adding to a playlist fails
    /// with a 400". Propagating `TokenExpired` instead classifies as AUTH, which refreshes the
    /// session and retries, and that is the outcome the caller actually wants.
    pub async fn api_post<T: DeserializeOwned>(&self, path: &str, body: &Value) -> SpotifyResult<T> {
        let token = self.access_token()?;
        let url = format!("{}{}", SPOTIFY_API_BASE, path);

        let req = self
            .base_request(Method::Post, url)
            .bearer(&token)
            .body_json(body)?;
        let res = self.send_checked(req).await?;
        res.json()
            .map_err(|e| SpotifyError::ParseError(format!("api_post parse error: {}", e)))
    }

    /// User-scoped write. No anonymous fallback — see [`api_post`].
    pub async fn api_put(&self, path: &str, body: &Value) -> SpotifyResult<()> {
        let token = self.access_token()?;
        let url = format!("{}{}", SPOTIFY_API_BASE, path);

        let req = self
            .base_request(Method::Put, url)
            .bearer(&token)
            .body_json(body)?;
        self.send_checked(req).await?;
        Ok(())
    }

    /// User-scoped write. No anonymous fallback — see [`api_post`].
    pub async fn api_delete(&self, path: &str, body: &Value) -> SpotifyResult<()> {
        let token = self.access_token()?;
        let url = format!("{}{}", SPOTIFY_API_BASE, path);

        let req = self
            .base_request(Method::Delete, url)
            .bearer(&token)
            .body_json(body)?;
        self.send_checked(req).await?;
        Ok(())
    }

    // =========================================================================
    // REST BATCH ENDPOINTS
    // =========================================================================

    /// Batch-fetch full tracks from REST API.  Uses RestBatchTracksResponse
    /// (snake_case) to deserialize correctly, then converts to domain FullTrack.
    pub async fn batch_get_tracks(&self, ids: &[String]) -> SpotifyResult<Vec<FullTrack>> {
        if ids.is_empty() {
            return Ok(vec![]);
        }

        let mut all_tracks: Vec<FullTrack> = Vec::new();
        // Spotify limits /v1/tracks to 50 IDs per request
        for chunk in ids.chunks(50) {
            let joined = chunk.join(",");
            let path = format!("/tracks?ids={}", joined);
            let response: RestBatchTracksResponse = self.api_get(&path).await?;
            all_tracks.extend(response.tracks.into_iter().flatten().map(FullTrack::from));
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }

        Ok(all_tracks)
    }

    /// Batch-fetch full albums from REST API.
    pub async fn batch_get_albums(&self, ids: &[String]) -> SpotifyResult<Vec<FullAlbum>> {
        if ids.is_empty() {
            return Ok(vec![]);
        }

        let mut all_albums: Vec<FullAlbum> = Vec::new();
        // Spotify limits /v1/albums to 20 IDs per request
        for chunk in ids.chunks(20) {
            let joined = chunk.join(",");
            let path = format!("/albums?ids={}", joined);
            let response: RestBatchAlbumsResponse = self.api_get(&path).await?;
            all_albums.extend(response.albums.into_iter().flatten().map(FullAlbum::from));
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }

        Ok(all_albums)
    }

    /// Batch-fetch full artists from REST API.
    pub async fn batch_get_artists(&self, ids: &[String]) -> SpotifyResult<Vec<FullArtist>> {
        if ids.is_empty() {
            return Ok(vec![]);
        }

        let mut all_artists: Vec<FullArtist> = Vec::new();
        // Spotify limits /v1/artists to 50 IDs per request
        for chunk in ids.chunks(50) {
            let joined = chunk.join(",");
            let path = format!("/artists?ids={}", joined);
            let response: RestBatchArtistsResponse = self.api_get(&path).await?;
            all_artists.extend(response.artists.into_iter().flatten().map(FullArtist::from));
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }

        Ok(all_artists)
    }

    // =========================================================================
    // GRAPHQL API (api-partner.spotify.com)
    // =========================================================================

    /// Perform a GraphQL persisted query POST to the Spotify partner API.
    pub async fn gql_post(&self, variables: Value, operation_name: &str, sha256_hash: &str) -> SpotifyResult<Value> {
        // Public catalogue reads work without a session (the anonymous token); anything about the
        // user — their library, their Home, a write — still needs the user's own.
        let token = if PUBLIC_GQL_OPERATIONS.contains(&operation_name) {
            self.read_token().await?
        } else {
            self.access_token()?
        };

        let hash = if sha256_hash.is_empty() {
            self.get_gql_hash(operation_name).await?
        } else {
            sha256_hash.to_string()
        };

        let body = GqlRequest {
            variables,
            operation_name: operation_name.to_string(),
            extensions: GqlExtensions {
                persisted_query: GqlPersistedQuery {
                    version: 1,
                    sha256_hash: hash,
                },
            },
        };

        let req = self
            .base_request(Method::Post, SPOTIFY_GQL_BASE)
            .bearer(&token)
            .header("App-Platform", "WebPlayer")
            .body_json(&body)?;

        let res = self.send_checked(req).await?;

        let json: Value = res.json()
            .map_err(|e| SpotifyError::ParseError(format!("GQL {} parse error: {}", operation_name, e)))?;

        if let Some(errors) = json.get("errors") {
            if let Some(arr) = errors.as_array() {
                if let Some(first) = arr.first() {
                    let msg = first.get("message")
                        .and_then(|m| m.as_str())
                        .unwrap_or("Unknown GraphQL error");
                    return Err(SpotifyError::ApiError(400, msg.to_string()));
                }
            }
        }
        if let Some(error) = json.get("error") {
            let msg = error.get("message")
                .and_then(|m| m.as_str())
                .unwrap_or("Unknown GraphQL error");
            return Err(SpotifyError::ApiError(400, msg.to_string()));
        }

        Ok(json)
    }

    /// Reads the web player's operation hashes again if it changed, or if there are none. False when
    /// what is on disk is current.
    pub async fn refresh_hashes(&self) -> SpotifyResult<bool> {
        let _one = self.hash_reading.acquire().await;
        let have_some = !self.get_gql_hashes_snapshot().is_empty();
        let fresh = refresh_gql_hashes::<E>(have_some).await?;
        Ok(fresh.map(|hashes| self.update_gql_hashes(hashes)).is_some())
    }

    /// For an operation nothing known has a hash for: whoever was already reading may have brought it.
    async fn fetch_gql_hashes(&self, operation_name: &str) -> SpotifyResult<()> {
        let _one = self.hash_reading.acquire().await;
        if !self.get_gql_hashes_snapshot().contains_key(operation_name) {
            self.update_gql_hashes(scrape_gql_hashes::<E>().await?);
        }
        Ok(())
    }

    /// Retrieve GQL operation hash by name, either from cache or scraping open.spotify.com, with hardcoded fallbacks.
    pub async fn get_gql_hash(&self, operation_name: &str) -> SpotifyResult<String> {
        // First try reading from cache
        {
            let cache = self.gql_hashes.read().unwrap_or_else(std::sync::PoisonError::into_inner);
            if let Some(hash) = cache.get(operation_name) {
                return Ok(hash.clone());
            }
        }

        // If not found, fetch them
        if let Err(e) = self.fetch_gql_hashes(operation_name).await {
            E::log(LogLevel::Info, "Spotify", &format!("Failed to fetch GQL hashes dynamically: {}. Using fallback.", e));
        }

        // Try reading from cache again
        {
            let cache = self.gql_hashes.read().unwrap_or_else(std::sync::PoisonError::into_inner);
            if let Some(hash) = cache.get(operation_name) {
                return Ok(hash.clone());
            }
        }

        // Fallback static hashes for common operations just in case
        let fallback = match operation_name {
            "getAlbum" => "317769974246830509a25b3992b8d00ca45a556dfbfbf6d8b9415c1e5509c25f",
            "fetchPlaylist" => "63df14979e27306db09b9f71c4c1a792440026e64c39ebc6381df43d46342807",
            // The old one answers "Invalid query hash"; this is the desktop client 1.305's (2026-10-21).
            "queryArtistOverview" => "1ac33ddab5d39a3a9c27802774e6d78b9405cc188c6f75aed007df2a32737c72",
            "searchDesktop" => "4801118d4a100f756e833d33984436a3899cff359c532f8fd3aaf174b60b3b49",
            "searchTracks" => "bc1ca2fcd0ba1013a0fc88e6cc4f190af501851e3dafd3e1ef85840297694428",
            "searchAlbums" => "a71d2c993fc98e1c880093738a55a38b57e69cc4ce5a8c113e6c5920f9513ee2",
            "searchArtists" => "0e6f9020a66fe15b93b3bb5c7e6484d1d8cb3775963996eaede72bac4d97e909",
            "searchPlaylists" => "fc3a690182167dbad20ac7a03f842b97be4e9737710600874cb903f30112ad58",
            "queryWhatsNewFeed" => "3b53dede3c6054e8b7c962dd280eb6761c5d1c82b06b039f4110d76a62b4966b",
            "addToLibrary" => "a3c1ff58e6a36fec5fe1e3a193dc95d9071d96b9ba53c5ba9c1494fb1ee73915",
            "removeFromLibrary" => "a3c1ff58e6a36fec5fe1e3a193dc95d9071d96b9ba53c5ba9c1494fb1ee73915",
            "getTrack" => "612585ae06ba435ad26369870deaae23b5c8800a256cd8a57e08eddc25a37294",
            // From the desktop client 1.305 (docs serie-4.x/datos); answers the anonymous token.
            "queryTrackCreditsGroupedModal" => "f135fb9be58a72d041ab5d214d817021a272405d883860468e2627afb01a3ca9",
            _ => "",
        };

        if !fallback.is_empty() {
            E::log(LogLevel::Info, "Spotify", &format!("GQL hash for {} not found, using static fallback", operation_name));
            return Ok(fallback.to_string());
        }

        Err(SpotifyError::InternalError(format!("Could not find hash for GQL operation: {}", operation_name)))
    }
}

impl<E: Env> Default for SpotifyClient<E> {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};

    /// The point of point A, demonstrated: a real `SpotifyClient`, exercised end to end, with no
    /// network, no device and no Android. None of this was testable before 3.0.
    fn client() -> SpotifyClient<MockEnv> {
        SpotifyClient::<MockEnv>::new()
    }

    /// What the anonymous token needs on the wire: the TOTP secret, the server clock and the token
    /// endpoint itself, answering with `token`.
    fn mock_anonymous_token(token: &str) {
        mock_totp();
        mock::on_prefix(
            "https://open.spotify.com/api/token",
            HttpResponse::ok(format!(
                r#"{{"clientId":"c","accessToken":"{}","accessTokenExpirationTimestampMs":{},"isAnonymous":true}}"#,
                token,
                u64::MAX / 2
            )),
        );
    }


    #[tokio::test]
    async fn a_secret_from_the_bundle_is_kept_and_reused() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix(
            "https://open.spotify.com/cdn/web-player/web-player.abc.js",
            HttpResponse::ok(r#"ej=[{secret:'Ab9_x"z',version:7}]"#),
        );
        mock::on_prefix(
            "https://open.spotify.com",
            HttpResponse::ok(r#"<script src="/cdn/web-player/web-player.abc.js"></script>"#),
        );
        let client = client();
        assert_eq!(client.fetch_nuance().await.unwrap().v, 7);
        let fetched = mock::state().requests.len();
        assert_eq!(client.fetch_nuance().await.unwrap().v, 7);
        assert_eq!(mock::state().requests.len(), fetched, "the second sign-in reads the stored secret");
        assert!(!mock::state().requests.iter().any(|r| r.url.contains("gist")), "no third party needed");
    }
    /// The TOTP secret and the server clock, which every token request needs first.
    fn mock_totp() {
        let nuances = r#"[{"v":61,"s":"GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"}]"#;
        let gist = serde_json::json!({"files": {"nuances.json": {"content": nuances}}});
        mock::on_prefix(NUANCE_GIST_URL, HttpResponse::ok(gist.to_string()));
        mock::on_prefix(SERVER_TIME_URL, HttpResponse::ok(r#"{"serverTime":1700000000}"#));
    }

    #[tokio::test]
    async fn an_unauthenticated_client_refuses_writes_without_calling_out() {
        let _guard = mock::lock_and_reset();
        // No canned responses registered at all: if this touched the network the mock would say so.
        let result: SpotifyResult<Value> = client().api_post("/me/tracks", &Value::Null).await;
        assert!(matches!(result, Err(SpotifyError::NotAuthenticated)));
        assert!(mock::state().requests.is_empty());
    }

    #[tokio::test]
    async fn a_refused_anonymous_token_is_surfaced_with_its_status() {
        let _guard = mock::lock_and_reset();
        mock_totp();
        mock::on_prefix(
            "https://open.spotify.com/api/token",
            HttpResponse {
                status: 429,
                headers: vec![("Retry-After".into(), "0".into())],
                body: b"slow down".to_vec(),
            },
        );
        // The token endpoint deliberately does *not* go through `send_with_retry`, so this is one
        // attempt and one error, not three.
        let result = client().fetch_anonymous_token().await;
        assert!(matches!(result, Err(SpotifyError::ApiError(429, _))));
        let token_attempts = mock::state()
            .requests
            .iter()
            .filter(|r| r.url.starts_with("https://open.spotify.com/api/token"))
            .count();
        assert_eq!(token_attempts, 1);
    }

    #[tokio::test]
    async fn the_anonymous_token_carries_no_cookie_and_asks_as_init() {
        let _guard = mock::lock_and_reset();
        mock_anonymous_token("anon");
        assert_eq!(client().fetch_anonymous_token().await.unwrap(), "anon");
        let sent = mock::state()
            .requests
            .iter()
            .find(|r| r.url.starts_with("https://open.spotify.com/api/token"))
            .cloned()
            .expect("the token endpoint should have been asked");
        assert!(sent.url.contains("reason=init"));
        assert!(!sent.headers.iter().any(|(k, _)| k == "Cookie"));
    }

    #[tokio::test]
    async fn an_expired_session_is_not_papered_over_with_an_anonymous_token() {
        let _guard = mock::lock_and_reset();
        mock_anonymous_token("anon");
        let client = client();
        client.session.write().unwrap().credentials = Some(SpotifyCredentials {
            client_id: "c".into(),
            access_token: "user".into(),
            expiration: 0,
            is_anonymous: false,
        });
        // TokenExpired is what makes the app refresh the session; an anonymous read would hide it.
        let result: SpotifyResult<Value> = client.api_get("/tracks?ids=1").await;
        assert!(matches!(result, Err(SpotifyError::TokenExpired)));
        assert!(mock::state().requests.is_empty());
    }

    #[tokio::test]
    async fn a_long_retry_after_is_surfaced_immediately_rather_than_waited_out() {
        let _guard = mock::lock_and_reset();
        // 600 s is far past MAX_RETRY_AFTER. The test finishing at all is the assertion: before the
        // cap existed this would have parked the caller for ten minutes.
        mock::on_prefix(
            "https://api.spotify.com/v1",
            HttpResponse {
                status: 429,
                headers: vec![("Retry-After".into(), "600".into())],
                body: Vec::new(),
            },
        );
        mock_anonymous_token("app-token");
        let result: SpotifyResult<Value> = client().api_get("/tracks?ids=1").await;
        assert!(matches!(result, Err(SpotifyError::ApiError(429, _))));
        // One token call plus exactly one API attempt — not three.
        let api_attempts = mock::state()
            .requests
            .iter()
            .filter(|r| r.url.starts_with("https://api.spotify.com/v1"))
            .count();
        assert_eq!(api_attempts, 1);
    }

    #[tokio::test]
    async fn public_reads_without_a_session_use_the_anonymous_token() {
        let _guard = mock::lock_and_reset();
        mock_anonymous_token("app-token");
        mock::on_prefix(
            "https://api.spotify.com/v1/tracks",
            HttpResponse::ok(r#"{"ok":true}"#),
        );

        let value: Value = client().api_get("/tracks?ids=1").await.unwrap();
        assert_eq!(value["ok"], Value::Bool(true));

        // And the fallback token really was presented, rather than the request going out bare.
        let sent = mock::state()
            .requests
            .iter()
            .find(|r| r.url.starts_with("https://api.spotify.com/v1/tracks"))
            .cloned()
            .expect("the API call should have been made");
        assert!(sent
            .headers
            .iter()
            .any(|(k, v)| k == "Authorization" && v == "Bearer app-token"));
    }

    #[tokio::test]
    async fn the_accept_language_setting_reaches_the_wire() {
        let _guard = mock::lock_and_reset();
        mock_anonymous_token("app-token");
        mock::on_prefix("https://api.spotify.com/v1", HttpResponse::ok("{}"));

        let client = client();
        client.set_accept_language("ja");
        let _: SpotifyResult<Value> = client.api_get("/tracks?ids=1").await;

        let sent = mock::state()
            .requests
            .iter()
            .find(|r| r.url.starts_with("https://api.spotify.com/v1"))
            .cloned()
            .expect("the API call should have been made");
        assert!(sent
            .headers
            .iter()
            .any(|(k, v)| k == "Accept-Language" && v == "ja"));
    }

    // =========================================================================
    // POINT N — the start-up block
    // =========================================================================

    #[tokio::test]
    async fn a_login_in_flight_does_not_block_a_reader() {
        // This is the ANR, reproduced without a device. Before 3.1 `login_with_sp_dc` took
        // `&mut self`, so the JNI bridge held the *write* guard of the process-wide `RwLock` for
        // the whole network round-trip, and `isSpotifyAuthenticatedNative` — one `Option` read,
        // called from the main thread at start-up — parked behind it.
        //
        // The reason this test cannot regress is that it does not test timing: it takes a shared
        // reference and calls both. If anyone reintroduces `&mut self`, this stops compiling.
        let _guard = mock::lock_and_reset();
        mock::state().now_ms = 1_000;
        mock::on_prefix(
            "https://open.spotify.com",
            HttpResponse::ok(r#"{"serverTime":1}"#),
        );
        mock::on_prefix("https://api.github.com", HttpResponse::ok("{}"));

        let client = client();
        let login = client.login_with_sp_dc("cookie");
        assert!(!client.is_authenticated());
        let _ = login.await;
    }

    #[tokio::test]
    async fn a_restored_session_with_a_live_token_never_touches_the_network() {
        // The start-up path. If this ever makes a request, every cold start pays a round-trip
        // before the home screen can ask whether it is signed in.
        let _guard = mock::lock_and_reset();
        mock::state().now_ms = 1_000_000;

        let client = client();
        let result = client
            .restore_session("cookie", Some("cached-token"), Some(1_000_000 + 600_000))
            .await
            .unwrap();

        assert!(result.success);
        assert!(client.is_authenticated());
        assert_eq!(client.access_token().unwrap(), "cached-token");
        assert!(mock::state().requests.is_empty());
    }

    #[tokio::test]
    async fn a_token_that_expires_while_the_app_is_open_stops_being_handed_out() {
        let _guard = mock::lock_and_reset();
        mock::state().now_ms = 1_000_000;
        let client = client();
        let _ = client
            .restore_session("cookie", Some("cached-token"), Some(1_000_000 + 600_000))
            .await;
        assert!(client.is_authenticated());

        // Ten minutes later, past the expiry.
        mock::state().now_ms = 1_000_000 + 600_001;
        assert!(!client.is_authenticated());
        assert!(matches!(
            client.access_token(),
            Err(SpotifyError::TokenExpired)
        ));
    }

    #[tokio::test]
    async fn logging_out_clears_the_cookie_as_well_as_the_token() {
        // Leaving `sp_dc` behind would let a later `refresh_token` sign the user back in.
        let _guard = mock::lock_and_reset();
        mock::state().now_ms = 1_000;
        let client = client();
        let _ = client
            .restore_session("cookie", Some("t"), Some(1_000 + 600_000))
            .await;
        assert!(client.is_authenticated());

        client.logout();
        assert!(!client.is_authenticated());
        assert!(matches!(
            client.refresh_token().await,
            Err(SpotifyError::NotAuthenticated)
        ));
        assert!(mock::state().requests.is_empty());
    }
}
