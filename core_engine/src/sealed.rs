// core_engine/src/sealed.rs
//
// Deflate, then ChaCha20-Poly1305 under a fresh random nonce: what Jam and "My devices" send through a
// broker, and what an encrypted Drive copy is.
//
// Compressing before encrypting leaks only the length, and nothing secret is mixed with anything an
// outsider chooses, so there is nothing for a length to reveal.

use chacha20poly1305::aead::{Aead, KeyInit};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
use std::io::{Read, Write};

const NONCE_LEN: usize = 12;

pub fn seal(key: &[u8; 32], plain: &[u8]) -> Vec<u8> {
    let mut z = flate2::write::DeflateEncoder::new(Vec::new(), flate2::Compression::default());
    z.write_all(plain).expect("writing to a Vec cannot fail");
    let packed = z.finish().expect("writing to a Vec cannot fail");
    let mut nonce = [0u8; NONCE_LEN];
    getrandom::getrandom(&mut nonce).expect("system random");
    let sealed = ChaCha20Poly1305::new(Key::from_slice(key))
        .encrypt(Nonce::from_slice(&nonce), packed.as_slice())
        .expect("encryption cannot fail");
    [nonce.as_slice(), &sealed].concat()
}

/// `None` for anything not sealed with `key` — another key, noise, a forgery — or that inflates past
/// `max` bytes, which only someone holding the key could have made.
pub fn open(key: &[u8; 32], sealed: &[u8], max: usize) -> Option<Vec<u8>> {
    if sealed.len() < NONCE_LEN + 16 {
        return None;
    }
    let (nonce, body) = sealed.split_at(NONCE_LEN);
    let packed = ChaCha20Poly1305::new(Key::from_slice(key)).decrypt(Nonce::from_slice(nonce), body).ok()?;
    let mut plain = Vec::new();
    flate2::read::DeflateDecoder::new(packed.as_slice())
        .take(max as u64 + 1)
        .read_to_end(&mut plain)
        .ok()?;
    (plain.len() <= max).then_some(plain)
}
