// core_engine/src/spotify/web_player.rs
//
// What is read out of Spotify's own web player, because it changes without notice: the secret its
// one-time codes are made with, and the hash of each GraphQL operation.

use regex::Regex;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use totp_rs::Secret;

use super::client::{generate_user_agent, SpotifyError, SpotifyResult, SCRAPE_TIMEOUT_MS};
use crate::env::{storage, Env, HttpRequest, LogLevel};
use crate::spotify::models::*;

pub fn parse_js_dict_raw(s: &str) -> SpotifyResult<HashMap<i32, String>> {
    let content = s.trim_start_matches('{').trim_end_matches('}');
    let mut map = HashMap::new();

    let mut current = content;
    while !current.is_empty() {
        if let Some(colon_idx) = current.find(':') {
            let key_str = &current[..colon_idx];
            let key: i32 = key_str
                .parse()
                .map_err(|_| SpotifyError::ParseError(format!("Failed to parse key: {}", key_str)))?;

            let remainder = &current[colon_idx + 1..];
            if !remainder.starts_with('"') {
                return Err(SpotifyError::ParseError("Value does not start with quote".into()));
            }

            if let Some(end_quote_idx) = remainder[1..].find('"') {
                let end_quote_real_idx = end_quote_idx + 1;
                let value = &remainder[1..end_quote_real_idx];
                map.insert(key, value.to_string());

                if remainder.len() > end_quote_real_idx + 1 {
                    if remainder.as_bytes()[end_quote_real_idx + 1] == b',' {
                        current = &remainder[end_quote_real_idx + 2..];
                    } else {
                        break;
                    }
                } else {
                    break;
                }
            } else {
                return Err(SpotifyError::ParseError("Value does not end with quote".into()));
            }
        } else {
            break;
        }
    }

    Ok(map)
}

pub(super) const NUANCE_KEY: &str = "spotify.totp";
pub(super) const NUANCE_FRESH_MS: i64 = 7 * 86_400_000;

/// The TOTP secret as last read from the web player, kept so a sign-in does not need the bundle.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub(super) struct StoredNuance {
    pub(super) v: u32,
    pub(super) s: String,
    pub(super) fetched_at: i64,
}

/// Fetches the web player's main bundle and reads the TOTP secret out of it.
pub(super) async fn web_player_nuance<E: Env>() -> SpotifyResult<TotpNuance> {
    let html = E::fetch(
        HttpRequest::get("https://open.spotify.com")
            .header("User-Agent", generate_user_agent())
            .timeout_ms(SCRAPE_TIMEOUT_MS),
    )
    .await?
    .text();
    let pack = Regex::new(r#"src="([^"]*web-player/web-player\.[^"]+\.js)""#)
        .expect("valid regex")
        .captures(&html)
        .map(|c| c[1].to_string())
        .ok_or_else(|| SpotifyError::ParseError("no web-player bundle in the page".into()))?;
    let pack = if pack.starts_with('/') { format!("https://open.spotify.com{pack}") } else { pack };
    let js = E::fetch(
        HttpRequest::get(pack)
            .header("User-Agent", generate_user_agent())
            .timeout_ms(SCRAPE_TIMEOUT_MS),
    )
    .await?
    .text();
    extract_totp_nuance(&js).ok_or_else(|| SpotifyError::ParseError("no TOTP secret in the bundle".into()))
}

/// Reads `[{secret:'…',version:N},…]` out of the bundle and derives the key the way the page does:
/// each character XOR `(index % 33 + 9)`, the numbers written out in decimal and concatenated, and
/// the UTF-8 bytes of that text are the HMAC key. Returned base32-encoded, as the gist gives it.
pub fn extract_totp_nuance(js: &str) -> Option<TotpNuance> {
    let mut best: Option<TotpNuance> = None;
    // No back-references in this regex crate, so one pattern per quote style.
    for pattern in [
        r#"\{secret:'((?:\\.|[^'\\])*)',version:(\d+)\}"#,
        r#"\{secret:"((?:\\.|[^"\\])*)",version:(\d+)\}"#,
    ] {
        for cap in Regex::new(pattern).expect("valid regex").captures_iter(js) {
            let Ok(v) = cap[2].parse::<u32>() else { continue };
            if best.as_ref().is_some_and(|b| b.v >= v) {
                continue;
            }
            let raw = js_unescape(&cap[1]);
            let digits: String = raw
                .chars()
                .enumerate()
                .map(|(i, c)| ((c as u32) ^ (i as u32 % 33 + 9)).to_string())
                .collect();
            let Secret::Encoded(s) = Secret::Raw(digits.into_bytes()).to_encoded() else { continue };
            best = Some(TotpNuance { v, s });
        }
    }
    best
}

/// The escapes a minified JS string literal can carry.
fn js_unescape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut chars = s.chars();
    while let Some(c) = chars.next() {
        if c != '\\' {
            out.push(c);
            continue;
        }
        match chars.next() {
            Some('n') => out.push('\n'),
            Some('t') => out.push('\t'),
            Some('r') => out.push('\r'),
            Some('0') => out.push('\0'),
            Some('x') => {
                let hex: String = chars.by_ref().take(2).collect();
                if let Some(ch) = u32::from_str_radix(&hex, 16).ok().and_then(char::from_u32) {
                    out.push(ch);
                }
            }
            Some('u') => {
                let hex: String = chars.by_ref().take(4).collect();
                if let Some(ch) = u32::from_str_radix(&hex, 16).ok().and_then(char::from_u32) {
                    out.push(ch);
                }
            }
            Some(other) => out.push(other),
            None => {}
        }
    }
    out
}

/// The web player's bundle the stored hashes were read from, by its URL, which changes with its content.
const PACK_KEY: &str = "spotify.gql_pack";

/// Reading them again takes the whole player: with this core, so a better reading is used once updated.
fn pack_mark(url: &str) -> String {
    format!("{} {url}", env!("CARGO_PKG_VERSION"))
}

/// [`scrape_gql_hashes`], or `None` when the web player is still the one they were read from. That took
/// every script of it, downloaded and searched, at each start of the app: about half a second of
/// processor on a desktop machine, for the same answer.
pub async fn refresh_gql_hashes<E: Env>(have_some: bool) -> SpotifyResult<Option<HashMap<String, String>>> {
    let url = find_web_player_pack::<E>().await?;
    if have_some && storage::get_json::<E, String>(PACK_KEY).await.ok().flatten() == Some(pack_mark(&url)) {
        // Still what the page serves, so as fresh as if it had been read now.
        if let Ok(Some(mut nuance)) = storage::get_json::<E, StoredNuance>(NUANCE_KEY).await {
            nuance.fetched_at = E::now_ms();
            let _ = storage::set_json::<E, StoredNuance>(NUANCE_KEY, Some(&nuance)).await;
        }
        return Ok(None);
    }
    scrape_pack::<E>(url).await.map(Some)
}

/// Scrapes open.spotify.com and its JS chunks for the current GQL operation hashes.
///
/// Generic over the environment like everything else since 3.0. The former
/// `scrape_gql_hashes_with_client(&reqwest::Client)` had to be handed the client because it was a
/// private field nobody outside could reach; now the platform *is* the type parameter.
pub async fn scrape_gql_hashes<E: Env>() -> SpotifyResult<HashMap<String, String>> {
    scrape_pack::<E>(find_web_player_pack::<E>().await?).await
}

async fn find_web_player_pack<E: Env>() -> SpotifyResult<String> {
    // Step 1: Fetch Spotify homepage
    let html = E::fetch(HttpRequest::get("https://open.spotify.com").header("User-Agent", generate_user_agent()).timeout_ms(SCRAPE_TIMEOUT_MS))
        .await?
        .text();

    // Step 2: Extract JS links
    let re_js = Regex::new(r#"src="([^"]+\.js)""#).unwrap();
    let js_links: Vec<String> = re_js.captures_iter(&html)
        .map(|cap| cap[1].to_string())
        .collect();

    // Step 3: Find web-player JS pack
    let js_pack_url = js_links
        .iter()
        .find(|link| link.contains("web-player/web-player") && link.ends_with(".js"))
        .cloned();

    match js_pack_url {
        Some(url) if url.starts_with('/') => Ok(format!("https://open.spotify.com{url}")),
        Some(url) => Ok(url),
        None => Err(SpotifyError::InternalError("Could not find web-player valid JS link".into())),
    }
}

const SCRIPTS_AT_ONCE: usize = 6;

async fn scrape_pack<E: Env>(js_pack_url: String) -> SpotifyResult<HashMap<String, String>> {

    // Step 4: Extract CDN base URL from the JS pack URL
    let cdn_base = js_pack_url
        .rsplit_once('/')
        .map(|(base, _)| base.to_string())
        .ok_or_else(|| SpotifyError::InternalError("Could not parse CDN base from JS URL".into()))?;

    // Step 5: Fetch the web-player JS pack
    let js_content = E::fetch(HttpRequest::get(js_pack_url.as_str()).timeout_ms(SCRAPE_TIMEOUT_MS)).await?.text();

    // The same bundle carries the TOTP secret: keep it, so the next sign-in needs neither this
    // download nor the gist. See `fetch_nuance`.
    if let Some(n) = extract_totp_nuance(&js_content) {
        let record = StoredNuance { v: n.v, s: n.s, fetched_at: E::now_ms() };
        let _ = storage::set_json::<E, StoredNuance>(NUANCE_KEY, Some(&record)).await;
    }

    // Step 6: Extract chunk mappings
    let re_obj = Regex::new(r#"\{(\d+:"[^"]+"(?:,\d+:"[^"]+")*)}"#).unwrap();
    let matches: Vec<_> = re_obj.find_iter(&js_content).map(|m| m.as_str()).collect();

    if matches.len() < 5 {
        return Err(SpotifyError::InternalError(format!(
            "Could not find both mappings in the JS code (matches found: {})",
            matches.len()
        )));
    }

    let hash_map = parse_js_dict_raw(matches[3])?;
    let name_map = parse_js_dict_raw(matches[4])?;

    // Step 7: Combine chunks
    let mut combined_chunks = Vec::new();
    for (key, name) in &name_map {
        if let Some(hash) = hash_map.get(key) {
            combined_chunks.push(format!("{}.{}.js", name, hash));
        }
    }

    // Step 8: Fetch main JS and chunks to search for operation hashes
    let mut raw_hashes = js_content;

    // A few at a time: one after another, the round trips alone were most of the wait on a phone.
    let mut whole = true;
    let mut urls = combined_chunks.into_iter().map(|chunk| format!("{cdn_base}/{chunk}"));
    let get = |url: String| E::fetch(HttpRequest::get(url).timeout_ms(SCRAPE_TIMEOUT_MS));
    let mut fetching = tokio::task::JoinSet::new();
    for url in urls.by_ref().take(SCRIPTS_AT_ONCE) {
        fetching.spawn(get(url));
    }
    while let Some(done) = fetching.join_next().await {
        match done {
            Ok(Ok(resp)) if resp.is_success() => raw_hashes.push_str(&resp.text()),
            _ => whole = false,
        }
        if let Some(url) = urls.next() {
            fetching.spawn(get(url));
        }
    }

    // Step 9: Parse all GQL operation names and sha256 hashes using Regex
    let re_hash = Regex::new(r#""([^"]+)","(query|mutation)","([a-f0-9]{64})""#).unwrap();
    let mut new_hashes = HashMap::new();
    for cap in re_hash.captures_iter(&raw_hashes) {
        let op_name = cap[1].to_string();
        let hash = cap[3].to_string();
        new_hashes.insert(op_name, hash);
    }

    E::log(LogLevel::Info, "Spotify", &format!("Dynamically loaded {} GQL operation hashes via scrape_gql_hashes", new_hashes.len()));

    // With a script missing they are read again next time.
    if whole && !new_hashes.is_empty() {
        let _ = storage::set_json::<E, String>(PACK_KEY, Some(&pack_mark(&js_pack_url))).await;
    }
    Ok(new_hashes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};

    #[tokio::test]
    async fn the_web_player_is_only_read_again_when_it_changed() {
        let _guard = mock::lock_and_reset();
        let hash = "a".repeat(64);
        // Five dictionaries; the last two are the chunks' hashes and names.
        let pack = format!(r#"{{1:"a"}}{{1:"b"}}{{1:"c"}}{{7:"h7"}}{{7:"album"}} "getAlbum","query","{hash}""#);
        let more = format!(r#""fetchPlaylist","query","{hash}""#);
        let page = |v: &str| crate::env::HttpResponse::ok(format!(r#"<script src="/cdn/web-player/web-player.{v}.js"></script>"#));
        mock::on_url("https://open.spotify.com", page("one"));
        mock::on_prefix("https://open.spotify.com/cdn/web-player/web-player.", crate::env::HttpResponse::ok(pack));
        mock::on_prefix("https://open.spotify.com/cdn/web-player/album.", crate::env::HttpResponse::ok(more));
        let asked = || mock::state().requests.len();

        let first = refresh_gql_hashes::<MockEnv>(false).await.unwrap().unwrap();
        assert_eq!(first.len(), 2);
        assert_eq!(asked(), 3);
        // The same player: the page and nothing else.
        assert!(refresh_gql_hashes::<MockEnv>(true).await.unwrap().is_none());
        assert_eq!(asked(), 4);
        // With nothing on disk it is read whatever the mark says, and so is another player.
        assert!(refresh_gql_hashes::<MockEnv>(false).await.unwrap().is_some());
        mock::on_url("https://open.spotify.com", page("two"));
        assert!(refresh_gql_hashes::<MockEnv>(true).await.unwrap().is_some());
    }

    #[test]
    fn the_totp_secret_is_read_from_the_bundle_like_the_page_reads_it() {
        // Synthetic literals in the bundle's shape; the newest version wins, escapes are undone.
        let js = r#"x=1;ej=[{secret:'Ab9_x"z',version:7},{secret:"old!",version:3}].map(e=>e)"#;
        let nuance = extract_totp_nuance(js).unwrap();
        assert_eq!(nuance.v, 7);
        // Each char XOR (i % 33 + 9), decimals concatenated: "72104508311744117", base32.
        assert_eq!(nuance.s.trim_end_matches('='), "G4ZDCMBUGUYDQMZRGE3TINBRGE3Q");
        assert!(extract_totp_nuance("no secret here").is_none());
    }
}
