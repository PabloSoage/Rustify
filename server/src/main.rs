// server/src/main.rs
//
// rustify-server: Rustify for a NAS or a headless server (docs serie-4.x/28). The core behind an
// HTTP API that answers exactly what the C ABI answers, the web build of the shared interface as
// static files, and a session in front of both.
//
//   rustify-server                          # 127.0.0.1:8484, data in ~/.local/share/rustify-server
//   rustify-server --bind 0.0.0.0:8484      # the LAN: put it behind TLS (docs 28 §5)
//   RUSTIFY_DATA_DIR=/data RUSTIFY_WEB_ROOT=/web rustify-server   # what the Docker image runs

mod auth;
mod core;
mod fetch;
mod files;
mod hear;
mod mcp;
mod party;
mod spotify_window;
mod stream;
mod subsonic;
mod vault;

use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;

use axum::body::Bytes;
use axum::extract::{DefaultBodyLimit, Path, Request, State};
use axum::http::{header, HeaderValue, StatusCode};
use axum::middleware::Next;
use axum::response::{Html, IntoResponse, Response};
use axum::routing::{any, get, post};
use axum::Router;
use clap::Parser;
use tower_http::compression::{Compression, CompressionLayer};
use tower_http::services::{ServeDir, ServeFile};

#[derive(Parser, Debug)]
#[command(name = "rustify-server", version, about = "Rustify for a NAS or a headless server")]
struct Args {
    /// Where to listen. Anything but loopback opens a door to the network (docs 28 §5).
    #[arg(long, env = "RUSTIFY_BIND", default_value = "127.0.0.1:8484")]
    bind: SocketAddr,
    /// Session, history, settings and caches. Default: %LOCALAPPDATA%\rustify-server on Windows,
    /// ~/Library/Application Support/rustify-server on macOS, $XDG_DATA_HOME/rustify-server elsewhere.
    #[arg(long, env = "RUSTIFY_DATA_DIR")]
    data_dir: Option<PathBuf>,
    /// The web interface (the wasm build of :sharedUi). Without it the API still answers.
    #[arg(long, env = "RUSTIFY_WEB_ROOT")]
    web_root: Option<PathBuf>,
    /// A token accepted in place of the account's name and password, for scripts and for a server
    /// whose first visit can only come from outside the home network. None by default (auth.rs).
    #[arg(long, env = "RUSTIFY_TOKEN", hide_env_values = true)]
    token: Option<String>,
    /// Ask for the account's password at this machine too. Without it a page opened here through a
    /// loopback name is let in, as the data directory is readable here anyway (auth::opened_here);
    /// set it on a machine other people log in to.
    #[arg(long, env = "RUSTIFY_PASSWORD_ON_THIS_MACHINE")]
    password_on_this_machine: bool,
    /// Mark the session cookie Secure: set it when the browser reaches this through HTTPS.
    #[arg(long, env = "RUSTIFY_SECURE_COOKIES")]
    secure_cookies: bool,
    /// The language the core asks Spotify and YouTube for (`setLanguage`).
    #[arg(long, env = "RUSTIFY_LANG", default_value = "en")]
    lang: String,
    /// Folders of music to offer, read only, as local music in the interface.
    #[arg(long = "music-dir", env = "RUSTIFY_MUSIC_DIRS", value_delimiter = ',')]
    music_dirs: Vec<PathBuf>,
    /// A folder for what the browser downloads (`/downloads` in the interface), made if missing; without
    /// one, the web offers no downloads.
    #[arg(long = "download-dir", env = "RUSTIFY_DOWNLOAD_DIR")]
    download_dir: Option<PathBuf>,
    /// A proxy for everything the server asks outside the home network: socks5://user:password@host:port or http://…
    #[arg(long, env = "RUSTIFY_PROXY", hide_env_values = true)]
    proxy: Option<String>,
    /// How many core calls may run at once.
    #[arg(long, env = "RUSTIFY_PARALLEL_CALLS", default_value_t = 16)]
    parallel_calls: usize,
}

/// The largest arguments a call takes: a backup (`restoreData`) with years of history in it is well
/// past axum's default of 2 MiB. Only a session gets this far.
const MAX_CALL_BYTES: usize = 64 * 1024 * 1024;

/// What every handler shares. Cheap to clone: everything behind it is shared.
#[derive(Clone)]
pub struct App(Arc<Inner>);

pub struct Inner {
    pub core: core::Core,
    pub token: Option<String>,
    pub account: auth::Account,
    pub sessions: auth::Sessions,
    /// Who got the password wrong lately, and how many passwords are checked at once.
    pub guard: auth::Guard,
    /// AI agents, handed to the page that is open.
    pub mcp: mcp::Mcp,
    /// What the guests of a party ask for.
    pub party: party::Party,
    /// The code an app is let in with.
    pub pairing: auth::Pairing,
    /// The music, for the players that speak Subsonic.
    pub subsonic: subsonic::Subsonic,
    /// The copy the devices keep in step through.
    pub vault: vault::Vault,
    pub secure_cookies: bool,
    /// A page opened at this machine needs no password (`--password-on-this-machine` turns it off).
    pub trust_this_machine: bool,
    /// It listens to this machine alone, so nobody else is told to come.
    pub only_here: bool,
    /// The port of the core's stream server on 127.0.0.1, when it started.
    pub stream_port: Option<u16>,
    /// The stream cache's folder, the only one its methods may be pointed at.
    pub stream_cache: String,
    pub http: reqwest::Client,
    /// For `/api/fetch` (`fetch::client`).
    pub fetcher: reqwest::Client,
    /// What a browser can name (`files`).
    pub roots: files::Roots,
    /// One song listened to at a time (`hear`).
    pub hearing: Arc<tokio::sync::Semaphore>,
}

impl App {
    /// The songs without their voice, among the page's own files so that it plays them as any other.
    pub fn singing_dir(&self) -> PathBuf {
        self.roots.web.join(hear::SINGING.trim_start_matches('/'))
    }
}

impl std::ops::Deref for App {
    type Target = Inner;
    fn deref(&self) -> &Inner {
        &self.0
    }
}

/// Where a user's data goes on each system. Windows has no `HOME`: before this the server kept
/// everything in a folder under wherever it was started from.
fn default_data_dir() -> PathBuf {
    if cfg!(windows) {
        if let Some(dir) = std::env::var_os("LOCALAPPDATA").or_else(|| std::env::var_os("APPDATA")) {
            return PathBuf::from(dir).join("rustify-server");
        }
    }
    if cfg!(target_os = "macos") {
        if let Some(home) = std::env::var_os("HOME") {
            return PathBuf::from(home).join("Library/Application Support/rustify-server");
        }
    }
    if let Some(dir) = std::env::var_os("XDG_DATA_HOME") {
        return PathBuf::from(dir).join("rustify-server");
    }
    if let Some(home) = std::env::var_os("HOME") {
        return PathBuf::from(home).join(".local/share/rustify-server");
    }
    PathBuf::from("rustify-server-data")
}

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env().unwrap_or_else(|_| "info".into()),
        )
        .init();
    let args = Args::parse();

    let data = args.data_dir.clone().unwrap_or_else(default_data_dir);
    let core_dir = data.join("core");
    let cache_dir = data.join("cache");
    let stream_cache = data.join("streams");
    let web_files = data.join("web");
    for dir in [&core_dir, &cache_dir, &stream_cache, &web_files.join("files"), &web_files.join("cache")] {
        std::fs::create_dir_all(dir)?;
    }

    if !args.bind.ip().is_loopback() {
        tracing::info!("the first visit from the home network creates the account (name and password)");
    }

    let core = core::Core::new(args.parallel_calls);
    let dir_args = |dir: &std::path::Path| serde_json::json!({ "dir": dir.to_string_lossy() }).to_string();
    for (method, call_args) in [
        // First: the others may ask something.
        ("setProxy", serde_json::json!({ "address": args.proxy.as_deref().unwrap_or("") }).to_string()),
        ("initCacheDir", dir_args(&core_dir)),
        ("initSpotifyCacheDir", dir_args(&cache_dir)),
        ("setLanguage", serde_json::json!({ "lang": args.lang }).to_string()),
    ] {
        let answer = core.call(method, call_args).await;
        if !core::succeeded(&answer) {
            return Err(format!("{method}: {answer}").into());
        }
    }
    let local = core.call("startLocalServer", "{}".to_string()).await;
    let stream_port = serde_json::from_str::<serde_json::Value>(&local)
        .ok()
        .and_then(|v| v.get("port")?.as_u64())
        .and_then(|p| u16::try_from(p).ok());
    if stream_port.is_none() {
        tracing::warn!("the core's stream server did not start ({local}); /api/stream is off");
    }

    // The browser's downloads land here, which must exist for /downloads to be offered.
    let download_dir = match &args.download_dir {
        Some(dir) => {
            std::fs::create_dir_all(dir)?;
            Some(dir.clone())
        }
        None => None,
    };

    hear::forget_sent(&stream_cache.to_string_lossy(), std::time::Duration::ZERO);
    let app = App(Arc::new(Inner {
        core,
        token: args.token.clone().map(|t| t.trim().to_string()).filter(|t| !t.is_empty()),
        account: auth::Account::load(&data),
        sessions: auth::Sessions::load(&data),
        guard: auth::Guard::default(),
        mcp: mcp::Mcp::load(&data),
        party: party::Party::default(),
        pairing: auth::Pairing::default(),
        subsonic: subsonic::Subsonic::load(&data, args.music_dirs.iter().chain(&download_dir).cloned().collect()),
        vault: vault::Vault::load(data.join("vault"))?,
        only_here: args.bind.ip().is_loopback(),
        secure_cookies: args.secure_cookies,
        trust_this_machine: !args.password_on_this_machine,
        stream_port,
        stream_cache: stream_cache.to_string_lossy().into_owned(),
        http: reqwest::Client::builder()
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .build()?,
        fetcher: fetch::client()?,
        hearing: Arc::new(tokio::sync::Semaphore::new(1)),
        roots: files::Roots { web: web_files, music: args.music_dirs.clone(), downloads: download_dir },
    }));

    let router = Router::new()
        .route("/healthz", get(|| async { "ok" }))
        .route("/login", get(auth::login_page).post(auth::login))
        .route("/logout", post(auth::logout))
        .route(
            "/api/call/{method}",
            post(call)
                .layer::<_, std::convert::Infallible>(CompressionLayer::new())
                .layer(DefaultBodyLimit::max(MAX_CALL_BYTES)),
        )
        .route("/mcp", post(mcp::serve).layer(DefaultBodyLimit::max(mcp::MAX_BODY)))
        .route("/api/mcp", get(mcp::state).post(mcp::set))
        .route("/api/mcp/next", get(mcp::next))
        .route("/api/mcp/answer/{id}", post(mcp::answer))
        .route("/api/party", post(party::host))
        .route("/api/pair", post(auth::pair_code))
        .route("/pair", post(auth::pair).layer(DefaultBodyLimit::max(1024)))
        .route("/api/subsonic", post(subsonic::set).layer(DefaultBodyLimit::max(1024)))
        .route("/rest/{method}", get(subsonic::rest).post(subsonic::rest))
        .route("/api/vault/{name}", get(vault::get).put(vault::put).delete(vault::delete).layer(DefaultBodyLimit::max(MAX_CALL_BYTES)))
        .route("/party", get(party::page))
        .route("/party/state", get(party::state))
        .route("/party/search", get(party::search))
        .route("/party/vote", post(party::vote))
        .route("/api/spotify-window", get(spotify_window::available).post(spotify_window::open))
        .route("/api/stream/{handle}", get(stream::forward))
        .route("/api/file", post(files::handle).layer(DefaultBodyLimit::max(MAX_CALL_BYTES)))
        .route("/api/hear", post(hear::hear).layer(DefaultBodyLimit::max(64 * 1024)))
        .route("/api/hear/upload", post(hear::upload).layer(DefaultBodyLimit::disable()))
        .route("/api/raw/{*path}", get(files::raw))
        .route("/api/fetch", any(fetch::forward).layer(DefaultBodyLimit::max(MAX_CALL_BYTES)));
    let router = match args.web_root.as_ref().filter(|root| root.join("index.html").is_file()) {
        Some(root) => {
            // The release carries each big file already compressed beside it (release.yml): a NAS spent
            // a second of processor on them at every first visit. Without the .br, compressed here.
            let files = ServeDir::new(root).precompressed_br().fallback(ServeFile::new(root.join("index.html")));
            let files = Router::new().fallback_service(Compression::new(files)).layer(axum::middleware::from_fn(kept));
            router.fallback_service(files)
        }
        None => {
            tracing::warn!("no web interface (--web-root); serving the API only");
            router.fallback(no_interface)
        }
    };
    let router = router
        .layer(axum::middleware::from_fn_with_state(app.clone(), auth::require))
        .layer(axum::middleware::map_response(harden))
        .with_state(app);

    if !args.bind.ip().is_loopback() {
        tracing::warn!("listening on {} — beyond this machine; serve it through HTTPS", args.bind);
    }
    let listener = tokio::net::TcpListener::bind(args.bind).await?;
    tracing::info!("rustify-server {} on http://{}", env!("CARGO_PKG_VERSION"), args.bind);
    // The peer's address, for auth.rs: this machine, the home network, or beyond.
    axum::serve(listener, router.into_make_service_with_connect_info::<SocketAddr>())
        .with_graceful_shutdown(shutdown())
        .await?;
    Ok(())
}

/// How long a browser may keep a file of the page without asking. With nothing said it guessed, and showed the page of
/// before an update. What is named after its contents, the wasm, never changes.
async fn kept(request: Request, next: Next) -> Response {
    let named = request.uri().path().ends_with(".wasm");
    let mut response = next.run(request).await;
    // A file that is not there is answered with the page.
    let wasm = response.headers().get(header::CONTENT_TYPE).is_some_and(|t| t.as_bytes().starts_with(b"application/wasm"));
    let keep = if named && wasm { "private, max-age=31536000, immutable" } else { "no-cache" };
    response.headers_mut().insert(header::CACHE_CONTROL, HeaderValue::from_static(keep));
    response
}

/// What every answer carries: the type it says is the type it is, no other site frames it, and the
/// address it was at is told to nobody.
async fn harden(mut response: Response) -> Response {
    let headers = response.headers_mut();
    headers.insert(header::X_CONTENT_TYPE_OPTIONS, HeaderValue::from_static("nosniff"));
    headers.insert(header::X_FRAME_OPTIONS, HeaderValue::from_static("DENY"));
    headers.insert(header::REFERRER_POLICY, HeaderValue::from_static("no-referrer"));
    response
}

/// `POST /api/call/{method}`: the body is the arguments object, the answer is the core's.
async fn call(State(app): State<App>, Path(method): Path<String>, body: Bytes) -> Response {
    let args = if body.is_empty() {
        "{}".to_string()
    } else {
        match String::from_utf8(body.to_vec()) {
            Ok(args) => args,
            Err(_) => return (StatusCode::BAD_REQUEST, "the body is not UTF-8").into_response(),
        }
    };
    // What takes a path may read the music offered, and that alone: the path is turned into the real one.
    if let Some(args) = core::into_music(&method, &args, &app.roots) {
        let answer = app.core.call(&method, args).await;
        return ([(header::CONTENT_TYPE, "application/json")], answer).into_response();
    }
    let args = match core::vet(&method, args, &app.stream_cache, &app.singing_dir().to_string_lossy()) {
        Ok(args) => args,
        Err(why) => return (StatusCode::FORBIDDEN, why).into_response(),
    };
    let mut answer = app.core.call(&method, args).await;
    if matches!(method.as_str(), "voiceState" | "voicePart" | "mashup" | "noiseFile" | "toneFile") {
        answer = hear::seen_by_the_page(answer);
    }
    ([(header::CONTENT_TYPE, "application/json")], answer).into_response()
}

async fn no_interface() -> Html<&'static str> {
    Html(
        "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width\">\
         <title>Rustify</title><body style=\"font:16px system-ui;background:#121212;color:#eee;padding:24px\">\
         <h1>Rustify</h1><p>This server has no web interface installed (<code>--web-root</code>). \
         The API answers at <code>/api/call/{method}</code>.</p>",
    )
}

async fn shutdown() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };
    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut signal) = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()) {
            signal.recv().await;
        }
    };
    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();
    tokio::select! {
        _ = ctrl_c => {},
        _ = terminate => {},
    }
}
