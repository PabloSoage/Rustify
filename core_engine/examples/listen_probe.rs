//! How long it takes to listen to a song, and what is heard: `listen_probe <song>…` (`insight.rs`), all of them at once.

fn main() {
    let songs: Vec<String> = std::env::args().skip(1).collect();
    let started = std::time::Instant::now();
    if let Some(song) = songs.first() {
        core_engine::insight::hear_file(song);
        println!("{:?} for the first alone", started.elapsed());
    }
    let started = std::time::Instant::now();
    let heard: Vec<_> = std::thread::scope(|s| {
        let all: Vec<_> = songs.iter().map(|song| s.spawn(|| core_engine::insight::hear_file(song))).collect();
        all.into_iter().map(|t| t.join().unwrap()).collect()
    });
    println!("{:?} for {}", started.elapsed(), songs.len());
    for (song, insight) in songs.iter().zip(heard) {
        match insight {
            Some(i) => {
                // How much of it has a chord, and how much of that is of its key.
                let (mut named, mut fits) = (0, 0);
                for (at, (from, chord)) in i.chords.iter().enumerate() {
                    let long = i.chords.get(at + 1).map_or(i.duration_ms, |c| c.0) - from;
                    if *chord == 24 {
                        continue;
                    }
                    named += long;
                    let (root, minor) = if *chord < 24 { (chord % 12, *chord >= 12) } else { ((chord - 25) % 12, matches!((chord - 25) / 12, 2 | 5)) };
                    let step = i.key.map(|k| (root + 24 - if k < 12 { k } else { k - 12 + 3 }) % 12);
                    if step.is_some_and(|s| if minor { [2, 4, 9].contains(&s) } else { [0, 5, 7].contains(&s) }) {
                        fits += long;
                    }
                }
                println!(
                    "{song}: bpm {:?} {:?}/4 bars {} key {:?} chords {} named {}% in key {}% parts {:?}",
                    i.bpm, i.meter, i.bars.len(), i.key, i.chords.len(), named * 100 / i.duration_ms, fits * 100 / named.max(1),
                    i.parts.iter().map(|p| format!("{}s {:?}{}", p.start_ms / 1000, p.kind, p.group)).collect::<Vec<_>>()
                );
            }
            None => println!("{song}: nothing"),
        }
    }
}
