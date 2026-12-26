// core_engine/src/engine/live.rs
//
// A radio station as a source: a body with no end. What was played is let go, what waits is bounded (a
// paused station would otherwise fill the memory at its own pace), and a cut is dialled again.

use super::EngineError;
use crate::env::{ByteStream, Env, HttpRequest, HttpResponseHead};
use crate::feeds::radio::{self, Icy};
use std::collections::VecDeque;
use std::io::{self, Read, Seek, SeekFrom};
use std::sync::{Arc, Condvar, Mutex};
use std::time::Duration;
use symphonia::core::io::MediaSource;

/// Ends the address of a stream that has no end. A fragment, so no server is ever sent it.
pub const MARK: &str = "#live";

/// The most that waits to be played, about four minutes at 128 kbps, and what is kept when it is reached.
const MOST: usize = 4 << 20;
const KEPT: usize = 1 << 20;
/// Dials in a row that brought nothing before the station is called down.
const DIALS: u32 = 6;

#[derive(Default)]
struct Waiting {
    data: VecDeque<u8>,
    error: Option<String>,
    cancelled: bool,
}

impl Waiting {
    fn take_in(&mut self, bytes: &[u8]) {
        self.data.extend(bytes);
        if self.data.len() > MOST {
            // Behind what is on the air: go back to near it. The decoder finds the next whole frame.
            self.data.drain(..self.data.len() - KEPT);
        }
    }
}

type Shared = Arc<(Mutex<Waiting>, Condvar)>;

pub struct LiveSource {
    shared: Shared,
    pub mime: Option<String>,
}

async fn dial<E: Env>(url: &str) -> Result<(HttpResponseHead, ByteStream), EngineError> {
    let (head, body) =
        E::fetch_stream(super::source::asking(url).header("Icy-MetaData", "1")).await.map_err(|e| EngineError::Open(e.message()))?;
    if head.is_success() { Ok((head, body)) } else { Err(EngineError::Http(head.status)) }
}

/// Plays one connection out. How many bytes it brought, or `None` once nobody listens.
async fn drain(url: &str, (head, mut body): (HttpResponseHead, ByteStream), shared: &Shared) -> Option<usize> {
    let mut icy = Icy::new(head.header("icy-metaint").and_then(|v| v.trim().parse().ok()).unwrap_or(0));
    let mut brought = 0;
    while let Some(Ok(bytes)) = std::future::poll_fn(|cx| body.poll_chunk(cx)).await {
        brought += bytes.len();
        let title = {
            let mut waiting = shared.0.lock().ok()?;
            if waiting.cancelled {
                return None;
            }
            icy.push(&bytes, |audio| waiting.take_in(audio))
        };
        shared.1.notify_all();
        if let Some(title) = title {
            radio::heard(url, title);
        }
    }
    Some(brought)
}

impl LiveSource {
    /// Blocking until the station answers, as `HttpSource::open` is.
    pub fn open<E: Env + 'static>(url: &str) -> Result<Self, EngineError> {
        let url = url.trim_end_matches(MARK).to_string();
        let first = crate::get_runtime().block_on(dial::<E>(&url))?;
        let mime = first.0.header("Content-Type").map(|v| v.split(';').next().unwrap_or(v).trim().to_ascii_lowercase());
        let shared: Shared = Shared::default();
        let pump = shared.clone();
        crate::get_runtime().spawn(async move {
            let (mut connection, mut empty) = (Some(first), 0);
            while empty < DIALS {
                if let Some(connection) = connection.take() {
                    match drain(&url, connection, &pump).await {
                        None => return,
                        Some(0) => empty += 1,
                        Some(_) => empty = 0,
                    }
                }
                tokio::time::sleep(Duration::from_millis(250 << empty)).await;
                if pump.0.lock().map(|w| w.cancelled).unwrap_or(true) {
                    return;
                }
                match dial::<E>(&url).await {
                    Ok(answer) => connection = Some(answer),
                    Err(_) => empty += 1,
                }
            }
            if let Ok(mut waiting) = pump.0.lock() {
                waiting.error = Some("the station stopped answering".into());
            }
            pump.1.notify_all();
        });
        Ok(LiveSource { shared, mime })
    }
}

impl Read for LiveSource {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let poisoned = |_| io::Error::other("stream state poisoned");
        let mut waiting = self.shared.0.lock().map_err(poisoned)?;
        loop {
            if buf.is_empty() || !waiting.data.is_empty() {
                return waiting.data.read(buf);
            }
            if let Some(e) = &waiting.error {
                return Err(io::Error::other(e.clone()));
            }
            waiting = self.shared.1.wait(waiting).map_err(|_| io::Error::other("stream state poisoned"))?;
        }
    }
}

impl Seek for LiveSource {
    fn seek(&mut self, _: SeekFrom) -> io::Result<u64> {
        Err(io::Error::new(io::ErrorKind::Unsupported, "a live stream has no other place to go to"))
    }
}

impl MediaSource for LiveSource {
    fn is_seekable(&self) -> bool {
        false
    }

    fn byte_len(&self) -> Option<u64> {
        None
    }
}

impl Drop for LiveSource {
    fn drop(&mut self) {
        if let Ok(mut waiting) = self.shared.0.lock() {
            waiting.cancelled = true;
            waiting.data = VecDeque::new();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    #[test]
    fn a_station_cut_short_is_dialled_again_and_its_title_is_known() {
        let _guard = mock::lock_and_reset();
        let mut answer = HttpResponse::ok([&b"abcd"[..], &[2], b"StreamTitle='One - Two';\0\0\0\0\0\0\0\0", b"efgh", &[0]].concat());
        answer.headers.push(("icy-metaint".into(), "4".into()));
        mock::on_url("https://radio.test/cut", answer);
        let mut source = LiveSource::open::<MockEnv>("https://radio.test/cut#live").unwrap();
        let mut got = [0u8; 12];
        source.read_exact(&mut got).unwrap();
        assert_eq!(&got, b"abcdefghabcd");
        let title = crate::get_runtime().block_on(radio::title::<MockEnv>("https://radio.test/cut")).unwrap();
        assert_eq!(title, "One - Two");
    }

    #[test]
    fn a_station_nobody_plays_does_not_fill_the_memory() {
        let mut waiting = Waiting::default();
        for _ in 0..200 {
            waiting.take_in(&[0; 100_000]);
            assert!(waiting.data.len() <= MOST);
        }
        assert!(waiting.data.len() >= KEPT);
    }
}

/// `cargo test --features engine --lib -- live_air --ignored --nocapture`
#[cfg(test)]
#[test]
#[ignore = "network: plays real stations and asks a real podcast"]
fn live_air() {
    use crate::env::android::AndroidEnv as Real;
    let rt = crate::get_runtime();
    let found = rt.block_on(radio::stations::<Real>(&radio::Ask { country: "ES".into(), ..Default::default() })).unwrap();
    println!("{} stations", found.len());
    std::thread::scope(|s| {
        for item in found.iter().take(12) {
            s.spawn(move || {
                let url = item.id.trim_start_matches("radio:");
                let played = super::source::open::<Real>(&format!("{url}{MARK}")).and_then(|(source, hint)| {
                    let mut decoder = super::decode::Decoder::open(source, hint.as_deref())?;
                    let mut frames = 0;
                    while frames < decoder.sample_rate() as usize * 3 {
                        let Some(block) = decoder.next_block()? else { break };
                        frames += block.samples.len() / block.channels;
                    }
                    Ok(frames as u32 / decoder.sample_rate())
                });
                println!("{:<40} {:<40} {played:?} | {:?}", item.title, item.subtitle, crate::get_runtime().block_on(radio::title::<Real>(url)));
            });
        }
    });
    let top = rt.block_on(crate::feeds::podcasts::top::<Real>("ES")).unwrap();
    for item in top.iter().take(6) {
        let show = rt.block_on(crate::feeds::podcasts::show::<Real>(item.id.trim_start_matches("podcast:"), &Default::default()));
        println!("{} -> {:?}", item.title, show.map(|s| (s.episodes.len(), s.episodes.first().map(|e| (e.title.clone(), e.duration_ms, e.published_at)))));
    }
}
