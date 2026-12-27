// core_engine/src/player/wire.rs
//
// The JSON form of what the reducer takes and answers, as `PlayerQueue.kt` writes and reads it.

use crate::player;

/// Reads the wire form of a [`player::Action`]. `None` for anything unrecognised.
pub(crate) fn player_action_from_json(v: &serde_json::Value) -> Option<player::Action> {
    let ms = v.get("ms").and_then(serde_json::Value::as_u64).unwrap_or(0);
    let list = |key: &str| -> Vec<String> {
        v.get(key)
            .and_then(serde_json::Value::as_array)
            .map(|a| {
                a.iter()
                    .filter_map(|t| t.as_str().map(str::to_owned))
                    .collect()
            })
            .unwrap_or_default()
    };
    match v.get("type").and_then(serde_json::Value::as_str)? {
        "set_queue" => Some(player::Action::SetQueue {
            tracks: list("tracks"),
            start: v
                .get("start")
                .and_then(serde_json::Value::as_u64)
                .unwrap_or(0) as usize,
        }),
        "next" => Some(player::Action::Next),
        "previous" if v.get("always").and_then(serde_json::Value::as_bool) == Some(true) => {
            Some(player::Action::PreviousTrack)
        }
        "previous" => Some(player::Action::Previous),
        "seek" => Some(player::Action::Seek(ms)),
        "tick" => Some(player::Action::Tick(ms)),
        "track_ended" => Some(player::Action::TrackEnded),
        "set_repeat" => {
            let repeat = match v.get("repeat").and_then(serde_json::Value::as_str) {
                Some("all") => player::Repeat::All,
                Some("one") => player::Repeat::One,
                _ => player::Repeat::Off,
            };
            Some(player::Action::SetRepeat(repeat))
        }
        "set_shuffle" => Some(player::Action::SetShuffle {
            on: v
                .get("on")
                .and_then(serde_json::Value::as_bool)
                .unwrap_or(false),
            order: list("order"),
        }),
        "clear" => Some(player::Action::Clear),
        _ => None,
    }
}

/// The wire form of a [`player::Effect`].
pub(crate) fn player_effect_to_json(effect: &player::Effect) -> serde_json::Value {
    match effect {
        player::Effect::Play { track, position_ms } => serde_json::json!({
            "type": "play", "track": track, "positionMs": position_ms,
        }),
        player::Effect::SeekTo(ms) => serde_json::json!({ "type": "seek", "positionMs": ms }),
        player::Effect::Stop => serde_json::json!({ "type": "stop" }),
        player::Effect::Persist => serde_json::json!({ "type": "persist" }),
        player::Effect::QueueExhausted { last } => {
            serde_json::json!({ "type": "queue_exhausted", "last": last })
        }
    }
}
