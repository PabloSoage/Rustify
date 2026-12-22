rustypipe 0.11.4 as published on crates.io (GPL-3.0, https://codeberg.org/ThetaDev/rustypipe), with one
change: `Cargo.toml` asks for rquickjs 0.15 instead of 0.9, whose QuickJS has known use-after-free bugs
(RUSTSEC-2026-0709). Goes away, with the `[patch.crates-io]` in core_engine and server, once a release of
rustypipe asks for it itself.
