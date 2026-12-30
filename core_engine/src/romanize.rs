// core_engine/src/romanize.rs
//
// Lyrics in letters their listener can read: Japanese, Chinese, Korean, Cyrillic and Greek written in
// the Latin alphabet, line by line, next to the original and never instead of it.
//
// - **Japanese** needs to know how each kanji is read, which depends on the word: `kakasi`, a
//   dictionary of 1.4 MB matched longest first. The particles は, へ and を are written as they are
//   said (wa, e, o), which is what a romanised lyric sheet does.
// - **Chinese** is pinyin with tones, one reading per character (`pinyin`). A character with several
//   gets its most common one, so an uncommon reading comes out wrong; saying which is which needs a
//   segmenter and a dictionary several times the size.
// - **Korean** is computed: a syllable is a number, and the sound changes where two of them meet
//   (liaison, nasalisation, ㄹ, ㅎ) are rules. Revised Romanization, by pronunciation.
// - **Cyrillic and Greek** are tables.
//
// The script is decided for the whole song, not per line: a line of kanji alone in a Japanese song is
// Japanese, and the same line in a Chinese one is not.

use pinyin::ToPinyin;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Script {
    Japanese,
    Chinese,
}

fn is_kana(c: char) -> bool {
    matches!(c as u32, 0x3041..=0x3096 | 0x30a1..=0x30fa | 0xff66..=0xff9d)
}

fn is_han(c: char) -> bool {
    matches!(c as u32, 0x3400..=0x4dbf | 0x4e00..=0x9fff | 0xf900..=0xfaff | 0x20000..=0x2fa1f) || c == '々'
}

fn is_hangul(c: char) -> bool {
    matches!(c as u32, 0xac00..=0xd7a3)
}

/// Each line romanised, or `None` where there is nothing to romanise (already Latin, or a script this
/// does not know).
pub fn lines(lines: &[String]) -> Vec<Option<String>> {
    let script = script(lines);
    lines.iter().map(|l| line(l, script)).collect()
}

fn script(lines: &[String]) -> Script {
    let (kana, han) = lines.iter().flat_map(|l| l.chars()).fold((0usize, 0usize), |(k, h), c| {
        (k + usize::from(is_kana(c)), h + usize::from(is_han(c)))
    });
    // A Chinese lyric may quote a の; a Japanese one is mostly kana between its kanji.
    if kana > 0 && kana * 10 >= han { Script::Japanese } else { Script::Chinese }
}

fn line(text: &str, script: Script) -> Option<String> {
    let mut out = text.to_string();
    if out.chars().any(|c| is_han(c) || is_kana(c)) {
        out = match script {
            Script::Japanese => japanese(&out),
            Script::Chinese => chinese(&out),
        };
    }
    if out.chars().any(is_hangul) {
        out = korean(&out);
    }
    out = letters(&out);
    let out = out.split_whitespace().collect::<Vec<_>>().join(" ");
    (!out.is_empty() && out != text.split_whitespace().collect::<Vec<_>>().join(" ")).then_some(out)
}

fn is_hiragana(c: char) -> bool {
    matches!(c as u32, 0x3041..=0x3096)
}

/// What a verb or an adjective ends in after its kanji: it belongs to the word.
const ENDINGS: &[&str] = &[
    "る", "く", "す", "む", "ぶ", "ぐ", "ぬ", "つ", "う", "い", "き", "り", "し", "み", "え", "け", "せ", "て", "め", "れ", "った", "って",
    "んだ", "んで", "いた", "いて", "いで", "いだ", "した", "して", "た", "れた", "れて", "れる", "える", "ける", "げる", "せる", "てる", "める", "べる", "ねる",
    "えた", "えて", "けた", "けて", "めた", "めて", "べた", "べて", "ちた", "ちて", "きた", "きて", "しい", "しく", "かった", "ない", "なかった", "たい", "ます",
    "ました", "ません", "がる", "まる", "わる", "こう", "そう", "ろう", "おう",
    "えない", "けない", "れない", "わない", "らない", "かない", "さない", "めない", "べない", "せない", "わらない", "まらない", "がらない", "えなくて", "れなくて",
    "してる", "ら", "そうに", "れそう",
];
/// Words lyrics write in kana, particles included. は and へ among them are read wa and e.
const WORDS: &[&str] = &[
    "は", "が", "の", "に", "を", "と", "も", "で", "へ", "や", "か", "ね", "よ", "さ", "な", "には", "では", "とは", "にも", "でも", "とも", "のに",
    "ので", "から", "まで", "だけ", "さえ", "しか", "など", "ほど", "より", "ばかり", "ように", "ような", "けど", "けれど", "なら", "ながら", "たり", "って",
    "だ", "だった", "です", "でした", "だろう", "でしょう", "じゃ", "じゃない", "こと", "もの", "ところ", "とき", "まま", "ため", "はず", "わけ",
    "きっと", "ずっと", "もっと", "やっと", "そっと", "ちょっと", "もう", "まだ", "また", "ただ", "いつ", "いつか", "いつも", "いつだって", "どうして", "どう", "こう",
    "そう", "なぜ", "だから", "だって", "それ", "これ", "あれ", "どれ", "それでも", "その", "この", "あの", "どの", "そんな", "こんな", "あんな", "どんな", "ここ", "そこ",
    "あそこ", "どこ", "どこか", "あなた", "わたし", "ぼく", "きみ", "みんな", "する", "した", "して", "しよう", "したい", "いる", "いた", "いて", "いない", "いよう", "いたい",
    "いく", "いこう", "いった", "くる", "きた", "くれた", "くれる", "くれて", "ある", "あった", "ない", "なる", "なった", "なって", "なれない", "なれる", "なりたい", "ならない",
    "みたい", "みたいに", "みたいな", "しまう", "しまった", "しまいたくて", "ゆく", "すべて", "ほら", "さよなら", "ありがとう", "ごめん", "どんなに", "よう", "たい",
];

/// Splits a run of kana into words, the cheapest way: known words cost little and what is not known, more
/// the longer it is. Returns what belongs to the kanji before it (`after_kanji`) and the words that follow.
fn split_kana(run: &str, after_kanji: bool) -> (String, Vec<String>) {
    let chars: Vec<char> = run.chars().collect();
    let n = chars.len();
    // The cost of getting to each place, and where from; `true` when that piece is the kanji's own.
    let mut best: Vec<Option<(u32, usize, bool)>> = vec![None; n + 1];
    best[0] = Some((0, 0, false));
    for from in 0..n {
        let Some((cost, _, _)) = best[from] else { continue };
        for to in from + 1..=n {
            let piece: String = chars[from..to].iter().collect();
            let len = (to - from) as u32;
            // っ and ん and the small kana never start a word.
            let cannot_start = matches!(chars[from], 'っ' | 'ん' | 'ゃ' | 'ゅ' | 'ょ' | 'ぁ' | 'ぃ' | 'ぅ' | 'ぇ' | 'ぉ');
            let mut offer = |price: u32, own: bool| {
                if best[to].is_none_or(|(c, _, _)| cost + price < c) {
                    best[to] = Some((cost + price, from, own));
                }
            };
            if WORDS.contains(&piece.as_str()) {
                // ない is more often the end of the word before than a word.
                let price = match piece.as_str() {
                    "ない" => 16,
                    // They close a phrase, and begin many words.
                    "さ" | "か" | "ね" | "よ" | "な" | "や" if to < n => 12,
                    _ => 4,
                };
                offer(price, false);
            }
            if from == 0 && after_kanji {
                offer(if ENDINGS.contains(&piece.as_str()) { 3 } else { 11 + 5 * len }, true);
            }
            offer(20 + 5 * len + if cannot_start { 40 } else { 0 }, false);
        }
    }
    let mut own = String::new();
    let mut words = Vec::new();
    let mut to = n;
    while to > 0 {
        let Some((_, from, mine)) = best[to] else { break };
        let piece: String = chars[from..to].iter().collect();
        if mine { own = piece } else { words.push(piece) }
        to = from;
    }
    words.reverse();
    (own, words)
}

const KANA: &[(&str, &str)] = &[
    ("きゃ", "kya"), ("きゅ", "kyu"), ("きょ", "kyo"), ("しゃ", "sha"), ("しゅ", "shu"), ("しょ", "sho"), ("ちゃ", "cha"), ("ちゅ", "chu"),
    ("ちょ", "cho"), ("にゃ", "nya"), ("にゅ", "nyu"), ("にょ", "nyo"), ("ひゃ", "hya"), ("ひゅ", "hyu"), ("ひょ", "hyo"), ("みゃ", "mya"),
    ("みゅ", "myu"), ("みょ", "myo"), ("りゃ", "rya"), ("りゅ", "ryu"), ("りょ", "ryo"), ("ぎゃ", "gya"), ("ぎゅ", "gyu"), ("ぎょ", "gyo"),
    ("じゃ", "ja"), ("じゅ", "ju"), ("じょ", "jo"), ("びゃ", "bya"), ("びゅ", "byu"), ("びょ", "byo"), ("ぴゃ", "pya"), ("ぴゅ", "pyu"),
    ("ぴょ", "pyo"), ("あ", "a"), ("い", "i"), ("う", "u"), ("え", "e"), ("お", "o"), ("か", "ka"), ("き", "ki"), ("く", "ku"), ("け", "ke"),
    ("こ", "ko"), ("さ", "sa"), ("し", "shi"), ("す", "su"), ("せ", "se"), ("そ", "so"), ("た", "ta"), ("ち", "chi"), ("つ", "tsu"),
    ("て", "te"), ("と", "to"), ("な", "na"), ("に", "ni"), ("ぬ", "nu"), ("ね", "ne"), ("の", "no"), ("は", "ha"), ("ひ", "hi"),
    ("ふ", "fu"), ("へ", "he"), ("ほ", "ho"), ("ま", "ma"), ("み", "mi"), ("む", "mu"), ("め", "me"), ("も", "mo"), ("や", "ya"),
    ("ゆ", "yu"), ("よ", "yo"), ("ら", "ra"), ("り", "ri"), ("る", "ru"), ("れ", "re"), ("ろ", "ro"), ("わ", "wa"), ("ゐ", "i"),
    ("ゑ", "e"), ("を", "o"), ("ん", "n"), ("が", "ga"), ("ぎ", "gi"), ("ぐ", "gu"), ("げ", "ge"), ("ご", "go"), ("ざ", "za"),
    ("じ", "ji"), ("ず", "zu"), ("ぜ", "ze"), ("ぞ", "zo"), ("だ", "da"), ("ぢ", "ji"), ("づ", "zu"), ("で", "de"), ("ど", "do"),
    ("ば", "ba"), ("び", "bi"), ("ぶ", "bu"), ("べ", "be"), ("ぼ", "bo"), ("ぱ", "pa"), ("ぴ", "pi"), ("ぷ", "pu"), ("ぺ", "pe"),
    ("ぽ", "po"), ("ゔ", "vu"), ("ぁ", "a"), ("ぃ", "i"), ("ぅ", "u"), ("ぇ", "e"), ("ぉ", "o"), ("ゃ", "ya"), ("ゅ", "yu"), ("ょ", "yo"),
];

/// Hiragana in Hepburn. っ doubles the consonant after it, wherever the word before was cut.
fn hepburn(kana: &str) -> String {
    let mut out = String::with_capacity(kana.len());
    let mut rest = kana;
    let mut double = false;
    while let Some(c) = rest.chars().next() {
        if c == 'っ' {
            double = true;
            rest = &rest[c.len_utf8()..];
            continue;
        }
        let (taken, latin) = match KANA.iter().find(|(k, _)| rest.starts_with(k)) {
            Some((k, latin)) => (k.len(), (*latin).to_string()),
            None => (c.len_utf8(), c.to_string()),
        };
        if double {
            match latin.chars().next() {
                Some('c') => out.push('t'),
                Some(first) if first.is_ascii_alphabetic() && !matches!(first, 'a' | 'i' | 'u' | 'e' | 'o') => out.push(first),
                _ => {}
            }
        }
        double = false;
        out.push_str(&latin);
        rest = &rest[taken..];
    }
    out
}

/// Words on their own that lyrics read otherwise than the dictionary's first choice: (kanji, what the
/// kana after it starts with, reading).
const READINGS: &[(&str, &str, &str)] = &[
    ("君", "", "きみ"), ("日", "", "ひ"), ("今日", "", "きょう"), ("愛", "し", "あい"), ("愛", "さ", "あい"), ("温", "もり", "ぬく"), ("人", "", "ひと"),
];

/// What 「 and the like become; it has no space after it.
const OPEN: &str = "“";

/// A line as its kanji (and katakana, and anything else) each with the kana after it: the readings are the
/// dictionary's, and where one word ends is worked out here, because it gives all the kana after a kanji
/// as one word and turns 奪った into "ubatsuta".
/// Kanji at `at`, `len` long (in UTF-16 units, as the interface counts), and how they are said, in hiragana.
#[derive(Debug, PartialEq, serde::Serialize)]
pub struct Said {
    pub at: usize,
    pub len: usize,
    pub say: String,
}

/// Furigana: what each run of kanji of each line says. Empty for every line of a song that is not Japanese.
pub fn readings(lines: &[String]) -> Vec<Vec<Said>> {
    let japanese = script(lines) == Script::Japanese;
    let of = |line: &String| {
        let mut at = 0;
        let mut out = Vec::new();
        for (head, tail) in pieces(line) {
            let len = head.encode_utf16().count();
            if head.chars().last().is_some_and(is_han) {
                let say: String = reading(&head, &tail).split_whitespace().collect();
                // A kanji the dictionary does not have comes back as it went.
                if !say.is_empty() && !say.chars().any(is_han) {
                    out.push(Said { at, len, say });
                }
            }
            at += len + tail.encode_utf16().count();
        }
        out
    };
    lines.iter().map(|l| if japanese { of(l) } else { Vec::new() }).collect()
}

/// A line in heads (a run of kanji, or of anything else that is not hiragana) with the hiragana after each.
fn pieces(text: &str) -> Vec<(String, String)> {
    let mut pieces: Vec<(String, String)> = Vec::new();
    for c in text.chars() {
        let new = match pieces.last() {
            None => true,
            Some((head, tail)) => {
                !is_hiragana(c) && (!tail.is_empty() || head.chars().last().is_some_and(|l| is_han(l) != is_han(c)))
            }
        };
        if new {
            pieces.push(Default::default());
        }
        if let Some((head, tail)) = pieces.last_mut() {
            if is_hiragana(c) { tail.push(c) } else { head.push(c) }
        }
    }
    pieces
}

/// How the kanji of `head` are said with that `tail` after them, which is not in the answer.
fn reading(head: &str, tail: &str) -> String {
    // 山田君 is one head, さくら君 is not: only a name can come right before.
    let known = READINGS.iter().find(|(k, next, _)| *k == head && tail.starts_with(next)).map(|r| r.2.to_string());
    known.unwrap_or_else(|| {
        let read = kakasi::convert(format!("{head}{tail}")).hiragana;
        let (mut left, mut end) = (tail.chars().count(), read.len());
        for (at, c) in read.char_indices().rev() {
            if left == 0 {
                break;
            }
            end = at;
            left -= usize::from(c != ' ');
        }
        read[..end].trim().to_string()
    })
}

fn japanese(text: &str) -> String {
    let pieces = pieces(text);
    let mut out: Vec<String> = Vec::new();
    for (i, (head, tail)) in pieces.iter().enumerate() {
        let kanji = head.chars().last().is_some_and(is_han);
        let (own, words) = split_kana(tail, kanji);
        if kanji {
            let reading = reading(head, tail);
            // Counted with the kanji before it: 一 + 人 and the like come in one head already.
            let mut read: Vec<String> = reading.split(' ').map(str::to_string).collect();
            if let Some(last) = read.last_mut() {
                last.push_str(&own);
            }
            out.extend(read.iter().map(|w| hepburn(w)));
        } else if !head.is_empty() {
            let quoted = head.ends_with(['「', '『', '（', '“']);
            let latin = if quoted && head.chars().count() == 1 { OPEN.to_string() } else { kakasi::convert(head).romaji.replace('"', "”") };
            // Punctuation closes on the word before it.
            match out.last_mut() {
                Some(last) if i > 0 && latin.trim().chars().all(|c| !c.is_alphanumeric()) && latin != OPEN => {
                    last.push_str(latin.trim_end());
                }
                _ => out.push(latin),
            }
        }
        out.extend(words.iter().map(|w| match w.as_str() {
            "は" => "wa".into(),
            "へ" => "e".into(),
            "には" => "ni wa".into(),
            "では" => "de wa".into(),
            "とは" => "to wa".into(),
            w => hepburn(w),
        }));
    }
    // A bracket or a quote opens on the word after it.
    let mut line = String::new();
    let mut open = true;
    for word in out.iter().map(|w| w.trim()).filter(|w| !w.is_empty()) {
        if !open {
            line.push(' ');
        }
        line.push_str(word);
        open = word == OPEN;
    }
    line
}

fn chinese(text: &str) -> String {
    let mut out = String::with_capacity(text.len() * 2);
    let mut after_syllable = false;
    for c in text.chars() {
        match c.to_pinyin() {
            Some(p) => {
                if out.chars().last().is_some_and(|l| !l.is_whitespace() && !matches!(l, '(' | '“' | '"' | '‘')) {
                    out.push(' ');
                }
                out.push_str(p.with_tone());
                after_syllable = true;
            }
            None => {
                let c = match c {
                    '，' | '、' => ',',
                    '。' => '.',
                    '！' => '!',
                    '？' => '?',
                    '：' => ':',
                    '；' => ';',
                    '（' => '(',
                    '）' => ')',
                    '\u{3000}' => ' ',
                    c => c,
                };
                if after_syllable && (c.is_alphanumeric() || c == '(') {
                    out.push(' ');
                }
                out.push(c);
                after_syllable = false;
            }
        }
    }
    out
}

const INITIALS: [&str; 19] =
    ["g", "kk", "n", "d", "tt", "r", "m", "b", "pp", "s", "ss", "", "j", "jj", "ch", "k", "t", "p", "h"];
const VOWELS: [&str; 21] = [
    "a", "ae", "ya", "yae", "eo", "e", "yeo", "ye", "o", "wa", "wae", "oe", "yo", "u", "wo", "we", "wi", "yu", "eu",
    "ui", "i",
];
/// What a final consonant sounds like when nothing after it changes it.
const CODAS: [&str; 28] = [
    "", "k", "k", "k", "n", "n", "n", "t", "l", "k", "m", "l", "l", "l", "p", "l", "m", "p", "p", "t", "t", "ng", "t",
    "t", "k", "t", "p", "t",
];
/// Before a syllable that starts with a vowel: what stays, and what moves on to it.
const LIAISON: [(&str, &str); 28] = [
    ("", ""), ("", "g"), ("", "kk"), ("k", "s"), ("", "n"), ("n", "j"), ("", "n"), ("", "d"), ("", "r"), ("l", "g"),
    ("l", "m"), ("l", "b"), ("l", "s"), ("l", "t"), ("l", "p"), ("", "r"), ("", "m"), ("", "b"), ("p", "s"), ("", "s"),
    ("", "ss"), ("ng", ""), ("", "j"), ("", "ch"), ("", "k"), ("", "t"), ("", "p"), ("", ""),
];

const G: usize = 0;
const N: usize = 2;
const D: usize = 3;
const R: usize = 5;
const M: usize = 6;
const S: usize = 9;
const SILENT: usize = 11;
const J: usize = 12;
const H: usize = 18;
const VOWEL_I: usize = 20;

/// The final `coda` and the initial `next` (before `vowel`) as they sound together.
fn meet(coda: usize, next: usize, vowel: usize) -> (&'static str, &'static str) {
    let sound = CODAS[coda];
    let (first, second) = (sound, INITIALS[next]);
    if next == SILENT {
        return match coda {
            7 if vowel == VOWEL_I => ("", "j"),
            25 if vowel == VOWEL_I => ("", "ch"),
            13 if vowel == VOWEL_I => ("l", "ch"),
            _ => LIAISON[coda],
        };
    }
    // ㅎ breathes on its neighbour: ㄱㄷㅂㅈ become ㅋㅌㅍㅊ from either side.
    if next == H {
        return match coda {
            5 => ("n", "ch"),
            22 => ("", "ch"),
            _ => match sound {
                "k" => ("", "k"),
                "t" => ("", "t"),
                "p" => ("", "p"),
                _ => (first, second),
            },
        };
    }
    if matches!(coda, 6 | 15 | 27) {
        let left = match coda {
            6 => "n",
            15 => "l",
            _ => "",
        };
        match next {
            G => return (left, "k"),
            D => return (left, "t"),
            J => return (left, "ch"),
            S => return (left, "ss"),
            N if coda == 27 => return ("n", "n"),
            _ => {}
        }
    }
    match (sound, next) {
        ("k", N | M) => ("ng", second),
        ("t", N | M) => ("n", second),
        ("p", N | M) => ("m", second),
        ("k", R) => ("ng", "n"),
        ("t", R) => ("n", "n"),
        ("p", R) => ("m", "n"),
        ("m" | "ng", R) => (first, "n"),
        ("n" | "l", R) | ("l", N) => ("l", "l"),
        _ => (first, second),
    }
}

fn korean(text: &str) -> String {
    let parts = |c: char| {
        is_hangul(c).then(|| {
            let n = c as usize - 0xac00;
            (n / 588, n / 28 % 21, n % 28)
        })
    };
    let chars: Vec<char> = text.chars().collect();
    let mut out = String::with_capacity(text.len() * 2);
    // What the syllable before left for this one's start, when they touch.
    let mut start: Option<&str> = None;
    for (i, &c) in chars.iter().enumerate() {
        let Some((initial, vowel, coda)) = parts(c) else {
            out.push(c);
            start = None;
            continue;
        };
        out.push_str(start.take().unwrap_or(INITIALS[initial]));
        out.push_str(VOWELS[vowel]);
        match chars.get(i + 1).copied().and_then(parts) {
            Some((next, next_vowel, _)) if coda != 0 => {
                let (end, begin) = meet(coda, next, next_vowel);
                out.push_str(end);
                start = Some(begin);
            }
            _ => out.push_str(CODAS[coda]),
        }
    }
    out
}

/// Cyrillic (Russian, and the letters Ukrainian, Belarusian, Serbian and Bulgarian add) and Greek.
fn letter(c: char) -> Option<&'static str> {
    Some(match c {
        'а' => "a", 'б' => "b", 'в' => "v", 'г' => "g", 'ґ' => "g", 'д' => "d", 'ђ' => "đ", 'е' => "e", 'ё' => "yo",
        'є' => "ye", 'ж' => "zh", 'з' => "z", 'и' => "i", 'і' => "i", 'ї' => "yi", 'й' => "y", 'ј' => "j", 'к' => "k",
        'л' => "l", 'љ' => "lj", 'м' => "m", 'н' => "n", 'њ' => "nj", 'о' => "o", 'п' => "p", 'р' => "r", 'с' => "s",
        'т' => "t", 'ћ' => "ć", 'у' => "u", 'ў' => "w", 'ф' => "f", 'х' => "kh", 'ц' => "ts", 'ч' => "ch", 'џ' => "dž",
        'ш' => "sh", 'щ' => "shch", 'ъ' => "", 'ы' => "y", 'ь' => "", 'э' => "e", 'ю' => "yu", 'я' => "ya",
        'α' | 'ά' => "a", 'β' => "v", 'γ' => "g", 'δ' => "d", 'ε' | 'έ' => "e", 'ζ' => "z", 'η' | 'ή' => "i",
        'θ' => "th", 'ι' | 'ί' | 'ϊ' | 'ΐ' => "i", 'κ' => "k", 'λ' => "l", 'μ' => "m", 'ν' => "n", 'ξ' => "x",
        'ο' | 'ό' => "o", 'π' => "p", 'ρ' => "r", 'σ' | 'ς' => "s", 'τ' => "t", 'υ' | 'ύ' | 'ϋ' | 'ΰ' => "y",
        'φ' => "f", 'χ' => "ch", 'ψ' => "ps", 'ω' | 'ώ' => "o",
        _ => return None,
    })
}

fn letters(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut before = ' ';
    for c in text.chars() {
        let small = c.to_lowercase().next().unwrap_or(c);
        match letter(small) {
            // ου is one vowel.
            Some(_) if matches!(small, 'υ' | 'ύ') && matches!(before, 'ο' | 'Ο') => out.push('u'),
            Some(latin) if small != c => {
                let mut cs = latin.chars();
                if let Some(first) = cs.next() {
                    out.extend(first.to_uppercase());
                    out.push_str(cs.as_str());
                }
            }
            Some(latin) => out.push_str(latin),
            None => out.push(c),
        }
        before = c;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn one(text: &str) -> String {
        lines(&[text.to_string()])[0].clone().unwrap_or_else(|| "-".into())
    }

    #[test]
    fn japanese_reads_its_kanji_and_says_its_particles() {
        assert_eq!(one("私は世界を見た"), "watashi wa sekai o mita");
        assert_eq!(one("さくら"), "sakura");
        assert_eq!(one("東京へ行く"), "toukyou e iku");
    }

    #[test]
    fn an_ending_stays_with_its_word_and_a_particle_does_not() {
        assert_eq!(one("二人だけの空が広がる夜に"), "futari dake no sora ga hirogaru yoru ni");
        assert_eq!(one("沈むように溶けてゆくように"), "shizumu youni tokete yuku youni");
        assert_eq!(one("君の手を"), "kimi no te o");
        assert_eq!(one("日が昇るまで"), "hi ga noboru made");
        assert_eq!(one("僕の心の全てを奪った"), "boku no kokoro no subete o ubatta");
        assert_eq!(one("今日は何をしようか"), "kyou wa nani o shiyou ka");
        assert_eq!(one("山田君と君"), "yamadakun to kimi");
    }

    #[test]
    fn furigana_goes_over_the_kanji_and_nothing_else() {
        let said = |text: &str| -> Vec<(usize, usize, String)> { readings(&[text.to_string()]).remove(0).into_iter().map(|s| (s.at, s.len, s.say)).collect() };
        assert_eq!(said("私は世界を見た"), [(0, 1, "わたし".into()), (2, 2, "せかい".into()), (5, 1, "み".into())]);
        assert_eq!(said("Oh 東京へ行く"), [(3, 2, "とうきょう".into()), (6, 1, "い".into())], "after the Latin before it");
        assert_eq!(said("さくら"), []);
        assert_eq!(readings(&["世界".into(), "你好吗".into()]), [vec![], vec![]], "a Chinese song has none");
    }

    #[test]
    #[ignore = "prints, to be read"]
    fn verses() {
        for v in ["君にしか見えない何かを見つめる君が嫌いだ", "僕の心の全てを奪った", "初めて会った日から", "忘れてしまいたくて閉じ込めた日々も",
            "抱きしめた温もりで溶かすから", "明日もきっと一人で歩いていく", "今日は何をしようか", "涙が零れそうでも", "騒がしい日々に笑えない君に",
            "山田君と君", "信じていたいけど信じれないこと", "愛してるの一言が言えなくて", "大人になれない僕らの", "空を見上げれば", "夢の中で人は時を越える", "「さよなら」だけだった", "いつだってチックタックと鳴る世界で何度だってさ", "ありきたりな喜びきっと二人なら見つけられる", "変わらない日々に泣いていた僕を", "今、夜に駆け出していく", "学校、一緒に行こう！", "ずっと待ってる"] {
            println!("{v}  {}", one(v));
        }
    }

    #[test]
    fn a_line_of_kanji_follows_the_song_it_is_in() {
        let japanese = lines(&["世界".into(), "ありがとうございます".into()]);
        assert_eq!(japanese[0].as_deref(), Some("sekai"));
        let chinese = lines(&["世界".into(), "你好吗".into()]);
        assert_eq!(chinese[0].as_deref(), Some("shì jiè"));
        assert_eq!(chinese[1].as_deref(), Some("nǐ hǎo ma"));
    }

    #[test]
    fn chinese_keeps_its_punctuation_and_the_latin_around_it() {
        assert_eq!(one("我爱你，baby"), "wǒ ài nǐ,baby");
        assert_eq!(one("OK我们走"), "OK wǒ men zǒu");
    }

    #[test]
    fn korean_syllables_change_where_they_meet() {
        for (hangul, latin) in [
            ("안녕하세요", "annyeonghaseyo"),
            ("사랑해요", "saranghaeyo"),
            ("한국어", "hangugeo"),
            ("감사합니다", "gamsahamnida"),
            ("좋아", "joa"),
            ("좋다", "jota"),
            ("신라", "silla"),
            ("종로", "jongno"),
            ("독립", "dongnip"),
            ("같이", "gachi"),
            ("축하", "chuka"),
            ("없어", "eopseo"),
            ("있어", "isseo"),
        ] {
            assert_eq!(one(hangul), latin, "{hangul}");
        }
        // Across a space nothing meets.
        assert_eq!(one("밥 먹자"), "bap meokja");
    }

    #[test]
    fn cyrillic_and_greek_are_tables_and_keep_their_capitals() {
        assert_eq!(one("Щастя моє"), "Shchastya moye");
        assert_eq!(one("Катюша"), "Katyusha");
        assert_eq!(one("Σε θέλω πού"), "Se thelo pou");
    }

    #[test]
    fn what_is_already_latin_has_nothing_to_say() {
        assert_eq!(lines(&["Moon Safari".into(), "  ".into(), "Déjà vu".into()]), vec![None, None, None]);
    }
}
