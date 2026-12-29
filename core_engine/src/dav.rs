// core_engine/src/dav.rs
//
// One's music in a WebDAV folder (Nextcloud, a NAS, a Synology, rclone): listed with PROPFIND, its tags read by
// pieces, and played through the loopback server, which puts the password. A song is called by its path from the
// folder one gave, so a change of address, or of password, loses nothing.
//
// Nothing is fetched whole to be listed: a tag is in the first blocks of a file, or in the last.

use std::collections::{BTreeMap, HashMap};
use std::io::{Read, Seek, SeekFrom};
use std::sync::Arc;

use serde::{Deserialize, Serialize};

use crate::audio::tags::{self, Cover, LocalTags};
use crate::env::{Env, EnvError, HttpRequest, HttpResponse, Method};

/// Folders asked for, and songs read, at once: it is all waiting.
const AT_ONCE: usize = 8;
/// A folder that links to itself has no end.
const DEEPEST: usize = 24;
const LIST_WITHIN_MS: u64 = 60_000;
/// What is asked for at a time: a round trip costs more than the bytes.
const BLOCK: u64 = 128 * 1024;
/// A tag with its cover is seldom more; past it the song keeps its file name.
const MOST_READ: u64 = 24 * 1024 * 1024;
const ENDINGS: [&str; 8] = ["mp3", "m4a", "flac", "wav", "ogg", "opus", "webm", "aac"];
const ASKED: &str = r#"<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:getetag/></d:prop></d:propfind>"#;

/// The folder, as its owner gives it.
#[derive(Clone, Deserialize)]
pub struct Door {
    pub base: String,
    #[serde(default)]
    pub user: String,
    #[serde(default)]
    pub password: String,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Song {
    /// From the folder one gave, not encoded: `/Artist/a song.flac`.
    pub path: String,
    /// Changes when the file does.
    pub stamp: String,
    /// None when it is as it was known, or cannot be read.
    pub tags: Option<LocalTags>,
}

#[derive(Debug, PartialEq)]
struct Entry {
    path: String,
    folder: bool,
    size: u64,
    stamp: String,
}

impl Door {
    fn base(&self) -> &str {
        self.base.trim().trim_end_matches('/')
    }

    fn url(&self, path: &str) -> String {
        let coded: Vec<_> = path.split('/').map(urlencoding::encode).collect();
        format!("{}/{}", self.base(), coded.join("/").trim_start_matches('/'))
    }

    fn ask(&self, method: Method, path: &str) -> HttpRequest {
        let ask = HttpRequest::new(method, self.url(path));
        if self.user.is_empty() && self.password.is_empty() { ask } else { ask.basic_auth(&self.user, &self.password) }
    }

    /// What the server calls the folder one gave: its answers' addresses begin with it.
    fn root(&self) -> String {
        let after = self.base().split_once("://").map_or("", |(_, rest)| rest);
        decoded(after.find('/').map_or("", |at| &after[at..]))
    }
}

fn decoded(text: &str) -> String {
    String::from_utf8_lossy(&urlencoding::decode_binary(text.as_bytes())).into_owned()
}

fn refused(status: u16) -> EnvError {
    EnvError::Fetch(format!("HTTP {status}"))
}

async fn list<E: Env>(door: &Door, dir: &str) -> Result<Vec<Entry>, EnvError> {
    // A folder's own address ends in a slash: without it some answer with a redirection, which turns the question into a GET.
    let at = format!("{}/", dir.trim_end_matches('/'));
    let answer = E::fetch(
        door.ask(Method::Propfind, &at)
            .header("Depth", "1")
            .header("Content-Type", "application/xml; charset=utf-8")
            .timeout_ms(LIST_WITHIN_MS)
            .body_bytes(ASKED.into()),
    )
    .await?;
    if !answer.is_success() {
        return Err(refused(answer.status));
    }
    let mut entries = read(&String::from_utf8_lossy(&answer.body), &door.root()).map_err(EnvError::Serde)?;
    // The folder itself is the first of its own list.
    entries.retain(|e| e.path.trim_end_matches('/') != dir.trim_end_matches('/'));
    Ok(entries)
}

/// A `multistatus`: whatever prefix the server gives the names of `DAV:`.
fn read(xml: &str, root: &str) -> Result<Vec<Entry>, String> {
    use quick_xml::events::Event;
    let mut reader = quick_xml::Reader::from_str(xml);
    let mut entries = Vec::new();
    let (mut href, mut folder, mut size, mut modified, mut tag) = (String::new(), false, 0, String::new(), String::new());
    let mut inside = String::new();
    loop {
        match reader.read_event().map_err(|e| e.to_string())? {
            Event::Eof => break,
            Event::Start(e) => {
                inside = e.local_name().as_ref().to_ascii_lowercase();
                folder |= inside == "collection";
                if inside == "response" {
                    (href, folder, size, modified, tag) = (String::new(), false, 0, String::new(), String::new());
                }
            }
            Event::Empty(e) => folder |= e.local_name().as_ref().eq_ignore_ascii_case("collection"),
            Event::Text(t) => said(&inside, &t, &mut href, &mut size, &mut modified, &mut tag),
            // `&amp;` in a name comes apart from the text around it.
            Event::GeneralRef(r) => {
                let whole = quick_xml::escape::unescape(&format!("&{};", &*r)).map_err(|e| e.to_string())?.into_owned();
                said(&inside, &whole, &mut href, &mut size, &mut modified, &mut tag);
            }
            Event::End(e) => {
                if e.local_name().as_ref().eq_ignore_ascii_case("response") {
                    // Some answer with the whole address, some with its path only.
                    let path = href.split_once("://").map_or(href.as_str(), |(_, rest)| rest.find('/').map_or("", |at| &rest[at..]));
                    if let Some(path) = decoded(path.trim()).strip_prefix(root) {
                        let stamp = if tag.is_empty() { format!("{modified}/{size}") } else { tag.clone() };
                        entries.push(Entry { path: format!("/{}", path.trim_matches('/')), folder, size, stamp });
                    }
                }
                inside.clear();
            }
            _ => {}
        }
    }
    Ok(entries)
}

fn said(inside: &str, text: &str, href: &mut String, size: &mut u64, modified: &mut String, tag: &mut String) {
    match inside {
        "href" => href.push_str(text),
        "getcontentlength" => *size = text.trim().parse().unwrap_or(0),
        "getlastmodified" => modified.push_str(text.trim()),
        "getetag" => tag.push_str(text.trim()),
        _ => {}
    }
}

/// `f` of each of `items`, [`AT_ONCE`] of them at a time, in no order.
async fn side_by_side<T: Send + 'static, R: Send + 'static, F: std::future::Future<Output = R> + Send + 'static>(
    items: Vec<T>,
    f: impl Fn(T) -> F,
) -> Vec<R> {
    let mut left = items.into_iter();
    let mut going = tokio::task::JoinSet::new();
    let mut done = Vec::new();
    for item in left.by_ref().take(AT_ONCE) {
        going.spawn(f(item));
    }
    while let Some(one) = going.join_next().await {
        done.extend(one);
        if let Some(item) = left.next() {
            going.spawn(f(item));
        }
    }
    done
}

/// The songs under the folder, by path; the tags only of those not in `known` with the same stamp. A folder further
/// in that cannot be listed is left out; when the first cannot, that is the answer. Must be called from the runtime.
pub async fn scan<E: Env + 'static>(door: Door, excluded: Vec<String>, known: HashMap<String, String>) -> Result<Vec<Song>, EnvError> {
    let door = Arc::new(door);
    let mut found: BTreeMap<String, Entry> = BTreeMap::new();
    let mut level = list::<E>(&door, "").await?;
    for _ in 0..DEEPEST {
        let mut folders = Vec::new();
        for entry in level {
            let name = entry.path.rsplit('/').next().unwrap_or_default();
            if name.starts_with('.') || excluded.iter().any(|x| entry.path == *x || entry.path.starts_with(&format!("{}/", x.trim_end_matches('/')))) {
                continue;
            }
            if entry.folder {
                folders.push(entry.path);
            } else if name.rsplit_once('.').is_some_and(|(_, end)| ENDINGS.contains(&end.to_ascii_lowercase().as_str())) {
                found.insert(entry.path.clone(), entry);
            }
        }
        if folders.is_empty() {
            break;
        }
        level = side_by_side(folders, |dir| {
            let door = door.clone();
            async move { list::<E>(&door, &dir).await.unwrap_or_default() }
        })
        .await
        .into_iter()
        .flatten()
        .collect();
    }
    let (same, new): (Vec<Entry>, Vec<Entry>) = found.into_values().partition(|e| known.get(&e.path) == Some(&e.stamp));
    let mut songs: Vec<Song> = same.into_iter().map(|e| Song { path: e.path, stamp: e.stamp, tags: None }).collect();
    songs.extend(
        side_by_side(new, |entry| {
            let door = door.clone();
            async move {
                let mut pieces = Pieces::<E>::new(door, &entry.path, entry.size);
                let tags = tokio::task::spawn_blocking(move || tags::read_from(&mut pieces).ok()).await.ok().flatten();
                Song { path: entry.path, stamp: entry.stamp, tags: Some(tags.unwrap_or_default()) }
            }
        })
        .await,
    );
    songs.sort_by(|a, b| a.path.cmp(&b.path));
    Ok(songs)
}

/// Whether the folder can be read.
pub async fn look<E: Env>(door: &Door) -> Result<(), EnvError> {
    list::<E>(door, "").await.map(drop)
}

/// The cover inside the song at `path`. Must be called from the runtime.
pub async fn cover<E: Env + 'static>(door: Door, path: &str) -> Result<Option<Cover>, EnvError> {
    let mut pieces = Pieces::<E>::new(Arc::new(door), path, 0);
    tokio::task::spawn_blocking(move || tags::read_cover_from(&mut pieces))
        .await
        .map_err(|e| EnvError::Fetch(e.to_string()))?
        .map_err(EnvError::Fetch)
}

/// An address of this device's own server for the song at `path`; None while it is not running.
pub fn open<E: Env>(door: &Door, path: &str) -> Option<String> {
    let ask = door.ask(Method::Get, path);
    crate::server::register_upstream::<E>(ask.url, ask.headers, mime_of(path))
}

fn mime_of(path: &str) -> &'static str {
    match path.rsplit('.').next().unwrap_or_default().to_ascii_lowercase().as_str() {
        "mp3" => "audio/mpeg",
        "m4a" => "audio/mp4",
        "flac" => "audio/flac",
        "wav" => "audio/wav",
        "ogg" | "opus" => "audio/ogg",
        "webm" => "audio/webm",
        "aac" => "audio/aac",
        _ => "application/octet-stream",
    }
}

/// A song there as a file here, of which only the blocks somebody looks at are brought.
struct Pieces<E: Env> {
    door: Arc<Door>,
    path: String,
    /// 0 while it is not known.
    size: u64,
    at: u64,
    blocks: HashMap<u64, Vec<u8>>,
    brought: u64,
    /// The server gives no pieces: it all came at once.
    whole: Option<Vec<u8>>,
    env: std::marker::PhantomData<fn() -> E>,
}

impl<E: Env> Pieces<E> {
    fn new(door: Arc<Door>, path: &str, size: u64) -> Self {
        Self { door, path: path.into(), size, at: 0, blocks: HashMap::new(), brought: 0, whole: None, env: std::marker::PhantomData }
    }

    fn bring(&mut self, block: u64) -> std::io::Result<()> {
        if self.whole.is_some() || self.blocks.contains_key(&block) {
            return Ok(());
        }
        if self.brought > MOST_READ {
            return Err(std::io::Error::other("its tags are too far in"));
        }
        let from = block * BLOCK;
        let ask = self.door.ask(Method::Get, &self.path).header("Range", format!("bytes={from}-{}", from + BLOCK - 1)).timeout_ms(LIST_WITHIN_MS);
        let answer: HttpResponse = crate::get_runtime().block_on(E::fetch(ask)).map_err(std::io::Error::other)?;
        match answer.status {
            206 => {
                if let Some(all) = answer.header("Content-Range").and_then(|r| r.rsplit('/').next()?.trim().parse().ok()) {
                    self.size = all;
                }
                self.brought += answer.body.len() as u64;
                self.blocks.insert(block, answer.body);
            }
            200 => {
                self.size = answer.body.len() as u64;
                self.whole = Some(answer.body);
            }
            416 => drop(self.blocks.insert(block, Vec::new())),
            status => return Err(std::io::Error::other(format!("HTTP {status}"))),
        }
        Ok(())
    }
}

impl<E: Env> Read for Pieces<E> {
    fn read(&mut self, to: &mut [u8]) -> std::io::Result<usize> {
        if to.is_empty() || (self.size > 0 && self.at >= self.size) {
            return Ok(0);
        }
        let block = self.at / BLOCK;
        self.bring(block)?;
        let here = match &self.whole {
            Some(whole) => whole.get(self.at as usize..),
            None => self.blocks.get(&block).and_then(|b| b.get((self.at % BLOCK) as usize..)),
        }
        .unwrap_or_default();
        let n = here.len().min(to.len());
        to[..n].copy_from_slice(&here[..n]);
        self.at += n as u64;
        Ok(n)
    }
}

impl<E: Env> Seek for Pieces<E> {
    fn seek(&mut self, to: SeekFrom) -> std::io::Result<u64> {
        let at = match to {
            SeekFrom::Start(at) => Some(at),
            SeekFrom::Current(by) => self.at.checked_add_signed(by),
            SeekFrom::End(by) => {
                if self.size == 0 {
                    self.bring(0)?;
                }
                self.size.checked_add_signed(by)
            }
        };
        self.at = at.ok_or_else(|| std::io::Error::from(std::io::ErrorKind::InvalidInput))?;
        Ok(self.at)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::android::AndroidEnv;

    const NEXTCLOUD: &str = r#"<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:" xmlns:oc="http://owncloud.org/ns">
 <d:response><d:href>/remote.php/dav/files/me/M%C3%BAsica/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
 <d:response><d:href>/remote.php/dav/files/me/M%C3%BAsica/Sigur%20R%C3%B3s/</d:href><d:propstat><d:prop><d:resourcetype><d:collection></d:collection></d:resourcetype></d:prop></d:propstat></d:response>
 <d:response><d:href>/remote.php/dav/files/me/M%C3%BAsica/a%20%26%20b.mp3</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>1234</d:getcontentlength><d:getetag>&quot;abc&quot;</d:getetag></d:prop></d:propstat></d:response>
</d:multistatus>"#;

    #[test]
    fn a_folder_is_read_whatever_its_server() {
        let door = Door { base: "https://cloud.example/remote.php/dav/files/me/M%C3%BAsica/".into(), user: "me".into(), password: "x".into() };
        assert_eq!(door.root(), "/remote.php/dav/files/me/Música");
        assert_eq!(door.url("/a & b.mp3"), "https://cloud.example/remote.php/dav/files/me/M%C3%BAsica/a%20%26%20b.mp3");
        let entries = read(NEXTCLOUD, &door.root()).unwrap();
        assert_eq!(entries.len(), 3);
        assert_eq!((entries[1].path.as_str(), entries[1].folder), ("/Sigur Rós", true));
        assert_eq!(entries[2], Entry { path: "/a & b.mp3".into(), folder: false, size: 1234, stamp: "\"abc\"".into() });
        // Apache: upper case, whole addresses, no tag of the file.
        let apache = r#"<D:multistatus xmlns:D="DAV:"><D:response><D:href>http://nas/dav/x&amp;y.flac</D:href><D:propstat><D:prop><D:getlastmodified>Mon, 01</D:getlastmodified><D:getcontentlength>7</D:getcontentlength></D:prop></D:propstat></D:response></D:multistatus>"#;
        assert_eq!(read(apache, "/dav").unwrap(), [Entry { path: "/x&y.flac".into(), folder: false, size: 7, stamp: "Mon, 01/7".into() }]);
        assert!(read("<html>no", "/dav").is_err() || read("<html>no", "/dav").unwrap().is_empty());
    }

    /// A WebDAV server of two folders and a song, that wants a password; it counts the bytes it gives.
    fn nas(song: Vec<u8>, given: Arc<std::sync::atomic::AtomicUsize>) -> String {
        use std::io::{BufRead, BufReader, Write};
        let door = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let at = door.local_addr().unwrap();
        std::thread::spawn(move || {
            for stream in door.incoming() {
                let (mut stream, song, given) = (stream.unwrap(), song.clone(), given.clone());
                std::thread::spawn(move || {
                    let mut lines = BufReader::new(stream.try_clone().unwrap()).lines().map_while(Result::ok);
                    let first = lines.next().unwrap_or_default();
                    let heads: Vec<String> = lines.take_while(|l| !l.is_empty()).map(|l| l.to_ascii_lowercase()).collect();
                    let head = |name: &str| heads.iter().find_map(|h| h.strip_prefix(name)).map(str::trim);
                    let path = first.split(' ').nth(1).unwrap_or_default();
                    let mut say = |status: &str, more: &str, body: &[u8]| {
                        let _ = write!(stream, "HTTP/1.1 {status}\r\nContent-Length: {}\r\n{more}Connection: close\r\n\r\n", body.len());
                        let _ = stream.write_all(body);
                    };
                    let one = |href: &str, what: &str| format!("<d:response><d:href>{href}</d:href><d:propstat><d:prop>{what}</d:prop></d:propstat></d:response>");
                    let folder = "<d:resourcetype><d:collection/></d:resourcetype>";
                    let list = |inside: String| format!("<d:multistatus xmlns:d=\"DAV:\">{inside}</d:multistatus>").into_bytes();
                    match (first.split(' ').next().unwrap_or_default(), path) {
                        _ if head("authorization:").is_none() => say("401 Unauthorized", "", b""),
                        ("PROPFIND", "/dav/") => say("207 Multi-Status", "", &list(one("/dav/", folder) + &one("/dav/In%20here/", folder) + &one("/dav/.trash/", folder))),
                        ("PROPFIND", "/dav/In%20here/") => say("207 Multi-Status", "", &list(one("/dav/In%20here/", folder) + &one("/dav/In%20here/a%20song.wav", &format!("<d:getcontentlength>{}</d:getcontentlength><d:getetag>1</d:getetag>", song.len())) + &one("/dav/In%20here/notes.txt", ""))),
                        ("GET", "/dav/In%20here/a%20song.wav") => match head("range:").and_then(|r| r.strip_prefix("bytes=")?.split_once('-')) {
                            Some((from, to)) => {
                                let from: usize = from.parse().unwrap();
                                let to = to.parse().unwrap_or(song.len() - 1).min(song.len() - 1);
                                given.fetch_add(to + 1 - from, std::sync::atomic::Ordering::SeqCst);
                                say("206 Partial Content", &format!("Content-Range: bytes {from}-{to}/{}\r\n", song.len()), &song[from..=to]);
                            }
                            None => say("200 OK", "", &song),
                        },
                        _ => say("404 Not Found", "", b""),
                    }
                });
            }
        });
        format!("http://{at}/dav")
    }

    /// Ten seconds of silence, with its name at the end as a WAV has it.
    fn wav() -> Vec<u8> {
        let mut out = b"RIFF\0\0\0\0WAVEfmt \x10\0\0\0\x01\0\x01\0\x44\xac\0\0\x88\x58\x01\0\x02\0\x10\0data".to_vec();
        out.extend((882_000u32).to_le_bytes());
        out.resize(out.len() + 882_000, 0);
        let name = b"INFOINAM\x06\0\0\0Quiet\0IART\x06\0\0\0Nobody";
        out.extend(b"LIST");
        out.extend((name.len() as u32).to_le_bytes());
        out.extend(name);
        let all = (out.len() - 8) as u32;
        out[4..8].copy_from_slice(&all.to_le_bytes());
        out
    }

    #[test]
    fn songs_are_found_read_by_pieces_and_played_with_the_password() {
        let given = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let song = wav();
        let door = Door { base: nas(song.clone(), given.clone()), user: "me".into(), password: "secret".into() };
        let rt = crate::get_runtime();
        let scan = |door: &Door, excluded: &[&str], known| rt.block_on(scan::<AndroidEnv>(door.clone(), excluded.iter().map(|s| s.to_string()).collect(), known));
        let songs = scan(&door, &[], HashMap::new()).unwrap();
        assert_eq!(songs.len(), 1);
        assert_eq!(songs[0].path, "/In here/a song.wav");
        let tags = songs[0].tags.as_ref().unwrap();
        assert_eq!((tags.title.as_deref(), tags.artists.as_slice(), tags.duration_ms), (Some("Quiet"), &["Nobody".to_string()][..], 10_000));
        assert!(given.load(std::sync::atomic::Ordering::SeqCst) < song.len() / 2, "it brought the middle too");
        // The next time nothing of it is read again.
        let again = scan(&door, &[], HashMap::from([(songs[0].path.clone(), songs[0].stamp.clone())])).unwrap();
        assert_eq!(again[0].tags, None);
        assert!(scan(&door, &["/In here"], HashMap::new()).unwrap().is_empty());
        let stranger = Door { user: String::new(), password: String::new(), ..door.clone() };
        assert_eq!(scan(&stranger, &[], HashMap::new()).unwrap_err().to_string(), refused(401).to_string());

        rt.block_on(crate::server::start::<AndroidEnv>()).unwrap();
        let url = open::<AndroidEnv>(&door, "/In here/a song.wav").unwrap();
        assert!(url.starts_with("http://127.0.0.1:") && !url.contains("secret"));
        let piece = rt.block_on(AndroidEnv::fetch(HttpRequest::get(&url).header("Range", "bytes=0-3"))).unwrap();
        assert_eq!((piece.status, piece.body.as_slice(), piece.header("Content-Range")), (206, &b"RIFF"[..], Some(format!("bytes 0-3/{}", song.len()).as_str())));
        assert_eq!(rt.block_on(AndroidEnv::fetch(HttpRequest::get(&url))).unwrap().body, song);
    }
}
