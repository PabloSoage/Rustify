// core_engine/src/youtube/ytmusic.rs
//
// YouTube Music (E40) — browse/search bridge on top of RustyPipe 0.11.4.
//
// API surface used (verified against docs.rs/rustypipe/0.11.4):
//   - RustyPipeQuery::music_search_tracks(q)   -> MusicSearchResult<TrackItem>
//   - RustyPipeQuery::music_search_albums(q)    -> MusicSearchResult<AlbumItem>
//   - RustyPipeQuery::music_search_artists(q)   -> MusicSearchResult<ArtistItem>
//   - RustyPipeQuery::music_search_playlists(q, community: bool) -> MusicSearchResult<MusicPlaylistItem>
//   - RustyPipeQuery::music_album(id)           -> MusicAlbum   (tracks: Vec<TrackItem>)
//   - RustyPipeQuery::music_artist(id, all_albums: bool) -> MusicArtist (header_image, tracks, albums)
//   - RustyPipeQuery::music_playlist(id)        -> MusicPlaylist (tracks: Paginator<TrackItem>)
//   - RustyPipeQuery::music_details(id)         -> TrackDetails  (track: TrackItem)
//
// Field references (verified):
//   TrackItem { id: String, name: String, duration: Option<u32>, cover: Vec<Thumbnail>,
//               artists: Vec<ArtistId>, album: Option<AlbumId> }
//   ArtistId  { id: Option<String>, name: String }
//   AlbumId   { id: String, name: String }
//   AlbumItem { id: String, name: String, cover: Vec<Thumbnail>, year: Option<u16> }
//   ArtistItem{ id: String, name: String, avatar: Vec<Thumbnail> }
//   MusicPlaylistItem { id, name, thumbnail: Vec<Thumbnail>, channel: Option<ChannelId> }
//   ChannelId { id: String, name: String }
//   Thumbnail { url, width, height }
//
// NOTE: RustyPipe's TrackItem exposes no explicit flag, so `is_explicit` is always
// `false` (the Kotlin model keeps the field for forward-compat but the UI hides the
// badge when false).

use super::models::*;
use super::scraper::get_client;
use rustypipe::model::{AlbumItem, ArtistItem, MusicGenreSection, MusicPlaylistItem, TrackItem};

/// Ceiling on any single `rustypipe` call.
///
/// `rustypipe` is the one declared exception to the `Env` rule (see `env/mod.rs`): it carries its
/// own HTTP client, so none of the timeouts the rest of the engine sets reach it. Being a declared
/// exception is fine; being unbounded is not — "a request that never returns on a slow connection"
/// is point N's failure mode, and it does not care that the request was made by a third party.
///
/// This bounds it from the outside, which is the half that can be done without owning its client.
/// The other half — actually routing it through `Env` — needs an injection point the crate may not
/// have, and guessing at an API that cannot be checked from here is how a build breaks twice.
const YTM_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(20);

/// Runs a `rustypipe` call under [`YTM_TIMEOUT`], turning "hangs forever" into "gave up".
///
/// `None` on timeout, so every caller degrades exactly the way it already does when a section fails.
pub(crate) async fn bounded<T>(
    what: &str,
    call: impl std::future::Future<Output = T>,
) -> Option<T> {
    match tokio::time::timeout(YTM_TIMEOUT, call).await {
        Ok(value) => Some(value),
        Err(_) => {
            eprintln!("[YTM] {what} timed out after {YTM_TIMEOUT:?}");
            None
        }
    }
}

/// Map a RustyPipe `TrackItem` into our JNI `YtmTrack`.
pub(crate) fn map_track(t: &TrackItem) -> YtmTrack {
    YtmTrack {
        video_id: t.id.clone(),
        title: t.name.clone(),
        artists: t
            .artists
            .iter()
            .map(|a| YtmArtistRef {
                id: a.id.clone().unwrap_or_default(),
                name: a.name.clone(),
            })
            .collect(),
        album_id: t.album.as_ref().map(|a| a.id.clone()),
        duration_sec: t.duration.unwrap_or(0),
        thumbnail_url: t.cover.last().map(|c| c.url.clone()).unwrap_or_default(),
        is_explicit: false, // RustyPipe TrackItem exposes no explicit flag.
    }
}

/// Map a RustyPipe `AlbumItem` into our JNI `YtmAlbumSlim`.
pub(crate) fn map_album_slim(a: &AlbumItem) -> YtmAlbumSlim {
    YtmAlbumSlim {
        browse_id: a.id.clone(),
        title: a.name.clone(),
        year: a.year.map(|y| y as u32),
        thumbnail_url: a.cover.last().map(|c| c.url.clone()).unwrap_or_default(),
    }
}

/// Map a RustyPipe `ArtistItem` into our JNI `YtmArtistRef`.
fn map_artist_ref(a: &ArtistItem) -> YtmArtistRef {
    YtmArtistRef {
        id: a.id.clone(),
        name: a.name.clone(),
    }
}

/// Map a search `MusicPlaylistItem` into our JNI `YtmPlaylist` (tracks resolved lazily).
pub(crate) fn map_playlist_item(p: &MusicPlaylistItem) -> YtmPlaylist {
    YtmPlaylist {
        playlist_id: p.id.clone(),
        title: p.name.clone(),
        author: p.channel.as_ref().map(|ch| ch.name.clone()),
        thumbnail_url: p
            .thumbnail
            .last()
            .map(|c| c.url.clone())
            .unwrap_or_default(),
        tracks: vec![],
    }
}

/// Unified YTM search: tracks + albums + artists + playlists. Failures per section
/// degrade gracefully (that section stays empty) instead of aborting the whole search.
pub async fn ytm_search(query: &str) -> YtmSearchResults {
    let mut results = YtmSearchResults {
        tracks: vec![],
        albums: vec![],
        artists: vec![],
        playlists: vec![],
    };

    let rp = match get_client() {
        Ok(rp) => rp,
        Err(_) => return results,
    };

    if let Some(Ok(r)) = bounded("search_tracks", rp.query().music_search_tracks(query)).await {
        results.tracks = r.items.items.iter().map(map_track).collect();
    }
    if let Some(Ok(r)) = bounded("search_albums", rp.query().music_search_albums(query)).await {
        results.albums = r.items.items.iter().map(map_album_slim).collect();
    }
    if let Some(Ok(r)) = bounded("search_artists", rp.query().music_search_artists(query)).await {
        results.artists = r.items.items.iter().map(map_artist_ref).collect();
    }
    // `community = true` includes user-created playlists in the results.
    if let Some(Ok(r)) = bounded(
        "search_playlists",
        rp.query().music_search_playlists(query, true),
    )
    .await
    {
        results.playlists = r.items.items.iter().map(map_playlist_item).collect();
    }

    results
}

/// Only the songs a search finds, for whoever asks one after another.
pub async fn ytm_songs(query: &str) -> Vec<YtmTrack> {
    let Ok(rp) = get_client() else { return Vec::new() };
    match bounded("search_tracks", rp.query().music_search_tracks(query)).await {
        Some(Ok(r)) => r.items.items.iter().map(map_track).collect(),
        _ => Vec::new(),
    }
}

/// What a link that carries only a video id names. Someone is waiting to hear it, and the song plays
/// without its title too: past this it does.
const LINK_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(5);

/// One song by its video id: title, artists, length and cover.
pub async fn ytm_track(video_id: &str) -> Result<YtmTrack, String> {
    let rp = get_client().map_err(|e| e.to_string())?;
    let details = tokio::time::timeout(LINK_TIMEOUT, rp.query().music_details(video_id))
        .await
        .map_err(|_| format!("music_details timed out after {LINK_TIMEOUT:?}"))?
        .map_err(|e| e.to_string())?;
    Ok(linked_track(&details.track, video_id))
}

/// What YouTube Music plays after a song: its radio, the song itself left out.
pub async fn ytm_radio(video_id: &str) -> Result<Vec<YtmTrack>, String> {
    let rp = get_client().map_err(|e| e.to_string())?;
    match bounded("music_radio_track", rp.query().music_radio_track(video_id)).await {
        Some(Ok(p)) => Ok(p.items.iter().filter(|t| t.id != video_id).map(map_track).collect()),
        Some(Err(e)) => Err(e.to_string()),
        None => Err("music_radio_track timed out".into()),
    }
}

/// The id stays the link's: YouTube Music may answer with the same song's other upload (its video, or
/// its audio), and the one that was asked for is the one to play.
fn linked_track(found: &TrackItem, asked: &str) -> YtmTrack {
    YtmTrack {
        video_id: asked.to_string(),
        ..map_track(found)
    }
}

/// Resolve a full album (header + track list) from its browse id (e.g. `MPREb_...`).
pub async fn ytm_get_album(browse_id: &str) -> Option<YtmAlbum> {
    let rp = get_client().ok()?;
    let album = bounded("music_album", rp.query().music_album(browse_id))
        .await?
        .ok()?;
    Some(YtmAlbum {
        browse_id: album.id.clone(),
        title: album.name.clone(),
        artists: album
            .artists
            .iter()
            .map(|a| YtmArtistRef {
                id: a.id.clone().unwrap_or_default(),
                name: a.name.clone(),
            })
            .collect(),
        year: album.year.map(|y| y as u32),
        thumbnail_url: album
            .cover
            .last()
            .map(|c| c.url.clone())
            .unwrap_or_default(),
        // MusicAlbum::tracks is a plain Vec<TrackItem>.
        tracks: album
            .tracks
            .iter()
            .map(|t| {
                let mut track = map_track(t);
                // Album tracks often omit their own album ref; backfill for navigation.
                if track.album_id.is_none() {
                    track.album_id = Some(browse_id.to_string());
                }
                track
            })
            .collect(),
    })
}

/// Resolve an artist (header + top tracks + discography) from its channel id (`UC...`).
pub async fn ytm_get_artist(channel_id: &str) -> Option<YtmArtist> {
    let rp = get_client().ok()?;
    // all_albums = false → the concise artist page (top tracks + a subset of albums).
    let artist = bounded("music_artist", rp.query().music_artist(channel_id, false))
        .await?
        .ok()?;
    Some(YtmArtist {
        channel_id: artist.id.clone(),
        name: artist.name.clone(),
        // MusicArtist exposes the artist image as `header_image: Vec<Thumbnail>`.
        thumbnail_url: artist
            .header_image
            .last()
            .map(|c| c.url.clone())
            .unwrap_or_default(),
        top_tracks: artist.tracks.iter().map(map_track).collect(),
        albums: artist.albums.iter().map(map_album_slim).collect(),
    })
}

/// Resolve a remote YTM playlist (header + tracks) from its playlist id.
pub async fn ytm_get_playlist(playlist_id: &str) -> Option<YtmPlaylist> {
    let rp = get_client().ok()?;
    let pl = bounded("music_playlist", rp.query().music_playlist(playlist_id))
        .await?
        .ok()?;
    Some(YtmPlaylist {
        playlist_id: pl.id.clone(),
        title: pl.name.clone(),
        author: pl.channel.as_ref().map(|ch| ch.name.clone()),
        thumbnail_url: pl
            .thumbnail
            .first()
            .map(|c| c.url.clone())
            .unwrap_or_default(),
        // MusicPlaylist::tracks is a Paginator<TrackItem>; `.items` is the first page.
        tracks: pl.tracks.items.iter().map(map_track).collect(),
    })
}

// ─── Home (5.8) ──────────────────────────────────────────────────────────────────────────────────
//
// The home used to be built in Kotlin out of a dozen searches ("relax", "rock"...), all drawn the
// same way. YouTube Music's own home is made of its moods, a radio from what you play, its charts
// and its new releases, each drawn as its own kind of shelf, and rustypipe reads all of those:
// five requests, in parallel, instead of one search per row.

/// Tracks in a quick-picks shelf: five pages of four rows.
const QUICK_PICKS: usize = 20;

/// Items in any other shelf. New releases answer 160 albums and 100 videos; nobody scrolls that far
/// sideways, and every one is JSON to cross the bridge and a card to compose.
const SHELF_MAX: usize = 30;

pub(crate) fn map_artist_item(a: &ArtistItem) -> YtmArtistItem {
    YtmArtistItem {
        id: a.id.clone(),
        name: a.name.clone(),
        thumbnail_url: a.avatar.last().map(|c| c.url.clone()).unwrap_or_default(),
    }
}

fn shelf(id: &str, kind: &str) -> YtmHomeShelf {
    YtmHomeShelf {
        id: id.to_string(),
        title: String::new(),
        kind: kind.to_string(),
        tracks: vec![],
        albums: vec![],
        artists: vec![],
        playlists: vec![],
    }
}

fn has_items(s: &YtmHomeShelf) -> bool {
    !(s.tracks.is_empty() && s.albums.is_empty() && s.artists.is_empty() && s.playlists.is_empty())
}

/// The quick picks: a radio from the first seed (a video the person played), without the seed
/// itself, else the trending chart, so a first run is not empty.
fn quick_picks(seed: Option<&str>, radio: Vec<YtmTrack>, trending: &[YtmTrack]) -> YtmHomeShelf {
    let mut s = shelf("quick_picks", "quick_picks");
    let from_radio: Vec<YtmTrack> = radio
        .into_iter()
        .filter(|t| Some(t.video_id.as_str()) != seed)
        .collect();
    s.tracks = if from_radio.is_empty() {
        trending.to_vec()
    } else {
        from_radio
    };
    s.tracks.truncate(QUICK_PICKS);
    s
}

/// The home, in the order it is shown. `seeds` are recent video ids, newest first; none is fine.
/// A request that fails or times out leaves its shelf out rather than failing the home.
pub async fn ytm_home(seeds: &[String]) -> YtmHome {
    let empty = YtmHome {
        moods: vec![],
        shelves: vec![],
    };
    let Ok(rp) = get_client() else { return empty };
    let mut seed = seeds.iter().find(|s| !s.is_empty()).map(String::as_str);

    // Reuse the short-TTL cached account history when signed in so Quick Picks & Home reflect
    // actual YTM listening without duplicating `FEmusic_history` requests.
    let mut seen_history = std::collections::HashSet::new();
    let account_history: Vec<YtmTrack> = super::account::recent_history_tracks()
        .await
        .into_iter()
        .filter(|t| seen_history.insert(t.video_id.clone()))
        .collect();
    if seed.is_none() {
        seed = account_history.first().map(|t| t.video_id.as_str());
    }

    // One query each: the futures borrow them, so they have to outlive the join.
    let (qg, qc, qa, qv, qr) = (rp.query(), rp.query(), rp.query(), rp.query(), rp.query());
    let (genres, charts, new_albums, new_videos, radio) = tokio::join!(
        bounded("music_genres", qg.music_genres()),
        bounded("music_charts", qc.music_charts(None)),
        bounded("music_new_albums", qa.music_new_albums()),
        bounded("music_new_videos", qv.music_new_videos()),
        async {
            match seed {
                Some(s) => bounded("music_radio_track", qr.music_radio_track(s)).await,
                None => None,
            }
        },
    );

    let moods = match genres {
        Some(Ok(g)) => g
            .iter()
            .map(|m| YtmMood {
                id: m.id.clone(),
                name: m.name.clone(),
                is_mood: m.is_mood,
                color: m.color,
            })
            .collect(),
        _ => vec![],
    };
    let radio: Vec<YtmTrack> = match radio {
        Some(Ok(p)) => p.items.iter().map(map_track).collect(),
        _ => vec![],
    };
    let charts = charts.and_then(Result::ok);
    let trending: Vec<YtmTrack> = charts
        .as_ref()
        .map(|c| c.trending_tracks.iter().map(map_track).collect())
        .unwrap_or_default();

    let new_videos = new_videos.and_then(Result::ok);
    // A first run has no seed, and the global charts answer no tracks at all (seen 2026-12-21):
    // without this the quick picks, the home's first shelf, were missing until something was played.
    // A radio from the newest music video stands in, one request more and only in that case.
    let mut radio = radio;
    let top_empty = charts.as_ref().is_none_or(|c| c.top_tracks.is_empty());
    if seed.is_none() && trending.is_empty() && top_empty {
        if let Some(first) = new_videos.as_ref().and_then(|v| v.first()) {
            seed = Some(first.id.as_str());
            if let Some(Ok(p)) =
                bounded("music_radio_track", rp.query().music_radio_track(&first.id)).await
            {
                radio = p.items.iter().map(map_track).collect();
            }
        }
    }
    let has_seed = seed.is_some();
    let mut shelves = vec![quick_picks(seed, radio, &trending)];
    if !account_history.is_empty() {
        let mut h = shelf("ytm_history", "tracks");
        // Title resolved in UI via Res.string.ytm_home_history (no hardcoded English string).
        h.tracks = account_history;
        shelves.push(h);
    }
    if let Some(c) = &charts {
        let mut top = shelf("top_songs", "ranked");
        top.tracks = c.top_tracks.iter().map(map_track).collect();
        shelves.push(top);
    }
    if let Some(Ok(albums)) = new_albums {
        let mut s = shelf("new_albums", "albums");
        s.albums = albums.iter().map(map_album_slim).collect();
        shelves.push(s);
    }
    if let Some(c) = &charts {
        let mut s = shelf("top_artists", "artists");
        s.artists = c.artists.iter().map(map_artist_item).collect();
        shelves.push(s);
        // The quick picks fell back to trending when there was no seed; do not show it twice.
        if has_seed {
            let mut t = shelf("trending", "tracks");
            t.tracks = trending.clone();
            shelves.push(t);
        }
    }
    if let Some(videos) = &new_videos {
        let mut s = shelf("new_videos", "videos");
        s.tracks = videos.iter().map(map_track).collect();
        shelves.push(s);
    }
    if let Some(c) = &charts {
        let mut s = shelf("chart_playlists", "playlists");
        s.playlists = c.playlists.iter().map(map_playlist_item).collect();
        shelves.push(s);
    }
    shelves.retain(has_items);
    for s in &mut shelves {
        if s.kind != "quick_picks" {
            s.tracks.truncate(SHELF_MAX);
            s.albums.truncate(SHELF_MAX);
            s.artists.truncate(SHELF_MAX);
            s.playlists.truncate(SHELF_MAX);
        }
    }
    YtmHome { moods, shelves }
}

fn genre_shelf(index: usize, section: &MusicGenreSection) -> YtmHomeShelf {
    let mut s = shelf(&format!("section_{index}"), "playlists");
    s.title = section.name.clone();
    s.playlists = section.playlists.iter().map(map_playlist_item).collect();
    s
}

/// A mood or genre from its chip: one shelf of playlists per section.
pub async fn ytm_genre(id: &str) -> Option<YtmGenre> {
    let rp = get_client().ok()?;
    let g = bounded("music_genre", rp.query().music_genre(id))
        .await?
        .ok()?;
    let mut shelves: Vec<YtmHomeShelf> = g
        .sections
        .iter()
        .enumerate()
        .map(|(i, s)| genre_shelf(i, s))
        .collect();
    shelves.retain(has_items);
    Some(YtmGenre {
        id: g.id,
        name: g.name,
        shelves,
    })
}

#[cfg(test)]
mod home_tests {
    use super::*;

    fn track(id: &str) -> YtmTrack {
        YtmTrack {
            video_id: id.to_string(),
            title: id.to_string(),
            artists: vec![],
            album_id: None,
            duration_sec: 0,
            thumbnail_url: String::new(),
            is_explicit: false,
        }
    }

    #[test]
    fn quick_picks_leave_out_the_seed() {
        let s = quick_picks(Some("a"), vec![track("a"), track("b"), track("c")], &[]);
        let ids: Vec<&str> = s.tracks.iter().map(|t| t.video_id.as_str()).collect();
        assert_eq!(ids, ["b", "c"]);
        assert_eq!(s.kind, "quick_picks");
    }

    #[test]
    fn without_a_radio_the_quick_picks_are_the_trending_chart() {
        let s = quick_picks(None, vec![], &[track("t1"), track("t2")]);
        assert_eq!(s.tracks.len(), 2);
        assert_eq!(s.tracks[0].video_id, "t1");
    }

    #[test]
    fn quick_picks_stop_at_five_pages_of_four() {
        let radio: Vec<YtmTrack> = (0..40).map(|i| track(&i.to_string())).collect();
        assert_eq!(quick_picks(None, radio, &[]).tracks.len(), QUICK_PICKS);
    }

    /// Against the real YouTube Music: `cargo test --lib live_home -- --ignored --nocapture`.
    #[tokio::test]
    #[ignore = "network: asks YouTube Music itself"]
    async fn live_home() {
        // No seed: a first run, which has to get its quick picks from somewhere.
        let home = ytm_home(&[]).await;
        println!("moods: {}", home.moods.len());
        for s in &home.shelves {
            let n = s.tracks.len() + s.albums.len() + s.artists.len() + s.playlists.len();
            println!("{} ({}) {n}", s.id, s.kind);
        }
        assert!(!home.shelves.is_empty());
        if let Some(m) = home.moods.first() {
            let g = ytm_genre(&m.id).await.expect("genre");
            println!("genre {}: {} shelves", g.name, g.shelves.len());
        }
    }

    #[test]
    fn a_link_plays_the_upload_it_names_whichever_one_answers() {
        let found: TrackItem = serde_json::from_value(serde_json::json!({
            "id": "theVideo", "name": "Song", "duration": 214, "cover": [],
            "artists": [{ "id": "UC1", "name": "Artist" }], "artist_id": "UC1", "album": null,
            "view_count": null, "track_type": "video", "track_nr": null, "by_va": false, "unavailable": false,
        }))
        .unwrap();
        let t = linked_track(&found, "theAudio");
        assert_eq!((t.video_id.as_str(), t.title.as_str(), t.duration_sec), ("theAudio", "Song", 214));
    }

    /// Against the real YouTube Music: `cargo test --lib live_link -- --ignored --nocapture`.
    #[tokio::test]
    #[ignore = "network: asks YouTube Music itself"]
    async fn live_link() {
        // A video, a song's audio, and an id nobody has.
        for id in ["dQw4w9WgXcQ", "lYBUbBu4W08"] {
            let started = std::time::Instant::now();
            let t = ytm_track(id).await.expect(id);
            println!("{:?} {t:?}", started.elapsed());
            assert_eq!(t.video_id, id);
            assert!(!t.title.is_empty() && !t.artists.is_empty() && t.duration_sec > 0);
            assert!(t.thumbnail_url.starts_with("http"));
        }
        assert!(ytm_track("AAAAAAAAAAA").await.is_err());
    }

    #[test]
    fn an_empty_shelf_is_not_shown() {
        assert!(!has_items(&shelf("x", "tracks")));
        let mut s = shelf("x", "artists");
        s.artists.push(YtmArtistItem {
            id: "UC".into(),
            name: "n".into(),
            thumbnail_url: String::new(),
        });
        assert!(has_items(&s));
    }
}
