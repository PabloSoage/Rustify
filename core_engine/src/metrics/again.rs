// core_engine/src/metrics/again.rs
//
// "Listen again" and Home's quick access, out of the listening history: no network, no account, and
// nothing kept anywhere else.
//
// A play counts for less as it ages (half after two weeks) and for a little more when it happened
// around this time of day: what is played on the way to work comes back in the morning. What was
// playing in the last hour is left out of the songs — offering it again is offering a repeat — and
// kept in the shortcuts, where going back to the album is the point.

use super::stats::Zone;
use super::Event;
use crate::types::id::TrackId;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};

const HOUR_MS: i64 = 3_600_000;
const DAY_MS: i64 = 24 * HOUR_MS;
/// Older plays are not read at all: at this age one counts for a sixty-fourth.
pub const WINDOW_MS: i64 = 84 * DAY_MS;
const HALF_LIFE_MS: f64 = (14 * DAY_MS) as f64;
const SAME_TIME_OF_DAY: f64 = 1.5;
/// At most this many songs of one artist, or a week with one album fills the row.
const PER_ARTIST: usize = 3;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Shortcut {
    /// `album` or `artist`.
    pub kind: String,
    pub id: String,
    pub name: String,
    pub subtitle: String,
    pub image_url: String,
    /// The id is YouTube Music's: it opens there, and nothing in it says so.
    pub youtube_music: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Again {
    pub songs: Vec<Event>,
    pub shortcuts: Vec<Shortcut>,
}

struct Scored<T> {
    score: f64,
    last: i64,
    what: T,
}

fn ranked<T>(all: HashMap<String, Scored<T>>) -> Vec<Scored<T>> {
    let mut list: Vec<_> = all.into_values().collect();
    list.sort_by(|a, b| b.score.total_cmp(&a.score).then(b.last.cmp(&a.last)));
    list
}

pub fn compute(events: &[Event], now: i64, zone: &Zone, songs: usize, shortcuts: usize) -> Again {
    let hour = |ms: i64| (ms + zone.offset_at(ms)).rem_euclid(DAY_MS) / HOUR_MS;
    let now_hour = hour(now);
    let mut tracks: HashMap<String, Scored<&Event>> = HashMap::new();
    let mut places: HashMap<String, Scored<Shortcut>> = HashMap::new();
    for e in events.iter().filter(|e| e.counted && e.started_at > now - WINDOW_MS && e.started_at <= now) {
        let apart = (hour(e.started_at) - now_hour).rem_euclid(24);
        let near = apart.min(24 - apart) <= 2;
        let weight = 0.5f64.powf((now - e.started_at) as f64 / HALF_LIFE_MS) * if near { SAME_TIME_OF_DAY } else { 1.0 };

        // Without an id there is nothing to play; an import may not carry one.
        if !e.track_id.is_empty() {
            let t = tracks.entry(e.track_id.clone()).or_insert(Scored { score: 0.0, last: 0, what: e });
            t.score += weight;
            if e.started_at >= t.last {
                t.last = e.started_at;
                t.what = e;
            }
        }
        let artist = e.artist_names.first().cloned().unwrap_or_default();
        let youtube_music = match e.track_id.parse::<TrackId>() {
            Ok(TrackId::Ytm(_)) => true,
            Ok(TrackId::Spotify(_)) => false,
            // A file's album and artist are its tags: there is no page of theirs to go back to.
            _ => continue,
        };
        let candidates = [
            ("album", e.album_id.as_str(), e.album_name.as_str(), artist.as_str(), 1.0),
            // An album is where someone goes back to; its artist is on every song of it too.
            ("artist", e.artist_ids.first().map_or("", String::as_str), artist.as_str(), "", 0.6),
        ];
        for (kind, id, name, subtitle, factor) in candidates {
            if id.is_empty() || name.is_empty() {
                continue;
            }
            let s = places.entry(format!("{kind}:{id}")).or_insert(Scored {
                score: 0.0,
                last: 0,
                what: Shortcut {
                    kind: kind.into(),
                    id: id.into(),
                    name: name.into(),
                    subtitle: subtitle.into(),
                    image_url: String::new(),
                    youtube_music,
                },
            });
            s.score += weight * factor;
            s.last = s.last.max(e.started_at);
            if s.what.image_url.is_empty() {
                s.what.image_url.clone_from(&e.image_url);
            }
        }
    }

    let mut of_artist: HashMap<&str, usize> = HashMap::new();
    let mut names: HashSet<(String, String)> = HashSet::new();
    let songs = ranked(tracks)
        .into_iter()
        .filter(|t| t.last < now - HOUR_MS)
        .filter(|t| {
            let artist = t.what.artist_names.first().map_or("", String::as_str);
            // The single and the album's copy are two ids and one song.
            if !names.insert((crate::search::fold(&t.what.track_name), crate::search::fold(artist))) {
                return false;
            }
            let n = of_artist.entry(artist).or_default();
            *n += 1;
            *n <= PER_ARTIST
        })
        .take(songs)
        .map(|t| t.what.clone())
        .collect();
    // One play is an accident; it takes a second for something to be a place of yours.
    let shortcuts =
        ranked(places).into_iter().filter(|s| s.score > 1.0).take(shortcuts).map(|s| s.what).collect();
    Again { songs, shortcuts }
}


#[cfg(test)]
mod tests {
    use super::*;

    const NOW: i64 = 1_800_000_000_000;

    fn play(track: &str, artist: &str, hours_ago: i64) -> Event {
        Event {
            track_id: track.into(),
            track_name: format!("song {track}"),
            artist_ids: vec![format!("id-{artist}")],
            artist_names: vec![artist.into()],
            album_id: format!("album-{artist}"),
            album_name: format!("album of {artist}"),
            image_url: "img".into(),
            started_at: NOW - hours_ago * HOUR_MS,
            counted: true,
            ..Event::default()
        }
    }

    fn ids(a: &Again) -> Vec<&str> {
        a.songs.iter().map(|e| e.track_id.as_str()).collect()
    }

    #[test]
    fn what_was_played_lately_beats_what_was_played_more_long_ago() {
        let mut events: Vec<Event> = (0..4).map(|i| play("old", "a", 24 * 60 + i)).collect();
        events.extend([play("new", "b", 30), play("new", "b", 54)]);
        assert_eq!(ids(&compute(&events, NOW, &Zone::default(), 10, 6)), ["new", "old"]);
    }

    #[test]
    fn the_last_hour_is_not_offered_again_as_a_song_but_its_album_is() {
        let events = [play("now", "a", 0), play("now", "a", 24)];
        let a = compute(&events, NOW, &Zone::default(), 10, 6);
        assert!(a.songs.is_empty());
        assert_eq!(a.shortcuts[0].id, "album-a");
        assert_eq!(a.shortcuts[0].image_url, "img");
    }

    #[test]
    fn this_time_of_day_counts_for_more() {
        let events = [play("same hour", "a", 24), play("twelve hours off", "b", 12)];
        assert_eq!(ids(&compute(&events, NOW, &Zone::default(), 10, 6))[0], "same hour");
    }

    #[test]
    fn one_artist_does_not_fill_the_row_and_one_song_is_listed_once() {
        let mut events: Vec<Event> = (0..6).map(|i| play(&format!("t{i}"), "a", 20 + i)).collect();
        assert_eq!(compute(&events, NOW, &Zone::default(), 10, 6).songs.len(), PER_ARTIST);
        events = vec![play("single", "b", 20), play("on the album", "b", 22)];
        events.iter_mut().for_each(|e| e.track_name = "Same Song".into());
        assert_eq!(compute(&events, NOW, &Zone::default(), 10, 6).songs.len(), 1);
    }

    #[test]
    fn skips_and_songs_without_an_id_are_not_offered() {
        let mut skip = play("skip", "a", 20);
        skip.counted = false;
        let events = [skip, play("", "b", 20)];
        assert!(compute(&events, NOW, &Zone::default(), 10, 6).songs.is_empty());
    }
}
