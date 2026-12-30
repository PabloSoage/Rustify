// core_engine/src/feeds/books.rs
//
// Audiobooks from LibriVox: books in the public domain read aloud by volunteers. Each one is a feed, so from its page on
// it is a podcast like any other: chapters in order, followed, downloaded and resumed.

use super::Item;
use crate::env::{Env, EnvError, HttpRequest};
use serde::Deserialize;

const API: &str = "https://librivox.org/api/feed/audiobooks/";
const DAY_S: i64 = 86_400;

#[derive(Deserialize, Default)]
#[serde(default)]
struct Book {
    id: String,
    title: String,
    language: String,
    totaltime: String,
    url_rss: String,
    /// Nothing at all for a book without a cover yet.
    coverart_jpg: Option<String>,
    authors: Vec<Author>,
}

#[derive(Deserialize, Default)]
#[serde(default)]
struct Author {
    first_name: String,
    last_name: String,
}

#[derive(Deserialize, Default)]
#[serde(default)]
struct Answer {
    books: Vec<serde_json::Value>,
}

fn item(book: Book) -> Option<Item> {
    let authors: Vec<String> = book.authors.iter().map(|a| format!("{} {}", a.first_name, a.last_name).trim().to_string()).filter(|a| !a.is_empty()).collect();
    // `24:37:50` as it is read: hours and minutes.
    let long = book.totaltime.rsplit_once(':').map_or("", |(hours, _)| hours);
    let about: Vec<String> = [authors.join(", "), book.language, long.to_string()].into_iter().filter(|s| !s.is_empty()).collect();
    (book.url_rss.starts_with("https://")).then(|| Item { id: format!("podcast:{}", book.url_rss), title: super::podcasts::plain(&book.title), subtitle: about.join(" · "), image: book.coverart_jpg.unwrap_or_default() })
}

async fn ask<E: Env>(which: String) -> Result<Vec<Book>, EnvError> {
    let url = format!("{API}?{which}&format=json&coverart=1&limit=50&fields=%7Bid,title,authors,language,totaltime,url_rss,coverart_jpg%7D");
    let answer = E::fetch(HttpRequest::get(url).header("User-Agent", "Rustify").timeout_ms(25_000)).await?;
    // Nothing found is a 404 with an error in it.
    if answer.status == 404 {
        return Ok(Vec::new());
    }
    if !answer.is_success() {
        return Err(EnvError::Other(format!("LibriVox answered {}", answer.status)));
    }
    // Books read one by one: one in another shape is a book less, not an empty shelf.
    let books = answer.json::<Answer>().map_err(|e| EnvError::Other(format!("LibriVox: {e}")))?.books;
    Ok(books.into_iter().filter_map(|b| serde_json::from_value(b).ok()).collect())
}

/// The titles with those words anywhere in them, the most listened to first. LibriVox itself only looks at how a title
/// begins, and "sherlock holmes" is in the middle of all of his; the Internet Archive, where its books are, looks inside.
async fn titled<E: Env>(words: &str) -> Vec<String> {
    let clean: String = words.chars().map(|c| if c.is_alphanumeric() { c } else { ' ' }).collect();
    let words: Vec<&str> = clean.split_whitespace().collect();
    if words.is_empty() {
        return Vec::new();
    }
    let query = format!("collection:librivoxaudio AND title:({})", words.iter().map(|w| w.to_lowercase()).collect::<Vec<_>>().join(" AND "));
    let url = format!("https://archive.org/advancedsearch.php?q={}&fl%5B%5D=title&sort%5B%5D=downloads+desc&rows=30&output=json", urlencoding::encode(&query));
    let Ok(answer) = E::fetch(HttpRequest::get(url).header("User-Agent", "Rustify").timeout_ms(15_000)).await else { return Vec::new() };
    let answer: serde_json::Value = answer.json().unwrap_or_default();
    let mut titles: Vec<String> = Vec::new();
    for title in answer["response"]["docs"].as_array().into_iter().flatten().filter_map(|d| d["title"].as_str()) {
        // "The Memoirs of Sherlock Holmes (Version 2)" is, asked for by its beginning, every version of it.
        let title = without_article(title.split(['(', ',']).next().unwrap_or(title).trim());
        if !titles.iter().any(|t| t.eq_ignore_ascii_case(title)) {
            titles.push(title.to_string());
        }
    }
    titles.truncate(6);
    titles
}

async fn with_words<E: Env>(words: &str) -> Vec<Book> {
    let titles = titled::<E>(words).await;
    let each = titles.iter().map(|t| ask::<E>(format!("title=%5E{}", urlencoding::encode(t))));
    futures_util::future::join_all(each).await.into_iter().flat_map(Result::unwrap_or_default).collect()
}

/// The article is not where a title is looked for: "the time machine" is "Time Machine, The", and "El ingenioso hidalgo" begins with the second word.
fn without_article(title: &str) -> &str {
    title.split_once(' ').filter(|(first, _)| matches!(first.to_lowercase().as_str(), "the" | "a" | "an" | "el" | "la" | "los" | "las" | "le" | "les" | "der" | "das" | "il")).map_or(title, |(_, rest)| rest)
}

/// Books whose title begins with `text`, or by an author of that surname, or with those words in the title; with nothing
/// asked, the newest.
pub async fn search<E: Env>(text: &str) -> Result<Vec<Item>, EnvError> {
    let text = text.trim();
    let found = if text.is_empty() {
        ask::<E>(format!("since={}", E::now_ms() / 1_000 - 60 * DAY_S)).await?
    } else {
        let title = without_article(text);
        let surname = text.rsplit(' ').next().unwrap_or(text);
        let several = title.contains(' ');
        let (by_title, by_author, inside) = tokio::join!(
            ask::<E>(format!("title=%5E{}", urlencoding::encode(title))),
            ask::<E>(format!("author=%5E{}", urlencoding::encode(surname))),
            async { if several { with_words::<E>(text).await } else { Vec::new() } }
        );
        if let (Err(e), Err(_)) = (&by_title, &by_author) {
            return Err(EnvError::Other(e.to_string()));
        }
        let (mut found, mut by_author) = (by_title.unwrap_or_default(), by_author.unwrap_or_default());
        found.extend(inside);
        if found.is_empty() && by_author.is_empty() {
            found = with_words::<E>(text).await;
        }
        // Holmes wrote books too: with more than the surname asked, the rest of the name has to be there.
        if several && !found.is_empty() {
            by_author.retain(|b| b.authors.iter().any(|a| {
                let name = format!("{} {}", a.first_name, a.last_name).to_lowercase();
                text.to_lowercase().split_whitespace().all(|w| name.contains(w))
            }));
        }
        found.into_iter().chain(by_author).collect()
    };
    let mut seen = std::collections::HashSet::new();
    Ok(found.into_iter().filter(|b| seen.insert(b.id.clone())).filter_map(item).collect())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;

    const VERNE: &str = r#"{"books":[{"id":"174","title":"Journey &amp; Back","language":"English","url_rss":"https://librivox.org/rss/174","totaltime":"8:10:16",
        "authors":[{"first_name":"Jules","last_name":"Verne"}],"coverart_jpg":"https://archive.org/j.jpg"}]}"#;

    #[tokio::test]
    async fn a_book_is_found_once_by_its_title_or_its_author() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://librivox.org/api/feed/audiobooks/?title=%5Everne", HttpResponse { status: 404, ..HttpResponse::ok(r#"{"error":"Audiobooks could not be found"}"#) });
        mock::on_prefix("https://librivox.org/api/feed/audiobooks/?author=%5Everne", HttpResponse::ok(VERNE));
        let found = search::<MockEnv>("verne").await.unwrap();
        assert_eq!(found, [Item { id: "podcast:https://librivox.org/rss/174".into(), title: "Journey & Back".into(), subtitle: "Jules Verne · English · 8:10".into(), image: "https://archive.org/j.jpg".into() }]);
    }

    #[tokio::test]
    async fn words_in_the_middle_of_a_title_find_it_too() {
        let _guard = mock::lock_and_reset();
        for none in ["title=%5ESherlock", "author=%5EHolmes"] {
            mock::on_prefix(format!("https://librivox.org/api/feed/audiobooks/?{none}"), HttpResponse { status: 404, ..HttpResponse::ok("{}") });
        }
        mock::on_prefix("https://archive.org/advancedsearch.php?q=collection%3Alibrivoxaudio%20AND%20title%3A%28sherlock%20AND%20holmes%29",
            HttpResponse::ok(r#"{"response":{"docs":[{"title":"The Memoirs of Sherlock Holmes"},{"title":"The Memoirs of Sherlock Holmes (Version 2)"}]}}"#));
        mock::on_prefix("https://librivox.org/api/feed/audiobooks/?title=%5EMemoirs%20of%20Sherlock%20Holmes",
            HttpResponse::ok(r#"{"books":[{"id":"1","title":"Memoirs of Sherlock Holmes","url_rss":"https://librivox.org/rss/1"}]}"#));
        let found = search::<MockEnv>("Sherlock Holmes").await.unwrap();
        assert_eq!(found.len(), 1);
    }

    #[tokio::test]
    async fn a_book_without_a_cover_does_not_empty_the_shelf() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://librivox.org/api/feed/audiobooks/?since=", HttpResponse::ok(
            r#"{"books":[{"id":"1","title":"One","url_rss":"https://librivox.org/rss/1","coverart_jpg":null},
                {"id":"2","title":"Two","url_rss":"https://librivox.org/rss/2","coverart_jpg":"https://archive.org/2.jpg"},{"id":3}]}"#));
        assert_eq!(search::<MockEnv>("").await.unwrap().len(), 2);
    }
}
