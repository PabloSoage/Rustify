// core_engine/src/chromecast.rs
//
// Chromecast, spoken directly: the devices are found by mDNS and told what to play over the protocol
// they speak (a protobuf envelope with JSON inside, over TLS), as `DlnaController` does for UPnP
// renderers. No Google library, so it is the same on every platform and works on a phone without
// Google's services. The device plays with Google's default receiver, and fetches the song from our
// server exactly as a DLNA one does.

use serde_json::{json, Value};
use std::io::{Error, ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpStream, UdpSocket};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

type Io<T> = std::io::Result<T>;

/// Google's receiver for any audio or video by its address.
const RECEIVER: &str = "CC1AD845";
const CONNECTION: &str = "urn:x-cast:com.google.cast.tp.connection";
const HEARTBEAT: &str = "urn:x-cast:com.google.cast.tp.heartbeat";
const RECEIVERS: &str = "urn:x-cast:com.google.cast.receiver";
const MEDIA: &str = "urn:x-cast:com.google.cast.media";
const ANSWER: Duration = Duration::from_secs(5);
/// Loading the receiver takes a cold device some seconds.
const LAUNCH: Duration = Duration::from_secs(20);
const MAX_MESSAGE: usize = 1 << 20;

fn wrong(what: impl Into<String>) -> Error {
    Error::new(ErrorKind::InvalidData, what.into())
}

// ---- Finding them ------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
pub struct Device {
    pub address: String,
    pub port: u16,
    pub name: String,
}

const SERVICE: &str = "_googlecast._tcp.local";

/// The Chromecasts, and the speakers and groups that speak the same, that answer within `wait`.
pub fn search(wait: Duration) -> Io<Vec<Device>> {
    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0))?;
    socket.set_read_timeout(Some(Duration::from_millis(250)))?;
    let question = question();
    let (started, mut asked, mut found) = (Instant::now(), 0, Vec::<Device>::new());
    let mut packet = [0u8; 9000];
    while started.elapsed() < wait {
        // Again after a second: one lost datagram must not hide a device.
        if asked < 3 && started.elapsed() >= Duration::from_secs(asked) {
            socket.send_to(&question, (Ipv4Addr::new(224, 0, 0, 251), 5353))?;
            asked += 1;
        }
        let Ok((n, from)) = socket.recv_from(&mut packet) else { continue };
        for (name, port) in answered(&packet[..n]) {
            // Its address is where the answer came from, not one it names.
            let device = Device { address: from.ip().to_string(), port, name };
            if near(from.ip()) && !found.iter().any(|d| d.address == device.address && d.port == port) {
                found.push(device);
            }
        }
    }
    Ok(found)
}

fn question() -> Vec<u8> {
    let mut q = vec![0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0];
    for label in SERVICE.split('.') {
        q.push(label.len() as u8);
        q.extend_from_slice(label.as_bytes());
    }
    // PTR, class IN, asking to be answered here and not to the whole network.
    q.extend_from_slice(&[0, 0, 12, 0x80, 1]);
    q
}

/// The name and port of each device in an mDNS answer.
fn answered(packet: &[u8]) -> Vec<(String, u16)> {
    let (mut names, mut ports) = (Vec::new(), Vec::new());
    let _ = records(packet, |owner, kind, data| {
        if !owner.to_ascii_lowercase().ends_with(SERVICE) {
            return;
        }
        match kind {
            33 if data.len() > 6 => ports.push((owner.to_string(), u16::from_be_bytes([data[4], data[5]]))),
            16 => {
                let mut rest = data;
                while let Some((&len, tail)) = rest.split_first() {
                    let Some(entry) = tail.get(..len as usize) else { break };
                    if let Some(name) = entry.strip_prefix(b"fn=") {
                        names.push((owner.to_string(), String::from_utf8_lossy(name).into_owned()));
                    }
                    rest = &tail[len as usize..];
                }
            }
            _ => {}
        }
    });
    ports.into_iter().map(|(owner, port)| {
        let name = names.iter().find(|(o, _)| *o == owner).map(|(_, n)| n.clone());
        (name.unwrap_or_else(|| owner.split('.').next().unwrap_or("Chromecast").to_string()), port)
    }).collect()
}

fn records(packet: &[u8], mut each: impl FnMut(&str, u16, &[u8])) -> Option<()> {
    let count = |i: usize| Some(u16::from_be_bytes([*packet.get(i)?, *packet.get(i + 1)?]) as usize);
    let mut at = 12;
    for _ in 0..count(4)? {
        at = name_at(packet, at)?.1 + 4;
    }
    for _ in 0..count(6)? + count(8)? + count(10)? {
        let (owner, end) = name_at(packet, at)?;
        let data = end + 10;
        let len = count(end + 8)?;
        each(&owner, count(end)? as u16, packet.get(data..data + len)?);
        at = data + len;
    }
    Some(())
}

/// The name at `at`, following the pointers to earlier ones, and where it ends.
fn name_at(packet: &[u8], mut at: usize) -> Option<(String, usize)> {
    let (mut name, mut end) = (String::new(), None);
    for _ in 0..64 {
        let len = *packet.get(at)? as usize;
        if len >= 0xC0 {
            end = end.or(Some(at + 2));
            at = (len & 0x3F) << 8 | *packet.get(at + 1)? as usize;
        } else if len == 0 {
            return Some((name, end.unwrap_or(at + 1)));
        } else {
            if !name.is_empty() {
                name.push('.');
            }
            name.push_str(&String::from_utf8_lossy(packet.get(at + 1..at + 1 + len)?));
            at += 1 + len;
        }
    }
    None
}

/// Whether `ip` is in a home network: nothing else is ever connected to.
fn near(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => ip.is_private() || ip.is_link_local() || (cfg!(test) && ip.is_loopback()),
        IpAddr::V6(_) => false,
    }
}

/// This computer's address on the network `device` is in. With several (a virtual machine's, a VPN's)
/// the first of them is often not the one the device can reach.
pub fn address_facing(device: &str) -> Option<String> {
    let ip: IpAddr = device.parse().ok()?;
    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).ok()?;
    // Sends nothing: it only has the system choose the way.
    socket.connect((ip, 9)).ok()?;
    let ours = socket.local_addr().ok()?.ip();
    (!ours.is_unspecified()).then(|| ours.to_string())
}

// ---- The envelope ------------------------------------------------------------------------------------

#[derive(Debug, Default, PartialEq)]
struct Message {
    from: String,
    to: String,
    about: String,
    text: String,
}

fn varint(out: &mut Vec<u8>, mut n: usize) {
    while n >= 0x80 {
        out.push(n as u8 | 0x80);
        n >>= 7;
    }
    out.push(n as u8);
}

impl Message {
    fn sealed(&self) -> Vec<u8> {
        // protocol_version = CASTV2_1_0
        let mut body = vec![0x08, 0];
        for (field, text) in [(2u8, &self.from), (3, &self.to), (4, &self.about)] {
            body.push(field << 3 | 2);
            varint(&mut body, text.len());
            body.extend_from_slice(text.as_bytes());
        }
        // payload_type = STRING, payload_utf8
        body.extend_from_slice(&[0x28, 0, 6 << 3 | 2]);
        varint(&mut body, self.text.len());
        body.extend_from_slice(self.text.as_bytes());
        let mut out = (body.len() as u32).to_be_bytes().to_vec();
        out.extend(body);
        out
    }

    fn opened(mut body: &[u8]) -> Option<Message> {
        fn number(body: &mut &[u8]) -> Option<usize> {
            let mut n = 0usize;
            for shift in (0..63).step_by(7) {
                let (&b, rest) = body.split_first()?;
                *body = rest;
                n |= ((b & 0x7F) as usize).checked_shl(shift)?;
                if b < 0x80 {
                    return Some(n);
                }
            }
            None
        }
        let mut message = Message::default();
        while !body.is_empty() {
            let key = number(&mut body)?;
            match key & 7 {
                0 => {
                    number(&mut body)?;
                }
                2 => {
                    let len = number(&mut body)?;
                    let data = body.get(..len)?;
                    body = &body[len..];
                    let text = || String::from_utf8_lossy(data).into_owned();
                    match key >> 3 {
                        2 => message.from = text(),
                        3 => message.to = text(),
                        4 => message.about = text(),
                        6 => message.text = text(),
                        _ => {}
                    }
                }
                _ => return None,
            }
        }
        Some(message)
    }
}

// ---- Talking to one ------------------------------------------------------------------------------------

struct Talk<S> {
    stream: S,
    request: u64,
    /// The receiver application we are connected to.
    app: Option<String>,
    /// What of a message has arrived: a read may give up half way through one.
    half: Vec<u8>,
}

impl<S: Read + Write> Talk<S> {
    fn new(stream: S) -> Io<Self> {
        let mut talk = Talk { stream, request: 0, app: None, half: Vec::new() };
        talk.say("receiver-0", CONNECTION, &json!({"type": "CONNECT"}))?;
        Ok(talk)
    }

    fn say(&mut self, to: &str, about: &str, what: &Value) -> Io<()> {
        let message = Message { from: "sender-0".into(), to: to.into(), about: about.into(), text: what.to_string() };
        self.stream.write_all(&message.sealed())?;
        self.stream.flush()
    }

    fn next(&mut self) -> Io<Message> {
        loop {
            if self.half.len() >= 4 {
                let len = u32::from_be_bytes([self.half[0], self.half[1], self.half[2], self.half[3]]) as usize;
                if len > MAX_MESSAGE {
                    return Err(wrong("a message too long"));
                }
                if self.half.len() >= 4 + len {
                    let rest = self.half.split_off(4 + len);
                    let whole = std::mem::replace(&mut self.half, rest);
                    return Message::opened(&whole[4..]).ok_or_else(|| wrong("not a message"));
                }
            }
            let mut buffer = [0u8; 4096];
            let n = self.stream.read(&mut buffer)?;
            if n == 0 {
                return Err(ErrorKind::UnexpectedEof.into());
            }
            self.half.extend_from_slice(&buffer[..n]);
        }
    }

    /// Says `what` and waits for its answer, minding what the device says in between.
    fn ask(&mut self, to: &str, about: &str, mut what: Value, wait: Duration) -> Io<Value> {
        self.request += 1;
        let id = self.request;
        what["requestId"] = id.into();
        self.say(to, about, &what)?;
        let started = Instant::now();
        while started.elapsed() < wait {
            let message = match self.next() {
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => continue,
                message => message?,
            };
            let answer: Value = serde_json::from_str(&message.text).unwrap_or_default();
            match (message.about.as_str(), answer["type"].as_str().unwrap_or_default()) {
                (HEARTBEAT, "PING") => self.say(&message.from, HEARTBEAT, &json!({"type": "PONG"}))?,
                (CONNECTION, "CLOSE") if self.app.as_ref() == Some(&message.from) => self.app = None,
                (_, kind) if answer["requestId"] == id => {
                    return match kind {
                        "LAUNCH_ERROR" | "LOAD_FAILED" | "LOAD_CANCELLED" | "INVALID_REQUEST" | "INVALID_PLAYER_STATE" => Err(Error::other(format!("{kind} {}", answer["reason"].as_str().unwrap_or_default()))),
                        _ => Ok(answer),
                    }
                }
                _ => {}
            }
        }
        Err(ErrorKind::TimedOut.into())
    }

    /// The application we use, joined; `None` when the device is showing something else, or nothing.
    fn join(&mut self, status: &Value) -> Io<Option<String>> {
        let apps = status["status"]["applications"].as_array();
        let ours = apps.into_iter().flatten().find(|a| a["appId"] == RECEIVER).and_then(|a| a["transportId"].as_str());
        if ours.map(str::to_string) != self.app {
            self.app = ours.map(str::to_string);
            if let Some(app) = self.app.clone() {
                self.say(&app, CONNECTION, &json!({"type": "CONNECT"}))?;
            }
        }
        Ok(self.app.clone())
    }

    fn receiver(&mut self) -> Io<Option<String>> {
        if self.app.is_some() {
            return Ok(self.app.clone());
        }
        let status = self.ask("receiver-0", RECEIVERS, json!({"type": "GET_STATUS"}), ANSWER)?;
        self.join(&status)
    }

    fn load(&mut self, url: &str, mime: &str, title: &str, artist: &str, cover: &str, seconds: f64) -> Io<()> {
        let app = match self.receiver()? {
            Some(app) => app,
            None => {
                let status = self.ask("receiver-0", RECEIVERS, json!({"type": "LAUNCH", "appId": RECEIVER}), LAUNCH)?;
                self.join(&status)?.ok_or_else(|| wrong("the receiver did not start"))?
            }
        };
        let images = if cover.starts_with("https://") { json!([{"url": cover}]) } else { json!([]) };
        self.ask(&app, MEDIA, json!({
            "type": "LOAD", "autoplay": true, "currentTime": 0,
            "media": {
                "contentId": url, "contentType": mime, "streamType": "BUFFERED", "duration": seconds,
                "metadata": {"metadataType": 3, "title": title, "artist": artist, "images": images},
            },
        }), LAUNCH)?;
        Ok(())
    }

    /// What is loaded there, if anything is.
    fn media(&mut self) -> Io<Option<(String, Value)>> {
        let Some(app) = self.receiver()? else { return Ok(None) };
        let status = self.ask(&app, MEDIA, json!({"type": "GET_STATUS"}), ANSWER)?;
        Ok(status["status"].get(0).map(|media| (app, media.clone())))
    }

    fn tell(&mut self, mut what: Value) -> Io<()> {
        let (app, media) = self.media()?.ok_or_else(|| Error::other("nothing is loaded"))?;
        what["mediaSessionId"] = media["mediaSessionId"].clone();
        self.ask(&app, MEDIA, what, ANSWER)?;
        Ok(())
    }

    /// The state in UPnP's words, which the players already understand, and the position in ms.
    fn state(&mut self) -> Io<(&'static str, u64)> {
        let Some((_, media)) = self.media()? else { return Ok(("NO_MEDIA_PRESENT", 0)) };
        let state = match media["playerState"].as_str().unwrap_or_default() {
            "PLAYING" => "PLAYING",
            "PAUSED" => "PAUSED_PLAYBACK",
            "BUFFERING" | "LOADING" => "TRANSITIONING",
            _ => "STOPPED",
        };
        Ok((state, (media["currentTime"].as_f64().unwrap_or(0.0).max(0.0) * 1000.0) as u64))
    }
}

// ---- The connection there is ---------------------------------------------------------------------------

type Secure = rustls::StreamOwned<rustls::ClientConnection, TcpStream>;

static OPEN: Mutex<Option<(SocketAddr, Talk<Secure>)>> = Mutex::new(None);

/// A Chromecast's certificate is signed by itself, with the address in no way on it: there is nothing to
/// check it against, nor its signature then (old ones have certificates rustls cannot even read). What
/// crosses is a song's name and the address of our server, which answers only the device chosen.
#[derive(Debug)]
struct AnyDevice(Arc<rustls::crypto::CryptoProvider>);

type Signed = rustls::client::danger::HandshakeSignatureValid;

impl rustls::client::danger::ServerCertVerifier for AnyDevice {
    fn verify_server_cert(
        &self, _: &rustls::pki_types::CertificateDer<'_>, _: &[rustls::pki_types::CertificateDer<'_>],
        _: &rustls::pki_types::ServerName<'_>, _: &[u8], _: rustls::pki_types::UnixTime,
    ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
        Ok(rustls::client::danger::ServerCertVerified::assertion())
    }
    fn verify_tls12_signature(&self, _: &[u8], _: &rustls::pki_types::CertificateDer<'_>, _: &rustls::DigitallySignedStruct) -> Result<Signed, rustls::Error> {
        Ok(Signed::assertion())
    }
    fn verify_tls13_signature(&self, _: &[u8], _: &rustls::pki_types::CertificateDer<'_>, _: &rustls::DigitallySignedStruct) -> Result<Signed, rustls::Error> {
        Ok(Signed::assertion())
    }
    fn supported_verify_schemes(&self) -> Vec<rustls::SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

// The provider, as in `jam::session`.
#[allow(deprecated)]
fn connect(to: SocketAddr) -> Io<Talk<Secure>> {
    if !near(to.ip()) {
        return Err(wrong("not a device of this network"));
    }
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let config = rustls::ClientConfig::builder_with_provider(provider.clone())
        .with_safe_default_protocol_versions()
        .map_err(Error::other)?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(AnyDevice(provider)))
        .with_no_client_auth();
    let socket = TcpStream::connect_timeout(&to, ANSWER)?;
    socket.set_nodelay(true)?;
    socket.set_read_timeout(Some(Duration::from_secs(1)))?;
    socket.set_write_timeout(Some(ANSWER))?;
    let tls = rustls::ClientConnection::new(Arc::new(config), to.ip().into()).map_err(Error::other)?;
    Talk::new(rustls::StreamOwned::new(tls, socket))
}

/// Does `what` with the device at `to` over the connection there is, or a new one if that has gone.
fn with<T>(to: &str, what: impl Fn(&mut Talk<Secure>) -> Io<T>) -> Io<T> {
    let to: SocketAddr = to.parse().map_err(|_| wrong("not an address"))?;
    let mut open = OPEN.lock().unwrap_or_else(|e| e.into_inner());
    if let Some((_, talk)) = open.as_mut().filter(|(address, _)| *address == to) {
        match what(talk) {
            // The device closes what it has not heard from in a while.
            Err(e) if matches!(e.kind(), ErrorKind::Other | ErrorKind::TimedOut) => return Err(e),
            Err(_) => {}
            done => return done,
        }
    }
    *open = None;
    let mut talk = connect(to)?;
    let done = what(&mut talk);
    *open = Some((to, talk));
    done
}

#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase", default)]
#[derive(Default)]
pub struct Song {
    pub url: String,
    pub mime: String,
    pub title: String,
    pub artist: String,
    pub cover: String,
    pub duration_ms: u64,
}

/// `action` at the device at `to` (`address:port`): its state and position for `state`, else whether it was done.
pub fn act(to: &str, action: &str, song: &Song, position_ms: u64) -> Result<Value, String> {
    let done = match action {
        "state" => return with(to, Talk::state).map(|(state, at)| json!({"state": state, "positionMs": at})).map_err(|e| e.to_string()),
        "play" => with(to, |t| t.load(&song.url, &song.mime, &song.title, &song.artist, &song.cover, song.duration_ms as f64 / 1000.0)),
        "pause" => with(to, |t| t.tell(json!({"type": "PAUSE"}))),
        "resume" => with(to, |t| t.tell(json!({"type": "PLAY"}))),
        "seek" => with(to, |t| t.tell(json!({"type": "SEEK", "currentTime": position_ms as f64 / 1000.0}))),
        "stop" => {
            let done = with(to, |t| t.tell(json!({"type": "STOP"})));
            *OPEN.lock().unwrap_or_else(|e| e.into_inner()) = None;
            done
        }
        _ => return Err(format!("no such action: {action}")),
    };
    done.map(|()| json!({})).map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::VecDeque;

    #[test]
    fn a_message_there_and_back() {
        let message = Message { from: "sender-0".into(), to: "receiver-0".into(), about: MEDIA.into(), text: "ñ".repeat(300) };
        let sealed = message.sealed();
        assert_eq!(sealed.len(), 4 + u32::from_be_bytes(sealed[..4].try_into().unwrap()) as usize);
        assert_eq!(Message::opened(&sealed[4..]), Some(message));
        assert_eq!(Message::opened(&[0x12, 0xFF, 0xFF, 0xFF, 0xFF, 0x0F, 1]), None);
    }

    /// An answer as a device sends it: the names after the first are pointers back to it.
    #[test]
    fn a_device_in_an_answer() {
        let mut p = vec![0, 0, 0x84, 0, 0, 0, 0, 1, 0, 0, 0, 2];
        for label in SERVICE.split('.') {
            p.push(label.len() as u8);
            p.extend(label.as_bytes());
        }
        p.extend([0, 0, 12, 0, 1, 0, 0, 0, 120, 0, 7, 4, b'T', b'V', b'-', b'1', 0xC0, 12]);
        let instance = (p.len() - 7) as u8;
        p.extend([0xC0, instance, 0, 33, 0x80, 1, 0, 0, 0, 120, 0, 8, 0, 0, 0, 0, 0x1F, 0x49, 0xC0, 12]);
        let txt = "\u{5}id=ab\u{9}fn=Salón".as_bytes();
        p.extend([0xC0, instance, 0, 16, 0x80, 1, 0, 0, 0, 120, 0, txt.len() as u8]);
        p.extend(txt);
        assert_eq!(answered(&p), [("Salón".to_string(), 8009)]);
        for cut in 0..p.len() {
            answered(&p[..cut]);
        }
        // A name that points at itself.
        assert_eq!(name_at(&[0xC0, 0], 0), None);
    }

    #[test]
    fn only_a_home_network() {
        assert!(near("192.168.1.9".parse().unwrap()) && !near("8.8.8.8".parse().unwrap()) && !near("::1".parse().unwrap()));
        assert!(act("8.8.8.8:8009", "state", &Song::default(), 0).is_err());
    }

    /// A device made of what it would answer to each message.
    #[derive(Default)]
    struct Fake {
        out: VecDeque<u8>,
        running: bool,
        state: &'static str,
        heard: Vec<(String, Value)>,
    }

    impl Fake {
        fn answer(&mut self, about: &str, from: &str, what: Value) {
            self.out.extend(Message { from: from.into(), to: "sender-0".into(), about: about.into(), text: what.to_string() }.sealed());
        }
    }

    impl Write for Fake {
        fn write(&mut self, data: &[u8]) -> Io<usize> {
            let message = Message::opened(&data[4..]).unwrap();
            let what: Value = serde_json::from_str(&message.text).unwrap();
            let id = what["requestId"].clone();
            match (message.about.as_str(), what["type"].as_str().unwrap()) {
                (RECEIVERS, kind) => {
                    self.running |= kind == "LAUNCH";
                    self.answer(HEARTBEAT, "receiver-0", json!({"type": "PING"}));
                    let apps = if self.running { json!([{"appId": RECEIVER, "transportId": "web-1"}]) } else { json!([]) };
                    self.answer(RECEIVERS, "receiver-0", json!({"type": "RECEIVER_STATUS", "requestId": id, "status": {"applications": apps}}));
                }
                (MEDIA, kind) => {
                    self.state = match kind { "LOAD" | "PLAY" => "PLAYING", "PAUSE" => "PAUSED", "STOP" => "IDLE", _ => self.state };
                    // Said to everybody first, as a real one does.
                    self.answer(MEDIA, "web-1", json!({"type": "MEDIA_STATUS", "requestId": 0, "status": []}));
                    self.answer(MEDIA, "web-1", json!({"type": "MEDIA_STATUS", "requestId": id, "status": [{"mediaSessionId": 7, "playerState": self.state, "currentTime": 1.5}]}));
                }
                _ => {}
            }
            self.heard.push((message.to, what));
            Ok(data.len())
        }
        fn flush(&mut self) -> Io<()> {
            Ok(())
        }
    }

    impl Read for Fake {
        fn read(&mut self, to: &mut [u8]) -> Io<usize> {
            // In small pieces: a message is not a read.
            let n = to.len().min(7);
            self.out.read(&mut to[..n])
        }
    }

    #[test]
    fn a_song_from_start_to_stop() {
        let mut talk = Talk::new(Fake::default()).unwrap();
        assert_eq!(talk.state().unwrap(), ("NO_MEDIA_PRESENT", 0));
        talk.load("http://192.168.1.2:1/s", "audio/webm", "T", "A", "https://c/x.jpg", 200.0).unwrap();
        assert_eq!(talk.state().unwrap(), ("PLAYING", 1500));
        talk.tell(json!({"type": "PAUSE"})).unwrap();
        assert_eq!(talk.state().unwrap().0, "PAUSED_PLAYBACK");
        talk.tell(json!({"type": "STOP"})).unwrap();
        assert_eq!(talk.state().unwrap().0, "STOPPED");
        let heard = &talk.stream.heard;
        assert!(heard.iter().any(|(_, w)| w["type"] == "PONG"));
        assert!(heard.iter().any(|(to, w)| to == "web-1" && w["type"] == "CONNECT"));
        let load = &heard.iter().find(|(_, w)| w["type"] == "LOAD").unwrap().1;
        assert_eq!(load["media"]["contentType"], "audio/webm");
        assert_eq!(heard.iter().find(|(_, w)| w["type"] == "PAUSE").unwrap().1["mediaSessionId"], 7);
    }

    #[test]
    #[ignore = "asks this network"]
    fn live_search() {
        for device in search(Duration::from_secs(3)).unwrap() {
            println!("{device:?} from {:?}", address_facing(&device.address));
        }
    }

    /// Against `CAST_AT`, a device or something that behaves as one, over TLS.
    #[test]
    #[ignore = "needs a device"]
    fn live_device() {
        let at = std::env::var("CAST_AT").unwrap();
        let song = Song { url: "http://192.168.1.2:1/s".into(), mime: "audio/mp4".into(), title: "T".into(), ..Default::default() };
        println!("{:?}", act(&at, "state", &song, 0));
        act(&at, "play", &song, 0).unwrap();
        println!("{:?}", act(&at, "state", &song, 0));
        act(&at, "stop", &song, 0).unwrap();
    }
}
