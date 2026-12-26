// core_engine/src/youtube/segments.rs
//
// The parts of a music video that are not the song: a spoken intro, a scene in the middle, credits over
// silence. SponsorBlock's users mark them ("music_offtopic") and its API gives them to anyone.
//
// It is asked by the first four digits of the video id's hash, the way it offers for not being told what
// is watched: the answer has every video starting like that, and which one was meant stays here.

use crate::env::{Env, EnvError, HttpRequest};
use serde::Serialize;
use serde_json::Value;
use sha2::{Digest, Sha256};

const API: &str = "https://sponsor.ajay.app/api/skipSegments";
/// Shorter than this is not worth the cut one hears.
const SHORTEST_MS: i64 = 1_000;
/// If less than this would be left, the marks are wrong and not the video.
const LEAST_MUSIC_MS: i64 = 30_000;

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NonMusic {
    /// Start and end of each part, in milliseconds, in order and apart from each other.
    pub cuts: Vec<(i64, i64)>,
    /// How long the video they were marked on is; 0 when nobody wrote it down.
    pub video_ms: i64,
}

pub async fn non_music<E: Env>(video_id: &str) -> Result<NonMusic, EnvError> {
    let hash: String = Sha256::digest(video_id).iter().take(2).map(|b| format!("{b:02x}")).collect();
    let request = HttpRequest::get(format!("{API}/{hash}?category=music_offtopic")).timeout_ms(8_000);
    let response = E::fetch(request).await?;
    // "Nobody marked anything" is a 404 there.
    if response.status == 404 {
        return Ok(NonMusic::default());
    }
    if !response.is_success() {
        return Err(EnvError::Fetch(format!("SponsorBlock answered {}", response.status)));
    }
    Ok(pick(video_id, &response.json()?))
}

fn pick(video_id: &str, answer: &Value) -> NonMusic {
    let video = answer.as_array().into_iter().flatten().find(|v| v["videoID"] == video_id);
    let segments = video.and_then(|v| v["segments"].as_array()).map(Vec::as_slice).unwrap_or_default();
    let ms = |v: &Value| (v.as_f64().unwrap_or(0.0) * 1_000.0).round() as i64;
    let mut found: Vec<(i64, i64)> = segments
        .iter()
        .filter(|s| s["category"] == "music_offtopic" && s["actionType"] == "skip" && s["votes"].as_i64().unwrap_or(0) >= 0)
        .map(|s| (ms(&s["segment"][0]).max(0), ms(&s["segment"][1])))
        .collect();
    found.sort_unstable();
    let mut cuts: Vec<(i64, i64)> = Vec::new();
    for (start, end) in found {
        match cuts.last_mut() {
            Some(last) if start <= last.1 + SHORTEST_MS => last.1 = last.1.max(end),
            _ => cuts.push((start, end)),
        }
    }
    cuts.retain(|(start, end)| end - start >= SHORTEST_MS);
    let video_ms = segments.iter().map(|s| ms(&s["videoDuration"])).max().unwrap_or(0);
    let cut: i64 = cuts.iter().map(|(start, end)| end - start).sum();
    if video_ms > 0 && video_ms - cut < LEAST_MUSIC_MS {
        cuts.clear();
    }
    NonMusic { cuts, video_ms }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;
    use serde_json::json;

    fn segment(from: f64, to: f64, votes: i64) -> Value {
        json!({ "category": "music_offtopic", "actionType": "skip", "segment": [from, to], "videoDuration": 281.936, "votes": votes })
    }

    #[tokio::test]
    async fn only_the_hashs_first_digits_leave_and_only_that_video_comes_back() {
        let _guard = mock::lock_and_reset();
        let id = "kJQP7kiw5Fk";
        let body = json!([
            { "videoID": "F9N_B2y5qdk", "segments": [segment(0.0, 60.0, 0)] },
            { "videoID": id, "segments": [segment(0.0, 8.772, 0)] }
        ]);
        mock::on_prefix(API, HttpResponse::ok(body.to_string()));
        let found = non_music::<MockEnv>(id).await.unwrap();
        assert_eq!(found, NonMusic { cuts: vec![(0, 8_772)], video_ms: 281_936 });
        let asked = mock::state().requests[0].url.clone();
        assert!(!asked.contains(id), "{asked}");
        assert_eq!(asked.strip_prefix(API).unwrap().find('?'), Some(5), "{asked}");
    }

    #[tokio::test]
    async fn a_video_nobody_marked_has_nothing_to_skip() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix(API, HttpResponse { status: 404, ..HttpResponse::ok("Not Found") });
        assert_eq!(non_music::<MockEnv>("x").await.unwrap(), NonMusic::default());
        mock::state().response_prefixes.clear();
        mock::on_prefix(API, HttpResponse { status: 500, ..HttpResponse::ok("") });
        assert!(non_music::<MockEnv>("x").await.is_err());
    }

    #[test]
    fn marks_that_touch_are_one_and_the_voted_down_do_not_count() {
        let of = |segments: Vec<Value>| pick("v", &json!([{ "videoID": "v", "segments": segments }])).cuts;
        assert_eq!(of(vec![segment(100.0, 120.0, 0), segment(0.0, 5.0, 3), segment(4.0, 9.5, 0)]), [(0, 9_500), (100_000, 120_000)]);
        assert!(of(vec![segment(0.0, 20.0, -2), segment(30.0, 30.4, 0)]).is_empty());
        assert!(of(vec![segment(0.0, 270.0, 0)]).is_empty(), "nearly the whole video");
    }
}
