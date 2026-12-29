//! Facts: when and by whom a recording came out, from MusicBrainz, by its code.

use rustify_plugin::{escape, serde_json::Value, Fact, Request, Song};

rustify_plugin::plugin!(
    r#"{"api":1,"id":"rustify.example.musicbrainz","version":"1.0","name":"MusicBrainz","description":"When and where a recording came out, and what it is tagged as.","kinds":["facts"],"hosts":["musicbrainz.org"]}"#,
    facts = facts,
);

fn facts(song: Song) -> Option<Vec<Fact>> {
    if song.isrc.is_empty() {
        return None;
    }
    let url = format!("https://musicbrainz.org/ws/2/isrc/{}?fmt=json&inc=releases+tags+artist-credits", escape(&song.isrc));
    let answer = Request::get(url).header("User-Agent", "RustifyPluginExample/1.0 ( https://github.com/PabloSoage/Rustify )").send();
    if answer.status != 200 {
        return None;
    }
    let found: Value = rustify_plugin::serde_json::from_str(&answer.body).ok()?;
    let recording = &found["recordings"][0];
    let text = |v: &Value| v.as_str().filter(|s| !s.is_empty()).map(str::to_owned);
    let mut known = Vec::new();
    let mut say = |name: &str, value: Option<String>, url: Option<String>| known.extend(value.map(|value| Fact { name: name.into(), value, url }));
    say("First released", text(&recording["first-release-date"]), None);
    // The first of the ones that say when.
    let first = recording["releases"].as_array().into_iter().flatten().filter(|r| text(&r["date"]).is_some()).min_by_key(|r| text(&r["date"]));
    if let Some(release) = first {
        let country = text(&release["country"]).map(|c| format!(" ({c})")).unwrap_or_default();
        let page = text(&release["id"]).map(|id| format!("https://musicbrainz.org/release/{id}"));
        say("On", text(&release["title"]).map(|t| t + &country), page);
    }
    let tags: Vec<_> = recording["tags"].as_array().into_iter().flatten().filter_map(|t| text(&t["name"])).take(6).collect();
    say("Tags", (!tags.is_empty()).then(|| tags.join(", ")), None);
    say("Recording", text(&recording["title"]), text(&recording["id"]).map(|id| format!("https://musicbrainz.org/recording/{id}")));
    (!known.is_empty()).then_some(known)
}
