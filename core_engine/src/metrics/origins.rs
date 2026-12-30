// core_engine/src/metrics/origins.rs
//
// Where the artists played come from, and what they are about to publish: both from MusicBrainz, by their names.
// Its one request a second is kept by `genres::get`; what an artist answered there serves here too.

use super::genres::{get, Artist, API};
use crate::env::{storage, Env, EnvError};
use crate::search::fold;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashMap, HashSet};

const KEY: &str = "origins.artists";
const SOON_KEY: &str = "origins.soon";
const DAY_MS: i64 = 86_400_000;
/// Names in one question.
const AT_ONCE: usize = 20;
const MOST_ARTISTS: usize = 100;
/// How far ahead a record is announced.
const AHEAD_DAYS: i64 = 500;

/// By folded name, two letters; empty for an artist MusicBrainz has no country for.
type Known = HashMap<String, String>;

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Country {
    pub code: String,
    pub plays: u32,
    /// The most played from there, three at most.
    pub artists: Vec<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Origins {
    pub countries: Vec<Country>,
    pub pending: usize,
}

fn country_in(name: &str, answer: &Value) -> String {
    let wanted = fold(name);
    let votes = |a: &Value| a["tags"].as_array().into_iter().flatten().filter_map(|t| t["count"].as_i64()).sum::<i64>();
    answer["artists"].as_array().into_iter().flatten()
        .filter(|a| a["name"].as_str().is_some_and(|n| fold(n) == wanted))
        // Of several of one name, the one people tag is the one people play.
        .max_by_key(|a| votes(a))
        .and_then(|a| a["country"].as_str())
        // XW, XE: "worldwide" and "Europe" are not anywhere on a map.
        .filter(|c| c.len() == 2 && !c.starts_with('X'))
        .unwrap_or_default()
        .to_string()
}

pub(super) async fn learn<E: Env>(name: &str, answer: &Value) -> Result<(), EnvError> {
    let mut known: Known = storage::get_json_or_default::<E, _>(KEY).await;
    known.insert(fold(name), country_in(name, answer));
    storage::set_json::<E, Known>(KEY, Some(&known)).await
}

/// The countries of `artists`, asking about at most `ask` of those not known yet.
pub async fn of<E: Env>(artists: &[Artist], ask: usize) -> Result<Origins, EnvError> {
    let known: Known = storage::get_json_or_default::<E, _>(KEY).await;
    let mut seen = HashSet::new();
    let missing: Vec<&Artist> = artists.iter().filter(|a| {
        let name = fold(&a.name);
        !name.is_empty() && !known.contains_key(&name) && seen.insert(name)
    }).collect();
    let asked = missing.len().min(ask);
    for a in &missing[..asked] {
        let quoted = quoted(&a.name);
        let query = urlencoding::encode(&format!("artist:{quoted}")).into_owned();
        let answer: Value = get::<E>(&format!("{API}/artist?query={query}&limit=5&fmt=json")).await?.json()?;
        learn::<E>(&a.name, &answer).await?;
    }
    let known: Known = if asked > 0 { storage::get_json_or_default::<E, _>(KEY).await } else { known };
    let mut by: BTreeMap<&str, (u32, Vec<&Artist>)> = BTreeMap::new();
    for a in artists {
        if let Some(code) = known.get(&fold(&a.name)).filter(|c| !c.is_empty()) {
            let country = by.entry(code).or_default();
            country.0 += a.plays;
            country.1.push(a);
        }
    }
    let mut countries: Vec<Country> = by.into_iter().map(|(code, (plays, mut from))| {
        from.sort_by_key(|a| std::cmp::Reverse(a.plays));
        Country { code: code.into(), plays, artists: from.iter().take(3).map(|a| a.name.clone()).collect() }
    }).collect();
    countries.sort_by_key(|c| std::cmp::Reverse(c.plays));
    Ok(Origins { countries, pending: missing.len() - asked })
}

fn quoted(name: &str) -> String {
    format!("\"{}\"", name.replace('\\', "\\\\").replace('"', "\\\""))
}

/// A record announced. `date` is as exact as what was announced: a day, a month or a year.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Soon {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub date: String,
    pub kind: String,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct Asked {
    at: i64,
    names: Vec<String>,
    found: Vec<Soon>,
}

fn day(ms: i64) -> String {
    let (year, month, day) = crate::calendar::civil_from_days(ms.div_euclid(DAY_MS));
    format!("{year:04}-{month:02}-{day:02}")
}

/// What `names` have announced, soonest first; asked once a day.
pub async fn soon<E: Env>(names: &[String]) -> Result<Vec<Soon>, EnvError> {
    let now = E::now_ms();
    let today = day(now);
    let mut wanted: Vec<String> = names.iter().map(|n| n.trim().to_string()).filter(|n| !fold(n).is_empty()).take(MOST_ARTISTS).collect();
    wanted.dedup();
    let left = |found: Vec<Soon>| found.into_iter().filter(|s| s.date.as_str() >= &today[..s.date.len().min(10)]).collect::<Vec<_>>();
    let kept: Asked = storage::get_json_or_default::<E, _>(SOON_KEY).await;
    if kept.names == wanted && (0..DAY_MS).contains(&(now - kept.at)) {
        return Ok(left(kept.found));
    }
    let folded: HashSet<String> = wanted.iter().map(|n| fold(n)).collect();
    let mut found = Vec::new();
    for some in wanted.chunks(AT_ONCE) {
        let artists = some.iter().map(|n| format!("artistname:{}", quoted(n))).collect::<Vec<_>>().join(" OR ");
        let query = format!("({artists}) AND firstreleasedate:[{today} TO {}]", day(now + AHEAD_DAYS * DAY_MS));
        let answer: Value = get::<E>(&format!("{API}/release-group?query={}&limit=100&fmt=json", urlencoding::encode(&query))).await?.json()?;
        found.extend(answer["release-groups"].as_array().into_iter().flatten().filter_map(|r| read(r, &folded)));
    }
    found.sort_by(|a, b| a.date.cmp(&b.date).then(a.title.cmp(&b.title)));
    found.dedup_by(|a, b| a.id == b.id);
    storage::set_json::<E, Asked>(SOON_KEY, Some(&Asked { at: now, names: wanted, found: found.clone() })).await?;
    Ok(left(found))
}

fn read(group: &Value, wanted: &HashSet<String>) -> Option<Soon> {
    let credits = group["artist-credit"].as_array()?;
    let names: Vec<&str> = credits.iter().filter_map(|c| c["artist"]["name"].as_str().or(c["name"].as_str())).collect();
    // The search is by words: "Queen" finds "Queens of the Stone Age" too.
    if !names.iter().any(|n| wanted.contains(&fold(n))) {
        return None;
    }
    Some(Soon {
        id: group["id"].as_str()?.into(),
        title: group["title"].as_str()?.into(),
        artist: names.join(", "),
        date: group["first-release-date"].as_str().filter(|d| d.len() >= 4)?.into(),
        kind: group["primary-type"].as_str().unwrap_or_default().into(),
    })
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
    async fn a_country_is_that_of_the_artist_of_that_very_name() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://musicbrainz.org/ws/2/artist?query=artist%3A%22Air%22", HttpResponse::ok(
            r#"{"artists":[{"name":"Air","country":"US"},{"name":"Air","country":"FR","tags":[{"name":"electronic","count":9}]},{"name":"Air Supply","country":"AU","tags":[{"count":40}]}]}"#));
        mock::on_prefix("https://musicbrainz.org/ws/2/artist?query=artist%3A%22World%22", HttpResponse::ok(r#"{"artists":[{"name":"World","country":"XW"}]}"#));
        let played = [artist("Air", 7), artist("World", 3), artist("AIR", 1)];
        assert_eq!(of::<MockEnv>(&played, 0).await.unwrap(), Origins { countries: vec![], pending: 2 });
        let found = of::<MockEnv>(&played, 5).await.unwrap();
        assert_eq!(found, Origins { countries: vec![Country { code: "FR".into(), plays: 8, artists: vec!["Air".into(), "AIR".into()] }], pending: 0 });
    }

    #[tokio::test]
    async fn what_is_announced_is_theirs_and_still_to_come() {
        let _guard = mock::lock_and_reset();
        let group = |id: &str, artist: &str, date: &str| format!(r#"{{"id":"{id}","title":"T{id}","first-release-date":"{date}","primary-type":"Album","artist-credit":[{{"artist":{{"name":"{artist}"}}}}]}}"#);
        let answer = format!(r#"{{"release-groups":[{},{},{}]}}"#, group("1", "Queens of the Stone Age", "2999-01-01"), group("2", "Queen", "2999-02"), group("3", "Queen", "2999-01-05"));
        mock::on_prefix("https://musicbrainz.org/ws/2/release-group", HttpResponse::ok(answer));
        let found = soon::<MockEnv>(&["Queen".into()]).await.unwrap();
        assert_eq!(found.iter().map(|s| s.id.as_str()).collect::<Vec<_>>(), ["3", "2"]);
    }
}
