// core_engine/src/spotify/user.rs
//
// User profile and library endpoints.
// Matching the Spotube spotify-gql-client behavior:
//   - savedTracks:   GQL fetchLibraryTracks → parse track data directly from GQL
//                    (avoids REST batch which had serde deserialization issues)
//   - savedAlbums:   GQL libraryV3 IDs → REST batch (now via proper REST types)
//   - savedArtists:  GQL libraryV3 IDs → REST batch (now via proper REST types)
//   - savedPlaylists: pure GQL libraryV3 (already worked fine)

use crate::env::Env;
use crate::spotify::client::*;
use crate::spotify::models::*;
use serde_json::{json, Value};

const HASH_LIBRARY_TRACKS: &str = "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240";
const HASH_LIBRARY_V3: &str = "2de10199b2441d6e4ae875f27d2db361020c399fb10b03951120223fbed10b08";

impl<E: Env> SpotifyClient<E> {
    /// Get the current user's profile via REST API.
    pub async fn get_me(&self) -> SpotifyResult<SpotifyUser> {
        let rest: RestUser = self.api_get("/me").await?;
        Ok(SpotifyUser::from(rest))
    }

    /// The account's last 50 plays, on any device, newest first, each with its `played_at`.
    ///
    /// The user's own token or nothing: this is not something to ask for as nobody.
    pub async fn recently_played(&self) -> SpotifyResult<Vec<(FullTrack, String)>> {
        #[derive(serde::Deserialize)]
        struct Page {
            #[serde(default)]
            items: Vec<Value>,
        }
        #[derive(serde::Deserialize)]
        struct Item {
            track: RestFullTrack,
            played_at: String,
        }
        self.access_token()?;
        let page: Page = self.api_get("/me/player/recently-played?limit=50").await?;
        // One by one: an item in a shape not seen before costs itself, not the other 49.
        Ok(page
            .items
            .into_iter()
            .filter_map(|item| serde_json::from_value::<Item>(item).ok())
            .map(|item| (FullTrack::from(item.track), item.played_at))
            .collect())
    }

    /// Get user's saved tracks.
    ///
    /// Uses GQL `fetchLibraryTracks` and parses track data **directly** from
    /// the GQL response using `parse_gql_track()`.  This avoids the REST batch
    /// fetch entirely — the GQL response already contains full track metadata
    /// (name, duration, artists, album art, ISRC, etc.) so no second round-trip
    /// is needed and there is no serde snake_case / camelCase mismatch.
    pub async fn get_saved_tracks(&self, limit: u32, offset: u32) -> SpotifyResult<PaginatedResponse<FullTrack>> {
        let variables = json!({
            "offset": offset,
            "limit": limit.min(50)
        });

        let gql = self.gql_post(variables, "fetchLibraryTracks", HASH_LIBRARY_TRACKS).await?;

        let tracks_data = &gql["data"]["me"]["library"]["tracks"];
        let paging_info = &tracks_data["pagingInfo"];
        let total_count = tracks_data["totalCount"].as_u64().unwrap_or(0) as u32;

        let empty = vec![];
        let tracks: Vec<FullTrack> = tracks_data["items"]
            .as_array()
            .unwrap_or(&empty)
            .iter()
            .filter(|item| item["__typename"].as_str() == Some("UserLibraryTrackResponse"))
            .filter_map(|item| {
                let mut track = parse_gql_track(&item["track"])?;
                let added_at = item["addedAt"].as_str()
                    .map(|s| s.to_string())
                    .or_else(|| item["addedAt"]["isoString"].as_str().map(|s| s.to_string()));
                track.added_at = added_at;
                Some(track)
            })
            .collect();

        let current_offset = paging_info["offset"].as_u64().unwrap_or(offset as u64) as u32;
        let current_limit = paging_info["limit"].as_u64().unwrap_or(limit as u64) as u32;
        let next_offset = current_offset + current_limit;
        let has_more = next_offset < total_count;

        Ok(PaginatedResponse {
            items: tracks,
            total: total_count,
            limit: current_limit,
            next_offset: if has_more { Some(next_offset) } else { None },
            has_more,
        })
    }

    /// Get user's saved albums.
    /// GQL libraryV3 for IDs, then REST batch for full FullAlbum data.
    pub async fn get_saved_albums(&self, limit: u32, offset: u32) -> SpotifyResult<PaginatedResponse<FullAlbum>> {
        let variables = json!({
            "filters": ["Albums"],
            "order": Value::Null,
            "textFilter": "",
            "features": ["LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "EVENTS"],
            "limit": limit.min(50),
            "offset": offset,
            "flatten": false,
            "expandedFolders": [],
            "folderUri": Value::Null,
            "includeFoldersWhenFlattening": true
        });

        let gql = self.gql_post(variables, "libraryV3", HASH_LIBRARY_V3).await?;

        let library_data = &gql["data"]["me"]["libraryV3"];
        let paging_info = &library_data["pagingInfo"];
        let total_count = library_data["totalCount"].as_u64().unwrap_or(0) as u32;

        let empty = vec![];
        let albums: Vec<FullAlbum> = library_data["items"]
            .as_array()
            .unwrap_or(&empty)
            .iter()
            .filter(|item| {
                item["item"]["__typename"].as_str() == Some("AlbumResponseWrapper") &&
                item["item"]["data"]["__typename"].as_str() == Some("Album")
            })
            .filter_map(|item| {
                let album_data = &item["item"]["data"];
                let uri = item["item"]["_uri"].as_str().or_else(|| album_data["uri"].as_str())?;
                let id = id_from_uri(uri)?.to_string();

                let images = parse_images_from_sources(&album_data["coverArt"]["sources"]);
                let artists = parse_gql_artists(&album_data["artists"]);

                Some(FullAlbum {
                    id: id.clone(),
                    name: album_data["name"].as_str().unwrap_or("").to_string(),
                    images,
                    artists,
                    release_date: album_data["date"]["isoString"].as_str().map(str::to_string),
                    release_date_precision: album_data["date"]["precision"].as_str().map(str::to_lowercase),
                    album_type: None,
                    total_tracks: None,
                    record_label: None,
                    genres: vec![],
                    external_uri: format!("https://open.spotify.com/album/{}", id),
                })
            })
            .collect();

        let current_offset = paging_info["offset"].as_u64().unwrap_or(offset as u64) as u32;
        let current_limit = paging_info["limit"].as_u64().unwrap_or(limit as u64) as u32;
        let next_offset = current_offset + current_limit;
        let has_more = next_offset < total_count;

        Ok(PaginatedResponse {
            items: albums,
            total: total_count,
            limit: current_limit,
            next_offset: if has_more { Some(next_offset) } else { None },
            has_more,
        })
    }

    /// Get user's followed artists.
    /// GQL libraryV3 for IDs, then REST batch for full FullArtist data.
    pub async fn get_followed_artists(&self, limit: u32, offset: u32) -> SpotifyResult<PaginatedResponse<FullArtist>> {
        let variables = json!({
            "filters": ["Artists"],
            "order": Value::Null,
            "textFilter": "",
            "features": ["LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "EVENTS"],
            "limit": limit.min(50),
            "offset": offset,
            "flatten": false,
            "expandedFolders": [],
            "folderUri": Value::Null,
            "includeFoldersWhenFlattening": true
        });

        let gql = self.gql_post(variables, "libraryV3", HASH_LIBRARY_V3).await?;

        let library_data = &gql["data"]["me"]["libraryV3"];
        let paging_info = &library_data["pagingInfo"];
        let total_count = library_data["totalCount"].as_u64().unwrap_or(0) as u32;

        let empty = vec![];
        let artists: Vec<FullArtist> = library_data["items"]
            .as_array()
            .unwrap_or(&empty)
            .iter()
            .filter(|item| {
                item["item"]["__typename"].as_str() == Some("ArtistResponseWrapper") &&
                item["item"]["data"]["__typename"].as_str() == Some("Artist")
            })
            .filter_map(|item| {
                let artist_data = &item["item"]["data"];
                let uri = item["item"]["_uri"].as_str().or_else(|| artist_data["uri"].as_str())?;
                let id = id_from_uri(uri)?.to_string();

                let images = parse_images_from_sources(&artist_data["visuals"]["avatarImage"]["sources"]);

                Some(FullArtist {
                    id: id.clone(),
                    name: artist_data["profile"]["name"].as_str().unwrap_or("").to_string(),
                    images,
                    genres: vec![],
                    followers: None,
                    external_uri: format!("https://open.spotify.com/artist/{}", id),
                })
            })
            .collect();

        let current_offset = paging_info["offset"].as_u64().unwrap_or(offset as u64) as u32;
        let current_limit = paging_info["limit"].as_u64().unwrap_or(limit as u64) as u32;
        let next_offset = current_offset + current_limit;
        let has_more = next_offset < total_count;

        Ok(PaginatedResponse {
            items: artists,
            total: total_count,
            limit: current_limit,
            next_offset: if has_more { Some(next_offset) } else { None },
            has_more,
        })
    }

    /// A page of the library's playlists and folders, or of those in `folder`.
    pub(super) async fn library_playlists_page(&self, folder: Option<&str>, limit: u32, offset: u32) -> SpotifyResult<Value> {
        let variables = json!({
            "filters": ["Playlists"],
            "order": Value::Null,
            "textFilter": "",
            "features": ["LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "EVENTS"],
            "limit": limit.min(50),
            "offset": offset,
            "flatten": false,
            "expandedFolders": [],
            "folderUri": folder,
            "includeFoldersWhenFlattening": true
        });
        let mut gql = self.gql_post(variables, "libraryV3", HASH_LIBRARY_V3).await?;
        Ok(gql["data"]["me"]["libraryV3"].take())
    }

    /// The playlists saved or made by oneself that are in no folder (`library_folders` has the rest).
    pub async fn get_saved_playlists(&self, limit: u32, offset: u32) -> SpotifyResult<PaginatedResponse<SimplePlaylist>> {
        let library_data = self.library_playlists_page(None, limit, offset).await?;
        let paging_info = &library_data["pagingInfo"];
        let total_count = library_data["totalCount"].as_u64().unwrap_or(0) as u32;

        let playlists: Vec<SimplePlaylist> = library_data["items"].as_array().into_iter().flatten().filter_map(read_playlist).collect();

        let current_offset = paging_info["offset"].as_u64().unwrap_or(offset as u64) as u32;
        let current_limit = paging_info["limit"].as_u64().unwrap_or(limit as u64) as u32;
        let next_offset = current_offset + current_limit;
        let has_more = next_offset < total_count;

        Ok(PaginatedResponse {
            items: playlists,
            total: total_count,
            limit: current_limit,
            next_offset: if has_more { Some(next_offset) } else { None },
            has_more,
        })
    }
}

/// A playlist among what the library lists; none for anything else.
pub(super) fn read_playlist(item: &Value) -> Option<SimplePlaylist> {
    if item["item"]["__typename"].as_str() != Some("PlaylistResponseWrapper") || item["item"]["data"]["__typename"].as_str() != Some("Playlist") {
        return None;
    }
    let playlist_data = &item["item"]["data"];
    let uri = item["item"]["_uri"].as_str()?;
    let id = id_from_uri(uri)?.to_string();

    let owner_data = &playlist_data["ownerV2"]["data"];
    // Use empty string as fallback if owner URI is missing (e.g. Spotify-owned playlists)
    let owner_id = owner_data["uri"].as_str()
        .and_then(|u| id_from_uri(u))
        .unwrap_or("")
        .to_string();

    let images = parse_images_nested(&playlist_data["images"]);

    Some(SimplePlaylist {
        id: id.clone(),
        name: playlist_data["name"].as_str().unwrap_or("").to_string(),
        description: playlist_data["description"].as_str().map(|s| s.to_string()),
        images,
        external_uri: format!("https://open.spotify.com/playlist/{}", id),
        owner: Some(SpotifyUser {
            id: owner_id.clone(),
            name: owner_data["name"].as_str().map(|s| s.to_string()),
            images: parse_images_from_sources(&owner_data["avatar"]["sources"]),
            external_uri: format!("https://open.spotify.com/user/{}", owner_id),
            followers: None,
            country: None,
            product: None,
        }),
        tracks: None, // libraryV3 doesn't return track counts
    })
}
