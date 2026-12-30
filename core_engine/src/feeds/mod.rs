// core_engine/src/feeds/mod.rs
//
// What plays from an address of its own: internet radio (`radio`) and podcasts (`podcasts`). Neither
// needs an account or a matcher, and what is followed is kept here and travels in the backup.

pub mod books;
pub mod podcasts;
pub mod radio;

use crate::env::{Env, EnvError};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

const KEY: &str = "feeds";
/// Marks kept on episodes; past it the oldest go.
const MOST_HEARD: usize = 5_000;

/// A station or a show, as a list draws it and as it is followed. `id` is the track's id for a station
/// (`radio:<address>`) and `podcast:<feed>` for a show.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Item {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub image: String,
}

/// Set or unset, and when: the later of two devices' wins, so an unfollow is not undone by a sync.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Mark<T> {
    pub at: i64,
    pub on: bool,
    pub item: T,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Kept {
    pub follows: BTreeMap<String, Mark<Item>>,
    /// Episodes heard to the end, by address.
    pub heard: BTreeMap<String, Mark<()>>,
    /// Songs the microphone recognised (`recognize`), by name; `at` is when it last was.
    pub songs: BTreeMap<String, Mark<Item>>,
}

/// A recognised song, as the history lists it.
#[derive(Debug, Clone, Default, PartialEq, Serialize)]
pub struct Known {
    pub id: String,
    pub at: i64,
    pub title: String,
    pub artist: String,
    pub image: String,
}

impl Kept {
    pub fn followed(&self, kind: &str) -> Vec<Item> {
        let mut found: Vec<&Mark<Item>> = self.follows.values().filter(|m| m.on && m.item.id.starts_with(kind)).collect();
        found.sort_by_cached_key(|m| crate::search::fold(&m.item.title));
        found.into_iter().map(|m| m.item.clone()).collect()
    }

    pub fn known(&self) -> Vec<Known> {
        let of = |(id, m): (&String, &Mark<Item>)| Known {
            id: id.clone(),
            at: m.at,
            title: m.item.title.clone(),
            artist: m.item.subtitle.clone(),
            image: m.item.image.clone(),
        };
        let mut all: Vec<Known> = self.songs.iter().filter(|(_, m)| m.on).map(of).collect();
        all.sort_by_key(|k| std::cmp::Reverse(k.at));
        all
    }

    pub fn is_heard(&self, url: &str) -> bool {
        self.heard.get(url).is_some_and(|m| m.on)
    }
}

fn newer<T>(mut a: BTreeMap<String, Mark<T>>, b: BTreeMap<String, Mark<T>>) -> BTreeMap<String, Mark<T>> {
    for (key, theirs) in b {
        if a.get(&key).is_none_or(|ours| ours.at < theirs.at) {
            a.insert(key, theirs);
        }
    }
    a
}

pub fn merge(a: Kept, b: Kept) -> Kept {
    Kept { follows: newer(a.follows, b.follows), heard: newer(a.heard, b.heard), songs: newer(a.songs, b.songs) }
}

pub async fn load<E: Env>() -> Result<Kept, EnvError> {
    Ok(match E::get_storage(KEY).await? {
        Some(text) => serde_json::from_str(&text).unwrap_or_default(),
        None => Kept::default(),
    })
}

async fn save<E: Env>(mut kept: Kept) -> Result<(), EnvError> {
    if kept.heard.len() > MOST_HEARD {
        let mut times: Vec<i64> = kept.heard.values().map(|m| m.at).collect();
        times.sort_unstable();
        let from = times[times.len() - MOST_HEARD];
        kept.heard.retain(|_, m| m.at >= from);
    }
    E::set_storage(KEY, Some(&serde_json::to_string(&kept)?)).await
}

pub async fn follow<E: Env>(items: Vec<Item>, on: bool) -> Result<(), EnvError> {
    let mut kept = load::<E>().await?;
    let at = E::now_ms();
    for item in items {
        kept.follows.insert(item.id.clone(), Mark { at, on, item });
    }
    save::<E>(kept).await
}

/// A song recognised at `at`: one row for each, however many times it is heard.
pub async fn know<E: Env>(song: &crate::recognize::Found, at: i64) -> Result<(), EnvError> {
    let mut kept = load::<E>().await?;
    let id = crate::search::fold(&format!("{} {}", song.artist, song.title));
    if kept.songs.get(&id).is_none_or(|m| m.at < at) {
        let item = Item { id: String::new(), title: song.title.clone(), subtitle: song.artist.clone(), image: song.image.clone() };
        kept.songs.insert(id, Mark { at, on: true, item });
    }
    save::<E>(kept).await
}

pub async fn forget<E: Env>(id: &str) -> Result<(), EnvError> {
    let mut kept = load::<E>().await?;
    kept.songs.insert(id.to_string(), Mark { at: E::now_ms(), ..Default::default() });
    save::<E>(kept).await
}

pub async fn set_heard<E: Env>(url: &str, on: bool) -> Result<(), EnvError> {
    let mut kept = load::<E>().await?;
    kept.heard.insert(url.to_string(), Mark { at: E::now_ms(), on, item: () });
    save::<E>(kept).await
}

/// Takes in a backup's.
pub async fn apply<E: Env>(theirs: Kept) -> Result<(), EnvError> {
    let ours = load::<E>().await?;
    save::<E>(merge(ours, theirs)).await
}

/// A page of the web, or a service that answers one: refused unless http(s) and not this machine.
pub fn asked(url: &str) -> Result<String, EnvError> {
    let parsed = url::Url::parse(url.trim()).map_err(|e| EnvError::Other(e.to_string()))?;
    let here = match parsed.host() {
        Some(url::Host::Domain(name)) => name.eq_ignore_ascii_case("localhost"),
        Some(url::Host::Ipv4(ip)) => ip.is_loopback() || ip.is_link_local() || ip.is_unspecified(),
        Some(url::Host::Ipv6(ip)) => ip.is_loopback() || ip.is_unspecified(),
        None => true,
    };
    if here || !matches!(parsed.scheme(), "http" | "https") {
        return Err(EnvError::Other("not an address on the web".into()));
    }
    Ok(parsed.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};

    fn item(id: &str) -> Item {
        Item { id: id.into(), title: id.into(), ..Item::default() }
    }

    #[tokio::test]
    async fn an_unfollow_wins_over_an_older_follow_from_another_device() {
        let _guard = mock::lock_and_reset();
        mock::state().now_ms = 10;
        follow::<MockEnv>(vec![item("radio:a"), item("podcast:b")], true).await.unwrap();
        let other = load::<MockEnv>().await.unwrap();
        mock::state().now_ms = 20;
        follow::<MockEnv>(vec![item("radio:a")], false).await.unwrap();
        apply::<MockEnv>(other.clone()).await.unwrap();
        let kept = load::<MockEnv>().await.unwrap();
        assert!(kept.followed("radio:").is_empty());
        assert_eq!(kept.followed("podcast:"), [item("podcast:b")]);
        assert_eq!(merge(other.clone(), kept.clone()), merge(kept, other));
    }

    #[tokio::test]
    async fn what_was_heard_can_be_unmarked() {
        let _guard = mock::lock_and_reset();
        set_heard::<MockEnv>("https://a.test/1.mp3", true).await.unwrap();
        assert!(load::<MockEnv>().await.unwrap().is_heard("https://a.test/1.mp3"));
        set_heard::<MockEnv>("https://a.test/1.mp3", false).await.unwrap();
        assert!(!load::<MockEnv>().await.unwrap().is_heard("https://a.test/1.mp3"));
    }

    #[test]
    fn only_addresses_on_the_web_are_asked() {
        assert!(asked("https://feeds.test/x").is_ok());
        for no in ["file:///etc/passwd", "http://localhost/x", "http://127.0.0.1:8484/", "http://169.254.169.254/", "x"] {
            assert!(asked(no).is_err(), "{no}");
        }
    }
}
