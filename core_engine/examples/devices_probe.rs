//! Another of the person's devices, for checking `devices` and the app's side of it ("My devices")
//! against a real broker. It says it plays a song, answers what it is asked, and does each thing in
//! `ACTIONS` in turn, printing what comes back:
//!
//! ```text
//! cargo run --example devices_probe -- broker.hivemq.com 8883 KEY 40 control:pause,control:play,give,together
//! ```
//!
//! KEY `new` makes one and prints it. `silent` as the first action stops it from claiming to play.

use core_engine::devices::{self, Config, Event};
use serde_json::{json, Value};
use std::time::{Duration, Instant};

fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as i64
}

fn song(id: &str, name: &str) -> Value {
    json!({ "id": id, "name": name, "externalUri": "", "explicit": false, "durationMs": 213_000, "isrc": "",
        "artists": [{ "id": "UCuAXFkgsw1L7xaCfnd5JJOw", "name": "Rick Astley" }] })
}

fn status(playing: bool) -> Value {
    json!({ "id": "probe", "name": "Probe", "kind": "DESKTOP", "playing": playing,
        "track": song("ytm:dQw4w9WgXcQ", "Never Gonna Give You Up"), "index": 0, "queueSize": 2,
        "positionMs": 30_000, "durationMs": 213_000, "atMs": now_ms() })
}

fn session() -> Value {
    json!({ "tracks": [song("ytm:dQw4w9WgXcQ", "Never Gonna Give You Up"), song("ytm:yPYZpwSpKmA", "Together Forever")],
        "index": 0, "positionMs": 30_000, "atMs": now_ms(), "playing": true })
}

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let port: u16 = args[1].parse().unwrap();
    let key = if args[2] == "new" { devices::new_key() } else { args[2].clone() };
    if args[2] == "new" {
        println!("key {key}");
        return;
    }
    let seconds: u64 = args[3].parse().unwrap();
    let mut actions: Vec<String> =
        args.get(4).map(|a| a.split(',').rev().map(str::to_owned).collect()).unwrap_or_default();
    let mut playing = actions.last().map(String::as_str) != Some("silent");
    if !playing {
        actions.pop();
    }

    let started = Instant::now();
    let say = |what: String| println!("{:6} ms  {what}", started.elapsed().as_millis());
    devices::join(Config { broker_host: args[0].clone(), broker_port: port, tls: port == 8883, key, id: "probe".into() })
        .await
        .expect("join");
    devices::publish(&status(playing)).await.expect("publish");
    let mut other: Option<String> = None;
    let mut next = Instant::now() + Duration::from_secs(4);
    while started.elapsed() < Duration::from_secs(seconds) {
        for event in devices::poll(500).await {
            match event {
                Event::Devices { devices } => {
                    for (id, d) in &devices {
                        say(format!(
                            "device {} ({id}) playing={} track={} position={} room={}",
                            d["name"], d["playing"], d["track"]["name"], d["positionMs"], d["room"]
                        ));
                        other = Some(id.clone());
                    }
                    if devices.is_empty() {
                        say("no other device".into());
                    }
                }
                Event::Message { from, body } => {
                    let text = body.to_string();
                    say(format!("from {from}: {} ({} bytes)", text.chars().take(170).collect::<String>(), text.len()));
                    let answer = match body["type"].as_str() {
                        Some("give") => Some(json!({ "type": "session", "request": body["request"], "session": session() })),
                        Some("session") => {
                            playing = true;
                            Some(json!({ "type": "took", "request": body["request"] }))
                        }
                        Some("took") => {
                            playing = false;
                            None
                        }
                        Some("control") => {
                            playing = body["action"] != "pause";
                            None
                        }
                        _ => None,
                    };
                    if let Some(answer) = answer {
                        devices::send(&from, answer).await.expect("answer");
                    }
                    devices::publish(&status(playing)).await.expect("publish");
                }
                event => say(format!("{event:?}")),
            }
        }
        if Instant::now() < next {
            continue;
        }
        if let (Some(to), Some(action)) = (&other, actions.last().cloned()) {
            actions.pop();
            let body = match action.split_once(':') {
                Some(("control", what)) => json!({ "type": "control", "action": what, "request": "" }),
                Some(("seek", ms)) => json!({ "type": "control", "action": "seek", "positionMs": ms.parse::<i64>().unwrap(), "request": "" }),
                _ if action == "session" => json!({ "type": "session", "request": "probe-session", "session": session() }),
                _ => json!({ "type": action, "request": format!("probe-{action}") }),
            };
            say(format!("asking: {action}"));
            devices::send(to, body).await.expect("send");
            next = Instant::now() + Duration::from_secs(5);
        }
    }
    devices::leave().await;
}
