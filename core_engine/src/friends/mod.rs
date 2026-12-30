// core_engine/src/friends/mod.rs
//
//! Friends: talking to people one chose, sending them songs, and seeing what they play when they want it seen. There is no
//! account and no server of ours: one is a key, a friend is somebody whose link one opened, and public relays keep the closed
//! envelopes until each is there to take theirs (`nostr`, `relay`).
//!
//! Nobody can write who was not accepted: of a stranger only a request is heard, with a name and nothing else. What the relays
//! learn is that a key gets envelopes, how many and how big; not from whom, nor what they say.
//!
//! The same key on two devices is the same person: each thing one says goes to oneself too, and so do the friends.

pub mod nostr;
pub mod relay;

use std::collections::{BTreeMap, HashMap, VecDeque};
use std::marker::PhantomData;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use tokio::sync::{mpsc, Notify};
use tokio::task::JoinHandle;

use crate::env::{storage, Env, EnvError};
use crate::locked;
use nostr::{Event, Me, APP, CHAT, REACTION, WRAP};
use relay::{Heard, Relay};

/// Kept of each chat.
const MOST_MESSAGES: usize = 2_000;
/// Requests nobody has answered yet: past these, strangers wait outside.
const MOST_ASKING: usize = 50;
const MOST_FRIENDS: usize = 1_000;
const MOST_NAME: usize = 40;
const MOST_TEXT: usize = 4_000;
const MOST_BODY: usize = 12 * 1024;
/// An envelope holds 45 KB: my friends go in several.
const AT_ONCE: usize = 50;
const MOST_SEEN: usize = 6_000;
/// Said by, or to, somebody not known yet.
const MOST_HELD: usize = 500;
/// Relays connected to at a time, mine and those of my friends.
const MOST_RELAYS: usize = 12;
const POST_WITHIN: Duration = Duration::from_secs(12);

pub(crate) fn now_s() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum Standing {
    /// I asked, and there is no answer yet.
    #[default]
    Asked,
    /// They ask.
    Asking,
    Friend,
    /// They, or I, no longer are.
    Gone,
    Blocked,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Contact {
    pub id: String,
    /// As they call themselves.
    pub name: String,
    /// As I call them, over the other.
    pub alias: String,
    pub relays: Vec<String>,
    pub standing: Standing,
    /// When it last changed, here or on another device of mine: the later wins. In seconds.
    pub at: u64,
    /// What they may see of me.
    pub shares_top: bool,
    pub shares_now: bool,
    /// What they have shown me of what they play most, and when.
    pub top: Option<Value>,
    pub top_at: u64,
    /// Up to when I have read.
    pub read_at: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Said {
    pub id: String,
    pub mine: bool,
    pub at: u64,
    pub text: String,
    /// A song, or the code of a Jam, as the app writes them.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub body: Option<Value>,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub reply_to: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub my_reaction: String,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub their_reaction: String,
    /// Mine, that no relay has yet.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub waiting: bool,
}

#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct Book {
    contacts: BTreeMap<String, Contact>,
    /// Envelopes already opened: relays give them again.
    seen: VecDeque<String>,
    since: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Row {
    #[serde(flatten)]
    pub contact: Contact,
    pub unread: usize,
    pub last: Option<Said>,
    /// What they are playing, while they say it.
    pub now: Option<Value>,
}

#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum News {
    /// How many of my relays answer.
    Relays { open: usize },
    /// Somebody changed, or what they play.
    Friends,
    Chat { id: String },
    /// Something new to read, for whoever is looking elsewhere.
    Message { id: String, name: String, text: String, body: Option<Value> },
    Request { id: String, name: String },
}

#[derive(Debug, Clone, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Config {
    pub key: String,
    pub name: String,
    pub relays: Vec<String>,
}

/// What the app asks for.
#[derive(Debug, Deserialize)]
#[serde(tag = "what", rename_all = "camelCase", rename_all_fields = "camelCase")]
pub enum Order {
    /// Opens somebody's link.
    Add { link: String },
    Answer { id: String, yes: bool },
    Remove { id: String, block: bool },
    Rename { id: String, alias: String },
    /// What they may see. `top` is what I play most, as the app sums it up.
    Share { id: String, top: bool, now: bool },
    Read { id: String },
    Say { id: String, #[serde(default)] text: String, #[serde(default)] body: Option<Value>, #[serde(default)] reply_to: String },
    React { id: String, message: String, reaction: String },
    /// What I play, to whoever may see it; null when nothing.
    Now { body: Option<Value> },
    /// What I play most, to whoever may see it.
    Top { body: Value },
}

pub struct Friends<E: Env> {
    me: Arc<Me>,
    config: Config,
    /// Mine, as they are connected to.
    mine: Vec<String>,
    /// What its storage is called by.
    place: String,
    book: tokio::sync::Mutex<Book>,
    since: Arc<AtomicU64>,
    relays: tokio::sync::Mutex<HashMap<String, Arc<Relay>>>,
    open: Mutex<Vec<String>>,
    /// By friend: what they play, and until when it is believed.
    playing: Mutex<HashMap<String, (Value, u64)>>,
    my_now: Mutex<Option<Value>>,
    /// Relays give the newest first: on a new device what a friend said comes before who my friends are.
    held: Mutex<VecDeque<(String, Event)>>,
    news: Mutex<VecDeque<News>>,
    notify: Notify,
    heard: mpsc::Sender<Heard>,
    task: Mutex<Option<JoinHandle<()>>>,
    this: std::sync::Weak<Self>,
    env: PhantomData<fn() -> E>,
}

fn short(text: &str, most: usize) -> String {
    text.chars().filter(|c| !c.is_control() || *c == '\n').take(most).collect::<String>().trim().to_string()
}

fn see(book: &mut Book, id: String) {
    book.seen.push_back(id);
    if book.seen.len() > MOST_SEEN {
        book.seen.pop_front();
    }
}

fn small(body: Option<Value>) -> Option<Value> {
    body.filter(|b| b.is_object() && b.to_string().len() <= MOST_BODY)
}

/// The page that opens the app with a friend's link (`site/friend`): a chat only makes `https` links ones to press. What is
/// behind the `#` is not sent to whoever serves the page.
const PAGE: &str = "https://pablosoage.github.io/Rustify/friend/#";
const SCHEME: &str = "rustify://friend?";

/// `PAGE` and `k=<key>&n=<name>&r=<relay>…`
fn link_of(id: &str, name: &str, relays: &[String]) -> String {
    let mut link = format!("{PAGE}k={id}&n={}", urlencoding::encode(name));
    for r in relays {
        link += &format!("&r={}", urlencoding::encode(r));
    }
    link
}

/// Whose link it is, in whatever text it came in.
pub fn read_link(text: &str) -> Option<Contact> {
    let from = [PAGE, SCHEME].iter().find_map(|start| text.find(start).map(|at| at + start.len()))?;
    let said = text[from..].split_whitespace().next()?;
    let mut who = Contact::default();
    for (key, value) in url::form_urlencoded::parse(said.as_bytes()) {
        match &*key {
            "k" => who.id = value.to_ascii_lowercase(),
            "n" => who.name = short(&value, MOST_NAME),
            "r" if who.relays.len() < 4 => who.relays.extend(relay::address(&value, false)),
            _ => {}
        }
    }
    nostr::unhex::<32>(&who.id).map(|_| who)
}

impl<E: Env + 'static> Friends<E> {
    pub async fn join(config: Config, place: &str) -> Result<Arc<Self>, String> {
        let me = Arc::new(Me::of(&config.key).ok_or("not a key")?);
        let mut mine: Vec<String> = config.relays.iter().filter_map(|r| relay::address(r, true)).collect();
        mine.dedup();
        mine.truncate(4);
        if mine.is_empty() {
            return Err("no relays".into());
        }
        let book: Book = storage::get_json_to_change::<E, _>(place).await.map_err(|e| e.message())?;
        let (heard, hears) = mpsc::channel(256);
        let since = Arc::new(AtomicU64::new(book.since));
        let friends = Arc::new_cyclic(|this| Self {
            this: this.clone(),
            me: me.clone(),
            config,
            mine: mine.clone(),
            place: place.into(),
            book: tokio::sync::Mutex::new(book),
            since: since.clone(),
            relays: tokio::sync::Mutex::default(),
            open: Mutex::default(),
            playing: Mutex::default(),
            my_now: Mutex::default(),
            held: Mutex::default(),
            news: Mutex::default(),
            notify: Notify::new(),
            heard: heard.clone(),
            task: Mutex::default(),
            env: PhantomData,
        });
        for url in mine {
            let relay = Relay::open(url.clone(), me.clone(), Some(since.clone()), heard.clone());
            friends.relays.lock().await.insert(url, Arc::new(relay));
        }
        let task = tokio::spawn(Self::listen(Arc::downgrade(&friends), hears));
        *locked(&friends.task) = Some(task);
        Ok(friends)
    }

    async fn listen(friends: std::sync::Weak<Self>, mut hears: mpsc::Receiver<Heard>) {
        while let Some(heard) = hears.recv().await {
            let Some(friends) = friends.upgrade() else { return };
            match heard {
                Heard::Open(url) => {
                    if friends.mine.contains(&url) {
                        let first = {
                            let mut open = locked(&friends.open);
                            open.retain(|u| *u != url);
                            open.push(url);
                            open.len() == 1
                        };
                        friends.tell(News::Relays { open: locked(&friends.open).len() });
                        if first {
                            tokio::spawn(async move { friends.back().await });
                        }
                    }
                }
                Heard::Closed(url) => {
                    locked(&friends.open).retain(|u| *u != url);
                    friends.tell(News::Relays { open: locked(&friends.open).len() });
                }
                Heard::Envelope(event) => {
                    if let Err(e) = friends.take(&event).await {
                        E::log(crate::env::LogLevel::Warn, "friends", &format!("an envelope could not be kept: {}", e.message()));
                    }
                }
            }
        }
    }

    pub async fn leave(&self) {
        if let Some(task) = locked(&self.task).take() {
            task.abort();
        }
        self.relays.lock().await.clear();
    }

    async fn forget(&self) -> Result<(), EnvError> {
        let mut book = self.book.lock().await;
        for id in book.contacts.keys() {
            storage::set_json::<E, Vec<Said>>(&self.chat_key(id), None).await?;
        }
        *book = Book::default();
        storage::set_json::<E, Book>(&self.place, None).await
    }

    fn tell(&self, news: News) {
        let mut all = locked(&self.news);
        if !matches!(news, News::Message { .. } | News::Request { .. }) {
            all.retain(|n| std::mem::discriminant(n) != std::mem::discriminant(&news) || matches!((n, &news), (News::Chat { id: a }, News::Chat { id: b }) if a != b));
        }
        if all.len() >= 256 {
            all.pop_front();
        }
        all.push_back(news);
        drop(all);
        self.notify.notify_one();
    }

    pub async fn poll(&self, timeout_ms: u64) -> Vec<News> {
        if locked(&self.news).is_empty() {
            let _ = tokio::time::timeout(Duration::from_millis(timeout_ms), self.notify.notified()).await;
        }
        let news = locked(&self.news).drain(..).collect();
        news
    }

    fn chat_key(&self, id: &str) -> String {
        format!("{}.chat.{id}", self.place)
    }

    pub async fn chat(&self, id: &str) -> Vec<Said> {
        if nostr::unhex::<32>(id).is_none() {
            return Vec::new();
        }
        storage::get_json::<E, Vec<Said>>(&self.chat_key(id)).await.ok().flatten().unwrap_or_default()
    }

    async fn keep_book(&self, book: &Book) -> Result<(), EnvError> {
        storage::set_json::<E, _>(&self.place, Some(book)).await
    }

    /// Changes the chat with `id` and keeps it. Under the book's lock, which is what orders all that is written here.
    async fn change_chat<R>(&self, _book: &Book, id: &str, change: impl FnOnce(&mut Vec<Said>) -> R) -> Result<R, EnvError> {
        let key = self.chat_key(id);
        let mut all: Vec<Said> = storage::get_json_to_change::<E, _>(&key).await?;
        let r = change(&mut all);
        all.sort_by_key(|m| m.at);
        if all.len() > MOST_MESSAGES {
            all.drain(..all.len() - MOST_MESSAGES);
        }
        storage::set_json::<E, _>(&key, Some(&all)).await?;
        Ok(r)
    }

    pub fn link(&self) -> String {
        link_of(&self.me.id, &short(&self.config.name, MOST_NAME), &self.mine)
    }

    pub fn open_relays(&self) -> usize {
        locked(&self.open).len()
    }

    pub async fn rows(&self) -> Vec<Row> {
        let contacts: Vec<Contact> = self.book.lock().await.contacts.values().cloned().collect();
        let mut rows = Vec::with_capacity(contacts.len());
        for contact in contacts {
            if matches!(contact.standing, Standing::Gone) && self.chat(&contact.id).await.is_empty() {
                continue;
            }
            let chat = self.chat(&contact.id).await;
            let unread = chat.iter().rev().take_while(|m| m.at > contact.read_at).filter(|m| !m.mine).count();
            let now = locked(&self.playing).get(&contact.id).filter(|(_, until)| *until > now_s()).map(|(v, _)| v.clone());
            rows.push(Row { unread, last: chat.last().cloned(), now, contact });
        }
        rows.sort_by_key(|r| std::cmp::Reverse(r.last.as_ref().map_or(r.contact.at, |m| m.at)));
        rows
    }

    // ── What comes ──────────────────────────────────────────────────────────────────────────────

    async fn take(&self, envelope: &Event) -> Result<(), EnvError> {
        if envelope.tag("p") != Some(self.me.id.as_str()) {
            return Ok(());
        }
        if envelope.kind == WRAP && self.book.lock().await.seen.contains(&envelope.id) {
            return Ok(());
        }
        let said = self.me.unwrap(envelope);
        let mut book = self.book.lock().await;
        if envelope.kind == WRAP {
            // The same one from two relays, while the first was being opened.
            if book.seen.contains(&envelope.id) {
                return Ok(());
            }
        }
        if let Some(said) = said {
            if !self.hear(&mut book, &said).await? {
                let mut held = locked(&self.held);
                if envelope.kind == WRAP && !held.iter().any(|(id, _)| *id == envelope.id) {
                    held.push_back((envelope.id.clone(), said));
                    if held.len() > MOST_HELD {
                        held.pop_front();
                    }
                }
                // Not seen: if it finds no place now, the relay will give it again.
                return Ok(());
            }
            // Who is a friend may have changed.
            if said.kind == APP && envelope.kind == WRAP {
                let held = std::mem::take(&mut *locked(&self.held));
                for (id, said) in held {
                    if self.hear(&mut book, &said).await? {
                        see(&mut book, id);
                    } else {
                        locked(&self.held).push_back((id, said));
                    }
                }
            }
        }
        if envelope.kind == WRAP {
            see(&mut book, envelope.id.clone());
            book.since = book.since.max(now_s());
            self.since.store(book.since, Ordering::Relaxed);
            self.keep_book(&book).await?;
        }
        Ok(())
    }

    /// Whether it is known what to do with it.
    async fn hear(&self, book: &mut Book, said: &Event) -> Result<bool, EnvError> {
        let at = said.created_at.min(now_s() + 60);
        if said.pubkey == self.me.id {
            self.hear_myself(book, said, at).await
        } else {
            self.hear_other(book, said, at).await
        }
    }

    /// Said on another device of mine, or on this one.
    async fn hear_myself(&self, book: &mut Book, said: &Event, at: u64) -> Result<bool, EnvError> {
        if said.kind == APP {
            let Ok(body) = serde_json::from_str::<Value>(&said.content) else { return Ok(true) };
            if body["type"] == "contacts" {
                let Ok(contacts) = serde_json::from_value::<Vec<Contact>>(body["contacts"].clone()) else { return Ok(true) };
                for theirs in contacts.into_iter().filter(|c| nostr::unhex::<32>(&c.id).is_some()).take(MOST_FRIENDS) {
                    let ours = book.contacts.entry(theirs.id.clone()).or_default();
                    let read_at = ours.read_at.max(theirs.read_at);
                    if theirs.at > ours.at || ours.id.is_empty() {
                        let (top, top_at) = (ours.top.take(), ours.top_at);
                        *ours = Contact { top, top_at, ..theirs };
                    }
                    ours.read_at = read_at;
                }
                self.tell(News::Friends);
            }
            return Ok(true);
        }
        let Some(to) = said.tag("p").map(str::to_string) else { return Ok(true) };
        match book.contacts.get(&to).map(|c| c.standing) {
            None => return Ok(false),
            Some(Standing::Friend | Standing::Asked) => drop(self.write_down(book, &to, said, at, true).await?),
            Some(_) => {}
        }
        Ok(true)
    }

    /// Whether it was something new.
    async fn write_down(&self, book: &Book, with: &str, said: &Event, at: u64, mine: bool) -> Result<bool, EnvError> {
        let new = match said.kind {
            CHAT => {
                let body = said.tag("rustify").and_then(|t| serde_json::from_str(t).ok());
                let one = Said {
                    id: said.id.clone(),
                    mine,
                    at,
                    text: short(&said.content, MOST_TEXT),
                    body: small(body),
                    reply_to: said.tag("e").unwrap_or_default().chars().take(64).collect(),
                    ..Said::default()
                };
                if one.text.is_empty() && one.body.is_none() {
                    return Ok(false);
                }
                self.change_chat(book, with, |all| {
                    let new = !all.iter().any(|m| m.id == one.id);
                    if new {
                        all.push(one);
                    }
                    new
                })
                .await?
            }
            REACTION => {
                let to = said.tag("e").unwrap_or_default().to_string();
                let reaction = short(&said.content, 8);
                self.change_chat(book, with, |all| {
                    if let Some(m) = all.iter_mut().find(|m| m.id == to) {
                        *(if mine { &mut m.my_reaction } else { &mut m.their_reaction }) = reaction;
                    }
                })
                .await?;
                false
            }
            _ => return Ok(false),
        };
        self.tell(News::Chat { id: with.to_string() });
        Ok(new)
    }

    async fn hear_other(&self, book: &mut Book, said: &Event, at: u64) -> Result<bool, EnvError> {
        let from = said.pubkey.clone();
        let standing = book.contacts.get(&from).map(|c| c.standing);
        if standing == Some(Standing::Blocked) {
            return Ok(true);
        }
        if said.kind == APP {
            let Ok(body) = serde_json::from_str::<Value>(&said.content) else { return Ok(true) };
            let relays = || body["relays"].as_array().into_iter().flatten().filter_map(|r| relay::address(r.as_str()?, false)).take(4).collect::<Vec<_>>();
            let name = || short(body["name"].as_str().unwrap_or_default(), MOST_NAME);
            match body["type"].as_str().unwrap_or_default() {
                "hello" => match standing {
                    // Older than what I last decided about them: it was given again.
                    Some(_) if book.contacts[&from].at > at => {}
                    Some(Standing::Friend | Standing::Asked) => {
                        self.befriend(book, &from, name(), relays());
                        self.later(&from, json!({ "type": "accept" }));
                    }
                    _ => {
                        if book.contacts.values().filter(|c| c.standing == Standing::Asking).count() >= MOST_ASKING {
                            return Ok(true);
                        }
                        let one = book.contacts.entry(from.clone()).or_default();
                        *one = Contact { id: from.clone(), name: name(), relays: relays(), standing: Standing::Asking, at, read_at: one.read_at, ..Contact::default() };
                        self.tell(News::Request { id: from.clone(), name: one.name.clone() });
                    }
                },
                "accept" if standing == Some(Standing::Asked) || standing == Some(Standing::Friend) => self.befriend(book, &from, name(), relays()),
                "bye" if standing.is_some_and(|s| s != Standing::Gone) && book.contacts[&from].at <= at => {
                    if standing == Some(Standing::Asking) {
                        book.contacts.remove(&from);
                    } else if let Some(c) = book.contacts.get_mut(&from) {
                        (c.standing, c.at, c.shares_now, c.shares_top) = (Standing::Gone, at, false, false);
                    }
                }
                "accept" if standing.is_none() => return Ok(false),
                _ if standing != Some(Standing::Friend) => return Ok(true),
                "top" => {
                    if let Some(c) = book.contacts.get_mut(&from).filter(|c| c.top_at < at) {
                        c.top = small(Some(body["body"].clone()));
                        c.top_at = at;
                    }
                }
                "now" => {
                    let playing = small(Some(body["body"].clone()));
                    match playing {
                        // What nobody says again in ten minutes is no longer so.
                        Some(p) => drop(locked(&self.playing).insert(from.clone(), (p, now_s() + 600))),
                        None => {
                            locked(&self.playing).remove(&from);
                        }
                    }
                    if body["ask"] == true && book.contacts[&from].shares_now {
                        let body = locked(&self.my_now).clone();
                        self.later(&from, json!({ "type": "now", "body": body }));
                    }
                }
                _ => return Ok(true),
            }
            self.tell(News::Friends);
            return Ok(true);
        }
        // Whoever I asked and writes has accepted, even if that envelope comes behind.
        if standing == Some(Standing::Asked) {
            self.befriend(book, &from, String::new(), Vec::new());
            self.tell(News::Friends);
        } else if standing != Some(Standing::Friend) {
            return Ok(standing == Some(Standing::Gone));
        }
        if self.write_down(book, &from, said, at, false).await? {
            let c = &book.contacts[&from];
            if at > c.read_at {
                let name = if c.alias.is_empty() { c.name.clone() } else { c.alias.clone() };
                let body = said.tag("rustify").and_then(|t| serde_json::from_str(t).ok());
                self.tell(News::Message { id: from.clone(), name, text: short(&said.content, 200), body: small(body) });
            }
            self.tell(News::Friends);
        }
        Ok(true)
    }

    fn befriend(&self, book: &mut Book, id: &str, name: String, relays: Vec<String>) {
        let Some(c) = book.contacts.get_mut(id) else { return };
        if c.standing != Standing::Friend {
            (c.standing, c.at) = (Standing::Friend, now_s());
            if let Some(me) = self.this.upgrade() {
                tokio::spawn(async move { me.tell_mine().await });
            }
        }
        if !name.is_empty() {
            c.name = name;
        }
        if !relays.is_empty() {
            c.relays = relays;
        }
    }

    // ── What goes ───────────────────────────────────────────────────────────────────────────────

    /// Told from where its answer cannot be waited for.
    fn later(&self, to: &str, body: Value) {
        let Some(me) = self.this.upgrade() else { return };
        let to = to.to_string();
        tokio::spawn(async move { me.control(&to, body).await });
    }

    /// Whether any of the relays has it.
    async fn post(&self, said: &Event, to: &str, relays: &[String], passing: bool) -> bool {
        let Some(envelope) = self.me.wrap(said, to, now_s(), passing) else { return false };
        let mut asking = tokio::task::JoinSet::new();
        {
            let mut all = self.relays.lock().await;
            for url in relays {
                if !all.contains_key(url) {
                    if all.len() >= MOST_RELAYS {
                        continue;
                    }
                    all.insert(url.clone(), Arc::new(Relay::open(url.clone(), self.me.clone(), None, self.heard.clone())));
                }
                let (relay, envelope) = (all[url].clone(), envelope.clone());
                asking.spawn(async move { relay.post(envelope, POST_WITHIN).await });
            }
        }
        // One having it is enough to go on; the rest are given it all the same.
        while let Some(taken) = asking.join_next().await {
            if taken.unwrap_or(false) {
                asking.detach_all();
                return true;
            }
        }
        false
    }

    async fn relays_of(&self, id: &str) -> Vec<String> {
        let theirs = self.book.lock().await.contacts.get(id).map(|c| c.relays.clone()).unwrap_or_default();
        // Without any of their own, they have those of whoever they were met through.
        if theirs.is_empty() { self.mine.clone() } else { theirs }
    }

    async fn control(&self, to: &str, mut body: Value) -> bool {
        let passing = body["type"] == "now";
        if !passing {
            body["name"] = json!(short(&self.config.name, MOST_NAME));
            body["relays"] = json!(self.mine);
        }
        let said = self.me.unsigned(now_s(), APP, vec![vec!["d".into(), "rustify".into()]], body.to_string());
        self.post(&said, to, &self.relays_of(to).await, passing).await
    }

    /// My friends, for my other devices.
    async fn tell_mine(&self) {
        let contacts: Vec<Contact> = self.book.lock().await.contacts.values().map(|c| Contact { top: None, top_at: 0, ..c.clone() }).collect();
        for some in contacts.chunks(AT_ONCE) {
            let body = json!({ "type": "contacts", "contacts": some }).to_string();
            let said = self.me.unsigned(now_s(), APP, vec![vec!["d".into(), "rustify".into()]], body);
            self.post(&said, &self.me.id, &self.mine, false).await;
        }
    }

    /// Connected again: what had not gone goes, and whoever shows what they play is asked.
    async fn back(self: Arc<Self>) {
        let friends: Vec<Contact> = self.book.lock().await.contacts.values().cloned().collect();
        for c in friends {
            match c.standing {
                // A relay does not keep things for ever: asked again each time until there is an answer.
                Standing::Asked => drop(self.control(&c.id, json!({ "type": "hello" })).await),
                Standing::Friend => {
                    for m in self.chat(&c.id).await.into_iter().filter(|m| m.waiting) {
                        self.send(&c.id, m).await;
                    }
                    let body = if c.shares_now { locked(&self.my_now).clone() } else { None };
                    self.control(&c.id, json!({ "type": "now", "ask": true, "body": body })).await;
                }
                _ => {}
            }
        }
    }

    fn rumor(&self, to: &str, m: &Said) -> Event {
        let mut tags = vec![vec!["p".to_string(), to.to_string()]];
        if !m.reply_to.is_empty() {
            tags.push(vec!["e".into(), m.reply_to.clone()]);
        }
        if let Some(body) = &m.body {
            tags.push(vec!["rustify".into(), body.to_string()]);
        }
        self.me.unsigned(m.at, CHAT, tags, m.text.clone())
    }

    async fn send(&self, to: &str, m: Said) -> bool {
        let said = self.rumor(to, &m);
        let gone = self.post(&said, to, &self.relays_of(to).await, false).await;
        if gone {
            {
                let book = self.book.lock().await;
                let _ = self.change_chat(&book, to, |all| {
                    if let Some(m) = all.iter_mut().find(|m| m.id == said.id) {
                        m.waiting = false;
                    }
                })
                .await;
            }
            self.post(&said, &self.me.id, &self.mine, false).await;
            self.tell(News::Chat { id: to.to_string() });
        }
        gone
    }

    async fn with(&self, id: &str, change: impl FnOnce(&mut Contact)) -> Result<Contact, String> {
        let mut book = self.book.lock().await;
        let c = book.contacts.get_mut(id).ok_or("nobody by that key")?;
        change(c);
        let c = c.clone();
        self.keep_book(&book).await.map_err(|e| e.message())?;
        drop(book);
        self.tell(News::Friends);
        Ok(c)
    }

    pub async fn obey(self: &Arc<Self>, order: Order) -> Result<(), String> {
        match order {
            Order::Add { link } => {
                let who = read_link(&link).ok_or("not a friend's link")?;
                if who.id == self.me.id {
                    return Err("that link is yours".into());
                }
                let id = who.id.clone();
                let hello = {
                    let mut book = self.book.lock().await;
                    if book.contacts.len() >= MOST_FRIENDS {
                        return Err("too many".into());
                    }
                    let was = book.contacts.entry(id.clone()).or_default();
                    let standing = match was.standing {
                        // They asked first: that is a yes from both.
                        Standing::Asking | Standing::Friend if !was.id.is_empty() => Standing::Friend,
                        _ => Standing::Asked,
                    };
                    let accept = standing == Standing::Friend;
                    *was = Contact { standing, at: now_s(), read_at: was.read_at, alias: std::mem::take(&mut was.alias), ..who };
                    self.keep_book(&book).await.map_err(|e| e.message())?;
                    json!({ "type": if accept { "accept" } else { "hello" } })
                };
                self.tell(News::Friends);
                self.behind(move |me| async move {
                    me.control(&id, hello).await;
                    me.tell_mine().await;
                });
            }
            Order::Answer { id, yes } => {
                if yes {
                    self.with(&id, |c| (c.standing, c.at) = (Standing::Friend, now_s())).await?;
                } else {
                    self.with(&id, |c| (c.standing, c.at) = (Standing::Gone, now_s())).await?;
                }
                self.behind(move |me| async move {
                    // A no is not told: they would know there is somebody here.
                    if yes {
                        me.control(&id, json!({ "type": "accept" })).await;
                    }
                    me.tell_mine().await;
                });
            }
            Order::Remove { id, block } => {
                let mut was = Standing::Gone;
                self.with(&id, |c| {
                    was = c.standing;
                    (c.standing, c.at) = (if block { Standing::Blocked } else { Standing::Gone }, now_s());
                    (c.shares_now, c.shares_top, c.top) = (false, false, None);
                })
                .await?;
                locked(&self.playing).remove(&id);
                {
                    let _book = self.book.lock().await;
                    storage::set_json::<E, Vec<Said>>(&self.chat_key(&id), None).await.map_err(|e| e.message())?;
                }
                self.behind(move |me| async move {
                    if matches!(was, Standing::Friend | Standing::Asked) {
                        me.control(&id, json!({ "type": "bye" })).await;
                    }
                    me.tell_mine().await;
                });
            }
            Order::Rename { id, alias } => {
                self.with(&id, |c| (c.alias, c.at) = (short(&alias, MOST_NAME), now_s())).await?;
                self.behind(|me| async move { me.tell_mine().await });
            }
            Order::Share { id, top, now } => {
                self.with(&id, |c| (c.shares_top, c.shares_now, c.at) = (top, now, now_s())).await?;
                self.behind(move |me| async move {
                    let body = if now { locked(&me.my_now).clone() } else { None };
                    me.control(&id, json!({ "type": "now", "body": body })).await;
                    if !top {
                        me.control(&id, json!({ "type": "top", "body": null })).await;
                    }
                    me.tell_mine().await;
                });
            }
            Order::Read { id } => {
                let last = self.chat(&id).await.last().map_or(0, |m| m.at);
                if self.book.lock().await.contacts.get(&id).is_some_and(|c| c.read_at < last) {
                    self.with(&id, |c| c.read_at = last).await?;
                    self.behind(|me| async move { me.tell_mine().await });
                }
            }
            Order::Say { id, text, body, reply_to } => {
                if self.book.lock().await.contacts.get(&id).map(|c| c.standing) != Some(Standing::Friend) {
                    return Err("not a friend yet".into());
                }
                let mut m = Said { mine: true, at: now_s(), text: short(&text, MOST_TEXT), body: small(body), reply_to, waiting: true, ..Said::default() };
                if m.text.is_empty() && m.body.is_none() {
                    return Err("nothing to say".into());
                }
                {
                    let book = self.book.lock().await;
                    // After all that is seen when it is said, whatever each one's clock says: an answer is not to be
                    // above what it answers.
                    let last = self.chat(&id).await.last().map_or(0, |o| o.at);
                    m.at = m.at.max(last + 1);
                    m.id = self.rumor(&id, &m).id;
                    let one = m.clone();
                    self.change_chat(&book, &id, |all| all.push(one)).await.map_err(|e| e.message())?;
                }
                self.tell(News::Chat { id: id.clone() });
                self.behind(move |me| async move { {
                    me.send(&id, m).await;
                } });
            }
            Order::React { id, message, reaction } => {
                let reaction = short(&reaction, 8);
                if self.book.lock().await.contacts.get(&id).map(|c| c.standing) != Some(Standing::Friend) {
                    return Err("not a friend yet".into());
                }
                let tags = vec![vec!["p".into(), id.clone()], vec!["e".into(), message]];
                let said = self.me.unsigned(now_s(), REACTION, tags, reaction);
                {
                    let book = self.book.lock().await;
                    self.write_down(&book, &id, &said, now_s(), true).await.map_err(|e| e.message())?;
                }
                self.behind(move |me| async move {
                    me.post(&said, &id, &me.relays_of(&id).await, false).await;
                    me.post(&said, &me.me.id, &me.mine, false).await;
                });
            }
            Order::Now { body } => {
                *locked(&self.my_now) = small(body);
                let to = self.sharing(|c| c.shares_now).await;
                self.behind(move |me| async move {
                    let body = locked(&me.my_now).clone();
                    for id in to {
                        me.control(&id, json!({ "type": "now", "body": body })).await;
                    }
                });
            }
            Order::Top { body } => {
                let body = small(Some(body)).ok_or("too much")?;
                let to = self.sharing(|c| c.shares_top).await;
                self.behind(move |me| async move {
                    for id in to {
                        me.control(&id, json!({ "type": "top", "body": body })).await;
                    }
                });
            }
        }
        Ok(())
    }

    async fn sharing(&self, which: impl Fn(&Contact) -> bool) -> Vec<String> {
        self.book.lock().await.contacts.values().filter(|c| c.standing == Standing::Friend && which(c)).map(|c| c.id.clone()).collect()
    }

    /// The network is not waited for: what was asked is done already as far as the person is concerned.
    fn behind<F: std::future::Future<Output = ()> + Send + 'static>(self: &Arc<Self>, work: impl FnOnce(Arc<Self>) -> F) {
        tokio::spawn(work(self.clone()));
    }
}

// ── The one session ─────────────────────────────────────────────────────────────────────────────

type Session = Arc<Friends<crate::env::android::AndroidEnv>>;
static SESSION: Mutex<Option<Session>> = Mutex::new(None);

pub fn current() -> Option<Session> {
    locked(&SESSION).clone()
}

pub fn new_key() -> String {
    Me::somebody().secret()
}

/// Who I am to the others, before being connected.
pub fn link(config: &Config) -> Option<String> {
    let relays: Vec<String> = config.relays.iter().filter_map(|r| relay::address(r, true)).take(4).collect();
    Some(link_of(&Me::of(&config.key)?.id, &short(&config.name, MOST_NAME), &relays))
}

pub async fn join(config: Config) -> Result<(), String> {
    leave(false).await?;
    // Each identity has its own friends: another key is another person.
    let place = format!("friends.{}", &Me::of(&config.key).ok_or("not a key")?.id[..16]);
    let friends = Friends::join(config, &place).await?;
    let before = locked(&SESSION).replace(friends);
    if let Some(before) = before {
        before.leave().await;
    }
    Ok(())
}

/// With `forget`, nothing of what was kept here stays: neither the friends nor what was said.
pub async fn leave(forget: bool) -> Result<(), String> {
    let before = locked(&SESSION).take();
    if let Some(before) = before {
        before.leave().await;
        if forget {
            before.forget().await.map_err(|e| e.message())?;
        }
    }
    Ok(())
}

/// A row of ones and zeros a line.
pub fn drawn(text: &str) -> Vec<String> {
    let Ok(qr) = qrcodegen::QrCode::encode_text(text, qrcodegen::QrCodeEcc::Medium) else { return Vec::new() };
    (0..qr.size()).map(|y| (0..qr.size()).map(|x| if qr.get_module(x, y) { '1' } else { '0' }).collect()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};

    type Someone = Arc<Friends<MockEnv>>;

    async fn someone(name: &str, relay: &relay::fake::Fake) -> Someone {
        with_key(name, &Me::somebody().secret(), name, relay).await
    }

    async fn with_key(name: &str, key: &str, place: &str, relay: &relay::fake::Fake) -> Someone {
        Friends::join(Config { key: key.into(), name: name.into(), relays: vec![relay.url.clone()] }, place).await.unwrap()
    }

    /// Links carry `wss` only; the relay of the tests has no certificate.
    fn meet(who: &Someone, relay: &relay::fake::Fake) -> Order {
        let _ = relay;
        Order::Add { link: who.link() }
    }

    async fn until<T>(what: &str, mut check: impl AsyncFnMut() -> Option<T>) -> T {
        for _ in 0..400 {
            if let Some(t) = check().await {
                return t;
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        panic!("never: {what}");
    }

    async fn standing(of: &Someone, id: &str) -> Option<Standing> {
        of.rows().await.into_iter().find(|r| r.contact.id == id).map(|r| r.contact.standing)
    }

    async fn is(of: &Someone, id: &str, wanted: Standing) {
        until(&format!("{wanted:?}"), async || (standing(of, id).await == Some(wanted)).then_some(())).await;
    }

    async fn friends(a: &Someone, b: &Someone, relay: &relay::fake::Fake) {
        a.obey(meet(b, relay)).await.unwrap();
        is(b, &a.me.id, Standing::Asking).await;
        b.obey(Order::Answer { id: a.me.id.clone(), yes: true }).await.unwrap();
        is(a, &b.me.id, Standing::Friend).await;
    }

    fn say(to: &Someone, text: &str) -> Order {
        Order::Say { id: to.me.id.clone(), text: text.into(), body: None, reply_to: String::new() }
    }

    #[tokio::test]
    async fn two_people_meet_and_talk() {
        let _guard = mock::lock_and_reset();
        // It asks who one is before giving anything, as relays that keep private messages do.
        let relay = relay::fake::open(true).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        assert_eq!(bob.rows().await[0].contact.name, "Ana");

        let song = json!({ "type": "song", "title": "Cometas" });
        ana.obey(Order::Say { id: bob.me.id.clone(), text: "oye esto".into(), body: Some(song.clone()), reply_to: String::new() }).await.unwrap();
        ana.obey(say(&bob, "y dime")).await.unwrap();
        let heard = until("both messages", async || Some(bob.chat(&ana.me.id).await).filter(|c| c.len() == 2)).await;
        assert_eq!((heard[0].text.as_str(), heard[0].body.as_ref(), heard[1].text.as_str()), ("oye esto", Some(&song), "y dime"));
        assert_eq!(bob.rows().await[0].unread, 2);
        assert!(bob.poll(0).await.iter().any(|n| matches!(n, News::Message { name, .. } if name == "Ana")));
        until("it is known to have gone", async || ana.chat(&bob.me.id).await.iter().all(|m| !m.waiting).then_some(())).await;

        bob.obey(Order::React { id: ana.me.id.clone(), message: heard[0].id.clone(), reaction: "❤️".into() }).await.unwrap();
        until("the reaction", async || (ana.chat(&bob.me.id).await[0].their_reaction == "❤️").then_some(())).await;
        bob.obey(Order::Read { id: ana.me.id.clone() }).await.unwrap();
        assert_eq!(bob.rows().await[0].unread, 0);

        // The relay keeps envelopes, and none says from whom or what.
        let kept = serde_json::to_string(&*relay.kept.lock().unwrap()).unwrap();
        // Whom each is for is all that is seen of anybody.
        let for_her = relay.kept.lock().unwrap().iter().filter(|e| e.tag("p") == Some(ana.me.id.as_str())).count();
        assert_eq!(kept.matches(&ana.me.id).count(), for_her);
        assert!(!kept.contains("Cometas") && !kept.contains("oye esto"));
    }

    #[tokio::test]
    async fn what_was_said_while_away_is_there_on_coming_back() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        let key = bob.me.secret();
        bob.leave().await;
        ana.obey(say(&bob, "hola")).await.unwrap();
        until("it has gone", async || ana.chat(&bob.me.id).await.iter().all(|m| !m.waiting).then_some(())).await;

        let bob = with_key("Bob", &key, "Bob", &relay).await;
        until("the message", async || (bob.chat(&ana.me.id).await.len() == 1).then_some(())).await;
        // And once: the relay gives everything again each time.
        bob.leave().await;
        let bob = with_key("Bob", &key, "Bob", &relay).await;
        tokio::time::sleep(Duration::from_millis(200)).await;
        assert_eq!(bob.chat(&ana.me.id).await.len(), 1);
        assert_eq!(standing(&bob, &ana.me.id).await, Some(Standing::Friend));
    }

    #[tokio::test]
    async fn a_stranger_is_only_a_name() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, eve) = (someone("Ana", &relay).await, someone("Eve", &relay).await);
        // Eve skips asking and takes herself for a friend.
        let to = ana.me.id.clone();
        eve.book.lock().await.contacts.insert(to.clone(), Contact { id: to.clone(), standing: Standing::Friend, ..Contact::default() });
        eve.obey(say(&ana, "mira mi web")).await.unwrap();
        eve.control(&to, json!({ "type": "top", "body": { "x": 1 } })).await;
        eve.control(&to, json!({ "type": "accept" })).await;
        eve.control(&to, json!({ "type": "hello" })).await;
        is(&ana, &eve.me.id, Standing::Asking).await;
        assert!(ana.chat(&eve.me.id).await.is_empty());
        let row = ana.rows().await.remove(0);
        assert_eq!((row.contact.name.as_str(), row.contact.top), ("Eve", None));
        assert!(ana.obey(say(&eve, "?")).await.is_err());

        ana.obey(Order::Remove { id: eve.me.id.clone(), block: true }).await.unwrap();
        ana.poll(0).await;
        eve.control(&to, json!({ "type": "hello" })).await;
        eve.obey(say(&ana, "hola?")).await.unwrap();
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert_eq!(standing(&ana, &eve.me.id).await, Some(Standing::Blocked));
        assert!(!ana.poll(0).await.iter().any(|n| matches!(n, News::Request { .. } | News::Message { .. })));
    }

    #[tokio::test]
    async fn what_is_played_is_seen_only_by_whom_it_is_shown_to() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        let playing = json!({ "title": "Cometas" });
        ana.obey(Order::Now { body: Some(playing.clone()) }).await.unwrap();
        ana.obey(Order::Top { body: json!({ "songs": ["Cometas"] }) }).await.unwrap();
        tokio::time::sleep(Duration::from_millis(200)).await;
        let row = bob.rows().await.remove(0);
        assert_eq!((row.now, row.contact.top), (None, None));

        ana.obey(Order::Share { id: bob.me.id.clone(), top: true, now: true }).await.unwrap();
        until("what she plays", async || (bob.rows().await[0].now.as_ref() == Some(&playing)).then_some(())).await;
        ana.obey(Order::Top { body: json!({ "songs": ["Cometas"] }) }).await.unwrap();
        until("her top", async || bob.rows().await[0].contact.top.clone()).await;
        ana.obey(Order::Now { body: None }).await.unwrap();
        until("silence", async || bob.rows().await[0].now.is_none().then_some(())).await;
        // It passes through the relay and stays nowhere.
        assert!(relay.kept.lock().unwrap().iter().all(|e| e.kind == WRAP));
    }

    #[tokio::test]
    async fn the_same_person_on_two_devices() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        let tablet = with_key("Ana", &ana.me.secret(), "tablet", &relay).await;
        friends(&ana, &bob, &relay).await;
        until("the tablet knows Bob", async || (standing(&tablet, &bob.me.id).await?  != Standing::Gone).then_some(())).await;
        ana.obey(say(&bob, "desde el movil")).await.unwrap();
        let there = until("said on the other", async || tablet.chat(&bob.me.id).await.first().cloned()).await;
        assert!(there.mine && there.text == "desde el movil");
        bob.obey(say(&ana, "hola")).await.unwrap();
        for one in [&ana, &tablet] {
            until("both hear", async || (one.chat(&bob.me.id).await.len() == 2).then_some(())).await;
        }
    }

    #[tokio::test]
    async fn a_new_device_gets_everything_whatever_the_order() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        ana.obey(say(&bob, "uno")).await.unwrap();
        bob.obey(say(&ana, "dos")).await.unwrap();
        until("both said", async || (ana.chat(&bob.me.id).await.len() == 2).then_some(())).await;
        until("a copy of each", async || (relay.kept.lock().unwrap().iter().filter(|e| e.tag("p") == Some(ana.me.id.as_str())).count() >= 4).then_some(())).await;
        // As relays give them.
        relay.kept.lock().unwrap().reverse();
        let new = with_key("Ana", &ana.me.secret(), "new", &relay).await;
        until("all of it", async || (new.chat(&bob.me.id).await.len() == 2).then_some(())).await;
    }

    #[tokio::test]
    async fn months_of_messages_are_asked_for_page_by_page() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        let key = bob.me.secret();
        bob.leave().await;
        let many: Vec<Event> = (0..250).map(|i| ana.me.wrap(&ana.me.unsigned(now_s() - 250 + i, CHAT, vec![vec!["p".into(), bob.me.id.clone()]], format!("{i}")), &bob.me.id, now_s(), false).unwrap()).collect();
        relay.kept.lock().unwrap().extend(many);
        let bob = with_key("Bob", &key, "Bob", &relay).await;
        let all = until("all of them", async || Some(bob.chat(&ana.me.id).await).filter(|c| c.len() == 250)).await;
        assert!(all.iter().enumerate().all(|(i, m)| m.text == i.to_string()));
    }

    #[tokio::test]
    async fn the_longest_message_fits() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        let body = json!({ "x": "ñ".repeat((MOST_BODY - 20) / 2) });
        ana.obey(Order::Say { id: bob.me.id.clone(), text: "🎵".repeat(9_000), body: Some(body.clone()), reply_to: String::new() }).await.unwrap();
        let heard = until("it", async || bob.chat(&ana.me.id).await.first().cloned()).await;
        assert_eq!((heard.text.chars().count(), heard.body), (MOST_TEXT, Some(body)));
    }

    #[tokio::test]
    async fn a_friend_who_leaves_is_no_longer_one() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        ana.obey(say(&bob, "adios")).await.unwrap();
        until("it is heard", async || (bob.chat(&ana.me.id).await.len() == 1).then_some(())).await;
        // Later than the friendship: whatever is said in the same second as it could come in any order.
        tokio::time::sleep(Duration::from_millis(1_100)).await;
        ana.obey(Order::Remove { id: bob.me.id.clone(), block: false }).await.unwrap();
        is(&bob, &ana.me.id, Standing::Gone).await;
        assert!(bob.obey(say(&ana, "eh")).await.is_err());
        assert!(ana.chat(&bob.me.id).await.is_empty());
        // And may ask again.
        tokio::time::sleep(Duration::from_millis(1_100)).await;
        ana.obey(meet(&bob, &relay)).await.unwrap();
        is(&bob, &ana.me.id, Standing::Asking).await;
    }

    /// `RUSTIFY_RELAY=ws://127.0.0.1:7777`, a relay of one's own.
    #[tokio::test]
    #[ignore = "needs a relay"]
    async fn two_people_talk_through_a_real_relay() {
        let _guard = mock::lock_and_reset();
        let relays = vec![std::env::var("RUSTIFY_RELAY").expect("RUSTIFY_RELAY")];
        let one = async |name: &str, key: String, place: &str| Friends::<MockEnv>::join(Config { key, name: name.into(), relays: relays.clone() }, place).await.unwrap();
        let (ana, bob) = (one("Ana", new_key(), "Ana").await, one("Bob", new_key(), "Bob").await);
        ana.obey(Order::Add { link: bob.link() }).await.unwrap();
        is(&bob, &ana.me.id, Standing::Asking).await;
        bob.obey(Order::Answer { id: ana.me.id.clone(), yes: true }).await.unwrap();
        is(&ana, &bob.me.id, Standing::Friend).await;
        let playing = json!({ "title": "Cometas" });
        ana.obey(Order::Now { body: Some(playing.clone()) }).await.unwrap();
        ana.obey(Order::Share { id: bob.me.id.clone(), top: false, now: true }).await.unwrap();
        until("what she plays, which the relay does not keep", async || (bob.rows().await[0].now.as_ref() == Some(&playing)).then_some(())).await;

        // What is said while he is away is there when he comes back.
        let key = bob.me.secret();
        bob.leave().await;
        for i in 0..5 {
            ana.obey(say(&bob, &format!("{i}"))).await.unwrap();
        }
        until("it is known to have gone", async || Some(ana.chat(&bob.me.id).await).filter(|c| c.len() == 5 && c.iter().all(|m| !m.waiting))).await;
        let bob = one("Bob", key, "Bob").await;
        until("what was said", async || (bob.chat(&ana.me.id).await.len() == 5).then_some(())).await;
        // And on a new device, from nothing.
        let tablet = one("Ana", ana.me.secret(), "tablet").await;
        until("the same on the tablet", async || (tablet.chat(&bob.me.id).await.len() == 5).then_some(())).await;
    }

    #[tokio::test]
    async fn an_answer_goes_below_whatever_the_clocks_say() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        // Ana's phone is half a minute ahead.
        let early = ana.me.unsigned(now_s() + 30, CHAT, vec![vec!["p".into(), bob.me.id.clone()]], "hola".into());
        assert!(ana.post(&early, &bob.me.id, &ana.mine, false).await);
        until("it", async || (bob.chat(&ana.me.id).await.len() == 1).then_some(())).await;
        bob.obey(say(&ana, "que tal")).await.unwrap();
        bob.obey(say(&ana, "?")).await.unwrap();
        let said: Vec<String> = bob.chat(&ana.me.id).await.into_iter().map(|m| m.text).collect();
        assert_eq!(said, ["hola", "que tal", "?"]);
    }

    #[tokio::test]
    async fn forgetting_leaves_nothing() {
        let _guard = mock::lock_and_reset();
        let relay = relay::fake::open(false).await;
        let (ana, bob) = (someone("Ana", &relay).await, someone("Bob", &relay).await);
        friends(&ana, &bob, &relay).await;
        ana.obey(say(&bob, "hola")).await.unwrap();
        until("it has gone", async || ana.chat(&bob.me.id).await.iter().all(|m| !m.waiting).then_some(())).await;
        ana.leave().await;
        ana.forget().await.unwrap();
        assert!(ana.chat(&bob.me.id).await.is_empty() && ana.rows().await.is_empty());
        assert!(storage::get_json::<MockEnv, Value>("Ana").await.unwrap().is_none());
    }

    #[test]
    fn a_link_says_who_and_where() {
        let me = Me::somebody();
        let link = link_of(&me.id, "Ana & cía", &["wss://relay.example".into()]);
        let who = read_link(&format!("mira: {link} \n")).unwrap();
        assert_eq!((who.id, who.name.as_str(), who.relays), (me.id.clone(), "Ana & cía", vec!["wss://relay.example".to_string()]));
        // A link cannot make the app call at a door of the house.
        assert!(read_link(&link_of(&me.id, "x", &["ws://192.168.1.1".into()])).unwrap().relays.is_empty());
        assert!(read_link("rustify://friend?k=1234").is_none() && read_link("https://example.com").is_none());
    }
}
