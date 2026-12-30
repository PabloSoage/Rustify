// core_engine/src/youtube/models.rs
use serde::{Deserialize, Serialize};

#[derive(Debug, Serialize, Deserialize, Clone)]
pub struct YouTubeTrack {
    pub id: String,
    pub title: String,
    pub author: String,
    pub duration_sec: u32,
    pub thumbnail_url: String,
    /// It came as a song of YouTube Music, the recording itself, and not as somebody's video.
    #[serde(skip)]
    pub song: bool,
}

#[derive(Debug, Serialize, Deserialize, Clone)]
pub struct AudioStream {
    pub url: String,
    pub container: String, // "mp4" (AAC) o "webm" (Opus)
    pub bitrate: u32,
}

// =============================================================================
// YouTube Music (E40) — YTM domain models for JNI JSON serialization
// =============================================================================

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct YtmArtistRef {
    pub id: String,
    pub name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmThumb {
    pub url: String,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct YtmTrack {
    pub video_id: String,
    pub title: String,
    pub artists: Vec<YtmArtistRef>,
    pub album_id: Option<String>,
    pub duration_sec: u32,
    pub thumbnail_url: String,
    pub is_explicit: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmAlbum {
    pub browse_id: String,
    pub title: String,
    pub artists: Vec<YtmArtistRef>,
    pub year: Option<u32>,
    pub thumbnail_url: String,
    pub tracks: Vec<YtmTrack>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmArtist {
    pub channel_id: String,
    pub name: String,
    pub thumbnail_url: String,
    pub top_tracks: Vec<YtmTrack>,
    pub albums: Vec<YtmAlbumSlim>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmAlbumSlim {
    pub browse_id: String,
    pub title: String,
    pub year: Option<u32>,
    pub thumbnail_url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmPlaylist {
    pub playlist_id: String,
    pub title: String,
    pub author: Option<String>,
    pub thumbnail_url: String,
    pub tracks: Vec<YtmTrack>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmSearchResults {
    pub tracks: Vec<YtmTrack>,
    pub albums: Vec<YtmAlbumSlim>,
    pub artists: Vec<YtmArtistRef>,
    pub playlists: Vec<YtmPlaylist>,
}

/// An artist as a shelf shows it: the round photo is the point, so unlike [`YtmArtistRef`] it has one.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmArtistItem {
    pub id: String,
    pub name: String,
    pub thumbnail_url: String,
}

/// A mood or genre chip on the home ("Relax", "Workout", "Rock"...), with YouTube Music's own colour
/// (ARGB). Opened with [`crate::youtube::ytmusic::ytm_genre`].
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmMood {
    pub id: String,
    pub name: String,
    pub is_mood: bool,
    pub color: u32,
}

/// One shelf of the home. `kind` says how it is drawn, and only the matching list is filled:
/// `quick_picks` and `ranked` (tracks in columns of four rows, the second numbered), `tracks`,
/// `videos`, `albums`, `artists`, `playlists`. `id` names the shelves the app titles itself
/// (`quick_picks`, `top_songs`, `trending`, `new_albums`, `new_videos`, `top_artists`,
/// `chart_playlists`); a shelf with a `title` came titled from YouTube Music (a genre's sections).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmHomeShelf {
    pub id: String,
    pub title: String,
    pub kind: String,
    pub tracks: Vec<YtmTrack>,
    pub albums: Vec<YtmAlbumSlim>,
    pub artists: Vec<YtmArtistItem>,
    pub playlists: Vec<YtmPlaylist>,
}

/// The YouTube Music home: the mood chips, then the shelves in the order they are shown.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmHome {
    pub moods: Vec<YtmMood>,
    pub shelves: Vec<YtmHomeShelf>,
}

/// A mood or genre opened from its chip: its sections, each a shelf of playlists.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct YtmGenre {
    pub id: String,
    pub name: String,
    pub shelves: Vec<YtmHomeShelf>,
}
