use crate::youtube::models::YouTubeTrack;
// core_engine/src/youtube/server.rs
// NOTE: the standalone loopback HTTP server (`/resolve`, proxyPort) was removed (E11):
// it was dead code — Kotlin resolves YouTube IDs directly via JNI (`resolveYouTubeIdNative`)
// and ExoPlayer streams directly from googlevideo. Keeping it only added attack surface
// (the 0.0.0.0 fallback exposed /resolve to the LAN). The cache-dir + mappings helpers
// below are still required by the resolver.
use crate::env::{schema, storage, Env, LogLevel};
use std::collections::{HashMap, HashSet};
use std::sync::{Mutex, OnceLock};

macro_rules! log_info {
    ($($arg:tt)*) => {{
        let msg = format!($($arg)*);
        #[cfg(target_os = "android")]
        {
            use std::ffi::CString;
            extern "C" {
                pub fn __android_log_write(
                    prio: std::os::raw::c_int,
                    tag: *const std::os::raw::c_char,
                    text: *const std::os::raw::c_char,
                ) -> std::os::raw::c_int;
            }
            if let (Ok(tag_c), Ok(msg_c)) = (CString::new("RustProxy"), CString::new(msg.clone())) {
                unsafe {
                    __android_log_write(4, tag_c.as_ptr(), msg_c.as_ptr());
                }
            }
        }
        eprintln!("{}", msg);
    }};
}

// Spotify track metadata registered from JNI
#[derive(Clone, Debug)]
pub struct SpotifyTrackMeta {
    pub name: String,
    pub artists: Vec<String>,
    pub duration_ms: u32,
    pub isrc: String,
}

static TRACK_METADATA: OnceLock<Mutex<HashMap<String, SpotifyTrackMeta>>> = OnceLock::new();
static YOUTUBE_MAPPINGS: OnceLock<Mutex<HashMap<String, String>>> = OnceLock::new();
/// The videos kept automatically that were seen to be their song (`check_match`), as track → video.
static CHECKED: OnceLock<Mutex<HashMap<String, String>>> = OnceLock::new();
/// Numbered: what the rules of 6.2 took for good is looked at again with these.
const CHECKED_KEY: &str = "youtube_mappings_checked_2";
/// What plays for a song without being surely it, so that it is not looked for again at every play. Until the app closes.
static FOR_NOW: OnceLock<Mutex<HashMap<String, String>>> = OnceLock::new();
static CACHE_DIR: OnceLock<String> = OnceLock::new();

pub fn init_cache_dir(dir: &str) {
    let _ = CACHE_DIR.set(dir.to_string());
}

/// Brings persisted state up to date and loads the manual YouTube id mappings into memory.
///
/// Async because storage is, and awaited rather than spawned at startup: a resolve that runs before
/// the mappings land would silently ignore a mapping the user chose by hand, which reads as "my
/// override stopped working".
///
/// `legacy_dir` is the pre-3.0 cache directory, where `youtube_mappings.json` used to live. The
/// migration copies it and leaves the original alone — see [`schema::migrate_to_v1`].
pub async fn init_mappings<E: Env>(legacy_dir: &str) {
    if let Err(e) = schema::migrate::<E>(Some(legacy_dir)).await {
        E::log(
            LogLevel::Error,
            "Mappings",
            &format!("schema migration failed, keeping in-memory only: {e}"),
        );
    }
    let map = storage::get_json::<E, HashMap<String, String>>(schema::MAPPINGS_KEY)
        .await
        .unwrap_or(None)
        .unwrap_or_default();
    log_info!("[Mappings] loaded {} manual mappings", map.len());
    let seen = storage::get_json::<E, HashMap<String, String>>(CHECKED_KEY).await.unwrap_or(None).unwrap_or_default();
    *checked() = seen;
    let mappings_lock = YOUTUBE_MAPPINGS.get_or_init(|| Mutex::new(HashMap::new()));
    if let Ok(mut lock) = mappings_lock.lock() {
        *lock = map;
    }
}

pub fn get_cache_dir() -> Option<String> {
    CACHE_DIR.get().cloned()
}

pub async fn resolve_youtube_id_direct<E: Env>(track_id: &str, youtube_id_opt: Option<&str>, cache_dir: &str) -> Result<String, String> {
    if let Some(yt_id) = youtube_id_opt {
        log_info!("[Resolver] Using explicit/hint YT id={} for spotify_id={}", yt_id, track_id);
        return Ok(yt_id.to_string());
    }
    if let Some(mapped) = get_alternative_track(track_id) {
        log_info!("[Resolver] Using mapped YT id={} for spotify_id={} (user mapping wins over auto-resolve)", mapped, track_id);
        return Ok(mapped);
    }
    resolve_youtube_id::<E>(track_id, cache_dir).await
}

pub fn register_track_meta(id: String, name: String, artists: Vec<String>, duration_ms: u32, isrc: String) {
    let meta_lock = TRACK_METADATA.get_or_init(|| Mutex::new(HashMap::new()));
    if let Ok(mut lock) = meta_lock.lock() {
        lock.insert(id, SpotifyTrackMeta { name, artists, duration_ms, isrc });
    }
}

/// Records a manual mapping and persists it.
///
/// Memory is updated synchronously so the very next resolve sees it; the write goes out on a
/// background task, because the caller is a JNI bridge and a JNI call blocks the thread that made
/// it — including the UI thread, if that is where it came from.
pub fn set_alternative_track<E: Env>(spotify_id: String, youtube_id: String) {
    let mappings_lock = YOUTUBE_MAPPINGS.get_or_init(|| Mutex::new(HashMap::new()));
    let snapshot = match mappings_lock.lock() {
        Ok(mut lock) => {
            lock.insert(spotify_id, youtube_id);
            // Cloned under the lock: the write must not observe a half-applied later edit, and the
            // lock must not be held across an await.
            lock.clone()
        }
        Err(_) => {
            log_info!("[Mappings] CRITICAL: mutex poisoned — mapping not recorded");
            return;
        }
    };
    E::exec_concurrent(async move {
        if let Err(e) = storage::set_json::<E, _>(schema::MAPPINGS_KEY, Some(&snapshot)).await {
            E::log(
                LogLevel::Error,
                "Mappings",
                &format!("could not persist manual mappings: {e}"),
            );
        }
    });
}

pub fn get_alternative_track(spotify_id: &str) -> Option<String> {
    let mappings_lock = YOUTUBE_MAPPINGS.get_or_init(|| Mutex::new(HashMap::new()));
    match mappings_lock.lock() {
        Ok(lock) => lock.get(spotify_id).cloned(),
        Err(_) => {
            log_info!("[Mappings] CRITICAL: YOUTUBE_MAPPINGS mutex is poisoned — all user mappings are unavailable!");
            None
        }
    }
}

fn checked() -> std::sync::MutexGuard<'static, HashMap<String, String>> {
    CHECKED.get_or_init(Default::default).lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

fn keep<E: Env>(key: &'static str, map: HashMap<String, String>) {
    E::exec_concurrent(async move {
        if let Err(e) = storage::set_json::<E, _>(key, Some(&map)).await {
            E::log(LogLevel::Error, "Mappings", &format!("could not persist {key}: {e}"));
        }
    });
}

/// Whether the video kept for a song is plainly another one, and then it is let go.
///
/// Until 6.1.1 a song was looked for by its ISRC alone, and a code YouTube does not know is answered
/// with fifty songs that have nothing to do with it: one of them was kept for good, before any
/// search. Each video is looked at once. Only for what nobody chose by hand: the caller knows.
pub async fn check_match<E: Env>(track_id: &str, meta: &SpotifyTrackMeta) -> bool {
    let Some(video) = get_alternative_track(track_id) else { return false };
    if checked().get(track_id) == Some(&video) {
        return false;
    }
    let Ok(found) = crate::youtube::ytmusic::ytm_track(&video).await else { return false };
    let found = YouTubeTrack {
        id: found.video_id,
        song: false,
        title: found.title,
        author: found.artists.into_iter().map(|a| a.name).collect::<Vec<_>>().join(", "),
        duration_sec: found.duration_sec,
        thumbnail_url: String::new(),
    };
    settle_match::<E>(track_id, &video, meta, &found)
}

fn settle_match<E: Env>(track_id: &str, video: &str, meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    let another_version = same_title(meta, found) && !same_version(meta, found);
    if !another_version && (likely(meta, found) || could_be(meta, found) || other_script(meta, found)) {
        let mut seen = checked();
        seen.insert(track_id.to_string(), video.to_string());
        keep::<E>(CHECKED_KEY, seen.clone());
        return false;
    }
    let mappings = YOUTUBE_MAPPINGS.get_or_init(Default::default);
    let mut held = mappings.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    // Chosen meanwhile: not the one looked at.
    if held.get(track_id).map(String::as_str) != Some(video) {
        return false;
    }
    held.remove(track_id);
    keep::<E>(schema::MAPPINGS_KEY, held.clone());
    log_info!("[Mappings] '{}' is not {}: let go of {}", found.title, meta.name, video);
    true
}

// Background queue updates (pre-buffering task)
pub fn update_playback_queue<E: Env>(track_ids: Vec<String>) {
    let cache_dir = match CACHE_DIR.get() {
        Some(dir) => dir.clone(),
        None => return,
    };

    E::exec_concurrent(async move {
        // Pre-buffer up to next 3 tracks in queue
        let tracks_to_buffer = track_ids.iter().take(3);
        for track_id in tracks_to_buffer {
            // Resolve YouTube URL to cache the mapping
            let _ = resolve_youtube_id::<E>(track_id, &cache_dir).await;
        }
    });
}

/// One lock per track being resolved right now.
///
/// Measured in 4.0: playing a track and pre-buffering the queue asked for the same song at the same
/// moment, and both ran the whole YouTube Music search — 3.9 s each, twice. The second caller now
/// waits for the first and then finds the mapping it stored.
fn in_flight(track_id: &str) -> std::sync::Arc<tokio::sync::Mutex<()>> {
    static LOCKS: OnceLock<Mutex<HashMap<String, std::sync::Arc<tokio::sync::Mutex<()>>>>> = OnceLock::new();
    let mut map = LOCKS.get_or_init(|| Mutex::new(HashMap::new())).lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    // Bounded: entries nobody holds any more are dropped as new ones arrive.
    if map.len() > 64 {
        map.retain(|_, lock| std::sync::Arc::strong_count(lock) > 1);
    }
    map.entry(track_id.to_string()).or_default().clone()
}

/// The video of a registered track, or why there is none, to be read by a person.
pub async fn resolve_youtube_id<E: Env>(track_id: &str, cache_dir: &str) -> Result<String, String> {
    let lock = in_flight(track_id);
    let _held = lock.lock().await;

    // Check if we already have an alternative YT ID mapped
    let alt = get_alternative_track(track_id);
    if let Some(yt_id) = alt {
        log_info!("[Resolver] Using mapped YT id={} for spotify_id={}", yt_id, track_id);
        return Ok(yt_id);
    }

    // Find registered metadata
    let meta = {
        let meta_lock = TRACK_METADATA.get_or_init(|| Mutex::new(HashMap::new()));
        let lock = meta_lock.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let m = lock.get(track_id).cloned();
        if m.is_none() {
            log_info!("[Resolver] No metadata registered for track_id={}", track_id);
        }
        m.ok_or("nothing is known about the song")?
    };

    let for_now = FOR_NOW.get_or_init(Default::default);
    if let Some(id) = for_now.lock().unwrap_or_else(std::sync::PoisonError::into_inner).get(track_id) {
        return Ok(id.clone());
    }

    let (best_match, sure) = look_for(&meta, cache_dir).await?;
    log_info!("[Resolver] Best match: id={} title='{}'", best_match.id, best_match.title);

    // Cache the mapping in memory and storage — but only a match made knowing the duration. The
    // store is read before any search and never second-guessed, so a guess made from the name alone
    // became permanent: a download that came in without the duration matched ADÉLA's "Nicole
    // Kidman" to its 7-second trailer, and from then on both downloads and playback got the trailer.
    if sure && should_remember_match(&meta) {
        set_alternative_track::<E>(track_id.to_string(), best_match.id.clone());
    } else {
        log_info!("[Resolver] Not remembering an unsure match for {}", track_id);
        for_now.lock().unwrap_or_else(std::sync::PoisonError::into_inner).insert(track_id.to_string(), best_match.id.clone());
    }
    Ok(best_match.id)
}

/// The video a song would have if it were looked for now, and whether it is surely it. Whatever is kept for it is neither
/// read nor changed: a person looks at this one first.
pub async fn look_for(meta: &SpotifyTrackMeta, cache_dir: &str) -> Result<(YouTubeTrack, bool), String> {
    let scraper = crate::youtube::scraper::YouTubeScraper::new_with_cache(cache_dir);
    find_video(meta, |place, query| {
        let scraper = &scraper;
        async move {
            match place {
                Place::Music => scraper.search(&query).await.map_err(|e| e.to_string()),
                Place::Videos => scraper.search_videos(&query).await.map_err(|e| e.to_string()),
            }
        }
    })
    .await
}

/// Where a song is looked for.
#[derive(Clone, Copy, Debug, PartialEq)]
enum Place {
    Music,
    /// All of YouTube: YouTube Music is not offered in every country.
    Videos,
}

/// The video of a song, and whether it surely is that song. In order: YouTube Music by ISRC (the most
/// precise, but a code it does not know is answered with fifty songs that have nothing to do with it),
/// YouTube Music by name, YouTube by name. The first sure one is it; else, the best that at least
/// shares the title or the artist.
async fn find_video<F, Fut>(meta: &SpotifyTrackMeta, search: F) -> Result<(YouTubeTrack, bool), String>
where
    F: Fn(Place, String) -> Fut,
    Fut: std::future::Future<Output = Result<Vec<YouTubeTrack>, String>>,
{
    let by_name = format!("{} {}", meta.name, meta.artists.join(" "));
    // The code and the name at once: a code YouTube does not know took a whole search before the name was even asked.
    let (by_code, by_name_there) = tokio::join!(
        async {
            if meta.isrc.is_empty() { Ok(Vec::new()) } else { search(Place::Music, meta.isrc.clone()).await }
        },
        search(Place::Music, by_name.clone()),
    );
    let mut finds = Finds::default();
    if let Some(best) = finds.look(meta, by_code).or_else(|| finds.look(meta, by_name_there)) {
        return Ok((best, true));
    }
    if let Some(best) = finds.look(meta, search(Place::Videos, by_name).await) {
        return Ok((best, true));
    }
    if let Some(best) = match_best_track(meta, &finds.close) {
        let good = worth_keeping(meta, &best);
        return Ok((best, good));
    }
    match (match_best_track(meta, &finds.maybe), finds.failure) {
        (Some(best), _) => Ok((best, false)),
        (None, Some(why)) => Err(format!("YouTube could not be searched: {why}")),
        (None, None) => Err("not found on YouTube".into()),
    }
}

/// What the searches gave that is not surely the song.
#[derive(Default)]
struct Finds {
    close: Vec<YouTubeTrack>,
    maybe: Vec<YouTubeTrack>,
    failure: Option<String>,
}

impl Finds {
    /// The song if it is surely in `answer`; what else there is stays here.
    fn look(&mut self, meta: &SpotifyTrackMeta, answer: Result<Vec<YouTubeTrack>, String>) -> Option<YouTubeTrack> {
        let results = match answer {
            Ok(results) => results,
            Err(why) => {
                log_info!("[Resolver] Search failed: {why}");
                self.failure = Some(why);
                return None;
            }
        };
        log_info!("[Resolver] Search returned {} results", results.len());
        let (sure, rest): (Vec<_>, Vec<_>) = results
            .into_iter()
            // The artist's own recording, some seconds off, is not improved by a stranger's video with the exact length.
            .partition(|r| is_the_song(meta, r) || (r.song && worth_keeping(meta, r) && same_version(meta, r)));
        for r in rest {
            if likely(meta, &r) {
                self.close.push(r);
            } else if could_be(meta, &r) {
                self.maybe.push(r);
            }
        }
        match_best_track(meta, &sure)
    }
}

fn seconds_apart(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> Option<u32> {
    (meta.duration_ms > 0 && found.duration_sec > 0).then(|| (meta.duration_ms / 1000).abs_diff(found.duration_sec))
}

/// A video that does not say how long it is agrees with nothing, unless nothing is known of the song either.
fn within(meta: &SpotifyTrackMeta, found: &YouTubeTrack, seconds: u32) -> bool {
    seconds_apart(meta, found).map_or(meta.duration_ms == 0, |s| s <= seconds)
}

/// It is the song, and there is nothing better to look for: its artist, its length, its version, and its title unless the
/// two are in scripts that cannot be compared (夜に駆ける and "Racing into the Night").
fn is_the_song(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    (same_title(meta, found) || other_script(meta, found))
        && same_artist(meta, found)
        && within(meta, found, 4)
        && same_version(meta, found)
}

/// Two of title, artist and length agree, and the length is not another recording's. It plays when no search has better:
/// "Seems Easy" is on YouTube as "Always With Me", by its artist and with its length (2026-12-30, checked by ear).
fn likely(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    let apart = seconds_apart(meta, found);
    if apart.is_some_and(|s| s > 60) || !same_version(meta, found) {
        return false;
    }
    let agree = [same_title(meta, found), same_artist(meta, found), apart.is_some_and(|s| s <= 4)];
    agree.iter().filter(|a| **a).count() >= 2
}

/// Whether one of the [`likely`], the best of everything found, is kept for good: its title and its artist, a little longer or
/// shorter, as a video with its first and last seconds is.
fn worth_keeping(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    same_title(meta, found) && same_artist(meta, found) && within(meta, found, 10)
}

/// What a title says it is, when it is not the song as it was released. "Remaster" and "radio edit" are the song.
fn versions(title: &str, but_for: &str) -> std::collections::BTreeSet<&'static str> {
    const SAID: &[(&str, &[&str])] = &[
        ("live", &["live", "en vivo", "en directo", "ao vivo", "dal vivo", "unplugged", "ライブ"]),
        ("remix", &["remix", "rmx", "bootleg", "mashup"]),
        ("acoustic", &["acoustic", "acustico", "acustica", "unplugged"]),
        ("fast", &["sped up", "spedup", "speed up", "nightcore"]),
        ("slow", &["slowed"]),
        ("instrumental", &["instrumental", "karaoke", "backing track", "off vocal", "カラオケ"]),
        ("cover", &["cover", "tribute", "カバー", "커버", "翻唱", "歌ってみた", "弾いてみた"]),
        ("demo", &["demo"]),
        ("8d", &["8d"]),
        ("extended", &["extended", "1 hour", "loop"]),
    ];
    // Hyphens part words here: "Sped-Up" is two.
    let words = |text: &str| format!(" {} ", clean_text(&text.replace(['-', '_', '/', '|'], " ")).split_whitespace().collect::<Vec<_>>().join(" "));
    let (title, but_for) = (words(title), words(but_for));
    SAID.iter()
        .filter(|(_, ways)| {
            ways.iter().any(|w| {
                let there = |text: &str| if w.is_ascii() { text.contains(&format!(" {w} ")) } else { text.contains(w) };
                there(&title) && !there(&but_for)
            })
        })
        .map(|(tag, _)| *tag)
        .collect()
}

/// Whether both say to be the same version. A band called Live does not make its songs live ones.
fn same_version(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    let artists = format!("{} {}", meta.artists.join(" "), found.author);
    versions(&meta.name, &artists) == versions(&found.title, &artists)
}

/// What plays when nothing surely is the song: its title, or its artist with much the same length.
/// "Seems Easy" lasts 4:46, and without the last part its artists' 2:15 "Astronomia" would do.
fn could_be(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    same_title(meta, found) || (same_artist(meta, found) && seconds_apart(meta, found).is_none_or(|s| s <= 15))
}

/// Whether one is written in Latin letters and the other is not: their names cannot be compared.
fn other_script(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    let latin = |s: &str| clean_text(s).chars().any(|c| c.is_ascii_alphabetic());
    latin(&meta.name) != latin(&found.title)
}

/// Whether two thirds of the words of the song's name (both, if it has two), without its "(…)" and " - …", are in the video's title.
fn same_title(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    let bare = meta.name.split(" - ").next().unwrap_or_default().split(['(', '[']).next().unwrap_or_default();
    let mut name = clean_text(bare);
    if name.trim().is_empty() {
        name = clean_text(&meta.name);
    }
    let title = clean_text(&found.title);
    let there: HashSet<&str> = title.split_whitespace().collect();
    let words: Vec<&str> = name.split_whitespace().collect();
    let shared = words.iter().filter(|w| there.contains(*w)).count();
    // A name of symbols alone ("÷") says nothing either way.
    !words.is_empty() && ((shared * 3 >= words.len() * 2 && (words.len() > 2 || shared == words.len())) || title.contains(name.trim()))
}

fn same_artist(meta: &SpotifyTrackMeta, found: &YouTubeTrack) -> bool {
    let there = format!(" {} {} ", clean_text(&found.author), clean_text(&found.title));
    meta.artists.iter().map(|a| clean_text(a)).any(|a| {
        let a = a.trim();
        // Whole words, but for a channel that runs them together ("TwoFeetVEVO").
        !a.is_empty() && (there.contains(&format!(" {a} ")) || clean_text(&found.author).starts_with(&a.replace(' ', "")))
    })
}

/// Only a match that could check the length is worth keeping for good.
fn should_remember_match(meta: &SpotifyTrackMeta) -> bool {
    meta.duration_ms > 0
}

fn match_best_track(meta: &SpotifyTrackMeta, results: &[YouTubeTrack]) -> Option<YouTubeTrack> {
    if results.is_empty() {
        return None;
    }

    let clean_spotify_name = clean_text(&meta.name);
    // Pre-compute HashSet for O(1) word lookup (BUG-16 optimization)
    let spotify_words: std::collections::HashSet<&str> = clean_spotify_name.split_whitespace().collect();

    struct ArtistMeta {
        clean: String,
        words: Vec<String>,
    }
    let precomputed_artists: Vec<ArtistMeta> = meta.artists.iter().map(|artist| {
        let clean = clean_text(artist);
        let words = clean.split_whitespace().map(|s| s.to_string()).collect();
        ArtistMeta { clean, words }
    }).collect();

    let mut best_track: Option<YouTubeTrack> = None;
    let mut best_score = -1;

    for (i, yt_track) in results.iter().enumerate() {
        let mut score = 0;
        let clean_yt_title = clean_text(&yt_track.title);
        let yt_words: HashSet<&str> = clean_yt_title.split_whitespace().collect();

        // Exact match
        if clean_yt_title.contains(&clean_spotify_name) {
            score += 50;
        }

        // Word overlap for title (O(1) lookup with HashSet)
        for word in &spotify_words {
            if yt_words.contains(word) {
                score += 5;
            } else if clean_yt_title.contains(word) {
                score += 2;
            }
        }

        // Artist matching
        for artist_meta in &precomputed_artists {
            // Check if artist name is in title
            if clean_yt_title.contains(&artist_meta.clean) {
                score += 20;
            } else {
                for word in &artist_meta.words {
                    if yt_words.contains(word.as_str()) {
                        score += 3;
                    }
                }
            }

            // Check if artist name is in channel name
            let clean_author = clean_text(&yt_track.author);
            if clean_author.contains(&artist_meta.clean) {
                score += 40;
            } else {
                for word in &artist_meta.words {
                    if clean_author.contains(word.as_str()) {
                        score += 3;
                    }
                }
            }
        }

        // The recording itself before somebody's video of it, which has the title as well, and often a scene before the song.
        if yt_track.song {
            score += 35;
        } else if yt_words.contains("audio") || yt_words.contains("lyrics") || yt_words.contains("lyric") {
            score += 10;
        }

        if !same_version(meta, yt_track) {
            score -= 40;
        }

        // Duration matching
        if meta.duration_ms > 0 && yt_track.duration_sec > 0 {
            let spotify_dur_sec = meta.duration_ms / 1000;
            let yt_dur_sec = yt_track.duration_sec;
            let diff = (spotify_dur_sec as i32 - yt_dur_sec as i32).abs();
            if diff <= 4 {
                score += 35;
            } else if diff <= 10 {
                score += 15;
            } else if diff > 60 {
                score -= 100;
            } else if diff > 30 {
                score -= 50;
            }
        }

        // Search rank baseline bonus
        if i == 0 {
            score += 20;
        } else if i == 1 {
            score += 10;
        } else if i == 2 {
            score += 5;
        }

        log_info!("[Resolver] Scoring: '{}' by '{}' -> Score: {}", yt_track.title, yt_track.author, score);

        if score > best_score {
            best_score = score;
            best_track = Some(yt_track.clone());
        }
    }

    best_track.or_else(|| results.first().cloned())
}

/// Lowercase letters, digits and spaces, without accents: *Jóga* and a video titled "Joga" are the
/// same name, and comparing them with the accent on cost the right video its title points.
fn clean_text(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.to_lowercase().chars().filter(|c| c.is_alphanumeric() || c.is_whitespace()) {
        if c.is_ascii() || c.is_whitespace() {
            out.push(c);
        } else {
            out.push_str(&crate::search::fold(c.encode_utf8(&mut [0; 4])));
        }
    }
    out
}

// `load_mappings_from_disk` / `save_mappings_to_disk` were removed in 3.0. Mappings now live under
// `env::schema::MAPPINGS_KEY` in versioned storage, with atomic writes; the one remaining read of
// the old loose file is the v0 → v1 migration in `env::schema`.

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::youtube::models::YouTubeTrack;

    // ============================================================================================
    // This file was at 0 %, and it holds the decision that picks WHICH VIDEO PLAYS. When the matcher
    // is wrong the app does not fail — it plays the wrong recording, or a live version, or a
    // fourteen-minute "extended mix" of a three-minute song. That is the least visible way for a
    // music player to be broken, and the only way to hold it still is a test.
    //
    // The mappings use process-wide statics, so every test here uses ids of its own rather than
    // relying on an order the test runner does not promise.
    // ============================================================================================

    fn yt(id: &str, title: &str, author: &str, seconds: u32) -> YouTubeTrack {
        YouTubeTrack {
            id: id.into(),
            title: title.into(),
            author: author.into(),
            duration_sec: seconds,
            thumbnail_url: String::new(),
            song: false,
        }
    }

    fn meta(name: &str, artists: &[&str], seconds: u32) -> SpotifyTrackMeta {
        SpotifyTrackMeta {
            name: name.into(),
            artists: artists.iter().map(|a| a.to_string()).collect(),
            duration_ms: seconds * 1000,
            isrc: String::new(),
        }
    }

    async fn find(m: &SpotifyTrackMeta, music: &[(&str, Vec<YouTubeTrack>)], videos: Vec<YouTubeTrack>) -> Result<(String, bool), String> {
        find_video(m, |place, query| {
            let answer = match place {
                Place::Music => music.iter().find(|(q, _)| *q == query).map(|(_, r)| r.clone()).ok_or("HTTP 403".to_string()),
                Place::Videos => Ok(videos.clone()),
            };
            async move { answer }
        })
        .await
        .map(|(v, sure)| (v.id, sure))
    }

    fn cities() -> SpotifyTrackMeta {
        SpotifyTrackMeta { isrc: "QM24S2306007".into(), ..meta("Cities", &["Two Feet", "Toby Mai"], 196) }
    }

    /// What YouTube Music answers to an ISRC it does not know, as seen on 2026-12-28.
    fn nothing_to_do_with_it() -> Vec<YouTubeTrack> {
        vec![yt("a", "La La La (Brazil 2014)", "Shakira", 197), yt("b", "Kawasaki", "Beny Jr", 194)]
    }

    #[tokio::test]
    async fn an_isrc_nobody_knows_is_looked_for_by_name() {
        let right = yt("right", "Cities", "Two Feet, Toby Mai", 196);
        let music = [("QM24S2306007", nothing_to_do_with_it()), ("Cities Two Feet Toby Mai", vec![right.clone()])];
        assert_eq!(find(&cities(), &music, vec![]).await, Ok(("right".into(), true)));
        let empty = [("QM24S2306007", vec![]), ("Cities Two Feet Toby Mai", vec![right])];
        assert_eq!(find(&cities(), &empty, vec![]).await, Ok(("right".into(), true)));
    }

    #[tokio::test]
    async fn without_youtube_music_all_of_youtube_is_searched() {
        let video = yt("video", "Two Feet & Toby Mai - Cities (Lyrics)", "Vibes", 197);
        // Its artists are in the title: who uploaded it says nothing.
        assert_eq!(find(&cities(), &[], vec![video]).await, Ok(("video".into(), true)));
    }

    #[tokio::test]
    async fn nothing_found_says_so_and_a_search_that_failed_says_why() {
        let none = [("QM24S2306007", nothing_to_do_with_it()), ("Cities Two Feet Toby Mai", vec![])];
        assert_eq!(find(&cities(), &none, vec![]).await, Err("not found on YouTube".into()));
        assert!(find(&cities(), &[], vec![]).await.unwrap_err().contains("HTTP 403"));
    }

    #[tokio::test]
    async fn an_unsure_match_plays_but_is_not_kept() {
        let live = yt("live", "Cities", "Somebody Else", 230);
        let music = [("QM24S2306007", vec![]), ("Cities Two Feet Toby Mai", vec![live])];
        assert_eq!(find(&cities(), &music, vec![]).await, Ok(("live".into(), false)));
    }

    #[tokio::test]
    async fn another_song_by_the_same_artists_is_not_a_last_resort() {
        let song = meta("Seems Easy", &["Miguel Carvena", "Btrenta Classic"], 286);
        let other = yt("coffin", "Astronomia", "Btrenta Classic, miguel carvena", 135);
        assert!(find(&song, &[], vec![other.clone()]).await.is_err());
        // Under another title, but it is this recording: 2026-12-30, checked by ear.
        let same = yt("bm4kn_B7bfc", "Always With Me", "Miguel Carvena", 283);
        assert_eq!(find(&song, &[], vec![other, same]).await, Ok(("bm4kn_B7bfc".into(), false)));
    }

    #[tokio::test]
    async fn a_kept_video_that_is_plainly_another_song_is_let_go() {
        let _guard = mock::lock_and_reset();
        let song = meta("Seems Easy", &["Miguel Carvena", "Btrenta Classic"], 286);
        set_alternative_track::<MockEnv>("old-wrong".into(), "V1".into());
        let nothing = yt("V1", "Sinna Fi Real", "RajahWild, Sulfa Ge", 201);
        assert!(settle_match::<MockEnv>("old-wrong", "V1", &song, &nothing));
        assert!(get_alternative_track("old-wrong").is_none());

        set_alternative_track::<MockEnv>("old-right".into(), "V2".into());
        let right = yt("V2", "Always With Me", "Miguel Carvena", 283);
        assert!(!settle_match::<MockEnv>("old-right", "V2", &song, &right));
        assert_eq!(get_alternative_track("old-right").as_deref(), Some("V2"));

        // Names that cannot be compared are not a reason, and neither is one changed meanwhile.
        let kana = yt("V2", "六兆年と一夜物語", "kemu", 240);
        assert!(!settle_match::<MockEnv>("old-right", "V2", &meta("Rokuchounen", &["glutamine"], 216), &kana));
        assert!(!settle_match::<MockEnv>("old-right", "V1", &song, &nothing));
    }

    #[test]
    fn a_song_is_told_by_two_of_title_artist_and_length() {
        // The title in another script, or with what only one of the two adds.
        assert!(is_the_song(&meta("夜に駆ける", &["YOASOBI"], 261), &yt("1", "Racing into the Night", "YOASOBI", 261)));
        assert!(is_the_song(&meta("Heroes - 2017 Remaster", &["David Bowie"], 371), &yt("2", "Heroes", "David Bowie", 368)));
        let vevo = yt("3", "Cities", "TwoFeetVEVO", 205);
        assert!(likely(&meta("Cities", &["Two Feet"], 196), &vevo) && worth_keeping(&meta("Cities", &["Two Feet"], 196), &vevo));
        // An hour of it is not it, and an artist called "ON" is not in every word that has those letters.
        assert!(!likely(&meta("Cities", &["Two Feet"], 196), &yt("4", "Cities 1 hour", "Two Feet", 3600)));
        assert!(!same_artist(&meta("X", &["ON"], 1), &yt("5", "Long song", "Someone", 1)));
    }

    #[test]
    fn another_version_is_never_surely_the_song() {
        let song = meta("Song", &["Band"], 200);
        for (title, author, seconds) in [
            ("Song (Live at Wembley)", "Band", 240),
            ("Song (Sped-Up)", "Band", 165),
            ("Song (Instrumental)", "Band", 200),
            ("Song - Acoustic", "Band", 200),
        ] {
            let other = yt("x", title, author, seconds);
            assert!(!is_the_song(&song, &other) && !likely(&song, &other), "{title}");
        }
        assert!(!likely(&meta("Song - Acoustic", &["Band"], 200), &yt("x", "Song", "Band", 215)));
        assert!(!likely(&meta("Bad Blood", &["Band"], 200), &yt("x", "Bad Day", "Band", 230)));
        // It may play, for want of a better one, and it is not kept.
        let anothers = yt("x", "Song", "Somebody", 201);
        assert!(likely(&song, &anothers) && !is_the_song(&song, &anothers) && !worth_keeping(&song, &anothers));

        assert!(is_the_song(&meta("Song - Live", &["Band"], 200), &yt("x", "Song (Live at Wembley)", "Band", 201)));
        assert!(is_the_song(&meta("Song - 2011 Remaster", &["Band"], 200), &yt("x", "Song", "Band", 201)));
        assert!(is_the_song(&meta("Lightning Crashes", &["Live"], 325), &yt("x", "Live - Lightning Crashes", "LiveVEVO", 325)));
        assert!(is_the_song(&meta("Live Forever", &["Oasis"], 276), &yt("x", "Oasis - Live Forever", "Oasis", 277)));
        assert!(is_the_song(&meta("Discover", &["Band"], 200), &yt("x", "Discover", "Band", 200)));
    }

    #[test]
    fn the_recording_goes_before_the_video_of_it() {
        let wanted = meta("Song", &["Band"], 200);
        let video = yt("video", "Band - Song (Official Music Video)", "Band", 203);
        let song = YouTubeTrack { song: true, ..yt("song", "Song", "Band", 200) };
        assert_eq!(match_best_track(&wanted, &[video, song]).unwrap().id, "song");
    }

    #[tokio::test]
    async fn a_kept_video_of_another_version_is_let_go() {
        let _guard = mock::lock_and_reset();
        set_alternative_track::<MockEnv>("live-kept".into(), "L".into());
        assert!(settle_match::<MockEnv>("live-kept", "L", &meta("Song", &["Band"], 200), &yt("L", "Song (Live)", "Band", 215)));
    }

    #[test]
    fn cleaning_keeps_the_words_and_drops_everything_else() {
        // Punctuation is what differs between "Song (Remastered)" and "Song - Remastered", and
        // comparing raw titles makes those two look like different songs.
        assert_eq!(clean_text("Don't Stop Me Now!"), "dont stop me now");
        assert_eq!(clean_text("Song — Remastered (2011)"), "song  remastered 2011");
        assert_eq!(clean_text("ABBA"), "abba");
        assert_eq!(clean_text("Jóga"), clean_text("JOGA"));
        assert_eq!(clean_text("さくら"), "さくら");
    }

    #[test]
    fn nothing_to_choose_from_is_no_choice_rather_than_a_panic() {
        assert!(match_best_track(&meta("Whatever", &["Someone"], 200), &[]).is_none());
    }

    #[test]
    fn the_right_song_by_the_right_artist_wins_over_a_title_that_merely_contains_it() {
        let wanted = meta("Smooth", &["Santana"], 300);
        let results = vec![
            yt("wrong", "Smooth Criminal", "Michael Jackson", 250),
            yt("right", "Smooth", "Santana", 298),
        ];
        let picked = match_best_track(&wanted, &results).expect("something must be picked");
        assert_eq!(picked.id, "right");
    }

    #[test]
    fn a_duration_that_is_nowhere_near_loses_to_one_that_matches() {
        // The failure a person notices immediately: an hour-long "full album" upload that happens to
        // have the song's name in its title.
        let wanted = meta("Clocks", &["Coldplay"], 307);
        let results = vec![
            yt("album", "Coldplay - Clocks (Full Album)", "Coldplay", 3_100),
            yt("song", "Coldplay - Clocks", "Coldplay", 305),
        ];
        let picked = match_best_track(&wanted, &results).unwrap();
        assert_eq!(picked.id, "song");
    }

    #[test]
    fn a_choice_is_still_made_when_nothing_matches_well() {
        // Returning nothing means the track cannot play at all. A poor match that plays beats a
        // perfect match that does not exist, so the matcher must always answer with something when
        // it was given something.
        let wanted = meta("Something Very Specific", &["An Artist"], 200);
        let results = vec![yt("only", "Completely Unrelated", "Nobody", 999)];
        assert!(match_best_track(&wanted, &results).is_some());
    }

    #[tokio::test]
    async fn a_hint_beats_everything_because_the_caller_already_knows() {
        let _guard = mock::lock_and_reset();
        let answer =
            resolve_youtube_id_direct::<MockEnv>("spotify-hint", Some("HINTED_ID"), "/tmp").await;
        assert_eq!(answer.as_deref(), Ok("HINTED_ID"));
    }

    #[tokio::test]
    async fn a_mapping_the_user_chose_by_hand_beats_the_automatic_match() {
        // The whole point of "pick a different version": if the resolver could override it, the
        // choice would look like it did nothing.
        let _guard = mock::lock_and_reset();
        set_alternative_track::<MockEnv>("spotify-manual".into(), "CHOSEN_BY_HAND".into());

        assert_eq!(
            get_alternative_track("spotify-manual").as_deref(),
            Some("CHOSEN_BY_HAND")
        );
        let answer = resolve_youtube_id_direct::<MockEnv>("spotify-manual", None, "/tmp").await;
        assert_eq!(answer.as_deref(), Ok("CHOSEN_BY_HAND"));
    }

    #[test]
    fn a_match_made_without_a_duration_is_not_kept() {
        let meta = |duration_ms| SpotifyTrackMeta {
            name: "Nicole Kidman".into(),
            artists: vec!["ADÉLA".into()],
            duration_ms,
            isrc: String::new(),
        };
        assert!(!should_remember_match(&meta(0)));
        assert!(should_remember_match(&meta(181_000)));
    }

    #[test]
    fn a_track_nobody_mapped_has_no_mapping() {
        assert!(get_alternative_track("spotify-never-mapped").is_none());
    }

    #[test]
    fn registering_metadata_makes_a_track_resolvable_later() {
        register_track_meta(
            "spotify-meta".into(),
            "A Song".into(),
            vec!["An Artist".into()],
            210_000,
            "ISRC123".into(),
        );
        let store = TRACK_METADATA.get().expect("registering must create the store");
        let held = store.lock().unwrap();
        let entry = held.get("spotify-meta").expect("the track must be there");
        assert_eq!(entry.name, "A Song");
        assert_eq!(entry.duration_ms, 210_000);
        assert_eq!(entry.isrc, "ISRC123");
    }
}

#[cfg(test)]
mod live {
    use super::*;
    use crate::env::android::AndroidEnv;

    /// `cargo test --lib live_song -- --ignored --nocapture`, with SONG="name|artist, artist|seconds|isrc".
    #[tokio::test]
    #[ignore = "network: asks YouTube itself"]
    async fn live_song() {
        let song = std::env::var("SONG").expect("SONG");
        let p: Vec<&str> = song.split('|').collect();
        let dir = std::env::temp_dir().join("rustify_live_song");
        std::fs::create_dir_all(&dir).unwrap();
        let artists = p[1].split(", ").map(str::to_owned).collect();
        register_track_meta("live".into(), p[0].into(), artists, p[2].parse::<u32>().unwrap() * 1000, p[3].into());
        let started = std::time::Instant::now();
        let id = resolve_youtube_id::<AndroidEnv>("live", dir.to_str().unwrap()).await;
        println!("{:?} video {id:?}", started.elapsed());
        let all = crate::youtube::scraper::YouTubeScraper::new_with_cache(dir.to_str().unwrap());
        for v in all.search_videos(&format!("{} {}", p[0], p[1])).await.expect("YouTube's own search").iter().take(4) {
            println!("  {v:?}");
        }
        let prefs = crate::youtube::innertube::AudioPrefs { prefer: "aac".into(), max_kbps: 0 };
        let audio = crate::youtube::innertube::resolve_audio::<AndroidEnv>(&id.expect("a video"), &prefs).await;
        println!("{:?} {audio:?}", started.elapsed());
        audio.expect("audio");
    }
}
