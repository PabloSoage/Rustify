// core_engine/src/plugin/mod.rs
//
// Plugins: one WebAssembly file by somebody else, that runs here and not in a server as an add-on (addon/) does. It
// can find a song's sound, its words or facts about it, or draw while it plays. What it is and which hosts it wants to
// speak to it carries written in a section of its own, read before anything of it runs, and the person accepts that.
//
// How to write one: tools/plugins/README.md.

mod cage;

pub use crate::addon::AddonError;
use crate::addon::transport::{careful, StreamAnswer, TrackQuery};
use crate::addon::{manifest::check_id, manifest::check_short_text, security};
use crate::env::{storage, Env, HttpRequest};
use base64::Engine as _;
use cage::Cage;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::sync::Mutex;
use url::Url;

const KEY: &str = "plugins";
const MOST: usize = 32;
const FILE: usize = 4 << 20;
/// The version of what is exported and imported. A plugin for a later one is not installed.
const API: u32 = 1;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Kind {
    Stream,
    Lyrics,
    Facts,
    Visual,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Manifest {
    pub api: u32,
    pub id: String,
    pub version: String,
    pub name: String,
    #[serde(default)]
    pub description: Option<String>,
    pub kinds: Vec<Kind>,
    /// `api.example.org`, or `*.example.org` for all under it.
    #[serde(default)]
    pub hosts: Vec<String>,
}

impl Manifest {
    fn read(wasm: &[u8]) -> Result<Manifest, AddonError> {
        let bad = AddonError::InvalidManifest;
        let module = cage::module(wasm)?;
        let section = module.custom_sections().find(|s| s.name() == "rustify").ok_or_else(|| bad("it is not a Rustify plugin".into()))?;
        let it: Manifest = serde_json::from_slice(section.data()).map_err(|e| bad(e.to_string()))?;
        if it.api != API {
            return Err(bad(format!("it is for version {} of the plugins, and this is {API}", it.api)));
        }
        check_id(&it.id)?;
        check_short_text("version", &it.version, 32)?;
        check_short_text("name", &it.name, 64)?;
        if let Some(text) = &it.description {
            check_short_text("description", text, 512)?;
        }
        if it.kinds.is_empty() || it.hosts.len() > 16 {
            return Err(bad("it does nothing, or speaks to too many".into()));
        }
        for host in &it.hosts {
            let name = host.strip_prefix("*.").unwrap_or(host);
            // As an address reads it, so that what is shown is what is compared; and never a whole `*.com`.
            let same = Url::parse(&format!("https://{name}/")).is_ok_and(|u| u.host_str() == Some(name) && u.domain().is_some());
            if !same || !name.contains('.') {
                return Err(bad(format!("`{host}` is not a host")));
            }
        }
        Ok(it)
    }

    /// Whether `url` is in one of the hosts accepted, over https and nothing odd.
    fn lets(&self, url: &Url) -> Result<(), AddonError> {
        security::validate_stream_url(url.as_str())?;
        let host = url.host_str().unwrap_or_default();
        let declared = self.hosts.iter().any(|h| match h.strip_prefix("*.") {
            Some(under) => host.strip_suffix(under).is_some_and(|rest| rest.ends_with('.')),
            None => h == host,
        });
        if !declared || url.port().is_some() {
            return Err(AddonError::Refused(format!("{} did not say it speaks to {host}", self.id)));
        }
        Ok(())
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Installed {
    pub manifest: Manifest,
    /// Of the file, so that what runs is what was accepted.
    pub sha256: String,
    /// Where it came from; nothing for a file of one's own.
    #[serde(default)]
    pub from: Option<String>,
    pub enabled: bool,
}

/// What was looked at last, waiting to be accepted.
static LOOKED: Mutex<Option<(Installed, Vec<u8>)>> = Mutex::new(None);
/// The visualisers drawing, which remember from one picture to the next.
static DRAWING: Mutex<Option<HashMap<String, Cage>>> = Mutex::new(None);

fn file_key(id: &str) -> String {
    format!("plugin-file-{id}")
}

pub async fn list<E: Env>() -> Result<Vec<Installed>, AddonError> {
    Ok(storage::get_json_to_change::<E, _>(KEY).await?)
}

/// Reads a plugin without running anything of it, for the person to see what it is and what it wants.
pub async fn look<E: Env>(url: Option<String>, file: Option<Vec<u8>>) -> Result<Installed, AddonError> {
    let wasm = match (&url, file) {
        (_, Some(file)) => file,
        (Some(url), None) => {
            let request = HttpRequest::get(url.trim()).timeout_ms(30_000);
            let (status, body) = careful::<E>(request, FILE, |url, _| security::validate_stream_url(url.as_str()).map(|_| ())).await?;
            if status != 200 {
                return Err(AddonError::Unreachable(format!("it answered {status}")));
            }
            body
        }
        _ => return Err(AddonError::InvalidUrl("nothing to look at".into())),
    };
    if wasm.len() > FILE {
        return Err(AddonError::InvalidManifest("it is too large".into()));
    }
    let seen = Installed { manifest: Manifest::read(&wasm)?, sha256: hex(&wasm), from: url, enabled: true };
    *LOOKED.lock().unwrap_or_else(|e| e.into_inner()) = Some((seen.clone(), wasm));
    Ok(seen)
}

/// Installs what was looked at, if it is still the same. The one before with that id goes, and its place is kept.
pub async fn install<E: Env>(sha256: &str) -> Result<Installed, AddonError> {
    let looked = LOOKED.lock().unwrap_or_else(|e| e.into_inner()).take_if(|(seen, _)| seen.sha256 == sha256);
    let (seen, wasm) = looked.ok_or_else(|| AddonError::Refused("look at it first".into()))?;
    // Here and not when it is wanted: one that does not even start is not kept.
    Cage::new::<E>(&wasm, seen.manifest.clone())?;
    let id = &seen.manifest.id;
    let mut all = list::<E>().await?;
    match all.iter().position(|p| p.manifest.id == *id) {
        Some(before) => all[before] = seen.clone(),
        None if all.len() >= MOST => return Err(AddonError::Refused(format!("{MOST} plugins are enough"))),
        None => all.push(seen.clone()),
    }
    E::set_storage(&file_key(id), Some(&base64::engine::general_purpose::STANDARD.encode(&wasm))).await?;
    storage::set_json::<E, _>(KEY, Some(&all)).await?;
    rest(id);
    Ok(seen)
}

pub async fn set_enabled<E: Env>(id: &str, enabled: bool) -> Result<(), AddonError> {
    let mut all = list::<E>().await?;
    if let Some(it) = all.iter_mut().find(|p| p.manifest.id == id) {
        it.enabled = enabled;
    }
    rest(id);
    Ok(storage::set_json::<E, _>(KEY, Some(&all)).await?)
}

pub async fn uninstall<E: Env>(id: &str) -> Result<(), AddonError> {
    let mut all = list::<E>().await?;
    all.retain(|p| p.manifest.id != id);
    rest(id);
    storage::set_json::<E, _>(KEY, Some(&all)).await?;
    Ok(E::set_storage(&file_key(id), None).await?)
}

/// A visualiser that is not drawing any more gives its memory back.
pub fn rest(id: &str) {
    if let Some(all) = DRAWING.lock().unwrap_or_else(|e| e.into_inner()).as_mut() {
        all.remove(id);
    }
}

async fn cage<E: Env>(id: &str, kind: Kind) -> Result<Cage, AddonError> {
    let it = list::<E>().await?.into_iter().find(|p| p.manifest.id == id && p.enabled && p.manifest.kinds.contains(&kind));
    let it = it.ok_or_else(|| AddonError::Refused("no such plugin".into()))?;
    let file = E::get_storage(&file_key(id)).await?.unwrap_or_default();
    let wasm = base64::engine::general_purpose::STANDARD.decode(file.trim()).map_err(|e| AddonError::Storage(e.to_string()))?;
    if hex(&wasm) != it.sha256 {
        return Err(AddonError::Refused("its file is not the one that was accepted".into()));
    }
    Cage::new::<E>(&wasm, it.manifest)
}

/// Asks one plugin about a song. `None` when it knows nothing of it.
pub async fn ask<E: Env>(id: &str, kind: Kind, song: &TrackQuery) -> Result<Option<Value>, AddonError> {
    let name = match kind {
        Kind::Stream => "stream",
        Kind::Lyrics => "lyrics",
        Kind::Facts => "facts",
        Kind::Visual => return Err(AddonError::Refused("a visualiser is not asked".into())),
    };
    // A file of one's own is nobody else's business, as with add-ons.
    if !song.is_sendable() {
        return Ok(None);
    }
    let mut cage = cage::<E>(id, kind).await?;
    let question = serde_json::to_vec(song).map_err(|e| AddonError::Protocol(e.to_string()))?;
    let Some(answer) = cage.call::<E>(name, &question, cage::STEPS).await? else { return Ok(None) };
    let bad = |e: serde_json::Error| AddonError::Protocol(e.to_string());
    Ok(Some(match kind {
        Kind::Stream => {
            let found: StreamAnswer = serde_json::from_slice(&answer).map_err(bad)?;
            // Playing it is asking for it: to the hosts accepted, and to no other.
            cage.manifest().lets(&Url::parse(&found.url).map_err(|e| AddonError::InvalidUrl(e.to_string()))?)?;
            json!(found)
        }
        Kind::Lyrics => {
            let words: Words = serde_json::from_slice(&answer).map_err(bad)?;
            json!({ "lrc": words.lrc.map(plain), "text": words.text.map(plain) })
        }
        _ => {
            let facts: Vec<Fact> = serde_json::from_slice(&answer).map_err(bad)?;
            let facts = facts.into_iter().take(40).map(|f| Fact {
                name: line(&f.name, 60),
                value: line(&f.value, 300),
                url: f.url.filter(|u| security::validate_stream_url(u).is_ok()),
            });
            json!(facts.filter(|f| !f.value.is_empty()).collect::<Vec<_>>())
        }
    }))
}

/// The words of a song: with their times as an .lrc file, or without.
#[derive(Deserialize)]
struct Words {
    #[serde(default)]
    lrc: Option<String>,
    #[serde(default)]
    text: Option<String>,
}

#[derive(Serialize, Deserialize)]
struct Fact {
    name: String,
    value: String,
    #[serde(default)]
    url: Option<String>,
}

/// Text that cannot lie about its own shape: nothing that turns the writing round or hides.
fn plain(text: String) -> String {
    text.chars().filter(|c| (!c.is_control() || *c == '\n') && !matches!(c, '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}')).take(200_000).collect()
}

fn line(text: &str, most: usize) -> String {
    plain(text.replace('\n', " ")).trim().chars().take(most).collect()
}

/// One picture of a visualiser, `width` × `height`, as a .bmp, which every platform reads. `moment` is what the song is doing.
pub async fn draw<E: Env>(id: &str, width: u32, height: u32, mut moment: Value) -> Result<String, AddonError> {
    let (width, height) = (width.clamp(1, 320), height.clamp(1, 320));
    let before = DRAWING.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().remove(id);
    let mut cage = match before {
        Some(cage) => cage,
        None => cage::<E>(id, Kind::Visual).await?,
    };
    moment["width"] = json!(width);
    moment["height"] = json!(height);
    let picture = cage.call::<E>("draw", moment.to_string().as_bytes(), cage::STEPS_A_FRAME).await?.unwrap_or_default();
    if picture.len() != (width * height * 4) as usize {
        return Err(AddonError::Protocol("the picture is not of the size asked for".into()));
    }
    DRAWING.lock().unwrap_or_else(|e| e.into_inner()).get_or_insert_default().insert(id.to_owned(), cage);
    Ok(base64::engine::general_purpose::STANDARD.encode(bmp(width, height, &picture)))
}

/// Four bytes a pixel as a .bmp has them: blue first, and from the top because the height is negative.
fn bmp(width: u32, height: u32, rgba: &[u8]) -> Vec<u8> {
    const HEAD: u32 = 54;
    let mut out = Vec::with_capacity(HEAD as usize + rgba.len());
    out.extend_from_slice(b"BM");
    for n in [HEAD + rgba.len() as u32, 0, HEAD, 40, width, (height as i32).wrapping_neg() as u32, 1 | 32 << 16, 0, rgba.len() as u32, 0, 0, 0, 0] {
        out.extend_from_slice(&n.to_le_bytes());
    }
    out.extend(rgba.as_chunks().0.iter().flat_map(|&[r, g, b, _]| [b, g, r, 255]));
    out
}

fn hex(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests;
