// core_engine/src/lyrics.rs
//
// The lyrics that have been seen, kept: a song without a connection still has its words, one opened again has them
// at once, and a song half remembered is found by a line of it.
//
// Each song's are a file of their own, as they were answered. Their text also goes, one song a line, into one file
// that is read whole to search: a file each would be thousands of opens for one question.

use crate::env::{storage, Env, EnvError};
use crate::search::fold;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::HashSet;

const WORDS: &str = "lyrics.words";
/// Some four thousand songs. Past it, the older half goes; what was kept to be shown stays.
const MOST_BYTES: usize = 8 << 20;
/// Of one song: a book read aloud with its text is no song.
const MOST_OF_A_SONG: usize = 40_000;

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Words {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub text: String,
}

/// A song found, and the line of it that was meant.
#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Line {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub line: String,
}

fn key_of(track_id: &str) -> String {
    use sha2::Digest;
    let hash = sha2::Sha256::digest(track_id.as_bytes());
    format!("lyrics.{}", hash[..12].iter().map(|b| format!("{b:02x}")).collect::<String>())
}

/// The lyrics of a song as they were kept.
pub async fn kept<E: Env>(track_id: &str) -> Option<Value> {
    storage::get_json::<E, Value>(&key_of(track_id)).await.ok().flatten()
}

/// Keeps `lyrics`, as the app wrote them, with the words they are found by.
pub async fn keep<E: Env>(words: &Words, lyrics: &Value) -> Result<(), EnvError> {
    if kept::<E>(&words.track_id).await.as_ref() == Some(lyrics) {
        return Ok(());
    }
    storage::set_json::<E, Value>(&key_of(&words.track_id), Some(lyrics)).await?;
    if words.text.trim().is_empty() || words.text.len() > MOST_OF_A_SONG {
        return Ok(());
    }
    if let Some(all) = E::get_storage(WORDS).await?.filter(|all| all.len() > MOST_BYTES) {
        // Whole lines, from the first that starts in the newer half.
        let half = all.as_bytes()[MOST_BYTES / 2..].iter().position(|b| *b == b'\n').map_or(all.len(), |at| MOST_BYTES / 2 + at + 1);
        E::set_storage(WORDS, Some(&all[half..])).await?;
    }
    E::append_storage(WORDS, &format!("{}\n", serde_json::to_string(words)?)).await
}

/// The songs a line belongs to: those with the words as they were typed first, then those with all of them together
/// in two lines, which is how a line is remembered.
pub async fn find<E: Env>(query: &str, most: usize) -> Result<Vec<Line>, EnvError> {
    let query = fold(query);
    // One short word is in every song.
    if query.chars().count() < 5 || (query.is_ascii() && !query.contains(' ') && query.len() < 7) {
        return Ok(Vec::new());
    }
    let tokens: Vec<&str> = query.split(' ').collect();
    let all = E::get_storage(WORDS).await?.unwrap_or_default();
    let mut seen = HashSet::new();
    let (mut said, mut near) = (Vec::new(), Vec::new());
    // The last line of a song is the one that counts, so from the end.
    for song in all.lines().rev().filter_map(|l| serde_json::from_str::<Words>(l).ok()) {
        if said.len() >= most || !seen.insert(song.track_id.clone()) {
            continue;
        }
        let lines: Vec<(&str, String)> = song.text.lines().map(|l| (l.trim(), fold(l))).filter(|(_, f)| !f.is_empty()).collect();
        let found = place(&lines, &query, &tokens).map(|(at, exact)| (lines[at].0.to_string(), exact));
        let Some((line, exact)) = found else { continue };
        let hit = Line { track_id: song.track_id, title: song.title, artist: song.artist, line };
        if exact { said.push(hit) } else { near.push(hit) }
    }
    said.extend(near);
    said.truncate(most);
    Ok(said)
}

/// The line of `text` that says `query`, or has all its words; none when it is not of that song.
pub fn line_of(text: &str, query: &str) -> Option<String> {
    let query = fold(query);
    let tokens: Vec<&str> = query.split(' ').filter(|t| !t.is_empty()).collect();
    if tokens.is_empty() {
        return None;
    }
    let lines: Vec<(&str, String)> = text.lines().map(|l| (l.trim(), fold(l))).filter(|(_, f)| !f.is_empty()).collect();
    // A verse as it is remembered goes on for longer than a line: so many lines, all of its words.
    place(&lines, &query, &tokens).map(|(at, _)| lines[at].0.to_string()).or_else(|| {
        let many = lines.windows(4.min(lines.len().max(1))).position(|w| {
            let words: HashSet<&str> = w.iter().flat_map(|(_, l)| l.split(' ')).collect();
            // One word in six may be remembered wrong.
            tokens.len() >= 6 && tokens.iter().filter(|t| !words.contains(**t)).count() * 6 <= tokens.len()
        })?;
        let first = lines[many..].iter().find(|(_, l)| tokens.iter().any(|t| t.len() > 3 && l.split(' ').any(|w| w == *t)))?;
        Some(first.0.to_string())
    })
}

/// What LRCLIB asks of whoever publishes: a number that, written after `prefix`, has a SHA-256 no greater than `target` (in hex).
/// Some seconds of every core. `None` when what it asks is not that, or is too much.
pub fn work(prefix: &str, target: &str) -> Option<u64> {
    use sha2::{Digest, Sha256};
    use std::sync::atomic::{AtomicU64, Ordering::Relaxed};
    let target: Vec<u8> = (0..32).map(|i| u8::from_str_radix(target.get(i * 2..i * 2 + 2)?, 16).ok()).collect::<Option<_>>()?;
    let threads = crate::cores::to_spare().max(1);
    let found = AtomicU64::new(u64::MAX);
    std::thread::scope(|s| {
        for first in 0..threads as u64 {
            let (found, target) = (&found, &target);
            s.spawn(move || {
                let start = Sha256::new_with_prefix(prefix.as_bytes());
                for n in (first..1 << 32).step_by(threads) {
                    if n % 4096 < threads as u64 && found.load(Relaxed) != u64::MAX {
                        return;
                    }
                    let mut hash = start.clone();
                    hash.update(n.to_string().as_bytes());
                    if hash.finalize().as_slice() <= target.as_slice() {
                        found.fetch_min(n, Relaxed);
                        return;
                    }
                }
            });
        }
    });
    Some(found.into_inner()).filter(|n| *n != u64::MAX)
}

/// Which line, and whether it says exactly that. A phrase may start on one line and end on the next.
fn place(lines: &[(&str, String)], query: &str, tokens: &[&str]) -> Option<(usize, bool)> {
    let has = |text: &str| format!(" {text} ").contains(&format!(" {query}"));
    if let Some(at) = lines.iter().position(|(_, l)| has(l)) {
        return Some((at, true));
    }
    if let Some(at) = lines.windows(2).position(|w| has(&format!("{} {}", w[0].1, w[1].1))) {
        return Some((at, true));
    }
    // Three words at least: two are together by chance in too many songs.
    if tokens.len() < 3 {
        return None;
    }
    let near = |a: &str, b: &str| {
        let words: HashSet<&str> = a.split(' ').chain(b.split(' ')).collect();
        tokens.iter().all(|t| words.contains(t))
    };
    (0..lines.len()).find(|i| near(&lines[*i].1, lines.get(i + 1).map_or("", |l| l.1.as_str()))).map(|at| (at, false))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use serde_json::json;

    fn song(id: &str, text: &str) -> Words {
        Words { track_id: id.into(), title: format!("Title {id}"), artist: "Someone".into(), text: text.into() }
    }

    async fn found(query: &str) -> Vec<(String, String)> {
        find::<MockEnv>(query, 10).await.unwrap().into_iter().map(|l| (l.track_id, l.line)).collect()
    }

    #[test]
    fn a_verse_is_told_from_a_song_that_only_shares_its_words() {
        let text = "The first line says little\nand the second one, a bridge\nover a river of silver\nwe never crossed at all";
        assert_eq!(line_of(text, "a river of silver").as_deref(), Some("over a river of silver"));
        assert_eq!(line_of(text, "a bridge over a river").as_deref(), Some("and the second one, a bridge"), "from one line to the next");
        assert_eq!(line_of(text, "the second one a bridge over the river of silver we never crossed").as_deref(), Some("and the second one, a bridge"));
        assert_eq!(line_of(text, "a mountain of gold we climbed every single day"), None);
        assert_eq!(line_of("", "a river"), None);
    }

    #[test]
    fn the_work_asked_is_done() {
        use sha2::{Digest, Sha256};
        let target = format!("00{}", "FF".repeat(31));
        let n = work("a prefix", &target).expect("one in 256");
        assert_eq!(Sha256::digest(format!("a prefix{n}"))[0], 0);
        assert_eq!(work("a prefix", "not hex"), None);
        assert_eq!(work("a prefix", "00FF"), None);
    }

    #[tokio::test]
    async fn a_song_is_found_by_a_line_of_it() {
        let _guard = mock::lock_and_reset();
        let sea = song("sea", "Camino junto al mar\nBajo la luz del Corazón\n\nY no vuelvo más");
        let river = song("river", "La luz se apaga del todo\nEl corazón bajo el río");
        keep::<MockEnv>(&sea, &json!({"plain": "a"})).await.unwrap();
        keep::<MockEnv>(&river, &json!({"plain": "b"})).await.unwrap();
        let line = |id: &str, l: &str| (id.to_string(), l.to_string());
        assert_eq!(found("luz del corazon").await, [line("sea", "Bajo la luz del Corazón"), line("river", "La luz se apaga del todo")]);
        assert_eq!(found("corazón y no vuelvo").await, [line("sea", "Bajo la luz del Corazón")], "across two lines");
        assert_eq!(found("luz").await, [], "a word that is in every song");
        assert_eq!(found("something else entirely").await, []);
    }

    #[tokio::test]
    async fn the_last_lyrics_of_a_song_are_the_ones_that_count() {
        let _guard = mock::lock_and_reset();
        for text in ["the wrong words here", "the right words here"] {
            keep::<MockEnv>(&song("a", text), &json!({ "plain": text })).await.unwrap();
        }
        // The same again writes nothing.
        keep::<MockEnv>(&song("a", "the right words here"), &json!({"plain": "the right words here"})).await.unwrap();
        assert_eq!(kept::<MockEnv>("a").await.unwrap()["plain"], "the right words here");
        assert_eq!(found("the wrong words").await, []);
        assert_eq!(found("the right words").await.len(), 1);
        assert_eq!(MockEnv::get_storage(WORDS).await.unwrap().unwrap().lines().count(), 2);
        assert_eq!(kept::<MockEnv>("b").await, None);
    }

    #[tokio::test]
    async fn the_oldest_words_go_when_there_are_too_many() {
        let _guard = mock::lock_and_reset();
        let filler: String = (0..300).map(|i| format!("{}\n", serde_json::to_string(&song(&format!("old{i}"), &"é la ".repeat(7_000))).unwrap())).collect();
        assert!(filler.len() > MOST_BYTES);
        MockEnv::set_storage(WORDS, Some(&filler)).await.unwrap();
        keep::<MockEnv>(&song("new", "a line that is new"), &json!({})).await.unwrap();
        let all = MockEnv::get_storage(WORDS).await.unwrap().unwrap();
        assert!(all.len() < filler.len());
        assert!(all.lines().all(|l| serde_json::from_str::<Words>(l).is_ok()), "whole lines only");
        assert_eq!(found("line that is new").await.len(), 1);
    }
}
