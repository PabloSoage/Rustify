// core_engine/src/collection.rs
//
//! What somebody has on a shelf, from the list Discogs lets them download, and where each record is turned over. And
//! what a band plays lately on stage, from setlist.fm.

use std::collections::HashMap;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::env::{Env, EnvError, HttpRequest};
use crate::search::fold;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Record {
    pub release_id: u64,
    pub artist: String,
    pub title: String,
    pub format: String,
    pub year: u16,
    pub rating: u8,
    pub folder: String,
}

/// The rows of a CSV, quotes and line breaks inside them and all.
pub fn csv(text: &str) -> Vec<Vec<String>> {
    let (mut rows, mut row, mut cell) = (Vec::new(), Vec::new(), String::new());
    let mut quoted = false;
    let mut chars = text.trim_start_matches('\u{feff}').chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '"' if quoted && chars.peek() == Some(&'"') => {
                chars.next();
                cell.push('"');
            }
            '"' => quoted = !quoted,
            ',' if !quoted => row.push(std::mem::take(&mut cell)),
            '\r' if !quoted => {}
            '\n' if !quoted => {
                row.push(std::mem::take(&mut cell));
                rows.push(std::mem::take(&mut row));
            }
            c => cell.push(c),
        }
    }
    if !cell.is_empty() || !row.is_empty() {
        row.push(cell);
        rows.push(row);
    }
    rows.retain(|r| r.iter().any(|c| !c.trim().is_empty()));
    rows
}

/// The export of a collection (or of a list of wants): its columns are found by name, for Discogs adds some.
pub fn records(text: &str) -> Vec<Record> {
    let mut rows = csv(text).into_iter();
    let head: HashMap<String, usize> = rows.next().unwrap_or_default().iter().enumerate().map(|(i, n)| (n.trim().to_lowercase(), i)).collect();
    if !head.contains_key("artist") || !head.contains_key("title") {
        return Vec::new();
    }
    rows.filter_map(|row| {
        let cell = |name: &str| head.get(name).and_then(|i| row.get(*i)).map(|s| s.trim().to_string()).unwrap_or_default();
        let record = Record {
            release_id: cell("release_id").parse().unwrap_or(0),
            // "Nirvana (2)" is the second Nirvana of theirs, and "Beatles, The" is said the other way round.
            artist: plain_artist(&cell("artist")),
            title: cell("title"),
            format: cell("format"),
            year: cell("released").get(..4).and_then(|y| y.parse().ok()).unwrap_or(0),
            rating: cell("rating").parse().unwrap_or(0),
            folder: cell("collectionfolder"),
        };
        (!record.title.is_empty()).then_some(record)
    })
    .collect()
}

fn plain_artist(name: &str) -> String {
    let mut name = name.trim();
    if let Some((before, n)) = name.strip_suffix(')').and_then(|s| s.rsplit_once(" (")) {
        if !n.is_empty() && n.chars().all(|c| c.is_ascii_digit()) {
            name = before;
        }
    }
    match name.strip_suffix(", The") {
        Some(rest) => format!("The {rest}"),
        None => name.to_string(),
    }
}

/// How many songs each side has, in order: `[5, 4]`. Empty for what is not turned over.
pub fn sides(release: &Value) -> Vec<u32> {
    let mut out: Vec<(char, u32)> = Vec::new();
    for track in release["tracklist"].as_array().into_iter().flatten() {
        if track["type_"].as_str().is_some_and(|t| t != "track") {
            continue;
        }
        // "A1", "B", "C2a"; a CD's are numbers.
        let Some(side) = track["position"].as_str().and_then(|p| p.trim().chars().next()).filter(char::is_ascii_alphabetic) else { return Vec::new() };
        match out.last_mut() {
            Some((last, n)) if last.eq_ignore_ascii_case(&side) => *n += 1,
            _ => out.push((side, 1)),
        }
    }
    if out.len() < 2 { Vec::new() } else { out.into_iter().map(|(_, n)| n).collect() }
}

pub async fn sides_of<E: Env>(release_id: u64) -> Result<Vec<u32>, EnvError> {
    let request = HttpRequest::get(format!("https://api.discogs.com/releases/{release_id}")).header("User-Agent", "Rustify/6 +https://github.com/PabloSoage/Rustify");
    let answer = E::fetch(request.timeout_ms(20_000)).await?;
    if !answer.is_success() {
        return Err(EnvError::Other(format!("Discogs answered {}", answer.status)));
    }
    Ok(sides(&answer.json()?))
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Usual {
    /// Of how many concerts.
    pub concerts: u32,
    /// Most played first; those as many times, in the order of the night.
    pub songs: Vec<UsualSong>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UsualSong {
    pub title: String,
    pub times: u32,
}

/// What `artist` played in the last concerts anybody wrote down. `key` is one's own, free, of setlist.fm.
pub async fn usual<E: Env>(artist: &str, key: &str) -> Result<Usual, EnvError> {
    let url = format!("https://api.setlist.fm/rest/1.0/search/setlists?artistName={}&p=1", urlencoding::encode(artist));
    let request = HttpRequest::get(url).header("x-api-key", key).header("Accept", "application/json").timeout_ms(20_000);
    let answer = E::fetch(request).await?;
    match answer.status {
        404 => Ok(Usual::default()),
        s if (200..300).contains(&s) => Ok(usual_of(&answer.json()?, artist)),
        s => Err(EnvError::Other(format!("setlist.fm answered {s}"))),
    }
}

fn usual_of(answer: &Value, artist: &str) -> Usual {
    let mut songs: Vec<(String, UsualSong, usize)> = Vec::new();
    let mut concerts = 0;
    for night in answer["setlist"].as_array().into_iter().flatten() {
        if fold(night["artist"]["name"].as_str().unwrap_or_default()) != fold(artist) {
            continue;
        }
        let played: Vec<&str> = night["sets"]["set"].as_array().into_iter().flatten().flat_map(|s| s["song"].as_array().into_iter().flatten())
            // What sounds from a tape before they come out is not theirs.
            .filter(|s| s["tape"] != true)
            .filter_map(|s| s["name"].as_str().filter(|n| !n.is_empty()))
            .collect();
        if played.is_empty() {
            continue;
        }
        concerts += 1;
        for (place, title) in played.into_iter().enumerate() {
            let key = fold(title);
            match songs.iter_mut().find(|s| s.0 == key) {
                Some(song) => {
                    song.1.times += 1;
                    song.2 += place;
                }
                None => songs.push((key, UsualSong { title: title.into(), times: 1 }, place)),
            }
        }
    }
    songs.sort_by_key(|(_, s, place)| (std::cmp::Reverse(s.times), place / s.times as usize));
    Usual { concerts, songs: songs.into_iter().map(|s| s.1).collect() }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_collection_is_read_whatever_is_in_its_cells() {
        let text = "\u{feff}Catalog#,Artist,Title,Label,Format,Rating,Released,release_id,CollectionFolder\r\n\
            X,\"Beatles, The\",\"\"\"Abbey\"\" Road, again\",Apple,\"LP, Album\",5,1969,123,Shelf\r\nY,Nirvana (2),Bleach,SubPop,LP,,1989-06-15,9,\r\n\r\n";
        let all = records(text);
        assert_eq!(all.len(), 2);
        assert_eq!((all[0].artist.as_str(), all[0].title.as_str(), all[0].year, all[0].rating, all[0].release_id), ("The Beatles", "\"Abbey\" Road, again", 1969, 5, 123));
        assert_eq!((all[1].artist.as_str(), all[1].year), ("Nirvana", 1989));
        assert!(records("a,b\n1,2").is_empty());
    }

    #[test]
    fn a_record_has_sides_and_a_cd_has_not() {
        let of = |p: &[&str]| sides(&serde_json::json!({"tracklist": p.iter().map(|p| serde_json::json!({"position": p, "type_": "track"})).collect::<Vec<_>>()}));
        assert_eq!(of(&["A1", "A2", "B1", "B2", "B3", "C", "D"]), [2, 3, 1, 1]);
        assert!(of(&["1", "2", "3"]).is_empty());
        assert!(of(&["A1", "A2"]).is_empty());
    }

    #[test]
    fn what_they_play_every_night_goes_first() {
        let night = |songs: &[&str]| serde_json::json!({"artist": {"name": "Muse"}, "sets": {"set": [{"song": songs.iter().map(|s| serde_json::json!({"name": s})).collect::<Vec<_>>()}]}});
        let answer = serde_json::json!({"setlist": [night(&["Intro", "Hysteria", "Starlight"]), night(&["Hysteria", "Starlight", "Uprising"]), night(&[]),
            {"artist": {"name": "Muse Tribute"}, "sets": {"set": [{"song": [{"name": "Other"}]}]}}]});
        let usual = usual_of(&answer, "muse");
        assert_eq!(usual.concerts, 2);
        assert_eq!(usual.songs.iter().map(|s| (s.title.as_str(), s.times)).collect::<Vec<_>>(), [("Hysteria", 2), ("Starlight", 2), ("Intro", 1), ("Uprising", 1)]);
    }
}
