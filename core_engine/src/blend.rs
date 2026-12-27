// core_engine/src/blend.rs
//
// Two people's tastes, mixed. Each passes the other a text (a "taste") with what they have been playing; whoever has both
// gets how alike they are and a playlist with something of each. There is no server and no account: the text goes
// through whatever they talk on.
//
// The text comes from somebody else, so nothing in it is believed: its size, how much there is of each thing, and that
// a song's id is one that can be played here. A song on one's own disk is left out, for only they can play it.

use crate::metrics::Event;
use crate::search::fold;
use crate::types::id::TrackId;
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::io::{Read, Write};

/// What the text starts with, to be found inside a message.
const MARK: &str = "rustify-taste-1:";
const MOST_SONGS: usize = 30;
const MOST_ARTISTS: usize = 40;
const MOST_BYTES: u64 = 64 * 1024;
const MOST_NAME: usize = 120;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Taste {
    #[serde(rename = "n")]
    pub name: String,
    /// Id, title, artist and seconds, the most played first.
    #[serde(rename = "s")]
    pub songs: Vec<(String, String, String, u32)>,
    /// Name and plays, the most played first.
    #[serde(rename = "a")]
    pub artists: Vec<(String, u32)>,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BlendSong {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub duration_ms: i64,
    pub mine: bool,
    pub theirs: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Blend {
    pub name: String,
    /// How alike, 0 to 100.
    pub alike: u8,
    /// Artists both play, the ones that weigh most in the two first.
    pub artists: Vec<String>,
    pub songs: Vec<BlendSong>,
}

/// `events` are plays; the songs and the artists are counted from the ones that lasted.
pub fn taste(name: &str, events: &[Event]) -> Taste {
    let mut songs: HashMap<(String, String), (u32, &Event)> = HashMap::new();
    let mut artists: HashMap<String, (u32, &str)> = HashMap::new();
    for e in events.iter().filter(|e| e.counted) {
        let Some(artist) = e.artist_names.first().filter(|a| !a.trim().is_empty()) else { continue };
        artists.entry(fold(artist)).or_insert((0, artist)).0 += 1;
        if playable(&e.track_id) {
            songs.entry((fold(&e.track_name), fold(artist))).or_insert((0, e)).0 += 1;
        }
    }
    let mut songs: Vec<(u32, &Event)> = songs.into_values().collect();
    songs.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.track_id.cmp(&b.1.track_id)));
    let mut artists: Vec<(u32, &str)> = artists.into_values().collect();
    artists.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(b.1)));
    Taste {
        name: name.trim().chars().take(MOST_NAME).collect(),
        songs: songs
            .into_iter()
            .take(MOST_SONGS)
            .map(|(_, e)| (e.track_id.clone(), e.track_name.clone(), e.artist_names[0].clone(), (e.duration_ms / 1000).max(0) as u32))
            .collect(),
        artists: artists.into_iter().take(MOST_ARTISTS).map(|(n, a)| (a.to_string(), n)).collect(),
    }
}

fn playable(id: &str) -> bool {
    let made_of = |s: &str, len: usize| s.len() == len && s.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'));
    match id.parse::<TrackId>() {
        Ok(TrackId::Spotify(id)) => made_of(&id, 22),
        Ok(TrackId::Ytm(id)) => made_of(&id, 11),
        _ => false,
    }
}

pub fn write(taste: &Taste) -> String {
    let json = serde_json::to_vec(taste).expect("plain data");
    let mut z = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::best());
    z.write_all(&json).expect("writing to a Vec cannot fail");
    format!("{MARK}{}", URL_SAFE_NO_PAD.encode(z.finish().expect("writing to a Vec cannot fail")))
}

/// The taste in `text`, wherever in it. `None` for anything that is not one.
pub fn read(text: &str) -> Option<Taste> {
    let from = text.find(MARK)? + MARK.len();
    let code: String = text[from..].chars().take_while(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_')).collect();
    let mut json = Vec::new();
    flate2::read::DeflateDecoder::new(URL_SAFE_NO_PAD.decode(code).ok()?.as_slice()).take(MOST_BYTES + 1).read_to_end(&mut json).ok()?;
    if json.len() as u64 > MOST_BYTES {
        return None;
    }
    let mut taste: Taste = serde_json::from_slice(&json).ok()?;
    let short = |s: &mut String| *s = s.chars().filter(|c| !c.is_control()).take(MOST_NAME).collect();
    short(&mut taste.name);
    taste.songs.retain(|s| playable(&s.0) && !s.1.trim().is_empty());
    taste.songs.truncate(MOST_SONGS);
    taste.artists.truncate(MOST_ARTISTS);
    taste.songs.iter_mut().for_each(|s| {
        short(&mut s.1);
        short(&mut s.2);
    });
    taste.artists.iter_mut().for_each(|a| short(&mut a.0));
    (!taste.songs.is_empty()).then_some(taste)
}

/// What each artist weighs in a taste, 0–1. By the root of the plays, or whoever plays one record all day is like
/// nobody.
fn weights(taste: &Taste) -> HashMap<String, f32> {
    let all: f32 = taste.artists.iter().map(|a| a.1 as f32).sum::<f32>().max(1.0);
    taste.artists.iter().map(|a| (fold(&a.0), (a.1 as f32 / all).sqrt())).collect()
}

pub fn blend(mine: &Taste, theirs: &Taste) -> Blend {
    let (my, their) = (weights(mine), weights(theirs));
    let norm = |w: &HashMap<String, f32>| w.values().map(|x| x * x).sum::<f32>().sqrt().max(1e-6);
    let both: f32 = my.iter().filter_map(|(a, x)| their.get(a).map(|y| x * y)).sum::<f32>() / (norm(&my) * norm(&their));
    let mut shared: Vec<(f32, &String)> =
        mine.artists.iter().filter_map(|(name, _)| their.get(&fold(name)).map(|y| (y * my[&fold(name)], name))).collect();
    shared.sort_by(|a, b| b.0.total_cmp(&a.0));

    let song_key = |s: &(String, String, String, u32)| (fold(&s.1), fold(&s.2));
    let mine_has: HashSet<_> = mine.songs.iter().map(song_key).collect();
    let theirs_has: HashSet<_> = theirs.songs.iter().map(song_key).collect();
    // Of each one's songs, first the ones by somebody the other plays; what is played most first among equals.
    let by_liking = |songs: &[(String, String, String, u32)], other: &HashMap<String, f32>| {
        let mut songs = songs.to_vec();
        songs.sort_by(|a, b| {
            let of = |s: &(String, String, String, u32)| other.get(&fold(&s.2)).copied().unwrap_or(0.0);
            of(b).total_cmp(&of(a))
        });
        songs
    };
    let (ours, yours) = (by_liking(&mine.songs, &their), by_liking(&theirs.songs, &my));
    let mut order = ours.iter().filter(|s| theirs_has.contains(&song_key(s))).collect::<Vec<_>>();
    for i in 0..ours.len().max(yours.len()) {
        order.extend(yours.get(i));
        order.extend(ours.get(i));
    }
    let mut had = HashSet::new();
    Blend {
        name: theirs.name.clone(),
        // Two people hardly ever share more than a few artists, so what is measured is small: its root reads as people do.
        alike: (both.clamp(0.0, 1.0).sqrt() * 100.0).round() as u8,
        artists: shared.into_iter().take(8).map(|(_, a)| a.clone()).collect(),
        songs: order
            .into_iter()
            .filter(|s| had.insert(song_key(s)))
            .map(|s| BlendSong {
                track_id: s.0.clone(),
                title: s.1.clone(),
                artist: s.2.clone(),
                duration_ms: i64::from(s.3) * 1000,
                mine: mine_has.contains(&song_key(s)),
                theirs: theirs_has.contains(&song_key(s)),
            })
            .collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn play(id: &str, title: &str, artist: &str) -> Event {
        Event {
            track_id: id.into(),
            track_name: title.into(),
            artist_names: vec![artist.into()],
            duration_ms: 200_000,
            counted: true,
            ..Event::default()
        }
    }

    fn plays(songs: &[(&str, &str, &str, usize)]) -> Vec<Event> {
        songs.iter().flat_map(|(id, t, a, n)| std::iter::repeat_n(play(id, t, a), *n)).collect()
    }

    #[test]
    fn a_taste_travels_in_a_message_and_leaves_own_files_behind() {
        let mine = taste("Ana", &plays(&[("ytm:aaaaaaaaaaa", "One", "Björk", 5), ("local:content://x", "Demo", "Me", 9)]));
        assert_eq!(mine.songs.len(), 1, "only what the other can play");
        assert_eq!(mine.artists[0], ("Me".to_string(), 9));
        let message = format!("look: {} !!", write(&mine));
        assert_eq!(read(&message), Some(mine));
        for not_one in ["", "hello", "rustify-taste-1:", "rustify-taste-1:%%%", "rustify-taste-1:AAAA"] {
            assert_eq!(read(not_one), None, "{not_one}");
        }
    }

    #[test]
    fn what_a_stranger_sends_is_cut_to_size() {
        let mut long = Taste { name: "x".repeat(5_000), ..Taste::default() };
        long.songs = (0..100).map(|i| (format!("ytm:{i:011}"), "t".repeat(300), "a\u{7}b".into(), 1)).collect();
        long.songs.push(("file:///etc/passwd".into(), "no".into(), "no".into(), 1));
        long.songs.rotate_right(1);
        let read = read(&write(&long)).unwrap();
        assert_eq!((read.name.len(), read.songs.len()), (MOST_NAME, MOST_SONGS));
        assert!(read.songs.iter().all(|s| s.0.starts_with("ytm:") && s.1.len() == MOST_NAME && s.2 == "ab"));
        let bomb = Taste { name: "x".repeat(1 << 20), songs: vec![("ytm:aaaaaaaaaaa".into(), "t".into(), "a".into(), 1)], ..Taste::default() };
        assert_eq!(super::read(&write(&bomb)), None);
    }

    #[test]
    fn the_playlist_has_something_of_each_and_what_both_play_first() {
        let mine = taste("me", &plays(&[
            ("ytm:mmmmmmmmmm1", "Mine", "Nobody Else", 9),
            ("ytm:mmmmmmmmmm2", "Hers too", "Björk", 6),
            ("ytm:mmmmmmmmmm3", "Joga", "Björk", 3),
        ]));
        let theirs = taste("Ana", &plays(&[
            ("ytm:tttttttttt1", "Hers", "Other", 9),
            ("ytm:tttttttttt2", "Jóga", "Bjork", 5),
        ]));
        let b = blend(&mine, &theirs);
        assert_eq!((b.name.as_str(), &b.artists), ("Ana", &vec!["Björk".to_string()]));
        assert!((20..95).contains(&b.alike), "{}", b.alike);
        let titles: Vec<&str> = b.songs.iter().map(|s| s.title.as_str()).collect();
        assert_eq!(titles, ["Joga", "Hers too", "Hers", "Mine"], "each once");
        assert!(b.songs[0].mine && b.songs[0].theirs && !b.songs[2].mine);
        assert_eq!(blend(&mine, &mine).alike, 100);
        let nothing = taste("x", &plays(&[("ytm:zzzzzzzzzz1", "Z", "Zed", 2)]));
        assert_eq!(blend(&mine, &nothing).alike, 0);
    }
}
