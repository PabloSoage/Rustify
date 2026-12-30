// core_engine/src/sounds/edit.rs
//
//! Changing a list of songs by saying what is wrong with it: "take out the slow ones", "add ten more from the 90s and remove
//! Metallica", "only the sad ones", "happier". What the music should be like is read by [`super::wish`]; here, what to do with it.

use std::collections::{HashMap, HashSet};

use serde::Serialize;

use super::wish::{self, Wish};
use super::{Song, Sound};
use crate::search::fold;
use crate::spotify::described::Known;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum Did {
    Add,
    Remove,
    /// Only those that are so stay.
    Only,
    /// The ones that are least so make room for others that are more.
    Turn,
}

/// Each word folded; ending in `*`, only how it starts.
const VERBS: &[(Did, &[&str])] = &[
    (Did::Remove, &[
        "remove", "delete", "drop", "take out", "get rid of", "quita*", "saca", "sacame", "elimina*", "borra*", "entfern*", "losch*", "raus", "enlev*",
        "retir*", "supprim*", "togli*", "rimuov*", "remov*", "tira", "tirar", "tire", "убер*", "удал*", "usun*", "wyrzuc*", "cikar*", "sil", "silin",
        "hapus*", "buang*", "keluarkan",
    ]),
    (Did::Only, &["only", "just", "solo", "nur", "seulement", "uniquement", "solamente", "soltanto", "apenas", "somente", "только", "tylko", "sadece", "yalnizca", "hanya"]),
    (Did::Add, &[
        "add", "put", "more of", "more from", "anad*", "mete", "meteme", "pon", "ponme", "agrega*", "mas de", "fug* hinzu", "hinzu*", "mehr von", "ajout*", "mets",
        "plus de", "aggiung*", "metti", "adicion*", "coloca*", "acrescent*", "mais de", "добав*", "еще", "dodaj*", "wiecej", "ekle*", "tambah*",
    ]),
];
/// The same in what is written without spaces.
const UNSPACED: &[(Did, &[&str])] = &[
    (Did::Remove, &["外して", "削除", "消して", "除いて", "删除", "去掉", "移除", "删掉"]),
    (Did::Only, &["だけ", "のみ", "只要", "只留", "仅"]),
    (Did::Add, &["追加", "足して", "増やして", "添加", "加入", "加上", "再来", "加一些"]),
];
/// How many are added when no number is said.
const SOME: usize = 10;
const MOST: usize = 100;

#[derive(Debug, Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Edited {
    pub wish: Wish,
    /// The whole list, as it is left.
    pub songs: Vec<Song>,
    pub added: usize,
    pub removed: usize,
    /// What was done, in the order it was said; empty when there was nothing in it to do.
    pub did: Vec<Did>,
}

fn starts(word: &str, said: &str) -> bool {
    said.strip_suffix('*').map_or(word == said, |start| word.starts_with(start))
}

/// What is asked for, and with which words, each apart: "remove the slow ones and add jazz" is two.
fn clauses(text: &str) -> Vec<(Did, String)> {
    let written: Vec<&str> = text.split_whitespace().collect();
    let folded: Vec<String> = written.iter().map(|w| fold(w).split_whitespace().collect::<String>()).collect();
    let mut verbs: Vec<(usize, Did)> = Vec::new();
    for i in 0..folded.len() {
        let one = VERBS.iter().find(|(_, said)| {
            said.iter().any(|s| s.split(' ').enumerate().all(|(k, part)| folded.get(i + k).is_some_and(|w| starts(w, part))))
        });
        if let Some((did, _)) = one {
            // "Put only…", "leave just…": the only is what counts.
            match verbs.last_mut() {
                Some(last) if *did == Did::Only && last.0 + 1 == i => last.1 = Did::Only,
                _ => verbs.push((i, *did)),
            }
        }
    }
    if verbs.is_empty() {
        let did = UNSPACED.iter().find(|(_, said)| said.iter().any(|s| text.contains(s))).map_or(Did::Turn, |(did, _)| *did);
        return vec![(did, text.to_string())];
    }
    if verbs.len() == 1 {
        return vec![(verbs[0].1, text.to_string())];
    }
    // Where the verb goes last, what it is about is before it.
    let last = verbs.last().is_some_and(|v| v.0 + 1 == written.len());
    verbs
        .iter()
        .enumerate()
        .map(|(n, (at, did))| {
            let (from, to) = if last {
                (if n == 0 { 0 } else { verbs[n - 1].0 + 1 }, at + 1)
            } else {
                (if n == 0 { 0 } else { *at }, verbs.get(n + 1).map_or(written.len(), |v| v.0))
            };
            (*did, written[from..to].join(" "))
        })
        .collect()
}

/// A number that is neither minutes nor a decade nor beats: how many songs.
fn how_many(text: &str, wish: &Wish) -> Option<usize> {
    let said: HashSet<&str> = wish.understood.iter().flat_map(|u| u.split_whitespace()).collect();
    text.split_whitespace()
        .map(|w| w.trim_matches(|c: char| !c.is_alphanumeric()))
        .filter(|w| !said.contains(w))
        .find_map(|w| w.parse().ok().filter(|n| (1..=MOST).contains(n)))
}

/// Whose name is said whole in `text`; of the songs, only names long enough not to be a word of the sentence.
fn named(text: &str, songs: &[&Song]) -> impl Fn(&Song) -> bool + use<> {
    let text = format!(" {} ", fold(text));
    let here = move |name: &str, least: usize| {
        let name = fold(name);
        name.chars().count() >= least && !wish::is_a_word(&name) && text.contains(&format!(" {name} "))
    };
    let (mut artists, mut titles) = (HashSet::new(), HashSet::new());
    for song in songs {
        artists.extend(song.artist_names.iter().filter(|a| here(a, 3)).map(|a| fold(a)));
        if here(&song.track_name, 5) {
            titles.insert(fold(&song.track_name));
        }
    }
    // "Creep by Radiohead" is that one, not all of theirs.
    move |song| {
        let by = song.artist_names.iter().any(|a| artists.contains(&fold(a)));
        if titles.is_empty() { by } else { titles.contains(&fold(&song.track_name)) && (by || artists.is_empty()) }
    }
}

/// `list` after what `text` asks of it, with `all` to take others from. From nothing, a list of `most`.
pub fn edit(text: &str, list: &[Song], all: &[Sound], most: usize, seed: u64) -> Edited {
    if list.is_empty() {
        let made = wish::grant(text, all, most, seed);
        let added = made.songs.len();
        return Edited { did: if added > 0 { vec![Did::Add] } else { Vec::new() }, wish: made.wish, songs: made.songs, added, removed: 0 };
    }
    let mut out = Edited { songs: list.to_vec(), ..Default::default() };
    for (did, text) in clauses(text) {
        let wish = wish::read(&text, all);
        let known: Vec<&Song> = out.songs.iter().chain(all.iter().map(|s| &s.song)).collect();
        let is_named = named(&text, &known);
        let anybody = known.into_iter().any(&is_named);
        if wish.says() || anybody {
            let before: HashSet<String> = out.songs.iter().map(|s| s.track_id.clone()).collect();
            apply(did, &text, &wish, anybody.then_some(&is_named), &mut out.songs, all, seed);
            let after: HashSet<String> = out.songs.iter().map(|s| s.track_id.clone()).collect();
            out.added += after.difference(&before).count();
            out.removed += before.difference(&after).count();
            out.did.push(did);
        }
        out.wish.understood.extend(wish.understood);
        out.wish.unknown = out.wish.unknown.or(wish.unknown);
    }
    out
}

fn apply(did: Did, text: &str, wish: &Wish, named: Option<&dyn Fn(&Song) -> bool>, list: &mut Vec<Song>, all: &[Sound], seed: u64) {
    let scores = wish.scores(all);
    let places: HashMap<_, usize> = all.iter().enumerate().map(|(i, s)| (s.song.same(), i)).collect();
    // Nothing is known of a song never heard: it is neither taken out for it nor kept for it.
    let score = |song: &Song| places.get(&song.same()).map(|i| scores[*i]);
    let fresh = |list: &[Song], count: usize| -> Vec<Song> {
        let there: HashSet<_> = list.iter().map(Song::same).collect();
        let mut order: Vec<usize> = (0..all.len())
            .filter(|i| !there.contains(&all[*i].song.same()) && named.map_or(scores[*i] > 0.0, |is| is(&all[*i].song)))
            .collect();
        let worth = |i: usize| scores[i] + 0.5 * super::chance(&all[i].song.track_id, seed);
        order.sort_by(|a, b| worth(*b).total_cmp(&worth(*a)));
        order.into_iter().take(count).map(|i| all[i].song.clone()).collect()
    };
    match did {
        Did::Add => {
            let more = fresh(list, how_many(text, wish).unwrap_or(SOME));
            list.extend(more);
        }
        Did::Remove => list.retain(|s| match named {
            Some(is) => !is(s),
            // How lively a song is, is measured against the others: only the clear ones go for it.
            None => score(s).is_none_or(|x| x <= if wish.wants_energy() { 0.8 } else { 0.3 }),
        }),
        Did::Only => list.retain(|s| match named {
            Some(is) => is(s),
            None => score(s).is_some_and(|x| x > 0.0),
        }),
        Did::Turn => {
            let mut least: Vec<(f32, usize)> = list.iter().enumerate().filter_map(|(i, s)| score(s).map(|x| (x, i))).collect();
            least.sort_by(|a, b| a.0.total_cmp(&b.0));
            least.truncate(list.len().div_ceil(3));
            let better = fresh(list, least.len());
            // Each in the place of the one it comes for, and none for the worse.
            for ((old, at), new) in least.into_iter().zip(better) {
                if score(&new).is_some_and(|x| x > old) {
                    list[at] = new;
                }
            }
        }
    }
}

/// The moods and styles a song that was heard is counted in, by their names in `words.txt`, with what the service calls the same.
const KINDS: &[(&str, &str)] = &[
    ("calm", "calm"), ("lively", "energetic"), ("happy", "happy"), ("sad", "sad"), ("party", "party"), ("romantic", "romantic"), ("rock", "rock"), ("pop", "pop"),
    ("indie", "indie"), ("electronic", "electronic"), ("hiphop", "hip hop"), ("soul", "soul"), ("jazz", "jazz"), ("classical", "classical"), ("metal", "metal"),
    ("punk", "punk"), ("folk", "folk"), ("acoustic", "acoustic"), ("instrumental", "instrumental"),
];
const KINDS_SHOWN: usize = 14;

#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Kind {
    pub kind: String,
    /// What the service calls it in the language it was asked in; `None` for one the app has a word for.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    pub ids: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize)]
pub struct Kinds {
    pub kinds: Vec<Kind>,
    /// The year of the record each is on, where it is said.
    pub years: HashMap<String, u16>,
}

/// Which of the songs `ids` are of each kind, the kinds with most songs first: by what the service says of them, or
/// by what was heard where it says nothing. One that nearly all are, or nearly none, does not tell them apart.
pub fn kinds(ids: &HashSet<String>, all: &[Sound], told: &Known) -> Kinds {
    let mut found: HashMap<String, HashSet<&String>> = HashMap::new();
    for id in ids {
        for (word, _) in told.songs.get(id).iter().flat_map(|d| &d.words) {
            let kind = KINDS.iter().find(|(_, theirs)| *theirs == word.replace('-', " ")).map_or(word.as_str(), |(ours, _)| ours);
            found.entry(kind.to_string()).or_default().insert(id);
        }
    }
    let untold: Vec<&Sound> = all.iter().filter(|s| !s.guessed && told.songs.get(&s.song.track_id).is_none_or(|d| d.words.is_empty())).collect();
    for (kind, _) in KINDS {
        let Some(wish) = Wish::of(kind).filter(|_| untold.iter().any(|s| ids.contains(&s.song.track_id))) else { continue };
        let enough = if wish.wants_energy() { 1.2 } else { 0.8 };
        for (sound, score) in all.iter().zip(wish.scores(all)) {
            if score > enough && untold.iter().any(|s| std::ptr::eq(*s, sound)) {
                if let Some(id) = ids.get(&sound.song.track_id) {
                    found.entry((*kind).to_string()).or_default().insert(id);
                }
            }
        }
    }
    let least = 2.max(ids.len() / 30);
    let mut found: Vec<(String, HashSet<&String>)> = found.into_iter().filter(|(_, of)| of.len() >= least && of.len() * 100 <= ids.len() * 85).collect();
    found.sort_by(|a, b| b.1.len().cmp(&a.1.len()).then_with(|| a.0.cmp(&b.0)));
    let mut shown: Vec<(String, HashSet<&String>)> = Vec::new();
    for one in found {
        // "Rock and roll" of the same songs as "rock" is no other choice.
        let same = |other: &HashSet<&String>| one.1.intersection(other).count() * 10 > one.1.union(other).count() * 8;
        if shown.len() < KINDS_SHOWN && !shown.iter().any(|(_, other)| same(other)) {
            shown.push(one);
        }
    }
    let kinds = shown.into_iter().map(|(kind, of)| {
        let name = if KINDS.iter().any(|(ours, _)| *ours == kind) { None } else { Some(told.name(&kind).unwrap_or(&kind).to_string()) };
        Kind { kind, name, ids: of.into_iter().cloned().collect() }
    });
    let years = ids.iter().filter_map(|id| Some((id.clone(), told.songs.get(id)?.year))).filter(|(_, y)| *y > 0).collect();
    Kinds { kinds: kinds.collect(), years }
}

#[cfg(test)]
mod tests {
    use super::super::wish::tests::library;
    use super::*;
    use crate::spotify::described::Described;

    fn some(kinds: &[&str]) -> Vec<Song> {
        library().into_iter().filter(|s| kinds.contains(&&s.song.track_id[..4])).filter(|s| s.song.track_id.ends_with(['0', '1', '2', '3'])).map(|s| s.song).collect()
    }

    fn count(songs: &[Song], kind: &str) -> usize {
        songs.iter().filter(|s| s.track_id.starts_with(kind)).count()
    }

    #[test]
    fn what_is_not_wanted_goes_in_every_language() {
        for text in [
            "remove the metal", "quita el metal", "entferne Metal", "enlève le métal", "hapus yang metal", "togli il metal", "メタルを外して", "usuń metal",
            "tira o metal", "убери метал", "metal şarkıları çıkar", "去掉金属",
        ] {
            let done = edit(text, &some(&["riff", "lull"]), &library(), 40, 1);
            assert_eq!((count(&done.songs, "riff"), count(&done.songs, "lull"), done.removed), (0, 4, 4), "{text}");
            assert_eq!(done.did, [Did::Remove], "{text}");
        }
    }

    #[test]
    fn as_many_as_said_are_added_after_the_rest() {
        let done = edit("añade 3 de metal", &some(&["lull"]), &library(), 40, 1);
        assert_eq!((done.songs.len(), done.added), (7, 3));
        assert!(done.songs[4..].iter().all(|s| s.track_id.starts_with("riff")));
        // The 70 is a decade, not how many.
        assert!(edit("add more from the 70s", &some(&["lull"]), &library(), 40, 1).songs[4..].iter().all(|s| s.track_id.starts_with("road")));
    }

    #[test]
    fn two_things_said_at_once() {
        for text in ["quita el metal y añade 2 de Adele", "metali çıkar ve 2 Adele ekle"] {
            let done = edit(text, &some(&["riff", "lull"]), &library(), 40, 1);
            assert_eq!((count(&done.songs, "riff"), count(&done.songs, "tear"), count(&done.songs, "lull")), (0, 2, 4), "{text}");
            assert_eq!(done.did, [Did::Remove, Did::Add], "{text}");
        }
    }

    #[test]
    fn somebody_named_is_them_and_not_who_sounds_alike() {
        let mut all = library();
        all.push(super::super::tests::sound("slay", "Slayer", &[("metal", 100), ("loud", 90), ("fast", 60), ("heavy metal", 90)]));
        let list: Vec<Song> = all.iter().filter(|s| s.song.track_id.starts_with("riff") || s.song.track_id == "slay").map(|s| s.song.clone()).collect();
        assert_eq!(edit("quita las de Metallica", &list, &all, 40, 1).songs.iter().map(|s| s.track_id.as_str()).collect::<Vec<_>>(), ["slay"]);
    }

    #[test]
    fn without_a_verb_it_leans_that_way_and_stays_as_long() {
        let list = some(&["riff", "lull"]);
        let done = edit("más tranquilo", &list, &library(), 40, 1);
        assert_eq!(done.songs.len(), list.len());
        assert!(count(&done.songs, "riff") < 4 && count(&done.songs, "lull") >= 4, "{:?}", done.did);
        assert_eq!(edit("solo metal", &list, &library(), 40, 1).songs.len(), 4);
    }

    #[test]
    fn what_says_nothing_changes_nothing() {
        let list = some(&["riff"]);
        let done = edit("hola qué tal", &list, &library(), 40, 1);
        assert_eq!((done.songs.len(), done.did.len()), (4, 0));
    }

    #[test]
    fn a_list_knows_its_kinds() {
        let ids: HashSet<String> = some(&["riff", "lull"]).into_iter().map(|s| s.track_id).collect();
        let found = kinds(&ids, &library(), &Known::default()).kinds;
        let of = |kind: &str| found.iter().find(|k| k.kind == kind).map(|k| k.ids.iter().all(|i| i.starts_with("riff")));
        // The metal ones are just the lively ones, and are offered once.
        assert_eq!((of("lively"), of("metal"), of("calm"), of("jazz")), (Some(true), None, Some(false), None), "{found:?}");
    }

    #[test]
    fn what_the_service_says_goes_before_what_was_heard() {
        let mut told = Known::default();
        let mut say = |id: &str, words: &[&str]| {
            told.songs.insert(id.into(), Described { year: 1991, words: words.iter().map(|w| ((*w).to_string(), 80)).collect() });
        };
        say("a", &["rock", "rock and roll", "pump up", "energetic"]);
        say("b", &["rock", "rock and roll", "energetic"]);
        say("c", &["jazz", "pump up"]);
        say("d", &["jazz"]);
        let ids: HashSet<String> = ["a", "b", "c", "d", "e"].map(String::from).into();
        let found = kinds(&ids, &[], &told);
        let mut names: Vec<_> = found.kinds.iter().map(|k| (k.kind.as_str(), k.name.as_deref(), k.ids.len())).collect();
        names.sort_unstable();
        // Those of the same songs are one, and one nobody has a name for is called as it is.
        assert_eq!(names, [("jazz", None, 2), ("lively", None, 2), ("pump up", Some("pump up"), 2)]);
        assert_eq!((found.years.len(), found.years["a"]), (4, 1991));
    }
}
