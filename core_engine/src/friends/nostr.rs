// core_engine/src/friends/nostr.rs
//
// The little of Nostr that friends need: an identity that is a key (NIP-01), encryption between two of them (NIP-44, version 2),
// and the wrapping that hides from the relay who writes, what and when (NIP-59): the message, unsigned, inside a seal signed by
// its author, inside an envelope signed by a key made for it alone.

use base64::engine::general_purpose::STANDARD;
use base64::Engine;
use chacha20::cipher::{KeyIvInit, StreamCipher};
use chacha20::ChaCha20;
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use k256::elliptic_curve::sec1::ToSec1Point;
use k256::schnorr::{Signature, SigningKey, VerifyingKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

pub const CHAT: u32 = 14;
pub const REACTION: u32 = 7;
/// What an application says to itself (NIP-78): here, always inside an envelope.
pub const APP: u32 = 30_078;
const SEAL: u32 = 13;
pub const WRAP: u32 = 1_059;
/// An envelope that relays pass on and do not keep.
pub const PASSING: u32 = 21_059;
pub const AUTH: u32 = 22_242;

const MOST_PLAIN: usize = 65_535;
const TWO_DAYS: u64 = 2 * 86_400;

pub fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0u8; N];
    getrandom::getrandom(&mut bytes).expect("system random");
    bytes
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn unhex<const N: usize>(text: &str) -> Option<[u8; N]> {
    let mut out = [0u8; N];
    if text.len() != N * 2 || !text.is_ascii() {
        return None;
    }
    for (i, b) in out.iter_mut().enumerate() {
        *b = u8::from_str_radix(&text[i * 2..i * 2 + 2], 16).ok()?;
    }
    Some(out)
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct Event {
    #[serde(default)]
    pub id: String,
    pub pubkey: String,
    pub created_at: u64,
    pub kind: u32,
    pub tags: Vec<Vec<String>>,
    pub content: String,
    /// None in what is wrapped: if it leaks, nobody can prove who said it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sig: Option<String>,
}

impl Event {
    /// What the event is called: the hash of all it says.
    fn hash(&self) -> [u8; 32] {
        let text = serde_json::json!([0, self.pubkey, self.created_at, self.kind, self.tags, self.content]).to_string();
        Sha256::digest(text).into()
    }

    pub fn tag(&self, name: &str) -> Option<&str> {
        self.tags.iter().find(|t| t.first().is_some_and(|n| n == name))?.get(1).map(String::as_str)
    }

    /// Whether it is what its author signed.
    pub fn is_signed(&self) -> bool {
        let hash = self.hash();
        let (Some(key), Some(sig)) = (unhex::<32>(&self.pubkey), self.sig.as_deref().and_then(unhex::<64>)) else { return false };
        let (Ok(key), Ok(sig)) = (VerifyingKey::from_bytes(&key.into()), Signature::try_from(&sig[..])) else { return false };
        self.id == hex(&hash) && key.verify_raw(&hash, &sig).is_ok()
    }
}

/// Somebody's key: who they are, and the only way to read what is sent to them.
#[derive(Clone)]
pub struct Me {
    key: SigningKey,
    pub id: String,
}

impl Me {
    pub fn somebody() -> Self {
        // One in 2^128 is no key.
        loop {
            if let Some(me) = Self::of(&hex(&random::<32>())) {
                return me;
            }
        }
    }

    pub fn of(secret: &str) -> Option<Self> {
        let key = SigningKey::from_bytes(&unhex::<32>(secret.trim())?.into()).ok()?;
        let id = hex(&key.verifying_key().to_bytes());
        Some(Self { key, id })
    }

    pub fn secret(&self) -> String {
        hex(&self.key.to_bytes())
    }

    pub fn sign(&self, created_at: u64, kind: u32, tags: Vec<Vec<String>>, content: String) -> Event {
        let mut event = self.unsigned(created_at, kind, tags, content);
        let sig = self.key.sign_raw(&event.hash(), &random::<32>()).expect("a hash can be signed");
        event.sig = Some(hex(&sig.to_bytes()));
        event
    }

    pub fn unsigned(&self, created_at: u64, kind: u32, tags: Vec<Vec<String>>, content: String) -> Event {
        let mut event = Event { pubkey: self.id.clone(), created_at, kind, tags, content, ..Event::default() };
        event.id = hex(&event.hash());
        event
    }

    /// The key the two share, whichever of them works it out. None when `other` is no key.
    fn shared(&self, other: &str) -> Option<[u8; 32]> {
        let other = VerifyingKey::from_bytes(&unhex::<32>(other)?.into()).ok()?;
        let point = k256::PublicKey::from(&other).to_projective() * **self.key.as_nonzero_scalar();
        let point = point.to_affine().to_sec1_point(false);
        Some(Hkdf::<Sha256>::extract(Some(b"nip44-v2"), point.x()?).0.into())
    }

    /// `said`, for `to` alone: in a seal and an envelope. `now` is only in `said`; outside, any moment of the last two days.
    pub fn wrap(&self, said: &Event, to: &str, now: u64, passing: bool) -> Option<Event> {
        let some_time = || now.saturating_sub(u64::from_le_bytes(random::<8>()) % TWO_DAYS);
        let seal = self.sign(some_time(), SEAL, Vec::new(), encrypt(&self.shared(to)?, &serde_json::to_string(said).ok()?, random())?);
        let once = Me::somebody();
        let content = encrypt(&once.shared(to)?, &serde_json::to_string(&seal).ok()?, random())?;
        // One that is not kept has no past to hide, and a relay may refuse it for being old.
        let (at, kind) = if passing { (now, PASSING) } else { (some_time(), WRAP) };
        Some(once.sign(at, kind, vec![vec!["p".into(), to.into()]], content))
    }

    /// What an envelope for me says, with its author proved by the seal.
    pub fn unwrap(&self, envelope: &Event) -> Option<Event> {
        if !matches!(envelope.kind, WRAP | PASSING) || !envelope.is_signed() {
            return None;
        }
        let seal: Event = serde_json::from_str(&decrypt(&self.shared(&envelope.pubkey)?, &envelope.content)?).ok()?;
        if seal.kind != SEAL || !seal.is_signed() {
            return None;
        }
        let mut said: Event = serde_json::from_str(&decrypt(&self.shared(&seal.pubkey)?, &seal.content)?).ok()?;
        // Anybody can write a name in what is not signed.
        if said.pubkey != seal.pubkey {
            return None;
        }
        said.id = hex(&said.hash());
        Some(said)
    }
}

// ── NIP-44, version 2 ───────────────────────────────────────────────────────────────────────────

fn message_keys(shared: &[u8; 32], nonce: &[u8; 32]) -> ([u8; 32], [u8; 12], [u8; 32]) {
    let mut out = [0u8; 76];
    Hkdf::<Sha256>::from_prk(shared).expect("32 bytes are enough").expand(nonce, &mut out).expect("76 bytes are allowed");
    let part = |from: usize| out[from..from + 32].try_into().expect("32 bytes");
    (part(0), out[32..44].try_into().expect("12 bytes"), part(44))
}

/// What a text of `long` bytes takes once its length is blurred.
fn padded(long: usize) -> usize {
    if long <= 32 {
        return 32;
    }
    let power = long.next_power_of_two();
    let chunk = if power <= 256 { 32 } else { power / 8 };
    long.div_ceil(chunk) * chunk
}

fn mac(key: &[u8; 32], nonce: &[u8; 32], hidden: &[u8]) -> Hmac<Sha256> {
    let mut mac = <Hmac<Sha256> as Mac>::new_from_slice(key).expect("any length will do");
    mac.update(nonce);
    mac.update(hidden);
    mac
}

fn encrypt(shared: &[u8; 32], plain: &str, nonce: [u8; 32]) -> Option<String> {
    if plain.is_empty() || plain.len() > MOST_PLAIN {
        return None;
    }
    let (key, iv, sign) = message_keys(shared, &nonce);
    let mut body = Vec::with_capacity(2 + padded(plain.len()));
    body.extend((plain.len() as u16).to_be_bytes());
    body.extend(plain.as_bytes());
    body.resize(2 + padded(plain.len()), 0);
    ChaCha20::new(&key.into(), &iv.into()).apply_keystream(&mut body);
    let tag = mac(&sign, &nonce, &body).finalize().into_bytes();
    Some(STANDARD.encode([&[2u8][..], &nonce, &body, &tag].concat()))
}

fn decrypt(shared: &[u8; 32], payload: &str) -> Option<String> {
    let all = STANDARD.decode(payload).ok()?;
    if all.len() < 99 || all[0] != 2 {
        return None;
    }
    let nonce: [u8; 32] = all[1..33].try_into().ok()?;
    let (body, tag) = all[33..].split_at(all.len() - 33 - 32);
    let (key, iv, sign) = message_keys(shared, &nonce);
    mac(&sign, &nonce, body).verify_slice(tag).ok()?;
    let mut body = body.to_vec();
    ChaCha20::new(&key.into(), &iv.into()).apply_keystream(&mut body);
    let long = usize::from(u16::from_be_bytes([body[0], body[1]]));
    if long == 0 || body.len() != 2 + padded(long) {
        return None;
    }
    String::from_utf8(body[2..2 + long].to_vec()).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::Value;

    /// The vectors of the specification itself.
    #[test]
    fn encryption_is_the_one_everybody_agreed_on() {
        let all: Value = serde_json::from_str(include_str!("../../tests/fixtures/nip44.vectors.json")).unwrap();
        let (valid, invalid) = (&all["v2"]["valid"], &all["v2"]["invalid"]);
        let text = |v: &Value, k: &str| v[k].as_str().unwrap_or_else(|| panic!("no {k} in {v}")).to_string();
        let mut looked_at = 0;
        for v in valid["get_conversation_key"].as_array().unwrap() {
            assert_eq!(hex(&Me::of(&text(v, "sec1")).unwrap().shared(&text(v, "pub2")).unwrap()), text(v, "conversation_key"));
            looked_at += 1;
        }
        for v in valid["calc_padded_len"].as_array().unwrap() {
            assert_eq!(padded(v[0].as_u64().unwrap() as usize) as u64, v[1].as_u64().unwrap());
            looked_at += 1;
        }
        for v in valid["encrypt_decrypt"].as_array().unwrap() {
            let shared = Me::of(&text(v, "sec1")).unwrap().shared(&Me::of(&text(v, "sec2")).unwrap().id).unwrap();
            assert_eq!(hex(&shared), text(v, "conversation_key"));
            assert_eq!(encrypt(&shared, &text(v, "plaintext"), unhex(&text(v, "nonce")).unwrap()).unwrap(), text(v, "payload"));
            assert_eq!(decrypt(&shared, &text(v, "payload")).unwrap(), text(v, "plaintext"));
            looked_at += 1;
        }
        for v in invalid["get_conversation_key"].as_array().unwrap() {
            assert!(Me::of(&text(v, "sec1")).and_then(|me| me.shared(&text(v, "pub2"))).is_none(), "{v}");
            looked_at += 1;
        }
        for v in invalid["decrypt"].as_array().unwrap() {
            assert_eq!(decrypt(&unhex(&text(v, "conversation_key")).unwrap(), &text(v, "payload")), None, "{v}");
            looked_at += 1;
        }
        assert!(looked_at > 70, "{looked_at}");
    }

    #[test]
    fn an_envelope_says_who_wrote_it_only_to_whom_it_is_for() {
        let (ana, bob, eve) = (Me::somebody(), Me::somebody(), Me::somebody());
        let said = ana.unsigned(1_800_000_000, CHAT, vec![vec!["p".into(), bob.id.clone()]], "hola ñ".into());
        let envelope = ana.wrap(&said, &bob.id, 1_800_000_000, false).unwrap();
        let outside = serde_json::to_string(&envelope).unwrap();
        assert!(!outside.contains(&ana.id) && !outside.contains("hola"));
        assert!(envelope.created_at <= 1_800_000_000 && envelope.created_at > 1_800_000_000 - TWO_DAYS);
        assert_eq!(bob.unwrap(&envelope), Some(said.clone()));
        assert_eq!(eve.unwrap(&envelope), None);

        // Eve says that Ana says.
        let forged = eve.wrap(&said, &bob.id, 1_800_000_000, false).unwrap();
        assert_eq!(bob.unwrap(&forged), None);
        let mut touched = envelope;
        touched.created_at -= 1;
        assert_eq!(bob.unwrap(&touched), None);
    }

    /// NIP-59's own example, made by somebody else's code.
    #[test]
    fn the_name_of_an_event_is_its_hash() {
        let author = Me::of("0beebd062ec8735f4243466049d7747ef5d6594ee838de147f8aab842b15e273").unwrap();
        assert_eq!(author.unsigned(1_691_518_405, 1, Vec::new(), "Are you going to the party tonight?".into()).id, "9dd003c6d3b73b74a85a9ab099469ce251653a7af76f523671ab828acd2a0ef9");
    }
}
