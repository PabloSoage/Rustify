//! Keys that reach Rustify with its window hidden or behind another, for the desktop app (feature `hotkeys`).
//!
//! Windows, macOS and X11 through one crate. Under Wayland no program sees the keys of another: there
//! the desktop's own portal is asked ([`portal`]), and it is the user who confirms them, in its window.
//!
//! As the media controls: a thread of its own, and the app reads what was pressed with `poll`.

use std::collections::BTreeMap;
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::Mutex;
use std::time::Duration;

use global_hotkey::hotkey::HotKey;
use serde::Serialize;

/// Which actions got their keys. An action not in `refused` has them.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Started {
    /// Taken by another program, or keys this system cannot give.
    pub refused: Vec<String>,
    /// The desktop asks the user which keys: those given were only a suggestion.
    pub by_system: bool,
}

/// The keys that are held, until [`HotKeys::release`] or the drop.
pub struct HotKeys {
    pressed: Mutex<Receiver<String>>,
    /// Closed to end the thread, which is waited for.
    holding: Mutex<Option<(Sender<()>, std::thread::JoinHandle<()>)>>,
}

type Wanted = Vec<(String, HotKey)>;

impl HotKeys {
    /// `keys` is an action's name and its keys: `next` and `Control+Alt+ArrowRight`.
    pub fn start(keys: &BTreeMap<String, String>) -> Result<(Self, Started), String> {
        let mut started = Started::default();
        let mut wanted = Wanted::new();
        for (action, keys) in keys {
            match keys.parse::<HotKey>() {
                Ok(key) => wanted.push((action.clone(), key)),
                Err(_) => started.refused.push(action.clone()),
            }
        }
        let (pressed, heard) = mpsc::channel();
        let (stop, stopped) = mpsc::channel();
        let (ready, answer) = mpsc::channel();
        #[cfg(target_os = "linux")]
        if std::env::var_os("WAYLAND_DISPLAY").is_some() {
            let asked = keys.clone();
            let thread = spawn(move || portal::run(&asked, &pressed, &stopped, &ready))?;
            // The user has a window of the desktop's to answer.
            answer.recv_timeout(Duration::from_secs(120)).map_err(|_| "the desktop did not answer".to_string())??;
            started.by_system = true;
            return Ok((HotKeys { pressed: Mutex::new(heard), holding: Mutex::new(Some((stop, thread))) }, started));
        }
        let thread = spawn(move || system::run(wanted, pressed, stopped, &ready))?;
        let refused = answer.recv_timeout(Duration::from_secs(5)).map_err(|_| "the system did not answer".to_string())??;
        started.refused.extend(refused);
        Ok((HotKeys { pressed: Mutex::new(heard), holding: Mutex::new(Some((stop, thread))) }, started))
    }

    /// Lets go of the keys and answers when they are free: somebody may be waiting in [`HotKeys::poll`] still, and whoever
    /// asked for the same keys then would be told that another program has them.
    pub fn release(&self) {
        if let Some((stop, thread)) = crate::locked(&self.holding).take() {
            drop(stop);
            let _ = thread.join();
        }
    }

    /// The next action whose keys were pressed, waiting up to `timeout`.
    pub fn poll(&self, timeout: Duration) -> Option<String> {
        self.pressed.lock().ok()?.recv_timeout(timeout).ok()
    }
}

impl Drop for HotKeys {
    fn drop(&mut self) {
        self.release();
    }
}

fn spawn(work: impl FnOnce() + Send + 'static) -> Result<std::thread::JoinHandle<()>, String> {
    std::thread::Builder::new().name("rustify-hotkeys".into()).spawn(work).map_err(|e| e.to_string())
}

mod system {
    use super::*;
    use global_hotkey::{GlobalHotKeyEvent, GlobalHotKeyManager, HotKeyState};
    use std::sync::mpsc::TryRecvError;

    pub fn run(wanted: Wanted, pressed: Sender<String>, stopped: Receiver<()>, ready: &Sender<Result<Vec<String>, String>>) {
        let keys = wanted.clone();
        // What was pressed before is not for this one.
        while GlobalHotKeyEvent::receiver().try_recv().is_ok() {}
        let held = on_the_right_thread(move || {
            let manager = GlobalHotKeyManager::new().map_err(|e| e.to_string())?;
            let refused: Vec<String> = keys.iter().filter(|(_, key)| manager.register(*key).is_err()).map(|(action, _)| action.clone()).collect();
            Ok((manager, refused))
        });
        let manager = match held {
            Ok((manager, refused)) => {
                let _ = ready.send(Ok(refused));
                manager
            }
            Err(e) => {
                let _ = ready.send(Err(e));
                return;
            }
        };
        while stopped.try_recv() != Err(TryRecvError::Disconnected) {
            let Some(event) = next_event(Duration::from_millis(200)) else { continue };
            if event.state != HotKeyState::Pressed {
                continue;
            }
            if let Some((action, _)) = wanted.iter().find(|(_, key)| key.id() == event.id) {
                let _ = pressed.send(action.clone());
            }
        }
        // Not left to the drop: on macOS that only forgets the handler.
        on_the_right_thread(move || {
            for (_, key) in &wanted {
                let _ = manager.unregister(*key);
            }
            drop(manager);
            Ok(())
        })
        .ok();
        // The crate's own thread looks every 50 ms, and the X server has the keys until its connection closes.
        #[cfg(target_os = "linux")]
        std::thread::sleep(Duration::from_millis(150));
    }

    /// Windows gives the keys to the thread that asked, as messages it has to read.
    #[cfg(windows)]
    fn next_event(wait: Duration) -> Option<GlobalHotKeyEvent> {
        use windows_sys::Win32::UI::WindowsAndMessaging::{DispatchMessageW, MsgWaitForMultipleObjects, PeekMessageW, MSG, PM_REMOVE, QS_ALLINPUT};
        // SAFETY: no handles are given, and `message` is written by the call before it is read.
        unsafe {
            MsgWaitForMultipleObjects(0, std::ptr::null(), 0, wait.as_millis() as u32, QS_ALLINPUT);
            let mut message: MSG = std::mem::zeroed();
            while PeekMessageW(&mut message, std::ptr::null_mut(), 0, 0, PM_REMOVE) != 0 {
                DispatchMessageW(&message);
            }
        }
        GlobalHotKeyEvent::receiver().try_recv().ok()
    }

    #[cfg(not(windows))]
    fn next_event(wait: Duration) -> Option<GlobalHotKeyEvent> {
        GlobalHotKeyEvent::receiver().recv_timeout(wait).ok()
    }

    #[cfg(not(target_os = "macos"))]
    fn on_the_right_thread<T>(work: impl FnOnce() -> Result<T, String>) -> Result<T, String> {
        work()
    }

    /// macOS takes and gives the keys on the main thread only, which is the window's.
    #[cfg(target_os = "macos")]
    fn on_the_right_thread<T: Send + 'static>(work: impl FnOnce() -> Result<T, String> + Send + 'static) -> Result<T, String> {
        use std::ffi::c_void;
        #[repr(C)]
        struct Queue {
            _opaque: [u8; 0],
        }
        extern "C" {
            static _dispatch_main_q: Queue;
            fn dispatch_async_f(queue: *const Queue, context: *mut c_void, work: extern "C" fn(*mut c_void));
        }
        type Work = Box<dyn FnOnce() + Send>;
        extern "C" fn run(context: *mut c_void) {
            // SAFETY: the box made below, which only this call opens.
            let work = unsafe { Box::from_raw(context.cast::<Work>()) };
            // A panic must not cross into the system's loop.
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(work));
        }
        let (done, result) = mpsc::channel();
        let boxed: Work = Box::new(move || {
            let _ = done.send(work());
        });
        // SAFETY: the main queue lives as long as the process, and `run` takes the box.
        unsafe { dispatch_async_f(&_dispatch_main_q, Box::into_raw(Box::new(boxed)).cast(), run) };
        // Nobody is running the main thread's loop in a program without a window.
        result.recv_timeout(Duration::from_secs(4)).map_err(|_| "the main thread is busy".to_string())?
    }
}

/// `org.freedesktop.portal.GlobalShortcuts`: KDE, GNOME 48 and Hyprland have it.
#[cfg(target_os = "linux")]
mod portal {
    use super::*;
    use dbus::arg::{PropMap, RefArg, Variant};
    use dbus::blocking::Connection;
    use dbus::message::MatchRule;
    use dbus::Path;
    use std::sync::mpsc::TryRecvError;
    use std::sync::Arc;

    const DESKTOP: &str = "org.freedesktop.portal.Desktop";
    const PLACE: &str = "/org/freedesktop/portal/desktop";
    const SHORTCUTS: &str = "org.freedesktop.portal.GlobalShortcuts";

    pub fn run(keys: &BTreeMap<String, String>, pressed: &Sender<String>, stopped: &Receiver<()>, ready: &Sender<Result<Vec<String>, String>>) {
        let bound = bind(keys, pressed);
        let bus = match bound {
            Ok(bus) => bus,
            Err(e) => {
                let _ = ready.send(Err(e));
                return;
            }
        };
        let _ = ready.send(Ok(vec![]));
        while stopped.try_recv() != Err(TryRecvError::Disconnected) {
            if bus.process(Duration::from_millis(200)).is_err() {
                return;
            }
        }
        // The session goes with the connection.
    }

    fn text(value: &str) -> Variant<Box<dyn RefArg>> {
        Variant(Box::new(value.to_string()))
    }

    fn bind(keys: &BTreeMap<String, String>, pressed: &Sender<String>) -> Result<Connection, String> {
        let bus = Connection::new_session().map_err(|e| e.to_string())?;
        let desktop = bus.with_proxy(DESKTOP, PLACE, Duration::from_secs(10));
        // A program outside a sandbox says who it is, by the entry it has among the applications. Older portals do not ask.
        let _: Result<(), _> = desktop.method_call("org.freedesktop.host.portal.Registry", "Register", ("rustify-url-handler", PropMap::new()));

        let mut options = PropMap::new();
        options.insert("session_handle_token".into(), text("rustify"));
        let session = ask(&bus, |token| {
            options.insert("handle_token".into(), text(token));
            desktop.method_call(SHORTCUTS, "CreateSession", (options,))
        })?;
        // The specification says it is an object's path, and the portals send a string.
        let session: Path<'static> = session
            .get("session_handle")
            .and_then(|v| v.0.as_str())
            .and_then(|s| Path::new(s.to_string()).ok())
            .ok_or("the portal gave no session")?;

        let pressed = pressed.clone();
        let ours = session.clone();
        let rule = MatchRule::new_signal(SHORTCUTS, "Activated");
        bus.add_match(rule, move |(session, action, _when, _more): (Path<'static>, String, u64, PropMap), _, _| {
            if session == ours {
                let _ = pressed.send(action);
            }
            true
        })
        .map_err(|e| e.to_string())?;

        let wanted: Vec<(String, PropMap)> = keys
            .iter()
            .map(|(action, keys)| {
                let mut about = PropMap::new();
                about.insert("description".into(), text(&format!("Rustify: {action}")));
                if let Some(trigger) = trigger(keys) {
                    about.insert("preferred_trigger".into(), text(&trigger));
                }
                (action.clone(), about)
            })
            .collect();
        ask(&bus, |token| {
            let mut options = PropMap::new();
            options.insert("handle_token".into(), text(token));
            desktop.method_call(SHORTCUTS, "BindShortcuts", (session, wanted, "", options))
        })?;
        Ok(bus)
    }

    /// One question to the portal: it answers at once with where the real answer will come, and that when the user decides.
    fn ask(bus: &Connection, question: impl FnOnce(&str) -> Result<(Path<'static>,), dbus::Error>) -> Result<PropMap, String> {
        type Answers = Arc<Mutex<Vec<(Path<'static>, u32, PropMap)>>>;
        let answers = Answers::default();
        let kept = answers.clone();
        // Listened to before asking, for any path: the answer may arrive before the call has returned.
        let rule = MatchRule::new_signal("org.freedesktop.portal.Request", "Response");
        let listening = bus
            .add_match(rule, move |(code, about): (u32, PropMap), _, message| {
                if let (Some(path), Ok(mut kept)) = (message.path(), kept.lock()) {
                    kept.push((path.into_static(), code, about));
                }
                true
            })
            .map_err(|e| e.to_string())?;
        static ASKED: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
        let token = format!("rustify{}", ASKED.fetch_add(1, std::sync::atomic::Ordering::Relaxed));
        let (request,) = question(&token).map_err(|e| e.to_string())?;
        let until = std::time::Instant::now() + Duration::from_secs(110);
        let answer = loop {
            let found = answers.lock().ok().and_then(|mut all| all.iter().position(|(path, ..)| *path == request).map(|at| all.remove(at)));
            if let Some((_, code, about)) = found {
                break if code == 0 { Ok(about) } else { Err("it was not allowed".to_string()) };
            }
            if std::time::Instant::now() > until {
                break Err("the desktop did not answer".to_string());
            }
            if let Err(e) = bus.process(Duration::from_millis(200)) {
                break Err(e.to_string());
            }
        };
        let _ = bus.remove_match(listening);
        answer
    }

    /// `Control+Alt+ArrowRight` as the portals write it: `CTRL+ALT+Right`, the key by its X name.
    pub(super) fn trigger(keys: &str) -> Option<String> {
        let mut parts: Vec<String> = keys.split('+').map(str::to_string).collect();
        let key = parts.pop()?;
        let name = match key.as_str() {
            "Space" => "space".to_string(),
            "Comma" => "comma".into(),
            "Period" => "period".into(),
            "Minus" => "minus".into(),
            "Equal" => "equal".into(),
            "PageUp" => "Page_Up".into(),
            "PageDown" => "Page_Down".into(),
            "Enter" => "Return".into(),
            _ => match (key.strip_prefix("Key"), key.strip_prefix("Digit"), key.strip_prefix("Arrow")) {
                (Some(letter), ..) => letter.to_lowercase(),
                (_, Some(rest), _) | (_, _, Some(rest)) => rest.to_string(),
                _ => key,
            },
        };
        let mut all: Vec<String> = parts
            .iter()
            .map(|p| match p.as_str() {
                "Control" => "CTRL".to_string(),
                "Super" => "LOGO".into(),
                other => other.to_uppercase(),
            })
            .collect();
        all.push(name);
        Some(all.join("+"))
    }

    #[cfg(test)]
    mod tests {
        use super::*;
        use dbus::channel::MatchingReceiver;
        use dbus::Message;

        #[test]
        fn keys_are_written_as_the_portal_does() {
            assert_eq!(trigger("Control+Alt+ArrowRight").unwrap(), "CTRL+ALT+Right");
            assert_eq!(trigger("Super+Shift+KeyP").unwrap(), "LOGO+SHIFT+p");
        }

        /// Against a portal made here. `dbus-run-session -- cargo test --features hotkeys -- --ignored portal`.
        #[test]
        #[ignore = "needs a session bus of its own"]
        fn what_the_portal_says_was_pressed_arrives() {
            std::thread::spawn(|| {
                let bus = Connection::new_session().unwrap();
                bus.request_name(DESKTOP, false, true, false).unwrap();
                bus.start_receive(MatchRule::new_method_call(), Box::new(|call: Message, bus: &Connection| {
                    let say = |m: Message| dbus::channel::Sender::send(bus, m).map(drop).unwrap();
                    let member = call.member().unwrap().to_string();
                    let request = Path::new(format!("{PLACE}/request/{member}")).unwrap();
                    let session = Path::new(format!("{PLACE}/session/one")).unwrap();
                    let answer = |about: PropMap| Message::signal(&request, &"org.freedesktop.portal.Request".into(), &"Response".into()).append2(0u32, about);
                    match member.as_str() {
                        "CreateSession" => {
                            let mut about = PropMap::new();
                            about.insert("session_handle".into(), text(&session));
                            // Before the call returns, as a fast portal does.
                            say(answer(about));
                            say(call.method_return().append1(request.clone()));
                        }
                        "BindShortcuts" => {
                            let (given, keys): (Path, Vec<(String, PropMap)>) = call.read2().unwrap();
                            assert_eq!((given, keys.len()), (session.clone(), 1));
                            say(call.method_return().append1(request.clone()));
                            say(answer(PropMap::new()));
                            say(Message::signal(&PLACE.into(), &SHORTCUTS.into(), &"Activated".into()).append3(session, &keys[0].0, 7u64).append1(PropMap::new()));
                        }
                        _ => say(Message::error(&call, &"org.freedesktop.DBus.Error.UnknownMethod".into(), c"no")),
                    }
                    true
                }));
                loop {
                    bus.process(Duration::from_millis(100)).unwrap();
                }
            });
            std::thread::sleep(Duration::from_millis(300));
            std::env::set_var("WAYLAND_DISPLAY", "wayland-test");
            let (keys, started) = HotKeys::start(&BTreeMap::from([("next".to_string(), "Control+Alt+ArrowRight".to_string())])).unwrap();
            assert!(started.by_system && started.refused.is_empty());
            assert_eq!(keys.poll(Duration::from_secs(3)).as_deref(), Some("next"));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_keys_the_app_writes_are_understood() {
        for keys in ["Control+Alt+ArrowRight", "Control+Alt+Space", "Super+Shift+KeyP", "Alt+Digit5", "F13", "Control+Alt+Comma"] {
            assert!(keys.parse::<HotKey>().is_ok(), "{keys}");
        }
    }

    /// Takes the keys for real, on a computer with a desktop: two actions cannot have the same ones, and letting go frees them.
    #[test]
    #[ignore = "takes keys of the computer it runs on"]
    fn keys_are_taken_and_given_back() {
        let one = |action: &str, keys: &str| BTreeMap::from([(action.to_string(), keys.to_string())]);
        let keys = "Control+Alt+Shift+F11";
        let (held, first) = HotKeys::start(&one("next", keys)).unwrap();
        assert_eq!(first, Started::default());
        let (other, second) = HotKeys::start(&one("previous", keys)).unwrap();
        assert_eq!(second.refused, ["previous"]);
        // The presses of all come through one place, so only one is ever held.
        drop(other);
        // While somebody waits for the next one, as the app does all the time.
        let held = std::sync::Arc::new(held);
        let waiting = held.clone();
        std::thread::spawn(move || waiting.poll(Duration::from_secs(5)));
        held.release();
        let (again, third) = HotKeys::start(&one("next", keys)).unwrap();
        assert_eq!(third, Started::default());
        // As the system says it: a real press needs somebody's session on the screen.
        #[cfg(windows)]
        {
            use windows_sys::Win32::UI::WindowsAndMessaging::{FindWindowW, PostMessageW, WM_HOTKEY};
            let class: Vec<u16> = "global_hotkey_app\0".encode_utf16().collect();
            let id = keys.parse::<HotKey>().unwrap().id();
            // SAFETY: the name ends in zero, and the message is one of plain numbers.
            unsafe { PostMessageW(FindWindowW(class.as_ptr(), std::ptr::null()), WM_HOTKEY, id as usize, 0) };
            assert_eq!(again.poll(Duration::from_secs(2)).as_deref(), Some("next"));
        }
        // `xvfb-run -a cargo test --features hotkeys -- --ignored keys_are_taken`, with xdotool.
        #[cfg(target_os = "linux")]
        {
            std::process::Command::new("xdotool").args(["key", "ctrl+alt+shift+F11"]).status().unwrap();
            assert_eq!(again.poll(Duration::from_secs(2)).as_deref(), Some("next"));
        }
        drop(again);
    }
}
