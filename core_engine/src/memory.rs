// core_engine/src/memory.rs
//
// What the allocator keeps after a peak, handed back to the system.
//
// An allocator holds on to what is freed, to give it out again. After a peak that does not come back (Spotify's
// bundles read for their hashes, a song listened to, a voice taken out) that is memory nobody uses: 32 MB free of
// 55 on Android, measured on WSA after a first start. The songs in between go on with what they hold.

use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

/// How long a peak is let settle: what follows it often frees more.
const SETTLED: Duration = Duration::from_secs(3);

/// Hands it back now. Milliseconds of CPU at most; any thread but the one that sounds.
pub fn give_back() {
    // Each is the platform's own C library, which Rust's allocator is there.
    #[cfg(target_os = "android")]
    {
        extern "C" {
            fn mallopt(param: i32, value: i32) -> i32;
        }
        const M_PURGE: i32 = -101; // Android 9
        const M_PURGE_ALL: i32 = -104; // Android 14
        // SAFETY: bionic's, thread safe; one it does not know answers 0 and does nothing.
        unsafe {
            if mallopt(M_PURGE_ALL, 0) == 0 {
                mallopt(M_PURGE, 0);
            }
        }
    }
    #[cfg(all(target_os = "linux", target_env = "gnu"))]
    {
        extern "C" {
            fn malloc_trim(pad: usize) -> i32;
        }
        // SAFETY: glibc's, thread safe.
        unsafe { malloc_trim(0) };
    }
    #[cfg(target_vendor = "apple")]
    {
        extern "C" {
            fn malloc_zone_pressure_relief(zone: *mut std::ffi::c_void, goal: usize) -> usize;
        }
        // SAFETY: libmalloc's; null is every zone, and 0 as much as it can.
        unsafe { malloc_zone_pressure_relief(std::ptr::null_mut(), 0) };
    }
    #[cfg(windows)]
    {
        #[repr(C)]
        struct Optimize {
            version: u32,
            flags: u32,
        }
        extern "system" {
            fn HeapSetInformation(heap: *mut std::ffi::c_void, class: i32, info: *const Optimize, length: usize) -> i32;
        }
        const HEAP_OPTIMIZE_RESOURCES: i32 = 3;
        // SAFETY: kernel32's; null is every heap of the process, and the struct is the one the class asks for.
        unsafe { HeapSetInformation(std::ptr::null_mut(), HEAP_OPTIMIZE_RESOURCES, &Optimize { version: 1, flags: 0 }, size_of::<Optimize>()) };
    }
}

/// Hands it back in a moment, once for all the peaks that end meanwhile.
pub fn give_back_soon() {
    static WAITING: AtomicBool = AtomicBool::new(false);
    if WAITING.swap(true, Ordering::AcqRel) {
        return;
    }
    crate::get_runtime().spawn(async {
        tokio::time::sleep(SETTLED).await;
        WAITING.store(false, Ordering::Release);
        let _ = tokio::task::spawn_blocking(give_back).await;
    });
}

#[cfg(test)]
mod tests {
    #[test]
    fn what_is_in_use_stays() {
        let kept: Vec<Vec<u8>> = (0..64u8).map(|i| vec![i; 100_000]).collect();
        drop((0..64u8).map(|i| vec![i; 1_000_000]).collect::<Vec<_>>());
        super::give_back();
        assert!(kept.iter().enumerate().all(|(i, v)| v.iter().all(|b| usize::from(*b) == i)));
    }
}
