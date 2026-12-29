// core_engine/src/audio/mod.rs
//
// Audio-format work that has to happen to the bytes themselves, as opposed to fetching or serving
// them. Today that is one thing: Deezer's stream encryption.
//
// It lives in the core rather than in the Android app because it is not an Android problem. A
// Kotlin implementation is a Kotlin implementation — the Windows and iOS ports would each have to
// write it again, and three implementations of a cipher scheme is three chances to get it wrong in
// a way that sounds like white noise rather than like an error.

pub mod deezer;
pub mod embedded_lyrics;
pub mod loudness;
pub mod replaygain;
pub mod tags;

use lofty::config::ParseOptions;
use lofty::file::TaggedFile;
use lofty::probe::Probe;
use std::fs::File;
use std::io::BufReader;

/// The file at `path`, or the one already open that `/proc/self/fd/N` names. Opening that name asks
/// Android for the file behind it all over again, and for a document the person chose it says no: the
/// permission is in the descriptor.
pub(crate) fn open(path: &str) -> std::io::Result<File> {
    #[cfg(unix)]
    if let Some(fd) = path.strip_prefix("/proc/self/fd/").and_then(|n| n.parse().ok()) {
        // SAFETY: the caller keeps the descriptor open for as long as this call lasts.
        let mut file = File::from(unsafe { std::os::fd::BorrowedFd::borrow_raw(fd) }.try_clone_to_owned()?);
        std::io::Seek::rewind(&mut file)?;
        return Ok(file);
    }
    File::open(path)
}

/// The tags of the file at `path`, whose format is told by its contents.
fn tagged(path: &str, options: ParseOptions) -> Result<TaggedFile, String> {
    let file = open(path).map_err(|e| format!("could not open the file: {e}"))?;
    tagged_from(BufReader::new(file), options)
}

fn tagged_from(file: impl std::io::Read + std::io::Seek, options: ParseOptions) -> Result<TaggedFile, String> {
    Probe::new(file).options(options).guess_file_type().map_err(|e| e.to_string())?.read().map_err(|e| e.to_string())
}

#[cfg(all(test, unix))]
mod tests {
    use std::os::fd::AsRawFd;

    #[test]
    fn a_descriptor_is_read_without_opening_its_file_again() {
        let path = std::env::temp_dir().join(format!("rustify-fd-{}", crate::server::random_hex(8)));
        std::fs::write(&path, b"abc").unwrap();
        let file = std::fs::File::open(&path).unwrap();
        std::fs::remove_file(&path).unwrap();
        for _ in 0..2 {
            let again = super::open(&format!("/proc/self/fd/{}", file.as_raw_fd())).unwrap();
            assert_eq!(std::io::read_to_string(again).unwrap(), "abc");
        }
    }
}
