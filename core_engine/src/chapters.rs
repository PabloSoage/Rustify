// core_engine/src/chapters.rs
//
// The chapters of a podcast episode or an audiobook, wherever its author put them: inside the file (ID3 `CHAP`, MP4's `chpl`
// or its text track, `CHAPTER001` in Ogg and FLAC), in the feed (Podlove's), in a file the feed points to (Podcasting 2.0),
// or as times written in the notes. The same `Chapter` as a long recording's (`session`), and kept with them.

use std::collections::HashMap;
use std::io::{Read, Seek, SeekFrom};
use std::sync::Mutex;

use lofty::config::ParseOptions;
use lofty::file::{AudioFile, FileType};
use lofty::flac::FlacFile;
use lofty::id3::v2::Frame;
use lofty::mpeg::MpegFile;
use lofty::ogg::{OpusFile, VorbisFile};
use lofty::probe::Probe;
use serde::Deserialize;

use crate::env::{Env, HttpRequest};
use crate::locked;
use crate::pieces::Pieces;
use crate::session::{self, Chapter};

/// More than any book has; a broken file may say anything.
const MOST: usize = 2_000;

/// What a feed said of an episode's chapters.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Told {
    pub chapters: Vec<Chapter>,
    /// Where the list of them is.
    pub list: String,
}

/// By the episode's id. A feed is read long before one of its episodes is played.
static TOLD: Mutex<Option<HashMap<String, Told>>> = Mutex::new(None);

pub fn tell(id: &str, told: Told) {
    let mut all = locked(&TOLD);
    let all = all.get_or_insert_with(HashMap::new);
    if all.len() > 5_000 {
        all.clear();
    }
    all.insert(id.to_string(), told);
}

/// In order, with a name, and more than one: a single one is the whole.
fn tidy(mut chapters: Vec<Chapter>) -> Vec<Chapter> {
    chapters.retain(|c| !c.title.trim().is_empty());
    chapters.sort_by_key(|c| c.start_ms);
    chapters.dedup_by_key(|c| c.start_ms);
    chapters.truncate(MOST);
    if chapters.len() < 2 { Vec::new() } else { chapters }
}

/// Those kept for the track; or else what its author says, which is then kept. `path` is an address, or a file here.
pub async fn of<E: Env + 'static>(track_id: &str, path: &str) -> Vec<Chapter> {
    let kept = session::chapters::<E>(track_id).await;
    if !kept.is_empty() {
        return kept;
    }
    let told = locked(&TOLD).as_ref().and_then(|all| all.get(track_id).cloned()).unwrap_or_default();
    let mut found = Vec::new();
    if !told.list.is_empty() {
        found = listed::<E>(&told.list).await;
    }
    if found.is_empty() {
        let path = path.to_string();
        found = tokio::task::spawn_blocking(move || {
            // A library reading other people's files: what it cannot take is a file without chapters.
            std::panic::catch_unwind(|| {
                if path.starts_with("http") {
                    inside(&mut Pieces::<E>::new(HttpRequest::get(&path).header("User-Agent", "Rustify"), 0))
                } else {
                    crate::audio::open(&path).map(|f| inside(&mut std::io::BufReader::new(f))).unwrap_or_default()
                }
            })
            .unwrap_or_default()
        })
        .await
        .unwrap_or_default();
    }
    if found.is_empty() {
        found = told.chapters;
    }
    if !found.is_empty() {
        let _ = session::keep::<E>(track_id, &found).await;
    }
    found
}

/// Podcasting 2.0's file: `{"chapters": [{"startTime": 12.5, "title": "…", "img": "…", "toc": false}]}`.
async fn listed<E: Env>(url: &str) -> Vec<Chapter> {
    #[derive(Deserialize)]
    struct All {
        chapters: Vec<One>,
    }
    #[derive(Deserialize)]
    #[serde(default, rename_all = "camelCase")]
    struct One {
        start_time: f64,
        title: String,
        img: String,
        /// False for one that only changes the picture.
        toc: bool,
    }
    impl Default for One {
        fn default() -> Self {
            Self { start_time: 0.0, title: String::new(), img: String::new(), toc: true }
        }
    }
    let Ok(url) = crate::feeds::asked(url) else { return Vec::new() };
    let Ok(answer) = E::fetch(HttpRequest::get(url).header("User-Agent", "Rustify").timeout_ms(15_000)).await else { return Vec::new() };
    if !answer.is_success() {
        return Vec::new();
    }
    let Ok(all) = answer.json::<All>() else { return Vec::new() };
    tidy(all.chapters.into_iter().filter(|c| c.toc).map(|c| Chapter { start_ms: (c.start_time * 1_000.0) as u32, title: c.title, image: c.img, ..Chapter::default() }).collect())
}

/// `1:02:03.500`, `62:03` or seconds; None for anything else.
pub fn clock(text: &str) -> Option<u32> {
    let mut parts = text.trim().split(':').rev();
    let seconds: f64 = parts.next().filter(|s| s.starts_with(|c: char| c.is_ascii_digit()))?.parse().ok()?;
    let mut ms = (seconds * 1_000.0).round() as u64;
    for (unit, part) in [60_000u64, 3_600_000].into_iter().zip(parts.by_ref()) {
        ms += part.parse::<u32>().ok()? as u64 * unit;
    }
    if parts.next().is_some() { None } else { u32::try_from(ms).ok() }
}

/// The times written in an episode's notes, which come in HTML: a line that begins with one, or ends with it.
pub fn in_notes(html: &str) -> Vec<Chapter> {
    let mut lines = html.to_string();
    for end in ["<br", "</p", "</li", "</div", "</h"] {
        lines = lines.replace(end, &format!("\n{end}"));
    }
    let mut found = Vec::new();
    for line in lines.lines() {
        let line = crate::feeds::podcasts::plain(line);
        let bare = |w: &str| w.trim_matches(|c: char| "()[]-–—•*·,|".contains(c)).to_string();
        let time = |w: &str| Some(bare(w)).filter(|w| w.contains(':')).and_then(|w| clock(&w));
        let words: Vec<&str> = line.split_whitespace().collect();
        let first = words.iter().take(2.min(words.len().saturating_sub(1))).position(|w| time(w).is_some());
        let (at, rest) = match (first, words.last().and_then(|w| time(w))) {
            (Some(i), _) => (time(words[i]), words[i + 1..].join(" ")),
            (None, Some(at)) => (Some(at), words[..words.len() - 1].join(" ")),
            _ => continue,
        };
        let title = rest.trim_matches(|c: char| c.is_whitespace() || "()[]-–—•*·:|".contains(c)).to_string();
        if let Some(start_ms) = at {
            found.push(Chapter { start_ms, title, ..Chapter::default() });
        }
    }
    // Times that go back and forth are a conversation about something else, not a list.
    if found.len() < 3 || !found.windows(2).all(|w| w[0].start_ms < w[1].start_ms) { Vec::new() } else { tidy(found) }
}

/// Those written inside the file.
pub fn inside<R: Read + Seek>(file: &mut R) -> Vec<Chapter> {
    let mut head = [0u8; 12];
    if file.read_exact(&mut head).is_err() || file.rewind().is_err() {
        return Vec::new();
    }
    if &head[4..8] == b"ftyp" {
        return tidy(mp4(file).unwrap_or_default());
    }
    let options = ParseOptions::new().read_properties(false).read_cover_art(false);
    let kind = if &head[..3] == b"ID3" { Some(FileType::Mpeg) } else { Probe::new(&mut *file).guess_file_type().ok().and_then(|p| p.file_type()) };
    if file.rewind().is_err() {
        return Vec::new();
    }
    tidy(match kind {
        Some(FileType::Mpeg) => MpegFile::read_from(file, options).ok().and_then(|f| f.id3v2().map(id3)).unwrap_or_default(),
        Some(FileType::Flac) => FlacFile::read_from(file, options).ok().and_then(|f| f.vorbis_comments().map(|c| comments(c.items()))).unwrap_or_default(),
        Some(FileType::Opus) => OpusFile::read_from(file, options).map(|f| comments(f.vorbis_comments().items())).unwrap_or_default(),
        Some(FileType::Vorbis) => VorbisFile::read_from(file, options).map(|f| comments(f.vorbis_comments().items())).unwrap_or_default(),
        _ => Vec::new(),
    })
}

fn id3(tag: &lofty::id3::v2::Id3v2Tag) -> Vec<Chapter> {
    let title = lofty::id3::v2::FrameId::Valid("TIT2".into());
    tag.into_iter()
        .filter_map(|frame| match frame {
            Frame::Chapter(c) => Some(Chapter { start_ms: c.times.start, title: c.children.get_text(&title).unwrap_or_default().to_string(), ..Chapter::default() }),
            _ => None,
        })
        .collect()
}

/// `CHAPTER001=00:01:02.000` and `CHAPTER001NAME=…`.
fn comments<'a>(items: impl Iterator<Item = (&'a str, &'a str)>) -> Vec<Chapter> {
    let mut found: HashMap<String, Chapter> = HashMap::new();
    for (key, value) in items {
        let key = key.to_ascii_uppercase();
        let Some(rest) = key.strip_prefix("CHAPTER") else { continue };
        let number = rest.trim_end_matches(|c: char| !c.is_ascii_digit());
        if number.is_empty() {
            continue;
        }
        let one = found.entry(number.to_string()).or_default();
        match &rest[number.len()..] {
            "" => one.start_ms = clock(value).unwrap_or(0),
            "NAME" => one.title = value.to_string(),
            _ => {}
        }
    }
    found.into_values().collect()
}

// ── MP4 ─────────────────────────────────────────────────────────────────────────────────────────

fn number(bytes: &[u8], at: usize, wide: usize) -> Option<u64> {
    Some(bytes.get(at..at + wide)?.iter().fold(0, |n, b| n << 8 | u64::from(*b)))
}

/// The boxes one after another in `bytes`.
fn boxes(bytes: &[u8]) -> Vec<(&[u8], &[u8])> {
    let (mut out, mut at) = (Vec::new(), 0);
    while let (Some(size), Some(name)) = (number(bytes, at, 4), bytes.get(at + 4..at + 8)) {
        let (head, size) = match size {
            0 => (8, bytes.len() - at),
            1 => (16, number(bytes, at + 8, 8).unwrap_or(0) as usize),
            n => (8, n as usize),
        };
        let Some(end) = at.checked_add(size).filter(|e| size >= head && *e <= bytes.len()) else { break };
        out.push((name, &bytes[at + head..end]));
        at = end;
    }
    out
}

fn down<'a>(bytes: &'a [u8], path: &[&[u8; 4]]) -> Option<&'a [u8]> {
    path.iter().try_fold(bytes, |inside, name| boxes(inside).into_iter().find(|(n, _)| n == name).map(|(_, b)| b))
}

fn mp4<R: Read + Seek>(file: &mut R) -> Option<Vec<Chapter>> {
    // The first level is walked in the file: what is not `moov` is the sound itself.
    let mut at = 0u64;
    let moov = loop {
        file.seek(SeekFrom::Start(at)).ok()?;
        let mut head = [0u8; 16];
        file.read_exact(&mut head[..8]).ok()?;
        let mut size = number(&head, 0, 4)?;
        let mut long = 8;
        if size == 1 {
            file.read_exact(&mut head[8..]).ok()?;
            size = number(&head, 8, 8)?;
            long = 16;
        }
        if &head[4..8] == b"moov" {
            let mut all = Vec::new();
            file.take(size.checked_sub(long)?.min(64 << 20)).read_to_end(&mut all).ok()?;
            break all;
        }
        if size < long {
            return None;
        }
        at = at.checked_add(size)?;
    };
    let nero = down(&moov, &[b"udta", b"chpl"]).map(nero).unwrap_or_default();
    if nero.len() > 1 { Some(nero) } else { text_track(&moov, file) }
}

/// `chpl`: how many, and for each its start in units of 100 ns and its name.
fn nero(chpl: &[u8]) -> Vec<Chapter> {
    let mut out = Vec::new();
    let mut at = if chpl.first() == Some(&1) { 9 } else { 5 };
    while let (Some(start), Some(long)) = (number(chpl, at, 8), chpl.get(at + 8)) {
        let Some(name) = chpl.get(at + 9..at + 9 + usize::from(*long)) else { break };
        out.push(Chapter { start_ms: (start / 10_000) as u32, title: String::from_utf8_lossy(name).into_owned(), ..Chapter::default() });
        at += 9 + name.len();
    }
    out
}

/// Apple's: the sound's track points (`tref/chap`) to one of text, with a sample for each name.
fn text_track<R: Read + Seek>(moov: &[u8], file: &mut R) -> Option<Vec<Chapter>> {
    let tracks: Vec<&[u8]> = boxes(moov).into_iter().filter(|(n, _)| n == b"trak").map(|(_, b)| b).collect();
    let wanted = tracks.iter().find_map(|t| number(down(t, &[b"tref", b"chap"])?, 0, 4))?;
    let id_of = |t: &[u8]| down(t, &[b"tkhd"]).and_then(|h| number(h, if h.first() == Some(&1) { 20 } else { 12 }, 4));
    let track = tracks.into_iter().find(|t| id_of(t) == Some(wanted))?;
    let header = down(track, &[b"mdia", b"mdhd"])?;
    let scale = number(header, if header.first() == Some(&1) { 20 } else { 12 }, 4).filter(|s| *s > 0)?;
    let table = down(track, &[b"mdia", b"minf", b"stbl"])?;

    let durations = down(table, &[b"stts"])?;
    let mut starts = Vec::new();
    let mut now = 0u64;
    for i in 0..number(durations, 4, 4)? as usize {
        let (count, each) = (number(durations, 8 + i * 8, 4)?, number(durations, 12 + i * 8, 4)?);
        for _ in 0..count {
            if starts.len() >= MOST {
                break;
            }
            starts.push((now * 1_000 / scale) as u32);
            now += each;
        }
    }
    let sizes = down(table, &[b"stsz"])?;
    let same = number(sizes, 4, 4)?;
    let size_of = |i: usize| if same > 0 { Some(same) } else { number(sizes, 12 + i * 4, 4) };
    let (chunks, wide) = down(table, &[b"stco"]).map(|c| (c, 4)).or_else(|| down(table, &[b"co64"]).map(|c| (c, 8)))?;
    let runs = down(table, &[b"stsc"])?;

    let mut out = Vec::new();
    let mut run = 0;
    'all: for chunk in 0..number(chunks, 4, 4)? as usize {
        while number(runs, 8 + (run + 1) * 12, 4).is_some_and(|first| first <= chunk as u64 + 1) {
            run += 1;
        }
        let mut from = number(chunks, 8 + chunk * wide, wide)?;
        for _ in 0..number(runs, 12 + run * 12, 4)? {
            let i = out.len();
            let (Some(start_ms), Some(size)) = (starts.get(i), size_of(i)) else { break 'all };
            let mut text = vec![0u8; size.min(64 * 1024) as usize];
            file.seek(SeekFrom::Start(from)).ok()?;
            file.read_exact(&mut text).ok()?;
            from += size;
            let long = number(&text, 0, 2).unwrap_or(0) as usize;
            let name = text.get(2..2 + long).unwrap_or_default();
            let title = match name {
                [0xFE, 0xFF, wide @ ..] => String::from_utf16_lossy(&wide.as_chunks::<2>().0.iter().map(|c| u16::from_be_bytes(*c)).collect::<Vec<_>>()),
                _ => String::from_utf8_lossy(name).into_owned(),
            };
            out.push(Chapter { start_ms: *start_ms, title, ..Chapter::default() });
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;
    use std::io::Cursor;

    fn said(chapters: &[Chapter]) -> Vec<(u32, &str)> {
        chapters.iter().map(|c| (c.start_ms, c.title.as_str())).collect()
    }

    fn atom(name: &[u8; 4], inside: &[u8]) -> Vec<u8> {
        [&(inside.len() as u32 + 8).to_be_bytes()[..], name, inside].concat()
    }

    fn words(all: &[u32]) -> Vec<u8> {
        all.iter().flat_map(|n| n.to_be_bytes()).collect()
    }

    #[test]
    fn times_are_read_as_people_write_them() {
        assert_eq!(clock("1:02:03.5"), Some(3_723_500));
        assert_eq!(clock("00:00"), Some(0));
        assert_eq!(clock("90"), Some(90_000));
        for not in ["", "1:2:3:4", "a:10", "-1", "nan"] {
            assert_eq!(clock(not), None, "{not}");
        }
    }

    #[test]
    fn notes_with_a_list_of_times_have_chapters() {
        let notes = "<p>Today:</p><ul><li>(00:00) Hello &amp; welcome</li><li>12:30 - The news</li><li><a href=\"#\">1:02:03</a> Goodbye</li></ul>";
        assert_eq!(said(&in_notes(notes)), [(0, "Hello & welcome"), (750_000, "The news"), (3_723_000, "Goodbye")]);
        assert_eq!(said(&in_notes("Intro 0:00\nMiddle 5:00\nEnd 9:00")), [(0, "Intro"), (300_000, "Middle"), (540_000, "End")]);
        assert!(in_notes("We met at 10:30, left at 9:15<br>10:30 lunch<br>9:15 bus<br>8:00 home").is_empty(), "times of the day");
        assert!(in_notes("Nothing here").is_empty());
    }

    #[test]
    fn a_nero_list_and_an_apple_track_in_an_mp4() {
        let mut chpl = vec![1, 0, 0, 0, 0, 0, 0, 0, 2];
        for (at, name) in [(0u64, "One"), (600_000_000, "Two")] {
            chpl.extend(at.to_be_bytes());
            chpl.push(name.len() as u8);
            chpl.extend(name.as_bytes());
        }
        let ftyp = atom(b"ftyp", b"M4B \0\0\0\0");
        let file = [ftyp.clone(), atom(b"mdat", &[0; 50]), atom(b"moov", &atom(b"udta", &atom(b"chpl", &chpl)))].concat();
        assert_eq!(said(&inside(&mut Cursor::new(file))), [(0, "One"), (60_000, "Two")]);

        // Two names in the first chunk, one in the second.
        let names = [&b"\0\x03One"[..], b"\0\x06\xFE\xFF\0T\0o", b"\0\x03End"].concat();
        let at = ftyp.len() as u32 + 8;
        let table = [
            atom(b"stts", &words(&[0, 2, 2, 10_000, 1, 5_000])),
            atom(b"stsz", &words(&[0, 0, 3, 5, 8, 5])),
            atom(b"stsc", &words(&[0, 2, 1, 2, 1, 2, 1, 1])),
            atom(b"stco", &words(&[0, 2, at, at + 13])),
        ]
        .concat();
        let text = [atom(b"tkhd", &words(&[0, 0, 0, 2])), atom(b"mdia", &[atom(b"mdhd", &words(&[0, 0, 0, 1_000])), atom(b"minf", &atom(b"stbl", &table))].concat())].concat();
        let sound = [atom(b"tkhd", &words(&[0, 0, 0, 1])), atom(b"tref", &atom(b"chap", &words(&[2])))].concat();
        let whole = [ftyp, atom(b"mdat", &names), atom(b"moov", &[atom(b"trak", &sound), atom(b"trak", &text)].concat())].concat();
        assert_eq!(said(&inside(&mut Cursor::new(whole.clone()))), [(0, "One"), (10_000, "To"), (20_000, "End")]);
        for cut in 0..whole.len() {
            inside(&mut Cursor::new(&whole[..cut]));
        }
    }

    #[test]
    fn an_ogg_says_them_in_pairs() {
        let items = [("CHAPTER002NAME", "Two"), ("Chapter001", "00:00:00.000"), ("CHAPTER001NAME", "One"), ("CHAPTER002", "00:01:00.000"), ("CHAPTER002URL", "x"), ("CHAPTERS", "x")];
        assert_eq!(said(&tidy(comments(items.into_iter()))), [(0, "One"), (60_000, "Two")]);
    }

    #[tokio::test(flavor = "multi_thread")]
    async fn the_list_goes_first_then_the_file_then_the_notes_and_it_is_kept() {
        let _guard = mock::lock_and_reset();
        let notes = vec![Chapter { title: "A".into(), ..Chapter::default() }, Chapter { start_ms: 5, title: "B".into(), ..Chapter::default() }];
        tell("episode:x", Told { chapters: notes.clone(), list: "https://a.test/c.json".into() });
        mock::on_url("https://a.test/c.json", HttpResponse::ok(r#"{"version":"1.2","chapters":[{"startTime":0,"title":"One"},{"startTime":3,"toc":false,"title":"pic"},{"startTime":61.5,"title":"Two"}]}"#));
        assert_eq!(said(&of::<MockEnv>("episode:x", "nowhere").await), [(0, "One"), (61_500, "Two")]);
        tell("episode:x", Told::default());
        assert_eq!(of::<MockEnv>("episode:x", "nowhere").await.len(), 2, "kept");
        tell("episode:y", Told { chapters: notes.clone(), list: String::new() });
        assert_eq!(of::<MockEnv>("episode:y", "nowhere").await, notes);
        assert!(of::<MockEnv>("episode:z", "nowhere").await.is_empty());
    }
}
