//! Writes plugins for Rustify: `plugin!` with what it is and what answers, and `fetch` to ask an address.
//! What crosses the wall, for whoever writes them in another language, is in `tools/plugins/README.md`.

pub use serde_json;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// All a plugin is told about a song.
#[derive(Debug, Clone, Deserialize)]
pub struct Song {
    /// `spotify` or `ytm`: whose `id` it is.
    pub kind: String,
    pub id: String,
    pub title: String,
    pub artists: Vec<String>,
    pub duration_ms: u32,
    /// The recording's code, when it is known: the surest thing to look for it by.
    pub isrc: String,
}

/// Where a song sounds, in one of the hosts declared.
#[derive(Debug, Clone, Serialize)]
pub struct Stream {
    pub url: String,
    pub mime: Option<String>,
    /// When the address stops working, in milliseconds since 1970.
    #[serde(rename = "expiresAtMs")]
    pub expires_at_ms: Option<i64>,
}

/// A song's words: with their times as an .lrc file has them, or without.
#[derive(Debug, Clone, Default, Serialize)]
pub struct Lyrics {
    pub lrc: Option<String>,
    pub text: Option<String>,
}

/// Something known of a song, shown under its credits.
#[derive(Debug, Clone, Serialize)]
pub struct Fact {
    pub name: String,
    pub value: String,
    /// Where it opens when it is tapped.
    pub url: Option<String>,
}

/// What the song is doing when a picture is asked for.
#[derive(Debug, Clone, Deserialize)]
pub struct Moment {
    pub width: u32,
    pub height: u32,
    /// How far into the song.
    pub ms: u64,
    /// 1 on each beat, falling after it.
    pub beat: f32,
    /// How loud it is, 0 to 1.
    pub level: f32,
    /// 0 when it is not known.
    pub bpm: f32,
    /// The colour of the chord sounding, 0 to 1 each.
    pub red: f32,
    pub green: f32,
    pub blue: f32,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct Request {
    pub url: String,
    /// `GET` when it is empty, or `POST`.
    pub method: String,
    pub headers: BTreeMap<String, String>,
    pub body: Option<String>,
    /// Asks for the body in base64, when it is not text.
    pub bytes: bool,
}

#[derive(Debug, Clone, Deserialize)]
pub struct Response {
    /// 0 when it was not even asked: `error` says why.
    pub status: u16,
    #[serde(default)]
    pub body: String,
    #[serde(default)]
    pub error: String,
}

impl Request {
    pub fn get(url: impl Into<String>) -> Request {
        Request { url: url.into(), ..Default::default() }
    }

    pub fn header(mut self, name: &str, value: &str) -> Request {
        self.headers.insert(name.into(), value.into());
        self
    }

    /// Asks, and waits for the answer. Eight at most in each question.
    pub fn send(&self) -> Response {
        let asked = serde_json::to_vec(self).unwrap_or_default();
        let answer = inner::taken(unsafe { inner::fetch(asked.as_ptr() as u32, asked.len() as u32) });
        serde_json::from_slice(&answer).unwrap_or(Response { status: 0, body: String::new(), error: "no answer".into() })
    }
}

/// The body at `url`, if all went well.
pub fn fetch(url: impl Into<String>) -> Option<String> {
    let answer = Request::get(url).send();
    (answer.status == 200).then_some(answer.body)
}

/// Escapes `text` to be part of an address.
pub fn escape(text: &str) -> String {
    text.bytes().map(|b| if b.is_ascii_alphanumeric() || b"-._~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") }).collect()
}

/// Leaves a line in the app's log.
pub fn log(text: &str) {
    unsafe { inner::log(text.as_ptr() as u32, text.len() as u32) }
}

#[doc(hidden)]
pub mod inner {
    #[cfg(target_arch = "wasm32")]
    #[link(wasm_import_module = "rustify")]
    extern "C" {
        pub fn fetch(at: u32, len: u32) -> u64;
        pub fn log(at: u32, len: u32);
    }
    // So that a plugin's own tests run on the computer.
    #[cfg(not(target_arch = "wasm32"))]
    pub unsafe fn fetch(_: u32, _: u32) -> u64 { 0 }
    #[cfg(not(target_arch = "wasm32"))]
    pub unsafe fn log(_: u32, _: u32) {}

    #[no_mangle]
    pub extern "C" fn alloc(len: u32) -> u32 {
        Box::leak(vec![0u8; len as usize].into_boxed_slice()).as_mut_ptr() as u32
    }

    /// What the app left where `alloc` said.
    pub fn taken(at_and_len: u64) -> Vec<u8> {
        taken_from((at_and_len >> 32) as u32, at_and_len as u32)
    }

    pub fn taken_from(at: u32, len: u32) -> Vec<u8> {
        if len == 0 {
            return Vec::new();
        }
        unsafe { Vec::from_raw_parts(at as usize as *mut u8, len as usize, len as usize) }
    }

    thread_local!(static LAST: std::cell::RefCell<Vec<u8>> = const { std::cell::RefCell::new(Vec::new()) });

    /// Keeps the answer until the next one, which is after the app has read it.
    pub fn given(bytes: Vec<u8>) -> u64 {
        let place = ((bytes.as_ptr() as usize as u64) << 32) | bytes.len() as u64;
        LAST.with(|last| *last.borrow_mut() = bytes);
        place
    }

    pub fn answer<Q: serde::de::DeserializeOwned, A: serde::Serialize>(at: u32, len: u32, by: impl FnOnce(Q) -> Option<A>) -> u64 {
        let asked = taken_from(at, len);
        let Ok(asked) = serde_json::from_slice(&asked) else { return 0 };
        by(asked).and_then(|a| serde_json::to_vec(&a).ok()).map_or(0, given)
    }
}

/// What the plugin is, as JSON, and who answers each thing:
///
/// ```ignore
/// rustify_plugin::plugin!(r#"{"api":1,"id":"org.example.mine","version":"1.0","name":"Mine","kinds":["lyrics"],"hosts":["api.example.org"]}"#, lyrics = words);
/// ```
#[macro_export]
macro_rules! plugin {
    ($about:expr $(, $kind:ident = $by:expr)+ $(,)?) => {
        const ABOUT: &str = $about;
        #[cfg(target_arch = "wasm32")]
        #[link_section = "rustify"]
        #[used]
        static SECTION: [u8; ABOUT.len()] = {
            let mut bytes = [0; ABOUT.len()];
            let mut i = 0;
            while i < bytes.len() {
                bytes[i] = ABOUT.as_bytes()[i];
                i += 1;
            }
            bytes
        };
        $($crate::plugin!(@ $kind $by);)+
    };
    (@ stream $by:expr) => {
        #[export_name = "stream"]
        extern "C" fn __rustify_stream(at: u32, len: u32) -> u64 { $crate::inner::answer(at, len, |song: $crate::Song| -> Option<$crate::Stream> { $by(song) }) }
    };
    (@ lyrics $by:expr) => {
        #[export_name = "lyrics"]
        extern "C" fn __rustify_lyrics(at: u32, len: u32) -> u64 { $crate::inner::answer(at, len, |song: $crate::Song| -> Option<$crate::Lyrics> { $by(song) }) }
    };
    (@ facts $by:expr) => {
        #[export_name = "facts"]
        extern "C" fn __rustify_facts(at: u32, len: u32) -> u64 { $crate::inner::answer(at, len, |song: $crate::Song| -> Option<Vec<$crate::Fact>> { $by(song) }) }
    };
    (@ visual $by:expr) => {
        #[export_name = "draw"]
        extern "C" fn __rustify_draw(at: u32, len: u32) -> u64 {
            let asked = $crate::inner::taken_from(at, len);
            let Ok(moment) = $crate::serde_json::from_slice::<$crate::Moment>(&asked) else { return 0 };
            $crate::inner::given($by(moment))
        }
    };
}
