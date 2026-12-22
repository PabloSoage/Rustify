// core_engine/src/backup.rs
//
// The Drive copy, encrypted with a passphrase the person chooses (optional, off by default).
//
// The copy holds the listening history, the playlists and the choice of recordings: not an account,
// but a fair portrait of someone. Encrypted, Google keeps bytes it cannot read. The price is stated
// before it is turned on: nobody can recover a forgotten passphrase, so the copy is lost with it.
//
// - The key is Argon2id over the passphrase and a random salt that travels in the envelope with its
//   cost, so a later version can raise the cost without losing old copies.
// - A device keeps the *key* in the system's secret store, never the passphrase. The salt is kept with
//   it, so every device of one person writes copies the others open without asking again.
// - The envelope goes in a Drive file of its own name. A version that does not know about encryption
//   would read an encrypted container as an empty one and replace it, in clear, with its own.

use crate::sealed;
use argon2::{Algorithm, Argon2, Params, Version};
use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use serde::{Deserialize, Serialize};

pub const SCHEMA: &str = "rustify-backup-encrypted";
const VERSION: u32 = 1;
const SALT_LEN: usize = 16;
/// The most a copy may inflate to: a history of a million plays is a few hundred MB of JSON.
const MAX_PLAIN: usize = 512 * 1024 * 1024;

/// OWASP's first choice for Argon2id is 46 MiB and one pass; three passes over 64 MiB is above it and
/// still well under a second on a phone, once per device.
const COST: Cost = Cost { memory_kib: 64 * 1024, passes: 3, lanes: 1 };
/// An envelope asking for more than this was not written by us: refuse it rather than run out of memory.
const COST_LIMIT: Cost = Cost { memory_kib: 512 * 1024, passes: 16, lanes: 8 };

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Cost {
    pub memory_kib: u32,
    pub passes: u32,
    pub lanes: u32,
}

/// What a device keeps: enough to open and to write, and not the passphrase.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupKey {
    pub key: String,
    pub salt: String,
    pub cost: Cost,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Envelope {
    schema: String,
    version: u32,
    kdf: String,
    salt: String,
    cost: Cost,
    data: String,
}

fn derive(passphrase: &str, salt: &[u8], cost: Cost) -> Result<[u8; 32], String> {
    if cost.memory_kib > COST_LIMIT.memory_kib || cost.passes > COST_LIMIT.passes || cost.lanes > COST_LIMIT.lanes {
        return Err("this copy asks for more memory than any of ours does".into());
    }
    let params = Params::new(cost.memory_kib, cost.passes, cost.lanes, Some(32)).map_err(|e| e.to_string())?;
    let mut key = [0u8; 32];
    Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
        .hash_password_into(passphrase.as_bytes(), salt, &mut key)
        .map_err(|e| e.to_string())?;
    Ok(key)
}

fn key_bytes(key: &BackupKey) -> Result<[u8; 32], String> {
    B64.decode(&key.key).ok().and_then(|k| k.try_into().ok()).ok_or_else(|| "not a backup key".into())
}

fn envelope(text: &str) -> Result<Envelope, String> {
    let e: Envelope = serde_json::from_str(text).map_err(|_| "not an encrypted copy")?;
    if e.schema != SCHEMA {
        return Err("not an encrypted copy".into());
    }
    if e.version != VERSION || e.kdf != "argon2id" {
        return Err("this copy was written by a newer version of Rustify".into());
    }
    Ok(e)
}

/// The key for `passphrase`: for the copy in `existing` when there is one (its salt and cost; an error
/// when the passphrase does not open it), or a new one.
pub fn key_for(passphrase: &str, existing: Option<&str>) -> Result<BackupKey, String> {
    // The same passphrase typed on a phone and on a Mac may arrive composed or decomposed; spaces
    // around it are never meant.
    let passphrase: String = unicode_normalization::UnicodeNormalization::nfkc(passphrase.trim()).collect();
    if passphrase.chars().count() < 8 {
        return Err("the passphrase needs at least 8 characters".into());
    }
    match existing {
        Some(text) => {
            let e = envelope(text)?;
            let salt = B64.decode(&e.salt).map_err(|_| "not an encrypted copy")?;
            let key = BackupKey { key: B64.encode(derive(&passphrase, &salt, e.cost)?), salt: e.salt.clone(), cost: e.cost };
            open(&key, text)?;
            Ok(key)
        }
        None => {
            let mut salt = [0u8; SALT_LEN];
            getrandom::getrandom(&mut salt).map_err(|e| e.to_string())?;
            Ok(BackupKey { key: B64.encode(derive(&passphrase, &salt, COST)?), salt: B64.encode(salt), cost: COST })
        }
    }
}

/// `plain` in an envelope, as the text of the Drive file.
pub fn seal(key: &BackupKey, plain: &str) -> Result<String, String> {
    let e = Envelope {
        schema: SCHEMA.into(),
        version: VERSION,
        kdf: "argon2id".into(),
        salt: key.salt.clone(),
        cost: key.cost,
        data: B64.encode(sealed::seal(&key_bytes(key)?, plain.as_bytes())),
    };
    serde_json::to_string(&e).map_err(|e| e.to_string())
}

pub fn open(key: &BackupKey, text: &str) -> Result<String, String> {
    let data = B64.decode(envelope(text)?.data).map_err(|_| "not an encrypted copy")?;
    let plain = sealed::open(&key_bytes(key)?, &data, MAX_PLAIN).ok_or("wrong passphrase")?;
    String::from_utf8(plain).map_err(|_| "not an encrypted copy".into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_second_device_opens_it_with_the_same_passphrase_and_writes_for_the_first() {
        let first = key_for("correct horse", None).unwrap();
        let copy = seal(&first, r#"{"schema":"rustify-backup"}"#).unwrap();
        assert!(!copy.contains("rustify-backup\""), "nothing of the copy is readable");

        let second = key_for(" correct horse ", Some(&copy)).unwrap();
        assert_eq!(second, first);
        let theirs = seal(&second, "{}").unwrap();
        assert_eq!(open(&first, &theirs).unwrap(), "{}");
    }

    #[test]
    fn a_wrong_passphrase_says_so_and_a_short_one_is_refused() {
        let key = key_for("correct horse", None).unwrap();
        let copy = seal(&key, "{}").unwrap();
        assert_eq!(key_for("battery staple", Some(&copy)).unwrap_err(), "wrong passphrase");
        assert!(key_for("short", None).is_err());
        assert!(key_for("correct horse", Some("{}")).is_err());
    }

    #[test]
    fn an_absurd_cost_is_refused_before_it_costs_anything() {
        let key = key_for("correct horse", None).unwrap();
        let mut copy: serde_json::Value = serde_json::from_str(&seal(&key, "{}").unwrap()).unwrap();
        copy["cost"]["memoryKib"] = 4_000_000.into();
        assert!(key_for("correct horse", Some(&copy.to_string())).unwrap_err().contains("memory"));
    }
}
