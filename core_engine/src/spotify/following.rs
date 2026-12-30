// core_engine/src/spotify/following.rs
//
//! What the people one follows on Spotify are listening to, or last did, as its own desktop app lists it. Read only,
//! and only for an account: nothing is said of what is played here.

use serde::Serialize;
use serde_json::Value;

use super::client::{SpotifyClient, SpotifyError, SpotifyResult};
use crate::env::Env;

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Listening {
    pub user_id: String,
    pub name: String,
    pub image: String,
    /// When they started it (ms).
    pub at: i64,
    pub track_id: String,
    pub title: String,
    pub artist_id: String,
    pub artist: String,
    pub album_id: String,
    pub album: String,
    pub cover: String,
    /// The list, album or artist they play it from.
    pub from: String,
}

impl<E: Env> SpotifyClient<E> {
    /// The latest first.
    pub async fn get_followed_listening(&self) -> SpotifyResult<Vec<Listening>> {
        read(&self.spclient_get("/presence-view/v1/buddylist").await?)
    }
}

fn read(answer: &Value) -> SpotifyResult<Vec<Listening>> {
    let friends = answer["friends"].as_array().ok_or_else(|| SpotifyError::ParseError("buddylist: no friends in it".into()))?;
    let mut all: Vec<Listening> = friends.iter().filter_map(one).collect();
    all.sort_by_key(|l| -l.at);
    Ok(all)
}

/// Somebody without a song of the catalogue (a file of their own, an episode) is left out: there is nothing to play.
fn one(friend: &Value) -> Option<Listening> {
    let said = |v: &Value| v.as_str().unwrap_or_default().to_string();
    let id = |v: &Value, kind: &str| {
        let rest = v.as_str()?.strip_prefix("spotify:")?.strip_prefix(kind)?.strip_prefix(':')?;
        (!rest.is_empty() && rest.bytes().all(|b| b.is_ascii_alphanumeric())).then(|| rest.to_string())
    };
    let (user, track) = (&friend["user"], &friend["track"]);
    Some(Listening {
        user_id: user["uri"].as_str()?.strip_prefix("spotify:user:")?.to_string(),
        name: said(&user["name"]),
        image: said(&user["imageUrl"]),
        at: friend["timestamp"].as_i64().unwrap_or_default(),
        track_id: id(&track["uri"], "track")?,
        title: said(&track["name"]),
        artist_id: id(&track["artist"]["uri"], "artist").unwrap_or_default(),
        artist: said(&track["artist"]["name"]),
        album_id: id(&track["album"]["uri"], "album").unwrap_or_default(),
        album: said(&track["album"]["name"]),
        cover: said(&track["imageUrl"]),
        from: said(&track["context"]["name"]),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn friend(name: &str, at: i64, uri: &str) -> Value {
        json!({"timestamp": at, "user": {"uri": format!("spotify:user:{name}"), "name": name, "imageUrl": "https://i.scdn.co/image/u"},
            "track": {"uri": uri, "name": "Jóga", "imageUrl": "https://i.scdn.co/image/c",
                "album": {"uri": "spotify:album:7bM3aHtsGjfpnfUzbVQUbi", "name": "Homogenic"},
                "artist": {"uri": "spotify:artist:7w29UYBi0qsHi5RTcv3lmA", "name": "Björk"},
                "context": {"uri": "spotify:playlist:1", "name": "Mornings", "index": 0}}})
    }

    #[test]
    fn the_latest_goes_first_and_what_cannot_be_played_is_left_out() {
        let all = read(&json!({"friends": [
            friend("ana", 10, "spotify:track:732341mjCR7zodzYa5IEQf"),
            friend("bob", 30, "spotify:track:732341mjCR7zodzYa5IEQf"),
            friend("cid", 40, "spotify:local:a:b:c:200"),
            friend("dan", 50, "spotify:episode:732341mjCR7zodzYa5IEQf"),
            {"user": null}
        ]})).unwrap();
        assert_eq!(all.iter().map(|l| l.user_id.as_str()).collect::<Vec<_>>(), ["bob", "ana"]);
        assert_eq!((all[0].track_id.as_str(), all[0].artist.as_str(), all[0].from.as_str()), ("732341mjCR7zodzYa5IEQf", "Björk", "Mornings"));
    }

    #[test]
    fn nobody_is_an_empty_list_and_another_shape_is_not() {
        assert!(read(&json!({"friends": []})).unwrap().is_empty());
        assert!(read(&json!({})).is_err());
    }
}
