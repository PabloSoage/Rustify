// desktopApp/login/src/main.rs
//
// rustify-login: the desktop's Spotify sign-in, done the way the phone does it. The login page opens
// in the system's own webview (WebView2, WKWebView, WebKitGTK) and the `sp_dc` cookie it leaves is
// the whole answer — the same cookie `SpotifyLoginWebView` reads on Android.
//
// A process of its own, not a library inside the JVM: a webview needs the main thread's event loop,
// and in the app that thread belongs to AWT and Compose. Here nothing else wants it.
//
//   rustify-login [--lang en] [--title "Rustify — Spotify"] [--watch-stdin] [--youtube-music]
//
// What it answers, on standard output, is exactly one line or nothing:
//
//   {"sp_dc":"…"}    exit 0   signed in
//   {"cookie":"…"}   exit 0   signed in, with --youtube-music: Google's page instead of Spotify's, and
//                             every cookie music.youtube.com is sent
//   (nothing)        exit 1   the window was closed (or, with --watch-stdin, stdin reached its end)
//   {"error":"…"}    exit 2   it could not start: bad arguments, no webview, no display
//
// --watch-stdin is how the app cancels it, and how it does not outlive the app: the app keeps the
// pipe open and closes it to say "stop"; an app that dies closes it too.

#![cfg_attr(windows, windows_subsystem = "windows")]

mod player;

use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use tao::dpi::LogicalSize;
use tao::event::{Event, StartCause, WindowEvent};
use tao::event_loop::{ControlFlow, EventLoopBuilder};
use tao::window::WindowBuilder;
use wry::{NewWindowResponse, PageLoadEvent, WebContext, WebView, WebViewBuilder};

/// The phone's user agent (`SpotifyLoginWebView`): a desktop Chrome, so the login page is the one
/// Spotify serves a browser rather than its "this browser is not supported" for an embedded one.
const USER_AGENT: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

/// How often the cookies are read besides each finished page load: the last step of the login is a
/// script on open.spotify.com, which sets `sp_dc` without a page load anyone is told about.
const POLL: Duration = Duration::from_secs(1);

/// The per-run data folders, under the system's temporary folder.
const DATA_PREFIX: &str = "rustify-login-";

/// A folder older than this belongs to a run that was killed before it could clean up.
const STALE_AFTER: Duration = Duration::from_secs(60 * 60);

/// Maximum wall time for `--refresh` (headless cookie renewal) before giving up with exit 1.
const REFRESH_TIMEOUT: Duration = Duration::from_secs(18);
/// Short settle delay after arriving on music.youtube.com so Google's DBSC / cookie rotation
/// finishes flushing fresh cookies into the WebView cookie store before we read them.
const YTM_SETTLE_DELAY: Duration = Duration::from_millis(1_500);

static ANSWERED: AtomicBool = AtomicBool::new(false);
static SIGNED_IN: AtomicBool = AtomicBool::new(false);
/// Only set for temporary per-run directories that should be deleted on exit.
static TEMP_DATA_DIR: OnceLock<PathBuf> = OnceLock::new();

#[derive(Debug)]
enum UserEvent {
    /// A page finished loading: worth a look at the cookies now rather than at the next poll.
    Check,
    /// Standard input ended (--watch-stdin): the app cancelled, or is gone.
    Cancel,
}

struct Args {
    lang: String,
    title: String,
    watch_stdin: bool,
    youtube_music: bool,
    /// The web player instead of a sign-in (player.rs), and the folder its session is kept in.
    player: Option<PathBuf>,
    hidden: bool,
    profile_dir: Option<PathBuf>,
    refresh: bool,
    /// The app's proxy: `socks5://host:port` or `http://host:port`.
    proxy: Option<wry::ProxyConfig>,
}

fn proxy_of(url: &str) -> Result<wry::ProxyConfig, String> {
    // wry has it for macOS 14 only, behind a feature that would not start on an older one.
    if cfg!(target_os = "macos") {
        return Err("on macOS this window cannot go through a proxy: paste the cookie instead".into());
    }
    let (scheme, address) = url.split_once("://").ok_or("--proxy needs an address")?;
    let (host, port) = address.rsplit_once(':').ok_or("--proxy needs a host and a port")?;
    let at = wry::ProxyEndpoint { host: host.to_string(), port: port.to_string() };
    match scheme {
        "socks5" => Ok(wry::ProxyConfig::Socks5(at)),
        "http" => Ok(wry::ProxyConfig::Http(at)),
        _ => Err(format!("not a kind of proxy: {scheme}")),
    }
}

fn main() {
    install_panic_hook();

    let args = parse_args().unwrap_or_else(|e| fail(&e));
    if let Some(data) = args.player {
        player::run(player::Args { data, title: args.title, hidden: args.hidden, proxy: args.proxy });
    }
    let data_dir = match &args.profile_dir {
        Some(dir) => {
            std::fs::create_dir_all(dir)
                .unwrap_or_else(|e| fail(&format!("cannot create the browser's profile folder: {e}")));
            dir.clone()
        }
        None => {
            let dir = make_data_dir()
                .unwrap_or_else(|e| fail(&format!("cannot create the browser's data folder: {e}")));
            let _ = TEMP_DATA_DIR.set(dir.clone());
            dir
        }
    };

    let event_loop = EventLoopBuilder::<UserEvent>::with_user_event().build();
    let proxy = event_loop.create_proxy();

    let window = WindowBuilder::new()
        .with_title(args.title.clone())
        .with_inner_size(LogicalSize::new(480.0, 760.0))
        .with_min_inner_size(LogicalSize::new(360.0, 480.0))
        .with_visible(!args.refresh)
        .build(&event_loop)
        .unwrap_or_else(|e| fail(&format!("cannot open the window: {e}")));

    // A clean cookie jar every time, so a session left over from an earlier sign-in cannot log in on
    // its own (on the phone that is what `onLoginFailed` clears). Incognito is what makes it clean on
    // macOS and Linux: WKWebView ignores a data folder and keeps one store per app, and WebKitGTK's
    // ephemeral context writes nothing. The folder is for WebView2, which otherwise writes beside the
    // executable — read-only under Program Files — and it is deleted on the way out.
    //
    // Unless the app names a folder to keep (`--profile-dir`, YouTube Music on Windows): Google binds a
    // session's keys to the browser, and only the same one can renew it (`--refresh`).
    let mut context = WebContext::new(Some(data_dir));
    let on_load = proxy.clone();
    let start_url = if args.refresh {
        YTM_HOME.to_string()
    } else if args.youtube_music {
        GOOGLE_LOGIN.to_string()
    } else {
        login_url(&args.lang)
    };
    let builder = WebViewBuilder::new_with_web_context(&mut context)
        .with_url(start_url)
        .with_incognito(args.profile_dir.is_none())
        // A password manager's paste.
        .with_clipboard(true)
        // The challenge step and the "continue with" providers can open a second window; refused,
        // that tap does nothing and the page reads as frozen (the phone allows them too).
        .with_new_window_req_handler(|_url, _features| NewWindowResponse::Allow)
        .with_on_page_load_handler(move |event, _url| {
            if let PageLoadEvent::Finished = event {
                let _ = on_load.send_event(UserEvent::Check);
            }
        });

    let builder = match args.proxy {
        Some(way) => builder.with_proxy_config(way),
        None => builder,
    };

    // Google refuses a browser whose name is not what the rest of it says; the webview's own is.
    let builder = if args.youtube_music { builder } else { builder.with_user_agent(USER_AGENT) };

    #[cfg(any(target_os = "windows", target_os = "macos", target_os = "ios", target_os = "android"))]
    let built = builder.build(&window);
    #[cfg(not(any(target_os = "windows", target_os = "macos", target_os = "ios", target_os = "android")))]
    let built = {
        use tao::platform::unix::WindowExtUnix;
        use wry::WebViewBuilderExtUnix;
        match window.default_vbox() {
            Some(vbox) => builder.build_gtk(vbox),
            None => fail("the window has no GTK container for the webview"),
        }
    };
    let webview = built.unwrap_or_else(|e| fail(&format!("cannot start the system's webview: {e}")));

    // Launched from the app, the window may otherwise open behind it (never focus in --refresh mode).
    if !args.refresh {
        window.set_focus();
    }

    if args.watch_stdin {
        let cancel = proxy.clone();
        std::thread::spawn(move || {
            let _ = std::io::copy(&mut std::io::stdin().lock(), &mut std::io::sink());
            let _ = cancel.send_event(UserEvent::Cancel);
        });
    }

    let mut webview: Option<WebView> = Some(webview);
    let mut window = Some(window);
    let started_at = Instant::now();
    let mut ytm_arrived_at: Option<Instant> = None;
    let mut next_check = Instant::now() + POLL;

    event_loop.run(move |event, _target, control_flow| {
        // Kept for as long as the webview: dropping it early loses what it holds on some systems.
        let _ = &context;

        let check = match event {
            Event::NewEvents(StartCause::ResumeTimeReached { .. }) => true,
            Event::UserEvent(UserEvent::Check) => true,
            Event::UserEvent(UserEvent::Cancel)
            | Event::WindowEvent { event: WindowEvent::CloseRequested, .. } => {
                *control_flow = ControlFlow::ExitWithCode(1);
                false
            }
            Event::LoopDestroyed => {
                // The webview first: WebView2's processes hold the data folder until it is gone.
                drop(webview.take());
                drop(window.take());
                if let Some(dir) = TEMP_DATA_DIR.get() {
                    remove_data_dir(dir);
                }
                return;
            }
            _ => false,
        };

        // Not once an exit was asked for: the code is sticky, and a closed window must not answer.
        let exiting = matches!(*control_flow, ControlFlow::ExitWithCode(_));
        if check && !exiting && !SIGNED_IN.load(Ordering::SeqCst) {
            if args.refresh {
                // If Google redirected back to sign-in or timed out, silent refresh cannot recover.
                let on_login = webview
                    .as_ref()
                    .and_then(|w| w.url().ok())
                    .is_some_and(|u| u.starts_with("https://accounts.google.com/"));
                if on_login || started_at.elapsed() >= REFRESH_TIMEOUT {
                    *control_flow = ControlFlow::ExitWithCode(1);
                    return;
                }
            }
            let ready_for_ytm = if args.youtube_music {
                let on_ytm = webview
                    .as_ref()
                    .and_then(|w| w.url().ok())
                    .is_some_and(|u| u.starts_with(YTM_HOME));
                if on_ytm {
                    let arrived = *ytm_arrived_at.get_or_insert_with(Instant::now);
                    arrived.elapsed() >= YTM_SETTLE_DELAY
                } else {
                    false
                }
            } else {
                true
            };
            let found = if ready_for_ytm {
                webview.as_ref().and_then(|w| {
                    if args.youtube_music { find_youtube(w).map(|c| ("cookie", c)) } else { find_sp_dc(w).map(|c| ("sp_dc", c)) }
                })
            } else {
                None
            };
            if let Some((name, cookie)) = found {
                SIGNED_IN.store(true, Ordering::SeqCst);
                answer(&format!("{{\"{name}\":{}}}", json_string(&cookie)));
                if let Some(w) = window.as_ref() {
                    w.set_visible(false);
                }
                *control_flow = ControlFlow::ExitWithCode(0);
                return;
            }
            next_check = Instant::now() + POLL;
        }

        // Otherwise sleep until the next look at the cookies.
        if !exiting {
            *control_flow = ControlFlow::WaitUntil(next_check);
        }
    });
}

fn parse_args() -> Result<Args, String> {
    let mut args = Args {
        lang: "en".to_string(),
        title: "Rustify — Spotify".to_string(),
        watch_stdin: false,
        youtube_music: false,
        player: None,
        hidden: false,
        profile_dir: None,
        refresh: false,
        proxy: None,
    };
    let mut data = None;
    let mut plays = false;
    let mut it = std::env::args().skip(1);
    while let Some(arg) = it.next() {
        match arg.as_str() {
            "--lang" => args.lang = it.next().ok_or("--lang needs a language code")?,
            "--title" => args.title = it.next().ok_or("--title needs a title")?,
            "--player" => plays = true,
            "--data" => data = Some(PathBuf::from(it.next().ok_or("--data needs a folder")?)),
            "--proxy" => args.proxy = Some(proxy_of(&it.next().ok_or("--proxy needs an address")?)?),
            "--hidden" => args.hidden = true,
            "--watch-stdin" => args.watch_stdin = true,
            "--youtube-music" => {
                args.youtube_music = true;
                args.title = "Rustify — YouTube Music".to_string();
            }
            "--profile-dir" => {
                let raw = it.next().ok_or("--profile-dir needs a folder path")?;
                args.profile_dir = Some(PathBuf::from(raw));
            }
            "--refresh" => {
                args.refresh = true;
                args.youtube_music = true;
            }
            other => return Err(format!("unknown argument: {other}")),
        }
    }
    if plays {
        args.player = Some(data.ok_or("--player needs --data")?);
    }
    // It goes into the URL's path, so only what a language tag is made of.
    let tag_ok = !args.lang.is_empty()
        && args.lang.len() <= 12
        && args.lang.chars().all(|c| c.is_ascii_alphanumeric() || c == '-');
    if !tag_ok {
        return Err(format!("not a language code: {}", args.lang));
    }
    Ok(args)
}

/// The phone's login URL (`SPOTIFY_LOGIN_URL`), in [lang]'s language.
fn login_url(lang: &str) -> String {
    format!("https://accounts.spotify.com/{lang}/login?continue=https%3A%2F%2Fopen.spotify.com%2F")
}

/// `sp_dc`, if the login has set it. All the cookies and a filter of our own rather than
/// `cookies_for_url`: on macOS that one keeps only cookies whose domain is the URL's host exactly,
/// and `sp_dc` is set for the parent domain, `.spotify.com`.
fn find_sp_dc(webview: &WebView) -> Option<String> {
    let cookies = webview.cookies().ok()?;
    cookies
        .iter()
        .find(|c| {
            c.name() == "sp_dc"
                && !c.value().is_empty()
                && c.domain().is_none_or(|d| {
                    let d = d.trim_start_matches('.');
                    d == "spotify.com" || d.ends_with(".spotify.com")
                })
        })
        .map(|c| c.value().to_string())
}

const YTM_HOME: &str = "https://music.youtube.com/";
const GOOGLE_LOGIN: &str = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com%2F";

/// Every cookie of youtube.com, once the page is back on the site signed in: Google sets part of them
/// before the sign-in ends.
fn find_youtube(webview: &WebView) -> Option<String> {
    if !webview.url().ok()?.starts_with("https://music.youtube.com/") {
        return None;
    }
    let cookies = webview.cookies().ok()?;
    let pairs = |site: &str| -> Vec<(String, String)> {
        cookies
            .iter()
            .filter(|c| c.domain().is_some_and(|d| {
                let d = d.trim_start_matches('.');
                d == site || d.strip_suffix(site).is_some_and(|rest| rest.ends_with('.'))
            }))
            .map(|c| (c.name().to_string(), c.value().to_string()))
            .collect()
    };
    whole(pairs("youtube.com"), &pairs("google.com"))
}

/// One `Cookie` header out of youtube.com's cookies, once signed in. Waits for both a signing key
/// (`SAPISID`/`__Secure-3PAPISID`) and a real session cookie (`LOGIN_INFO`/`SID`/`__Secure-*PSID`),
/// and copies missing Google master cookies needed for `accounts.google.com/RotateCookies`.
fn whole(mut site: Vec<(String, String)>, google: &[(String, String)]) -> Option<String> {
    let key_in = |from: &[(String, String)]| {
        ["SAPISID", "__Secure-3PAPISID"]
            .iter()
            .find_map(|name| from.iter().find(|(n, v)| n == name && !v.is_empty()).map(|(_, v)| v.clone()))
    };
    let signed_in = |n: &str| ["LOGIN_INFO", "SID", "__Secure-3PSID", "__Secure-1PSID"].contains(&n);
    if !site.iter().any(|(n, v)| signed_in(n) && !v.is_empty()) {
        return None;
    }
    if key_in(&site).is_none() {
        site.push(("__Secure-3PAPISID".to_string(), key_in(google)?));
    }
    // Preserve Google master auth cookies if YouTube has not mirrored them yet, so headless cookie
    // rotation (`RotateCookies`) can refresh short-lived `*PSIDTS` cookies across app restarts.
    for master in ["SAPISID", "__Secure-1PAPISID", "__Secure-3PAPISID", "__Secure-1PSID", "__Secure-3PSID", "SID", "HSID", "SSID", "APISID"] {
        if !site.iter().any(|(n, v)| n == master && !v.is_empty()) {
            if let Some((_, v)) = google.iter().find(|(n, v)| n == master && !v.is_empty()) {
                site.push((master.to_string(), v.clone()));
            }
        }
    }
    Some(site.iter().map(|(n, v)| format!("{n}={v}")).collect::<Vec<_>>().join("; "))
}

/// The one line on standard output; a second call (a panic on the way out) writes nothing.
fn answer(line: &str) {
    if ANSWERED.swap(true, Ordering::SeqCst) {
        return;
    }
    let mut out = std::io::stdout().lock();
    let _ = writeln!(out, "{line}");
    let _ = out.flush();
}

/// A failure to start: `{"error":…}` and exit 2.
fn fail(message: &str) -> ! {
    answer(&format!("{{\"error\":{}}}", json_string(message)));
    if let Some(dir) = TEMP_DATA_DIR.get() {
        remove_data_dir(dir);
    }
    std::process::exit(2)
}

/// GTK that cannot find a display, a webview that cannot start, anything else that panics: the app
/// gets `{"error":…}` instead of a line it cannot read.
fn install_panic_hook() {
    std::panic::set_hook(Box::new(|info| {
        let payload = info.payload();
        let message = payload
            .downcast_ref::<&str>()
            .map(|s| s.to_string())
            .or_else(|| payload.downcast_ref::<String>().cloned())
            .unwrap_or_else(|| "the sign-in window failed".to_string());
        answer(&format!("{{\"error\":{}}}", json_string(&message)));
        if let Some(dir) = TEMP_DATA_DIR.get() {
            remove_data_dir(dir);
        }
        // Signed in and then failed on the way out: the answer already given stands.
        std::process::exit(if SIGNED_IN.load(Ordering::SeqCst) { 0 } else { 2 })
    }));
}

fn json_string(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('"');
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn make_data_dir() -> std::io::Result<PathBuf> {
    let tmp = std::env::temp_dir();
    sweep_stale(&tmp);
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let dir = tmp.join(format!("{DATA_PREFIX}{}-{nanos}", std::process::id()));
    std::fs::create_dir_all(&dir)?;
    Ok(dir)
}

/// The folders of runs that were killed (the app's Cancel ends with a kill if asking is not enough).
fn sweep_stale(tmp: &Path) {
    let Ok(entries) = std::fs::read_dir(tmp) else { return };
    for entry in entries.flatten() {
        if !entry.file_name().to_string_lossy().starts_with(DATA_PREFIX) {
            continue;
        }
        let stale = entry
            .metadata()
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| t.elapsed().ok())
            .is_some_and(|age| age > STALE_AFTER);
        if stale {
            let _ = std::fs::remove_dir_all(entry.path());
        }
    }
}

/// WebView2's browser processes let go of the folder a moment after the webview is dropped, so a
/// few tries; elsewhere the first one works.
fn remove_data_dir(dir: &Path) {
    for _ in 0..20 {
        match std::fs::remove_dir_all(dir) {
            Ok(()) => return,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return,
            Err(_) => std::thread::sleep(Duration::from_millis(100)),
        }
    }
}
