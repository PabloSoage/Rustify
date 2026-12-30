// core_engine/src/metrics/recent.rs
//
// What the account played outside Rustify: Spotify's own apps, a speaker, the car.
//
// Spotify answers the last 50 plays of 30 s or more (`me/player/recently-played`) and nothing older,
// so the history is only complete if it is asked more often than 50 songs go by. That is what the
// apps do while they run, and Android also with them closed.
//
// The answer has one time per play, `played_at`, and no time listened. Two things follow:
//
// - The song's whole length is taken as listened, as stats.fm does. An Extended Streaming History
//   says the real time, but it is weeks away.
// - The same play can reach the history twice with different numbers: from here and from a later
//   export, or from here and from Rustify itself when it played through Spotify's web player. The
//   exact key of an import cannot see that, so [`Heard`] compares by song and time.

use super::{Event, ImportReport, ORIGIN_RECENT};
use crate::env::Env;
use crate::search::fold;
use crate::spotify::client::{SpotifyClient, SpotifyResult};
use crate::spotify::models::FullTrack;
use std::collections::HashMap;

/// How far the store is read back past the oldest play answered: a long song, and the tolerance.
const MARGIN_MS: i64 = 6 * 3_600_000;

/// Brings in the account's last plays. Asking again adds nothing twice.
pub async fn sync<E: Env>(client: &SpotifyClient<E>) -> SpotifyResult<ImportReport> {
    let plays: Vec<Event> = client
        .recently_played()
        .await?
        .into_iter()
        .filter_map(|(track, played_at)| event_of(track, &played_at))
        .collect();
    let Some(oldest) = plays.iter().map(|e| e.started_at).min() else {
        return Ok(ImportReport::default());
    };
    let existing = super::load_since::<E>(oldest - MARGIN_MS).await?;
    Ok(super::add::<E>(plays, &existing).await?)
}

/// `played_at` is not documented as the start or the end; what people measure is the end, and
/// [`Heard`] allows for the other when it matters.
fn event_of(track: FullTrack, played_at: &str) -> Option<Event> {
    let end = super::parse_iso_utc(played_at)?;
    if track.name.trim().is_empty() {
        return None;
    }
    let duration = i64::from(track.duration_ms);
    let album = track.album;
    Some(Event {
        track_id: track.id.unwrap_or_default(),
        isrc: track.isrc,
        track_name: track.name,
        artist_ids: track.artists.iter().map(|a| a.id.clone()).collect(),
        artist_names: track.artists.into_iter().map(|a| a.name).collect(),
        image_url: album.as_ref().and_then(|a| a.images.first()).map(|i| i.url.clone()).unwrap_or_default(),
        album_id: album.as_ref().map(|a| a.id.clone()).unwrap_or_default(),
        album_name: album.map(|a| a.name).unwrap_or_default(),
        duration_ms: duration,
        started_at: end - duration,
        listened_ms: duration,
        // Spotify lists nothing shorter than the 30 s a play needs to count.
        counted: true,
        completed: false,
        source: "spotify".into(),
        origin: Some(ORIGIN_RECENT.into()),
        apart: false,
    })
}

fn is_recent(event: &Event) -> bool {
    event.origin.as_deref() == Some(ORIGIN_RECENT)
}

struct Span {
    start: i64,
    end: i64,
    recent: bool,
}

/// The plays already known, by song, to recognise the same one told by two sources. Empty, and free,
/// when nothing on either side came from "recently played".
pub(super) struct Heard {
    needed: bool,
    by_song: HashMap<String, Vec<Span>>,
}

impl Heard {
    pub(super) fn of(existing: &[Event], incoming: &[Event]) -> Self {
        let needed = existing.iter().chain(incoming).any(is_recent);
        let mut heard = Heard { needed, by_song: HashMap::new() };
        for event in existing {
            heard.insert(event);
        }
        heard
    }

    /// By id, and by name and artist: an export can name another release of the same recording.
    fn songs(event: &Event) -> impl Iterator<Item = String> {
        let id = (!event.track_id.is_empty()).then(|| event.track_id.clone());
        let artist = event.artist_names.first().map(|a| fold(a)).unwrap_or_default();
        id.into_iter().chain([format!("{}|{artist}", fold(&event.track_name))])
    }

    pub(super) fn insert(&mut self, event: &Event) {
        if !self.needed {
            return;
        }
        for song in Self::songs(event) {
            self.by_song.entry(song).or_default().push(Span {
                start: event.started_at,
                end: event.started_at + event.listened_ms,
                recent: is_recent(event),
            });
        }
    }

    pub(super) fn contains(&self, event: &Event) -> bool {
        if !self.needed {
            return false;
        }
        let (start, end, recent) = (event.started_at, event.started_at + event.listened_ms, is_recent(event));
        // Up to a minute between two clocks, and never enough to swallow a song on repeat.
        let near = (event.listened_ms / 2).clamp(15_000, 60_000);
        let same = |known: &Span| match (recent, known.recent) {
            // The same answer again: the same instant, or it is another play.
            (true, true) => (known.end - end).abs() <= 1_000,
            (true, false) => (known.end - end).abs() <= near || (known.start - end).abs() <= near,
            (false, true) => (known.end - end).abs() <= near || (known.end - start).abs() <= near,
            (false, false) => false,
        };
        Self::songs(event).any(|song| self.by_song.get(&song).is_some_and(|spans| spans.iter().any(same)))
    }
}

#[cfg(test)]
mod tests {
    use super::super::{import, load_all, record};
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;
    use serde_json::{json, Value};

    const URL: &str = "https://api.spotify.com/v1/me/player/recently-played?limit=50";

    fn item(id: &str, name: &str, played_at: &str) -> Value {
        json!({
            "played_at": played_at,
            "track": {
                "id": id, "name": name, "duration_ms": 200_000, "explicit": false,
                "external_urls": { "spotify": "" }, "external_ids": { "isrc": "ISRC1" },
                "artists": [{ "id": "ar", "name": "Björk", "external_urls": { "spotify": "" } }],
                "album": { "id": "al", "name": "Homogenic", "external_urls": { "spotify": "" },
                           "images": [{ "url": "https://i/c.jpg", "width": 640, "height": 640 }], "artists": [] },
            },
        })
    }

    async fn synced(items: Vec<Value>) -> ImportReport {
        mock::on_url(URL, HttpResponse::ok(json!({ "items": items }).to_string()));
        sync(&SpotifyClient::<MockEnv>::signed_in("t")).await.unwrap()
    }

    #[tokio::test]
    async fn what_was_played_elsewhere_is_kept_once() {
        let _guard = mock::lock_and_reset();
        let items = || vec![
            item("b", "Bachelorette", "2026-12-24T10:10:00.123Z"),
            item("a", "Jóga", "2026-12-24T10:00:00Z"),
        ];
        assert_eq!(synced(items()).await, ImportReport { read: 2, added: 2, duplicates: 0 });
        assert_eq!(synced(items()).await, ImportReport { read: 2, added: 0, duplicates: 2 });
        let all = load_all::<MockEnv>().await.unwrap();
        assert_eq!(all.len(), 2);
        assert_eq!((all[0].track_id.as_str(), all[0].album_name.as_str(), all[0].isrc.as_str()), ("a", "Homogenic", "ISRC1"));
        assert_eq!(all[0].started_at + 200_000, all[0].started_at + all[0].listened_ms);
        assert!(all[0].counted && all[0].origin.as_deref() == Some(ORIGIN_RECENT));
    }

    #[tokio::test]
    async fn a_song_on_repeat_is_every_one_of_its_plays() {
        let _guard = mock::lock_and_reset();
        let report = synced(vec![
            item("a", "Jóga", "2026-12-24T10:06:40Z"),
            item("a", "Jóga", "2026-12-24T10:03:20Z"),
            item("a", "Jóga", "2026-12-24T10:00:00Z"),
        ]).await;
        assert_eq!(report.added, 3);
    }

    #[tokio::test]
    async fn a_later_export_does_not_count_the_same_plays_again() {
        let _guard = mock::lock_and_reset();
        synced(vec![item("a", "Jóga", "2026-12-24T10:00:00Z")]).await;
        let row = |uri: &str, ts: &str| json!({
            "ts": ts, "ms_played": 180_000, "master_metadata_track_name": "Joga",
            "master_metadata_album_artist_name": "Björk", "master_metadata_album_album_name": "Homogenic",
            "spotify_track_uri": uri,
        });
        // The same play from another release of the song, and a play from the day before.
        let export = json!([row("spotify:track:other", "2026-12-24T10:00:02Z"), row("spotify:track:a", "2026-12-23T10:00:00Z")]);
        let report = import::<MockEnv>(&export.to_string()).await.unwrap();
        assert_eq!(report, ImportReport { read: 2, added: 1, duplicates: 1 });
    }

    #[tokio::test]
    async fn what_rustify_played_through_spotifys_web_player_is_not_counted_twice() {
        let _guard = mock::lock_and_reset();
        let end = super::super::parse_iso_utc("2026-12-24T10:00:00Z").unwrap();
        record::<MockEnv>(Event {
            track_id: "a".into(), track_name: "Jóga".into(), started_at: end - 198_000, listened_ms: 197_000,
            counted: true, source: "spotify-web".into(), ..Event::default()
        }).await.unwrap();
        assert_eq!(synced(vec![item("a", "Jóga", "2026-12-24T10:00:00Z")]).await.duplicates, 1);
    }

    #[tokio::test]
    async fn signed_out_it_says_so_without_asking_as_nobody() {
        let _guard = mock::lock_and_reset();
        assert!(sync(&SpotifyClient::<MockEnv>::new()).await.is_err());
        assert!(mock::state().requests.is_empty());
    }
}