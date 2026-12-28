//! What Spotify says a song is made of: `analysis_probe <track id>` (`spotify/analysis.rs`). Without an account.

use core_engine::env::android::AndroidEnv;
use core_engine::spotify::client::SpotifyClient;

fn main() {
    let id = std::env::args().nth(1).expect("a track id");
    let rt = tokio::runtime::Runtime::new().expect("a runtime");
    let client = SpotifyClient::<AndroidEnv>::new();
    let answer = rt.block_on(client.spclient_get(&format!("/audio-attributes/v1/audio-analysis/{id}?format=json")));
    if let (Ok(v), Some(to)) = (&answer, std::env::args().nth(2)) {
        std::fs::write(to, v.to_string()).expect("written");
    }
    match answer {
        Ok(v) => println!("{} keys: {:?}\ntrack: {}", v.to_string().len(), v.as_object().map(|o| o.keys().collect::<Vec<_>>()), v["track"].to_string().chars().take(900).collect::<String>()),
        Err(e) => println!("{e}"),
    }
}
