rumqttc 0.25.1 as published on crates.io (Apache-2.0, https://github.com/bytebeamio/rumqtt), without its examples
and tests, and with two changes. `Cargo.toml` asks for rustls-webpki 0.103 instead of 0.102, which has known
advisories and no fixed release. The crate only names its error type (`src/tls.rs`). And `NetworkOptions::set_dialer`
(`src/lib.rs`, `src/eventloop.rs`), so that the connection goes through the proxy chosen in Settings
(`core_engine/src/proxy.rs`): its own `proxy` feature knows no SOCKS. Goes away, with the
`[patch.crates-io]` in core_engine and server, once a release of rumqttc does both.
