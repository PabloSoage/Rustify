// core_engine/src/devices.rs
//
// "My devices": the person's own phones, tablets and computers seeing and driving each other, without
// a server of ours or an account of theirs.
//
// ## How they find each other
//
// They already share a place: the Drive copy. It holds a random 256-bit key (`new_key`), the topic and
// the encryption both derive from it, and whoever does not have it sees a random name and noise, the
// broker included. Same transport as Jam (`jam/session.rs`), one connection of its own: a device can be
// in someone's Jam and still be driven from the person's tablet.
//
// ## Topics under the key's
//
// - `d/<id>`: what a device is and is doing, **retained**, so one that opens later sees the others at
//   once. The broker's last will empties it when a device drops.
// - `to/<id>`: something asked of that device, or answered to it.
//
// ## What a message is
//
// The body is the app's and opaque here. Around it go who sent it, to whom, when, and a random id: a
// broker that kept a sealed "play" could deliver it again tomorrow or to another device, so a message
// that names another device, is older than two minutes, or was already seen is dropped.

use crate::jam::session::{broker_options, connection};
use crate::sealed;
use rumqttc::{AsyncClient, Event as Mqtt, EventLoop, LastWill, Packet, QoS};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::sync::Notify;
use tokio::task::JoinHandle;

const MAX_PLAIN: usize = 16 * 1024 * 1024;
const MAX_EVENTS: usize = 256;
const RETRY: Duration = Duration::from_secs(3);
/// While the broker cannot be reached at all: a phone in a tunnel should not wake its radio every 3 s.
const RETRY_MAX: Duration = Duration::from_secs(60);
/// Two devices' clocks agree to about a second; this forgives one that is badly set.
const FRESH_MS: i64 = 120_000;

/// A new key for the person's devices, as base64.
pub fn new_key() -> String {
    use base64::Engine;
    let mut key = [0u8; 32];
    getrandom::getrandom(&mut key).expect("system random");
    base64::engine::general_purpose::STANDARD.encode(key)
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Config {
    pub broker_host: String,
    pub broker_port: u16,
    pub tls: bool,
    pub key: String,
    /// This device, stable across runs.
    pub id: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Message {
    from: String,
    to: String,
    at_ms: i64,
    nonce: String,
    body: Value,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum Event {
    Connected,
    Disconnected { reason: String },
    /// Every other device there is, by id, as it last described itself.
    Devices { devices: BTreeMap<String, Value> },
    Message { from: String, body: Value },
}

struct Group {
    topic: String,
    key: [u8; 32],
}

impl Group {
    fn new(key: &str) -> Option<Self> {
        use base64::Engine;
        let secret: [u8; 32] = base64::engine::general_purpose::STANDARD.decode(key).ok()?.try_into().ok()?;
        let digest = Sha256::digest([b"rustify-devices-topic:".as_slice(), &secret].concat());
        let hex: String = digest[..16].iter().map(|b| format!("{b:02x}")).collect();
        let mut key = [0u8; 32];
        hkdf::Hkdf::<Sha256>::new(Some(b"rustify-devices-v1"), &secret)
            .expand(b"payload key", &mut key)
            .expect("32 bytes is a valid HKDF length");
        Some(Group { topic: format!("rustify/devices/v1/{hex}"), key })
    }
}

/// What arrived so far, apart from the connection so it can be tested without one.
struct Inbox {
    me: String,
    group: Group,
    others: BTreeMap<String, Value>,
    seen: VecDeque<String>,
}

impl Inbox {
    fn on_publish(&mut self, topic: &str, payload: &[u8], now: i64) -> Option<Event> {
        let leaf = topic.strip_prefix(&self.group.topic)?.strip_prefix('/')?;
        if let Some(id) = leaf.strip_prefix("d/") {
            if id == self.me {
                return None;
            }
            if payload.is_empty() {
                self.others.remove(id)?;
            } else {
                let status: Value = serde_json::from_slice(&sealed::open(&self.group.key, payload, MAX_PLAIN)?).ok()?;
                // The name of the topic is outside the seal: it has to match what is inside.
                if status["id"].as_str() != Some(id) {
                    return None;
                }
                self.others.insert(id.to_string(), status);
            }
            return Some(Event::Devices { devices: self.others.clone() });
        }
        if leaf.strip_prefix("to/") != Some(self.me.as_str()) {
            return None;
        }
        let m: Message = serde_json::from_slice(&sealed::open(&self.group.key, payload, MAX_PLAIN)?).ok()?;
        if m.to != self.me || m.from == self.me || (now - m.at_ms).abs() > FRESH_MS || self.seen.contains(&m.nonce) {
            return None;
        }
        if self.seen.len() >= MAX_EVENTS {
            self.seen.pop_front();
        }
        self.seen.push_back(m.nonce);
        Some(Event::Message { from: m.from, body: m.body })
    }
}

struct Live {
    client: AsyncClient,
    inbox: Mutex<Inbox>,
    topic: String,
    key: [u8; 32],
    me: String,
    /// This device as it last described itself, said again on every reconnection.
    status: Mutex<Option<Vec<u8>>>,
    events: Mutex<VecDeque<Event>>,
    notify: Notify,
    task: Mutex<Option<JoinHandle<()>>>,
}

impl Live {
    fn push(&self, event: Event) {
        let mut q = crate::locked(&self.events);
        // Only the last list of devices matters.
        if matches!(event, Event::Devices { .. }) {
            q.retain(|e| !matches!(e, Event::Devices { .. }));
        }
        if q.len() >= MAX_EVENTS {
            q.pop_front();
        }
        q.push_back(event);
        drop(q);
        self.notify.notify_one();
    }

    async fn publish(&self, leaf: &str, retain: bool, payload: Vec<u8>) -> Result<(), String> {
        self.client
            .publish(format!("{}/{leaf}", self.topic), QoS::AtLeastOnce, retain, payload)
            .await
            .map_err(|e| e.to_string())
    }
}

static SESSION: Mutex<Option<Arc<Live>>> = Mutex::new(None);

fn current() -> Result<Arc<Live>, String> {
    crate::locked(&SESSION).clone().ok_or_else(|| "not connected to the other devices".into())
}

/// Connects in the background, and keeps trying: unlike a Jam nobody is waiting for it, so there is
/// nothing to fail. What happens arrives through [`poll`].
pub async fn join(cfg: Config) -> Result<(), String> {
    leave().await;
    let group = Group::new(&cfg.key).ok_or("not a devices key")?;
    let mut opts = broker_options(&format!("rustify-d-{}", cfg.id), &cfg.broker_host, cfg.broker_port, cfg.tls);
    opts.set_last_will(LastWill::new(format!("{}/d/{}", group.topic, cfg.id), Vec::<u8>::new(), QoS::AtLeastOnce, true));
    let (client, eventloop) = connection(opts);
    let live = Arc::new(Live {
        client,
        topic: group.topic.clone(),
        key: group.key,
        me: cfg.id.clone(),
        inbox: Mutex::new(Inbox { me: cfg.id, group, others: BTreeMap::new(), seen: VecDeque::new() }),
        status: Mutex::new(None),
        events: Mutex::new(VecDeque::new()),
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
    let mut connected = false;
    loop {
        match eventloop.poll().await {
            Ok(Mqtt::Incoming(Packet::ConnAck(_))) => {
                wait = RETRY;
                connected = true;
                for leaf in ["d/+".to_string(), format!("to/{}", live.me)] {
                    let _ = live.client.subscribe(format!("{}/{leaf}", live.topic), QoS::AtLeastOnce).await;
                }
                let status = crate::locked(&live.status).clone();
                if let Some(status) = status {
                    let _ = live.publish(&format!("d/{}", live.me), true, status).await;
                }
                live.push(Event::Connected);
            }
            Ok(Mqtt::Incoming(Packet::Publish(p))) => {
                let heard = crate::locked(&live.inbox).on_publish(&p.topic, &p.payload, now_ms());
                if let Some(event) = heard {
                    live.push(event);
                }
            }
            Ok(_) => {}
            Err(e) => {
                if connected {
                    connected = false;
                    crate::locked(&live.inbox).others.clear();
                    live.push(Event::Disconnected { reason: e.to_string() });
                }
                tokio::time::sleep(wait).await;
                wait = (wait * 2).min(RETRY_MAX);
            }
        }
    }
}

fn now_ms() -> i64 {
    <crate::env::android::AndroidEnv as crate::env::Env>::now_ms()
}

pub async fn poll(timeout_ms: u64) -> Vec<Event> {
    let Ok(live) = current() else {
        return Vec::new();
    };
    let ready = !crate::locked(&live.events).is_empty();
    if !ready {
        let _ = tokio::time::timeout(Duration::from_millis(timeout_ms), live.notify.notified()).await;
    }
    let events = crate::locked(&live.events).drain(..).collect();
    events
}

/// Where this device is connected, as nothing but "the same place" or "another": the address its network shows the world,
/// mixed with the devices' key, so that what the others are told is no address.
pub async fn place<E: crate::env::Env>(key: &str) -> Result<String, String> {
    // By its number, to be answered about the old kind of address: of the new kind each device has its own.
    let ask = crate::env::HttpRequest::get("https://1.1.1.1/cdn-cgi/trace").header("User-Agent", "Rustify").timeout_ms(8_000);
    let answer = E::fetch(ask).await.map_err(|e| e.to_string())?;
    place_of(key, &String::from_utf8_lossy(&answer.body)).ok_or_else(|| "it did not say".into())
}

fn place_of(key: &str, trace: &str) -> Option<String> {
    let address: std::net::IpAddr = trace.lines().find_map(|l| l.strip_prefix("ip="))?.trim().parse().ok()?;
    let digest = Sha256::digest(format!("rustify place|{key}|{address}"));
    Some(digest[..12].iter().map(|b| format!("{b:02x}")).collect())
}

/// Describes this device to the others: `status` must carry its `id`.
pub async fn publish(status: &Value) -> Result<(), String> {
    let live = current()?;
    if status["id"].as_str() != Some(live.me.as_str()) {
        return Err("a device can only describe itself".into());
    }
    let payload = sealed::seal(&live.key, status.to_string().as_bytes());
    *crate::locked(&live.status) = Some(payload.clone());
    live.publish(&format!("d/{}", live.me), true, payload).await
}

/// Asks something of another device, or answers it.
pub async fn send(to: &str, body: Value) -> Result<(), String> {
    let live = current()?;
    let mut nonce = [0u8; 12];
    getrandom::getrandom(&mut nonce).map_err(|e| e.to_string())?;
    let m = Message {
        from: live.me.clone(),
        to: to.to_string(),
        at_ms: now_ms(),
        nonce: nonce.iter().map(|b| format!("{b:02x}")).collect(),
        body,
    };
    let plain = serde_json::to_vec(&m).map_err(|e| e.to_string())?;
    live.publish(&format!("to/{to}"), false, sealed::seal(&live.key, &plain)).await
}

pub async fn leave() {
    let Some(live) = crate::locked(&SESSION).take() else {
        return;
    };
    let _ = live.publish(&format!("d/{}", live.me), true, Vec::new()).await;
    let _ = live.client.disconnect().await;
    tokio::time::sleep(Duration::from_millis(200)).await;
    let task = crate::locked(&live.task).take();
    if let Some(task) = task {
        task.abort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const NOW: i64 = 1_800_000_000_000;

    fn inbox(key: &str, me: &str) -> Inbox {
        Inbox { me: me.into(), group: Group::new(key).unwrap(), others: BTreeMap::new(), seen: VecDeque::new() }
    }

    fn message(i: &Inbox, to: &str, at_ms: i64, nonce: &str) -> Vec<u8> {
        let m = Message { from: "tablet".into(), to: to.into(), at_ms, nonce: nonce.into(), body: json!({"type":"play"}) };
        sealed::seal(&i.group.key, &serde_json::to_vec(&m).unwrap())
    }

    #[test]
    fn a_place_is_the_same_for_whoever_has_the_key() {
        let at = |key, ip: &str| place_of(key, &format!("fl=1\nip={ip}\nts=2\n"));
        assert_eq!(at("k", "203.0.113.7"), at("k", "203.0.113.7"));
        assert_ne!(at("k", "203.0.113.7"), at("k", "203.0.113.8"));
        assert_ne!(at("k", "203.0.113.7"), at("j", "203.0.113.7"));
        assert!(!at("k", "203.0.113.7").unwrap().contains("203"));
        assert_eq!(place_of("k", "<html>"), None);
    }

    #[test]
    fn devices_with_the_key_meet_and_others_do_not() {
        let key = new_key();
        let (mut a, b, other) = (inbox(&key, "phone"), inbox(&key, "tablet"), inbox(&new_key(), "tablet"));
        assert_eq!(a.group.topic, b.group.topic);
        assert_ne!(a.group.topic, other.group.topic);
        assert!(!a.group.topic.contains(&key[..8]), "the topic says nothing of the key");

        let topic = format!("{}/d/tablet", a.group.topic);
        let status = json!({"id":"tablet","name":"Tab"}).to_string();
        let heard = a.on_publish(&topic, &sealed::seal(&b.group.key, status.as_bytes()), NOW);
        assert!(matches!(heard, Some(Event::Devices { devices }) if devices["tablet"]["name"] == "Tab"));
        assert_eq!(a.on_publish(&topic, &sealed::seal(&other.group.key, status.as_bytes()), NOW), None);
        // It left (or its last will was sent).
        assert!(matches!(a.on_publish(&topic, b"", NOW), Some(Event::Devices { devices }) if devices.is_empty()));
        assert_eq!(a.on_publish(&topic, b"", NOW), None, "gone twice is not news");
    }

    #[test]
    fn a_device_cannot_be_described_under_anothers_name() {
        let key = new_key();
        let mut a = inbox(&key, "phone");
        let sealed = sealed::seal(&a.group.key, json!({"id":"tablet"}).to_string().as_bytes());
        let topic = format!("{}/d/laptop", a.group.topic);
        assert_eq!(a.on_publish(&topic, &sealed, NOW), None);
    }

    #[test]
    fn a_broker_cannot_replay_redirect_or_keep_a_message() {
        let mut a = inbox(&new_key(), "phone");
        let topic = format!("{}/to/phone", a.group.topic);
        let sealed = message(&a, "phone", NOW, "n1");
        assert!(matches!(a.on_publish(&topic, &sealed, NOW), Some(Event::Message { from, .. }) if from == "tablet"));
        assert_eq!(a.on_publish(&topic, &sealed, NOW), None, "seen");
        let old = message(&a, "phone", NOW - FRESH_MS - 1, "n2");
        assert_eq!(a.on_publish(&topic, &old, NOW), None, "stale");
        let redirected = message(&a, "laptop", NOW, "n3");
        assert_eq!(a.on_publish(&topic, &redirected, NOW), None, "for another device");
    }
}
