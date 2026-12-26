// core_engine/src/open_sources.rs
//
// Audio from services that publish an open API and give the whole recording to anyone: Audius (the
// artists' own uploads), the Internet Archive's free collections, and Wikimedia Commons. A song they do not have is passed over: what
// they return is held to the local library's rule (title, artist and length), because their searches
// answer covers and remixes just as gladly.

use crate::env::{Env, EnvError, HttpRequest};
use crate::matcher::local::{normalise, same_song, Candidate};
use serde_json::Value;

pub const SERVICES: [&str; 3] = ["audius", "archive", "commons"];

pub async fn find<E: Env>(service: &str, wanted: &Candidate) -> Result<Option<String>, EnvError> {
    if wanted.name.trim().is_empty() || wanted.artists.is_empty() || wanted.duration_ms == 0 {
        return Ok(None);
    }
    match service {
        "audius" => audius::<E>(wanted).await,
        "archive" => archive::<E>(wanted).await,
        "commons" => commons::<E>(wanted).await,
        _ => Err(EnvError::Other(format!("no such service: {service}"))),
    }
}

async fn ask<E: Env>(url: String) -> Result<Value, EnvError> {
    let answer = E::fetch(HttpRequest::get(url).header("User-Agent", "Rustify").timeout_ms(8_000)).await?;
    if !answer.is_success() {
        return Err(EnvError::Other(format!("answered {}", answer.status)));
    }
    answer.json()
}

fn text(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        // The Archive gives a list where there is more than one.
        Value::Array(all) => all.first().map(text).unwrap_or_default(),
        _ => String::new(),
    }
}

/// `Artist - Title`, `Title by Artist`: the title alone, when the artist is the one wanted.
fn bare(title: &str, artists: &[String]) -> String {
    let title = normalise(title);
    for artist in artists.iter().map(|a| normalise(a)).filter(|a| !a.is_empty()) {
        if let Some(rest) = title.strip_prefix(&format!("{artist} ")) {
            return rest.to_string();
        }
        if let Some(rest) = title.strip_suffix(&format!(" by {artist}")).or_else(|| title.strip_suffix(&format!(" {artist}"))) {
            return rest.to_string();
        }
    }
    title
}

/// Is `title` by `artist`, `duration_ms` long, the song wanted?
fn is_it(wanted: &Candidate, title: &str, artist: String, duration_ms: u32, isrc: String) -> bool {
    let found = |name: String| Candidate { id: String::new(), name, artists: vec![artist.clone()], isrc: isrc.clone(), duration_ms };
    // Without a length there is no telling the song from a cut of it.
    duration_ms > 0 && (same_song(wanted, &found(title.to_string())) || same_song(wanted, &found(bare(title, &wanted.artists))))
}

fn terms(wanted: &Candidate) -> String {
    urlencoding::encode(&format!("{} {}", wanted.name, wanted.artists[0])).into_owned()
}

async fn audius<E: Env>(wanted: &Candidate) -> Result<Option<String>, EnvError> {
    let answer = ask::<E>(format!("https://api.audius.co/v1/tracks/search?app_name=Rustify&limit=20&query={}", terms(wanted))).await?;
    let hits = answer["data"].as_array().cloned().unwrap_or_default();
    let mut ours: Vec<&Value> = hits
        .iter()
        // Some are for followers or buyers only.
        .filter(|t| t["access"]["stream"].as_bool() != Some(false) && t["is_stream_gated"].as_bool() != Some(true))
        .filter(|t| is_it(wanted, &text(&t["title"]), text(&t["user"]["name"]), t["duration"].as_u64().unwrap_or(0) as u32 * 1_000, text(&t["isrc"])))
        .collect();
    ours.sort_by_key(|t| t["user"]["is_verified"].as_bool() != Some(true));
    let id = ours.first().map(|t| text(&t["id"])).filter(|id| !id.is_empty());
    Ok(id.map(|id| format!("https://api.audius.co/v1/tracks/{}/stream?app_name=Rustify", urlencoding::encode(&id))))
}

/// Wikimedia Commons: recordings under free licences, classical above all.
async fn commons<E: Env>(wanted: &Candidate) -> Result<Option<String>, EnvError> {
    let answer = ask::<E>(format!(
        "https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2&generator=search&gsrnamespace=6&gsrlimit=20&prop=imageinfo&iiprop=url|size|extmetadata&iiextmetadatafilter=Artist|ObjectName&gsrsearch=filetype:audio%20{}",
        terms(wanted)
    ))
    .await?;
    let hits = answer["query"]["pages"].as_array().cloned().unwrap_or_default();
    let found = hits.iter().map(|page| &page["imageinfo"][0]).find(|file| {
        let about = |key: &str| crate::feeds::podcasts::plain(&text(&file["extmetadata"][key]["value"]));
        is_it(wanted, &about("ObjectName"), about("Artist"), (file["duration"].as_f64().unwrap_or(0.0) * 1_000.0) as u32, String::new())
    });
    Ok(found.map(|file| text(&file["url"])).filter(|url| url.starts_with("https://")))
}

/// Only what is there to be shared: Creative Commons and public domain, the concerts of bands that
/// allow taping, and the netlabels. The rest of the Archive's audio is whatever anyone uploaded.
const FREE: &str = "(licenseurl:*creativecommons* OR collection:(etree OR netlabels))";

async fn archive<E: Env>(wanted: &Candidate) -> Result<Option<String>, EnvError> {
    let quoted = |s: &str| s.replace(['"', '\\'], " ");
    let (title, artist) = (quoted(&wanted.name), quoted(&wanted.artists[0]));
    let query = format!("mediatype:(audio OR etree) AND creator:\"{artist}\" AND (title:\"{title}\" OR description:\"{title}\") AND {FREE}");
    let url = format!("https://archive.org/advancedsearch.php?output=json&rows=3&fl[]=identifier&sort[]=downloads+desc&q={}", urlencoding::encode(&query));
    for item in ask::<E>(url).await?["response"]["docs"].as_array().into_iter().flatten() {
        let id = text(&item["identifier"]);
        let about = ask::<E>(format!("https://archive.org/metadata/{}", urlencoding::encode(&id))).await?;
        let creator = text(&about["metadata"]["creator"]);
        let of = |file: &Value, field: &str, or: &str| Some(text(&file[field])).filter(|s| !s.is_empty()).unwrap_or_else(|| or.to_string());
        let files: Vec<&Value> = about["files"]
            .as_array()
            .into_iter()
            .flatten()
            .filter(|f| {
                let whole = text(&about["metadata"]["title"]);
                is_it(wanted, &of(f, "title", &whole), of(f, "creator", &creator), length_ms(&text(&f["length"])), String::new())
            })
            .collect();
        // What every player here reads, the lightest good one first.
        for kind in [".mp3", ".ogg", ".flac"] {
            if let Some(name) = files.iter().map(|f| text(&f["name"])).find(|n| n.to_lowercase().ends_with(kind)) {
                let path: Vec<_> = name.split('/').map(|p| urlencoding::encode(p).into_owned()).collect();
                return Ok(Some(format!("https://archive.org/download/{}/{}", urlencoding::encode(&id), path.join("/"))));
            }
        }
    }
    Ok(None)
}

/// `125.07` or `2:05`.
fn length_ms(text: &str) -> u32 {
    let seconds = text.split(':').try_fold(0f64, |all, part| part.trim().parse::<f64>().ok().map(|n| all * 60.0 + n));
    seconds.map_or(0, |s| (s.clamp(0.0, 86_400.0) * 1_000.0) as u32)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(name: &str, artist: &str, seconds: u32) -> Candidate {
        Candidate { id: String::new(), name: name.into(), artists: vec![artist.into()], isrc: String::new(), duration_ms: seconds * 1_000 }
    }

    #[test]
    fn covers_remixes_and_cuts_are_not_the_song() {
        let wanted = song("Get Lucky", "Daft Punk", 369);
        let is = |title: &str, artist: &str, seconds: u32| is_it(&wanted, title, artist.into(), seconds * 1_000, String::new());
        assert!(is("Get Lucky (feat. Pharrell Williams)", "Daft Punk", 368));
        assert!(is("Daft Punk - Get Lucky", "Daft Punk", 370));
        assert!(is("Get Lucky by Daft Punk", "Daft Punk", 370));
        assert!(!is("Get Lucky", "KAT", 369));
        assert!(!is("Daft Punk - Get Lucky", "FRASER", 369));
        assert!(!is("Get Lucky (The NEF Project Remix)", "Daft Punk", 369));
        assert!(!is("Get Lucky", "Daft Punk", 248));
        assert!(!is("Get Lucky", "Daft Punk", 0));
    }

    #[test]
    fn lengths_as_the_archive_writes_them() {
        assert_eq!((length_ms("125.07"), length_ms("2:05"), length_ms("1:00:01"), length_ms("?")), (125_070, 125_000, 3_601_000, 0));
    }

    /// `cargo test live_open -- --ignored --nocapture`
    #[tokio::test]
    #[ignore = "network: asks the services themselves"]
    async fn live_open() {
        use crate::env::android::AndroidEnv as Real;
        let songs = [song("Monkeys Spinning Monkeys", "Kevin MacLeod", 125), song("Higher Ground (feat. Naomi Wild)", "ODESZA", 215), song("Bohemian Rhapsody", "Queen", 354)];
        for wanted in songs {
            for service in SERVICES {
                let found = find::<Real>(service, &wanted).await;
                let head = match &found {
                    Ok(Some(url)) => Real::fetch(HttpRequest::get(url.clone()).header("User-Agent", "Rustify").header("Range", "bytes=0-9999").timeout_ms(15_000)).await.map(|r| (r.status, r.body.len())).ok(),
                    _ => None,
                };
                println!("{} | {service}: {found:?} {head:?}", wanted.name);
            }
        }
    }
}
