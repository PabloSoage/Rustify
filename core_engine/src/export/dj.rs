// core_engine/src/export/dj.rs
//
//! A list for a DJ's own program: rekordbox (XML), Traktor (NML) or any (M3U), with what was heard of each song: tempo,
//! key, where its beats fall, and a cue where each part starts.

use quick_xml::escape::escape;
use serde::Deserialize;

use crate::insight::Insight;
use crate::structure::Kind;

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Song {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_ms: u32,
    /// Where its file is. A program like these plays files, so a song without one is only named.
    pub path: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Format {
    Rekordbox,
    Traktor,
    M3u,
    /// The open format players share: the names are enough to find the songs again.
    Xspf,
    Json,
}

pub fn write(format: Format, name: &str, songs: &[(Song, Option<Insight>)]) -> String {
    match format {
        Format::Rekordbox => rekordbox(name, songs),
        Format::Traktor => traktor(name, songs),
        Format::M3u => m3u(songs),
        Format::Xspf => xspf(name, songs),
        Format::Json => json(name, songs),
    }
}

fn part(kind: Kind) -> &'static str {
    match kind {
        Kind::Intro => "Intro",
        Kind::Verse => "Verse",
        Kind::Chorus => "Chorus",
        Kind::Bridge => "Bridge",
        Kind::Outro => "Outro",
    }
}

/// `Am`, `F#`: as both programs write a key.
fn key_name(key: u8) -> String {
    const NAMES: [&str; 12] = ["C", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"];
    format!("{}{}", NAMES[usize::from(key % 12)], if key >= 12 { "m" } else { "" })
}

/// The bars where the tempo is written again: often enough for a beat that moves, seldom enough to be read.
const GRID_BARS: usize = 8;

fn rekordbox(name: &str, songs: &[(Song, Option<Insight>)]) -> String {
    let mut out = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<DJ_PLAYLISTS Version=\"1.0.0\">\n  <PRODUCT Name=\"Rustify\" Version=\"{}\" Company=\"\"/>\n  <COLLECTION Entries=\"{}\">\n",
        env!("CARGO_PKG_VERSION"),
        songs.len(),
    );
    for (i, (song, heard)) in songs.iter().enumerate() {
        out += &format!(
            "    <TRACK TrackID=\"{}\" Name=\"{}\" Artist=\"{}\" Album=\"{}\" TotalTime=\"{}\" Location=\"{}\"",
            i + 1, escape(&song.title), escape(&song.artist), escape(&song.album), song.duration_ms / 1_000, escape(uri(&song.path)),
        );
        let Some(heard) = heard else {
            out += "/>\n";
            continue;
        };
        if let Some(bpm) = heard.bpm {
            out += &format!(" AverageBpm=\"{bpm:.2}\"");
        }
        if let Some(key) = heard.key {
            out += &format!(" Tonality=\"{}\"", key_name(key));
        }
        out += ">\n";
        let meter = usize::from(heard.meter.unwrap_or(4)).max(1);
        for bars in heard.bars.chunks(GRID_BARS) {
            let next = heard.bars.get(heard.bars.partition_point(|b| *b <= bars[bars.len() - 1])).copied();
            let (end, n) = next.map_or((bars[bars.len() - 1], bars.len() - 1), |n| (n, bars.len()));
            if n == 0 {
                continue;
            }
            let bpm = 60_000.0 * (n * meter) as f64 / f64::from(end - bars[0]).max(1.0);
            out += &format!("      <TEMPO Inizio=\"{:.3}\" Bpm=\"{bpm:.2}\" Metro=\"{meter}/4\" Battito=\"1\"/>\n", f64::from(bars[0]) / 1_000.0);
        }
        // Eight hot cues are all there are; the rest go as memory cues.
        for (n, p) in heard.parts.iter().enumerate() {
            let num = if n < 8 { n as i32 } else { -1 };
            out += &format!("      <POSITION_MARK Name=\"{}\" Type=\"0\" Start=\"{:.3}\" Num=\"{num}\"/>\n", part(p.kind), f64::from(p.start_ms) / 1_000.0);
        }
        out += "    </TRACK>\n";
    }
    out += &format!(
        "  </COLLECTION>\n  <PLAYLISTS>\n    <NODE Type=\"0\" Name=\"ROOT\" Count=\"1\">\n      <NODE Name=\"{}\" Type=\"1\" KeyType=\"0\" Entries=\"{}\">\n",
        escape(name), songs.len(),
    );
    for i in 1..=songs.len() {
        out += &format!("        <TRACK Key=\"{i}\"/>\n");
    }
    out + "      </NODE>\n    </NODE>\n  </PLAYLISTS>\n</DJ_PLAYLISTS>\n"
}

/// The `file://localhost/` form rekordbox wants of a path or of a `file://` URI.
fn uri(path: &str) -> String {
    if path.is_empty() {
        return String::new();
    }
    let path = match path.strip_prefix("file://") {
        Some(rest) => return format!("file://localhost/{}", rest.trim_start_matches("localhost").trim_start_matches('/')),
        None => path.replace('\\', "/"),
    };
    let mut out = String::from("file://localhost/");
    for b in path.trim_start_matches('/').bytes() {
        match b {
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'/' | b':' | b'.' | b'-' | b'_' | b'~' | b'(' | b')' | b'!' | b',' => out.push(b as char),
            _ => out += &format!("%{b:02X}"),
        }
    }
    out
}

/// A path, whether that or a URI was given.
fn plain(path: &str) -> String {
    let Some(rest) = path.strip_prefix("file://") else { return path.into() };
    let rest = rest.trim_start_matches("localhost");
    let mut bytes = Vec::with_capacity(rest.len());
    let mut from = rest.as_bytes();
    while let [first, more @ ..] = from {
        let coded = (*first == b'%').then(|| more.get(..2)).flatten().and_then(|h| u8::from_str_radix(std::str::from_utf8(h).ok()?, 16).ok());
        bytes.push(coded.unwrap_or(*first));
        from = if coded.is_some() { &more[2..] } else { more };
    }
    let path = String::from_utf8_lossy(&bytes).into_owned();
    // `/C:/music` is `C:/music`.
    if path.as_bytes().get(2) == Some(&b':') { path[1..].into() } else { path }
}

/// Traktor's volume, folder and file, with its own `/:` between folders.
fn place(path: &str) -> (String, String, String) {
    let path = plain(path).replace('\\', "/");
    let (volume, rest) = match path.split_once(':') {
        Some((drive, rest)) if drive.len() == 1 => (format!("{drive}:"), rest.to_string()),
        _ => (String::new(), path),
    };
    let (folder, file) = rest.rsplit_once('/').unwrap_or(("", &rest));
    let folder: String = folder.split('/').filter(|f| !f.is_empty()).map(|f| format!("/:{f}")).collect();
    (volume, format!("{folder}/:"), file.into())
}

fn traktor(name: &str, songs: &[(Song, Option<Insight>)]) -> String {
    let mut out = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\" ?>\n<NML VERSION=\"19\"><HEAD COMPANY=\"\" PROGRAM=\"Rustify\"></HEAD>\n<COLLECTION ENTRIES=\"{}\">\n",
        songs.len(),
    );
    for (song, heard) in songs {
        let (volume, folder, file) = place(&song.path);
        out += &format!(
            "<ENTRY TITLE=\"{}\" ARTIST=\"{}\"><LOCATION DIR=\"{}\" FILE=\"{}\" VOLUME=\"{}\"></LOCATION><ALBUM TITLE=\"{}\"></ALBUM><INFO PLAYTIME=\"{}\"{}></INFO>",
            escape(&song.title), escape(&song.artist), escape(&folder), escape(&file), escape(&volume), escape(&song.album), song.duration_ms / 1_000,
            heard.as_ref().and_then(|h| h.key).map(|k| format!(" KEY=\"{}\"", key_name(k))).unwrap_or_default(),
        );
        if let Some(heard) = heard {
            if let Some(bpm) = heard.bpm {
                out += &format!("<TEMPO BPM=\"{bpm:.6}\" BPM_QUALITY=\"100.000000\"></TEMPO>");
            }
            if let Some(key) = heard.key {
                // Traktor counts as we do: from C, the minor ones from 12.
                out += &format!("<MUSICAL_KEY VALUE=\"{key}\"></MUSICAL_KEY>");
            }
            let mut cue = |name: &str, kind: u8, ms: u32, hot: i32| {
                out += &format!("<CUE_V2 NAME=\"{name}\" DISPL_ORDER=\"0\" TYPE=\"{kind}\" START=\"{ms}.000000\" LEN=\"0.000000\" REPEATS=\"-1\" HOTCUE=\"{hot}\"></CUE_V2>");
            };
            // The grid is a marker of its own kind, on the first bar.
            if let Some(first) = heard.bars.first().filter(|_| heard.bpm.is_some()) {
                cue("AutoGrid", 4, *first, 0);
            }
            for (n, p) in heard.parts.iter().take(7).enumerate() {
                cue(part(p.kind), 0, p.start_ms, n as i32 + 1);
            }
        }
        out += "</ENTRY>\n";
    }
    out += &format!(
        "</COLLECTION>\n<PLAYLISTS><NODE TYPE=\"FOLDER\" NAME=\"$ROOT\"><SUBNODES COUNT=\"1\"><NODE TYPE=\"PLAYLIST\" NAME=\"{}\"><PLAYLIST ENTRIES=\"{}\" TYPE=\"LIST\" UUID=\"{}\">\n",
        escape(name), songs.len(), crate::insight::hash_of(name),
    );
    for (song, _) in songs {
        let (volume, folder, file) = place(&song.path);
        out += &format!("<ENTRY><PRIMARYKEY TYPE=\"TRACK\" KEY=\"{}\"></PRIMARYKEY></ENTRY>\n", escape(format!("{volume}{folder}{file}")));
    }
    out + "</PLAYLIST></NODE></SUBNODES></NODE></PLAYLISTS></NML>\n"
}

fn m3u(songs: &[(Song, Option<Insight>)]) -> String {
    let mut out = String::from("#EXTM3U\n");
    for (song, heard) in songs {
        out += &format!("#EXTINF:{},{} - {}\n", song.duration_ms / 1_000, song.artist, song.title);
        if let Some(bpm) = heard.as_ref().and_then(|h| h.bpm) {
            out += &format!("#EXTBPM:{bpm:.0}\n");
        }
        // A line is a file: one that is not there is still named above.
        out += &format!("{}\n", if song.path.is_empty() { format!("# {}", song.track_id) } else { plain(&song.path) });
    }
    out
}

/// Where a song of a service is on the web, for who opens the list elsewhere.
fn page(track_id: &str) -> Option<String> {
    match track_id.parse::<crate::types::id::TrackId>() {
        Ok(crate::types::id::TrackId::Spotify(id)) => Some(format!("https://open.spotify.com/track/{id}")),
        Ok(crate::types::id::TrackId::Ytm(id)) => Some(format!("https://music.youtube.com/watch?v={id}")),
        _ => None,
    }
}

fn xspf(name: &str, songs: &[(Song, Option<Insight>)]) -> String {
    let mut out = format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<playlist version=\"1\" xmlns=\"http://xspf.org/ns/0/\">\n  <title>{}</title>\n  <trackList>\n", escape(name));
    for (song, _) in songs {
        out += "    <track>";
        let place = if song.path.is_empty() { page(&song.track_id).map(|p| ("identifier", p)) } else { Some(("location", song.path.clone())) };
        let long = if song.duration_ms > 0 { song.duration_ms.to_string() } else { String::new() };
        let fields = [("title", song.title.clone()), ("creator", song.artist.clone()), ("album", song.album.clone()), ("duration", long)];
        for (tag, value) in place.into_iter().chain(fields).filter(|(_, v)| !v.is_empty()) {
            out += &format!("<{tag}>{}</{tag}>", escape(value.as_str()));
        }
        out += "</track>\n";
    }
    out + "  </trackList>\n</playlist>\n"
}

fn json(name: &str, songs: &[(Song, Option<Insight>)]) -> String {
    let tracks: Vec<serde_json::Value> = songs.iter().map(|(s, heard)| {
        let mut track = serde_json::json!({ "title": s.title, "artist": s.artist, "album": s.album, "durationMs": s.duration_ms, "id": s.track_id });
        if let Some(url) = page(&s.track_id) {
            track["url"] = url.into();
        }
        if let Some(bpm) = heard.as_ref().and_then(|h| h.bpm) {
            track["bpm"] = f64::from((bpm * 10.0).round() / 10.0).into();
        }
        track
    }).collect();
    serde_json::to_string_pretty(&serde_json::json!({ "name": name, "tracks": tracks })).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::structure::Part;

    fn songs() -> Vec<(Song, Option<Insight>)> {
        let beats: Vec<u32> = (0..80).map(|i| 250 + i * 500).collect();
        let heard = Insight {
            duration_ms: 40_000, bpm: Some(120.0), key: Some(21), meter: Some(4), bars: beats.iter().step_by(4).copied().collect(), beats,
            parts: vec![Part { start_ms: 250, kind: Kind::Intro, group: 0 }, Part { start_ms: 16_250, kind: Kind::Chorus, group: 1 }],
            ..Default::default()
        };
        let song = |title: &str, path: &str| Song { title: title.into(), artist: "Björk & co".into(), duration_ms: 40_000, path: path.into(), track_id: "abc".into(), ..Default::default() };
        vec![(song("Jóga <live>", "C:\\Música\\Jóga.flac"), Some(heard)), (song("Unheard", ""), None)]
    }

    #[test]
    fn a_list_for_other_players_names_every_song() {
        let songs = songs();
        let list = write(Format::Xspf, "Mine & yours", &songs);
        assert!(list.contains("<title>Mine &amp; yours</title>") && list.contains("<creator>Björk &amp; co</creator>"));
        assert_eq!(list.matches("<track>").count(), 2);
        let list: serde_json::Value = serde_json::from_str(&write(Format::Json, "Mine", &songs)).unwrap();
        assert_eq!((list["tracks"][0]["bpm"].as_f64(), list["tracks"][1]["title"].as_str()), (Some(120.0), Some("Unheard")));
    }

    /// Every element opened is closed, and nothing in a title breaks out of its attribute.
    fn well_formed(xml: &str) -> usize {
        let mut reader = quick_xml::Reader::from_str(xml);
        let mut elements = 0;
        loop {
            match reader.read_event().unwrap() {
                quick_xml::events::Event::Eof => return elements,
                quick_xml::events::Event::Start(e) | quick_xml::events::Event::Empty(e) => {
                    e.attributes().for_each(|a| drop(a.unwrap()));
                    elements += 1;
                }
                _ => {}
            }
        }
    }

    #[test]
    fn rekordbox_gets_the_grid_the_key_and_the_cues() {
        let xml = write(Format::Rekordbox, "A & B", &songs());
        assert!(well_formed(&xml) > 10);
        assert!(xml.contains("Name=\"Jóga &lt;live&gt;\"") && xml.contains("Artist=\"Björk &amp; co\""), "{xml}");
        assert!(xml.contains("file://localhost/C:/M%C3%BAsica/J%C3%B3ga.flac"), "{xml}");
        assert!(xml.contains("Tonality=\"Am\"") && xml.contains("Bpm=\"120.00\" Metro=\"4/4\"") && !xml.contains("Bpm=\"119"), "{xml}");
        assert!(xml.contains("Name=\"Chorus\" Type=\"0\" Start=\"16.250\" Num=\"1\""), "{xml}");
    }

    #[test]
    fn traktor_finds_the_file_from_the_playlist() {
        let xml = write(Format::Traktor, "Set", &songs());
        well_formed(&xml);
        assert!(xml.contains("DIR=\"/:Música/:\" FILE=\"Jóga.flac\" VOLUME=\"C:\""), "{xml}");
        assert!(xml.contains("KEY=\"C:/:Música/:Jóga.flac\""), "{xml}");
        assert!(xml.contains("<MUSICAL_KEY VALUE=\"21\">"));
    }

    #[test]
    fn a_uri_and_a_path_are_the_same_file() {
        assert_eq!(plain("file:///C:/a%20b/c%C3%B3.mp3"), "C:/a b/có.mp3");
        assert_eq!(plain("file:///home/me/50%.mp3"), "/home/me/50%.mp3");
        assert_eq!(uri("file:///C:/a%20b.mp3"), "file://localhost/C:/a%20b.mp3");
        assert!(write(Format::M3u, "", &songs()).contains("#EXTBPM:120\nC:\\Música\\Jóga.flac\n"));
    }
}
