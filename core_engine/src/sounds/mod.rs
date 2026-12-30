// core_engine/src/sounds/mod.rs
//
//! One's own music by how it sounds: every song that has been listened to ([`crate::insight`]) with what
//! [`crate::feel`] made of it. What is built over it: asking for music in one's own words ([`wish`]), a
//! session that lasts and rises as one says ([`set`]) and the map ([`map`]).
//!
//! The songs are kept in 64 files by the hash of their id, so that one more song rewrites a few kilobytes
//! and not all of them, and once read they stay in memory: five thousand are three megabytes.

pub mod edit;
pub mod map;
pub mod pace;
pub mod set;
pub mod wish;

use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};

use crate::env::{storage, Env, EnvError};
use crate::feel::Feel;
use crate::insight::{self, hash_of, Insight};
use crate::locked;
use crate::metrics::Event;
use crate::search::fold;
use crate::spotify::described::Described;

const SHARDS: u8 = 64;

/// What is needed to show a song and to play it, by the names a play has ([`Event`]).
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Song {
    pub track_id: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub isrc: String,
    pub track_name: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub artist_ids: Vec<String>,
    pub artist_names: Vec<String>,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub album_id: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub album_name: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub image_url: String,
    pub duration_ms: i64,
}

impl From<&Event> for Song {
    fn from(e: &Event) -> Song {
        Song {
            track_id: e.track_id.clone(),
            isrc: e.isrc.clone(),
            track_name: e.track_name.clone(),
            artist_ids: e.artist_ids.clone(),
            artist_names: e.artist_names.clone(),
            album_id: e.album_id.clone(),
            album_name: e.album_name.clone(),
            image_url: e.image_url.clone(),
            duration_ms: e.duration_ms,
        }
    }
}

impl Song {
    /// The same song under another id is the same song.
    fn same(&self) -> (String, String) {
        (fold(&self.track_name), self.artist())
    }

    fn artist(&self) -> String {
        fold(self.artist_names.first().map_or("", String::as_str))
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Sound {
    #[serde(flatten)]
    pub song: Song,
    pub feel: Feel,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub bpm: Option<f32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub key: Option<u8>,
    /// Not listened to: what the service says of it, or what its artist's other songs sound like.
    #[serde(skip)]
    pub guessed: bool,
}

impl Sound {
    /// How well `next` follows this one, 0 to 1.
    fn followed_by(&self, next: &Sound) -> f32 {
        let of = |s: &Sound| Insight { bpm: s.bpm, key: s.key, ..Default::default() };
        insight::follows(&of(self), &of(next))
    }
}

/// A shard is read, changed and written: one at a time.
static WRITING: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
static KEPT: Mutex<Option<Arc<Vec<Sound>>>> = Mutex::new(None);

fn shard_of(track_id: &str) -> u8 {
    u8::from_str_radix(&hash_of(track_id)[..2], 16).unwrap_or(0) % SHARDS
}

fn shard_key(shard: u8) -> String {
    format!("sounds.{shard:02x}")
}

async fn shard<E: Env>(n: u8) -> Vec<Sound> {
    storage::get_json_or_default::<E, _>(&shard_key(n)).await
}

/// Every song listened to.
pub async fn all<E: Env>() -> Arc<Vec<Sound>> {
    if let Some(kept) = locked(&KEPT).clone() {
        return kept;
    }
    let mut songs = Vec::new();
    for n in 0..SHARDS {
        songs.extend(shard::<E>(n).await);
    }
    let songs = Arc::new(songs);
    *locked(&KEPT) = Some(songs.clone());
    songs
}

/// Lets go of what is in memory: read again the next time.
pub fn forget_read() {
    *locked(&KEPT) = None;
}

/// Puts `songs` among those listened to, with what is known of each; those not listened to are left out.
/// Answers how many went in.
pub async fn keep<E: Env>(songs: Vec<Song>) -> Result<usize, EnvError> {
    let mut by_shard: BTreeMap<u8, Vec<Sound>> = BTreeMap::new();
    for song in songs.into_iter().filter(|s| !s.track_id.is_empty()) {
        let Some(heard) = insight::known::<E>(&song.track_id).await else { continue };
        let Some(sound) = heard.sound else { continue };
        let sound = Sound { feel: sound.feel, bpm: heard.bpm, key: heard.key, guessed: false, song };
        by_shard.entry(shard_of(&sound.song.track_id)).or_default().push(sound);
    }
    let _one = WRITING.lock().await;
    let mut kept = 0;
    for (n, new) in by_shard {
        let mut songs = shard::<E>(n).await;
        let ids: HashSet<&str> = new.iter().map(|s| s.song.track_id.as_str()).collect();
        songs.retain(|s| !ids.contains(s.song.track_id.as_str()));
        kept += new.len();
        songs.extend(new.iter().cloned());
        storage::set_json::<E, _>(&shard_key(n), Some(&songs)).await?;
    }
    if kept > 0 {
        forget_read();
    }
    Ok(kept)
}

/// The device's own files change: of its songs (`local:`), only those of `ids` are still there.
pub async fn still_here<E: Env>(ids: &HashSet<String>) -> Result<usize, EnvError> {
    let _one = WRITING.lock().await;
    let gone: BTreeMap<u8, HashSet<String>> = all::<E>()
        .await
        .iter()
        .map(|s| &s.song.track_id)
        .filter(|id| id.starts_with("local:") && !ids.contains(*id))
        .fold(BTreeMap::new(), |mut by, id| {
            by.entry(shard_of(id)).or_default().insert(id.clone());
            by
        });
    for (n, ids) in &gone {
        let mut songs = shard::<E>(*n).await;
        songs.retain(|s| !ids.contains(&s.song.track_id));
        storage::set_json::<E, _>(&shard_key(*n), Some(&songs)).await?;
    }
    if !gone.is_empty() {
        forget_read();
    }
    Ok(gone.values().map(HashSet::len).sum())
}

/// The decades there is a tag for. The years of a record say more than what the ear makes of them.
const DECADES: [(&str, u16); 5] = [("60s", 1960), ("70s", 1970), ("80s", 1980), ("90s", 1990), ("00s", 2000)];

fn dated(mut feel: Feel, year: u16) -> Feel {
    if year > 0 {
        for (tag, from) in DECADES {
            if let Some(i) = crate::feel::TAGS.iter().position(|t| *t == tag) {
                feel.0[i] = if (from..from + 10).contains(&year) { 96 } else { -48 };
            }
        }
    }
    feel
}

/// The songs listened to and, of `others`, those something is known of: the words the service has for them or, if
/// their artist is known by at least two songs, that they will sound like those. No song twice, whatever its id.
pub fn with_guesses(heard: &[Sound], others: impl IntoIterator<Item = Song>, told: &HashMap<String, Described>) -> Vec<Sound> {
    let mut seen = HashSet::new();
    let year = |song: &Song| told.get(&song.track_id).map_or(0, |d| d.year);
    let mut out: Vec<Sound> =
        heard.iter().filter(|s| seen.insert(s.song.same())).map(|s| Sound { feel: dated(s.feel.clone(), year(&s.song)), ..s.clone() }).collect();
    let mut by_artist: HashMap<String, Vec<&Feel>> = HashMap::new();
    for sound in heard {
        by_artist.entry(sound.song.artist()).or_default().push(&sound.feel);
    }
    let usual: HashMap<String, Feel> = by_artist
        .into_iter()
        .filter(|(artist, feels)| !artist.is_empty() && feels.len() > 1)
        .filter_map(|(artist, feels)| Feel::middle(feels).map(|f| (artist, f)))
        .collect();
    for song in others {
        if song.track_id.is_empty() || !seen.insert(song.same()) {
            continue;
        }
        let said = told.get(&song.track_id).and_then(|d| wish::feel_of(&d.words));
        if let Some(feel) = said.or_else(|| usual.get(&song.artist()).cloned()) {
            out.push(Sound { feel: dated(feel, year(&song)), song, bpm: None, key: None, guessed: true });
        }
    }
    out
}

/// A number that looks random and is the same for the same song and `seed`, 0 to 1.
fn chance(track_id: &str, seed: u64) -> f32 {
    let mut h = seed ^ 0xCBF2_9CE4_8422_2325;
    for b in track_id.bytes() {
        h = (h ^ u64::from(b)).wrapping_mul(0x100_0000_01B3);
    }
    h ^= h >> 33;
    h = h.wrapping_mul(0xFF51_AFD7_ED55_8CCD);
    h ^= h >> 33;
    (h >> 40) as f32 / (1u32 << 24) as f32
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    #[test]
    fn a_song_never_heard_is_what_is_said_of_it() {
        let song = |id: &str| Song { track_id: id.into(), track_name: id.into(), artist_names: vec![format!("by {id}")], ..Default::default() };
        let said = |year, words: &[(&str, u8)]| Described { year, words: words.iter().map(|(w, x)| ((*w).to_string(), *x)).collect() };
        let told = HashMap::from([
            ("a".to_string(), said(1994, &[("pop rock", 90), ("energetic", 70)])),
            ("b".to_string(), said(1983, &[("chill", 90), ("jazz", 60)])),
            ("c".to_string(), said(0, &[])),
        ]);
        let all = with_guesses(&[], ["a", "b", "c", "d"].map(song), &told);
        assert_eq!(all.len(), 2);
        let best = |text: &str| wish::grant(text, &all, 1, 1).songs.first().map(|s| s.track_id.clone());
        assert_eq!([best("rock"), best("algo tranquilo"), best("jazz"), best("de los 90")], ["a", "b", "b", "a"].map(|s| Some(s.to_string())));
        assert_eq!(best("metal"), None);
    }
    use crate::env::mock::MockEnv;
    use crate::feel::TAGS;

    pub fn sound(id: &str, artist: &str, tags: &[(&str, i8)]) -> Sound {
        let mut feel = Feel([0; 100]);
        for (tag, x) in tags {
            feel.0[TAGS.iter().position(|t| t == tag).unwrap()] = *x;
        }
        Sound {
            song: Song { track_id: id.into(), track_name: format!("Song {id}"), artist_names: vec![artist.into()], duration_ms: 200_000, ..Default::default() },
            feel,
            bpm: None,
            key: None,
            guessed: false,
        }
    }

    #[tokio::test]
    async fn what_was_listened_to_is_found_and_what_was_deleted_is_not() {
        let _guard = crate::env::mock::lock_and_reset();
        forget_read();
        let a = sound("a", "One", &[("rock", 50)]);
        let l = sound("local:file:///b.mp3", "Two", &[]);
        for s in [&a, &l] {
            let heard = Insight { sound: Some(s.feel.clone().into()), bpm: Some(120.0), key: Some(3), ..Default::default() };
            insight::keep::<MockEnv>(&s.song.track_id, &heard).await.unwrap();
        }
        insight::keep::<MockEnv>("old", &Insight::default()).await.unwrap();
        let old = Song { track_id: "old".into(), ..Default::default() };
        let unheard = Song { track_id: "never".into(), ..Default::default() };
        let songs = vec![a.song.clone(), l.song.clone(), old, unheard];
        assert_eq!(keep::<MockEnv>(songs.clone()).await.unwrap(), 2);
        // Again, and it is still once.
        assert_eq!(keep::<MockEnv>(songs).await.unwrap(), 2);
        let found = all::<MockEnv>().await;
        assert_eq!(found.len(), 2);
        let kept = found.iter().find(|s| s.song.track_id == "a").unwrap();
        assert_eq!((&kept.feel, kept.bpm, kept.key), (&a.feel, Some(120.0), Some(3)));
        assert_eq!(still_here::<MockEnv>(&HashSet::from([l.song.track_id.clone()])).await.unwrap(), 0);
        assert_eq!(still_here::<MockEnv>(&HashSet::new()).await.unwrap(), 1);
        assert_eq!(all::<MockEnv>().await.len(), 1);
        forget_read();
    }

    #[test]
    fn a_song_nobody_heard_sounds_like_its_artist() {
        let heard = [sound("1", "One", &[("rock", 40)]), sound("2", "One", &[("rock", 60)]), sound("3", "Two", &[])];
        let other = |id: &str, name: &str, artist: &str| Song { track_id: id.into(), track_name: name.into(), artist_names: vec![artist.into()], ..Default::default() };
        let all = with_guesses(&heard, [other("4", "New", "ONE"), other("5", "Song 1", "One"), other("6", "Other", "Two"), other("7", "X", "Three")], &HashMap::new());
        let ids: Vec<&str> = all.iter().map(|s| s.song.track_id.as_str()).collect();
        assert_eq!(ids, ["1", "2", "3", "4"], "one is a repeat, another's artist is known by one song, the last by none");
        assert!(all[3].guessed && (all[3].feel.tag("rock") - 50.0 / 32.0).abs() < 1e-3);
    }
}
