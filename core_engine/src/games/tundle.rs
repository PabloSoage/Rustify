// core_engine/src/games/tundle.rs
//
// Tundle: a song a day, the same for everybody, to be named from ever longer beginnings of it.
//
// `songs.txt` is the songs in the order of their days, round again at the end. New ones only go at the
// end: anything else changes which song tomorrow's is.

use super::Dice;
use crate::env::{Env, EnvError};
use crate::metrics::Event;
use crate::metrics::stats::Zone;
use crate::search::fold;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashSet};

const SONGS: &str = include_str!("songs.txt");
const CLIPS_MS: [i64; 6] = [1_000, 2_000, 4_000, 7_000, 11_000, 16_000];
const DAY_MS: i64 = 86_400_000;
/// 26 December 2026, in days since 1970: game number 1.
const FIRST_DAY: i64 = 20_813;
const KEY: &str = "tundle";
const SUGGESTED: usize = 6;
/// How many names to choose from when the player asks for them.
const OPTIONS: usize = 8;

/// What was tried on a day, in order; `None` is a try given up for a longer clip.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Game {
    pub tries: Vec<Option<String>>,
    pub won: bool,
    /// The names to choose from were shown.
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    pub helped: bool,
}

impl Game {
    fn over(&self) -> bool {
        self.won || self.tries.len() >= CLIPS_MS.len()
    }

    fn marks(&self) -> Vec<Mark> {
        (0..CLIPS_MS.len())
            .map(|i| match self.tries.get(i) {
                None => Mark::Unused,
                Some(_) if self.won && i + 1 == self.tries.len() => Mark::Right,
                Some(None) => Mark::Skipped,
                Some(Some(_)) => Mark::Wrong,
            })
            .collect()
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum Mark {
    Unused,
    Skipped,
    Wrong,
    Right,
}

/// The games by day. As it is kept, and as it travels in the backup.
pub type Played = BTreeMap<i64, Game>;

/// All a screen shows.
#[derive(Debug, Clone, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct State {
    pub day: i64,
    pub number: i64,
    pub title: String,
    pub artist: String,
    pub tries: Vec<Option<String>>,
    pub marks: Vec<Mark>,
    pub won: bool,
    pub over: bool,
    /// How much of the song this try hears; the last one's length once it is over.
    pub clip_ms: i64,
    pub streak: usize,
    pub longest: usize,
    pub helped: bool,
    /// The song's name among others, for whoever does not know what it is called.
    pub options: Vec<String>,
    /// The result in squares, which does not tell the song.
    pub share: String,
}

fn songs() -> Vec<(&'static str, &'static str)> {
    SONGS.lines().filter_map(|l| l.trim().split_once('|')).collect()
}

fn song(day: i64) -> (&'static str, &'static str) {
    let all = songs();
    all[(day - FIRST_DAY).rem_euclid(all.len() as i64) as usize]
}

fn label((title, artist): (&str, &str)) -> String {
    format!("{title} — {artist}")
}

/// Days won in a row, up to today, or up to yesterday while today's is not finished.
fn streak(played: &Played, today: i64) -> usize {
    let last = if played.get(&today).is_some_and(Game::over) { today } else { today - 1 };
    (0..).take_while(|back| played.get(&(last - back)).is_some_and(|g| g.won)).count()
}

fn longest(played: &Played) -> usize {
    let (mut best, mut run, mut before) = (0, 0, i64::MIN);
    for (day, _) in played.iter().filter(|(_, g)| g.won) {
        run = if before.checked_add(1) == Some(*day) { run + 1 } else { 1 };
        best = best.max(run);
        before = *day;
    }
    best
}

/// `answer` and others of `names`, in an order that is always the same for a `seed`.
fn options(answer: &str, names: &[String], seed: u64) -> Vec<String> {
    let mut dice = Dice::new(seed);
    let mut left: Vec<usize> = (0..names.len()).filter(|i| names[*i] != answer).collect();
    let mut found: Vec<String> = (1..OPTIONS.min(left.len() + 1)).map(|_| names[dice.deal(&mut left)].clone()).collect();
    found.insert(dice.below(found.len() + 1), answer.to_string());
    found
}

fn state(played: &Played, day: i64) -> State {
    let game = played.get(&day).cloned().unwrap_or_default();
    let (title, artist) = song(day);
    let names: Vec<String> = songs().into_iter().map(label).collect();
    // The days follow one another; the dice want seeds that do not.
    let options = options(&label((title, artist)), &names, (day as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15));
    let (number, streak, marks) = (day - FIRST_DAY + 1, streak(played, day), game.marks());
    let result = if game.won { game.tries.len().to_string() } else { "X".into() };
    let fire = if streak > 1 { format!(" 🔥{streak}") } else { String::new() };
    let (squares, bulb) = (squares(&marks), if game.helped { " 💡" } else { "" });
    State {
        day,
        number,
        title: title.into(),
        artist: artist.into(),
        share: format!("Tundle #{number} {result}/{}{bulb}{fire}\n🔊{squares}", CLIPS_MS.len()),
        won: game.won,
        over: game.over(),
        clip_ms: CLIPS_MS[game.tries.len().min(CLIPS_MS.len() - 1)],
        tries: game.tries,
        marks,
        streak,
        longest: longest(played),
        helped: game.helped,
        options,
    }
}

fn squares(marks: &[Mark]) -> String {
    let square = |m: &Mark| match m {
        Mark::Unused => '⬜',
        Mark::Skipped => '⬛',
        Mark::Wrong => '🟥',
        Mark::Right => '🟩',
    };
    marks.iter().map(square).collect()
}

/// A game with one of the player's own songs. Nothing of it is kept: `tries` come back with each one.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Own {
    pub song: Event,
    /// What the songs it was chosen among are called, to be suggested.
    pub names: Vec<String>,
    pub options: Vec<String>,
}

fn named(song: &Event) -> String {
    label((&song.track_name, song.artist_names.first().map_or("", String::as_str)))
}

/// One of `songs` to guess, none of `heard` (track ids) while there is another; null with too few to choose among.
pub fn own(songs: Vec<Event>, heard: &[String], seed: u64) -> Option<Own> {
    let mut known = HashSet::new();
    let songs: Vec<Event> = songs.into_iter().filter(|s| !s.track_name.is_empty() && known.insert(fold(&s.track_name))).collect();
    if songs.len() < OPTIONS {
        return None;
    }
    let mut dice = Dice::new(seed);
    let new: Vec<usize> = (0..songs.len()).filter(|i| !heard.contains(&songs[*i].track_id)).collect();
    let at = if new.is_empty() { dice.below(songs.len()) } else { new[dice.below(new.len())] };
    let mut names: Vec<String> = songs.iter().map(named).collect();
    let options = options(&names[at], &names, seed);
    names.sort();
    Some(Own { song: songs[at].clone(), names, options })
}

/// How a game with `song` goes after `tries`.
pub fn own_state(song: &Event, tries: Vec<Option<String>>, helped: bool, options: Vec<String>) -> State {
    let won = tries.last().is_some_and(|t| t.as_deref() == Some(named(song).as_str()));
    let game = Game { tries, won, helped };
    let marks = game.marks();
    let result = if won { game.tries.len().to_string() } else { "X".into() };
    let bulb = if helped { " 💡" } else { "" };
    State {
        day: 0,
        number: 0,
        title: song.track_name.clone(),
        artist: song.artist_names.first().cloned().unwrap_or_default(),
        share: format!("Tundle {result}/{}{bulb}\n🔊{}", CLIPS_MS.len(), squares(&marks)),
        won,
        over: game.over(),
        clip_ms: CLIPS_MS[game.tries.len().min(CLIPS_MS.len() - 1)],
        tries: game.tries,
        marks,
        streak: 0,
        longest: 0,
        helped,
        options,
    }
}

fn answer(played: &mut Played, day: i64, guess: Option<String>, helped: bool) {
    let game = played.entry(day).or_default();
    if !game.over() {
        game.won = guess.as_deref() == Some(label(song(day)).as_str());
        game.tries.push(guess);
        game.helped |= helped;
    }
}

/// The songs matching what is being typed, by title or artist: of the days', or `among` the player's own.
pub fn suggest(typed: &str, among: Option<Vec<String>>) -> Vec<String> {
    let typed = fold(typed);
    let words: Vec<&str> = typed.split_whitespace().collect();
    if words.is_empty() {
        return Vec::new();
    }
    let mut found: Vec<String> = among.unwrap_or_else(|| songs().into_iter().map(label).collect()).into_iter().filter(|s| words.iter().all(|w| fold(s).contains(w))).collect();
    found.sort();
    found.truncate(SUGGESTED);
    found
}

/// Two devices' games: every day of either, and of a day played on both the one that got further; of two
/// finished, the better.
pub fn merge(mut a: Played, b: Played) -> Played {
    let rank = |g: &Game| (g.over(), g.won, if g.won { CLIPS_MS.len() - g.tries.len().min(CLIPS_MS.len()) } else { g.tries.len() });
    for (day, theirs) in b {
        match a.get(&day) {
            Some(ours) if rank(ours) >= rank(&theirs) => {}
            _ => {
                a.insert(day, theirs);
            }
        }
    }
    a
}

pub async fn load<E: Env>() -> Result<Played, EnvError> {
    Ok(match E::get_storage(KEY).await? {
        Some(text) => serde_json::from_str(&text).unwrap_or_default(),
        None => Played::new(),
    })
}

async fn save<E: Env>(played: &Played) -> Result<(), EnvError> {
    E::set_storage(KEY, Some(&serde_json::to_string(played)?)).await
}

fn today<E: Env>(zone: &Zone) -> i64 {
    let now = E::now_ms();
    (now + zone.offset_at(now)).div_euclid(DAY_MS)
}

pub async fn now<E: Env>(zone: &Zone) -> Result<State, EnvError> {
    Ok(state(&load::<E>().await?, today::<E>(zone)))
}

/// A try at `day`'s song, which is the one on screen though midnight may have passed.
pub async fn play<E: Env>(day: i64, guess: Option<String>, helped: bool) -> Result<State, EnvError> {
    let mut played = load::<E>().await?;
    answer(&mut played, day, guess, helped);
    save::<E>(&played).await?;
    Ok(state(&played, day))
}

/// Takes in a backup's games.
pub async fn apply<E: Env>(theirs: Played) -> Result<(), EnvError> {
    let ours = load::<E>().await?;
    save::<E>(&merge(ours, theirs)).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};

    const DAY: i64 = FIRST_DAY;

    fn won() -> Game {
        Game { tries: vec![None, Some("x".into()), Some(label(song(DAY)))], won: true, helped: false }
    }

    fn lost() -> Game {
        Game { tries: vec![None; 6], won: false, helped: false }
    }

    #[test]
    fn the_song_is_the_days_and_the_list_goes_round() {
        let all = songs();
        assert_eq!(all.len(), SONGS.lines().filter(|l| !l.trim().is_empty()).count(), "a line without its artist");
        assert_eq!(all.iter().collect::<std::collections::HashSet<_>>().len(), all.len());
        assert_eq!(song(DAY), ("Take On Me", "a-ha"));
        assert_eq!(song(DAY + all.len() as i64), song(DAY));
        assert_eq!(state(&Played::new(), DAY).number, 1);
    }

    #[test]
    fn six_tries_and_no_more() {
        let mut played = Played::new();
        for _ in 0..8 {
            answer(&mut played, DAY, None, false);
        }
        assert_eq!(played[&DAY], lost());
        let mut played = Played::new();
        answer(&mut played, DAY, Some("x".into()), false);
        assert_eq!((state(&played, DAY).over, state(&played, DAY).clip_ms), (false, 2_000));
        answer(&mut played, DAY, Some(label(song(DAY))), false);
        assert!(state(&played, DAY).won);
    }

    #[test]
    fn a_streak_waits_for_today_and_a_loss_ends_it() {
        let mut played = Played::from([(DAY, won()), (DAY + 1, won()), (DAY + 2, won())]);
        assert_eq!(streak(&played, DAY + 2), 3);
        assert_eq!(streak(&played, DAY + 3), 3, "today's is still to play");
        assert_eq!(streak(&played, DAY + 4), 0, "a day was missed");
        played.extend([(DAY + 3, lost()), (DAY + 9, won())]);
        assert_eq!((streak(&played, DAY + 3), longest(&played)), (0, 3));
    }

    #[test]
    fn what_is_shared_does_not_tell_the_song() {
        let played = Played::from([(DAY - 1, won()), (DAY, won())]);
        assert_eq!(state(&played, DAY).share, "Tundle #1 3/6 🔥2\n🔊⬛🟥🟩⬜⬜⬜");
        assert_eq!(state(&Played::from([(DAY, lost())]), DAY).share, "Tundle #1 X/6\n🔊⬛⬛⬛⬛⬛⬛");
    }

    #[test]
    fn two_devices_keep_every_day_and_the_one_that_got_further() {
        let quick = Game { tries: vec![Some(label(song(DAY)))], won: true, helped: false };
        let started = Game { tries: vec![None], won: false, helped: false };
        let a = Played::from([(DAY, started), (DAY + 1, won()), (DAY + 2, won())]);
        let b = Played::from([(DAY, lost()), (DAY + 1, quick.clone()), (DAY + 3, won())]);
        let both = Played::from([(DAY, lost()), (DAY + 1, quick), (DAY + 2, won()), (DAY + 3, won())]);
        assert_eq!(merge(a.clone(), b.clone()), both);
        assert_eq!(merge(b, a), both);
    }

    #[test]
    fn typing_finds_by_title_or_artist_without_accents() {
        assert_eq!(suggest("corazon SANZ", None), ["Corazón partío — Alejandro Sanz"]);
        assert!(suggest("  ", None).is_empty());
        assert_eq!(suggest("the", None).len(), SUGGESTED);
    }

    #[tokio::test]
    async fn a_game_is_kept_and_a_backup_adds_to_it() {
        let _guard = mock::lock_and_reset();
        play::<MockEnv>(DAY, None, false).await.unwrap();
        assert_eq!(load::<MockEnv>().await.unwrap()[&DAY].tries, [None]);
        apply::<MockEnv>(Played::from([(DAY, won())])).await.unwrap();
        assert!(play::<MockEnv>(DAY, None, false).await.unwrap().won, "a finished game takes no more tries");
    }

    fn mine(n: usize) -> Vec<Event> {
        (0..n).map(|i| Event { track_id: format!("t{i}"), track_name: format!("Song {i}"), artist_names: vec!["Band".into()], ..Event::default() }).collect()
    }

    #[test]
    fn the_names_to_choose_from_have_the_answer_and_are_the_same_all_day() {
        let mut places = HashSet::new();
        for day in DAY..DAY + 60 {
            let shown = state(&Played::new(), day).options;
            assert_eq!(shown.iter().collect::<HashSet<_>>().len(), OPTIONS);
            assert_eq!(shown, state(&Played::new(), day).options);
            places.insert(shown.iter().position(|s| *s == label(song(day))).expect("the answer"));
        }
        assert_eq!(places.len(), OPTIONS, "never always in the same place");
    }

    #[test]
    fn asking_for_the_names_is_told_when_shared() {
        let mut played = Played::new();
        answer(&mut played, DAY, None, true);
        answer(&mut played, DAY, Some(label(song(DAY))), false);
        assert_eq!(state(&played, DAY).share, "Tundle #1 2/6 💡\n🔊⬛🟩⬜⬜⬜⬜");
    }

    #[test]
    fn a_game_with_ones_own_songs_leaves_the_heard_ones_for_last() {
        assert!(own(mine(OPTIONS - 1), &[], 1).is_none());
        let heard: Vec<String> = (0..11).map(|i| format!("t{i}")).collect();
        for seed in 1..40 {
            let game = own(mine(12), &heard, seed).unwrap();
            assert_eq!(game.song.track_id, "t11");
            assert!(game.options.contains(&"Song 11 — Band".to_string()));
            assert_eq!((game.options.len(), game.names.len()), (OPTIONS, 12));
        }
        assert!(own(mine(8), &heard, 3).is_some(), "all heard: round again");
        let song = &mine(1)[0];
        let end = own_state(song, vec![None, Some("Song 0 — Band".into())], false, vec![]);
        assert_eq!((end.won, end.over, end.share.as_str()), (true, true, "Tundle 2/6\n🔊⬛🟩⬜⬜⬜⬜"));
        assert_eq!(own_state(song, vec![Some("x".into())], false, vec![]).clip_ms, 2_000);
        assert_eq!(suggest("song 1", Some(own(mine(12), &[], 1).unwrap().names)).len(), 3);
    }
}
