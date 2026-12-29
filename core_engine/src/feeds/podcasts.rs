// core_engine/src/feeds/podcasts.rs
//
// Podcasts: found through Apple's public directory, and from there on nobody but the show's own feed is
// asked. OPML in and out, which is how podcast apps hand over what somebody follows.

use super::{asked, Item, Kept};
use crate::chapters::{self, Told};
use crate::session::Chapter;
use crate::calendar::days_from_civil;
use crate::env::{Env, EnvError, HttpRequest};
use quick_xml::events::Event;
use quick_xml::Reader;
use serde::{Deserialize, Serialize};
use tokio::task::JoinSet;

const MOST_EPISODES: usize = 1_000;
const LATEST: usize = 60;
/// Feeds asked for at once.
const AT_ONCE: usize = 8;

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Episode {
    /// `episode:<address>`, the track's id.
    pub id: String,
    pub title: String,
    pub about: String,
    pub published_at: i64,
    pub duration_ms: i64,
    pub image: String,
    pub heard: bool,
    /// The show it is from, as it is followed.
    pub show: Item,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Show {
    pub item: Item,
    pub about: String,
    pub episodes: Vec<Episode>,
}

#[derive(Deserialize, Default)]
#[serde(default, rename_all = "camelCase")]
struct Found {
    collection_id: i64,
    collection_name: String,
    artist_name: String,
    feed_url: String,
    artwork_url600: String,
}

#[derive(Deserialize)]
struct Answer {
    results: Vec<Found>,
}

async fn directory<E: Env>(url: String) -> Result<Vec<Found>, EnvError> {
    let answer = E::fetch(HttpRequest::get(url).header("User-Agent", "Rustify").timeout_ms(15_000)).await?;
    if !answer.is_success() {
        return Err(EnvError::Other(format!("the podcast directory answered {}", answer.status)));
    }
    Ok(answer.json::<Answer>()?.results)
}

fn item(found: Found) -> Option<Item> {
    (!found.feed_url.is_empty()).then(|| Item {
        id: format!("podcast:{}", found.feed_url),
        title: found.collection_name,
        subtitle: found.artist_name,
        image: found.artwork_url600,
    })
}

fn country_of(code: &str) -> &str {
    if code.len() == 2 && code.bytes().all(|b| b.is_ascii_alphabetic()) { code } else { "US" }
}

pub async fn search<E: Env>(text: &str, country: &str) -> Result<Vec<Item>, EnvError> {
    let url = format!(
        "https://itunes.apple.com/search?media=podcast&limit=50&country={}&term={}",
        country_of(country),
        urlencoding::encode(text)
    );
    Ok(directory::<E>(url).await?.into_iter().filter_map(item).collect())
}

/// The most listened to in a country. The chart names shows without their feeds, so those are looked up.
pub async fn top<E: Env>(country: &str) -> Result<Vec<Item>, EnvError> {
    #[derive(Deserialize)]
    struct Chart {
        feed: Feed,
    }
    #[derive(Deserialize)]
    struct Feed {
        results: Vec<Place>,
    }
    #[derive(Deserialize)]
    struct Place {
        id: String,
    }
    let country = country_of(country).to_ascii_lowercase();
    let url = format!("https://rss.marketingtools.apple.com/api/v2/{country}/podcasts/top/50/podcasts.json");
    let answer = E::fetch(HttpRequest::get(url).header("User-Agent", "Rustify").timeout_ms(15_000)).await?;
    if !answer.is_success() {
        return Err(EnvError::Other(format!("the podcast chart answered {}", answer.status)));
    }
    let order: Vec<String> = answer.json::<Chart>()?.feed.results.into_iter().map(|p| p.id).collect();
    let ids: Vec<&str> = order.iter().map(String::as_str).filter(|id| id.bytes().all(|b| b.is_ascii_digit())).collect();
    let mut found = directory::<E>(format!("https://itunes.apple.com/lookup?country={country}&id={}", ids.join(","))).await?;
    found.sort_by_key(|f| order.iter().position(|id| *id == f.collection_id.to_string()));
    Ok(found.into_iter().filter_map(item).collect())
}

pub async fn show<E: Env>(feed: &str, kept: &Kept) -> Result<Show, EnvError> {
    let answer = E::fetch(HttpRequest::get(asked(feed)?).header("User-Agent", "Rustify").timeout_ms(30_000)).await?;
    if !answer.is_success() {
        return Err(EnvError::Other(format!("the podcast answered {}", answer.status)));
    }
    let mut show = parse(&text_of(&answer.body), feed);
    if show.item.title.is_empty() && show.episodes.is_empty() {
        return Err(EnvError::Other("not a podcast".into()));
    }
    for episode in &mut show.episodes {
        episode.heard = kept.is_heard(address(&episode.id));
    }
    Ok(show)
}

fn address(id: &str) -> &str {
    id.strip_prefix("episode:").unwrap_or(id)
}

/// The newest episodes of the shows followed. A feed that does not answer is left out.
pub async fn latest<E: Env>(kept: &Kept) -> Vec<Episode> {
    let mut feeds = kept.followed("podcast:").into_iter();
    let (mut asking, mut all) = (JoinSet::new(), Vec::new());
    loop {
        while asking.len() < AT_ONCE {
            let Some(followed) = feeds.next() else { break };
            let kept = kept.clone();
            asking.spawn(async move { show::<E>(followed.id.trim_start_matches("podcast:"), &kept).await });
        }
        let Some(done) = asking.join_next().await else { break };
        if let Ok(Ok(show)) = done {
            all.extend(show.episodes.into_iter().take(LATEST));
        }
    }
    all.sort_by_key(|e: &Episode| std::cmp::Reverse(e.published_at));
    all.truncate(LATEST);
    all
}

/// The feed's text. The ones not in UTF-8 are old, and Latin-1.
fn text_of(body: &[u8]) -> String {
    match std::str::from_utf8(body) {
        Ok(text) => text.to_string(),
        Err(_) => {
            let head = String::from_utf8_lossy(&body[..body.len().min(200)]).to_ascii_lowercase();
            if head.contains("iso-8859") || head.contains("windows-125") {
                body.iter().map(|b| *b as char).collect()
            } else {
                String::from_utf8_lossy(body).into_owned()
            }
        }
    }
}

fn attribute(tag: &quick_xml::events::BytesStart, name: &str) -> String {
    let found = tag.attributes().with_checks(false).flatten().find(|a| a.key.as_ref().eq_ignore_ascii_case(name));
    found.map(|a| a.normalized_value(quick_xml::XmlVersion::Implicit1_0).map(|v| v.into_owned()).unwrap_or_else(|_| a.value.to_string())).unwrap_or_default()
}

fn parse(xml: &str, feed: &str) -> Show {
    let mut reader = Reader::from_str(xml);
    reader.config_mut().check_end_names = false;
    let mut show = Show::default();
    let mut episode: Option<Episode> = None;
    let mut told = Told::default();
    let (mut path, mut text) = (Vec::<String>::new(), String::new());
    while let Ok(event) = reader.read_event() {
        match event {
            Event::Eof => break,
            Event::Start(tag) | Event::Empty(tag) if tag.name().as_ref() == "enclosure" => {
                if let Some(episode) = &mut episode {
                    let (url, kind) = (attribute(&tag, "url"), attribute(&tag, "type"));
                    if url.starts_with("http") && !kind.starts_with("video") && episode.id.is_empty() {
                        episode.id = format!("episode:{url}");
                    }
                }
            }
            Event::Start(tag) | Event::Empty(tag) if tag.name().as_ref() == "podcast:chapters" => told.list = attribute(&tag, "url"),
            Event::Start(tag) | Event::Empty(tag) if tag.name().as_ref() == "psc:chapter" => {
                if let Some(start_ms) = chapters::clock(&attribute(&tag, "start")) {
                    told.chapters.push(Chapter { start_ms, title: attribute(&tag, "title"), image: attribute(&tag, "image"), ..Chapter::default() });
                }
            }
            // What was made to be read by a player, over what was found in the notes.
            Event::Start(tag) if tag.name().as_ref() == "psc:chapters" => told.chapters.clear(),
            Event::Start(tag) | Event::Empty(tag) if tag.name().as_ref() == "itunes:image" => {
                let url = attribute(&tag, "href");
                match &mut episode {
                    Some(episode) => episode.image = url,
                    None => show.item.image = url,
                }
            }
            Event::Start(tag) => {
                if tag.name().as_ref() == "item" {
                    if show.episodes.len() >= MOST_EPISODES {
                        break;
                    }
                    episode = Some(Episode::default());
                    told = Told::default();
                }
                path.push(tag.name().as_ref().to_string());
                text.clear();
            }
            Event::Text(part) => text += &part,
            // `&amp;` and the like come on their own.
            Event::GeneralRef(name) => match name.resolve_char_ref() {
                Ok(Some(c)) => text.push(c),
                _ => text += quick_xml::escape::resolve_predefined_entity(&name).unwrap_or(" "),
            },
            Event::CData(part) => text += &part,
            Event::End(tag) => {
                let value = std::mem::take(&mut text);
                let value = value.trim();
                let name = tag.name().as_ref().to_string();
                if episode.is_some() && told.chapters.is_empty() && matches!(name.as_str(), "content:encoded" | "description" | "itunes:summary") {
                    told.chapters = chapters::in_notes(value);
                }
                // Not an element inside another one: `<image><title>` is not the show's.
                let parent = path.iter().rev().nth(1).map(String::as_str);
                match (&mut episode, name.as_str()) {
                    (Some(_), "item") => {
                        let done = episode.take().unwrap_or_default();
                        if !done.id.is_empty() {
                            if told != Told::default() {
                                chapters::tell(&done.id, std::mem::take(&mut told));
                            }
                            show.episodes.push(done);
                        }
                    }
                    (Some(episode), "title") if parent == Some("item") => episode.title = plain(value),
                    (Some(episode), "description" | "itunes:summary") if episode.about.is_empty() => episode.about = short(plain(value)),
                    (Some(episode), "pubDate") => episode.published_at = date(value).unwrap_or(0),
                    (Some(episode), "itunes:duration") => episode.duration_ms = duration(value),
                    (None, "title") if parent == Some("channel") => show.item.title = plain(value),
                    (None, "itunes:author") => show.item.subtitle = plain(value),
                    (None, "description") if parent == Some("channel") => show.about = short(plain(value)),
                    (None, "url") if parent == Some("image") && show.item.image.is_empty() => show.item.image = value.to_string(),
                    _ => {}
                }
                path.pop();
            }
            _ => {}
        }
    }
    show.item.id = format!("podcast:{feed}");
    let from = show.item.clone();
    for episode in &mut show.episodes {
        if episode.image.is_empty() {
            episode.image = from.image.clone();
        }
        episode.show = from.clone();
    }
    show.episodes.sort_by_key(|e| std::cmp::Reverse(e.published_at));
    show
}

/// Text without the HTML a feed writes its notes in.
pub(crate) fn plain(html: &str) -> String {
    let (mut out, mut tag) = (String::with_capacity(html.len()), false);
    for c in html.chars() {
        match c {
            '<' => tag = true,
            '>' if tag => {
                tag = false;
                out.push(' ');
            }
            c if !tag => out.push(c),
            _ => {}
        }
    }
    entities(&out).split_whitespace().collect::<Vec<_>>().join(" ")
}

/// `&#8217;`, `&rsquo;` and their like as what they stand for; what is not one stays as it is.
fn entities(text: &str) -> String {
    let (mut out, mut rest) = (String::with_capacity(text.len()), text);
    while let Some(at) = rest.find('&') {
        out += &rest[..at];
        rest = &rest[at..];
        let known = rest.bytes().take(12).position(|b| b == b';').and_then(|end| {
            let name = &rest[1..end];
            let c = match name.strip_prefix('#') {
                Some(n) => char::from_u32(n.strip_prefix(['x', 'X']).map_or_else(|| n.parse(), |hex| u32::from_str_radix(hex, 16)).ok()?)?,
                None => NAMED.iter().find(|(n, _)| *n == name)?.1,
            };
            Some((c, end + 1))
        });
        let (c, long) = known.unwrap_or(('&', 1));
        out.push(c);
        rest = &rest[long..];
    }
    out + rest
}

/// The ones feeds use: letters come as themselves.
#[rustfmt::skip]
const NAMED: [(&str, char); 19] = [
    ("amp", '&'), ("lt", '<'), ("gt", '>'), ("quot", '"'), ("apos", '\''), ("nbsp", ' '), ("rsquo", '’'), ("lsquo", '‘'), ("rdquo", '”'),
    ("ldquo", '“'), ("ndash", '–'), ("mdash", '—'), ("hellip", '…'), ("bull", '•'), ("middot", '·'), ("laquo", '«'), ("raquo", '»'), ("iexcl", '¡'), ("iquest", '¿'),
];

fn short(text: String) -> String {
    if text.chars().count() <= 500 { text } else { text.chars().take(499).chain(['…']).collect() }
}

/// `1:02:03`, `62:03` or seconds.
fn duration(text: &str) -> i64 {
    let mut seconds = 0i64;
    for part in text.split(':') {
        let Ok(n) = part.trim().parse::<f64>() else { return 0 };
        seconds = seconds.saturating_mul(60).saturating_add(n as i64);
    }
    seconds.clamp(0, 7 * 86_400) * 1_000
}

/// `Tue, 01 Sep 2026 10:00:00 +0200`, with the weekday and the seconds optional.
fn date(text: &str) -> Option<i64> {
    // Some write it as the web does: `2026-12-26T01:40:00+01:00`.
    if text.trim().as_bytes().get(4) == Some(&b'-') {
        return iso_date(text.trim());
    }
    let mut words = text.rsplit(',').next()?.split_whitespace();
    let day: u32 = words.next()?.parse().ok()?;
    let name = words.next()?.get(..3)?.to_ascii_lowercase();
    let month = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"].iter().position(|m| *m == name)? as u32 + 1;
    let year: i64 = words.next()?.parse().ok()?;
    let mut clock = words.next().unwrap_or("0:0").split(':').map(|p| p.parse::<i64>().unwrap_or(0));
    let seconds = clock.next()? * 3_600 + clock.next().unwrap_or(0) * 60 + clock.next().unwrap_or(0);
    let zone = match words.next().unwrap_or("GMT") {
        "EST" | "CDT" => -5 * 3_600,
        "EDT" => -4 * 3_600,
        "CST" | "MDT" => -6 * 3_600,
        "MST" | "PDT" => -7 * 3_600,
        "PST" => -8 * 3_600,
        zone => zone.parse::<i64>().map_or(0, |n| (n / 100 * 60 + n % 100) * 60),
    };
    Some((days_from_civil(year, month, day) * 86_400 + seconds - zone) * 1_000)
}

fn iso_date(text: &str) -> Option<i64> {
    let number = |from: usize, to: usize| text.get(from..to)?.parse::<i64>().ok();
    let days = days_from_civil(number(0, 4)?, number(5, 7)? as u32, number(8, 10)? as u32);
    let clock = number(11, 13).unwrap_or(0) * 3_600 + number(14, 16).unwrap_or(0) * 60 + number(17, 19).unwrap_or(0);
    let zone = text.get(19..).and_then(|rest| rest.find(['+', '-']).map(|at| rest[at..].replace(':', ""))).and_then(|z| z.parse::<i64>().ok()).unwrap_or(0);
    Some((days * 86_400 + clock - (zone / 100 * 60 + zone % 100) * 60) * 1_000)
}

pub fn to_opml(shows: &[Item]) -> String {
    use quick_xml::escape::escape;
    let mut out = String::from("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n<head><title>Rustify</title></head>\n<body>\n");
    for show in shows {
        out += &format!("<outline type=\"rss\" text=\"{}\" xmlUrl=\"{}\"/>\n", escape(&show.title), escape(show.id.trim_start_matches("podcast:")));
    }
    out + "</body>\n</opml>\n"
}

pub fn from_opml(xml: &str) -> Vec<Item> {
    let mut reader = Reader::from_str(xml.trim_start_matches('\u{feff}'));
    reader.config_mut().check_end_names = false;
    let mut found = Vec::new();
    while let Ok(event) = reader.read_event() {
        match event {
            Event::Eof => break,
            Event::Start(tag) | Event::Empty(tag) if tag.name().as_ref() == "outline" => {
                let feed = attribute(&tag, "xmlUrl");
                if feed.starts_with("http") {
                    let title = Some(attribute(&tag, "text")).filter(|t| !t.is_empty()).unwrap_or_else(|| attribute(&tag, "title"));
                    found.push(Item { id: format!("podcast:{feed}"), title, ..Item::default() });
                }
            }
            _ => {}
        }
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::env::mock::{self, MockEnv};
    use crate::env::HttpResponse;
    use crate::feeds;

    const FEED: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
<title>Tom &amp; Ana</title><itunes:author>Radio Test</itunes:author>
<description><![CDATA[<p>About <b>things</b></p>]]></description>
<image><url>https://a.test/show.png</url><title>Not this one</title></image>
<item><title>First</title><enclosure url="https://a.test/1.mp3?a=1&amp;b=2" type="audio/mpeg" length="1"/>
<pubDate>Tue, 01 Sep 2026 10:00:00 +0200</pubDate><itunes:duration>1:02:03</itunes:duration></item>
<item><title><![CDATA[Second & last]]></title><description>It&#8217;s &lt;i&gt;here&lt;/i&gt;</description>
<enclosure url="https://a.test/2.mp3" type="audio/mpeg"></enclosure><itunes:image href="https://a.test/2.png"/>
<pubDate>Wed, 02 Sep 2026 08:00:00 GMT</pubDate><itunes:duration>90</itunes:duration></item>
<item><title>Only text</title></item>
</channel></rss>"#;

    #[test]
    fn a_feed_is_its_show_and_its_episodes_newest_first() {
        let show = parse(FEED, "https://a.test/feed");
        assert_eq!(show.item, Item { id: "podcast:https://a.test/feed".into(), title: "Tom & Ana".into(), subtitle: "Radio Test".into(), image: "https://a.test/show.png".into() });
        assert_eq!(show.about, "About things");
        let [second, first] = &show.episodes[..] else { panic!("{:?}", show.episodes) };
        assert_eq!((second.title.as_str(), second.about.as_str(), second.image.as_str(), second.duration_ms), ("Second & last", "It’s here", "https://a.test/2.png", 90_000));
        assert_eq!((first.id.as_str(), first.duration_ms, first.image.as_str()), ("episode:https://a.test/1.mp3?a=1&b=2", 3_723_000, "https://a.test/show.png"));
        assert_eq!(second.published_at - first.published_at, 24 * 3_600_000);
    }

    #[tokio::test]
    async fn an_episode_brings_its_chapters() {
        let _guard = mock::lock_and_reset();
        let item = |n: u8, more: &str| format!(r#"<item><title>{n}</title><enclosure url="https://ch.test/{n}.mp3" type="audio/mpeg"/>{more}</item>"#);
        let notes = "<description>&lt;p&gt;0:00 A&lt;/p&gt;&lt;p&gt;1:00 B&lt;/p&gt;&lt;p&gt;2:00 C&lt;/p&gt;</description>";
        let podlove = r#"<psc:chapters version="1.2"><psc:chapter start="00:00:00" title="One"/><psc:chapter start="00:03:00.000" title="Two &amp;amp; a half"/></psc:chapters>"#;
        let feed = format!("<rss><channel><title>T</title>{}{}{}</channel></rss>", item(1, notes), item(2, &format!("{notes}{podlove}")), item(3, r#"<podcast:chapters url="https://ch.test/3.json" type="application/json+chapters"/>"#));
        parse(&feed.replace("&amp;amp;", "&amp;"), "https://ch.test/feed");
        mock::on_url("https://ch.test/3.json", HttpResponse::ok(r#"{"chapters":[{"startTime":0,"title":"X"},{"startTime":9,"title":"Y"}]}"#));
        for (n, expected) in [(1, vec!["A", "B", "C"]), (2, vec!["One", "Two & a half"]), (3, vec!["X", "Y"])] {
            let found = chapters::of::<MockEnv>(&format!("episode:https://ch.test/{n}.mp3"), "nowhere").await;
            assert_eq!(found.iter().map(|c| c.title.as_str()).collect::<Vec<_>>(), expected);
        }
    }

    #[test]
    fn notes_are_read_without_their_html() {
        assert_eq!(plain("<p>It&#8217;s&nbsp;&#x201C;here&rdquo;</p>&hellip; A&B; &unknown; &#0; R&amp;amp;B &"), "It’s “here” … A&B; &unknown; \0 R&amp;B &");
    }

    #[test]
    fn dates_as_feeds_write_them() {
        assert_eq!(date("Thu, 01 Jan 1970 00:01:00 GMT"), Some(60_000));
        assert_eq!(date("1 January 1970 01:00 +0100"), Some(0));
        assert_eq!(date("1970-01-01T01:01:00+01:00"), Some(60_000));
        assert_eq!(date("1970-01-02T00:00:00.000Z"), Some(86_400_000));
        assert_eq!(date("1970-01-02"), Some(86_400_000));
        assert_eq!(date("Wed, 31 Dec 1969 19:00:00 EST"), Some(0));
        assert_eq!(date("yesterday"), None);
    }

    #[test]
    fn what_opml_takes_out_it_brings_back() {
        let shows = vec![Item { id: "podcast:https://a.test/f?a=1&b=2".into(), title: "Tom & \"Ana\"".into(), ..Item::default() }];
        assert_eq!(from_opml(&to_opml(&shows)), shows);
        let nested = r#"<opml><body><outline text="News"><outline title="X" xmlurl="http://x.test/f"/></outline></body></opml>"#;
        assert_eq!(from_opml(nested)[0].title, "X");
    }

    #[tokio::test]
    async fn the_latest_come_from_every_show_that_answers() {
        let _guard = mock::lock_and_reset();
        mock::on_url("https://a.test/feed", HttpResponse::ok(FEED));
        mock::on_url("https://b.test/feed", HttpResponse::with_status(500, ""));
        let shows = ["podcast:https://a.test/feed", "podcast:https://b.test/feed"].map(|id| Item { id: id.into(), ..Item::default() });
        feeds::follow::<MockEnv>(shows.to_vec(), true).await.unwrap();
        feeds::set_heard::<MockEnv>("https://a.test/2.mp3", true).await.unwrap();
        let found = latest::<MockEnv>(&feeds::load::<MockEnv>().await.unwrap()).await;
        assert_eq!(found.iter().map(|e| (e.title.as_str(), e.heard)).collect::<Vec<_>>(), [("Second & last", true), ("First", false)]);
    }

    #[tokio::test]
    async fn the_chart_keeps_its_order() {
        let _guard = mock::lock_and_reset();
        mock::on_prefix("https://rss.marketingtools.apple.com/api/v2/es/", HttpResponse::ok(r#"{"feed":{"results":[{"id":"2"},{"id":"1"}]}}"#));
        mock::on_prefix("https://itunes.apple.com/lookup", HttpResponse::ok(
            r#"{"results":[{"collectionId":1,"collectionName":"One","feedUrl":"https://1.test"},{"collectionId":2,"collectionName":"Two","feedUrl":"https://2.test"},{"collectionId":3,"collectionName":"No feed"}]}"#));
        let found = top::<MockEnv>("ES").await.unwrap();
        assert_eq!(found.iter().map(|i| i.title.as_str()).collect::<Vec<_>>(), ["Two", "One"]);
    }
}
