// core_engine/src/metrics/genres.rs
//
// What the most played artists play, for the stats.
//
// Spotify stopped answering an artist's genres to the web player, so they come from MusicBrainz, where
// people tag artists by hand. A tag can be anything ("french", "seen live"), so only those on
// MusicBrainz's own list of genres count.
//
// It allows one request a second and an artist is one request: [`top`] asks for a few at a time and says
// how many are left, and each answer is kept, so the wait happens once per artist.

use crate::env::{storage, Env, HttpRequest};
use crate::search::fold;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{HashMap, HashSet};

const KNOWN_KEY: &str = "genres.known";
const ARTISTS_KEY: &str = "genres.artists";
/// Before asking again after a 503.
const BUSY_WAIT_MS: u64 = if cfg!(test) { 1 } else { 2_000 };
pub(super) const API: &str = "https://musicbrainz.org/ws/2";
const SPACING_MS: i64 = 1_100;
/// The first tags say what an artist plays; the tail is every fan's nuance.
const PER_ARTIST: usize = 3;
const SHOWN: usize = 12;

#[derive(Debug, Clone, Deserialize)]
pub struct Artist {
    pub name: String,
    pub plays: u32,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Genre {
    pub name: String,
    /// Of what was asked about and is known, in percent.
    pub percent: f64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Genres {
    pub genres: Vec<Genre>,
    /// Artists still to be asked about.
    pub pending: usize,
}

type Tags = Vec<(String, u32)>;
/// By folded name. An artist nobody tagged is kept empty, not asked again.
type Artists = HashMap<String, Tags>;

/// The genres of `artists`, asking about at most `ask` of those not known yet.
pub async fn top<E: Env>(artists: &[Artist], ask: usize) -> Result<Genres, crate::env::EnvError> {
    let mut known: Artists = storage::get_json_or_default::<E, _>(ARTISTS_KEY).await;
    let mut missing: Vec<&Artist> = Vec::new();
    for a in artists.iter().filter(|a| !fold(&a.name).is_empty() && !known.contains_key(&fold(&a.name))) {
        if !missing.iter().any(|m| fold(&m.name) == fold(&a.name)) {
            missing.push(a);
        }
    }
    let asked = missing.len().min(ask);
    if asked > 0 {
        let genres = all_genres::<E>().await?;
        for a in &missing[..asked] {
            // What was learned before a failure is already kept.
            known.insert(fold(&a.name), tags_of::<E>(&a.name, &genres).await?);
            storage::set_json::<E, Artists>(ARTISTS_KEY, Some(&known)).await?;
        }
    }
    Ok(Genres { genres: weigh(artists, &known), pending: missing.len() - asked })
}

/// Each artist's plays shared among their genres by votes.
fn weigh(artists: &[Artist], known: &Artists) -> Vec<Genre> {
    let mut sums: HashMap<&str, f64> = HashMap::new();
    for a in artists {
        let Some(tags) = known.get(&fold(&a.name)) else { continue };
        let votes: u32 = tags.iter().map(|(_, n)| n).sum();
        for (name, n) in tags {
            *sums.entry(name).or_default() += f64::from(a.plays) * f64::from(*n) / f64::from(votes);
        }
    }
    let total: f64 = sums.values().sum();
    let mut genres: Vec<Genre> = sums
        .into_iter()
        .map(|(name, s)| Genre { name: name.to_string(), percent: (s / total * 1_000.0).round() / 10.0 })
        .collect();
    genres.sort_by(|a, b| b.percent.total_cmp(&a.percent).then(a.name.cmp(&b.name)));
    genres.truncate(SHOWN);
    genres
}

async fn all_genres<E: Env>() -> Result<HashSet<String>, crate::env::EnvError> {
    if let Some(known) = storage::get_json::<E, HashSet<String>>(KNOWN_KEY).await.ok().flatten() {
        return Ok(known);
    }
    let text = get::<E>(&format!("{API}/genre/all?fmt=txt")).await?.text();
    let genres: HashSet<String> = text.lines().map(|l| l.trim().to_lowercase()).filter(|l| !l.is_empty()).collect();
    if !genres.is_empty() {
        storage::set_json::<E, HashSet<String>>(KNOWN_KEY, Some(&genres)).await?;
    }
    Ok(genres)
}

async fn tags_of<E: Env>(name: &str, genres: &HashSet<String>) -> Result<Tags, crate::env::EnvError> {
    let quoted = name.replace('\\', "\\\\").replace('"', "\\\"");
    let query = urlencoding::encode(&format!("artist:\"{quoted}\"")).into_owned();
    let answer: Value = get::<E>(&format!("{API}/artist?query={query}&limit=5&fmt=json")).await?.json()?;
    super::origins::learn::<E>(name, &answer).await?;
    Ok(pick(name, &answer, genres))
}

/// The tags of the artist of that very name with most votes: several share a name, and the one people
/// tagged is the one people play. Failing that, the first if MusicBrainz is sure (another script's name).
fn pick(name: &str, answer: &Value, genres: &HashSet<String>) -> Tags {
    let found = answer["artists"].as_array().map(Vec::as_slice).unwrap_or_default();
    let tags = |a: &Value| -> Tags {
        let mut tags: Tags = a["tags"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|t| Some((t["name"].as_str()?.to_lowercase(), u32::try_from(t["count"].as_i64()?).ok()?)))
            .filter(|(name, votes)| *votes > 0 && genres.contains(name))
            .collect();
        tags.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
        tags.truncate(PER_ARTIST);
        tags
    };
    let wanted = fold(name);
    found
        .iter()
        .filter(|a| a["name"].as_str().is_some_and(|n| fold(n) == wanted))
        .map(tags)
        .max_by_key(|t| t.iter().map(|(_, n)| n).sum::<u32>())
        .or_else(|| found.first().filter(|a| a["score"].as_i64() == Some(100)).map(tags))
        .unwrap_or_default()
}

/// [`get_once`], again up to four times when MusicBrainz says it is busy: on a bad day it answers one in four.
pub(super) async fn get<E: Env>(url: &str) -> Result<crate::env::HttpResponse, crate::env::EnvError> {
    for _ in 0..4 {
        let response = get_once::<E>(url).await?;
        if response.status != 503 {
            return answered(response);
        }
        tokio::time::sleep(std::time::Duration::from_millis(BUSY_WAIT_MS)).await;
    }
    answered(get_once::<E>(url).await?)
}

fn answered(response: crate::env::HttpResponse) -> Result<crate::env::HttpResponse, crate::env::EnvError> {
    if response.is_success() {
        Ok(response)
    } else {
        Err(crate::env::EnvError::Fetch(format!("MusicBrainz answered {}", response.status)))
    }
}

/// One request a second, whoever asks.
async fn get_once<E: Env>(url: &str) -> Result<crate::env::HttpResponse, crate::env::EnvError> {
    use std::sync::atomic::{AtomicI64, Ordering};
    static NEXT: AtomicI64 = AtomicI64::new(0);
    let now = E::now_ms();
    let turn = NEXT
        .try_update(Ordering::SeqCst, Ordering::SeqCst, |next| Some(next.clamp(now, now + 60_000) + SPACING_MS))
        .unwrap_or(now)
        .clamp(now, now + 60_000);
    if turn > now {
        tokio::time::sleep(std::time::Duration::from_millis((turn - now) as u64)).await;
    }
    let agent = concat!("Rustify/", env!("CARGO_PKG_VERSION"));
    E::fetch(HttpRequest::get(url).header("User-Agent", agent).timeout_ms(15_000)).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    fn artist(name: &str, plays: u32) -> Artist {
        Artist { name: name.into(), plays }
    }

    #[tokio::test]
    async fn genres_are_weighed_by_plays_and_each_artist_is_asked_about_once() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://musicbrainz.org/ws/2/genre/all", HttpResponse::ok("electronic\nhouse\nart pop\n"));
        let of = |name: &str, tags: &str| {
            HttpResponse::ok(format!(r#"{{"artists":[{{"score":100,"name":"{name}","tags":[{tags}]}}]}}"#))
        };
        mock::on_prefix(
            "https://musicbrainz.org/ws/2/artist?query=artist%3A%22Daft",
            of("Daft Punk", r#"{"count":30,"name":"electronic"},{"count":10,"name":"house"},{"count":99,"name":"french"}"#),
        );
        mock::on_prefix("https://musicbrainz.org/ws/2/artist?query=artist%3A%22Bj", of("Björk", r#"{"count":5,"name":"Art Pop"}"#));
        let artists = [artist("Daft Punk", 60), artist("Björk", 20)];

        let first = top::<MockEnv>(&artists, 1).await.unwrap();
        assert_eq!(first.pending, 1);
        assert_eq!(first.genres[0], Genre { name: "electronic".into(), percent: 75.0 });
        let all = top::<MockEnv>(&artists, 5).await.unwrap();
        assert_eq!(all.pending, 0);
        let shares: Vec<_> = all.genres.iter().map(|g| (g.name.as_str(), g.percent)).collect();
        assert_eq!(shares, [("electronic", 56.3), ("art pop", 25.0), ("house", 18.8)]);

        // Known by now, under any spelling: no request.
        let asked = mock::state().requests.len();
        assert_eq!(top::<MockEnv>(&[artist("bjork", 1)], 5).await.unwrap().genres[0].percent, 100.0);
        assert_eq!(mock::state().requests.len(), asked);
    }

    #[tokio::test]
    async fn busy_is_asked_again_and_not_for_ever() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://musicbrainz.org/ws/2/", HttpResponse { status: 503, ..HttpResponse::ok("busy") });
        assert!(get::<MockEnv>("https://musicbrainz.org/ws/2/genre/all?fmt=txt").await.is_err());
        assert_eq!(mock::state().requests.len(), 5);
    }

    #[test]
    fn of_several_with_one_name_the_tagged_one_counts() {
        let genres: HashSet<String> = ["rock".to_string(), "jazz".to_string()].into();
        let answer = serde_json::json!({ "artists": [
            { "score": 100, "name": "Muse", "tags": [{ "count": 1, "name": "jazz" }] },
            { "score": 98, "name": "MUSE", "tags": [{ "count": 40, "name": "rock" }, { "count": -2, "name": "jazz" }] },
            { "score": 70, "name": "Muse Band", "tags": [{ "count": 90, "name": "jazz" }] }
        ]});
        assert_eq!(pick("Muse", &answer, &genres), [("rock".to_string(), 40)]);
        assert_eq!(pick("Someone Else", &serde_json::json!({ "artists": [{ "score": 60, "name": "Muse" }] }), &genres), []);
    }
}
