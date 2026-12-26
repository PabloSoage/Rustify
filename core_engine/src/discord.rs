// core_engine/src/discord.rs
//
// "Listening to…" on the person's Discord profile. Discord's own app on this machine is told, over
// its local pipe (Windows) or socket (Linux, macOS), and shows it; nothing goes to a server from here.
// Desktop only: Discord's phone app has no such door.

use serde_json::{json, Value};
use std::io::{self, Read, Write};
use std::sync::{mpsc, Mutex};
use std::time::Duration;

const RETRY: Duration = Duration::from_secs(15);
/// More than any answer takes; what claims more is not Discord.
const LONGEST: u32 = 256 * 1024;

const HANDSHAKE: u32 = 0;
const FRAME: u32 = 1;
const CLOSE: u32 = 2;
const PING: u32 = 3;
const PONG: u32 = 4;

#[derive(Debug, Clone, Default, PartialEq, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Shown {
    /// The Discord application's id, whose name is what the profile says is listened to.
    pub app: String,
    /// Empty: nothing is shown.
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    /// An `https` address; Discord fetches it itself.
    #[serde(default)]
    pub cover: String,
    /// When the song began, ms since the epoch, and how long it is (0 if unknown).
    #[serde(default)]
    pub started_ms: i64,
    #[serde(default)]
    pub duration_ms: i64,
}

static TELLER: Mutex<Option<mpsc::Sender<Shown>>> = Mutex::new(None);

/// What the profile shows from now on. Answers at once: Discord is told from a thread of its own.
pub fn show(shown: Shown) {
    let mut teller = TELLER.lock().unwrap_or_else(|e| e.into_inner());
    let Err(mpsc::SendError(shown)) = (match teller.as_ref() {
        Some(t) => t.send(shown),
        None => Err(mpsc::SendError(shown)),
    }) else {
        return;
    };
    if shown.title.is_empty() {
        return; // nobody was told anything, so there is nothing to take back
    }
    let (sender, receiver) = mpsc::channel();
    let _ = sender.send(shown);
    if std::thread::Builder::new().name("rustify-discord".into()).spawn(move || tell(receiver)).is_ok() {
        *teller = Some(sender);
    }
}

fn tell(asked: mpsc::Receiver<Shown>) {
    let mut discord: Option<(String, Box<dyn Pipe>)> = None;
    let mut waiting: Option<Shown> = None;
    loop {
        let next = match waiting {
            None => asked.recv().map_err(|_| mpsc::RecvTimeoutError::Disconnected),
            Some(_) => asked.recv_timeout(RETRY),
        };
        match next {
            Ok(shown) => waiting = Some(shown),
            Err(mpsc::RecvTimeoutError::Timeout) => {}
            Err(mpsc::RecvTimeoutError::Disconnected) => return,
        }
        // Skipping through songs, only the last one counts.
        while let Ok(later) = asked.try_recv() {
            waiting = Some(later);
        }
        let Some(shown) = &waiting else { continue };
        if discord.as_ref().is_some_and(|(app, _)| *app != shown.app) {
            discord = None;
        }
        if discord.is_none() && !shown.title.is_empty() {
            discord = connect(&shown.app).map(|pipe| (shown.app.clone(), pipe));
        }
        let told = match &mut discord {
            Some((_, pipe)) => ask(pipe, FRAME, &activity(shown)).is_ok(),
            // Closed, Discord shows nothing already; otherwise it is asked again later.
            None => shown.title.is_empty(),
        };
        if told {
            waiting = None;
        } else {
            discord = None;
        }
    }
}

fn activity(shown: &Shown) -> Value {
    let activity = (!shown.title.is_empty()).then(|| {
        let mut a = json!({ "type": 2, "details": text(&shown.title) });
        if !shown.artist.is_empty() {
            a["state"] = text(&shown.artist).into();
        }
        if shown.started_ms > 0 {
            a["timestamps"] = json!({ "start": shown.started_ms });
            if shown.duration_ms > 0 {
                a["timestamps"]["end"] = (shown.started_ms + shown.duration_ms).into();
            }
        }
        if shown.cover.starts_with("https://") && shown.cover.len() <= 256 {
            a["assets"] = json!({ "large_image": shown.cover });
            if !shown.album.is_empty() {
                a["assets"]["large_text"] = text(&shown.album).into();
            }
        }
        a
    });
    json!({ "cmd": "SET_ACTIVITY", "nonce": "rustify", "args": { "pid": std::process::id(), "activity": activity } })
}

/// Discord refuses a text of fewer than 2 characters or more than 128.
fn text(s: &str) -> String {
    let mut t: String = s.trim().chars().take(128).collect();
    while t.chars().count() < 2 {
        t.push('\u{200b}');
    }
    t
}

trait Pipe: Read + Write + Send {}
impl<T: Read + Write + Send> Pipe for T {}

fn connect(app: &str) -> Option<Box<dyn Pipe>> {
    doors().into_iter().find_map(|door| {
        let mut pipe = open(&door).ok()?;
        ask(&mut pipe, HANDSHAKE, &json!({ "v": 1, "client_id": app })).ok()?;
        Some(pipe)
    })
}

/// Sends one message and waits for its answer.
fn ask<P: Read + Write + ?Sized>(pipe: &mut Box<P>, op: u32, message: &Value) -> io::Result<()> {
    send(pipe, op, message.to_string().as_bytes())?;
    loop {
        let mut head = [0; 8];
        pipe.read_exact(&mut head)?;
        let word = |i: usize| u32::from_le_bytes([head[i], head[i + 1], head[i + 2], head[i + 3]]);
        let (op, length) = (word(0), word(4));
        if length > LONGEST {
            return Err(io::ErrorKind::InvalidData.into());
        }
        let mut body = vec![0; length as usize];
        pipe.read_exact(&mut body)?;
        match op {
            PING => send(pipe, PONG, &body)?,
            CLOSE => return Err(io::Error::other(String::from_utf8_lossy(&body).into_owned())),
            _ => return Ok(()),
        }
    }
}

fn send<P: Write + ?Sized>(pipe: &mut Box<P>, op: u32, body: &[u8]) -> io::Result<()> {
    // In one write: Discord reads a message at a time.
    let mut out = Vec::with_capacity(8 + body.len());
    out.extend(op.to_le_bytes());
    out.extend((body.len() as u32).to_le_bytes());
    out.extend(body);
    pipe.write_all(&out)?;
    pipe.flush()
}

#[cfg(windows)]
fn doors() -> Vec<String> {
    (0..10).map(|n| format!(r"\\.\pipe\discord-ipc-{n}")).collect()
}

#[cfg(windows)]
fn open(door: &str) -> io::Result<Box<dyn Pipe>> {
    Ok(Box::new(std::fs::OpenOptions::new().read(true).write(true).open(door)?))
}

#[cfg(unix)]
fn doors() -> Vec<String> {
    let folder = ["XDG_RUNTIME_DIR", "TMPDIR", "TMP", "TEMP"]
        .iter()
        .find_map(|v| std::env::var(v).ok().filter(|p| !p.is_empty()))
        .unwrap_or_else(|| "/tmp".into());
    let folder = folder.trim_end_matches('/');
    // Its own package, Flatpak's and Snap's.
    ["", "app/com.discordapp.Discord/", "snap.discord/"]
        .iter()
        .flat_map(|inside| (0..10).map(move |n| format!("{folder}/{inside}discord-ipc-{n}")))
        .collect()
}

#[cfg(unix)]
fn open(door: &str) -> io::Result<Box<dyn Pipe>> {
    Ok(Box::new(std::os::unix::net::UnixStream::connect(door)?))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// What Discord says, and what it was told.
    struct Fake {
        says: io::Cursor<Vec<u8>>,
        told: Vec<u8>,
    }

    impl Read for Fake {
        fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
            self.says.read(buf)
        }
    }

    impl Write for Fake {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.told.extend(buf);
            Ok(buf.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    fn message(op: u32, body: &str) -> Vec<u8> {
        [&op.to_le_bytes()[..], &(body.len() as u32).to_le_bytes(), body.as_bytes()].concat()
    }

    fn fake(says: Vec<Vec<u8>>) -> Box<Fake> {
        Box::new(Fake { says: io::Cursor::new(says.concat()), told: Vec::new() })
    }

    #[test]
    fn a_ping_before_the_answer_is_answered() {
        let mut discord = fake(vec![message(PING, "x"), message(FRAME, "{}")]);
        ask(&mut discord, HANDSHAKE, &json!({ "v": 1 })).unwrap();
        assert_eq!(discord.told, [message(HANDSHAKE, r#"{"v":1}"#), message(PONG, "x")].concat());
    }

    #[test]
    fn being_closed_or_answered_nonsense_is_an_error() {
        let hello = json!({});
        assert!(ask(&mut fake(vec![message(CLOSE, r#"{"code":4000}"#)]), HANDSHAKE, &hello).is_err());
        assert!(ask(&mut fake(vec![[1u32.to_le_bytes(), u32::MAX.to_le_bytes()].concat()]), FRAME, &hello).is_err());
        assert!(ask(&mut fake(vec![]), FRAME, &hello).is_err());
    }

    #[test]
    fn a_song_says_its_times_and_cover_and_none_clears_it() {
        let song = Shown {
            title: "Jóga".into(), artist: "Björk".into(), album: "Homogenic".into(), cover: "https://i.example/a.jpg".into(),
            started_ms: 1_000, duration_ms: 305_000, ..Default::default()
        };
        let a = &activity(&song)["args"]["activity"];
        assert_eq!((a["type"].as_i64(), a["details"].as_str(), a["state"].as_str()), (Some(2), Some("Jóga"), Some("Björk")));
        assert_eq!(a["timestamps"], json!({ "start": 1_000, "end": 306_000 }));
        assert_eq!(a["assets"], json!({ "large_image": "https://i.example/a.jpg", "large_text": "Homogenic" }));
        assert!(activity(&Shown::default())["args"]["activity"].is_null());
        // A cover on this disk is nobody else's to see.
        assert!(activity(&Shown { cover: "file:///home/me/a.jpg".into(), ..song })["args"]["activity"].get("assets").is_none());
    }

    #[test]
    fn a_text_keeps_to_what_discord_takes() {
        assert_eq!(text("X").chars().count(), 2);
        assert_eq!(text(&"é".repeat(300)).chars().count(), 128);
    }
}
