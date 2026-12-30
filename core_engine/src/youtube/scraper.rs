// core_engine/src/youtube/scraper.rs
//
// YouTube / YouTube Music backend powered by RustyPipe.
//
// RustyPipe handles:
//   - InnerTube API key management
//   - Client versioning (ANDROID_MUSIC)
//   - n-parameter deobfuscation (via embedded QuickJS)
//   - Stream URL extraction
//   - Caching of player JS / client versions on disk

use crate::youtube::models::YouTubeTrack;
use rustypipe::client::RustyPipeBuilder;

use std::sync::RwLock;

/// Global singleton RustyPipe client. Built once on first use and cached.
/// This eliminates repeated disk cache reads, version fetches, and TLS setup overhead on every track resolution.
/// With the way out it was made for (`proxy::turn`).
static RUSTYPIPE_CLIENT: RwLock<Option<(u64, rustypipe::client::RustyPipe)>> = RwLock::new(None);

/// Public no-arg getter for YTM modules. Returns a `Result` (never panics) so that
/// callers can serialize a graceful `null`/`[]` instead of crashing the whole app.
///
/// The cache directory is the one registered by the JNI layer via `init_cache_dir`
/// (`youtube::server::get_cache_dir`), falling back to the default Android app cache
/// path when it has not been set yet.
pub fn get_client() -> Result<rustypipe::client::RustyPipe, Box<dyn std::error::Error>> {
    let cache_dir = crate::youtube::server::get_cache_dir()
        .unwrap_or_else(|| "/data/data/com.varuna.rustify/cache".to_string());
    get_client_internal(&cache_dir)
}

/// Get or initialise the global RustyPipe client.
/// On Android the cache directory is set by the JNI layer via `init_cache_dir`.
fn get_client_internal(cache_dir: &str) -> Result<rustypipe::client::RustyPipe, Box<dyn std::error::Error>> {
    let turn = crate::proxy::turn();
    if let Some((at, rp)) = &*RUSTYPIPE_CLIENT.read().unwrap_or_else(|e| e.into_inner()) {
        if *at == turn {
            return Ok(rp.clone());
        }
    }
    let rp = RustyPipeBuilder::new()
        .storage_dir(cache_dir)
        .build_with_client(crate::proxy::through(reqwest::Client::builder()))?;
    *RUSTYPIPE_CLIENT.write().unwrap_or_else(|e| e.into_inner()) = Some((turn, rp.clone()));
    Ok(rp)
}

pub struct YouTubeScraper {
    cache_dir: String,
}

impl YouTubeScraper {
    pub fn new() -> Self {
        // When constructed without a cache_dir (e.g. from server.rs), we use
        // a sensible fallback. The server always calls new_with_cache when available.
        Self {
            cache_dir: "/data/data/com.varuna.rustify/cache".to_string(),
        }
    }

    pub fn new_with_cache(cache_dir: &str) -> Self {
        Self {
            cache_dir: cache_dir.to_string(),
        }
    }

    /// Search YouTube Music for tracks matching `query`.
    /// Returns a list of `YouTubeTrack` metadata structs.
    pub async fn search(&self, query: &str) -> Result<Vec<YouTubeTrack>, Box<dyn std::error::Error>> {
        let is_id = query.len() == 11 && query.chars().all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-');
        if is_id {
            return Ok(vec![YouTubeTrack {
                id: query.to_string(),
                title: "URL Directa (YouTube ID)".to_string(),
                author: "Coincidencia Exacta".to_string(),
                duration_sec: 0,
                thumbnail_url: format!("https://i.ytimg.com/vi/{}/hqdefault.jpg", query),
                song: false,
            }]);
        }

        let rp = get_client_internal(&self.cache_dir)?;

        // Songs, and videos (often needed for OSTs or covers), at once: one after the other is the
        // longest part of starting a song on a slow connection.
        let (for_songs, for_videos) = (rp.query(), rp.query());
        let (songs, videos) = tokio::join!(
            super::ytmusic::bounded("scraper search_tracks", for_songs.music_search_tracks(query)),
            super::ytmusic::bounded("scraper search_videos", for_videos.music_search_videos(query)),
        );
        let mut all_tracks: Vec<YouTubeTrack> = Vec::new();
        let mut failure: Option<Box<dyn std::error::Error>> = None;
        for (song, answer) in [(true, songs), (false, videos)] {
            match answer {
                Some(Ok(results)) => {
                    for item in results.items.items {
                        // A video can come in both.
                        if all_tracks.iter().any(|t| t.id == item.id) {
                            continue;
                        }
                        let names: Vec<String> = item.artists.iter().map(|a| a.name.clone()).collect();
                        all_tracks.push(YouTubeTrack {
                            id: item.id,
                            title: item.name,
                            author: if names.is_empty() { "Unknown".to_string() } else { names.join(", ") },
                            duration_sec: item.duration.unwrap_or(0),
                            thumbnail_url: item.cover.into_iter().max_by_key(|t| t.width * t.height).map(|t| t.url).unwrap_or_default(),
                            song,
                        });
                    }
                }
                Some(Err(e)) => failure = Some(e.into()),
                None => failure = Some("no answer in time".into()),
            }
        }
        match failure {
            Some(e) if all_tracks.is_empty() => Err(e),
            _ => Ok(all_tracks),
        }
    }

    /// YouTube Music's answer and then the rest of YouTube's: a song only somebody's channel has is not in the first.
    pub async fn search_everywhere(&self, query: &str) -> Result<Vec<YouTubeTrack>, Box<dyn std::error::Error>> {
        let (music, videos) = tokio::join!(self.search(query), self.search_videos(query));
        match (music, videos) {
            (Ok(music), Ok(videos)) => Ok(interleaved(music, videos)),
            (Ok(some), Err(_)) | (Err(_), Ok(some)) => Ok(some),
            (Err(why), Err(_)) => Err(why),
        }
    }

    /// Searches all of YouTube, not YouTube Music.
    pub async fn search_videos(&self, query: &str) -> Result<Vec<YouTubeTrack>, Box<dyn std::error::Error>> {
        let rp = get_client_internal(&self.cache_dir)?;
        let search = rp.query();
        let found = super::ytmusic::bounded("youtube search", search.search::<rustypipe::model::VideoItem, _>(query))
            .await
            .ok_or("no answer in time")??;
        Ok(found
            .items
            .items
            .into_iter()
            .filter(|v| !v.is_live && !v.is_short && !v.is_upcoming)
            .map(|v| YouTubeTrack {
                id: v.id,
                title: v.name,
                author: v.channel.map(|c| c.name).unwrap_or_default(),
                duration_sec: v.duration.unwrap_or(0),
                thumbnail_url: v.thumbnail.into_iter().max_by_key(|t| t.width * t.height).map(|t| t.url).unwrap_or_default(),
                song: false,
            })
            .collect())
    }
}

impl Default for YouTubeScraper {
    fn default() -> Self {
        Self::new()
    }
}

/// One of each in turn, none twice: Music's list alone is fifty long, and what follows it is never seen.
fn interleaved(music: Vec<YouTubeTrack>, videos: Vec<YouTubeTrack>) -> Vec<YouTubeTrack> {
    let mut seen = std::collections::HashSet::new();
    let (mut music, mut videos) = (music.into_iter(), videos.into_iter());
    let mut out = Vec::new();
    loop {
        let next = [music.next(), videos.next()];
        if next.iter().all(Option::is_none) {
            return out;
        }
        out.extend(next.into_iter().flatten().filter(|t| seen.insert(t.id.clone())));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Without YouTube Music's home page every search panicked, and with it every song (#11).
    #[tokio::test]
    async fn no_visitor_id_is_an_error_and_not_a_panic() {
        // Bound and dropped: a port where nobody answers.
        let port = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
        let nowhere = reqwest::Proxy::all(format!("http://127.0.0.1:{port}")).unwrap();
        let rp = RustyPipeBuilder::new()
            .no_storage()
            .no_reporter()
            .build_with_client(reqwest::Client::builder().proxy(nowhere))
            .unwrap();
        assert!(rp.query().get_visitor_data(false).await.is_err());
    }

    #[tokio::test]
    async fn test_yt_search() {
        let rp = get_client_internal("/tmp/rustify_test_cache").unwrap();
        let query = "OST Song of the welkin moon: moonlit ballad of the night full ver. | gesnhin impact sub esp. de cattpuriasong";
        println!("Searching videos for: {}", query);
        match rp.query().music_search_videos(query).await {
            Ok(results) => {
                println!("Results count: {}", results.items.items.len());
                for (i, r) in results.items.items.iter().enumerate() {
                    println!(
                        "{}: ID={}, Title='{}', Author='{}'",
                        i, r.id, r.name, r.artists.first().map(|a| a.name.as_str()).unwrap_or("Unknown")
                    );
                }
            }
            Err(e) => {
                println!("music_search_videos failed: {:?}", e);
            }
        }
    }

    #[test]
    fn the_two_searches_take_turns_and_nothing_comes_twice() {
        let list = |ids: &str| -> Vec<YouTubeTrack> {
            ids.chars()
                .map(|c| YouTubeTrack { id: c.into(), title: String::new(), author: String::new(), duration_sec: 0, thumbnail_url: String::new(), song: false })
                .collect()
        };
        let ids: String = interleaved(list("abcd"), list("xa")).into_iter().map(|t| t.id).collect();
        assert_eq!(ids, "axbcd");
    }
}
