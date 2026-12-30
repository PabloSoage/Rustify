// core_engine/src/sounds/wish.rs
//
//! Asking for music in one's own words, with nothing but this device: "something calm to drive at night",
//! "like Radiohead but happier", "45 minutes to run, from soft to strong".
//!
//! There is no language model. `words.txt` has what people ask music for, in the app's languages, and
//! what each of those things sounds like in [`crate::feel`]'s tags; the text is searched for them, for
//! decades, beats per minute, minutes, and for the names of the artists and songs one has. Each song then
//! gets a score. What was understood is answered in the words it was said with, so that who asked sees what
//! was not.

use std::collections::HashMap;
use std::sync::OnceLock;

use serde::{Deserialize, Serialize};

use super::set::{self, Shape};
use super::{chance, Song, Sound};
use crate::feel::{Feel, TAGS};
use crate::search::fold;

/// A thing one can ask for.
struct Idea {
    name: &'static str,
    /// Not wanting it is wanting the opposite: what is not calm is lively, but what is not sad is not a party.
    opposite: bool,
    energy: Option<f32>,
    bpm: Option<(f32, f32)>,
    tags: Vec<(usize, f32)>,
    /// Each word of each way to say it; ending in `*`, only how it starts.
    said: Vec<Vec<&'static str>>,
}

fn ideas() -> &'static [Idea] {
    static IDEAS: OnceLock<Vec<Idea>> = OnceLock::new();
    IDEAS.get_or_init(|| include_str!("words.txt").lines().filter(|l| !l.starts_with('#')).filter_map(idea).collect())
}

fn idea(line: &'static str) -> Option<Idea> {
    let mut parts = line.split('|').map(str::trim);
    let (name, energy, bpm, tags, said) = (parts.next()?, parts.next()?, parts.next()?, parts.next()?, parts.next()?);
    Some(Idea {
        name,
        opposite: ["calm", "lively", "slow", "fast", "sleep"].contains(&name),
        energy: energy.parse().ok(),
        bpm: bpm.split_once('-').and_then(|(a, b)| Some((a.parse().ok()?, b.parse().ok()?))),
        tags: tags
            .split(',')
            .filter_map(|t| {
                let (tag, weight) = t.trim().rsplit_once(' ')?;
                Some((TAGS.iter().position(|x| *x == tag)?, weight.parse().ok()?))
            })
            .collect(),
        said: said.split(',').map(|s| s.split_whitespace().collect()).collect(),
    })
}

/// Written without spaces between words.
fn unspaced(word: &str) -> bool {
    word.chars().any(|c| matches!(c, '\u{3040}'..='\u{30FF}' | '\u{3400}'..='\u{9FFF}'))
}

const NOT: &[&str] = &["no", "not", "without", "sin", "nada", "nicht", "ohne", "kein", "keine", "keinen", "pas", "sans", "non", "senza", "nao", "sem", "не", "без", "less", "menos", "weniger", "moins", "meno", "меньше", "bez", "nie", "mniej", "az", "tanpa", "bukan", "tidak", "jangan", "kurang"];
/// What may stand between the no and what is not wanted.
const FILLER: &[&str] = &["too", "very", "so", "any", "muy", "tan", "de", "zu", "sehr", "trop", "tres", "troppo", "molto", "muito", "tao", "слишком", "очень", "bardzo", "zbyt", "cok", "terlalu", "sangat", "yang", "the", "la", "el"];
const LIKE: &[&str] = &["like", "como", "similar", "parecido", "parecida", "parecidas", "parecidos", "estilo", "wie", "ahnlich", "comme", "style", "come", "simile", "stile", "как", "похоже", "похожее", "стиле", "jak", "podobne", "podobnego", "stylu", "gibi", "seperti", "mirip"];
/// The likes that come after the name: "Radiohead gibi".
const LIKE_BEFORE: &[&str] = &["gibi"];
/// Between the like and the name.
const OF: &[&str] = &["to", "a", "de", "of", "the", "something", "algo", "zu", "von", "di", "da", "do", "du", "на", "dengan", "al", "lo", "las", "los"];

/// What was asked for, as it was understood.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Wish {
    /// The words that said something, as they were written.
    pub understood: Vec<String>,
    /// Somebody to sound like who is not among one's songs.
    pub unknown: Option<String>,
    pub minutes: Option<u32>,
    pub shape: Option<Shape>,
    #[serde(skip)]
    pub(crate) parts: Vec<Part>,
}

#[derive(Debug, Clone, PartialEq)]
pub(crate) enum Part {
    Idea { tags: Vec<(usize, f32)>, energy: Option<f32>, bpm: Option<(f32, f32)> },
    Like(Feel),
}

struct Word {
    folded: String,
    written: usize,
}

/// Reads `text`, with the names of `songs` to compare with.
pub fn read(text: &str, songs: &[Sound]) -> Wish {
    let written: Vec<&str> = text.split_whitespace().map(|w| w.trim_matches(|c: char| !c.is_alphanumeric())).collect();
    let words: Vec<Word> = written
        .iter()
        .enumerate()
        .flat_map(|(i, w)| fold(w).split_whitespace().map(|f| Word { folded: f.to_string(), written: i }).collect::<Vec<_>>())
        .collect();
    let whole = fold(text);
    let mut wish = Wish::default();
    // Which words have been told apart already, so that a name is not read as a mood.
    let mut taken = vec![false; words.len()];
    likeness(&mut wish, &words, &mut taken, &written, &whole, songs);
    numbers(&mut wish, &words, &mut taken, &written, &whole);

    // (where it was said, its energy) for the two ends of "from calm to strong".
    let mut energies: Vec<(usize, f32, usize)> = Vec::new();
    for idea in ideas() {
        let mut at = None;
        // The longest way of saying it that is there.
        for said in &idea.said {
            if said.len() == 1 && unspaced(said[0]) {
                if let Some(byte) = whole.find(said[0]) {
                    let after = &whole[byte + said[0].len()..];
                    let no = ["なし", "ない", "じゃない", "のない"].iter().any(|n| after.starts_with(n)) || ["不", "没有", "不要", "无"].iter().any(|n| whole[..byte].ends_with(n));
                    at = Some((byte, 1, no, said[0].to_string()));
                    break;
                }
                continue;
            }
            let found = (0..words.len()).find(|&i| {
                said.iter().enumerate().all(|(k, s)| {
                    words.get(i + k).is_some_and(|w| {
                        !taken[i + k] && s.strip_suffix('*').map_or(w.folded == *s, |start| w.folded.starts_with(start))
                    })
                })
            });
            if let Some(i) = found.filter(|_| at.as_ref().is_none_or(|(_, n, _, _)| said.len() > *n)) {
                let mut before = i;
                while before > 0 && FILLER.contains(&words[before - 1].folded.as_str()) {
                    before -= 1;
                }
                let no = before > 0 && NOT.contains(&words[before - 1].folded.as_str());
                let (from, to) = (words[i].written, words[i + said.len() - 1].written);
                at = Some((i, said.len(), no, written[from..=to].join(" ")));
            }
        }
        let Some((place, _, no, said)) = at else { continue };
        if !wish.understood.contains(&said) {
            wish.understood.push(said);
        }
        if let (Some(energy), false) = (idea.energy, no) {
            energies.push((place, energy, wish.parts.len()));
        }
        wish.parts.push(Part::Idea {
            // Unwanted, only what it is counts against: what it is not is not wanted for that.
            tags: idea.tags.iter().filter(|(_, w)| !no || *w > 0.0).map(|(t, w)| (*t, if no { -w } else { *w })).collect(),
            energy: idea.energy.filter(|_| !no || idea.opposite).map(|e| if no { 1.0 - e } else { e }),
            bpm: idea.bpm.filter(|_| !no),
        });
    }
    energies.sort_by_key(|e| e.0);
    if let (Some(first), Some(last)) = (energies.first(), energies.last()) {
        let shape = if first.1 <= 0.2 && last.1 >= 0.8 { Some(Shape::Up) } else if first.1 >= 0.8 && last.1 <= 0.2 { Some(Shape::Down) } else { None };
        if let Some(shape) = shape {
            wish.shape = Some(shape);
            // They were where it starts and where it ends, not how all of it is.
            let ends = [first.2, last.2];
            let mut i = 0;
            wish.parts.retain(|_| {
                i += 1;
                !ends.contains(&(i - 1))
            });
        }
    }
    wish
}

/// "Like so-and-so", and an artist's name anywhere.
fn likeness(wish: &mut Wish, words: &[Word], taken: &mut [bool], written: &[&str], whole: &str, songs: &[Sound]) {
    let mut artists: HashMap<String, Vec<&Feel>> = HashMap::new();
    let mut titles: HashMap<String, &Feel> = HashMap::new();
    for s in songs {
        for artist in &s.song.artist_names {
            artists.entry(fold(artist)).or_default().push(&s.feel);
        }
        titles.entry(fold(&s.song.track_name)).or_insert(&s.feel);
    }
    let like = words.iter().position(|w| LIKE.contains(&w.folded.as_str()));
    let named_before = like.is_some_and(|l| LIKE_BEFORE.contains(&words[l].folded.as_str()));
    // From the longest run of words down: "the national" before "national".
    let longest = 6.min(words.len());
    for n in (1..=longest).rev() {
        for i in 0..=words.len() - n {
            if taken[i..i + n].iter().any(|t| *t) {
                continue;
            }
            let name = words[i..i + n].iter().map(|w| w.folded.as_str()).collect::<Vec<_>>().join(" ");
            let after_like = like.is_some_and(|l| if named_before { i + n <= l } else { i > l });
            // A band called Calm, or Run: only when one asks for something like them.
            let clear = after_like || (name.chars().count() >= 5 && !ideas().iter().any(|d| d.said.iter().any(|s| s.len() == 1 && said_by(s[0], &name))));
            let feel = match artists.get(&name) {
                Some(feels) if clear => Feel::middle(feels.iter().copied()),
                _ if after_like => titles.get(&name).map(|f| (*f).clone()),
                _ => None,
            };
            if let Some(feel) = feel {
                taken[i..i + n].fill(true);
                wish.understood.push(written[words[i].written..=words[i + n - 1].written].join(" "));
                wish.parts.push(Part::Like(feel));
            }
        }
    }
    if unspaced(whole) {
        let named = artists.iter().filter(|(name, _)| unspaced(name) && name.chars().count() > 1 && whole.contains(name.as_str()));
        for (name, feels) in named {
            if let Some(feel) = Feel::middle(feels.iter().copied()) {
                wish.understood.push(name.clone());
                wish.parts.push(Part::Like(feel));
            }
        }
    }
    // Asked for like somebody, and nobody known: say who.
    if let (Some(l), true) = (like, wish.parts.is_empty()) {
        let words = if named_before { &words[..l] } else { words };
        let mut from = if named_before { 0 } else { l + 1 };
        while from < words.len() && OF.contains(&words[from].folded.as_str()) {
            from += 1;
        }
        let name = |w: &Word| written[w.written].chars().next().is_some_and(char::is_uppercase);
        let to = (from..words.len()).find(|i| !name(&words[*i])).unwrap_or(words.len());
        if to > from {
            wish.unknown = Some(written[words[from].written..=words[to - 1].written].join(" "));
            taken[from..to].fill(true);
        }
    }
}

fn said_by(said: &str, word: &str) -> bool {
    said.strip_suffix('*').map_or(said == word, |start| word.starts_with(start))
}

/// Minutes, beats a minute and decades.
fn numbers(wish: &mut Wish, words: &[Word], taken: &mut [bool], written: &[&str], whole: &str) {
    let mut minutes = 0f32;
    let starts = |w: Option<&Word>, with: &[&str]| w.is_some_and(|w| with.iter().any(|s| said_by(s, &w.folded)));
    const HOUR: &[&str] = &["h", "hour*", "hora*", "stunde*", "heure*", "ora", "ore", "час*", "godzin*", "saat*", "jam"];
    const MINUTE: &[&str] = &["m", "min", "mins", "minut*", "мин*", "dakika*", "dk", "menit"];
    let mut say = |from: usize, to: usize, taken: &mut [bool]| {
        taken[from..=to].fill(true);
        let said = written[words[from].written..=words[to].written].join(" ");
        if !wish.understood.contains(&said) {
            wish.understood.push(said);
        }
    };
    let mut parts = Vec::new();
    for i in 0..words.len() {
        let w = words[i].folded.as_str();
        let next = words.get(i + 1);
        if ["media", "half", "halbe", "mezza", "meia", "полчаса", "demi", "pol", "yarim", "setengah"].contains(&w) && (w == "полчаса" || starts(next, HOUR) || starts(words.get(i + 2), HOUR)) {
            minutes += 30.0;
            let to = if w == "полчаса" { i } else if starts(next, HOUR) { i + 1 } else { i + 2 };
            say(i, to, taken);
            continue;
        }
        if ["una", "an", "one", "eine", "une", "un", "uma", "bir", "satu"].contains(&w) && starts(next, HOUR) && !taken[i] {
            minutes += 60.0;
            say(i, i + 1, taken);
            continue;
        }
        let digits: String = w.chars().take_while(char::is_ascii_digit).collect();
        let Ok(n) = digits.parse::<f32>() else { continue };
        let rest = &w[digits.len()..];
        let unit = |units: &[&str]| if rest.is_empty() { starts(next, units) } else { units.iter().any(|u| said_by(u, rest)) };
        let to = if rest.is_empty() { (i + 1).min(words.len() - 1) } else { i };
        if unit(HOUR) {
            minutes += n * 60.0;
            say(i, to, taken);
        } else if unit(MINUTE) {
            minutes += n;
            say(i, to, taken);
        } else if unit(&["bpm", "ppm"]) && (40.0..=220.0).contains(&n) {
            parts.push(Part::Idea { tags: Vec::new(), energy: None, bpm: Some((n - 5.0, n + 5.0)) });
            say(i, to, taken);
        } else if ["", "s", "er", "ers", "е", "х", "년대", "ler", "lar", "an"].contains(&rest) {
            let decade = match digits.as_str() {
                "60" | "1960" => "60s",
                "70" | "1970" => "70s",
                "80" | "1980" => "80s",
                "90" | "1990" => "90s",
                "00" | "2000" => "00s",
                _ => continue,
            };
            let tag = TAGS.iter().position(|t| *t == decade).unwrap_or(0);
            parts.push(Part::Idea { tags: vec![(tag, 2.0)], energy: None, bpm: None });
            say(i, i, taken);
        }
    }
    // 45分, 1時間, 80年代: a number stuck to what it counts.
    if unspaced(whole) {
        let chars: Vec<char> = whole.chars().collect();
        let mut i = 0;
        while i < chars.len() {
            let n: String = chars[i..].iter().take_while(|c| c.is_ascii_digit()).collect();
            if n.is_empty() {
                i += 1;
                continue;
            }
            i += n.len();
            let after: String = chars[i..].iter().filter(|c| !c.is_whitespace()).take(2).collect();
            let n: f32 = n.parse().unwrap_or(0.0);
            if after.starts_with('分') {
                minutes += n;
            } else if after == "時間" || after == "小时" {
                minutes += n * 60.0;
            } else if after == "年代" && [60.0, 70.0, 80.0, 90.0].contains(&n) {
                let tag = TAGS.iter().position(|t| *t == format!("{n}s")).unwrap_or(0);
                parts.push(Part::Idea { tags: vec![(tag, 2.0)], energy: None, bpm: None });
            } else {
                continue;
            }
            wish.understood.push(format!("{n}{after}"));
        }
    }
    wish.parts.extend(parts);
    if minutes >= 1.0 {
        wish.minutes = Some(minutes.min(600.0) as u32);
    }
}

/// Whether `folded` is one of the words of `words.txt` with at most an ending, and so may not be somebody's name. Metallica is.
pub(super) fn is_a_word(folded: &str) -> bool {
    let length = folded.chars().count();
    ideas().iter().any(|d| d.said.iter().any(|s| s.len() == 1 && said_by(s[0], folded) && length <= s[0].chars().count() + 2))
}

/// What a song sounds like, from the words somebody else has for it: each says what it says when one asks for it.
pub(super) fn feel_of(words: &[(String, u8)]) -> Option<Feel> {
    let mut sum = [0f32; 100];
    for idea in ideas() {
        let most = words
            .iter()
            .filter(|(word, _)| {
                let word = fold(word);
                let parts: Vec<&str> = word.split_whitespace().collect();
                idea.said.iter().any(|said| !said.is_empty() && parts.windows(said.len()).any(|w| w.iter().zip(said).all(|(w, s)| said_by(s, w))))
            })
            .map(|(_, weight)| f32::from(*weight) / 100.0)
            .fold(0.0, f32::max);
        idea.tags.iter().for_each(|(tag, weight)| sum[*tag] += most * weight);
    }
    // The strongest is two or three spreads over what is usual. What is not said, it is rather not.
    let feel = sum.map(|x| if x == 0.0 { -24 } else { (x * 48.0).clamp(-96.0, 96.0) as i8 });
    feel.iter().any(|x| *x != -24).then_some(Feel(feel))
}

impl Wish {
    /// The one thing called `name` in `words.txt`.
    pub(super) fn of(name: &str) -> Option<Wish> {
        let idea = ideas().iter().find(|i| i.name == name)?;
        Some(Wish { parts: vec![Part::Idea { tags: idea.tags.clone(), energy: idea.energy, bpm: idea.bpm }], ..Default::default() })
    }

    pub(super) fn wants_energy(&self) -> bool {
        self.parts.iter().any(|p| matches!(p, Part::Idea { energy: Some(_), .. }))
    }

    /// Whether it says anything about how the music is.
    pub fn says(&self) -> bool {
        !self.parts.is_empty()
    }

    /// How well each song is what was asked; over 0, it is rather yes. All 0 when nothing was said.
    pub(super) fn scores(&self, songs: &[Sound]) -> Vec<f32> {
        let mut order: Vec<usize> = (0..songs.len()).collect();
        order.sort_by(|a, b| songs[*a].feel.energy().total_cmp(&songs[*b].feel.energy()));
        let mut place = vec![0.5f32; songs.len()];
        order.iter().enumerate().for_each(|(i, s)| place[*s] = i as f32 / (songs.len().max(2) - 1) as f32);
        // How lively it is: between what each word says, since the calm of the night and the drive both count.
        let wanted: Vec<f32> = self.parts.iter().filter_map(|p| if let Part::Idea { energy, .. } = p { *energy } else { None }).collect();
        let energy = (!wanted.is_empty()).then(|| wanted.iter().sum::<f32>() / wanted.len() as f32);
        songs
            .iter()
            .zip(place)
            .map(|(s, place)| {
                let mut score = 0.0;
                for part in &self.parts {
                    match part {
                        Part::Like(feel) => score += 3.0 * s.feel.like(feel) - 0.6,
                        Part::Idea { tags, bpm, .. } => {
                            let whole: f32 = tags.iter().map(|t| t.1.abs()).sum();
                            if whole > 0.0 {
                                let sum: f32 = tags.iter().map(|(t, w)| (f32::from(s.feel.0[*t]) / 32.0).clamp(-2.0, 3.0) * w).sum();
                                score += 1.6 * sum / whole;
                            }
                            if let (Some((low, high)), Some(bpm)) = (bpm, s.bpm) {
                                let fits = [1.0, 2.0, 0.5].iter().any(|f| (*low..=*high).contains(&(bpm * f)));
                                score += if fits { 0.5 } else { -0.8 };
                            }
                        }
                    }
                }
                if let Some(want) = energy {
                    score += 1.0 - 3.0 * (place - want).abs();
                }
                if s.guessed {
                    score -= 0.2;
                }
                score
            })
            .collect()
    }
}

/// What is answered to a wish.
#[derive(Debug, Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Granted {
    pub wish: Wish,
    pub songs: Vec<Song>,
}

/// The songs asked for, in an order that flows: `most` of them, or as many as the minutes said.
/// `seed` makes it another selection when asked again.
pub fn grant(text: &str, songs: &[Sound], most: usize, seed: u64) -> Granted {
    let wish = read(text, songs);
    if !wish.says() && wish.minutes.is_none() && wish.shape.is_none() {
        return Granted { wish, songs: Vec::new() };
    }
    let scores = wish.scores(songs);
    let mut order: Vec<usize> = (0..songs.len()).filter(|i| !wish.says() || scores[*i] > 0.0).collect();
    order.sort_by(|a, b| scores[*b].total_cmp(&scores[*a]));
    if let Some(minutes) = wish.minutes {
        // Three times the music needed, for the order to have where to choose from.
        order.truncate((minutes as usize).max(40));
        let pool: Vec<Sound> = order.iter().map(|i| songs[*i].clone()).collect();
        let fit: Vec<f32> = (0..pool.len()).map(|i| 1.0 - i as f32 / pool.len().max(1) as f32).collect();
        let picked = set::plan(&pool, &fit, minutes, wish.shape.unwrap_or(Shape::Steady), None, seed);
        return Granted { songs: picked.into_iter().map(|i| pool[i].song.clone()).collect(), wish };
    }
    // Of twice as many as asked, some or others; the better ones more easily.
    let mut pool: Vec<(f32, usize)> =
        order.iter().take(most * 2).enumerate().map(|(i, s)| (i as f32 / (most * 2) as f32 + chance(&songs[*s].song.track_id, seed), *s)).collect();
    pool.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut by_artist: HashMap<String, usize> = HashMap::new();
    let limit = (most / 8).max(2);
    let (mut picked, mut rest) = (Vec::new(), Vec::new());
    for (_, i) in pool {
        let n = by_artist.entry(songs[i].song.artist()).or_default();
        *n += 1;
        if *n <= limit { picked.push(i) } else { rest.push(i) }
    }
    picked.extend(rest);
    picked.truncate(most);
    if wish.shape.is_some() {
        picked.sort_by(|a, b| songs[*a].feel.energy().total_cmp(&songs[*b].feel.energy()));
        if wish.shape == Some(Shape::Down) {
            picked.reverse();
        }
    } else {
        // From the one that is most what was asked, each next one the best that follows.
        let mut left = picked;
        let mut flowing: Vec<usize> = Vec::with_capacity(left.len());
        while !left.is_empty() {
            let score = |i: usize| match flowing.last() {
                None => scores[i],
                Some(last) => {
                    let same = if songs[*last].song.artist() == songs[i].song.artist() { 0.6 } else { 0.0 };
                    songs[*last].followed_by(&songs[i]) + 0.5 * songs[*last].feel.like(&songs[i].feel) - same
                }
            };
            let best = (0..left.len()).max_by(|a, b| score(left[*a]).total_cmp(&score(left[*b]))).unwrap_or(0);
            flowing.push(left.remove(best));
        }
        picked = flowing;
    }
    Granted { songs: picked.into_iter().map(|i| songs[i].song.clone()).collect(), wish }
}

#[cfg(test)]
pub(super) mod tests {
    use super::super::tests::sound;
    use super::*;

    pub fn library() -> Vec<Sound> {
        type Kind = (&'static str, &'static str, &'static [(&'static str, i8)]);
        let kinds: [Kind; 6] = [
            ("lull", "Nils Frahm", &[("ambient", 80), ("quiet", 80), ("soft", 70), ("slow", 60), ("piano", 70), ("mellow", 60), ("chillout", 50), ("drums", -70), ("no vocals", 60), ("instrumental", 60)]),
            ("rave", "The Prodigy", &[("techno", 90), ("dance", 70), ("loud", 70), ("fast", 70), ("party", 60), ("soft", -60), ("quiet", -60), ("electronic", 80)]),
            ("riff", "Metallica", &[("metal", 100), ("loud", 90), ("fast", 60), ("heavy metal", 90), ("soft", -80), ("quiet", -70), ("rock", 50)]),
            ("road", "Fleetwood Mac", &[("classic rock", 80), ("rock", 60), ("70s", 80), ("guitar", 30)]),
            ("trip", "Morcheeba", &[("chillout", 90), ("electronic", 60), ("mellow", 60), ("female vocalists", 80), ("soft", 20)]),
            ("tear", "Adele", &[("sad", 70), ("soul", 70), ("female vocalists", 90), ("piano", 50), ("beautiful", 50), ("slow", 50), ("happy", -40)]),
        ];
        kinds.iter().flat_map(|(id, artist, tags)| (0..10).map(move |i| sound(&format!("{id}{i}"), artist, tags))).collect()
    }

    /// The kind most of the ten songs answered are of.
    fn asked(text: &str) -> String {
        let songs = library();
        let got = grant(text, &songs, 8, 1);
        let mut kinds: HashMap<String, usize> = HashMap::new();
        got.songs.iter().for_each(|s| *kinds.entry(s.track_id[..4].to_string()).or_default() += 1);
        kinds.into_iter().max_by_key(|k| k.1).map(|k| k.0).unwrap_or_default()
    }

    #[test]
    fn the_words_file_reads_whole() {
        let lines = include_str!("words.txt").lines().filter(|l| !l.starts_with('#')).count();
        assert_eq!(ideas().len(), lines);
        for (line, idea) in include_str!("words.txt").lines().filter(|l| !l.starts_with('#')).zip(ideas()) {
            let tags = line.split('|').nth(3).unwrap();
            assert_eq!(idea.tags.len(), tags.split(',').count(), "a tag nobody has: {tags}");
            for said in idea.said.iter().flatten() {
                let bare = said.trim_end_matches('*');
                assert!(bare == "r&b" || bare.contains('ñ') || fold(bare) == bare || unspaced(bare), "{said} is not folded: {}", fold(bare));
            }
        }
    }

    #[test]
    fn the_same_thing_is_asked_in_every_language() {
        for text in [
            "something quiet to sleep", "algo tranquilo para dormir", "etwas Ruhiges zum Einschlafen", "quelque chose de calme pour dormir",
            "qualcosa di calmo per dormire", "algo calmo para dormir", "что-нибудь спокойное, чтобы засыпать", "眠る前の静かな音楽", "适合睡觉的安静音乐",
            "coś spokojnego do snu", "uyumak için sakin bir şey", "sesuatu yang tenang untuk tidur",
        ] {
            assert_eq!(asked(text), "lull", "{text}");
        }
        for text in ["metal", "Heavy Metal bitte", "métal", "un po' di metal", "метал", "メタル", "来点金属", "metalowe"] {
            assert_eq!(asked(text), "riff", "{text}");
        }
        for text in ["música para correr", "running music", "zum Laufen", "pour courir", "ランニング", "跑步", "do biegania", "koşu için", "untuk lari"] {
            assert_eq!(asked(text), "rave", "{text}");
        }
    }

    #[test]
    fn the_owners_own_example() {
        let songs = library();
        let got = grant("algo tranquilo para conducir de noche", &songs, 8, 1);
        assert_eq!(got.wish.understood, ["tranquilo", "noche", "conducir"]);
        let calm = got.songs.iter().filter(|s| ["trip", "lull", "road"].contains(&&s.track_id[..4])).count();
        assert!(calm >= 7, "{:?}", got.songs.iter().map(|s| &s.track_id).collect::<Vec<_>>());
        assert!(got.songs.iter().any(|s| s.track_id.starts_with("trip")));
    }

    #[test]
    fn a_no_turns_it_round() {
        assert_eq!(asked("mujer pero no triste"), "trip");
        assert_eq!(asked("voz de mujer triste"), "tear");
        assert_eq!(asked("sin voz"), "lull");
        assert_eq!(asked("electronic without vocals, not loud"), "lull");
    }

    #[test]
    fn like_somebody() {
        assert_eq!(asked("algo como Metallica"), "riff");
        for text in ["coś jak Metallica", "Metallica gibi", "seperti Metallica"] {
            assert_eq!(asked(text), "riff", "{text}");
        }
        assert_eq!(read("Sigur Rós gibi", &library()).unknown.as_deref(), Some("Sigur Rós"));
        assert_eq!(asked("música de morcheeba"), "trip");
        assert_eq!(asked("like Song tear3"), "tear");
        let wish = read("algo como Sigur Rós", &library());
        assert_eq!((wish.unknown.as_deref(), wish.says()), (Some("Sigur Rós"), false));
        // Said to be like someone, whose name is also a word.
        let mut songs = library();
        songs.push(sound("run1", "Run", &[("folk", 90)]));
        assert!(matches!(read("like Run", &songs).parts[..], [Part::Like(_)]));
        assert!(matches!(read("to run", &songs).parts[..], [Part::Idea { .. }]));
    }

    #[test]
    fn how_long_how_fast_and_from_when() {
        let wish = |text: &str| read(text, &[]);
        for (text, minutes) in [
            ("45 minutos", 45), ("45min", 45), ("1 hora", 60), ("una hora y media hora", 90), ("half an hour of jazz", 30), ("2h", 120),
            ("30 Minuten", 30), ("полчаса", 30), ("1時間", 60), ("45分", 45), ("90 分钟", 90), ("1 hour 15 min", 75),
        ] {
            assert_eq!(wish(text).minutes, Some(minutes), "{text}");
        }
        assert_eq!(wish("de suave a fuerte").shape, Some(Shape::Up));
        assert_eq!(wish("from loud to calm").shape, Some(Shape::Down));
        assert_eq!(wish("de suave a fuerte").parts.len(), 0);
        for text in ["los 80", "80s", "années 80", "80er", "80年代", "ochentera", "1980s"] {
            assert!(wish(text).says(), "{text}");
            assert_eq!(wish(text).minutes, None);
        }
        assert_eq!(wish("120 bpm").parts, [Part::Idea { tags: vec![], energy: None, bpm: Some((115.0, 125.0)) }]);
        assert!(!wish("pon algo").says() && !wish("").says());
    }

    #[test]
    fn a_wish_with_minutes_is_a_session() {
        let songs = library();
        let got = grant("45 minutos de suave a fuerte", &songs, 30, 1);
        assert_eq!((got.wish.minutes, got.wish.shape), (Some(45), Some(Shape::Up)));
        let ms: i64 = got.songs.iter().map(|s| s.duration_ms - 8_000).sum();
        assert!((ms - 45 * 60_000).abs() < 100_000, "{ms}");
        assert!(got.songs[0].track_id.starts_with("lull"), "{}", got.songs[0].track_id);
        assert!(grant("pon algo", &songs, 30, 1).songs.is_empty());
        let (a, b) = (grant("rock", &songs, 5, 1), grant("rock", &songs, 5, 2));
        assert_ne!(a.songs, b.songs);
    }
}
