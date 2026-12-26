// core_engine/src/request.rs
//
// One bridge for what is a question with a JSON answer: a method's name and its arguments.
//
// A bridge of its own costs a JNI function, an arm in the C ABI, a line in its header and two Kotlin
// declarations, all saying the same thing. That was worth it while each side's types were being pinned
// down; what is added since 5.8.1 comes through here and is written once. The C ABI's dispatcher asks
// here for what it does not know, so iOS, the server and the JVMs answer the same.
//
// The rules of a bridge hold: it blocks its thread (Kotlin's `NativeEngine.request` is `suspend`),
// failures say their kind, and a method that takes a path or opens a port must be in the server's
// `RESERVED` — none of these does.

use crate::env::android::AndroidEnv as Real;
use crate::{backup, devices, get_runtime, metrics, romanize, serialize_result, youtube};
use serde::de::DeserializeOwned;
use serde_json::{json, Value};

/// Every method answered here, for `ffi::METHODS`'s test and the header.
pub const METHODS: &[&str] = &[
    "romanize",
    "listenAgain",
    "spotifyRecentPlays",
    "topGenres",
    "backupKey",
    "backupSeal",
    "backupOpen",
    "devicesNewKey",
    "devicesJoin",
    "devicesPoll",
    "devicesPublish",
    "devicesSend",
    "devicesLeave",
    "ytmTrack",
    "ytmRadio",
    "ytmSignIn",
    "ytmSignOut",
    "ytmLibrary",
    "ytmPlaylist",
    "ytmLike",
    "ytmCreatePlaylist",
    "ytmAddToPlaylist",
    "nonMusic",
    "memories",
    "repeatedSongs",
];

fn arg<T: DeserializeOwned>(args: &Value, key: &str) -> Result<T, String> {
    serde_json::from_value(args[key].clone()).map_err(|e| format!("{key}: {e}"))
}

fn done<E: std::fmt::Display + crate::errors::Classify>(result: Result<(), E>) -> String {
    serialize_result(result.map(|()| json!({ "success": true })))
}

/// `None` when it is not one of [`METHODS`].
pub fn answer(method: &str, args: &Value) -> Option<String> {
    if !METHODS.contains(&method) {
        return None;
    }
    Some(match run(method, args) {
        Ok(json) => json,
        // An argument that does not read: the caller's bug, never worth a retry.
        Err(why) => serialize_result::<(), _>(Err(why)),
    })
}

fn run(method: &str, args: &Value) -> Result<String, String> {
    let rt = get_runtime();
    Ok(match method {
        // {lines: [string]} → [string|null]
        "romanize" => serialize_result::<_, String>(Ok(romanize::lines(&arg::<Vec<String>>(args, "lines")?))),
        // {zone, songs, shortcuts} → {songs: [event], shortcuts: [{kind,id,name,subtitle,imageUrl}]}
        "listenAgain" => {
            let zone = arg(args, "zone").unwrap_or_default();
            let (songs, shortcuts) = (arg(args, "songs")?, arg(args, "shortcuts")?);
            let now = <Real as crate::env::Env>::now_ms();
            let events = rt.block_on(metrics::load_since::<Real>(now - metrics::again::WINDOW_MS));
            serialize_result(events.map(|e| metrics::again::compute(&e, now, &zone, songs, shortcuts)))
        }

        // {} → {read, added, duplicates}: the account's last plays anywhere, into the history
        "spotifyRecentPlays" => {
            serialize_result(rt.block_on(metrics::recent::sync(crate::spotify::client::get_spotify_client())))
        }

        // {artists: [{name, plays}], ask} → {genres: [{name, percent}], pending}; asks MusicBrainz
        "topGenres" => {
            let artists: Vec<metrics::genres::Artist> = arg(args, "artists")?;
            serialize_result(rt.block_on(metrics::genres::top::<Real>(&artists, arg(args, "ask")?)))
        }

        // {id} → {cuts: [[startMs, endMs]], videoMs}: what of a video is not its song
        "nonMusic" => serialize_result(rt.block_on(youtube::segments::non_music::<Real>(&arg::<String>(args, "id")?))),
        // {most} → {thisWeek: [event], since, forgotten: [event]}
        "memories" => {
            let (most, now) = (arg(args, "most")?, <Real as crate::env::Env>::now_ms());
            let events = rt.block_on(metrics::load_since::<Real>(i64::MIN));
            serialize_result(events.map(|e| metrics::memories::compute(&e, now, most)))
        }
        // {songs: [[name, artist]]} → [[index]]: the ones that are there more than once
        "repeatedSongs" => {
            serialize_result::<_, String>(Ok(metrics::memories::repeated(&arg::<Vec<(String, String)>>(args, "songs")?)))
        }

        // {passphrase, copy?} → {key, salt, cost}
        "backupKey" => {
            let copy: Option<String> = arg(args, "copy")?;
            serialize_result(backup::key_for(&arg::<String>(args, "passphrase")?, copy.as_deref()))
        }
        // {key, text} → {text}
        "backupSeal" => serialize_result(
            backup::seal(&arg(args, "key")?, &arg::<String>(args, "text")?).map(|t| json!({ "text": t })),
        ),
        "backupOpen" => serialize_result(
            backup::open(&arg(args, "key")?, &arg::<String>(args, "text")?).map(|t| json!({ "text": t })),
        ),

        "devicesNewKey" => json!({ "key": devices::new_key() }).to_string(),
        "devicesJoin" => done(rt.block_on(devices::join(arg(args, "config")?))),
        "devicesPoll" => {
            serialize_result::<_, String>(Ok(rt.block_on(devices::poll(arg(args, "timeoutMs")?))))
        }
        "devicesPublish" => done(rt.block_on(devices::publish(&args["status"]))),
        "devicesSend" => done(rt.block_on(devices::send(&arg::<String>(args, "to")?, args["body"].clone()))),
        "devicesLeave" => {
            rt.block_on(devices::leave());
            json!({ "success": true }).to_string()
        }

        // {id} → YtmTrack, for a link that carries nothing else
        "ytmTrack" => serialize_result(rt.block_on(youtube::ytmusic::ytm_track(&arg::<String>(args, "id")?))),
        // {id} → [YtmTrack]
        "ytmRadio" => serialize_result(rt.block_on(youtube::ytmusic::ytm_radio(&arg::<String>(args, "id")?))),
        "ytmSignIn" => serialize_result(rt.block_on(youtube::account::sign_in::<Real>(&arg::<String>(args, "cookie")?))),
        "ytmSignOut" => {
            youtube::account::sign_out();
            json!({ "success": true }).to_string()
        }
        "ytmLibrary" => serialize_result(rt.block_on(youtube::account::library())),
        "ytmPlaylist" => serialize_result(rt.block_on(youtube::account::playlist(&arg::<String>(args, "id")?))),
        "ytmLike" => done(rt.block_on(youtube::account::like::<Real>(
            &arg::<String>(args, "videoId")?,
            arg(args, "liked")?,
        ))),
        "ytmCreatePlaylist" => serialize_result(
            rt.block_on(youtube::account::create_playlist::<Real>(
                &arg::<String>(args, "title")?,
                &arg::<Vec<String>>(args, "videoIds")?,
            ))
            .map(|id| json!({ "id": id })),
        ),
        "ytmAddToPlaylist" => done(rt.block_on(youtube::account::add_to_playlist::<Real>(
            &arg::<String>(args, "id")?,
            &arg::<Vec<String>>(args, "videoIds")?,
        ))),
        _ => return Err(format!("unknown method: {method}")),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_missing_argument_says_which_and_never_panics() {
        for method in METHODS {
            // The ones that would touch the network or the disk need arguments first, or a session.
            if matches!(*method, "devicesLeave" | "devicesPoll" | "ytmSignOut") {
                continue;
            }
            let answer: Value = serde_json::from_str(&answer(method, &json!({})).unwrap()).unwrap();
            if *method == "devicesNewKey" {
                assert!(answer["key"].is_string());
                continue;
            }
            assert_eq!(answer["success"], false, "{method}");
            assert!(answer["kind"].is_string(), "{method}");
        }
        assert_eq!(answer("noSuchThing", &json!({})), None);
    }

    #[test]
    fn lines_come_back_in_their_places() {
        let answer = answer("romanize", &json!({ "lines": ["さくら", "la la"] })).unwrap();
        assert_eq!(answer, r#"["sakura",null]"#);
    }
}
