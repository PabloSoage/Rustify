// core_engine/src/spotify/library_folders.rs
//
//! The folders one has on Spotify, with the playlists in each. The library names a folder and not what is in it: a playlist put away
//! there is in no page of `get_saved_playlists`.

use serde::Serialize;
use serde_json::Value;

use super::client::{SpotifyClient, SpotifyError, SpotifyResult};
use super::models::SimplePlaylist;
use super::user::read_playlist;
use crate::env::Env;

/// More than anybody has; an answer that goes round in circles ends here.
const MOST_FOLDERS: usize = 200;
const PAGE: u32 = 50;
const MOST_PAGES: u32 = 200;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SavedFolder {
    /// `spotify:user:…:folder:…`.
    pub id: String,
    pub name: String,
    /// The folder it is in.
    pub inside: Option<String>,
    pub playlists: Vec<SimplePlaylist>,
}

impl<E: Env> SpotifyClient<E> {
    pub async fn get_library_folders(&self) -> SpotifyResult<Vec<SavedFolder>> {
        let mut all: Vec<SavedFolder> = Vec::new();
        self.look_in(None, &mut all).await?;
        let mut next = 0;
        while next < all.len() {
            let id = all[next].id.clone();
            all[next].playlists = self.look_in(Some(&id), &mut all).await?;
            next += 1;
        }
        Ok(all)
    }

    /// The playlists there; the folders there go to `all`.
    async fn look_in(&self, folder: Option<&str>, all: &mut Vec<SavedFolder>) -> SpotifyResult<Vec<SimplePlaylist>> {
        let mut lists = Vec::new();
        for page in 0..MOST_PAGES {
            let library = self.library_playlists_page(folder, PAGE, page * PAGE).await?;
            let items = library["items"].as_array().ok_or_else(|| SpotifyError::ParseError("library: no items in it".into()))?;
            for item in items {
                if let Some(list) = read_playlist(item) {
                    lists.push(list);
                } else if let Some((id, name)) = read_folder(item).filter(|(id, _)| all.len() < MOST_FOLDERS && !all.iter().any(|f| f.id == *id)) {
                    all.push(SavedFolder { id, name, inside: folder.map(str::to_string), playlists: Vec::new() });
                }
            }
            if items.is_empty() || u64::from((page + 1) * PAGE) >= library["totalCount"].as_u64().unwrap_or(0) {
                break;
            }
        }
        Ok(lists)
    }
}

fn read_folder(item: &Value) -> Option<(String, String)> {
    let data = &item["item"]["data"];
    if data["__typename"].as_str() != Some("Folder") {
        return None;
    }
    let id = item["item"]["_uri"].as_str().filter(|uri| uri.contains(":folder:"))?;
    Some((id.to_string(), data["name"].as_str().unwrap_or_default().to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn a_folder_is_not_a_playlist_nor_the_other_way_round() {
        let folder = json!({"item": {"_uri": "spotify:user:ana:folder:0a1b", "data": {"__typename": "Folder", "name": "Trips", "playlistCount": 2}}});
        let list = json!({"item": {"__typename": "PlaylistResponseWrapper", "_uri": "spotify:playlist:p1", "data": {"__typename": "Playlist", "name": "Sea"}}});
        assert_eq!(read_folder(&folder), Some(("spotify:user:ana:folder:0a1b".into(), "Trips".into())));
        assert!(read_playlist(&folder).is_none());
        assert!(read_folder(&list).is_none());
        assert_eq!(read_playlist(&list).map(|p| (p.id, p.name)), Some(("p1".into(), "Sea".into())));
    }
}
