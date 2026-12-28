//! What the network behind `feel.rs` answers for raw recordings: `feel_probe <rate> <file.f32>...` (mono
//! 32-bit floats) prints a line of a hundred numbers for each. `tools/feel/calibrate.py` runs it.

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let rate: u32 = args[0].parse().expect("a sample rate");
    for path in &args[1..] {
        let bytes = std::fs::read(path).expect("a readable file");
        let samples: Vec<f32> = bytes.as_chunks::<4>().0.iter().map(|b| f32::from_le_bytes(*b)).collect();
        let mut ear = core_engine::feel::Ear::new(rate);
        ear.push(&samples);
        match ear.answers() {
            Ok(Some(tags)) => println!("{}", tags.iter().map(|t| format!("{t:.3}")).collect::<Vec<_>>().join(" ")),
            other => println!("- {:?}", other.err()),
        }
    }
}
