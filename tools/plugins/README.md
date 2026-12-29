# Plugins for Rustify

A plugin is one `.wasm` file that Rustify runs itself, on every platform. It can do one or more of these:

| Kind | Exports | What it gives |
|---|---|---|
| `stream` | `stream` | where a song sounds |
| `lyrics` | `lyrics` | its words, with or without times |
| `facts` | `facts` | things known of it, shown under its credits |
| `visual` | `draw` | the pictures of a visualiser |

Install one in **Settings → Sources → Plugins**, from its address or from a file. Rustify shows what it is and which
hosts it wants to speak to before anything of it runs.

## Write one in Rust

```rust
use rustify_plugin::{escape, fetch, Lyrics, Song};

rustify_plugin::plugin!(
    r#"{"api":1,"id":"org.example.words","version":"1.0","name":"Words","kinds":["lyrics"],"hosts":["api.example.org"]}"#,
    lyrics = words,
);

fn words(song: Song) -> Option<Lyrics> {
    let text = fetch(format!("https://api.example.org/{}", escape(&song.title)))?;
    Some(Lyrics { text: Some(text), lrc: None })
}
```

Copy one of `examples/` (`plasma` draws, `musicbrainz` asks an address), change it, and build it:

    rustup target add wasm32-unknown-unknown
    cargo build --release --target wasm32-unknown-unknown

## What it is shut in

- **No files, accounts, history or clock.** Two things can be imported, `fetch` and `log`; a module that wants any other is
  not installed.
- **Only the hosts it declares**, over https and on the usual port. `*.example.org` is all under `example.org`, and not
  itself. Being sent on to another host, or to an address of the person's own network, is refused. The addresses
  it answers in `stream` must be of those hosts too.
- **32 MiB of memory**, a thousand million steps in a question and forty million in a picture. Past that it is stopped.
- **Eight requests in a question**, ten seconds and 2 MiB each.
- It is told a song's title, artists, length, id and ISRC. Songs that are files of the person's own are never asked about,
  and a visualiser is not told which song it is.
- Each question starts it afresh. Only a visualiser remembers, from one picture to the next.

## In another language

The module carries its description as JSON in a custom section named `rustify`:

| Field | |
|---|---|
| `api` | `1` |
| `id` | small letters, digits, `.`, `-` and `_`. The same id replaces the one installed |
| `version`, `name`, `description` | shown to the person; the last one can be left out |
| `kinds` | from the table above |
| `hosts` | up to 16; leave it out to speak to nobody |

It exports its `memory`, `alloc(len: i32) -> i32`, which gives a place for that many bytes, and the function of each kind,
`(at: i32, len: i32) -> i64`. What it is given is JSON at `at`; what it answers is a place in the top 32 bits and a length in
the lower ones, or `0` for nothing.

- `stream`, `lyrics`, `facts` get `{"kind","id","title","artists":[],"duration_ms","isrc"}` and answer
  `{"url","mime","expiresAtMs"}`, `{"lrc","text"}` and `[{"name","value","url"}]`.
- `draw` gets `{"width","height","ms","beat","level","bpm","red","green","blue"}` and answers `width × height × 4` bytes of RGBA.

It can import from `rustify`:

- `fetch(at: i32, len: i32) -> i64`: given `{"url","method","headers":{},"body","bytes"}`, answers `{"status","body"}`, placed
  with `alloc`. A `status` of 0 is a refusal, and `error` says why. `bytes` asks for the body in base64.
- `log(at: i32, len: i32)`: a line of text for the app's log.
