// core_engine/src/cores.rs
//
//! How the machine's cores are shared out: the one place that knows how many there are to spare, so that a watch, an
//! old phone, a Raspberry Pi and a desktop each give all they have, and no more.

use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::OnceLock;

/// Threads worth giving to something that runs behind the music: the fast cores but one or two. A phone's slow ones
/// would only make the fast ones wait.
pub fn to_spare() -> usize {
    static SPARE: OnceLock<usize> = OnceLock::new();
    *SPARE.get_or_init(|| {
        let all = all();
        match fast() {
            // The player and the screen need one.
            Some(fast) => fast.min(all).saturating_sub(1).clamp(1, 8),
            None => all.saturating_sub(if all > 4 { 2 } else { 1 }).clamp(1, 12),
        }
    })
}

/// Every core this process may use.
pub fn all() -> usize {
    std::thread::available_parallelism().map_or(2, |n| n.get())
}

/// How many cores can do at least half of what the fastest does, where the system says (Linux on ARM, so Android).
/// A phone of two sizes of core has two to six; the newest have eight, and a Raspberry Pi its four.
fn fast() -> Option<usize> {
    let cores: Vec<u32> = (0..64)
        .map_while(|n| std::fs::read_to_string(format!("/sys/devices/system/cpu/cpu{n}/cpu_capacity")).ok())
        .filter_map(|said| said.trim().parse().ok())
        .collect();
    let best = *cores.iter().max()?;
    Some(cores.iter().filter(|c| **c * 2 >= best).count())
}

/// How many things that take `each` bytes fit in the memory there is now, leaving a gigabyte and a half of it alone;
/// `None` where the system does not say.
pub fn that_fit(each: u64) -> Option<usize> {
    let said = std::fs::read_to_string("/proc/meminfo").ok()?;
    let line = said.lines().find_map(|l| l.strip_prefix("MemAvailable:"))?;
    let free = line.trim().trim_end_matches("kB").trim().parse::<u64>().ok()? * 1024;
    Some((free.saturating_sub(1_500_000_000) / each) as usize)
}

/// `work` done to each of `items` by up to `threads` at once, the answers in their order. Whoever is free takes the
/// next one, so a long one does not hold the rest.
pub fn each<T: Sync, R: Send>(items: &[T], threads: usize, work: impl Fn(&T) -> R + Sync) -> Vec<R> {
    let threads = threads.min(items.len());
    if threads < 2 {
        return items.iter().map(work).collect();
    }
    let next = AtomicUsize::new(0);
    let taking = || {
        let mut done = Vec::new();
        while let Some((i, item)) = Some(next.fetch_add(1, Ordering::Relaxed)).and_then(|i| Some((i, items.get(i)?))) {
            done.push((i, work(item)));
        }
        done
    };
    let mut done = std::thread::scope(|s| {
        let others: Vec<_> = (1..threads).map(|_| s.spawn(taking)).collect();
        let mut done = taking();
        for other in others {
            match other.join() {
                Ok(some) => done.extend(some),
                Err(panic) => std::panic::resume_unwind(panic),
            }
        }
        done
    });
    done.sort_unstable_by_key(|(i, _)| *i);
    done.into_iter().map(|(_, answer)| answer).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn many_at_once_answer_in_order() {
        let items: Vec<usize> = (0..1_000).collect();
        for threads in [0, 1, 3, 8] {
            assert_eq!(each(&items, threads, |i| i * 2), items.iter().map(|i| i * 2).collect::<Vec<_>>());
        }
        assert!(each(&[] as &[u8], 4, |i| *i).is_empty());
        assert!((1..=all().max(1)).contains(&to_spare()));
    }
}
