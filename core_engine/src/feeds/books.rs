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
    coverart_jpg: String,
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
    books: Vec<Book>,
}

fn item(book: Book) -> Option<Item> {
    let authors: Vec<String> = book.authors.iter().map(|a| format!("{} {}", a.first_name, a.last_name).trim().to_string()).filter(|a| !a.is_empty()).collect();
    // `24:37:50` as it is read: hours and minutes.
    let long = book.totaltime.rsplit_once(':').map_or("", |(hours, _)| hours);
    let about: Vec<String> = [authors.join(", "), book.language, long.to_string()].into_iter().filter(|s| !s.is_empty()).collect();
    (book.url_rss.starts_with("https://")).then(|| Item { id: format!("podcast:{}", book.url_rss), title: super::podcasts::plain(&book.title), subtitle: about.join(" · "), image: book.coverart_jpg })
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
    Ok(answer.json::<Answer>().unwrap_or_default().books)
}

/// Books whose title begins with `text`, or by an author of that surname; with nothing asked, the newest.
pub async fn search<E: Env>(text: &str) -> Result<Vec<Item>, EnvError> {
    let text = text.trim();
    let found = if text.is_empty() {
        ask::<E>(format!("since={}", E::now_ms() / 1_000 - 60 * DAY_S)).await?
    } else {
        // The article is not where a title is looked for: "the time machine" is "Time Machine, The".
        let title = text.split_once(' ').filter(|(first, _)| matches!(first.to_lowercase().as_str(), "the" | "a" | "an")).map_or(text, |(_, rest)| rest);
        let surname = text.rsplit(' ').next().unwrap_or(text);
        let (by_title, by_author) = tokio::join!(
            ask::<E>(format!("title=%5E{}", urlencoding::encode(title))),
            ask::<E>(format!("author=%5E{}", urlencoding::encode(surname)))
        );
        match (by_title, by_author) {
            (Err(e), Err(_)) => return Err(e),
            (a, b) => a.unwrap_or_default().into_iter().chain(b.unwrap_or_default()).collect(),
        }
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
}
