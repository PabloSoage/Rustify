rustypipe 0.11.4 as published on crates.io (GPL-3.0, https://codeberg.org/ThetaDev/rustypipe), with two
changes:

- `Cargo.toml` asks for rquickjs 0.15 instead of 0.9, whose QuickJS has known use-after-free bugs
  (RUSTSEC-2026-0709).
- `src/util/visitor_data.rs`: a visitor id that cannot be had is an error and not a panic, and it is asked of
  YouTube when YouTube Music gives none, as where there is no YouTube Music (issue #11).

Goes away, with the `[patch.crates-io]` in core_engine and server, once a release of rustypipe has both.
