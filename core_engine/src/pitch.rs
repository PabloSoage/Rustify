// core_engine/src/pitch.rs
//
//! The note a voice sings, moment by moment: YIN (de Cheveigné & Kawahara, 2002), written from the paper. For the melody
//! of a voice already on its own ([`crate::voice`]): to sing against, and to write down.

use crate::cores;

/// Everything sung is under 1 kHz: at this rate there is all of it, and a quarter of the work.
const DOWN_TO: usize = 11_025;
const LOWEST_HZ: f32 = 65.0;
const HIGHEST_HZ: f32 = 1_050.0;
/// How much a period may differ from the next and still be a note.
const SURE: f32 = 0.18;
/// Under this (RMS) there is nobody singing.
const QUIET: f32 = 0.004;

/// The note every `step_ms` of `mono`, in hundredths of a MIDI number (6900 is the A of 440 Hz); 0 where there is none.
pub fn notes(mono: &[f32], rate: u32, step_ms: usize) -> Vec<u16> {
    let by = (rate as usize / DOWN_TO).max(1);
    let low: Vec<f32> = mono.chunks_exact(by).map(|c| c.iter().sum::<f32>() / by as f32).collect();
    let rate = rate as f32 / by as f32;
    let longest = (rate / LOWEST_HZ) as usize + 1;
    let window = longest * 2;
    let steps: Vec<usize> = (0..mono.len() * 1000 / (rate * by as f32) as usize / step_ms).collect();
    let stretches: Vec<&[usize]> = steps.chunks(64).collect();
    let heard = cores::each(&stretches, cores::to_spare(), |some| {
        some.iter()
            .map(|i| {
                // Round the middle of the step.
                let middle = ((*i as f32 + 0.5) * step_ms as f32 * rate / 1000.0) as usize;
                let from = middle.saturating_sub((window + longest) / 2);
                low.get(from..from + window + longest).and_then(|s| pitch(s, window, rate)).map_or(0, |hz| {
                    ((69.0 + 12.0 * (hz / 440.0).log2()) * 100.0).round().clamp(0.0, 12_700.0) as u16
                })
            })
            .collect::<Vec<u16>>()
    });
    let mut notes: Vec<u16> = heard.into_iter().flatten().collect();
    // A note a single step long is a slip of the ear or a consonant.
    for i in 1..notes.len().saturating_sub(1) {
        let (a, b, c) = (notes[i - 1], notes[i], notes[i + 1]);
        if b != 0 && a.abs_diff(b) > 300 && c.abs_diff(b) > 300 {
            notes[i] = if a != 0 && a.abs_diff(c) < 200 { a } else { 0 };
        }
    }
    notes
}

/// The frequency of `s`, compared with itself over `window` samples.
fn pitch(s: &[f32], window: usize, rate: f32) -> Option<f32> {
    let level = (s[..window].iter().map(|x| x * x).sum::<f32>() / window as f32).sqrt();
    if level < QUIET {
        return None;
    }
    let shortest = (rate / HIGHEST_HZ) as usize;
    let longest = s.len() - window;
    let mut sum = 0.0;
    // How different it is from itself that much later, against how much it is on average so far.
    let differ: Vec<f32> = (0..=longest)
        .map(|lag| {
            if lag == 0 {
                return 1.0;
            }
            let d: f32 = s[..window].iter().zip(&s[lag..lag + window]).map(|(a, b)| (a - b) * (a - b)).sum();
            sum += d;
            if sum > 0.0 { d * lag as f32 / sum } else { 1.0 }
        })
        .collect();
    let mut lag = (shortest..longest).find(|&l| differ[l] < SURE)?;
    while lag + 1 < longest && differ[lag + 1] < differ[lag] {
        lag += 1;
    }
    let (a, b, c) = (differ[lag - 1], differ[lag], differ[lag + 1]);
    let bend = a - 2.0 * b + c;
    let between = if bend.abs() > 1e-9 { (0.5 * (a - c) / bend).clamp(-0.5, 0.5) } else { 0.0 };
    Some(rate / (lag as f32 + between))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A voice of sorts: a note with its harmonics, a little noise over it.
    fn sung(hz: f32, seconds: f32, rate: u32) -> Vec<f32> {
        (0..(seconds * rate as f32) as usize)
            .map(|i| {
                let t = i as f32 / rate as f32 * std::f32::consts::TAU * hz;
                let noise = ((i * 7919) % 1000) as f32 / 1000.0 - 0.5;
                0.2 * t.sin() + 0.25 * (2.0 * t).sin() + 0.1 * (3.0 * t).sin() + 0.02 * noise
            })
            .collect()
    }

    #[test]
    fn the_note_sung_is_named_within_a_tenth_of_a_semitone() {
        for rate in [44_100, 48_000] {
            for (hz, midi) in [(98.0, 4300), (220.0, 5700), (440.0, 6900), (880.0, 8100)] {
                let notes = notes(&sung(hz, 1.0, rate), rate, 50);
                assert_eq!(notes.len(), 20);
                assert!(notes[2..18].iter().all(|n| n.abs_diff(midi) <= 10), "{hz}: {notes:?}");
            }
        }
    }

    #[test]
    fn silence_and_noise_are_no_note() {
        assert!(notes(&vec![0.0; 44_100], 44_100, 50).iter().all(|n| *n == 0));
        let mut seed = 1u32;
        let noise: Vec<f32> = (0..44_100)
            .map(|_| {
                seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                (seed >> 16) as f32 / 65_536.0 - 0.5
            })
            .collect();
        let heard = notes(&noise, 44_100, 50).iter().filter(|n| **n != 0).count();
        assert!(heard <= 3, "{heard}");
        assert!(notes(&[], 44_100, 50).is_empty());
    }
}
