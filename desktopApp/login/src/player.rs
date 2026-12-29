// desktopApp/login/src/player.rs
//
// rustify-login --player: Spotify's own web player in a window of its own, played and paused by the app.
// The page makes the sound, with the webview's own DRM; nothing of it is captured or sent anywhere else.
// The browser says what it is: no user agent of ours, which is what a page that plays checks first.
//
//   rustify-login --player --data DIR [--title T] [--hidden]
//
// One JSON object a line. What the app says, on standard input (its end closes the player):
//
//   {"do":"open","uri":"spotify:track:…"}   {"do":"play"}  {"do":"pause"}  {"do":"next"}  {"do":"previous"}
//   {"do":"seek","ms":1000}  {"do":"volume","to":0.5}  {"do":"show"}  {"do":"hide"}
//
// What it answers:
//
//   {"event":"state", …}    what the page plays (PAGE), twice a second while something changes
//   {"event":"hidden"}      its window was closed: it goes on playing, out of sight
//   {"event":"link","url"}  a link that leaves Spotify, for the system's browser
//   {"error":"…"}           it could not start, and exit 2

use std::io::{BufRead, Write};
use std::path::PathBuf;
use std::time::{Duration, Instant};

use serde_json::{json, Value};
use tao::dpi::LogicalSize;
use tao::event::{Event, WindowEvent};
use tao::event_loop::{ControlFlow, EventLoopBuilder};
use tao::window::WindowBuilder;
use wry::{NewWindowResponse, WebContext, WebViewBuilder};

const HOME: &str = "https://open.spotify.com/";
const PAGE: &str = include_str!("player.js");

/// Out of sight and silent for this long, the page is asked to give memory back.
#[cfg(windows)]
const PARK_AFTER: Duration = Duration::from_secs(25);

/// Where the page may go: Spotify, and who one signs in to it with.
const SITES: [&str; 6] =
    ["spotify.com", "accounts.google.com", "accounts.youtube.com", "appleid.apple.com", "facebook.com", "challenges.cloudflare.com"];

pub struct Args {
    pub data: PathBuf,
    pub title: String,
    pub hidden: bool,
    pub proxy: Option<wry::ProxyConfig>,
}

enum Said {
    Command(Value),
    State(Value),
    Over,
}

pub fn run(args: Args) -> ! {
    std::fs::create_dir_all(&args.data).unwrap_or_else(|e| crate::fail(&format!("cannot create the player's folder: {e}")));
    let event_loop = EventLoopBuilder::<Said>::with_user_event().build();
    let window = WindowBuilder::new()
        .with_title(args.title)
        .with_inner_size(LogicalSize::new(1200.0, 800.0))
        .with_min_inner_size(LogicalSize::new(480.0, 480.0))
        .with_visible(!args.hidden)
        .build(&event_loop)
        .unwrap_or_else(|e| crate::fail(&format!("cannot open the window: {e}")));

    let mut context = WebContext::new(Some(args.data));
    let from_page = event_loop.create_proxy();
    let builder = WebViewBuilder::new_with_web_context(&mut context)
        .with_url(HOME)
        .with_clipboard(true)
        .with_autoplay(true)
        .with_initialization_script(PAGE)
        .with_new_window_req_handler(|url, _| {
            if ours(&url) {
                NewWindowResponse::Allow
            } else {
                tell(&json!({"event": "link", "url": url}));
                NewWindowResponse::Deny
            }
        })
        .with_navigation_handler(|url| {
            let stays = ours(&url);
            if !stays {
                tell(&json!({"event": "link", "url": url}));
            }
            stays
        })
        .with_ipc_handler(move |message| {
            // Only the player's page speaks for the player.
            if message.uri().host() != Some("open.spotify.com") {
                return;
            }
            if let Ok(state) = serde_json::from_str::<Value>(message.body()) {
                let _ = from_page.send_event(Said::State(state));
            }
        });

    let builder = match args.proxy {
        Some(way) => builder.with_proxy_config(way),
        None => builder,
    };

    #[cfg(any(target_os = "windows", target_os = "macos"))]
    let built = builder.build(&window);
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    let built = {
        use tao::platform::unix::WindowExtUnix;
        use wry::WebViewBuilderExtUnix;
        match window.default_vbox() {
            Some(vbox) => builder.build_gtk(vbox),
            None => crate::fail("the window has no GTK container for the webview"),
        }
    };
    let webview = built.unwrap_or_else(|e| crate::fail(&format!("cannot start the system's webview: {e}")));

    let from_app = event_loop.create_proxy();
    std::thread::spawn(move || {
        for line in std::io::stdin().lock().lines() {
            let Ok(line) = line else { break };
            if let Ok(command) = serde_json::from_str(&line) {
                let _ = from_app.send_event(Said::Command(command));
            }
        }
        let _ = from_app.send_event(Said::Over);
    });

    let mut seen = !args.hidden;
    let mut playing = false;
    let mut quiet_since = Instant::now();
    let mut parked = false;
    event_loop.run(move |event, _, flow| {
        let _ = &context;
        match event {
            Event::UserEvent(Said::Over) => {
                *flow = ControlFlow::Exit;
                return;
            }
            Event::WindowEvent { event: WindowEvent::CloseRequested, .. } => {
                window.set_visible(false);
                seen = false;
                quiet_since = Instant::now();
                tell(&json!({"event": "hidden"}));
            }
            Event::UserEvent(Said::State(mut state)) => {
                let now = state["playing"].as_bool().unwrap_or(false);
                if playing && !now {
                    quiet_since = Instant::now();
                }
                playing = now;
                state["event"] = "state".into();
                tell(&state);
            }
            Event::UserEvent(Said::Command(command)) => match command["do"].as_str() {
                Some("show") => {
                    window.set_visible(true);
                    window.set_minimized(false);
                    window.set_focus();
                    seen = true;
                }
                Some("hide") => {
                    window.set_visible(false);
                    seen = false;
                    quiet_since = Instant::now();
                }
                Some(_) => {
                    // As data, never as code: what comes in is a JSON object and goes out as one.
                    let _ = webview.evaluate_script(&format!("window.__rustify && window.__rustify({command})"));
                    quiet_since = Instant::now();
                }
                None => {}
            },
            _ => {}
        }
        #[cfg(windows)]
        {
            use wry::{MemoryUsageLevel, WebViewExtWindows};
            let park = !seen && !playing && quiet_since.elapsed() >= PARK_AFTER;
            if park != parked {
                parked = park;
                let level = if park { MemoryUsageLevel::Low } else { MemoryUsageLevel::Normal };
                let _ = webview.set_memory_usage_level(level);
            }
            *flow = if seen || playing || parked { ControlFlow::Wait } else { ControlFlow::WaitUntil(quiet_since + PARK_AFTER) };
        }
        #[cfg(not(windows))]
        {
            let _ = (&quiet_since, &mut parked, Duration::ZERO, seen);
            *flow = ControlFlow::Wait;
        }
    })
}

/// Whether [url] is one the player's window may show.
fn ours(url: &str) -> bool {
    if url == "about:blank" || url.starts_with("blob:https://open.spotify.com/") {
        return true;
    }
    let Some(rest) = url.strip_prefix("https://") else { return false };
    let host = rest.split(['/', '?', '#']).next().unwrap_or("");
    // Without a port or a name before an @, which would hide where it goes.
    !host.contains(['@', ':']) && SITES.iter().any(|site| host == *site || host.strip_suffix(site).is_some_and(|h| h.ends_with('.')))
}

fn tell(what: &Value) {
    let mut out = std::io::stdout().lock();
    let _ = writeln!(out, "{what}");
    let _ = out.flush();
}

#[cfg(test)]
mod tests {
    use super::ours;

    #[test]
    fn the_window_stays_on_spotify_and_its_sign_ins() {
        for url in ["https://open.spotify.com/track/1", "https://accounts.spotify.com/en/login?x=1", "https://accounts.google.com", "about:blank"] {
            assert!(ours(url), "{url}");
        }
        for url in [
            "http://open.spotify.com/",
            "https://notspotify.com/",
            "https://open.spotify.com@evil.example/",
            "https://open.spotify.com.evil.example/",
            "https://google.com/",
            "file:///C:/x",
        ] {
            assert!(!ours(url), "{url}");
        }
    }
}
