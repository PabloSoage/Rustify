//! Rustify in Home Assistant (`02` E5): the player as a device of one's own MQTT broker, by Home Assistant's
//! discovery. What plays is told as it changes and what the house asks for comes back as orders.
//!
//! The broker is the one typed in Settings, at home: unlike "My devices" and the Jam, nothing here is sealed, since
//! Home Assistant has to read it.

use crate::jam::session::{broker_options, connection};
use rumqttc::{AsyncClient, Event as Mqtt, EventLoop, LastWill, Packet, QoS};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::sync::Notify;
use tokio::task::JoinHandle;

/// Where Home Assistant looks for devices unless told otherwise.
const DISCOVERY: &str = "homeassistant";
/// Orders kept until the app asks: more than these are somebody leaning on a button.
const MAX_ORDERS: usize = 32;
const RETRY: Duration = Duration::from_secs(3);
const RETRY_MAX: Duration = Duration::from_secs(60);

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Config {
    pub host: String,
    pub port: u16,
    #[serde(default)]
    pub tls: bool,
    #[serde(default)]
    pub user: String,
    #[serde(default)]
    pub password: String,
    /// This installation: letters and digits, part of the topics.
    pub id: String,
    /// What the device is called.
    pub name: String,
    /// Whether the volume is the app's to set.
    #[serde(default)]
    pub volume: bool,
}

/// What the house asked for: `do` and, for some, with what.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct Order {
    #[serde(rename = "do")]
    pub action: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub value: Option<String>,
}

/// Connected or not, with why, and the orders since the last time.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct News {
    pub connected: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub problem: Option<String>,
    pub orders: Vec<Order>,
}

/// An order as it came: an object, or its bare name.
fn order(payload: &[u8]) -> Option<Order> {
    let text = std::str::from_utf8(payload).ok()?.trim();
    if text.starts_with('{') {
        return serde_json::from_str(text).ok();
    }
    let (action, value) = text.split_once(' ').map_or((text, None), |(a, v)| (a, Some(v.trim().to_string())));
    (!action.is_empty() && action.len() < 32).then(|| Order { action: action.into(), value })
}

struct Topics {
    state: String,
    orders: String,
    here: String,
    device: String,
}

impl Topics {
    fn of(id: &str) -> Self {
        Topics {
            state: format!("rustify/{id}/state"),
            orders: format!("rustify/{id}/do"),
            here: format!("rustify/{id}/here"),
            device: format!("{DISCOVERY}/device/rustify_{id}/config"),
        }
    }
}

/// The device as Home Assistant reads it: everything it shows, and what each control sends.
fn discovery(cfg: &Config, t: &Topics) -> Value {
    let id = &cfg.id;
    let part = |key: &str, kind: &str, name: &str, icon: &str, more: Value| {
        let mut part = json!({ "p": kind, "unique_id": format!("rustify_{id}_{key}"), "name": name, "icon": icon });
        if let (Some(part), Value::Object(more)) = (part.as_object_mut(), more) {
            part.extend(more);
        }
        part
    };
    let press = |action: &str| json!({ "command_topic": t.orders, "payload_press": action });
    let mut parts = json!({
        "song": part("song", "sensor", "Song", "mdi:music-note", json!({
            // A state in Home Assistant holds 255 characters.
            "value_template": "{{ (value_json.title or '')[:250] }}",
            "json_attributes_topic": t.state,
        })),
        "artist": part("artist", "sensor", "Artist", "mdi:account-music", json!({ "value_template": "{{ (value_json.artist or '')[:250] }}" })),
        "playing": part("playing", "switch", "Playing", "mdi:play-pause", json!({
            "command_topic": t.orders, "payload_on": "play", "payload_off": "pause",
            "state_on": "on", "state_off": "off", "value_template": "{{ 'on' if value_json.playing else 'off' }}",
        })),
        "next": part("next", "button", "Next", "mdi:skip-next", press("next")),
        "previous": part("previous", "button", "Previous", "mdi:skip-previous", press("previous")),
        "like": part("like", "button", "Like", "mdi:heart", press("like")),
        "play": part("play", "text", "Play this", "mdi:magnify", json!({
            "command_topic": t.orders, "max": 255,
            "command_template": "{{ {'do': 'play', 'value': value} | tojson }}",
            "value_template": "{{ '' }}",
        })),
        "cover": part("cover", "image", "Cover", "mdi:album", json!({ "url_topic": t.state, "url_template": "{{ value_json.cover }}" })),
    });
    if cfg.volume {
        parts["volume"] = part("volume", "number", "Volume", "mdi:volume-high", json!({
            "command_topic": t.orders, "min": 0, "max": 100, "unit_of_measurement": "%",
            "command_template": "{{ {'do': 'volume', 'value': value | int | string} | tojson }}",
            "value_template": "{{ value_json.volume }}",
        }));
    }
    json!({
        "dev": { "ids": [format!("rustify_{id}")], "name": cfg.name, "mf": "Rustify", "mdl": "Player" },
        "o": { "name": "Rustify", "sw": env!("CARGO_PKG_VERSION") },
        "cmps": parts,
        "state_topic": t.state,
        "availability_topic": t.here,
        "qos": 1,
    })
}

struct Live {
    client: AsyncClient,
    topics: Topics,
    device: Vec<u8>,
    /// Said again on every connection.
    state: Mutex<Option<Vec<u8>>>,
    news: Mutex<(bool, Option<String>, VecDeque<Order>)>,
    notify: Notify,
    task: Mutex<Option<JoinHandle<()>>>,
}

impl Live {
    async fn say(&self, topic: &str, retain: bool, payload: Vec<u8>) -> Result<(), String> {
        self.client.publish(topic, QoS::AtLeastOnce, retain, payload).await.map_err(|e| e.to_string())
    }

    fn connected(&self, connected: bool, problem: Option<String>) {
        let mut news = crate::locked(&self.news);
        news.0 = connected;
        news.1 = problem;
        drop(news);
        self.notify.notify_one();
    }
}

static SESSION: Mutex<Option<Arc<Live>>> = Mutex::new(None);

fn current() -> Option<Arc<Live>> {
    crate::locked(&SESSION).clone()
}

/// Connects in the background, and again whenever the broker goes away.
pub async fn join(cfg: Config) -> Result<(), String> {
    leave(false).await;
    if cfg.host.is_empty() || cfg.id.is_empty() || !cfg.id.bytes().all(|b| b.is_ascii_alphanumeric()) {
        return Err("no broker".into());
    }
    let topics = Topics::of(&cfg.id);
    let mut opts = broker_options(&format!("rustify-h-{}", cfg.id), &cfg.host, cfg.port, cfg.tls);
    if !cfg.user.is_empty() {
        opts.set_credentials(&cfg.user, &cfg.password);
    }
    opts.set_last_will(LastWill::new(&topics.here, "offline", QoS::AtLeastOnce, true));
    let (client, eventloop) = connection(opts);
    let live = Arc::new(Live {
        client,
        device: discovery(&cfg, &topics).to_string().into_bytes(),
        topics,
        state: Mutex::new(None),
        news: Mutex::new((false, None, VecDeque::new())),
        notify: Notify::new(),
        task: Mutex::new(None),
    });
    let task = tokio::spawn(run(live.clone(), eventloop));
    *crate::locked(&live.task) = Some(task);
    *crate::locked(&SESSION) = Some(live);
    Ok(())
}

async fn run(live: Arc<Live>, mut eventloop: EventLoop) {
    let mut wait = RETRY;
    loop {
        match eventloop.poll().await {
            Ok(Mqtt::Incoming(Packet::ConnAck(_))) => {
                wait = RETRY;
                let t = &live.topics;
                let _ = live.client.subscribe(&t.orders, QoS::AtLeastOnce).await;
                let _ = live.say(&t.device, true, live.device.clone()).await;
                let _ = live.say(&t.here, true, b"online".to_vec()).await;
                let state = crate::locked(&live.state).clone();
                if let Some(state) = state {
                    let _ = live.say(&t.state, true, state).await;
                }
                live.connected(true, None);
            }
            // One that the broker kept was meant for another moment.
            Ok(Mqtt::Incoming(Packet::Publish(p))) if p.topic == live.topics.orders && !p.retain => {
                if let Some(order) = order(&p.payload) {
                    let mut news = crate::locked(&live.news);
                    if news.2.len() >= MAX_ORDERS {
                        news.2.pop_front();
                    }
                    news.2.push_back(order);
                    drop(news);
                    live.notify.notify_one();
                }
            }
            Ok(_) => {}
            Err(e) => {
                live.connected(false, Some(e.to_string()));
                tokio::time::sleep(wait).await;
                wait = (wait * 2).min(RETRY_MAX);
            }
        }
    }
}

/// What plays: `title`, `artist`, `album`, `cover`, `playing`, `volume` (0 to 100), `position` and `duration` in seconds.
pub async fn state(state: &Value) -> Result<(), String> {
    let live = current().ok_or("not connected to the house")?;
    let payload = state.to_string().into_bytes();
    *crate::locked(&live.state) = Some(payload.clone());
    // Without a connection it would only pile up: it is said on the next one.
    if !crate::locked(&live.news).0 {
        return Ok(());
    }
    live.say(&live.topics.state, true, payload).await
}

/// What there is to know, waiting up to `timeout_ms` for something new.
pub async fn poll(timeout_ms: u64) -> News {
    let Some(live) = current() else {
        return News::default();
    };
    if crate::locked(&live.news).2.is_empty() {
        let _ = tokio::time::timeout(Duration::from_millis(timeout_ms), live.notify.notified()).await;
    }
    let mut news = crate::locked(&live.news);
    News { connected: news.0, problem: news.1.clone(), orders: news.2.drain(..).collect() }
}

/// Goes away; with `forget`, the device goes from Home Assistant too.
pub async fn leave(forget: bool) {
    let Some(live) = crate::locked(&SESSION).take() else {
        return;
    };
    if crate::locked(&live.news).0 {
        let _ = live.say(&live.topics.here, true, b"offline".to_vec()).await;
        if forget {
            for topic in [&live.topics.device, &live.topics.state, &live.topics.here] {
                let _ = live.say(topic, true, Vec::new()).await;
            }
        }
        let _ = live.client.disconnect().await;
        // The loop still has to send all that.
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
    let task = crate::locked(&live.task).take();
    if let Some(task) = task {
        task.abort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use rumqttc::mqttbytes::v4::{self, ConnAck, ConnectReturnCode, Publish, SubAck, SubscribeReasonCode};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    fn config(port: u16) -> Config {
        Config {
            host: "127.0.0.1".into(), port, tls: false, user: "me".into(), password: "secret".into(),
            id: "abc123".into(), name: "Kitchen".into(), volume: true,
        }
    }

    #[test]
    fn an_order_is_an_object_or_a_word() {
        assert_eq!(order(b"next"), Some(Order { action: "next".into(), value: None }));
        assert_eq!(order(b"volume 40"), Some(Order { action: "volume".into(), value: Some("40".into()) }));
        let said = order(r#"{"do":"play","value":"caf\u00e9 \"x\""}"#.as_bytes()).unwrap();
        assert_eq!(said.value.as_deref(), Some("café \"x\""));
        for no in [&b""[..], b"{", b"\xff\xfe", &[b'a'; 40]] {
            assert_eq!(order(no), None);
        }
    }

    #[test]
    fn the_device_has_what_is_offered_and_no_password() {
        let with = discovery(&config(1), &Topics::of("abc123"));
        assert_eq!(with["cmps"]["volume"]["p"], "number");
        assert_eq!(with["cmps"]["next"]["command_topic"], "rustify/abc123/do");
        assert!(!with.to_string().contains("secret"));
        let without = discovery(&Config { volume: false, ..config(1) }, &Topics::of("abc123"));
        assert!(without["cmps"].get("volume").is_none());
        for part in with["cmps"].as_object().unwrap().values() {
            assert!(part["p"].is_string() && part["unique_id"].is_string(), "{part}");
        }
    }

    /// A broker of one connection: answers what it must, sends an order once subscribed, and says what was published.
    async fn broker(listener: tokio::net::TcpListener) -> Vec<(String, Vec<u8>)> {
        let (mut socket, _) = listener.accept().await.unwrap();
        let mut heard = Vec::new();
        let mut buffer = bytes::BytesMut::new();
        loop {
            let mut out = bytes::BytesMut::new();
            while let Ok(packet) = Packet::read(&mut buffer, 1 << 20) {
                match packet {
                    Packet::Connect(c) => {
                        assert_eq!(c.login.map(|l| l.username).as_deref(), Some("me"));
                        ConnAck::new(ConnectReturnCode::Success, false).write(&mut out).unwrap();
                    }
                    Packet::Subscribe(s) => {
                        SubAck::new(s.pkid, vec![SubscribeReasonCode::Success(QoS::AtLeastOnce)]).write(&mut out).unwrap();
                        let mut kept = Publish::new("rustify/abc123/do", QoS::AtMostOnce, "pause");
                        kept.retain = true;
                        kept.write(&mut out).unwrap();
                        Publish::new("rustify/abc123/do", QoS::AtMostOnce, "next").write(&mut out).unwrap();
                    }
                    Packet::Publish(p) => {
                        v4::PubAck::new(p.pkid).write(&mut out).unwrap();
                        heard.push((p.topic, p.payload.to_vec()));
                    }
                    Packet::Disconnect => return heard,
                    _ => {}
                }
            }
            socket.write_all(&out).await.unwrap();
            if socket.read_buf(&mut buffer).await.unwrap_or(0) == 0 {
                return heard;
            }
        }
    }

    #[tokio::test]
    async fn the_house_hears_what_plays_and_is_obeyed() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let broker = tokio::spawn(broker(listener));
        join(config(port)).await.unwrap();
        state(&json!({ "title": "A" })).await.unwrap();
        let mut orders = Vec::new();
        for _ in 0..50 {
            orders.extend(poll(100).await.orders);
            if !orders.is_empty() {
                break;
            }
        }
        assert_eq!(orders, [Order { action: "next".into(), value: None }], "and not the one the broker had kept");
        state(&json!({ "title": "B" })).await.unwrap();
        leave(true).await;
        let heard = tokio::time::timeout(Duration::from_secs(5), broker).await.unwrap().unwrap();
        let of = |topic: &str| heard.iter().filter(|(t, _)| t == topic).map(|(_, p)| String::from_utf8_lossy(p).into_owned()).collect::<Vec<_>>();
        assert!(of("homeassistant/device/rustify_abc123/config")[0].contains("Kitchen"));
        assert_eq!(of("homeassistant/device/rustify_abc123/config").last().unwrap(), "", "forgotten");
        assert!(of("rustify/abc123/state").iter().any(|s| s.contains("\"B\"")));
        assert_eq!(poll(1).await, News::default());
    }
}
