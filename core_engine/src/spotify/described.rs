//! What Spotify says of many songs at once: the words for them (styles, moods), each with how much it is so and its
//! name in the language asked for, and the year of their record. It is what its own apps filter a playlist by.
//!
//! Asked without the account, always: it is the same for everybody, and so what one has is not told with one's name.
//! Kept on the device: what a song is does not change.

use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex};

use serde::{Deserialize, Serialize};

use crate::env::{storage, Env, EnvError, Method};
use crate::locked;
use crate::spotify::client::{SpotifyClient, SpotifyError, SpotifyResult};
use crate::spotify::proto::{self, Fields, Value};
use crate::types::id::TrackId;

const PATH: &str = "/extended-metadata/v0/extended-metadata";
/// The two of its kinds of answer that are read here.
const RECORD: u64 = 10;
const WORDS: u64 = 6;
const AT_ONCE: usize = 100;
const WORDS_KEPT: usize = 12;
const SONGS_KEY: &str = "described";
const NAMES_KEY: &str = "described.names";

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Described {
    /// Of the record it is on, which may be a later one than the song; 0, not said.
    #[serde(rename = "y", default)]
    pub year: u16,
    /// In English, with how much it is so, percent; the most first.
    #[serde(rename = "w", default)]
    pub words: Vec<(String, u8)>,
}

/// What the words are called in one language.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
struct Names {
    language: String,
    names: HashMap<String, String>,
}

/// All that is known: by song, and by word.
#[derive(Debug, Clone, Default)]
pub struct Known {
    pub songs: HashMap<String, Described>,
    names: Names,
}

impl Known {
    pub fn name(&self, word: &str) -> Option<&str> {
        self.names.names.get(word).map(String::as_str)
    }

    fn lacks(&self, id: &str) -> bool {
        self.songs.get(id).is_none_or(|d| d.words.iter().any(|(w, _)| self.name(w).is_none()))
    }
}

static KEPT: Mutex<Option<Arc<Known>>> = Mutex::new(None);
/// Read, changed and written: one at a time.
static WRITING: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

pub fn forget_read() {
    *locked(&KEPT) = None;
}

pub async fn known<E: Env>() -> Result<Arc<Known>, EnvError> {
    if let Some(kept) = locked(&KEPT).clone() {
        return Ok(kept);
    }
    let known = Arc::new(Known { songs: storage::get_json_to_change::<E, _>(SONGS_KEY).await?, names: storage::get_json_to_change::<E, _>(NAMES_KEY).await? });
    *locked(&KEPT) = Some(known.clone());
    Ok(known)
}

fn request(ids: &[&str]) -> Vec<u8> {
    let mut body = Vec::new();
    for id in ids {
        let mut song = Vec::new();
        proto::put_bytes(1, format!("spotify:track:{id}").as_bytes(), &mut song);
        for kind in [RECORD, WORDS] {
            let mut query = Vec::new();
            proto::put_number(1, kind, &mut query);
            proto::put_bytes(2, &query, &mut song);
        }
        proto::put_bytes(2, &song, &mut body);
    }
    body
}

/// The year in a song's record. Numbers with a sign are written there as 2n.
fn year(track: &[u8]) -> Option<u16> {
    let date = proto::first(proto::first(track, 3)?, 6)?;
    u16::try_from(proto::number(date, 1)? / 2).ok().filter(|y| (1860..2200).contains(y))
}

/// (the word, its weight, its name)
fn word(message: &[u8]) -> Option<(String, u8, String)> {
    let weight = Fields(message).find_map(|(n, v)| if let (2, Value::Float(x)) = (n, v) { Some(x) } else { None })?;
    let word = proto::text(message, 1)?;
    Some((word.to_string(), (weight * 100.0).clamp(0.0, 100.0) as u8, proto::text(message, 5).unwrap_or(word).to_string()))
}

fn read(answer: &[u8], known: &mut Known) {
    for part in proto::all(answer, 2) {
        let kind = proto::number(part, 2);
        for song in proto::all(part, 3) {
            let Some(id) = proto::text(song, 2).and_then(|uri| uri.strip_prefix("spotify:track:")) else { continue };
            let Some(said) = proto::first(song, 3).and_then(|any| proto::first(any, 2)) else { continue };
            let one = known.songs.entry(id.to_string()).or_default();
            match kind {
                Some(RECORD) => one.year = year(said).unwrap_or(0),
                Some(WORDS) => {
                    let mut words: Vec<_> = proto::all(said, 1).filter_map(word).collect();
                    words.sort_by_key(|w| std::cmp::Reverse(w.1));
                    words.truncate(WORDS_KEPT);
                    one.words = words.iter().map(|w| (w.0.clone(), w.1)).collect();
                    known.names.names.extend(words.into_iter().map(|(word, _, name)| (word, name)));
                }
                _ => {}
            }
        }
    }
}

impl<E: Env> SpotifyClient<E> {
    async fn ask_described(&self, ids: &[&str], language: &str) -> SpotifyResult<Vec<u8>> {
        let token = self.fetch_anonymous_token().await?;
        let mut req = self.spclient_request(Method::Post, PATH, &token);
        req.headers.retain(|(name, _)| !["accept", "accept-language"].contains(&name.to_lowercase().as_str()));
        let req = req
            .header("Accept", "application/protobuf")
            .header("Accept-Language", language)
            .header("Content-Type", "application/protobuf")
            .body_bytes(request(ids));
        Ok(self.send_checked(req).await?.body)
    }

    /// Learns what is not known yet of `ids`, `most` songs of them, and answers how many are left. What cannot be had
    /// now is asked for the next time.
    pub async fn describe(&self, ids: &[String], language: &str, most: usize) -> SpotifyResult<usize> {
        let _one = WRITING.lock().await;
        let mut now = (*known::<E>().await.map_err(SpotifyError::from)?).clone();
        if now.names.language != language {
            now.names = Names { language: language.to_string(), names: HashMap::new() };
        }
        let mut seen = HashSet::new();
        let lacking: Vec<&str> = ids
            .iter()
            .filter(|id| id.parse::<TrackId>().is_ok_and(|t| t.spotify().is_some()))
            .map(String::as_str)
            .filter(|id| seen.insert(*id) && now.lacks(id))
            .collect();
        let asked = &lacking[..lacking.len().min(most)];
        if asked.is_empty() {
            return Ok(0);
        }
        let mut failed = None;
        for some in asked.chunks(AT_ONCE) {
            match self.ask_described(some, language).await {
                Ok(answer) => {
                    read(&answer, &mut now);
                    // One of which nothing is said is not asked about again.
                    for id in some {
                        now.songs.entry((*id).to_string()).or_default();
                    }
                }
                Err(e) => {
                    failed = Some(e);
                    break;
                }
            }
        }
        storage::set_json::<E, _>(SONGS_KEY, Some(&now.songs)).await.map_err(SpotifyError::from)?;
        storage::set_json::<E, _>(NAMES_KEY, Some(&now.names)).await.map_err(SpotifyError::from)?;
        let left = lacking.iter().filter(|id| now.lacks(id)).count();
        *locked(&KEPT) = Some(Arc::new(now));
        failed.map_or(Ok(left), Err)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;
    use crate::spotify::client::tests::mock_anonymous_token;

    fn message(parts: &[(u64, &[u8])]) -> Vec<u8> {
        let mut out = Vec::new();
        parts.iter().for_each(|(n, b)| proto::put_bytes(*n, b, &mut out));
        out
    }

    fn said(word: &str, weight: f32, name: &str) -> Vec<u8> {
        let mut out = message(&[(1, word.as_bytes())]);
        out.push(2 << 3 | 5);
        out.extend(weight.to_le_bytes());
        proto::put_bytes(5, name.as_bytes(), &mut out);
        out
    }

    /// The same answer for every song in `ids`: 1994, sad, and a little rock.
    fn answer(ids: &[&str], sad: &str) -> Vec<u8> {
        let mut date = Vec::new();
        proto::put_number(1, 1994 * 2, &mut date);
        let track = message(&[(3, &message(&[(6, &date)]))]);
        let words = message(&[(1, &said("rock", 0.4, "Rock")), (1, &said("sad", 0.9, sad))]);
        let mut out = Vec::new();
        for (kind, what) in [(RECORD, &track), (WORDS, &words)] {
            let mut part = Vec::new();
            proto::put_number(2, kind, &mut part);
            for id in ids {
                let song = message(&[(2, format!("spotify:track:{id}").as_bytes()), (3, &message(&[(1, b"type"), (2, what)]))]);
                proto::put_bytes(3, &song, &mut part);
            }
            proto::put_bytes(2, &part, &mut out);
        }
        out
    }

    const A: &str = "2bCQHF9gdG5BNDVuEIEnNk";
    const B: &str = "5e9TFTbltYBg2xThimr0rU";

    fn asked() -> usize {
        mock::state().requests.iter().filter(|r| r.url.contains("extended-metadata")).count()
    }

    #[tokio::test]
    async fn a_song_is_asked_about_once_in_each_language() {
        let _guard = mock::lock_and_reset();
        forget_read();
        mock_anonymous_token("anon");
        let url = format!("https://spclient.wg.spotify.com{PATH}");
        let ok = |body| HttpResponse { status: 200, headers: vec![], body };
        mock::on_prefix(&url, ok(answer(&[A], "Triste")));
        let client = SpotifyClient::<MockEnv>::new();
        let ids = [A.to_string(), "ytm:abc".into(), A.into(), B.into()];
        assert_eq!(client.describe(&ids, "es", 1).await.unwrap(), 1);
        let now = known::<MockEnv>().await.unwrap();
        assert_eq!(now.songs[A], Described { year: 1994, words: vec![("sad".into(), 90), ("rock".into(), 40)] });
        assert_eq!(now.name("sad"), Some("Triste"));
        // Nothing is said of B: it is not asked for again either.
        assert_eq!(client.describe(&ids, "es", 9).await.unwrap(), 0);
        assert_eq!(client.describe(&ids, "es", 9).await.unwrap(), 0);
        assert_eq!(asked(), 2);
        // What is kept is read back.
        forget_read();
        assert_eq!(known::<MockEnv>().await.unwrap().songs.len(), 2);
        client.describe(&ids, "de", 9).await.unwrap();
        assert_eq!(asked(), 3);
        forget_read();
    }

    #[tokio::test]
    async fn a_refusal_loses_nothing() {
        let _guard = mock::lock_and_reset();
        forget_read();
        mock_anonymous_token("anon");
        mock::on_prefix(format!("https://spclient.wg.spotify.com{PATH}"), HttpResponse { status: 500, headers: vec![], body: vec![] });
        let client = SpotifyClient::<MockEnv>::new();
        assert!(client.describe(&[A.to_string()], "es", 9).await.is_err());
        assert!(known::<MockEnv>().await.unwrap().songs.is_empty());
        forget_read();
    }

    #[test]
    fn what_makes_no_sense_says_nothing() {
        let mut known = Known::default();
        let whole = answer(&[A], "Sad");
        for cut in 0..whole.len() {
            read(&whole[..cut], &mut known);
        }
        read(&[0xFF; 64], &mut known);
        assert!(known.songs.len() <= 1);
    }
}
