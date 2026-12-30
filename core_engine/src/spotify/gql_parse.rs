// core_engine/src/spotify/gql_parse.rs
//
// What Spotify's GraphQL answers, read into the app's own models.

use serde_json::Value;

use crate::spotify::models::*;


pub fn id_from_uri(uri: &str) -> Option<&str> {
    uri.split(':').next_back()
}

pub fn parse_images_from_sources(sources: &Value) -> Vec<SpotifyImage> {
    sources.as_array()
        .map(|arr| {
            arr.iter().filter_map(|s| {
                Some(SpotifyImage {
                    url: s["url"].as_str()?.to_string(),
                    height: s["height"].as_u64().map(|h| h as u32),
                    width: s["width"].as_u64().map(|w| w as u32),
                })
            }).collect()
        })
        .unwrap_or_default()
}

pub fn parse_images_nested(images_data: &Value) -> Vec<SpotifyImage> {
    images_data["items"]
        .as_array()
        .map(|imgs| {
            imgs.iter()
                .flat_map(|img| {
                    let empty = vec![];
                    img["sources"].as_array().unwrap_or(&empty).iter().filter_map(|s| {
                        Some(SpotifyImage {
                            url: s["url"].as_str()?.to_string(),
                            height: s["height"].as_u64().map(|h| h as u32),
                            width: s["width"].as_u64().map(|w| w as u32),
                        })
                    }).collect::<Vec<_>>()
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default()
}

pub fn parse_gql_artists(artists_data: &Value) -> Vec<SimpleArtist> {
    let empty = vec![];
    artists_data["items"]
        .as_array()
        .unwrap_or(&empty)
        .iter()
        .filter_map(|a| {
            let uri = a["uri"].as_str()?;
            let artist_id = id_from_uri(uri)?.to_string();
            Some(SimpleArtist {
                id: artist_id.clone(),
                name: a["profile"]["name"].as_str().unwrap_or("").to_string(),
                external_uri: format!("https://open.spotify.com/artist/{}", artist_id),
                images: None,
            })
        })
        .collect()
}

pub fn parse_gql_track(track_val: &Value) -> Option<FullTrack> {
    let (track, parent_uri) = if track_val.get("data").is_some() {
        (&track_val["data"], track_val.get("uri").or_else(|| track_val.get("_uri")))
    } else {
        (track_val, None)
    };

    let uri = track.get("uri").or_else(|| track.get("_uri")).or(parent_uri)
        .and_then(|v| v.as_str())?;
    // Local tracks (added to a Spotify playlist from the desktop app) have a
    // `spotify:local:{artist}:{album}:{title}:{seconds}` URI and no real track id. Parsing them the
    // normal way took the LAST colon segment (the duration) as the "id", so many local tracks ended up
    // sharing an id like "180" → duplicate LazyColumn keys crashed the playlist screen. Parse them
    // properly instead: no Spotify id, real title/artist/album/duration, keeping the URI intact.
    if uri.starts_with("spotify:local:") {
        return parse_local_track(uri);
    }
    let track_id = id_from_uri(uri)?.to_string();

    let duration_ms = track["duration"]["totalMilliseconds"]
        .as_u64()
        .or_else(|| track["trackDuration"]["totalMilliseconds"].as_u64())
        .or_else(|| track["duration_ms"].as_u64())
        .or_else(|| track["durationMs"].as_u64())
        .unwrap_or(0) as u32;

    let explicit = track["contentRating"]["label"].as_str() == Some("EXPLICIT");

    let mut artists = parse_gql_artists(&track["artists"]);
    if artists.is_empty() {
        artists = parse_gql_artists(&track["firstArtist"]);
        let mut others = parse_gql_artists(&track["otherArtists"]);
        artists.append(&mut others);
    }

    let album = track.get("albumOfTrack").and_then(|album_data| {
        let album_uri = album_data["uri"].as_str()?;
        let album_id = id_from_uri(album_uri)?.to_string();

        let images = parse_images_from_sources(&album_data["coverArt"]["sources"]);
        let album_artists = parse_gql_artists(&album_data["artists"]);

        Some(SimpleAlbum {
            id: album_id.clone(),
            name: album_data["name"].as_str().unwrap_or("").to_string(),
            external_uri: format!("https://open.spotify.com/album/{}", album_id),
            release_date: None,
            release_date_precision: None,
            images,
            artists: album_artists,
            album_type: None,
        })
    });

    let isrc = track.get("externalIds")
        .and_then(|eids| eids["isrc"].as_str())
        .unwrap_or("")
        .to_string();

    Some(FullTrack {
        id: Some(track_id.clone()),
        name: track["name"].as_str().unwrap_or("").to_string(),
        duration_ms,
        explicit,
        artists,
        album,
        external_uri: format!("https://open.spotify.com/track/{}", track_id),
        isrc,
        added_at: None,
        in_list: None,
    })
}

/// Decode a field of a `spotify:local:` URI: spaces are encoded as `+`, other chars as `%XX`.
fn local_decode(s: &str) -> String {
    let s = s.replace('+', " ");
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16);
            let lo = (bytes[i + 2] as char).to_digit(16);
            if let (Some(h), Some(l)) = (hi, lo) {
                out.push((h * 16 + l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Build a [`FullTrack`] from a `spotify:local:{artist}:{album}:{title}:{seconds}` URI (a local file the
/// user added to a Spotify playlist from the desktop app). `id` is `None` (no Spotify id) so the UI never
/// collides on it; the URI is preserved so local-music matching can still find the file by name/artist.
fn parse_local_track(uri: &str) -> Option<FullTrack> {
    let parts: Vec<&str> = uri.splitn(6, ':').collect();
    let field = |i: usize| parts.get(i).map(|s| local_decode(s)).unwrap_or_default();
    let artist = field(2);
    let album_name = field(3);
    let title = field(4);
    let duration_ms = parts.get(5).and_then(|s| s.parse::<u32>().ok()).unwrap_or(0) * 1000;

    let artists = if artist.is_empty() {
        Vec::new()
    } else {
        vec![SimpleArtist { id: String::new(), name: artist, external_uri: String::new(), images: None }]
    };
    let album = if album_name.is_empty() {
        None
    } else {
        Some(SimpleAlbum {
            id: String::new(),
            name: album_name,
            external_uri: String::new(),
            release_date: None,
            release_date_precision: None,
            images: Vec::new(),
            artists: Vec::new(),
            album_type: Some("local".to_string()),
        })
    };

    Some(FullTrack {
        id: None,
        name: if title.is_empty() { uri.to_string() } else { title },
        external_uri: uri.to_string(),
        explicit: false,
        duration_ms,
        isrc: String::new(),
        artists,
        album,
        added_at: None,
        in_list: None,
    })
}
