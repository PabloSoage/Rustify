// core_engine/src/lights.rs
//
// The lights of the keyboard and the rest of the desk, in time with the music and in the colour of
// its cover. Two switches that do not need each other: with the beat alone the lights go round the
// wheel; with the cover alone they stay still in its colour.
//
// Who is told: an OpenRGB server (its SDK protocol over TCP, which nearly every brand's devices are
// behind, on Windows, Linux and macOS, on this machine or another of the network), Windows' own
// Dynamic Lighting (feature `window-style`), and whoever calls `hear`, which answers the colour
// (Android lights the controllers and keyboards it lets an app light).
//
// The beat is what the device hears: the engine's tap where the engine plays, `hear` where it does not.

use std::io::{Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::sync::Mutex;
use std::time::{Duration, Instant};

pub const OPENRGB: &str = "127.0.0.1:6742";
const FRAME: Duration = Duration::from_millis(33);
const RETRY: Duration = Duration::from_secs(10);

#[derive(Debug, Clone, Default, PartialEq, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Wanted {
    pub beat: bool,
    pub cover: bool,
    /// The cover's colour, 0xRRGGBB.
    #[serde(default)]
    pub colour: u32,
    #[serde(default)]
    pub playing: bool,
    /// The OpenRGB server's `host:port`; empty for this machine's.
    #[serde(default)]
    pub address: String,
}

impl Wanted {
    fn any(&self) -> bool {
        self.beat || self.cover
    }
}

// ---- The beat ------------------------------------------------------------------------------------

/// Finds the hits in the low end and turns them into a pulse, 0 to 1.
#[derive(Debug, Clone, Default)]
pub struct Beat {
    low: [f32; 2],
    usual: f32,
    since: f32,
    pulse: f32,
    /// Where it is going round the wheel, in turns.
    turn: f32,
}

/// Seconds between two hits at the least. Three flashes a second is the most that is safe for
/// people with photosensitive epilepsy (WCAG 2.3.1), and this is what keeps to it.
const APART: f32 = 0.34;

impl Beat {
    pub fn hear(&mut self, rate: u32, samples: &[f32]) {
        if rate == 0 || samples.is_empty() {
            return;
        }
        let seconds = samples.len() as f32 / rate as f32;
        // Twice a one-pole low-pass at 120 Hz: the kick and the bass, and little else.
        let a = 1.0 - (-std::f32::consts::TAU * 120.0 / rate as f32).exp();
        let mut energy = 0.0;
        for x in samples {
            self.low[0] += a * (x - self.low[0]);
            self.low[1] += a * (self.low[0] - self.low[1]);
            energy += self.low[1] * self.low[1];
        }
        let loud = (energy / samples.len() as f32).sqrt();
        self.since += seconds;
        self.pulse *= (-seconds / 0.22).exp();
        if self.since >= APART && loud > 0.01 && loud > self.usual * 1.35 {
            self.pulse = 1.0;
            self.since = 0.0;
            self.turn = (self.turn + 0.07).fract();
        }
        self.usual += (loud - self.usual) * (1.0 - (-seconds / 0.8).exp());
    }
}

/// The colour of a frame, 0xRRGGBB.
pub fn shade(wanted: &Wanted, beat: &Beat) -> u32 {
    let rgb = if wanted.cover { [16, 8, 0].map(|s| (wanted.colour >> s & 0xFF) as f32) } else { wheel(beat.turn) };
    // Never off between hits: dark to bright is a flash, dim to bright is a pulse.
    let level = if wanted.beat && wanted.playing { 0.3 + 0.7 * beat.pulse } else if wanted.beat { 0.3 } else { 1.0 };
    let [r, g, b] = rgb.map(|c| (c * level).round() as u32);
    r << 16 | g << 8 | b
}

fn wheel(turn: f32) -> [f32; 3] {
    [0.0, 2.0, 4.0].map(|k: f32| {
        let x = (k + turn * 6.0).rem_euclid(6.0);
        ((x - 3.0).abs() - 1.0).clamp(0.0, 1.0) * 255.0
    })
}

// ---- What runs ------------------------------------------------------------------------------------

struct State {
    wanted: Wanted,
    beat: Beat,
    running: Option<std::thread::JoinHandle<()>>,
}

static STATE: Mutex<State> =
    Mutex::new(State { wanted: Wanted { beat: false, cover: false, colour: 0, playing: false, address: String::new() }, beat: Beat { low: [0.0; 2], usual: 0.0, since: 0.0, pulse: 0.0, turn: 0.0 }, running: None });

fn state() -> std::sync::MutexGuard<'static, State> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

/// What the lights should do from now on. Turning both off gives every device back the mode it had,
/// and waits for it: the app may be closing.
pub fn set(wanted: Wanted) {
    let mut s = state();
    s.wanted = wanted;
    if s.wanted.any() {
        if s.running.as_ref().is_none_or(|t| t.is_finished()) {
            s.running = std::thread::Builder::new().name("rustify-lights".into()).spawn(run).ok();
        }
    } else if let Some(thread) = s.running.take() {
        drop(s);
        let _ = thread.join();
    }
}

/// Mono samples of what is playing, where the engine does not play it; answers the colour to show.
pub fn hear(rate: u32, samples: &[f32]) -> u32 {
    let mut s = state();
    s.beat.hear(rate, samples);
    shade(&s.wanted, &s.beat)
}

fn run() {
    let mut openrgb: Option<OpenRgb> = None;
    let mut tried: Option<(Instant, String)> = None;
    #[cfg(all(windows, feature = "window-style"))]
    let mut windows = dynamic::Lamps::find();
    let mut shown = None;
    loop {
        #[cfg(feature = "engine")]
        let heard = {
            let (wants, playing) = { let s = state(); (s.wanted.beat, s.wanted.playing) };
            (wants && playing).then(|| {
                let rate = crate::engine::output::engine_tap(0).0;
                crate::engine::output::engine_tap(rate as usize * FRAME.as_millis() as usize / 1_000)
            })
        };
        let (colour, wanted) = {
            #[allow(unused_mut)]
            let mut s = state();
            #[cfg(feature = "engine")]
            if let Some((rate, samples)) = &heard {
                s.beat.hear(*rate, samples);
            }
            (shade(&s.wanted, &s.beat), s.wanted.clone())
        };
        if !wanted.any() {
            break;
        }
        let address = if wanted.address.trim().is_empty() { OPENRGB } else { wanted.address.trim() };
        if tried.as_ref().is_some_and(|(_, to)| to != address) {
            openrgb = None;
            tried = None;
        }
        if openrgb.is_none() && tried.as_ref().is_none_or(|(at, _)| at.elapsed() > RETRY) {
            tried = Some((Instant::now(), address.to_string()));
            openrgb = OpenRgb::connect(address).ok();
            shown = None;
        }
        if shown != Some(colour) {
            if openrgb.as_mut().is_some_and(|o| o.show(colour).is_err()) {
                openrgb = None;
            }
            #[cfg(all(windows, feature = "window-style"))]
            windows.show(colour);
            shown = Some(colour);
        }
        // Standing still, there is nothing to say thirty times a second.
        std::thread::sleep(if wanted.beat && wanted.playing { FRAME } else { FRAME * 6 });
    }
    // A failure leaves the devices as they are, which is all that can be done.
    if let Some(mut o) = openrgb {
        let _ = o.restore();
    }
}

/// The devices an OpenRGB server at [address] offers, by name: what Settings shows.
pub fn devices(address: &str) -> Result<Vec<String>, String> {
    let address = if address.trim().is_empty() { OPENRGB } else { address.trim() };
    Ok(OpenRgb::connect(address).map_err(|e| e.to_string())?.devices.into_iter().map(|d| d.name).collect())
}

// ---- OpenRGB ---------------------------------------------------------------------------------------

/// A client of version 0 of the protocol, on purpose: it is the one every server answers when no
/// version is agreed, and it can already do all this needs.
struct OpenRgb {
    stream: TcpStream,
    devices: Vec<Device>,
    /// They were taken out of the mode they had. Only looking at them does not.
    taken: bool,
}

#[derive(Debug, Default, PartialEq)]
struct Device {
    name: String,
    leds: u16,
    /// The mode it was in and the colours it had, as the server sent them, to give them back.
    mode: (i32, Vec<u8>),
    colours: Vec<u8>,
}

const COUNT: u32 = 0;
const DATA: u32 = 1;
const NAME: u32 = 50;
const UPDATE_LEDS: u32 = 1050;
const CUSTOM_MODE: u32 = 1100;
const UPDATE_MODE: u32 = 1101;
/// More than any device's description takes; what claims more is not an OpenRGB server.
const MOST: usize = 4 << 20;

fn bad(what: &'static str) -> std::io::Error {
    std::io::Error::new(std::io::ErrorKind::InvalidData, what)
}

impl OpenRgb {
    fn connect(address: &str) -> std::io::Result<Self> {
        let to = address.to_socket_addrs()?.next().ok_or_else(|| bad("no such address"))?;
        let stream = TcpStream::connect_timeout(&to, Duration::from_secs(1))?;
        stream.set_nodelay(true)?;
        stream.set_read_timeout(Some(Duration::from_secs(3)))?;
        stream.set_write_timeout(Some(Duration::from_secs(1)))?;
        let mut this = OpenRgb { stream, devices: Vec::new(), taken: false };
        this.send(0, NAME, b"Rustify\0")?;
        this.send(0, COUNT, &[])?;
        let count = this.answer(COUNT)?;
        let count = u32::from_le_bytes(count.get(..4).and_then(|b| b.try_into().ok()).ok_or_else(|| bad("no count"))?);
        for i in 0..count.min(256) {
            this.send(i, DATA, &[])?;
            let data = this.answer(DATA)?;
            this.devices.push(Device::read(&data).ok_or_else(|| bad("a device that cannot be read"))?);
        }
        Ok(this)
    }

    fn send(&mut self, device: u32, id: u32, data: &[u8]) -> std::io::Result<()> {
        let mut packet = Vec::with_capacity(16 + data.len());
        packet.extend(b"ORGB");
        for n in [device, id, data.len() as u32] {
            packet.extend(n.to_le_bytes());
        }
        packet.extend(data);
        self.stream.write_all(&packet)
    }

    /// The next packet with [id]; others (the device list changed) are passed over.
    fn answer(&mut self, id: u32) -> std::io::Result<Vec<u8>> {
        for _ in 0..16 {
            let mut head = [0u8; 16];
            self.stream.read_exact(&mut head)?;
            let word = |i: usize| u32::from_le_bytes([head[i], head[i + 1], head[i + 2], head[i + 3]]);
            let size = word(12) as usize;
            if &head[..4] != b"ORGB" || size > MOST {
                return Err(bad("not an OpenRGB server"));
            }
            let mut data = vec![0; size];
            self.stream.read_exact(&mut data)?;
            if word(8) == id {
                return Ok(data);
            }
        }
        Err(bad("no answer"))
    }

    fn show(&mut self, colour: u32) -> std::io::Result<()> {
        if !std::mem::replace(&mut self.taken, true) {
            for i in 0..self.devices.len() {
                self.send(i as u32, CUSTOM_MODE, &[])?;
            }
        }
        let one = [(colour >> 16) as u8, (colour >> 8) as u8, colour as u8, 0];
        for i in 0..self.devices.len() {
            let leds = one.repeat(self.devices[i].leds as usize);
            self.leds(i, &leds)?;
        }
        Ok(())
    }

    fn leds(&mut self, device: usize, colours: &[u8]) -> std::io::Result<()> {
        let mut data = ((6 + colours.len()) as u32).to_le_bytes().to_vec();
        data.extend(((colours.len() / 4) as u16).to_le_bytes());
        data.extend(colours);
        self.send(device as u32, UPDATE_LEDS, &data)
    }

    fn restore(&mut self) -> std::io::Result<()> {
        if !self.taken {
            return Ok(());
        }
        for (i, device) in std::mem::take(&mut self.devices).into_iter().enumerate() {
            let (index, mode) = device.mode;
            if !mode.is_empty() {
                let mut data = ((8 + mode.len()) as u32).to_le_bytes().to_vec();
                data.extend(index.to_le_bytes());
                data.extend(mode);
                self.send(i as u32, UPDATE_MODE, &data)?;
            }
            self.leds(i, &device.colours)?;
        }
        Ok(())
    }
}

struct Reader<'a>(&'a [u8]);

impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let (head, rest) = self.0.split_at_checked(n)?;
        self.0 = rest;
        Some(head)
    }
    fn short(&mut self) -> Option<u16> {
        Some(u16::from_le_bytes(self.take(2)?.try_into().ok()?))
    }
    fn word(&mut self) -> Option<i32> {
        Some(i32::from_le_bytes(self.take(4)?.try_into().ok()?))
    }
    fn text(&mut self) -> Option<&'a [u8]> {
        let n = self.short()?;
        self.take(n as usize)
    }
}

impl Device {
    /// "Device Data" of OpenRGB's `OpenRGBSDK.md`, as version 0 has it.
    fn read(data: &[u8]) -> Option<Device> {
        let mut r = Reader(data);
        r.take(8)?; // data_size, type
        let name = String::from_utf8_lossy(r.text()?).trim_end_matches('\0').to_string();
        for _ in 0..4 {
            r.text()?; // description, version, serial, location
        }
        let modes = r.short()?;
        let active = r.word()?;
        let mut mode = Vec::new();
        for i in 0..modes {
            let before = r.0;
            r.text()?;
            r.take(9 * 4)?; // value, flags, speeds, colours, speed, direction, colour mode
            let colours = r.short()?;
            r.take(colours as usize * 4)?;
            if i as i32 == active {
                mode = before[..before.len() - r.0.len()].to_vec();
            }
        }
        for _ in 0..r.short()? {
            r.text()?;
            r.take(4 * 4)?; // type, min, max, count
            let map = r.short()?;
            r.take(map as usize)?;
        }
        for _ in 0..r.short()? {
            r.text()?;
            r.take(4)?;
        }
        let leds = r.short()?;
        let colours = r.take(leds as usize * 4)?.to_vec();
        Some(Device { name, leds, mode: (active, mode), colours })
    }
}

// ---- Windows' Dynamic Lighting ---------------------------------------------------------------------

/// Settings > Personalisation > Dynamic Lighting (Windows 11 22H2 on). Windows only lets the app in
/// front light them, unless the person puts it first in that list.
#[cfg(all(windows, feature = "window-style"))]
mod dynamic {
    use std::sync::mpsc::{channel, Sender};
    use windows::Devices::{Enumeration::DeviceInformation, Lights::LampArray};
    use windows::UI::Color;

    /// On a thread of its own: Windows can take its time to hand a device over, or never do it.
    pub struct Lamps(Sender<u32>);

    impl Lamps {
        pub fn find() -> Self {
            let (tell, told) = channel::<u32>();
            let _ = std::thread::Builder::new().name("rustify-lamps".into()).spawn(move || {
                let lamps = found().unwrap_or_default();
                while let Ok(mut colour) = told.recv() {
                    while let Ok(newer) = told.try_recv() {
                        colour = newer;
                    }
                    let colour = Color { A: 255, R: (colour >> 16) as u8, G: (colour >> 8) as u8, B: colour as u8 };
                    for lamps in &lamps {
                        // Refused while another app is in front.
                        let _ = lamps.SetColor(colour);
                    }
                }
            });
            Lamps(tell)
        }

        pub fn show(&mut self, colour: u32) {
            let _ = self.0.send(colour);
        }
    }

    /// Nothing where Windows has no such thing, or no device takes part in it.
    fn found() -> windows::core::Result<Vec<LampArray>> {
        let found = DeviceInformation::FindAllAsyncAqsFilter(&LampArray::GetDeviceSelector()?)?.get()?;
        Ok(found.into_iter().filter_map(|d| LampArray::FromIdAsync(&d.Id().ok()?).ok()?.get().ok()).collect())
    }

    #[cfg(test)]
    #[test]
    #[ignore = "reads this machine's devices"]
    fn finds_them() {
        let (tell, told) = channel();
        std::thread::spawn(move || {
            let all = DeviceInformation::FindAllAsyncAqsFilter(&LampArray::GetDeviceSelector().unwrap()).unwrap().get().unwrap();
            println!("{} take part: {:?}", all.Size().unwrap(), all.into_iter().map(|d| d.Name().unwrap()).collect::<Vec<_>>());
            println!("{} opened", found().unwrap().len());
            tell.send(()).unwrap();
        });
        println!("{:?}", told.recv_timeout(std::time::Duration::from_secs(10)));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    fn text(s: &str) -> Vec<u8> {
        let mut out = ((s.len() + 1) as u16).to_le_bytes().to_vec();
        out.extend(s.bytes());
        out.push(0);
        out
    }

    fn mode(name: &str) -> Vec<u8> {
        let mut out = text(name);
        out.extend([7u8; 36]);
        out.extend(1u16.to_le_bytes());
        out.extend([1, 2, 3, 0]);
        out
    }

    fn keyboard() -> Vec<u8> {
        let mut d = vec![0u8; 8];
        for s in ["Keyboard", "", "1.0", "", "HID"] {
            d.extend(text(s));
        }
        d.extend(2u16.to_le_bytes());
        d.extend(1i32.to_le_bytes());
        d.extend(mode("Direct"));
        d.extend(mode("Rainbow"));
        d.extend(1u16.to_le_bytes());
        d.extend(text("Keys"));
        d.extend([0u8; 16]);
        d.extend(4u16.to_le_bytes());
        d.extend([9u8; 4]);
        d.extend(2u16.to_le_bytes());
        for key in ["A", "B"] {
            d.extend(text(key));
            d.extend([0u8; 4]);
        }
        d.extend(2u16.to_le_bytes());
        d.extend([10, 20, 30, 0, 40, 50, 60, 0]);
        d
    }

    #[test]
    fn a_device_is_read_with_what_it_had() {
        let d = Device::read(&keyboard()).unwrap();
        assert_eq!((d.name.as_str(), d.leds), ("Keyboard", 2));
        assert_eq!(d.mode, (1, mode("Rainbow")));
        assert_eq!(d.colours, [10, 20, 30, 0, 40, 50, 60, 0]);
        for cut in 0..keyboard().len() {
            assert!(Device::read(&keyboard()[..cut]).is_none());
        }
    }

    #[test]
    fn a_server_is_shown_colours_and_given_its_own_back() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap().to_string();
        let server = std::thread::spawn(move || {
            let mut stream = listener.accept().unwrap().0;
            let mut seen = Vec::new();
            let mut head = [0u8; 16];
            while stream.read_exact(&mut head).is_ok() {
                let word = |i: usize| u32::from_le_bytes(head[i..i + 4].try_into().unwrap());
                let mut data = vec![0; word(12) as usize];
                stream.read_exact(&mut data).unwrap();
                let reply = match word(8) {
                    COUNT => 1u32.to_le_bytes().to_vec(),
                    DATA => keyboard(),
                    id => {
                        seen.push((id, data));
                        continue;
                    }
                };
                head[12..].copy_from_slice(&(reply.len() as u32).to_le_bytes());
                stream.write_all(&head).unwrap();
                stream.write_all(&reply).unwrap();
            }
            seen
        });
        let mut o = OpenRgb::connect(&address).unwrap();
        o.show(0x1DB954).unwrap();
        o.restore().unwrap();
        drop(o);
        let seen = server.join().unwrap();
        assert_eq!(seen.iter().map(|(id, _)| *id).collect::<Vec<_>>(), [NAME, CUSTOM_MODE, UPDATE_LEDS, UPDATE_MODE, UPDATE_LEDS]);
        assert_eq!(seen[2].1, [14, 0, 0, 0, 2, 0, 0x1D, 0xB9, 0x54, 0, 0x1D, 0xB9, 0x54, 0]);
        assert_eq!(seen[3].1[8..], mode("Rainbow"));
        assert_eq!(seen[4].1[6..], [10, 20, 30, 0, 40, 50, 60, 0]);
    }

    fn kicks(per_minute: f32, seconds: usize) -> usize {
        let rate = 48_000;
        let mut beat = Beat::default();
        let (mut hits, mut last) = (0, 0.0);
        let song: Vec<f32> = (0..rate * seconds)
            .map(|i| {
                let t = i as f32 / rate as f32;
                let since = (t * per_minute / 60.0).fract() * 60.0 / per_minute;
                (t * 60.0 * std::f32::consts::TAU).sin() * (-since / 0.06).exp() * 0.8 + (t * 3_000.0).sin() * 0.2
            })
            .collect();
        for frame in song.chunks(rate / 30) {
            beat.hear(rate as u32, frame);
            hits += (beat.pulse > last) as usize;
            last = beat.pulse;
        }
        hits
    }

    #[test]
    fn every_kick_is_a_pulse_and_never_more_than_three_a_second() {
        assert!((19..=21).contains(&kicks(120.0, 10)), "{}", kicks(120.0, 10));
        assert!(kicks(300.0, 10) <= 30);
    }

    #[test]
    fn each_switch_does_its_own() {
        let hit = Beat { pulse: 1.0, ..Default::default() };
        let still = Beat::default();
        let wanted = |beat, cover| Wanted { beat, cover, colour: 0x204080, playing: true, address: String::new() };
        assert_eq!(shade(&wanted(false, true), &hit), 0x204080);
        assert_eq!(shade(&wanted(true, true), &hit), 0x204080);
        assert_eq!(shade(&wanted(true, true), &still), 0x0A1326);
        assert_eq!(shade(&wanted(true, false), &hit), 0xFF0000);
    }

    #[test]
    #[ignore = "needs an OpenRGB server on this machine"]
    fn lights_this_desk() {
        for d in OpenRgb::connect(OPENRGB).unwrap().devices {
            let name = Reader(&d.mode.1).text().map(String::from_utf8_lossy);
            println!("{}: mode {} {name:?}, {} lights, first {:?}", d.name, d.mode.0, d.leds, d.colours.get(..4));
        }
    }
}
