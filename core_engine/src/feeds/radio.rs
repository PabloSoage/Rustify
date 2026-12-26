// core_engine/src/feeds/radio.rs
//
// Internet radio: the stations of Radio Browser (a community directory, no key), and the song a station
// says it is playing, which it sends inside the audio (ICY metadata).

use super::{asked, Item};
use crate::env::{Env, EnvError, HttpRequest};
use serde::Deserialize;
use std::sync::Mutex;

/// The directory's mirrors: volunteers' machines, one of which is usually resting.
const MIRRORS: [&str; 3] = ["https://de1.api.radio-browser.info", "https://de2.api.radio-browser.info", "https://all.api.radio-browser.info"];
/// What every platform's player reads. HLS and Opus are not among it on the desktop.
const CODECS: [&str; 5] = ["MP3", "AAC", "AAC+", "FLAC", "OGG"];

#[derive(Debug, Clone, Default)]
pub struct Ask {
    pub name: String,
    pub tag: String,
    /// ISO 3166-1, two letters.
    pub country: String,
}

#[derive(Default, Deserialize)]
#[serde(default)]
struct Station {
    name: String,
    url_resolved: String,
    favicon: String,
    tags: String,
    country: String,
    codec: String,
    bitrate: u32,
    hls: u8,
}

pub async fn stations<E: Env>(ask: &Ask) -> Result<Vec<Item>, EnvError> {
    let mut query = String::from("/json/stations/search?hidebroken=true&order=clickcount&reverse=true&limit=100");
    for (key, value) in [("name", &ask.name), ("tag", &ask.tag), ("countrycode", &ask.country)] {
        if !value.trim().is_empty() {
            query += &format!("&{key}={}", urlencoding::encode(value.trim()));
        }
    }
    let mut last = EnvError::Other("no mirror".into());
    for mirror in MIRRORS {
        let request = HttpRequest::get(format!("{mirror}{query}")).header("User-Agent", "Rustify").timeout_ms(8_000);
        match E::fetch(request).await {
            Ok(answer) if answer.is_success() => return Ok(listed(answer.json()?)),
            Ok(answer) => last = EnvError::Other(format!("the radio directory answered {}", answer.status)),
            Err(e) => last = e,
        }
    }
    Err(last)
}

fn listed(stations: Vec<Station>) -> Vec<Item> {
    let mut seen = std::collections::HashSet::new();
    stations
        .into_iter()
        .filter(|s| s.hls == 0 && CODECS.contains(&s.codec.as_str()) && s.url_resolved.starts_with("http"))
        .filter(|s| seen.insert(s.url_resolved.clone()))
        .map(|s| {
            let quality = if s.bitrate > 0 { format!("{} {} kbps", s.codec, s.bitrate) } else { s.codec };
            let tags = s.tags.split(',').map(str::trim).filter(|t| !t.is_empty()).take(3).collect::<Vec<_>>().join(", ");
            Item {
                id: format!("radio:{}", s.url_resolved),
                title: s.name.trim().to_string(),
                subtitle: [s.country, tags, quality].into_iter().filter(|p| !p.is_empty()).collect::<Vec<_>>().join(" · "),
                image: s.favicon,
            }
        })
        .collect()
}

/// Takes the metadata out of a station's stream: `every` bytes of audio, a length, that much text.
pub struct Icy {
    every: usize,
    audio_left: usize,
    text_left: usize,
    text: Vec<u8>,
}

impl Icy {
    /// `every` is the answer's `icy-metaint`; 0 is a station that sends none.
    pub fn new(every: usize) -> Self {
        Icy { every, audio_left: every, text_left: 0, text: Vec::new() }
    }

    /// Hands the audio in `bytes` to `audio`, and answers the last title in it.
    pub fn push(&mut self, mut bytes: &[u8], mut audio: impl FnMut(&[u8])) -> Option<String> {
        if self.every == 0 {
            audio(bytes);
            return None;
        }
        let mut title = None;
        while let Some(&first) = bytes.first() {
            if self.text_left > 0 {
                let (now, rest) = bytes.split_at(self.text_left.min(bytes.len()));
                self.text.extend_from_slice(now);
                self.text_left -= now.len();
                bytes = rest;
                if self.text_left == 0 {
                    title = title_in(&self.text).or(title);
                    self.text.clear();
                    self.audio_left = self.every;
                }
            } else if self.audio_left == 0 {
                self.text_left = first as usize * 16;
                bytes = &bytes[1..];
                if self.text_left == 0 {
                    self.audio_left = self.every;
                }
            } else {
                let (now, rest) = bytes.split_at(self.audio_left.min(bytes.len()));
                audio(now);
                self.audio_left -= now.len();
                bytes = rest;
            }
        }
        title
    }
}

/// `StreamTitle='Artist - Song';StreamUrl='';` padded with zeros. Old stations write it in Latin-1.
fn title_in(block: &[u8]) -> Option<String> {
    let text = match std::str::from_utf8(block) {
        Ok(text) => text.to_string(),
        Err(_) => block.iter().map(|b| *b as char).collect(),
    };
    let from = text.split_once("StreamTitle='")?.1;
    let title = from.split_once("';").map_or(from, |(title, _)| title);
    Some(title.trim_matches(['\0', '\'', ' ']).to_string())
}

/// What the station playing here says, by address: read by the engine as the audio goes by.
static HEARD: Mutex<Option<(String, String)>> = Mutex::new(None);

pub fn heard(url: &str, title: String) {
    if let Ok(mut now) = HEARD.lock() {
        *now = Some((url.to_string(), title));
    }
}

/// What `url` is playing; empty when it does not say. Where the engine is not the one playing (the web
/// page), it is asked for with a connection that ends at the first title.
pub async fn title<E: Env>(url: &str) -> Result<String, EnvError> {
    if let Some((at, title)) = HEARD.lock().ok().and_then(|now| now.clone()) {
        if at == url {
            return Ok(title);
        }
    }
    let (head, mut body) = E::fetch_stream(HttpRequest::get(asked(url)?).header("Icy-MetaData", "1")).await?;
    let Some(every) = head.header("icy-metaint").and_then(|v| v.trim().parse::<usize>().ok()).filter(|n| (1..=1 << 20).contains(n)) else {
        return Ok(String::new());
    };
    let (mut icy, mut read) = (Icy::new(every), 0);
    while let Some(bytes) = std::future::poll_fn(|cx| body.poll_chunk(cx)).await {
        let bytes = bytes?;
        read += bytes.len();
        if let Some(title) = icy.push(&bytes, |_| {}) {
            return Ok(title);
        }
        // Two turns without one: it has nothing to say now.
        if read > every * 2 + 8_192 {
            break;
        }
    }
    Ok(String::new())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    fn stream() -> Vec<u8> {
        let mut text = b"StreamTitle='a-ha - Take On Me';StreamUrl='';".to_vec();
        text.resize(48, 0);
        [&b"abcd"[..], &[3], &text, b"efgh", &[0], b"ij"].concat()
    }

    #[test]
    fn the_title_comes_out_and_the_audio_stays_whole_however_it_is_cut() {
        for size in 1..60 {
            let (mut icy, mut audio, mut title) = (Icy::new(4), Vec::new(), None);
            for piece in stream().chunks(size) {
                title = icy.push(piece, |b| audio.extend_from_slice(b)).or(title);
            }
            assert_eq!(audio, b"abcdefghij", "pieces of {size}");
            assert_eq!(title.as_deref(), Some("a-ha - Take On Me"));
        }
        assert_eq!(title_in(b"StreamTitle='Beyonc\xe9';").as_deref(), Some("Beyoncé"));
        assert_eq!(title_in(b"StreamTitle='It's Me';").as_deref(), Some("It's Me"));
    }

    #[tokio::test]
    async fn a_station_is_asked_what_it_plays() {
        let _guard = mock::lock_and_reset();
        let mut answer = HttpResponse::ok(stream());
        answer.headers.push(("icy-metaint".into(), "4".into()));
        mock::on_url("https://radio.test/live", answer);
        assert_eq!(title::<MockEnv>("https://radio.test/live").await.unwrap(), "a-ha - Take On Me");
        mock::on_url("https://radio.test/mute", HttpResponse::ok("abcd"));
        assert_eq!(title::<MockEnv>("https://radio.test/mute").await.unwrap(), "");
    }

    #[tokio::test]
    async fn stations_no_player_reads_are_left_out_and_a_mirror_down_is_passed_over() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://de1.api", HttpResponse::with_status(502, ""));
        mock::on_prefix("https://de2.api", HttpResponse::ok(r#"[
            {"name":" Rock FM ","url_resolved":"https://a.test/1","tags":"rock,,pop","country":"Spain","codec":"MP3","bitrate":128,"hls":0,"favicon":"https://a.test/i.png"},
            {"name":"Again","url_resolved":"https://a.test/1","codec":"MP3","hls":0},
            {"name":"Hls","url_resolved":"https://a.test/2.m3u8","codec":"AAC","hls":1},
            {"name":"Opus","url_resolved":"https://a.test/3","codec":"OPUS","hls":0}]"#));
        let found = stations::<MockEnv>(&Ask { name: "rock & roll".into(), ..Ask::default() }).await.unwrap();
        assert_eq!(found.len(), 1);
        assert_eq!((found[0].id.as_str(), found[0].title.as_str(), found[0].subtitle.as_str()), ("radio:https://a.test/1", "Rock FM", "Spain · rock, pop · MP3 128 kbps"));
        assert!(mock::state().requests[1].url.contains("name=rock%20%26%20roll"));
    }
}
