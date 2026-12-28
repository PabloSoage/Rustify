//! Takes the voice out of a song: `voice_probe <folder> <song>` fetches the network into the folder if it is
//! not there and leaves the four-channel file beside it (`voice/mod.rs`), saying how long it took.

use core_engine::env::android::AndroidEnv;
use core_engine::voice;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let dir = std::path::Path::new(&args[0]);
    let rt = tokio::runtime::Runtime::new().expect("a runtime");
    rt.block_on(voice::fetch_model::<AndroidEnv>(dir)).expect("the network");
    let started = std::time::Instant::now();
    voice::separate::<AndroidEnv>(dir, &args[1], &args[1]).expect("a separated song");
    println!("{:?} {}", started.elapsed(), voice::song_path(dir, &args[1]).display());
}
