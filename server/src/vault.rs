// server/src/vault.rs
//
// `GET` and `PUT /api/vault/{name}`: the copy Rustify's devices keep in step through, on this server instead of on Google Drive.
// It is the same file the app would put there; nothing here reads it.
//
// Two devices may write at once, so a `PUT` says in `If-Match` which copy it was made from, and is refused with 412 when that is
// no longer the one there: the app then takes the new one, puts both together and tries again.

use std::path::PathBuf;
use std::sync::Mutex;

use axum::body::Bytes;
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::{IntoResponse, Response};

use crate::App;

/// Copies kept of each file, the last included: one spoiled by a device can be brought back by hand.
const KEPT: usize = 5;

pub struct Vault {
    dir: PathBuf,
    writing: Mutex<()>,
}

/// Plain letters, and not a name the system or the copies use.
fn plain(name: &str) -> bool {
    !name.is_empty() && name.len() <= 64 && !name.starts_with('.') && name.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'_'))
}

/// What a copy is called: itself, in short.
fn tag(bytes: &[u8]) -> String {
    let hash = bytes.iter().fold(0xCBF2_9CE4_8422_2325u64, |h, b| (h ^ u64::from(*b)).wrapping_mul(0x100_0000_01B3));
    format!("\"{:x}-{hash:016x}\"", bytes.len())
}

impl Vault {
    pub fn load(dir: PathBuf) -> std::io::Result<Vault> {
        std::fs::create_dir_all(&dir)?;
        Ok(Vault { dir, writing: Mutex::new(()) })
    }

    /// Among the copies kept, no longer in its place.
    fn remove(&self, name: &str) {
        let _one = self.writing.lock().unwrap_or_else(|e| e.into_inner());
        let _ = std::fs::rename(self.dir.join(name), self.dir.join(format!(".{name}.1")));
    }

    fn read(&self, name: &str) -> Option<Vec<u8>> {
        std::fs::read(self.dir.join(name)).ok()
    }

    /// `Ok(None)` when it was made from another copy than the one there. [from] is empty for the first.
    fn write(&self, name: &str, from: &str, bytes: &[u8]) -> std::io::Result<Option<String>> {
        let _one = self.writing.lock().unwrap_or_else(|e| e.into_inner());
        if self.read(name).map(|b| tag(&b)).unwrap_or_default() != from {
            return Ok(None);
        }
        let path = |n: usize| self.dir.join(if n == 0 { name.to_string() } else { format!(".{name}.{n}") });
        let new = self.dir.join(format!(".{name}.new"));
        std::fs::write(&new, bytes)?;
        for n in (1..KEPT - 1).rev() {
            let _ = std::fs::rename(path(n), path(n + 1));
        }
        let _ = std::fs::copy(path(0), path(1));
        std::fs::rename(new, path(0))?;
        Ok(Some(tag(bytes)))
    }
}

pub async fn get(State(app): State<App>, Path(name): Path<String>) -> Response {
    match plain(&name).then(|| app.vault.read(&name)).flatten() {
        Some(bytes) => ([(header::ETAG, tag(&bytes)), (header::CONTENT_TYPE, "application/octet-stream".into()), (header::CACHE_CONTROL, "no-store".into())], bytes).into_response(),
        None => StatusCode::NOT_FOUND.into_response(),
    }
}

pub async fn delete(State(app): State<App>, Path(name): Path<String>) -> StatusCode {
    if !plain(&name) {
        return StatusCode::BAD_REQUEST;
    }
    app.vault.remove(&name);
    StatusCode::NO_CONTENT
}

pub async fn put(State(app): State<App>, Path(name): Path<String>, headers: HeaderMap, body: Bytes) -> Response {
    if !plain(&name) || body.is_empty() {
        return StatusCode::BAD_REQUEST.into_response();
    }
    let from = headers.get(header::IF_MATCH).and_then(|v| v.to_str().ok()).unwrap_or("");
    match app.vault.write(&name, from, &body) {
        Ok(Some(tag)) => (StatusCode::NO_CONTENT, [(header::ETAG, tag)]).into_response(),
        Ok(None) => StatusCode::PRECONDITION_FAILED.into_response(),
        Err(e) => {
            tracing::warn!("the devices' copy could not be written: {e}");
            StatusCode::INSUFFICIENT_STORAGE.into_response()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_copy_made_from_an_old_one_does_not_replace_the_new() {
        let dir = std::env::temp_dir().join(format!("rustify-vault-{}", std::process::id()));
        let vault = Vault::load(dir.clone()).unwrap();
        let first = vault.write("a.bin", "", b"one").unwrap().unwrap();
        assert_eq!(vault.write("a.bin", "", b"other").unwrap(), None);
        let second = vault.write("a.bin", &first, b"two").unwrap().unwrap();
        assert_eq!(vault.write("a.bin", &first, b"late").unwrap(), None);
        assert_eq!(vault.read("a.bin").unwrap(), b"two");
        for n in 0..9 {
            let now = tag(&vault.read("a.bin").unwrap());
            assert!(vault.write("a.bin", &now, format!("n{n}").as_bytes()).unwrap().is_some());
        }
        assert_ne!(first, second);
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), KEPT);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn only_plain_names() {
        assert!(plain("rustify-sync.bin"));
        for bad in ["", "..", ".a.1", "a/b", "a\\b", "c:x"] {
            assert!(!plain(bad), "{bad}");
        }
    }
}
