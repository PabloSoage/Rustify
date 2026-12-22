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
    let (kana, han) = lines.iter().flat_map(|l| l.chars()).fold((0usize, 0usize), |(k, h), c| {
        (k + usize::from(is_kana(c)), h + usize::from(is_han(c)))
    });
    // A Chinese lyric may quote a の; a Japanese one is mostly kana between its kanji.
    let script = if kana > 0 && kana * 10 >= han { Script::Japanese } else { Script::Chinese };
    lines.iter().map(|l| line(l, script)).collect()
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

fn japanese(text: &str) -> String {
    kakasi::convert(text)
        .romaji
        .split(' ')
        .map(|word| match word {
            "ha" => "wa",
            "he" => "e",
            "wo" => "o",
            w => w,
        })
        .collect::<Vec<_>>()
        .join(" ")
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
