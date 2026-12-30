//! What can be done with a playlist besides reading it and adding to it: moving, taking out one exact entry, who may see it and change it.
//!
//! As the web player does it. Entries go by their `uid`, never by the song, which may be in the list twice.

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::env::{Env, Method};
use crate::spotify::client::*;
use crate::spotify::models::*;

/// Where songs go in a playlist.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Place {
    Top,
    Bottom,
    Before(String),
}

impl Place {
    /// What a caller says with a word or the `uid` of the entry to go before.
    pub fn named(text: &str) -> Place {
        match text {
            "top" => Place::Top,
            "" | "bottom" => Place::Bottom,
            uid => Place::Before(uid.to_string()),
        }
    }

    fn wire(&self) -> Value {
        match self {
            Place::Top => json!({"moveType": "TOP_OF_PLAYLIST", "fromUid": null}),
            Place::Bottom => json!({"moveType": "BOTTOM_OF_PLAYLIST", "fromUid": null}),
            Place::Before(uid) => json!({"moveType": "BEFORE_UID", "fromUid": uid}),
        }
    }
}

/// What the people with the link may do.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Access {
    /// Only its owner sees it.
    Blocked,
    Viewer,
    Contributor,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Member {
    pub user_id: String,
    pub access: Option<Access>,
}

/// How long an invitation lasts: the week the web player gives it.
const INVITATION_MS: u64 = 604_800_000;

/// How an entry stands in its playlist; `None` where nothing is said of it, as in an album.
pub(crate) fn in_list(item: &Value) -> Option<InList> {
    let by = &item["addedBy"]["data"];
    let sound = item.get("itemV2").or_else(|| item.get("item")).map_or(&Value::Null, |w| &w["data"]["playlistAudioAttributes"]);
    let there = InList {
        uid: item["uid"].as_str().map(str::to_string),
        by: by["name"].as_str().or_else(|| by["username"].as_str()).map(str::to_string),
        bpm: sound["bpm"].as_f64().filter(|b| (20.0..400.0).contains(b)).map(|b| b as f32),
        key: sound["key"]["camelotKey"]["value"].as_str().and_then(from_camelot),
    };
    (there != InList::default()).then_some(there)
}

/// "10A" as the core numbers keys: 0 to 11 from C major, 12 to 23 from C minor.
fn from_camelot(text: &str) -> Option<u8> {
    let (number, minor) = match text.strip_suffix('A') {
        Some(n) => (n, true),
        None => (text.strip_suffix('B')?, false),
    };
    let number: i32 = number.parse().ok().filter(|n| (1..=12).contains(n))?;
    let major = ((number - 8) * 7).rem_euclid(12);
    Some(if minor { 12 + (major - 3).rem_euclid(12) } else { major } as u8)
}

/// A mutation that refuses answers 200 all the same, and names the refusal.
fn accepted(gql: &Value, what: &str) -> SpotifyResult<()> {
    let refused = gql["data"].as_object().into_iter().flat_map(|d| d.values()).filter_map(|v| v["__typename"].as_str());
    match refused.into_iter().find(|t| ["Error", "Failure", "Denied", "NotFound"].iter().any(|bad| t.contains(bad))) {
        Some(why) => Err(SpotifyError::ApiError(403, format!("{what}: {why}"))),
        None => Ok(()),
    }
}

fn permission_path(id: &str, rest: &str) -> String {
    format!("/playlist-permission/v1/playlist/{id}/{rest}")
}

impl<E: Env> SpotifyClient<E> {
    pub async fn move_in_playlist(&self, id: &str, uids: &[String], to: &Place) -> SpotifyResult<()> {
        if uids.is_empty() {
            return Ok(());
        }
        let asked = json!({"playlistUri": format!("spotify:playlist:{id}"), "uids": uids, "newPosition": to.wire()});
        accepted(&self.gql_post(asked, "moveItemsInPlaylist", "").await?, "moveItemsInPlaylist")
    }

    /// Those entries and not the others of the same songs.
    pub async fn remove_entries(&self, id: &str, uids: &[String]) -> SpotifyResult<()> {
        if uids.is_empty() {
            return Ok(());
        }
        let asked = json!({"playlistUri": format!("spotify:playlist:{id}"), "uids": uids});
        accepted(&self.gql_post(asked, "removeFromPlaylist", "").await?, "removeFromPlaylist")
    }

    /// The user's own token or nothing: none of this is anybody else's.
    async fn permission(&self, method: Method, id: &str, rest: &str, body: Option<&Value>) -> SpotifyResult<Value> {
        let mut req = self.spclient_request(method, &permission_path(id, rest), &self.access_token()?);
        if let Some(body) = body {
            req = req.body_json(body)?;
        }
        let answer = self.send_checked(req).await?;
        // Some answer with nothing at all.
        Ok(answer.json().unwrap_or(Value::Null))
    }

    pub async fn playlist_access(&self, id: &str) -> SpotifyResult<Option<Access>> {
        let now = self.permission(Method::Get, id, "permission/base", None).await?;
        Ok(serde_json::from_value(now["permissionLevel"].clone()).ok())
    }

    pub async fn set_playlist_access(&self, id: &str, access: Access) -> SpotifyResult<()> {
        // It is sent back with its revision, or another change made meanwhile would be lost.
        let mut now = self.permission(Method::Get, id, "permission/base", None).await?;
        if !now.is_object() {
            now = json!({});
        }
        now["permissionLevel"] = json!(access);
        self.permission(Method::Post, id, "permission/base", Some(&now)).await.map(|_| ())
    }

    /// A link that lets whoever opens it add songs, for a week.
    pub async fn playlist_invitation(&self, id: &str) -> SpotifyResult<String> {
        let asked = json!({"permission": {"permissionLevel": Access::Contributor}, "ttlMs": INVITATION_MS});
        let made = self.permission(Method::Post, id, "permission-grant", Some(&asked)).await?;
        let token = made["token"].as_str().filter(|t| !t.is_empty()).ok_or_else(|| SpotifyError::ParseError("an invitation without its token".into()))?;
        Ok(format!("https://open.spotify.com/playlist/{id}?pt={token}"))
    }

    pub async fn accept_invitation(&self, id: &str, token: &str) -> SpotifyResult<()> {
        if token.is_empty() || !token.chars().all(|c| c.is_ascii_alphanumeric() || "-_=".contains(c)) {
            return Err(SpotifyError::ParseError("that is no invitation".into()));
        }
        self.permission(Method::Post, id, &format!("permission-grant/token/{token}/claim"), None).await.map(|_| ())
    }

    pub async fn playlist_members(&self, id: &str) -> SpotifyResult<Vec<Member>> {
        read_members(&self.permission(Method::Get, id, "permission/members", None).await?)
    }

    /// Also how one leaves somebody else's.
    pub async fn remove_member(&self, id: &str, user_id: &str) -> SpotifyResult<()> {
        let user = url::form_urlencoded::byte_serialize(user_id.as_bytes()).collect::<String>().replace('+', "%20");
        self.permission(Method::Delete, id, &format!("permission/member/user/{user}"), None).await.map(|_| ())
    }
}

fn read_members(answer: &Value) -> SpotifyResult<Vec<Member>> {
    let all = answer["memberPermissions"].as_object().ok_or_else(|| SpotifyError::ParseError("members in another shape".into()))?;
    Ok(all.iter().map(|(user, m)| Member { user_id: user.clone(), access: serde_json::from_value(m["permissionLevel"].clone()).ok() }).collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_entry_says_who_added_it_and_how_it_sounds() {
        let item = json!({"uid": "a1", "addedAt": {"isoString": "2026-11-06T05:02:41Z"}, "addedBy": {"data": {"name": "Ana", "username": "ana1"}},
            "itemV2": {"data": {"playlistAudioAttributes": {"bpm": 120.4, "key": {"camelotKey": {"value": "10A"}, "key": "B", "mode": "MODE_MINOR"}}}}});
        assert_eq!(in_list(&item).unwrap(), InList { uid: Some("a1".into()), by: Some("Ana".into()), bpm: Some(120.4), key: Some(23) });
        assert_eq!(in_list(&json!({"addedBy": null, "itemV2": {"data": {}}})), None);
    }

    #[test]
    fn keys_are_numbered_as_everywhere_else() {
        // The other way round of `SongInsight.camelot` in Kotlin.
        for key in 0u8..24 {
            let minor = key >= 12;
            let major = if minor { (key + 3) % 12 } else { key };
            let text = format!("{}{}", (u32::from(major) * 7 + 7) % 12 + 1, if minor { "A" } else { "B" });
            assert_eq!(from_camelot(&text), Some(key), "{text}");
        }
        assert!([("13A"), ("0B"), ("8"), ("")].iter().all(|t| from_camelot(t).is_none()));
    }

    #[test]
    fn a_refusal_is_not_a_success() {
        assert!(accepted(&json!({"data": {"moveItemsInPlaylist": {"__typename": "PlaylistPermissionDenied"}}}), "x").is_err());
        assert!(accepted(&json!({"data": {"moveItemsInPlaylist": {"__typename": "MoveItemsInPlaylistPayload"}}}), "x").is_ok());
        assert!(accepted(&json!({}), "x").is_ok());
    }

    #[test]
    fn places_and_levels_are_said_as_the_web_player_says_them() {
        assert_eq!(Place::named("top").wire()["moveType"], "TOP_OF_PLAYLIST");
        assert_eq!(Place::named("").wire()["moveType"], "BOTTOM_OF_PLAYLIST");
        assert_eq!(Place::named("9f").wire(), json!({"moveType": "BEFORE_UID", "fromUid": "9f"}));
        let all = read_members(&json!({"memberPermissions": {"ana": {"permissionLevel": "CONTRIBUTOR", "revision": "x"}, "bob": {"permissionLevel": "NEW"}}})).unwrap();
        assert_eq!(all, [Member { user_id: "ana".into(), access: Some(Access::Contributor) }, Member { user_id: "bob".into(), access: None }]);
        assert!(read_members(&json!({})).is_err());
    }
}
