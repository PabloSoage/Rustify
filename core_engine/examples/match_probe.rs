//! Which video a song is matched to, and every candidate with its score.
//!
//! ```text
//! cargo run --example match_probe -- "Seems Easy" "Miguel Carvena;Btrenta Classic" 286 ITTL52010807
//! ```

use core_engine::env::android::AndroidEnv;
use core_engine::youtube::server;

fn main() {
    let given: Vec<String> = std::env::args().skip(1).collect();
    let at = |i: usize| given.get(i).cloned().unwrap_or_default();
    let artists = at(1).split(';').map(str::to_string).collect();
    let seconds: u32 = at(2).parse().unwrap_or(0);
    server::register_track_meta("probe".into(), at(0), artists, seconds * 1000, at(3));
    let cache = std::env::temp_dir().join("rustify-match-probe");
    std::fs::create_dir_all(&cache).expect("a folder");
    let found = tokio::runtime::Runtime::new()
        .expect("runtime")
        .block_on(server::resolve_youtube_id::<AndroidEnv>("probe", &cache.to_string_lossy()));
    println!("{found:?}");
}
