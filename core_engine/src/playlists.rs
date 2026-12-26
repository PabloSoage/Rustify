// core_engine/src/playlists.rs
//
// Playlists from other places, as a list of songs: a Deezer or Apple Music link, a CSV as the
// exporters write it (Exportify, TuneMyMusic, Soundiiz and the like), an M3U, or lines of text. And
// a playlist as a CSV, which those read back. Finding each song is [`find`]'s, on YouTube Music: it
// needs no account.

use crate::env::{Env, EnvError, HttpRequest};
use crate::matcher::local::{normalise, same_song, Candidate};
use crate::search::fold;
use crate::youtube::models::YtmTrack;
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Song {
    pub title: String,
    pub artists: Vec<String>,
    pub album: String,
    pub duration_ms: u32,
    pub isrc: String,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct List {
    pub name: String,
    pub songs: Vec<Song>,
}

/// The most songs taken from one list: past this it is a library, and hours of searching.
const MOST: usize = 2_000;

/// The list in `text`, which is a link or the songs themselves.
pub async fn read<E: Env>(text: &str) -> Result<List, EnvError> {
    let text = text.trim().trim_start_matches('\u{feff}');
    let mut list = if text.starts_with("https://") && text.split_whitespace().count() == 1 {
        linked::<E>(text).await?
    } else {
        List { name: String::new(), songs: written(text) }
    };
    list.songs.retain(|s| !s.title.is_empty());
    list.songs.truncate(MOST);
    Ok(list)
}

// ---- Links ----------------------------------------------------------------------------------------

async fn linked<E: Env>(link: &str) -> Result<List, EnvError> {
    let url = url::Url::parse(link).map_err(|e| EnvError::Other(e.to_string()))?;
    match url.host_str().unwrap_or_default() {
        "deezer.com" | "www.deezer.com" => {
            let mut path = url.path_segments().into_iter().flatten().skip_while(|s| *s != "playlist" && *s != "album");
            let kind = path.next().unwrap_or_default();
            let id: String = path.next().unwrap_or_default().chars().take_while(char::is_ascii_digit).collect();
            if id.is_empty() {
                return Err(EnvError::Other("not a Deezer playlist or album".into()));
            }
            deezer::<E>(&format!("https://api.deezer.com/{kind}/{id}")).await
        }
        "music.apple.com" => {
            let page = get::<E>(url.as_str()).await?;
            apple(&page).ok_or_else(|| EnvError::Other("no songs in that Apple Music page".into()))
        }
        _ => Err(EnvError::Other("only Deezer and Apple Music links".into())),
    }
}

async fn get<E: Env>(url: &str) -> Result<String, EnvError> {
    let answer = E::fetch(HttpRequest::get(url).header("User-Agent", "Mozilla/5.0 (compatible; Rustify)").timeout_ms(20_000)).await?;
    if !answer.is_success() {
        return Err(EnvError::Other(format!("answered {}", answer.status)));
    }
    Ok(answer.text())
}

async fn deezer<E: Env>(address: &str) -> Result<List, EnvError> {
    let about: Value = serde_json::from_str(&get::<E>(address).await?)?;
    if let Some(message) = about["error"]["message"].as_str() {
        return Err(EnvError::Other(message.to_string()));
    }
    let mut list = List { name: text(&about["title"]), songs: Vec::new() };
    while list.songs.len() < MOST {
        let page: Value = serde_json::from_str(&get::<E>(&format!("{address}/tracks?limit=100&index={}", list.songs.len())).await?)?;
        let songs = page["data"].as_array().cloned().unwrap_or_default();
        list.songs.extend(songs.iter().map(|t| Song {
            title: text(&t["title"]),
            artists: vec![text(&t["artist"]["name"])],
            album: text(&t["album"]["title"]),
            duration_ms: t["duration"].as_u64().unwrap_or(0) as u32 * 1_000,
            isrc: text(&t["isrc"]),
        }));
        if songs.is_empty() || page["next"].is_null() {
            break;
        }
    }
    Ok(list)
}

/// The songs an Apple Music page was made from, which it carries as JSON.
fn apple(page: &str) -> Option<List> {
    let from = page.find("serialized-server-data")?;
    let json = &page[from..];
    let json = &json[json.find('>')? + 1..];
    let data: Value = serde_json::from_str(&json[..json.find("</script>")?]).ok()?;
    let mut songs = Vec::new();
    locked_up(&data, &mut songs);
    if songs.is_empty() {
        return None;
    }
    let name = page.split_once("property=\"og:title\"").and_then(|(_, r)| r.split_once("content=\"")).and_then(|(_, r)| r.split_once('"'));
    let name = name.map(|(n, _)| crate::feeds::podcasts::plain(n)).unwrap_or_default();
    Some(List { name: name.split(" on Apple").next().unwrap_or_default().trim().to_string(), songs })
}

fn locked_up(value: &Value, songs: &mut Vec<Song>) {
    match value {
        Value::Object(map) => {
            if map.get("id").and_then(Value::as_str).is_some_and(|id| id.starts_with("track-lockup")) {
                songs.push(Song {
                    title: text(&value["title"]),
                    artists: vec![text(&value["artistName"])],
                    duration_ms: value["duration"].as_u64().unwrap_or(0) as u32,
                    ..Default::default()
                });
                return;
            }
            map.values().for_each(|v| locked_up(v, songs));
        }
        Value::Array(all) => all.iter().for_each(|v| locked_up(v, songs)),
        _ => {}
    }
}

fn text(value: &Value) -> String {
    value.as_str().unwrap_or_default().trim().to_string()
}

// ---- Files and lines ---------------------------------------------------------------------------------

fn written(text: &str) -> Vec<Song> {
    if text.starts_with("#EXTM3U") || text.contains("#EXTINF:") {
        return text.lines().filter_map(|l| l.trim().strip_prefix("#EXTINF:")).filter_map(|l| {
            let (length, name) = l.split_once(',')?;
            let seconds = length.split_whitespace().next()?.parse::<f32>().unwrap_or(0.0).max(0.0);
            Some(Song { duration_ms: (seconds * 1_000.0) as u32, ..line(name) })
        }).collect();
    }
    table(text).unwrap_or_else(|| text.lines().map(str::trim).filter(|l| !l.is_empty()).map(line).collect())
}

/// `Artist - Title`, with a number before it or not.
fn line(line: &str) -> Song {
    let line = line.trim();
    let digits = line.chars().take_while(char::is_ascii_digit).count();
    let rest = line[digits..].strip_prefix(['.', ')']).filter(|_| digits > 0).unwrap_or(line).trim();
    for dash in [" - ", " – ", " — ", "\t"] {
        if let Some((artist, title)) = rest.split_once(dash) {
            return Song { title: title.trim().into(), artists: vec![artist.trim().into()], ..Default::default() };
        }
    }
    Song { title: rest.into(), ..Default::default() }
}

/// A CSV with a heading that names a title; `None` when this is not one.
fn table(text: &str) -> Option<Vec<Song>> {
    let first = text.lines().next()?;
    let by = [',', ';', '\t'].into_iter().max_by_key(|c| first.matches(*c).count())?;
    let mut rows = rows(text, by).into_iter();
    let heads: Vec<String> = rows.next()?.iter().map(|h| fold(h)).collect();
    let column = |names: &[&str]| names.iter().find_map(|n| heads.iter().position(|h| h == n));
    let title = column(&["track name", "title", "track", "song", "song name", "name", "titulo", "cancion", "titre"])?;
    let artist = column(&["artist name s", "artist names", "artist name", "artists", "artist", "artista", "artistas", "artiste"]);
    if heads.len() < 2 {
        return None;
    }
    let album = column(&["album name", "album"]);
    let isrc = column(&["isrc", "track isrc"]);
    let length = column(&["track duration ms", "duration ms", "durationms", "duration"]);
    Some(rows.map(|row| {
        let cell = |i: Option<usize>| i.and_then(|i| row.get(i)).map(|c| c.trim().to_string()).unwrap_or_default();
        Song {
            title: cell(Some(title)),
            // Exportify joins them with a comma or a semicolon; a band with a comma in its name still matches by its first half.
            artists: cell(artist).split([',', ';']).map(|a| a.trim().to_string()).filter(|a| !a.is_empty()).collect(),
            album: cell(album),
            duration_ms: length_of(&cell(length)),
            isrc: cell(isrc),
        }
    }).collect())
}

/// Milliseconds, seconds or `m:ss`.
fn length_of(cell: &str) -> u32 {
    if cell.contains(':') {
        return cell.split(':').fold(0u32, |sum, part| sum.saturating_mul(60).saturating_add(part.trim().parse().unwrap_or(0))).saturating_mul(1_000);
    }
    let n = cell.parse::<f64>().unwrap_or(0.0).clamp(0.0, 86_400_000.0) as u32;
    // Nothing lasts ten thousand seconds, nor ten.
    if n < 10_000 { n * 1_000 } else { n }
}

/// RFC 4180: a quoted cell may have the separator, a line break or a doubled quote inside.
fn rows(text: &str, by: char) -> Vec<Vec<String>> {
    let (mut rows, mut row, mut cell, mut quoted) = (Vec::new(), Vec::new(), String::new(), false);
    let mut chars = text.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '"' if quoted && chars.peek() == Some(&'"') => cell.extend(chars.next()),
            '"' if quoted || cell.is_empty() => quoted = !quoted,
            _ if quoted => cell.push(c),
            '\r' => {}
            '\n' => {
                row.push(std::mem::take(&mut cell));
                rows.push(std::mem::take(&mut row));
            }
            _ if c == by => row.push(std::mem::take(&mut cell)),
            _ => cell.push(c),
        }
    }
    if !cell.is_empty() || !row.is_empty() {
        row.push(cell);
        rows.push(row);
    }
    rows.retain(|r| r.iter().any(|c| !c.trim().is_empty()));
    rows
}

/// `songs` as a CSV other services' importers read.
pub fn csv(songs: &[Song]) -> String {
    let quote = |s: &str| {
        // A spreadsheet runs a cell that starts like a formula.
        let s = if s.starts_with(['=', '+', '@', '-']) { format!("'{s}") } else { s.to_string() };
        format!("\"{}\"", s.replace('"', "\"\""))
    };
    let mut out = String::from("Track Name,Artist Name(s),Album Name,Track Duration (ms),ISRC\r\n");
    for s in songs {
        out += &format!("{},{},{},{},{}\r\n", quote(&s.title), quote(&s.artists.join(", ")), quote(&s.album), s.duration_ms, quote(&s.isrc));
    }
    out
}

// ---- Finding them ------------------------------------------------------------------------------------

/// The song on YouTube Music, or `None` when nothing there is surely it.
pub async fn find(song: &Song) -> Option<YtmTrack> {
    let artist = song.artists.first().map(String::as_str).unwrap_or_default();
    choose(song, crate::youtube::ytmusic::ytm_songs(format!("{artist} {}", song.title).trim()).await)
}

fn choose(song: &Song, found: Vec<YtmTrack>) -> Option<YtmTrack> {
    let candidate = |title: &str, artists: Vec<String>, duration_ms: u32| Candidate { id: String::new(), name: title.into(), artists, isrc: String::new(), duration_ms };
    let theirs = |t: &YtmTrack| candidate(&t.title, t.artists.iter().map(|a| a.name.clone()).collect(), t.duration_sec * 1_000);
    // A line of text with no dash in it is all there is to go by: the first answer is the best guess.
    let Some(artist) = song.artists.first() else { return found.into_iter().next() };
    let ours = candidate(&song.title, song.artists.clone(), song.duration_ms);
    // By that very artist first: `Celtic Pink Floyd` is also a match for `Pink Floyd`.
    let named = |name: &str| fold(name).trim_start_matches("the ").to_string();
    let by_them = |t: &YtmTrack| t.artists.iter().any(|a| named(&a.name) == named(artist));
    if let Some(i) = found.iter().position(|t| by_them(t) && same_song(&ours, &theirs(t))) {
        return found.into_iter().nth(i);
    }
    // With no length to go by, `Song (Remastered 2011)` by them is `Song`, and `Song Two` is not. On
    // stage only when there is no other.
    if song.duration_ms == 0 {
        let wanted = normalise(&song.title);
        let edition = |t: &YtmTrack| by_them(t) && t.title.split(" - ").chain([t.title.as_str()]).any(|part| normalise(part.split(['(', '[']).next().unwrap_or_default()) == wanted);
        let live = |t: &YtmTrack| fold(&t.title).split(' ').any(|word| word == "live");
        if let Some(i) = (0..found.len()).filter(|&i| !wanted.is_empty() && edition(&found[i])).min_by_key(|&i| live(&found[i])) {
            return found.into_iter().nth(i);
        }
    }
    // Written the other way round, `Title - Artist`.
    let turned = candidate(artist, vec![song.title.clone()], song.duration_ms);
    if let Some(i) = found.iter().position(|t| same_song(&ours, &theirs(t))).or_else(|| found.iter().position(|t| same_song(&turned, &theirs(t)))) {
        return found.into_iter().nth(i);
    }
    // `Song` and `Song (Remastered 2011)`, by the same artist and as long: one name starts with the other.
    let name = normalise(&song.title);
    let longer = found.iter().position(|t| {
        let other = normalise(&t.title);
        let starts = |a: &str, b: &str| a.strip_prefix(b).is_some_and(|rest| rest.starts_with(' ')) && !b.is_empty();
        (starts(&name, &other) || starts(&other, &name))
            && song.duration_ms.abs_diff(t.duration_sec * 1_000) < 4_000
            && same_song(&candidate("x", song.artists.clone(), 0), &Candidate { name: "x".into(), duration_ms: 0, ..theirs(t) })
    });
    // Another edition of it, a few seconds longer or shorter, beats a hole in the list: the nearest.
    let apart = |t: &YtmTrack| song.duration_ms.abs_diff(t.duration_sec * 1_000);
    let edition = || {
        let same = |t: &YtmTrack| same_song(&Candidate { duration_ms: 0, ..ours.clone() }, &Candidate { duration_ms: 0, ..theirs(t) });
        (0..found.len()).filter(|&i| apart(&found[i]) < 15_000 && same(&found[i])).min_by_key(|&i| apart(&found[i]))
    };
    let i = longer.or_else(edition)?;
    found.into_iter().nth(i)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{lock_and_reset, on_prefix, MockEnv};
    use crate::env::HttpResponse;
    use crate::youtube::models::YtmArtistRef;

    fn song(title: &str, artist: &str) -> Song {
        Song { title: title.into(), artists: vec![artist.into()], ..Default::default() }
    }

    #[test]
    fn lines_with_and_without_numbers() {
        let songs = written("1. Queen - Bohemian Rhapsody\nLa Oreja de Van Gogh – Rosas\r\n\n99 Luftballons\n10) ABBA - Fernando - Live");
        assert_eq!(songs, [song("Bohemian Rhapsody", "Queen"), song("Rosas", "La Oreja de Van Gogh"), Song { title: "99 Luftballons".into(), ..Default::default() }, song("Fernando - Live", "ABBA")]);
    }

    #[test]
    fn an_exportify_table_and_a_semicolon_one() {
        let songs = written("\u{feff}".trim_start_matches('\u{feff}').to_string().as_str());
        assert!(songs.is_empty());
        let csv = "Track URI,Track Name,Album Name,Artist Name(s),Track Duration (ms),ISRC\r\nspotify:track:1,\"Hello, \"\"you\"\"\",25,\"Adele, Other\",295502,GBBKS1500214\r\n";
        assert_eq!(written(csv), [Song { title: "Hello, \"you\"".into(), artists: vec!["Adele".into(), "Other".into()], album: "25".into(), duration_ms: 295_502, isrc: "GBBKS1500214".into() }]);
        let csv = "Título;Artista;Duration\nRosas;La Oreja de Van Gogh;3:55\n";
        assert_eq!(written(csv), [Song { duration_ms: 235_000, ..song("Rosas", "La Oreja de Van Gogh") }]);
    }

    #[test]
    fn what_is_written_is_read_back() {
        let songs = vec![Song { title: "A \"b\", c".into(), artists: vec!["X".into(), "Y".into()], album: "Z\nZ".into(), duration_ms: 123_456, isrc: "I".into() }];
        assert_eq!(written(&csv(&songs)), songs);
        assert!(csv(&[song("=1+1", "x")]).contains("\"'=1+1\""));
    }

    #[test]
    fn an_m3u_by_its_names() {
        let songs = written("#EXTM3U\n#EXTINF:235,La Oreja de Van Gogh - Rosas\nC:\\m\\1.mp3\n");
        assert_eq!(songs, [Song { duration_ms: 235_000, ..song("Rosas", "La Oreja de Van Gogh") }]);
    }

    #[test]
    fn an_apple_page_by_what_it_carries() {
        let page = r#"<meta property="og:title" content="Today&#x2019;s Hits on Apple Music"><script type="application/json" id="serialized-server-data">{"data":[{"items":[{"id":"track-lockup - pl.1 - 2","title":"T","artistName":"A","duration":241562},{"id":"x","title":"not a song","artistName":"A"}]}]}</script>"#;
        let list = apple(page).unwrap();
        assert_eq!(list.songs, [Song { duration_ms: 241_562, ..song("T", "A") }]);
        assert!(list.name.ends_with("s Hits"), "{}", list.name);
    }

    #[tokio::test]
    async fn only_the_services_it_knows() {
        let _guard = lock_and_reset();
        assert!(read::<MockEnv>("https://169.254.169.254/latest").await.is_err());
        assert!(read::<MockEnv>("https://www.deezer.com/en/artist/12").await.is_err());
        on_prefix("https://api.deezer.com/playlist/12/tracks", HttpResponse::ok(r#"{"data":[{"title":"T","artist":{"name":"A"},"album":{"title":"B"},"duration":5,"isrc":"I"}]}"#));
        on_prefix("https://api.deezer.com/playlist/12", HttpResponse::ok(r#"{"title":"Mine"}"#));
        let list = read::<MockEnv>("https://www.deezer.com/es/playlist/12?utm=x").await.unwrap();
        assert_eq!((list.name.as_str(), list.songs.len()), ("Mine", 1));
    }

    #[test]
    fn the_right_one_of_what_is_found() {
        let track = |title: &str, artist: &str, seconds| YtmTrack { video_id: title.into(), title: title.into(), artists: vec![YtmArtistRef { name: artist.into(), ..Default::default() }], duration_sec: seconds, ..Default::default() };
        let found = || vec![track("Heroes (Cover)", "Someone", 210), track("Heroes (Remastered 2017)", "David Bowie", 371)];
        let asked = |s: Song, ms| choose(&Song { duration_ms: ms, ..s }, found()).map(|t| t.duration_sec);
        assert_eq!(asked(song("Heroes", "David Bowie"), 372_000), Some(371));
        assert_eq!(asked(song("Heroes", "David Bowie"), 200_000), None);
        let editions = vec![track("Sleigh Ride", "The Ventures", 215), track("Sleigh Ride", "The Ventures", 147), track("Sleigh Ride", "Others", 140)];
        assert_eq!(choose(&Song { duration_ms: 140_000, ..song("Sleigh Ride", "The Ventures") }, editions).map(|t| t.duration_sec), Some(147));
        assert_eq!(asked(song("David Bowie", "Heroes (Remastered 2017)"), 0), Some(371));
        // A line of text has no length.
        assert_eq!(asked(song("Heroes", "David Bowie"), 0), Some(371));
        let harvest = vec![track("Harvest", "A Tribute to Neil Young", 180), track("Harvest Moon", "Neil Young", 304), track("Harvest (Live)", "Neil Young", 200), track("Harvest (2009 Remaster)", "Neil Young", 190)];
        assert_eq!(choose(&song("Harvest", "Neil Young"), harvest).map(|t| t.duration_sec), Some(190));
    }

    #[tokio::test]
    #[ignore = "asks Deezer, Apple Music and YouTube Music"]
    async fn live() {
        use crate::env::android::AndroidEnv;
        for link in ["https://www.deezer.com/playlist/1313621735", "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb"] {
            let list = read::<AndroidEnv>(link).await.unwrap();
            println!("{} has {}", list.name, list.songs.len());
            let mut hits = 0;
            for song in &list.songs[..12] {
                let hit = find(song).await;
                hits += hit.is_some() as u32;
                println!("  {} / {:?} -> {:?}", song.title, song.artists, hit.map(|t| t.title));
            }
            println!("{hits} of 12");
        }
    }
}
