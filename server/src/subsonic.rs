// server/src/subsonic.rs
//
// `/rest/...`: the music this server was given (`--music-dir`, and what was downloaded) for any player that speaks Subsonic,
// with OpenSubsonic's additions that need nothing more. https://opensubsonic.netlify.app
//
// Off until it is turned on in Settings. Its users prove who they are with a password in every request, hashed with a salt of
// theirs, which asks of the server to know it as it is: so it has one of its own, made here, and never the account's.
// It reads the folders and writes nothing in them; stars, playlists and plays are in the server's own folder.

use std::collections::{BTreeMap, HashMap};
use std::hash::Hasher;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use axum::body::Bytes;
use axum::extract::{Path as Path_, Request, State};
use axum::http::{header, HeaderMap, Method, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::Json;
use base64::Engine;
use core_engine::audio::{embedded_lyrics, tags};
use core_engine::search::fold;
use md5::{Digest, Md5};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use tower::ServiceExt;
use tower_http::services::ServeFile;

use crate::App;

const VERSION: &str = "1.16.1";
/// The folders are gone through again when asked for something after this.
const STALE: Duration = Duration::from_secs(600);
const KINDS: [&str; 10] = ["mp3", "flac", "m4a", "m4b", "ogg", "opus", "wav", "aac", "aiff", "wv"];
const COVERS: [&str; 6] = ["cover.jpg", "folder.jpg", "front.jpg", "cover.png", "folder.png", "front.png"];

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
struct Song {
    path: PathBuf,
    modified: u64,
    size: u64,
    title: String,
    artist: String,
    album: String,
    album_artist: String,
    track: u32,
    disc: u32,
    year: u16,
    seconds: u64,
    isrc: String,
    has_cover: bool,
}

/// The same file has the same name for as long as it is where it is.
fn id_of(kind: char, what: &str) -> String {
    // FNV: what a standard hasher answers may change with the compiler, and these are kept by the players.
    struct Fnv(u64);
    impl Hasher for Fnv {
        fn finish(&self) -> u64 {
            self.0
        }
        fn write(&mut self, bytes: &[u8]) {
            for b in bytes {
                self.0 = (self.0 ^ u64::from(*b)).wrapping_mul(0x100_0000_01B3);
            }
        }
    }
    let mut h = Fnv(0xCBF2_9CE4_8422_2325);
    h.write(what.as_bytes());
    format!("{kind}{:016x}", h.finish())
}

impl Song {
    fn read(path: &Path, modified: u64, size: u64) -> Song {
        let name = path.file_stem().unwrap_or_default().to_string_lossy().into_owned();
        let tags = tags::read(&path.to_string_lossy()).unwrap_or_default();
        let artist = tags.artists.join(", ");
        let artist = if artist.is_empty() { "?".to_string() } else { artist };
        Song {
            path: path.to_path_buf(),
            modified,
            size,
            title: tags.title.unwrap_or(name),
            album: tags.album.unwrap_or_else(|| path.parent().and_then(Path::file_name).unwrap_or_default().to_string_lossy().into_owned()),
            album_artist: tags.album_artist.unwrap_or_else(|| tags.artists.first().cloned().unwrap_or_else(|| artist.clone())),
            artist,
            track: tags.track_number.unwrap_or(0),
            disc: tags.disc_number.unwrap_or(1),
            year: tags.year.unwrap_or(0),
            seconds: tags.duration_ms.div_ceil(1_000),
            isrc: tags.isrc.unwrap_or_default(),
            has_cover: tags.has_cover,
        }
    }

    fn id(&self) -> String {
        id_of('s', &self.path.to_string_lossy())
    }

    fn album_id(&self) -> String {
        id_of('a', &format!("{}\n{}", fold(&self.album_artist), fold(&self.album)))
    }

    fn artist_id(&self) -> String {
        id_of('r', &fold(&self.album_artist))
    }
}

/// What the folders hold, in order: by artist, album, disc and track.
#[derive(Default)]
struct Shelves {
    songs: Vec<Song>,
    by_id: HashMap<String, usize>,
    /// Each album's songs, and each artist's albums.
    albums: BTreeMap<String, Vec<usize>>,
    artists: BTreeMap<String, Vec<String>>,
}

impl Shelves {
    fn of(mut songs: Vec<Song>) -> Shelves {
        songs.sort_by_cached_key(|s| (fold(&s.album_artist), s.year, fold(&s.album), s.disc, s.track, fold(&s.title)));
        let mut shelves = Shelves::default();
        for (n, song) in songs.iter().enumerate() {
            shelves.by_id.insert(song.id(), n);
            let album = song.album_id();
            let songs = shelves.albums.entry(album.clone()).or_default();
            if songs.is_empty() {
                shelves.artists.entry(song.artist_id()).or_default().push(album);
            }
            songs.push(n);
        }
        shelves.songs = songs;
        shelves
    }

    /// A song, or the first of an album or an artist.
    fn first(&self, id: &str) -> Option<&Song> {
        let n = match id.chars().next()? {
            's' => *self.by_id.get(id)?,
            'a' => *self.albums.get(id)?.first()?,
            _ => *self.albums.get(self.artists.get(id)?.first()?)?.first()?,
        };
        self.songs.get(n)
    }
}

#[derive(Default, Clone, Serialize, Deserialize)]
#[serde(default)]
struct Playlist {
    name: String,
    songs: Vec<String>,
    changed: u64,
}

/// What its users do with the music, which is nobody else's to know.
#[derive(Default, Clone, Serialize, Deserialize)]
#[serde(default)]
struct Kept {
    on: bool,
    password: String,
    /// By id: when.
    starred: BTreeMap<String, u64>,
    playlists: BTreeMap<String, Playlist>,
    /// By song: how many times, and the last.
    plays: BTreeMap<String, (u32, u64)>,
    queue: Value,
}

pub struct Subsonic {
    kept_at: PathBuf,
    read_at: PathBuf,
    folders: Vec<PathBuf>,
    kept: Mutex<Kept>,
    shelves: RwLock<Arc<Shelves>>,
    /// When the folders were last gone through, and whether they are being now.
    looked: Mutex<(Option<Instant>, bool)>,
}

fn now() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

/// As the protocol writes a moment: `2026-12-29T03:04:05Z`.
fn moment(secs: u64) -> String {
    let (days, rest) = ((secs / 86_400) as i64, secs % 86_400);
    // Howard Hinnant's days-to-date.
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let (day, month) = (doy - (153 * mp + 2) / 5 + 1, if mp < 10 { mp + 3 } else { mp - 9 });
    let year = yoe + era * 400 + i64::from(month <= 2);
    format!("{year:04}-{month:02}-{day:02}T{:02}:{:02}:{:02}Z", rest / 3_600, rest / 60 % 60, rest % 60)
}

impl Subsonic {
    pub fn load(data: &Path, folders: Vec<PathBuf>) -> Subsonic {
        let read = |path: &Path| std::fs::read(path).ok();
        let (kept_at, read_at) = (data.join("subsonic.json"), data.join("subsonic-songs.json"));
        let songs: Vec<Song> = read(&read_at).and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        Subsonic {
            kept: Mutex::new(read(&kept_at).and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()),
            shelves: RwLock::new(Arc::new(Shelves::of(songs))),
            looked: Mutex::default(),
            kept_at,
            read_at,
            folders,
        }
    }

    fn kept<T>(&self, change: impl FnOnce(&mut Kept) -> T) -> T {
        let mut kept = self.kept.lock().unwrap_or_else(|e| e.into_inner());
        let out = change(&mut kept);
        let written = serde_json::to_string(&*kept).map_err(std::io::Error::other).and_then(|text| crate::auth::write_private(&self.kept_at, &text));
        if let Err(e) = written {
            tracing::warn!("what the Subsonic players keep could not be written: {e}");
        }
        out
    }

    fn known(&self) -> Kept {
        self.kept.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    fn shelves(&self) -> Arc<Shelves> {
        self.shelves.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    /// Goes through the folders; of the files that have not changed, what was read before is taken.
    fn look(&self) {
        let before = self.shelves();
        let read: HashMap<&Path, &Song> = before.songs.iter().map(|s| (s.path.as_path(), s)).collect();
        let mut files = Vec::new();
        let mut folders = self.folders.clone();
        while let Some(folder) = folders.pop() {
            for entry in std::fs::read_dir(&folder).into_iter().flatten().flatten() {
                let path = entry.path();
                // Not followed: a link may lead out of what is offered, or round in circles.
                let Ok(meta) = entry.metadata() else { continue };
                if meta.is_dir() {
                    folders.push(path);
                } else if meta.is_file() && path.extension().is_some_and(|e| KINDS.contains(&e.to_string_lossy().to_lowercase().as_str())) {
                    let modified = meta.modified().ok().and_then(|t| t.duration_since(UNIX_EPOCH).ok()).map_or(0, |d| d.as_secs());
                    files.push((path, modified, meta.len()));
                }
            }
        }
        let songs = core_engine::cores::each(&files, core_engine::cores::to_spare(), |(path, modified, size)| match read.get(path.as_path()) {
            Some(song) if (song.modified, song.size) == (*modified, *size) => (*song).clone(),
            _ => Song::read(path, *modified, *size),
        });
        if songs.len() != before.songs.len() || songs.iter().any(|s| read.get(s.path.as_path()) != Some(&s)) {
            if let Ok(text) = serde_json::to_vec(&songs) {
                let _ = std::fs::write(&self.read_at, text);
            }
            *self.shelves.write().unwrap_or_else(|e| e.into_inner()) = Arc::new(Shelves::of(songs));
        }
    }
}

/// Goes through the folders behind what is being answered, if it was long ago; the first time, before answering.
async fn freshen(app: &App, at_once: bool) {
    let first = {
        let mut looked = app.subsonic.looked.lock().unwrap_or_else(|e| e.into_inner());
        let stale = looked.0.is_none_or(|t| t.elapsed() > STALE);
        if looked.1 || !(stale || at_once) {
            return;
        }
        looked.1 = true;
        looked.0.is_none() && app.subsonic.shelves().songs.is_empty()
    };
    let whole = app.clone();
    let work = tokio::task::spawn_blocking(move || {
        whole.subsonic.look();
        *whole.subsonic.looked.lock().unwrap_or_else(|e| e.into_inner()) = (Some(Instant::now()), false);
    });
    if first {
        let _ = work.await;
    }
}

fn text<'a>(q: &'a [(String, String)], name: &str) -> &'a str {
    q.iter().find(|(k, _)| k == name).map_or("", |(_, v)| v)
}

fn number(q: &[(String, String)], name: &str, usual: usize) -> usize {
    text(q, name).parse().unwrap_or(usual)
}

fn every<'a>(q: &'a [(String, String)], name: &'a str) -> impl Iterator<Item = &'a String> {
    q.iter().filter(move |(k, _)| k == name).map(|(_, v)| v)
}

/// Whether who asks is who may: by a hash with a salt, by the password, or by it as a key.
fn admitted(q: &[(String, String)], user: Option<&str>, password: &str) -> bool {
    let same = |a: &str, b: &str| crate::auth::same(a.as_bytes(), b.as_bytes());
    if password.is_empty() {
        return false;
    }
    if !text(q, "apiKey").is_empty() {
        return same(text(q, "apiKey"), password);
    }
    if user.is_some_and(|user| !user.eq_ignore_ascii_case(text(q, "u"))) {
        return false;
    }
    if !text(q, "t").is_empty() {
        let hash: String = Md5::digest(format!("{password}{}", text(q, "s"))).iter().map(|b| format!("{b:02x}")).collect();
        return same(&text(q, "t").to_lowercase(), &hash);
    }
    match text(q, "p").strip_prefix("enc:") {
        Some(hex) => same(&hex.to_lowercase(), &password.bytes().map(|b| format!("{b:02x}")).collect::<String>()),
        None => same(text(q, "p"), password),
    }
}

/// The answer in the form that was asked for.
fn reply(q: &[(String, String)], body: Value) -> Response {
    let failed = body.get("error").is_some();
    let mut root = json!({
        "status": if failed { "failed" } else { "ok" }, "version": VERSION, "type": "rustify",
        "serverVersion": env!("CARGO_PKG_VERSION"), "openSubsonic": true,
    });
    if let (Some(root), Value::Object(body)) = (root.as_object_mut(), body) {
        root.extend(body);
    }
    if text(q, "f").starts_with("json") {
        return Json(json!({ "subsonic-response": root })).into_response();
    }
    if let Some(root) = root.as_object_mut() {
        root.insert("xmlns".into(), "http://subsonic.org/restapi".into());
    }
    let mut out = String::from("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
    xml("subsonic-response", &root, &mut out);
    ([(header::CONTENT_TYPE, "application/xml; charset=utf-8")], out).into_response()
}

fn escaped(text: &str, out: &mut String) {
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            // What XML has no way to write.
            c if c < ' ' && !matches!(c, '\n' | '\t') => {}
            c => out.push(c),
        }
    }
}

/// The same value as the protocol's XML: what is plain is an attribute, what is not an element, and `value` the text inside.
fn xml(name: &str, value: &Value, out: &mut String) {
    let plain = |v: &Value| match v {
        Value::String(s) => Some(s.clone()),
        Value::Bool(b) => Some(b.to_string()),
        Value::Number(n) => Some(n.to_string()),
        _ => None,
    };
    out.push('<');
    out.push_str(name);
    let empty = Map::new();
    let fields = value.as_object().unwrap_or(&empty);
    for (key, v) in fields.iter().filter(|(k, _)| *k != "value") {
        if let Some(v) = plain(v) {
            out.push_str(&format!(" {key}=\""));
            escaped(&v, out);
            out.push('"');
        }
    }
    out.push('>');
    if let Some(inside) = fields.get("value").and_then(plain).or_else(|| plain(value)) {
        escaped(&inside, out);
    }
    for (key, v) in fields {
        match v {
            Value::Array(all) => all.iter().for_each(|v| xml(key, v, out)),
            Value::Object(_) => xml(key, v, out),
            _ => {}
        }
    }
    out.push_str(&format!("</{name}>"));
}

fn problem(code: u8, message: &str) -> Value {
    json!({ "error": { "code": code, "message": message } })
}

struct View<'a> {
    shelves: &'a Shelves,
    kept: &'a Kept,
}

impl View<'_> {
    fn star(&self, value: &mut Value, id: &str) {
        if let Some(when) = self.kept.starred.get(id) {
            value["starred"] = moment(*when).into();
        }
    }

    fn song(&self, song: &Song) -> Value {
        let ending = song.path.extension().unwrap_or_default().to_string_lossy().to_lowercase();
        let id = song.id();
        let mut out = json!({
            "id": id, "parent": song.album_id(), "isDir": false, "title": song.title, "album": song.album, "artist": song.artist,
            "albumId": song.album_id(), "artistId": song.artist_id(), "coverArt": song.album_id(), "discNumber": song.disc,
            "duration": song.seconds, "size": song.size, "suffix": ending, "contentType": kind(&ending), "type": "music", "isVideo": false,
            "path": format!("{}/{}/{}.{ending}", song.album_artist, song.album, song.title), "created": moment(song.modified),
            "bitRate": (song.size * 8 / 1_000).checked_div(song.seconds).unwrap_or(0), "displayArtist": song.artist, "mediaType": "song",
        });
        if song.track > 0 {
            out["track"] = song.track.into();
        }
        if song.year > 0 {
            out["year"] = song.year.into();
        }
        if !song.isrc.is_empty() {
            out["isrc"] = json!([song.isrc]);
        }
        if let Some((times, last)) = self.kept.plays.get(&id) {
            out["playCount"] = (*times).into();
            out["played"] = moment(*last).into();
        }
        self.star(&mut out, &id);
        out
    }

    fn album(&self, id: &str, with_songs: bool) -> Option<Value> {
        let songs: Vec<&Song> = self.shelves.albums.get(id)?.iter().map(|n| &self.shelves.songs[*n]).collect();
        let first = songs.first()?;
        let mut out = json!({
            "id": id, "name": first.album, "title": first.album, "album": first.album, "artist": first.album_artist, "artistId": first.artist_id(),
            "parent": first.artist_id(), "isDir": true, "coverArt": id, "songCount": songs.len(), "duration": songs.iter().map(|s| s.seconds).sum::<u64>(),
            "created": moment(songs.iter().map(|s| s.modified).max().unwrap_or(0)), "displayArtist": first.album_artist,
            "playCount": self.plays(id).0,
        });
        if first.year > 0 {
            out["year"] = first.year.into();
        }
        self.star(&mut out, id);
        if with_songs {
            out["song"] = songs.iter().map(|s| self.song(s)).collect();
        }
        Some(out)
    }

    /// Of an album: its songs' plays in all, and the last.
    fn plays(&self, album: &str) -> (u32, u64) {
        let songs = self.shelves.albums.get(album).into_iter().flatten().map(|n| self.shelves.songs[*n].id());
        songs.filter_map(|id| self.kept.plays.get(&id)).fold((0, 0), |a, p| (a.0 + p.0, a.1.max(p.1)))
    }

    fn artist(&self, id: &str, with_albums: bool) -> Option<Value> {
        let albums = self.shelves.artists.get(id)?;
        let name = &self.shelves.first(id)?.album_artist;
        let mut out = json!({ "id": id, "name": name, "coverArt": id, "albumCount": albums.len() });
        self.star(&mut out, id);
        if with_albums {
            out["album"] = albums.iter().filter_map(|a| self.album(a, false)).collect();
        }
        Some(out)
    }

    /// The artists by their first letter.
    fn index(&self) -> Vec<Value> {
        let mut letters: BTreeMap<String, Vec<(String, Value)>> = BTreeMap::new();
        for id in self.shelves.artists.keys() {
            let Some(artist) = self.artist(id, false) else { continue };
            let name = fold(artist["name"].as_str().unwrap_or_default());
            let letter = name.chars().next().filter(|c| c.is_alphabetic()).map_or("#".to_string(), |c| c.to_uppercase().collect());
            letters.entry(letter).or_default().push((name, artist));
        }
        letters
            .into_iter()
            .map(|(letter, mut artists)| {
                artists.sort_by(|a, b| a.0.cmp(&b.0));
                json!({ "name": letter, "artist": artists.into_iter().map(|a| a.1).collect::<Vec<_>>() })
            })
            .collect()
    }

    fn albums(&self, q: &[(String, String)]) -> Vec<Value> {
        let shelves = self.shelves;
        let first = |id: &String| &shelves.songs[shelves.albums[id][0]];
        let mut ids: Vec<&String> = shelves.albums.keys().collect();
        match text(q, "type") {
            "newest" => ids.sort_by_key(|id| std::cmp::Reverse(shelves.albums[*id].iter().map(|n| shelves.songs[*n].modified).max())),
            "frequent" | "highest" => {
                ids.retain(|id| self.plays(id).0 > 0);
                ids.sort_by_key(|id| std::cmp::Reverse(self.plays(id).0));
            }
            "recent" => {
                ids.retain(|id| self.plays(id).1 > 0);
                ids.sort_by_key(|id| std::cmp::Reverse(self.plays(id).1));
            }
            "starred" => {
                ids.retain(|id| self.kept.starred.contains_key(*id));
                ids.sort_by_key(|id| std::cmp::Reverse(self.kept.starred[*id]));
            }
            "random" => ids.sort_by_key(|_| shaken()),
            "byYear" => {
                let (from, to) = (number(q, "fromYear", 0), number(q, "toYear", 9_999));
                ids.retain(|id| (from.min(to)..=from.max(to)).contains(&usize::from(first(id).year)));
                ids.sort_by_key(|id| first(id).year);
                if from > to {
                    ids.reverse();
                }
            }
            "byGenre" => ids.clear(),
            "alphabeticalByArtist" => ids.sort_by_cached_key(|id| (fold(&first(id).album_artist), fold(&first(id).album))),
            _ => ids.sort_by_cached_key(|id| fold(&first(id).album)),
        }
        ids.into_iter().skip(number(q, "offset", 0)).take(number(q, "size", 10).min(500)).filter_map(|id| self.album(id, false)).collect()
    }

    fn search(&self, q: &[(String, String)]) -> Value {
        // Some players ask for everything with two quotes.
        let words: Vec<String> = fold(text(q, "query").trim_matches('"')).split_whitespace().map(String::from).collect();
        let has = |what: String| {
            let what = fold(&what);
            words.iter().all(|w| what.contains(w.as_str()))
        };
        let page = |name: &str| (number(q, &format!("{name}Offset"), 0), number(q, &format!("{name}Count"), 20).min(500));
        let shelves = self.shelves;
        let (skip, take) = page("artist");
        let artists: Vec<Value> =
            shelves.artists.keys().filter(|id| shelves.first(id).is_some_and(|s| has(s.album_artist.clone()))).skip(skip).take(take).filter_map(|id| self.artist(id, false)).collect();
        let (skip, take) = page("album");
        let albums: Vec<Value> = shelves
            .albums
            .keys()
            .filter(|id| shelves.first(id).is_some_and(|s| has(format!("{} {}", s.album, s.album_artist))))
            .skip(skip)
            .take(take)
            .filter_map(|id| self.album(id, false))
            .collect();
        let (skip, take) = page("song");
        let songs: Vec<Value> =
            shelves.songs.iter().filter(|s| has(format!("{} {} {}", s.title, s.artist, s.album))).skip(skip).take(take).map(|s| self.song(s)).collect();
        json!({ "artist": artists, "album": albums, "song": songs })
    }

    fn starred(&self) -> Value {
        let of = |kind: char| self.kept.starred.keys().filter(move |id| id.starts_with(kind));
        json!({
            "artist": of('r').filter_map(|id| self.artist(id, false)).collect::<Vec<_>>(),
            "album": of('a').filter_map(|id| self.album(id, false)).collect::<Vec<_>>(),
            "song": of('s').filter_map(|id| self.shelves.first(id)).map(|s| self.song(s)).collect::<Vec<_>>(),
        })
    }

    fn playlist(&self, id: &str, list: &Playlist, user: &str, whole: bool) -> Value {
        let songs: Vec<&Song> = list.songs.iter().filter_map(|id| self.shelves.first(id)).collect();
        let mut out = json!({
            "id": id, "name": list.name, "owner": user, "public": false, "songCount": songs.len(),
            "duration": songs.iter().map(|s| s.seconds).sum::<u64>(), "created": moment(list.changed), "changed": moment(list.changed),
        });
        if let Some(first) = songs.first() {
            out["coverArt"] = first.album_id().into();
        }
        if whole {
            out["entry"] = songs.iter().map(|s| self.song(s)).collect();
        }
        out
    }

    fn some_songs(&self, q: &[(String, String)]) -> Vec<Value> {
        let (from, to) = (number(q, "fromYear", 0), number(q, "toYear", 9_999));
        let mut songs: Vec<&Song> = self.shelves.songs.iter().filter(|s| (from..=to).contains(&usize::from(s.year))).collect();
        songs.sort_by_cached_key(|_| shaken());
        songs.into_iter().take(number(q, "size", 10).min(500)).map(|s| self.song(s)).collect()
    }
}

fn shaken() -> u32 {
    let mut bytes = [0u8; 4];
    let _ = getrandom::getrandom(&mut bytes);
    u32::from_le_bytes(bytes)
}

fn kind(ending: &str) -> &'static str {
    match ending {
        "mp3" => "audio/mpeg",
        "flac" => "audio/flac",
        "m4a" | "m4b" => "audio/mp4",
        "aac" => "audio/aac",
        "wav" => "audio/wav",
        "aiff" => "audio/aiff",
        "wv" => "audio/x-wavpack",
        _ => "audio/ogg",
    }
}

/// `[mm:ss.xx]` lines as `[(ms, text)]`; nothing for words with no times.
fn timed(words: &str) -> Vec<(u64, String)> {
    let mut lines: Vec<(u64, String)> = Vec::new();
    for line in words.lines() {
        let mut rest = line.trim();
        let mut times = Vec::new();
        while let Some((stamp, after)) = rest.strip_prefix('[').and_then(|r| r.split_once(']')) {
            let ms = stamp.split_once(':').and_then(|(m, s)| Some(m.parse::<u64>().ok()? * 60_000 + (s.replace(',', ".").parse::<f64>().ok()?.max(0.0) * 1_000.0) as u64));
            let Some(ms) = ms else { break };
            times.push(ms);
            rest = after.trim_start();
        }
        lines.extend(times.into_iter().map(|ms| (ms, rest.to_string())));
    }
    lines.sort_by_key(|l| l.0);
    lines
}

fn lyrics(song: &Song) -> Option<Value> {
    let beside = std::fs::read_to_string(song.path.with_extension("lrc")).ok();
    let words = beside.or_else(|| embedded_lyrics::read(&song.path.to_string_lossy()).ok().flatten())?;
    let lines = timed(&words);
    let synced = !lines.is_empty();
    let line: Vec<Value> = if synced {
        lines.into_iter().map(|(ms, text)| json!({ "start": ms, "value": text })).collect()
    } else {
        words.lines().map(|text| json!({ "value": text })).collect()
    };
    Some(json!({ "displayArtist": song.artist, "displayTitle": song.title, "lang": "und", "offset": 0, "synced": synced, "line": line }))
}

/// The picture of a song's album: the one beside it, or the one inside a file.
fn cover(shelves: &Shelves, id: &str) -> Option<(String, Vec<u8>)> {
    let first = shelves.first(id)?;
    let folder = first.path.parent()?;
    for name in COVERS {
        if let Ok(bytes) = std::fs::read(folder.join(name)) {
            return Some((if name.ends_with("png") { "image/png" } else { "image/jpeg" }.to_string(), bytes));
        }
    }
    let of_album = shelves.albums.get(&first.album_id())?.iter().map(|n| &shelves.songs[*n]);
    let with = of_album.filter(|s| s.has_cover).min_by_key(|s| (s.path != first.path) as u8)?;
    let cover = tags::read_cover(&with.path.to_string_lossy()).ok().flatten()?;
    // Said to a browser too: nothing but a picture.
    let mime = Some(cover.mime_type).filter(|m| matches!(m.as_str(), "image/jpeg" | "image/png" | "image/webp" | "image/gif"))?;
    Some((mime, base64::engine::general_purpose::STANDARD.decode(cover.data).ok()?))
}

/// What needs only what is known: a method of the protocol, by its name.
fn answer(app: &App, method: &str, q: &[(String, String)], user: &str) -> Value {
    let shelves = app.subsonic.shelves();
    let kept = app.subsonic.known();
    let view = View { shelves: &shelves, kept: &kept };
    let id = text(q, "id");
    let gone = || problem(70, "not found");
    let one = |name: &str, value: Option<Value>| value.map_or_else(gone, |v| json!({ name: v }));
    match method {
        "ping" => json!({}),
        "getLicense" => json!({ "license": { "valid": true } }),
        "getOpenSubsonicExtensions" => json!({ "openSubsonicExtensions": [
            { "name": "songLyrics", "versions": [1] }, { "name": "formPost", "versions": [1] }, { "name": "apiKeyAuthentication", "versions": [1] },
        ] }),
        "getMusicFolders" => json!({ "musicFolders": { "musicFolder": [{ "id": 0, "name": "Music" }] } }),
        "getUser" => json!({ "user": {
            "username": user, "scrobblingEnabled": true, "adminRole": false, "settingsRole": false, "downloadRole": true, "uploadRole": false,
            "playlistRole": true, "coverArtRole": false, "commentRole": false, "podcastRole": false, "streamRole": true, "jukeboxRole": false,
            "shareRole": false, "folder": [0],
        } }),
        "getArtists" => json!({ "artists": { "ignoredArticles": "", "index": view.index() } }),
        "getIndexes" => json!({ "indexes": { "ignoredArticles": "", "lastModified": 0, "index": view.index() } }),
        "getArtist" => one("artist", view.artist(id, true)),
        "getAlbum" => one("album", view.album(id, true)),
        "getSong" => one("song", id.starts_with('s').then(|| shelves.first(id)).flatten().map(|s| view.song(s))),
        "getMusicDirectory" => match id.chars().next() {
            Some('a') => one("directory", view.album(id, true).map(|mut a| { a["child"] = a["song"].take(); a })),
            _ => one("directory", view.artist(id, true).map(|mut a| { a["child"] = a["album"].take(); a })),
        },
        "getAlbumList" => json!({ "albumList": { "album": view.albums(q) } }),
        "getAlbumList2" => json!({ "albumList2": { "album": view.albums(q) } }),
        "getRandomSongs" => json!({ "randomSongs": { "song": view.some_songs(q) } }),
        "search2" => json!({ "searchResult2": view.search(q) }),
        "search3" => json!({ "searchResult3": view.search(q) }),
        "getStarred" => json!({ "starred": view.starred() }),
        "getStarred2" => json!({ "starred2": view.starred() }),
        "star" | "unstar" => {
            let ids: Vec<String> = ["id", "albumId", "artistId"].iter().flat_map(|name| every(q, name)).filter(|id| shelves.first(id).is_some()).cloned().collect();
            app.subsonic.kept(|k| for id in ids {
                if method == "star" { k.starred.insert(id, now()); } else { k.starred.remove(&id); }
            });
            json!({})
        }
        "scrobble" => {
            if text(q, "submission") != "false" {
                let ids: Vec<String> = every(q, "id").filter(|id| shelves.by_id.contains_key(*id)).cloned().collect();
                app.subsonic.kept(|k| for id in ids {
                    let plays = k.plays.entry(id).or_default();
                    *plays = (plays.0.saturating_add(1), now());
                });
            }
            json!({})
        }
        "getPlaylists" => json!({ "playlists": { "playlist": kept.playlists.iter().map(|(id, p)| view.playlist(id, p, user, false)).collect::<Vec<_>>() } }),
        "getPlaylist" => one("playlist", kept.playlists.get(id).map(|p| view.playlist(id, p, user, true))),
        "createPlaylist" | "updatePlaylist" => {
            let mut at = text(q, "playlistId").to_string();
            if at.is_empty() {
                at = id_of('p', &format!("{} {} {}", text(q, "name"), now(), shaken()));
            } else if !kept.playlists.contains_key(&at) {
                return gone();
            }
            let known = |name: &'static str| every(q, name).filter(|id| shelves.by_id.contains_key(*id)).cloned().collect::<Vec<_>>();
            let out: Vec<usize> = every(q, "songIndexToRemove").filter_map(|n| n.parse().ok()).collect();
            let list = app.subsonic.kept(|k| {
                let list = k.playlists.entry(at.clone()).or_default();
                if !text(q, "name").is_empty() {
                    list.name = text(q, "name").chars().take(200).collect();
                }
                if method == "createPlaylist" {
                    list.songs = known("songId");
                } else {
                    let mut n = 0;
                    list.songs.retain(|_| { n += 1; !out.contains(&(n - 1)) });
                    list.songs.extend(known("songIdToAdd"));
                }
                list.changed = now();
                list.clone()
            });
            if method == "createPlaylist" { json!({ "playlist": view.playlist(&at, &list, user, true) }) } else { json!({}) }
        }
        "deletePlaylist" => match app.subsonic.kept(|k| k.playlists.remove(id)) {
            Some(_) => json!({}),
            None => gone(),
        },
        "savePlayQueue" => {
            let ids: Vec<&String> = every(q, "id").filter(|id| shelves.by_id.contains_key(*id)).take(5_000).collect();
            let queue = json!({ "ids": ids, "current": text(q, "current"), "position": number(q, "position", 0), "by": text(q, "c"), "at": now() });
            app.subsonic.kept(|k| k.queue = queue);
            json!({})
        }
        "getPlayQueue" => {
            let queue = &kept.queue;
            let Some(ids) = queue["ids"].as_array() else { return json!({}) };
            json!({ "playQueue": {
                "current": queue["current"], "position": queue["position"], "changedBy": queue["by"], "username": user, "changed": moment(queue["at"].as_u64().unwrap_or(0)),
                "entry": ids.iter().filter_map(|id| shelves.first(id.as_str()?)).map(|s| view.song(s)).collect::<Vec<_>>(),
            } })
        }
        "getLyricsBySongId" => json!({ "lyricsList": { "structuredLyrics": shelves.first(id).and_then(lyrics).into_iter().collect::<Vec<_>>() } }),
        "getLyrics" => {
            let (artist, title) = (fold(text(q, "artist")), fold(text(q, "title")));
            let song = shelves.songs.iter().find(|s| fold(&s.title) == title && fold(&s.artist).contains(&artist));
            let words = song.and_then(lyrics).map(|l| l["line"].as_array().into_iter().flatten().filter_map(|l| l["value"].as_str()).collect::<Vec<_>>().join("\n"));
            json!({ "lyrics": { "artist": text(q, "artist"), "title": text(q, "title"), "value": words.unwrap_or_default() } })
        }
        "getScanStatus" | "startScan" => {
            let scanning = app.subsonic.looked.lock().unwrap_or_else(|e| e.into_inner()).1;
            json!({ "scanStatus": { "scanning": scanning, "count": shelves.songs.len() } })
        }
        // Asked for by many a player, which goes on without them.
        "getGenres" => json!({ "genres": { "genre": [] } }),
        "getNowPlaying" => json!({ "nowPlaying": { "entry": [] } }),
        "getPodcasts" => json!({ "podcasts": { "channel": [] } }),
        "getNewestPodcasts" => json!({ "newestPodcasts": { "episode": [] } }),
        "getInternetRadioStations" => json!({ "internetRadioStations": { "internetRadioStation": [] } }),
        "getBookmarks" => json!({ "bookmarks": { "bookmark": [] } }),
        "getShares" => json!({ "shares": { "share": [] } }),
        "getSongsByGenre" => json!({ "songsByGenre": { "song": [] } }),
        "getTopSongs" => json!({ "topSongs": { "song": [] } }),
        "getSimilarSongs" => json!({ "similarSongs": { "song": [] } }),
        "getSimilarSongs2" => json!({ "similarSongs2": { "song": [] } }),
        "getArtistInfo" => json!({ "artistInfo": {} }),
        "getArtistInfo2" => json!({ "artistInfo2": {} }),
        "getAlbumInfo" | "getAlbumInfo2" => json!({ "albumInfo": {} }),
        _ => problem(0, "this server does not have that"),
    }
}

/// `/rest/{method}` and `/rest/{method}.view`, by `GET` or by a form.
pub async fn rest(State(app): State<App>, Path_(method): Path_<String>, request: Request) -> Response {
    let (parts, body) = request.into_parts();
    let mut q: Vec<(String, String)> = url::form_urlencoded::parse(parts.uri.query().unwrap_or("").as_bytes()).into_owned().collect();
    if parts.method == Method::POST {
        let Ok(body) = axum::body::to_bytes(body, 1024 * 1024).await else { return StatusCode::PAYLOAD_TOO_LARGE.into_response() };
        q.extend(url::form_urlencoded::parse(&body).into_owned());
    }
    let method = method.trim_end_matches(".view").to_string();
    let (on, password) = {
        let kept = app.subsonic.kept.lock().unwrap_or_else(|e| e.into_inner());
        (kept.on, kept.password.clone())
    };
    if !on {
        return StatusCode::NOT_FOUND.into_response();
    }
    let user = app.account.user();
    if method != "getOpenSubsonicExtensions" && !admitted(&q, user.as_deref(), &password) {
        tokio::time::sleep(Duration::from_millis(300)).await;
        return reply(&q, problem(40, "Wrong username or password"));
    }
    let user = user.unwrap_or_else(|| "rustify".into());
    freshen(&app, method == "startScan").await;
    let id = text(&q, "id").to_string();
    match method.as_str() {
        "stream" | "download" => {
            let path = app.subsonic.shelves().first(&id).filter(|_| id.starts_with('s')).map(|s| s.path.clone());
            let Some(path) = path else { return reply(&q, problem(70, "not found")) };
            let whole = Request::from_parts(parts, axum::body::Body::empty());
            let ending = path.extension().unwrap_or_default().to_string_lossy().to_lowercase();
            match ServeFile::new(path).oneshot(whole).await {
                Ok(answer) => ([(header::CONTENT_TYPE, kind(&ending))], answer).into_response(),
                Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
            }
        }
        "getCoverArt" => {
            let shelves = app.subsonic.shelves();
            match tokio::task::spawn_blocking(move || cover(&shelves, &id)).await.ok().flatten() {
                Some((mime, bytes)) => ([(header::CONTENT_TYPE, mime), (header::CACHE_CONTROL, "private, max-age=86400".into())], bytes).into_response(),
                None => StatusCode::NOT_FOUND.into_response(),
            }
        }
        _ => {
            let (asked, given) = (app.clone(), q.clone());
            match tokio::task::spawn_blocking(move || answer(&asked, &method, &given, &user)).await {
                Ok(body) => reply(&q, body),
                Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
            }
        }
    }
}

/// `POST /api/subsonic {on?, renew?}`, with a session: turns it on or off, makes it another password, and says how it is.
pub async fn set(State(app): State<App>, headers: HeaderMap, body: Bytes) -> Response {
    let asked: Value = serde_json::from_slice(&body).unwrap_or_default();
    if asked["on"].is_boolean() || asked["renew"] == true {
        let Ok(new) = crate::auth::random_text() else { return StatusCode::INTERNAL_SERVER_ERROR.into_response() };
        app.subsonic.kept(|k| {
            k.on = asked["on"].as_bool().unwrap_or(k.on);
            if k.password.is_empty() || asked["renew"] == true {
                k.password = new.chars().filter(char::is_ascii_alphanumeric).take(20).collect();
            }
        });
    }
    let kept = app.subsonic.known();
    Json(json!({
        "on": kept.on, "user": app.account.user().unwrap_or_else(|| "rustify".into()), "password": if kept.on { kept.password.as_str() } else { "" },
        "address": crate::party::reached_at(&headers, app.only_here), "songs": app.subsonic.shelves().songs.len(), "folders": app.subsonic.folders.len(),
    }))
    .into_response()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn asked(pairs: &[(&str, &str)]) -> Vec<(String, String)> {
        pairs.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect()
    }

    fn song(artist: &str, album: &str, title: &str, track: u32) -> Song {
        Song {
            path: PathBuf::from(format!("/m/{artist}/{album}/{title}.flac")),
            title: title.into(),
            artist: artist.into(),
            album: album.into(),
            album_artist: artist.into(),
            track,
            disc: 1,
            year: 1997,
            seconds: 100,
            size: 10_000_000,
            ..Default::default()
        }
    }

    #[test]
    fn only_who_knows_the_password_gets_in() {
        // The documentation's own example.
        let hashed = [("u", "Ana"), ("t", "26719a1196d2a940705a59634eb18eab"), ("s", "c19b2d")];
        assert!(admitted(&asked(&hashed), Some("ana"), "sesame"));
        assert!(!admitted(&asked(&hashed), Some("bea"), "sesame"));
        assert!(!admitted(&asked(&hashed), Some("ana"), "other"));
        assert!(admitted(&asked(&[("u", "ana"), ("p", "enc:736573616d65")]), Some("ana"), "sesame"));
        assert!(admitted(&asked(&[("apiKey", "sesame")]), Some("ana"), "sesame"));
        for nothing in [&[][..], &[("u", "ana")], &[("u", "ana"), ("p", "")], &[("apiKey", "")]] {
            assert!(!admitted(&asked(nothing), Some("ana"), "sesame"));
            assert!(!admitted(&asked(nothing), Some("ana"), ""), "with no password nobody does");
        }
    }

    #[test]
    fn the_shelves_are_in_order_and_searched_without_accents() {
        let shelves = Shelves::of(vec![song("Björk", "Homogenic", "Jóga", 2), song("Air", "Moon", "Sexy Boy", 1), song("Björk", "Homogenic", "Hunter", 1)]);
        let kept = Kept::default();
        let view = View { shelves: &shelves, kept: &kept };
        let album = view.album(&shelves.songs[1].album_id(), true).unwrap();
        assert_eq!(album["song"].as_array().unwrap().iter().map(|s| s["title"].as_str().unwrap()).collect::<Vec<_>>(), ["Hunter", "Jóga"]);
        let found = view.search(&asked(&[("query", "bjork jog")]));
        assert_eq!((found["song"].as_array().unwrap().len(), found["album"].as_array().unwrap().len()), (1, 0));
        assert_eq!(view.search(&asked(&[("query", "\"\"")]))["song"].as_array().unwrap().len(), 3);
        assert_eq!(view.index().iter().map(|l| l["name"].as_str().unwrap()).collect::<Vec<_>>(), ["A", "B"]);
        assert_eq!(view.albums(&asked(&[("type", "alphabeticalByName")]))[0]["name"], "Homogenic");
        assert!(view.albums(&asked(&[("type", "recent")])).is_empty());
    }

    #[test]
    fn the_same_answer_is_written_as_xml() {
        let mut out = String::new();
        xml("a", &json!({ "id": 1, "name": "R&B \"x\"", "line": [{ "start": 5, "value": "a<b" }, { "value": "" }], "no": null }), &mut out);
        assert_eq!(out, r#"<a id="1" name="R&amp;B &quot;x&quot;"><line start="5">a&lt;b</line><line></line></a>"#);
    }

    #[test]
    fn lyrics_with_times_and_dates() {
        assert_eq!(timed("[ti:x]\n[00:02.50][01:00]b\n[00:01,5] a"), [(1_500, "a".into()), (2_500, "b".into()), (60_000, "b".into())]);
        assert!(timed("just words").is_empty());
        assert_eq!(moment(0), "1970-01-01T00:00:00Z");
        assert_eq!(moment(1_798_513_445), "2026-12-29T03:04:05Z");
    }
}
