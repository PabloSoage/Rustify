//! Asks the core one thing, as the app does, and prints the answer.
//!
//! ```text
//! cargo run --features c-api,desktop-audio --example ask_probe -- searchYtMusic '{"query":"hello darkness my old friend"}'
//! ```

use std::ffi::{CStr, CString};

fn main() {
    let ask = |method: &str, args: &str| {
        let (method, args) = (CString::new(method).expect("no zeros"), CString::new(args).expect("no zeros"));
        // SAFETY: two strings that live through the call, and an answer given back to where it came from.
        unsafe {
            let answer = core_engine::ffi::rustify_call(method.as_ptr(), args.as_ptr());
            let text = CStr::from_ptr(answer).to_string_lossy().into_owned();
            core_engine::ffi::rustify_free(answer);
            text
        }
    };
    let dir = std::env::temp_dir().join("rustify-ask-probe");
    std::fs::create_dir_all(&dir).expect("a folder");
    ask("initCacheDir", &serde_json::json!({ "dir": dir }).to_string());
    let given: Vec<String> = std::env::args().skip(1).collect();
    println!("{}", ask(&given[0], given.get(1).map_or("{}", String::as_str)));
}
