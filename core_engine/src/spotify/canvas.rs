// core_engine/src/spotify/canvas.rs
//
// Spotify Canvas (short looping mp4 shown behind cover art).
//
// The modern Spotify GraphQL/partner API does NOT expose canvases; Spotify keeps
// the canvas on the legacy protobuf endpoint served by spclient. This is exactly
// what the reference project Paxsenix0/Spotify-Canvas-API (MIT) does today:
//   POST https://spclient.wg.spotify.com/canvaz-cache/v0/canvases
//   body:   EntityCanvazRequest  (protobuf)
//   accept: application/protobuf
//   auth:   Bearer <user access token>   (from sp_dc login, which we already have)
//
// Canonical proto (librespot-org/spotify-connect-resources/Android/proto/canvaz.proto):
//   message EntityCanvazRequest {
//     message Entity { optional string entityUri = 1; optional string etag = 2; }
//     repeated Entity entities = 1;
//   }
//   message EntityCanvazResponse {
//     message Canvaz {
//       optional string id = 1;
//       optional string url = 2;      // <-- the mp4 canvas URL (canvaz.scdn.co)
//       optional string fileId = 3;
//       optional canvaz.Type type = 4;
//       optional string entityUri = 5;
//       ...
//     }
//     repeated Canvaz canvases = 1;
//   }
//
// The request/response are tiny (a nested message with a single string field, and a
// list of records from which we only need `url`): `proto` is enough for them.

use crate::env::{Env, HttpRequest};
use crate::spotify::client::*;
use crate::spotify::proto;

const CANVAZ_ENDPOINT: &str = "https://spclient.wg.spotify.com/canvaz-cache/v0/canvases";

/// EntityCanvazRequest { entities: [ Entity { entityUri } ] }
fn build_request(track_uri: &str) -> Vec<u8> {
    let (mut entity, mut req) = (Vec::new(), Vec::new());
    proto::put_bytes(1, track_uri.as_bytes(), &mut entity);
    proto::put_bytes(1, &entity, &mut req);
    req
}

/// The first canvas `url` there is in an EntityCanvazResponse.
fn parse_response_url(buf: &[u8]) -> Option<String> {
    proto::all(buf, 1).filter_map(|canvaz| proto::text(canvaz, 2)).find(|url| !url.is_empty()).map(str::to_string)
}

impl<E: Env> SpotifyClient<E> {
    /// Fetch the Spotify Canvas (looping mp4) for a track.
    ///
    /// `track_uri` may be either a full URI (`spotify:track:<id>`) or a bare id.
    /// Returns `Ok(Some(url))` when a canvas exists, `Ok(None)` when the track has
    /// no canvas, and `Err` on auth/network failures. Never panics.
    pub async fn get_track_canvas(&self, track_uri: &str) -> SpotifyResult<Option<String>> {
        let uri = if track_uri.starts_with("spotify:track:") {
            track_uri.to_string()
        } else {
            format!("spotify:track:{}", track_uri)
        };

        // Canvas requires the user Bearer token obtained via sp_dc login.
        let token = self.access_token()?;

        let body = build_request(&uri);

        let req = HttpRequest::post(CANVAZ_ENDPOINT)
            .bearer(&token)
            .header("Accept", "application/protobuf")
            .header("Content-Type", "application/x-protobuf")
            // Spotify serves canvases only to app clients; spoof a mobile client. Note this is the
            // one request that must NOT carry the desktop-browser agent the rest of the client uses,
            // which is why it does not go through `base_request`.
            .header("User-Agent", "Spotify/9.0.34.593 iOS/18.4")
            .body_bytes(body);
        let res = E::fetch(req).await?;

        if !res.is_success() {
            // 404 / no-canvas → treat as "no canvas" rather than a hard error.
            if res.status == 404 {
                return Ok(None);
            }
            return Err(SpotifyError::ApiError(res.status, res.text()));
        }

        Ok(parse_response_url(&res.body))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_request_and_response_roundtrip() {
        // Encode a request, then hand-build a matching response and parse the url back.
        let req = build_request("spotify:track:abc123");
        assert!(!req.is_empty());

        // Build EntityCanvazResponse { canvases: [ Canvaz { id=1:"x", url=2:"http://c.mp4" } ] }
        let mut canvaz = Vec::new();
        proto::put_bytes(1, b"someid", &mut canvaz); // id
        proto::put_bytes(2, b"https://canvaz.scdn.co/x.mp4", &mut canvaz); // url
        let mut resp = Vec::new();
        proto::put_bytes(1, &canvaz, &mut resp); // canvases

        assert_eq!(
            parse_response_url(&resp).as_deref(),
            Some("https://canvaz.scdn.co/x.mp4")
        );
    }

    #[test]
    fn test_empty_response_is_none() {
        assert_eq!(parse_response_url(&[]), None);
    }
}
