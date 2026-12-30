# Rustify

**Your music is spread over a streaming library, YouTube Music, a folder of files and a few radio and
podcast apps. Rustify plays all of it from one queue**, on Android, Windows, macOS, Linux, iOS and in a
browser.

[![Get it from GitHub](https://img.shields.io/badge/GitHub-24292F?style=for-the-badge&logo=github&logoColor=white)](https://github.com/PabloSoage/Rustify/releases/latest)
[![Get it from F-Droid](https://img.shields.io/badge/F--Droid-1976D2?style=for-the-badge&logo=fdroid&logoColor=white)](https://fdroid.link/#https://pablosoage.github.io/Rustify/fdroid/repo?fingerprint=4ACD522A2A58F64B00D5CA0A835284150726D52B0D4170A3E476561A298E647A)
[![Get it with Flatpak](https://img.shields.io/badge/Flatpak-4A90D9?style=for-the-badge&logo=flatpak&logoColor=white)](#from-a-store)
[![Get it from Chocolatey](https://img.shields.io/badge/Chocolatey-80B5E3?style=for-the-badge&logo=chocolatey&logoColor=white)](https://community.chocolatey.org/packages/rustify)
[![Get it from the Snap Store](https://img.shields.io/badge/Snap_Store-E95420?style=for-the-badge&logo=snapcraft&logoColor=white)](https://snapcraft.io/rustify)
[![Get it from Docker](https://img.shields.io/badge/Docker-2496ED?style=for-the-badge&logo=docker&logoColor=white)](https://github.com/PabloSoage/Rustify/pkgs/container/rustify-server)
[![Get it from PyPI](https://img.shields.io/badge/PyPI-3775A9?style=for-the-badge&logo=pypi&logoColor=white)](https://pypi.org/project/rustify-server/)
[![Run it with Nix](https://img.shields.io/badge/Nix-5277C3?style=for-the-badge&logo=nixos&logoColor=white)](#from-a-store)

[Website and demo](https://pablosoage.github.io/Rustify/) · [Download](#installing) · [Screenshots](#screenshots) · [Everything it does](#everything-it-does) · [Build it](#building)

<p>
  <img src="assets/screenshots/now-playing.webp" width="150" alt="Now playing">
  <img src="assets/screenshots/sound-map-area.webp" width="150" alt="A map of your own songs, by how they sound">
  <img src="assets/screenshots/karaoke.webp" width="150" alt="Karaoke: the voice taken out on the device">
  <img src="assets/screenshots/practice.webp" width="150" alt="The chords of the song, as it plays">
  <img src="assets/screenshots/recap.webp" width="150" alt="Your year in music">
</p>

- **One queue for everything:** your Spotify library, YouTube Music, local files, your own Subsonic or
  Navidrome server, internet radio, podcasts, and the phone's FM tuner when the network is down.
- **Starts fast and keeps going:** the audio sources race, the next one takes over if one fails, and what
  you have played is kept on the device.
- **Sounds right:** even volume from song to song, an equaliser, a correction for your headphones,
  bit-perfect USB, and speakers and TVs over DLNA or Chromecast.
- **Knows the song:** synced lyrics with translation and romanisation on the device, credits, and "what song
  is this?" for what sounds around you.
- **Finds by sound:** ask for "something calm to drive at night", set how many minutes a session lasts, or
  walk a map of your own songs where the alike are neighbours. Worked out on the device.
- **Lets you sing:** takes the voice out of a song on the device, with the words filling in as they are sung.
- **Remembers for you:** statistics, a recap of any year, daily mixes and an AI DJ that can run entirely
  on your phone.
- **Yours:** no ads, no tracking, no account needed to start. Your data stays on your devices, and can
  follow you through your own Google Drive.

## Quick start

1. Download the file for your system from the [latest release](https://github.com/PabloSoage/Rustify/releases/latest): `arm64-v8a.apk` for
   most phones, `setup.exe` for Windows, `.dmg` for macOS, `.AppImage` for Linux.
2. Open it and search for a song. That already works, with no account.
3. For your playlists, sign in to Spotify or YouTube Music in Settings, or import them from a link or a file.

For a NAS or a home server, in a browser on port 8484:

```bash
docker run -d --name rustify -p 8484:8484 -v rustify:/data ghcr.io/pablosoage/rustify-server
```

On a machine with no screen at all, over ssh: [Rustify in the terminal](#in-the-terminal-rustify-tui).

Rustify is a personal project, released as betas, and is not affiliated with any of the services it can
play from.

> **Current:** app `6.3.0b` · core `6.3.0` · Android `minSdk 29` · `targetSdk 37` · iOS 16+ · Android TV · Wear OS 3+
>
> The Rust core is built from the same commit as every app and carries the same version number.

---

## Screenshots

Taken signed out: everything shown works without an account. Most are of a library invented for them, songs, covers and
listening included, on the Android emulator. The audio lab and Gemini Nano are on a POCO F8 Ultra, since they need the
real hardware.

**Every day**

|   |   |   |   |
|---|---|---|---|
| <img src="assets/screenshots/home.webp" width="180" alt="Home, made of what you play"> | <img src="assets/screenshots/search.webp" width="180" alt="Search and browse"> | <img src="assets/screenshots/album.webp" width="180" alt="An album"> | <img src="assets/screenshots/queue.webp" width="180" alt="The queue: drag to reorder"> |
| Home, made of what you play | Search and browse | An album | The queue: drag to reorder |
| <img src="assets/screenshots/playlist.webp" width="180" alt="A playlist"> | <img src="assets/screenshots/artist.webp" width="180" alt="An artist"> | <img src="assets/screenshots/find-in-playlist.webp" width="180" alt="Find in a playlist"> | <img src="assets/screenshots/lyrics-translate.webp" width="180" alt="Lyrics, translated on the phone"> |
| A playlist | An artist | Find in a playlist | Lyrics, translated on the phone |
| <img src="assets/screenshots/dj.webp" width="180" alt="The DJ: moods in one tap"> | <img src="assets/screenshots/travel-route.webp" width="180" alt="A trip, and the playlist that lasts it"> | <img src="assets/screenshots/car-mode.webp" width="180" alt="Car mode"> | <img src="assets/screenshots/backends.webp" width="180" alt="Audio sources, fastest first"> |
| The DJ: moods in one tap | A trip, and the playlist that lasts it | Car mode | Audio sources, fastest first |

**Your music by its sound**

|   |   |   |   |
|---|---|---|---|
| <img src="assets/screenshots/sound-map.webp" width="180" alt="A map of your songs, the alike together"> | <img src="assets/screenshots/sound-map-area.webp" width="180" alt="Into an area"> | <img src="assets/screenshots/sound-map-song.webp" width="180" alt="What goes with one song"> | <img src="assets/screenshots/sound-map-3d.webp" width="180" alt="The same in 3D"> |
| A map of your songs, the alike together | Into an area | What goes with one song | The same in 3D |
| <img src="assets/screenshots/sound-ask.webp" width="180" alt="Ask for what you feel like"> | <img src="assets/screenshots/sound-session.webp" width="180" alt="A session as long as you say"> | | |
| Ask for what you feel like | A session as long as you say | | |

**Sing, play and learn**

|   |   |   |   |
|---|---|---|---|
| <img src="assets/screenshots/karaoke.webp" width="180" alt="Karaoke"> | <img src="assets/screenshots/parts.webp" width="180" alt="The song in four parts"> | <img src="assets/screenshots/practice.webp" width="180" alt="Its chords, to play along"> | <img src="assets/screenshots/learn-a-language.webp" width="180" alt="Learn a language with the lyrics"> |
| Karaoke | The song in four parts | Its chords, to play along | Learn a language with the lyrics |

**What you have listened to**

|   |   |   |   |
|---|---|---|---|
| <img src="assets/screenshots/metrics.webp" width="180" alt="Statistics"> | <img src="assets/screenshots/diary.webp" width="180" alt="A diary"> | <img src="assets/screenshots/recap.webp" width="180" alt="Your year in music"> | <img src="assets/screenshots/guess-the-song.webp" width="180" alt="Guess the song"> |
| Statistics | A diary | Your year in music | Guess the song |

**Tools**

|   |   |   |   |
|---|---|---|---|
| <img src="assets/screenshots/tools.webp" width="180" alt="All of them"> | <img src="assets/screenshots/pace.webp" width="180" alt="At your pace"> | <img src="assets/screenshots/noise.webp" width="180" alt="Background noise and binaural beats"> | <img src="assets/screenshots/blind-listening.webp" width="180" alt="Blind listening"> |
| All of them | At your pace | Background noise and binaural beats | Blind listening |
| <img src="assets/screenshots/audio-lab.webp" width="180" alt="Audio lab: spectrum, mel and key"> | <img src="assets/screenshots/audio-lab-bench.webp" width="180" alt="Every ARM path, measured (SME 9× NEON)"> | <img src="assets/screenshots/storage.webp" width="180" alt="What takes the space, each part with its limit"> | |
| Audio lab: spectrum, mel and key | Every ARM path, measured (SME 9× NEON) | What takes the space, each part with its limit | |

**Gemini Nano, on the phone**

|   |   |   |   |
|---|---|---|---|
| <img src="assets/screenshots/nano-chat.webp" width="180" alt="Chat about your music"> | <img src="assets/screenshots/nano-chat-actions.webp" width="180" alt="It plays, queues and skips"> | <img src="assets/screenshots/nano-chat-search.webp" width="180" alt="It finds songs"> | <img src="assets/screenshots/nano-chat-photo.webp" width="180" alt="A photo of a cover → the album → play it"> |
| Chat about your music | It plays, queues and skips | It finds songs | A photo of a cover → the album → "play it" |

### Other platforms

The same app, from the same shared interface (Compose Multiplatform), on iOS, macOS, Windows and
Linux, and in a browser through `rustify-server`.

**iPhone and watch**

|   |   |   |   |
|---|---|---|---|
| <img src="assets/screenshots/platforms/ios-player.webp" width="180" alt="iPhone: the player, with the voice out"> | <img src="assets/screenshots/platforms/ios-sound-ask.webp" width="180" alt="iPhone: ask for what you feel like"> | <img src="assets/screenshots/platforms/ios-sound-map.webp" width="180" alt="iPhone: the map"> | <img src="assets/screenshots/platforms/ios-local-music.webp" width="180" alt="iPhone: a folder of yours"> |
| iPhone: the player, with the voice out | iPhone: ask for what you feel like | iPhone: the map | iPhone: a folder of yours |
| <img src="assets/screenshots/platforms/watch-player.webp" width="180" alt="Watch: what the phone plays, or its own"> | <img src="assets/screenshots/platforms/watch-lyrics.webp" width="180" alt="Watch: the words, in time"> | | |
| Watch: what the phone plays, or its own | Watch: the words, in time | | |

**Desktop (here Linux; Windows and macOS draw the same)**

|   |   |
|---|---|
| <img src="assets/screenshots/platforms/desktop-home.webp" width="380" alt="Home"> | <img src="assets/screenshots/platforms/desktop-lyrics.webp" width="380" alt="The player, with the words in time"> |
| Home | The player, with the words in time |
| <img src="assets/screenshots/platforms/desktop-sound-map.webp" width="380" alt="The map of your songs"> | <img src="assets/screenshots/platforms/desktop-recap.webp" width="380" alt="Your year in music"> |
| The map of your songs | Your year in music |

**Browser, from `rustify-server`**

|   |   |
|---|---|
| <img src="assets/screenshots/platforms/web-local-music.webp" width="380" alt="The server's own music folder"> | <img src="assets/screenshots/platforms/web-sound-map.webp" width="380" alt="The map, worked out by the server"> |
| The server's own music folder | The map, worked out by the server |

**Terminal, `rustify-tui`**

|   |   |
|---|---|
| <img src="assets/screenshots/platforms/terminal-lyrics.webp" width="380" alt="Lyrics, cover and spectrum"> | <img src="assets/screenshots/platforms/terminal-statistics.webp" width="380" alt="Statistics"> |
| Lyrics, cover and spectrum | Statistics |

---

## Installing

Every release on [GitHub Releases](../../releases) carries all of these. They are betas, and the
desktop and iOS builds are **not signed** with a paid certificate, so the system asks once.

| Platform | File | Notes |
| --- | --- | --- |
| **Android** 10+ | `Rustify-<version>-android-arm64-v8a.apk` (most phones), `-armeabi-v7a` (older 32-bit), `-x86_64` (emulators) | Allow installing from your browser or file manager. Updates install over the previous version, and the app can update itself. |
| **Wear OS** 3+ | `Rustify-<version>-wear-os.apk` | A companion for the watch, see below. |
| **Windows** 10/11 x64 | `-windows-x86_64.msi` or `-setup.exe`, or `-portable.zip` | SmartScreen: *More info → Run anyway*. The portable build keeps its data next to itself. |
| **Linux** x64 / arm64 | `.deb`, `.rpm`, `.AppImage` or `-portable.tar.gz` | With Nix, `nix run github:PabloSoage/Rustify`. The Spotify sign-in window uses WebKitGTK 4.1 (`libwebkit2gtk-4.1-0` on Debian/Ubuntu); without it, paste the cookie instead. Ubuntu 22.04, Debian 12 or newer (glibc 2.35). |
| **macOS** Apple Silicon / Intel | `-macos-arm64.dmg` / `-macos-x86_64.dmg` | Gatekeeper: right-click the app → *Open* the first time (or `xattr -dr com.apple.quarantine /Applications/Rustify.app`). |
| **Terminal**, on Windows, Linux and macOS | `rustify-tui-<version>-<system>.zip` or `.tar.gz` | Unpack it and run `rustify-tui`. See below. |
| **iOS** 16+ | `-ios-unsigned.ipa` | Install with [AltStore](https://altstore.io) or [SideStore](https://sidestore.io), which sign it with your own Apple ID. |
| **Web** | `rustify-server-<version>-linux-<arch>.tar.gz` (x86_64, aarch64, armv7) | See below. |

### From a store

| Where | For | How |
| --- | --- | --- |
| **[F-Droid](https://fdroid.link/#https://pablosoage.github.io/Rustify/fdroid/repo?fingerprint=4ACD522A2A58F64B00D5CA0A835284150726D52B0D4170A3E476561A298E647A)** | Android | Add Rustify's own repository, see below |
| **Flatpak** | Linux x64 / arm64 | `flatpak install --user https://pablosoage.github.io/Rustify/flatpak/rustify.flatpakref` |
| **[Chocolatey](https://community.chocolatey.org/packages/rustify)** | Windows x64 | `choco install rustify` |
| **[Snap Store](https://snapcraft.io/rustify)** | Linux x64 | `sudo snap install rustify` |
| **Nix** | Linux x64 / arm64 | `nix run github:PabloSoage/Rustify` |
| **[Docker](https://github.com/PabloSoage/Rustify/pkgs/container/rustify-server)** | [the web interface](#the-web-interface-rustify-server), x64 / arm64 | `docker run -d --name rustify -p 8484:8484 -v rustify:/data ghcr.io/pablosoage/rustify-server` |
| **[PyPI](https://pypi.org/project/rustify-server/)** | the web interface, Linux x64 / arm64 / armv7 | `pipx install rustify-server` |

They carry the same files as the releases. F-Droid, Flatpak and Snap also bring the new versions. The Flatpak comes from
Rustify's own signed repository, and the runtime it needs from [Flathub](https://flathub.org).

### With F-Droid

Rustify has a repository of its own for [F-Droid](https://f-droid.org) and the apps like it. [Add it from the phone](https://fdroid.link/#https://pablosoage.github.io/Rustify/fdroid/repo?fingerprint=4ACD522A2A58F64B00D5CA0A835284150726D52B0D4170A3E476561A298E647A), or
type `https://pablosoage.github.io/Rustify/fdroid/repo` under *Settings → Repositories*, and new versions arrive with the rest
of your apps. It is the same APK as here, with the same signature, so it installs over the one you have. The fingerprint of its
key is `4ACD522A2A58F64B00D5CA0A835284150726D52B0D4170A3E476561A298E647A`.

### In the terminal (`rustify-tui`)

The desktop's player drawn on a terminal, for a server, a Raspberry Pi with speakers or whoever lives in tmux: home,
search, library, queue, words in time, downloads, statistics, settings, the cover and a spectrum. It brings its own Java
and needs no graphical system; on Linux, `libasound2` and `libdbus-1-3`.

```bash
rustify-tui                       # the player; ? shows the keys, and the mouse works too
rustify-tui --background          # nothing drawn: a service that waits for orders
rustify-tui play bohemian rhapsody
rustify-tui status --json         # also pause, next, seek, volume, queue, add, search, download, like, lyrics, sleep
```

- **Covers** are drawn whole where the terminal can (kitty, Ghostty, WezTerm, Konsole) and as coloured half blocks
  in the rest. With `NO_COLOR` there are none.
- **The same orders work on the desktop app** that is open: they go to the Rustify running on that computer.
- **Signing in** is pasting a cookie in Settings (`8`), as there is no window to sign in with. Without an account it
  searches and plays all the same.

### On a Wear OS watch

The watch shows what the phone plays, with its controls and the words in time, looks through the phone's music,
and keeps the songs you choose to play them on its own, to headphones, with the phone at home. What you hear on
the run is counted when the two meet again.

A watch cannot open an APK by itself, so it is installed once from a computer with
[adb](https://developer.android.com/tools/releases/platform-tools):

1. On the watch: *Settings → About → Versions*, tap *Build number* seven times; then *Developer options → Wireless
   debugging → Pair new device*.
2. On the computer, on the same Wi-Fi: `adb pair <address:port>` with the code on the watch, `adb connect
   <address:port>` with the address of the *Wireless debugging* page, and `adb install Rustify-<version>-wear-os.apk`.
3. Open Rustify on both. The phone's copy has to be the one from these releases too: the two only talk when they are
   signed with the same key.

It needs a watch paired through Google's Wear OS, version 3 or later. Samsung's watches from the Galaxy Watch4 on
are; the ones with Tizen, HarmonyOS or watchOS are not.

### The web interface (`rustify-server`)

`rustify-server` is the core behind an HTTP API, with the same app as a web page in front of it: for
a NAS, a home server, or any computer you want to reach from the browser of another device.

```bash
rustify-server                                   # http://127.0.0.1:8484, this machine only
rustify-server --bind 0.0.0.0:8484 --music-dir /srv/music --download-dir /srv/downloads
```

- **No token to copy.** On the machine the server runs on, the page opens as it is. From any other
  device, the first visit from your home network creates an account (a name and a password); after
  that each browser asks once and remembers it for a year.
- **Spotify in one click** when the server has a screen: it opens Spotify's own sign-in window, as
  the desktop app does. On a server without one, send the session from the phone or desktop app
  (*Settings → Integrations → Your Rustify server*) or paste the `sp_dc` cookie.
- **Google Drive** sync works in the browser too, with the same sign-in as the desktop.
- Beyond your own network, put it behind HTTPS (`--secure-cookies`). `server/rustify-server.service`
  is a systemd unit.
- **In a container:** `ghcr.io/pablosoage/rustify-server` is a small Alpine image (amd64 and arm64), one per
  release; `server/compose.yaml` is the same for Compose. The account, the
  settings and the downloads live in the `/data` volume.

---

## Everything it does

**Tried only on simulators so far**, for want of the hardware: pairing with a watch, the singing score and humming (with
a recorded singer), two devices playing as one in different rooms, vibration, rules for Bluetooth and for getting home,
NFC stickers, global shortcuts on Wayland and macOS, and CarPlay, which waits for Apple's
permission. If one of these fails on yours,
[tell us](https://github.com/PabloSoage/Rustify/issues).

<details>
<summary><b>One App, Six Platforms</b></summary>

- **The same app everywhere** — One interface, written once in Compose Multiplatform (`:sharedUi`),
  draws the phone, the tablet-style desktop window, the iPhone and the web page; one Rust core
  answers all of them. A feature a platform cannot have says so instead of vanishing.
- **Desktop** — The core's own audio engine (Symphonia + cpal) with the phone's effects, Spotify's
  sign-in in the system's own webview, local music, downloads, a tray icon, `rustify://` links, the
  DJ with voice, and a **local model** for the DJ, chat and translation (Ollama, LM Studio,
  llama-server, or its own with CUDA, Vulkan or Metal).
- **Terminal** — `rustify-tui` draws the player on a terminal, covers and all, and takes orders from a script, with a third
  of the window's memory.
- **Android TV** — The same APK, in the television's launcher with its own banner, in the wide
  layout with the side rail, driven with the remote (what the phone does with a swipe has a button
  there).
- **iOS** — Background audio, the lock screen and Control Center, the session in the Keychain, and
  folders you pick kept across launches.
- **Web** — The whole app in the browser from your own `rustify-server`: playback, video, lyrics,
  Jam, downloads to the server's folder, and Google Drive sync.
- **Sync between them** — Google Drive keeps your playlists, favourites, matches, history and
  *pick up where you left off* the same on every device. A device that was offline for days merges
  in; nothing is overwritten.

</details>

<details>
<summary><b>Playback and Audio</b></summary>

- **Spotify to audio** — Your liked tracks, playlists and albums come from Spotify; the Rust resolver
  matches each one against a source using ISRC lookups, folded-title comparison and a duration check,
  with a fallback chain behind it. YouTube audio is resolved by the core itself with one request — seconds
  instead of the half minute yt-dlp took — with yt-dlp kept as the fallback and for downloads. A song
  YouTube Music does not have is looked for in all of YouTube, and one that cannot start says why.
- **Backends you can install** — Settings → Audio → **Add-ons**: paste a URL and it joins the same
  list as yt-dlp, Invidious and Deezer, reorderable and switchable, taking part in the same fallback
  chain. An add-on is told the title, the artists, the duration and the identifiers of a track and
  nothing else — never your session, never your library, never anything about your device — and there
  is a test that checks that rather than a comment promising it.
- **Plugins** — Small WebAssembly programs by other people for sources, lyrics, facts about songs and visualisers. They run
  shut in: no files, no accounts, no history, only the hosts you accept, and with a limit of memory and time. How to write one:
  [`tools/plugins`](tools/plugins/README.md).
- **Pluggable backend chain** — Per-source priority, enable/disable switches and per-provider
  timeouts, shared by playback and downloads, each with its own diagnostics and playback test. Sources
  **race**: the next starts if the first has not answered in 4 s, and the first answer plays. The
  default order follows speed and robustness — the direct YouTube client, then yt-dlp (slower, but it
  updates itself), then add-ons; Invidious and Deezer last and off.
- **Sound** — Volume normalised from song to song with YouTube's loudness data or the file's own
  ReplayGain tags (automatic track/album mode), a fade between songs and on pause, an equaliser, speed
  and pitch, A-B repeat, skip silence, and a sleep timer that fades out — by minutes or by songs.
- **Per-headphone correction** — An AutoEq profile per output device, applied when that device
  connects.
- **Stereo tools** — Crossfeed for headphones, balance, mono for one earbud, and voice reduction for
  karaoke.
- **Songs mixed on the beat** — Rustify listens to each song once, on the device, and learns its beats, bars,
  key, chords and where it can be left. One song then goes into the next on the bar, as a DJ would do it,
  with the tempos brought together. The same analysis draws the waveform you seek on.
- **A room around the music** — Reverb, and moods in one tap: *slowed + reverb*, *nightcore*, *concert hall*.
- **A radio of your own** — From one to five songs, artists, genres or moods at once, from what you know to what you don't, and of the years you want.
- **Why this song?** — The menu of a song Rustify chose says why it is there, and *Less like this* keeps it and its artist out of what is chosen for 30 days.
- **A list that flows** — A playlist or an album ordered by key, tempo and energy: steady, rising, falling or a wave. Seen first, played or kept, and undone.
- **Somewhere else** — The music as heard under water, down a telephone, off a worn cassette or with an echo, in the same place as the speed.
- **A clearer voice** — For podcasts and audiobooks: quiet words louder, less rumble. Chosen once for each programme.
- **Bit-perfect USB** — On Android 14+, a USB DAC can take the file's own sample rate untouched,
  with nothing in the app in the way.
- **Your own server** — A Subsonic / Navidrome / Gonic or Jellyfin server is one more audio source: a song it has
  plays from your file at its own quality, one it lacks goes to the next source.
- **Headphones that come back** — Playback pauses when the headphones or Bluetooth drop, and resumes
  if they reconnect within a minute (the car starting). A network drop no longer skips songs; a cut
  stream resumes where it stopped. Long tracks remember their place.
- **Battery** — On phones that support it, the audio chip (DSP) decodes the song and the processor
  sleeps between buffers of several minutes, instead of waking every few milliseconds. It steps aside
  by itself while the equaliser, the fade, the video or the audio lab need the processor.
- **Stored songs** — A song you have played once is kept on the device and served to the player as an ordinary address on
  `127.0.0.1`, so it starts instantly and seeks properly. The first play is unchanged: nothing waits for a download, and
  nothing is downloaded twice. They live apart from the cache, so clearing it, or the phone doing it by itself, does not
  take them; they have their own limit (512 MB, the ones not played for longest go first) and their own button to clear
  them. Local files are never copied. One switch in Settings → Audio turns the whole mechanism off.
- **Deezer without a special case** — Deezer tracks arrive Blowfish-encrypted in 2048-byte stripes
  and are decrypted **as they arrive**, by the same local server, so what reaches the player is a
  plain URL with working range requests. Nothing is downloaded before the music starts.
- **YouTube Music** — A home built from YouTube Music's own shelves (mood and genre chips, quick
  picks from what you play, charts, new albums, artists and videos, each with its own layout), search,
  albums, artists, playlists and a local YTM library (favourites, saved albums/artists, custom playlists). Switch between the YTM API and the general YouTube scraper for
  covers and unofficial content. On Windows the account's session is renewed by itself, so it outlives a restart.
- **Local music** — Scan your own folders and play local files, optionally preferring a local copy
  over a streamed one. A WebDAV folder (Nextcloud, a Synology) counts as one more. The match runs in the core, over the same accent folding the library search
  uses, so a file tagged `Bjork - Joga` still matches *Björk – Jóga*.
- **Media3 player** — ExoPlayer with a configurable disk cache and a foreground service, auto-retry
  with exponential backoff, and automatic re-resolution when a stream URL expires.
- **Background downloads** — Tracks, albums and playlists for offline playback, plus a screen for
  downloading arbitrary sources. They go on with the app closed, two at a time, can be stopped, and carry
  the song's own tags. The playlists and albums you have opened keep their list of songs
  with no connection.
- **Audio alternatives** — Pick a different source for any track. Manual choices persist, take
  priority over auto-matching, and have their own editor with search and filtering. "Find it again
  automatically" repeats the search as if nothing had been kept, and you hear the result before you accept it.
- **Play on another device** — Send what is playing to a speaker, TV or receiver on your wifi (DLNA or
  Chromecast).
  The queue stays on the phone; play, pause and seek go to the device, and the progress bar comes
  back from it. Off until you turn it on — see [§3](#3-casting-and-the-doors-that-are-opened-on-purpose) for why that
  matters.
- **Spotify web player** — Spotify's own web player inside the app, with network filtering driven by
  uBlock Origin's public filter lists. Experimentally, it can also act as the playback backend,
  driven by Rustify's own transport controls.
- **Radio** — Internet stations by country, genre and name, with the song they say is on. Where the phone
  has an FM app, the radio screen opens it: with wired headphones as the antenna it needs no network.
- **Podcasts** — Search, charts, new episodes of what you follow, episodes kept offline, heard marks, and
  OPML to bring your list in or take it out. They share the queue, the effects and the car with the music.
- **Chapters** — Of podcasts and audiobooks (M4B, MP3, Ogg, FLAC): from the file, from the show's own list, or from the times in
  its notes. The player says which one sounds and goes to the next.
- **Audiobooks** — The public domain read aloud by LibriVox's volunteers, in many languages, by title or author. They are
  followed, kept offline and resumed as podcasts are.
- **Free archives** — Audius, the Internet Archive's free collections and Wikimedia Commons as audio
  sources, off by default and after the others.
- **Only the music (optional)** — Jumps over the spoken intros, scenes and credits of music videos, with
  SponsorBlock's marks. It is asked by four digits of a hash, and never told what you play.
- **Alarm** — Wakes you with your music, little by little, and with the phone's own alarm sound if nothing can be played.
- **People you follow on Spotify** (Friends) — What they play, or last played, if they share it. Asked for only while you look.
- **Suitcase** (Home → Tools) — So many hours of music and so many podcast episodes, downloaded on Wi-Fi for a trip: it says first
  how much room they take, and keeps them until you unpack it.
- **By itself** (Home → Tools) — A list, an album or a radio station that starts at an hour on the days you say, or when the car or a
  loudspeaker connects. On Android with the app closed too; on a computer while Rustify is open.
- **NFC tags** — Write a playlist, an album or an artist on a sticker, and putting the phone on it plays it (Android).
- **Getting home** — A song playing on the phone goes on at the computer when the phone joins its network (My devices, off until you choose which).

</details>

<details>
<summary><b>For Musicians, Singers and DJs</b></summary>

- **Practise** — The chords of the song playing, bar by bar as it goes, with how to press them on guitar, ukulele,
  mandolin, banjo or piano, where to put the capo, and the key moved to suit you. A metronome that follows the real beat
  with a count-in, loops that snap to the bars, have a name and can go a little faster each time, a repertoire with your
  notes, and the keys of a page-turner pedal.
- **The song in four parts** — Drums, bass, voice and the rest, each with its own level, alone or silent. Made on the
  device, like karaoke.
- **Take it with you** — The parts as FLAC, the chords as ChordPro, and a MIDI file with chords, bass, the tune
  that is sung and the tempo.
- **Tuner** — Through the microphone, for guitar, bass, ukulele, violin and others, or any note.
- **Karaoke with a score** — How close you sing to the original voice, in any octave, alone or two taking turns, with
  the best of each song kept. Use headphones.
- **One song's voice over another's music** — With tempo and key brought together.
- **Sets** — Save or share a queue with its mixes (the recipe, never the sound), and take it to rekordbox, Traktor or
  M3U with tempo, key, beat grid and cue points.
- **Songs in a long recording** — A set, a concert or a whole album in one file: find out what plays and when, read or
  write a `.cue`, and cut it into songs.
- **For the audiophile** — Dynamic range (DR), loudness (LUFS) and true peak of each song, and whether a lossless file
  really has the treble it promises. Impulse responses (WAV or IRS), equalisers from Equalizer APO, Peace, REW and
  Wavelet, and a blind test to know whether you do hear the difference.

</details>

<details>
<summary><b>Tools</b></summary>

In the menu of Home, on every platform. What one cannot do says so.

- **At your pace** — Songs whose beat meets your steps, walking or running, each sped up or slowed down a touch.
- **Background noise** — White, pink, brown, rain and sea, made on the spot, under the music or alone; binaural beats by band
  (delta, theta, alpha, SMR, beta, gamma); and a work timer that quiets everything in the rests.
- **Hearing test** — Makes up for what each of your ears hears less of. It is not a medical test.
- **Feel the beat** — The phone vibrates with it, harder at the start of each bar.
- **Hum a song** — Finds one of yours by its tune, among those whose voice was taken out once. Experimental.
- **Learn a language** — With the lyrics playing: repeat a line, fill the gap, look up words and take them to Anki.
- **Concerts** — Those of the artists you follow, for your calendar, and what they usually play (setlist.fm, with your own key).
- **My records** — Your Discogs collection, a side at a time, stopping for you to turn it over.
- **Bring my history** — All of it, from Last.fm or ListenBrainz, without repeating what is there.
- **The same song twice** — Recordings you have more than once under other names, found by how they sound.
- **Party** — Guests read a code, ask for songs from their phones and vote. No account. Needs `rustify-server`.
- **Children** — Only big covers of the lists you choose, nothing explicit, a time limit and a number to leave.
- **Each song its own way** — Its volume, speed, equaliser, start and end, and notes at a minute of it.
- **Where your music is from** — The countries of the artists you play, counted and on a map of the world.
- **Other versions** — Live, acoustic, remixes and covers of a song. Compare one with yours, going from one to the other at the same bar.
- **Fair shuffle** — Keeps an artist's songs apart, leaves what you heard lately for the end, and never parts the
  movements of a classical work.

</details>

<details>
<summary><b>Listening Together</b></summary>

- **Jam** — One device hosts the queue; others join with a code and play it in step, wherever they
  are: phone, computer, browser or iPhone. Guests can skip, pick and suggest songs; pausing stays on your own device. It goes through a public MQTT
  broker (or your own), **end-to-end encrypted**: the broker sees a hash and ciphertext, never the
  code or the queue.
- **Friends** — Add someone by a link that opens the app from any chat, or by their QR code (with the camera, or from a picture), and both accept. Talk one to one, send songs that play on whatever they use, react,
  invite to a Jam, and let each friend see what you are playing or what you play most (both off until you turn them on, friend by
  friend). No account and no server of ours: messages are **end-to-end encrypted** and wait in public Nostr relays, or your own.
  Nothing arrives while the app is closed; it does when you open it.
- **Two rooms as one** — Your devices on the same song, brought together to hundredths of a second, with a control for what
  each speaker adds of its own.

</details>

<details>
<summary><b>In the Car</b></summary>

- **Android Auto** — Browse your library, search (no account needed), recently played, shuffle and
  repeat from the head unit, over a media tree that stays in sync with the app; albums and
  playlists show as a grid of covers.
- **Car mode** — Big buttons for a phone on the dashboard, and songs asked for aloud. "Play X" works through the car's
  assistant too.
- **CarPlay** — The same library is written for it, but Apple has to grant the app a permission that sideloaded copies do
  not have, so it stays asleep.
- **Travel Playlist** — Compute a route and fill a playlist to match its estimated duration, on an
  open-source, keyless map stack.

</details>

<details>
<summary><b>Library, Discovery and Metrics</b></summary>

- **Search that ignores accents and word order** — `bjork` finds Björk; `dark side moon` finds *The
  Dark Side of the Moon*. Results are ranked rather than merely filtered, and songs can be found by
  their album. One implementation, in the core, for every tab. Before you type, Search shows your
  recent searches and categories to browse (genres and moods, Spotify's own playlists first).
- **Find in a playlist** — A search box on every playlist, over the whole of it and not just what has
  loaded; playing a result plays the playlist from there.
- **Pick up where you left off** — A row on Home for the albums, playlists and radios you were partway
  through, showing `4/12 · Song Name` and resuming at the track and the minute you left. It keeps
  several at once; a song you skipped past does not qualify, and something you finished disappears.
- **What you have already heard** — Albums and playlists mark fully-listened tracks with a tick where
  the track number goes. It survives a playlist being edited.
- **Mixes on Home** — "Your mix" and "Discoveries", made on the device each day from what you play and
  like, on Spotify and YouTube Music together; and mixes from your past: this week in other years, and
  forgotten favourites.
- **AI DJ** — Automixes from your listening history in three modes: heuristic (offline,
  rule-based), an external OpenAI-compatible API, and **on-device** — Gemini Nano through Android's
  AICore, on the phone's NPU where it has one: offline, no key, nothing leaves the phone. One-tap
  moods (chill, focus, party, workout, happy, sad) and "more like" your most played artists.
  Settings shows the model's download, size and updates, and there is a **chat with Gemini Nano**
  that also drives the app: ask it to play, queue or find music, start a mix, pause or skip. Send it
  a photo of a cover and it names the album; "play it" plays it. The conversation never leaves the
  phone — only the search an action makes goes out, like any search in the app.
- **Listening metrics** — Every play kept, with no ceiling, in the core. Plays, time, streaks and
  per-artist records (bronze to platinum) by track, artist and album, against the previous period,
  with a full history. Imports Spotify's Extended and legacy `StreamingHistory*.json` exports, with
  deduplication.
- **Your year in music** — A Wrapped-style recap of any year from your history: minutes, top song,
  artist and album, your top fives with their covers and photos, when you listen, and a summary to
  share. Full-screen cards that move on by themselves, each with its song behind it, made ready while
  the recap opens. In December it waits for you on Home. What was playing comes back when it ends.
- **What you play in Spotify (optional)** — Adds what your account plays in Spotify's own apps, on any
  device, to these statistics. Spotify only remembers the last 50 songs, so it is asked while Rustify
  is open and, on Android, every couple of hours with it closed.
- **Keep Spotify up to date (optional)** — Spotify cannot be told about a song played elsewhere, but
  it does read your library. Switched on, once a day what you play most in Rustify goes to a private
  playlist in your account, and optionally the songs you play to the end again and again get a like
  and the artists you play most a follow, so Spotify's recommendations follow what you actually
  listen to. Automatic likes and follows can be undone at once. It does not count towards Spotify's
  history or Wrapped, and the setting says so.
- **Recent first** — Playlists and albums in the library ordered by when they last played in Rustify
  (or as added, or A–Z).
- **Song Radio** — Spotify's own radio for any track, without an account.
- **Private session** — Until you turn it off or close the app, nothing you play is kept or told: no history, no statistics, no
  scrobbling, no Discord, and friends do not see it.
- **A rest from a song** — Thirty days in which nothing automatic picks it, and it comes back on its own.
- **Music made with AI** — Mark its artists or skip them, by a public list the app downloads when you ask for it.
- **Blocklist** — Songs and artists you never want: the radio never adds them and the queue skips
  them. Chosen by hand, they still play.
- **Scrobbling** — To ListenBrainz and to Last.fm (with your own API key), queued while offline.
- **Discord** — What you are playing on your profile, with its cover, from the desktop app. Off until
  you turn it on in Settings.
- **Tempo** — The BPM of a local track, measured on the phone.
- **Likes that wait** — A like, a saved album or a followed artist shows at once and is kept until Spotify
  has it: with no connection, across restarts, or before you have connected an account at all.
- **Find anything** — One box, from any screen, for songs, settings, screens and actions.
- **Several songs at once** — Long-press one, tick the rest, and queue, like, download or add them together.
- **Play something like…** — Ask for it in your words ("quiet piano for reading", "something calm to drive at
  night") and it chooses among your songs by how they sound. A small neural network listens to each song once, on
  the device and with no connection; nothing is sent anywhere.
- **Sessions** — How many minutes, and from soft to loud, the other way round, or up and down again: your songs in
  order of energy, each going into the next on the beat and in key.
- **Map of your music** — Every song a point, the ones that sound alike side by side, from above or in 3D. Touch an area to go
  in among its covers, and a song to gather the ones that go with it, with those that mix well in green. Or draw a path and
  listen to it.
- **Goes well with** — For any song, the ones of yours that follow it best by key, tempo and what you play
  side by side; and *order so it flows* does it for the whole queue.
- **Blend** — Two people's tastes as one playlist: each shares a line of text, with no server in between.
- **Listening diary** — *You and this song* tells its story (first time, how often, its place among all of
  yours), a day in the calendar opens as the songs it had, and Home has a mix for this hour of the day.
- **Pinned to Home** — The albums, artists and playlists you choose, first thing on Home.
- **Local library** — Albums in disc and track order, told apart when two share a title; a folder view, M3U import and export, artist tags split on separators you
  choose, lyrics read from the file itself, and saved queues you can switch between.
- **Credits & recommendations** — Who wrote, played and produced a song; ten songs that fit any
  playlist, under it. Both from the public catalogue, no account needed.
- **Artist pages** — Top tracks, discography, fans also like, and *About*: monthly listeners, world
  rank, biography, the cities that listen most and upcoming concerts.
- **Coming soon** — Records that the artists you follow have announced, with their dates, from MusicBrainz.
- **This day, years ago** — On Home, what you were listening to one, two or five years ago today, as a list to play.
- **A playlist in a file** — As XSPF or JSON for other players, besides M3U and the DJ programs.
- **New Releases & full discographies** — Latest releases grouped by when they actually came out
  (Spotify gives dates at three precisions, and treating them alike puts a whole year on 1 January),
  plus a per-artist view of every track in release order.
- **What song is this?** — The microphone in Search, a Quick Settings tile or a shortcut. The core makes a
  fingerprint of what sounds and only that is sent, never the recording. With no network it is kept and
  asked about later. It can keep listening, and has a history.
- **Smart playlists** — Made of rules over what you play, and up to date each time you open them.
- **Listening calendar** — Your year, day by day, by the minutes you played.
- **Repeated songs** — Finds them in a playlist and removes the spare ones.
- **Bring your playlists** — From a Deezer or Apple Music link, a list of songs, or another app's CSV or
  M3U file; and take any playlist out as CSV.
- **Tag editor** — Title, artist, album and the rest of your local files.
- **Minigames** — Tundle, a song a day to name from its first second, with a streak that travels in your
  backup; and guessing your own songs.

</details>

<details>
<summary><b>Data and Sync</b></summary>

- **Your data, in a file you own** — Export everything Rustify keeps (chosen matches, what you were
  in the middle of, what you have listened to, installed add-ons) as one readable JSON file, and
  restore it here or on another phone. **It never contains a password or a session** — there is a
  list of what is deliberately left out, and a test that checks the file does not carry it.
- **Your own server instead of Drive** — `rustify-server` keeps the same copy for your devices, let in with a code; hears
  songs and takes voices out for the phone; and serves its music to any Subsonic player.
- **Google Drive backup/sync** — Bidirectional sync of matches, local playlists/favourites, the YTM
  library, metrics and *pick up where you left off*, through the private `appDataFolder`, on every
  platform. Merge is set-union + last-write-wins by date + metrics dedupe; removing a place leaves a
  dated tombstone so it does not come back from another device.
- **Local playlists** — Create, rename and manage playlists of local and YTM tracks, with mosaic
  covers from the first tracks.
- **State persistence** — Versioned schema with migrations, atomic temp-and-rename writes, debounced
  serialization. Playback position, queue, repeat, shuffle **and where the queue came from** all
  survive a restart.

</details>

<details>
<summary><b>Deep Linking and Sharing</b></summary>

- **One link parser** — Spotify tracks, albums, playlists and artists (including `/intl-XX/` routes),
  YouTube Music links, and clipboard paste, all read by the same code in the core. A song shared from
  inside a playlist opens the song.
- **Rustify wrapper links** — Share links on your own verified domain (`https://<host>/r/?s=<url>`)
  that open directly in Rustify via Android App Links, with a `rustify://` fallback. They are
  unwrapped by the same code that wraps them, older forms included.
- **Dual share** — "Share" sends the plain link; "Share as Rustify Link" appears as a second button
  when the toggle is on, and attaches the cover art.

</details>

<details>
<summary><b>Updates</b></summary>

- **In-app updater** — Checks GitHub Releases on demand or at startup, shows the changelog for every
  version you missed, downloads the build matching your device (the APK for your ABI, or the desktop
  package for your system and architecture), and lets you pick the installer. Only a file whose SHA-256
  is the one GitHub publishes is accepted, and on Android only one signed with Rustify's key.

</details>

<details>
<summary><b>Outside the App</b></summary>

- **Home-screen widget, Quick Settings tile and launcher shortcuts.**
- **On your wrist** — A Wear OS app: controls, words, the phone's library, and songs of its own for going out without
  the phone. See [On a Wear OS watch](#on-a-wear-os-watch).
- **Headphone button** — Two and three presses do what you choose.
- **AI agents (MCP, desktop)** — Turn it on in Settings and Claude, Cursor or any MCP client on the
  same computer can see what plays, search, queue, find music by how it sounds, seek, set the volume, read the lyrics and open links in
  the running Rustify (`Rustify --mcp` for stdio, or the loopback HTTP endpoint).
- **Floating player (desktop)** — A small one over every window, with the lyrics as they are sung, in three sizes. The big window waits in the tray meanwhile.
- **Volume (desktop and web)** — In the bar at the bottom and in the player, kept for the next time. In that bar the song's name
  opens its album and the artist's name their page.
- **Proxy** — SOCKS5 or HTTP, with a user and a password, for everything Rustify asks for: Spotify, search, songs, covers, lyrics,
  downloads and updates. If it does not answer, nothing goes out another way. Settings → Advanced; `--proxy` in `rustify-server`,
  `RUSTIFY_PROXY` in the terminal.
- **Keyboard shortcuts (desktop)** — Space to play or pause, the arrows for five seconds, and with Ctrl or ⌘
  the previous and next song and the volume.
- **Global shortcuts (desktop)** — Play, skip, volume, like and show the window from any other program, with the keys you
  choose. Off until you turn them on. On Windows, macOS and X11 Rustify takes the keys; under Wayland the desktop asks you
  (KDE, GNOME 48 and Hyprland do).
- **Drop it on the window (desktop)** — Files, folders, `.m3u` lists and links: play them, queue them, or keep the folder
  in your music.
- **Start with the computer (desktop)** — In the tray if you prefer. And the song's progress over the icon in the taskbar
  or the Dock.
- **Home Assistant** — Rustify as a device over your own MQTT broker: what plays, its cover, and the controls.
- **Orders from other apps** — Tasker and MacroDroid on Android, Shortcuts and Siri on iOS, the command line on a computer.
- **For streamers** — What plays, its cover and a page for OBS, as files in a folder.
- **Spotify's own web player (Windows)** — In a window of its own, with your account.
- **Lights** — Your keyboard's and computer's lights follow the beat, the cover's colours, or both: through
  OpenRGB on the desktop, and the lights Android lets an app use.

</details>

<details>
<summary><b>Interface and UX</b></summary>

- **Jetpack Compose + Material 3** — Reactive state via `StateFlow`, navigation over a manual stack
  with `SaveableStateHolder`. Synchronized auto-scrolling lyrics you can scroll ahead in by hand (Spotify's own when signed in,
  then LRCLIB and others, reorderable) with **on-device translation** line by line (ML Kit, offline
  once the model is downloaded),
  library management with bulk actions, pull-to-refresh, draggable queue reordering, swipe-to-queue
  and adaptive marquee scrolling.
- **Spotify Canvas** — Short looping muted videos behind the cover art and controls; tap to hide the
  UI and watch full-screen. The protobuf is decoded by hand in Rust, with no extra dependency.
- **Your colours** — The accent of your choice, the cover's or the system's, a black background, or a whole theme: some come with the app, others are sent
  by people ([how to add yours](themes/README.md)), and any can be opened from or saved to a small file.
- **Your size (desktop)** — Everything from 80 to 150 %, in Settings or with Ctrl and +, − or 0. The mouse wheel over the volume turns it up and down.
- **Lyrics word by word** — Filled in as they are sung, on the whole screen, with a tap to jump to a line. They stay for
  when there is no connection, a song can be found by a line of it, and you can write and time your own.
- **Karaoke** — A switch over the lyrics takes the voice out of the song playing, on the device, and leaves you a
  slider to bring back as much of it as you need. The first time it fetches its model (13 MB). A fast computer
  needs some fifteen seconds for a song; a phone, longer, and the song goes on playing meanwhile. The copy is kept, so
  the second time is at once. It uses some 600 MB of memory while it works, so phones with 2 GB are told that they
  cannot.
- **Furigana** — How each kanji is read, over it, in the lyrics of a Japanese song. On the device, without a connection.
- **A song by a verse** — Type a line you remember in the search: songs whose lyrics say it, with the line.
- **Lyrics for everybody** — The ones you time by hand can be given to LRCLIB, with one confirmation and no account.
- **Transitions by hand** — For any list: where one song is left, where the next comes in and how long both sound, over their waves and on the
  beat, listening to it as you go.
- **Discover** — New songs near the ones you play, half a minute of each from its chorus when it is known: swipe up for the next, keep it, or ask
  for less like it.
- **Lyrics cards** — Choose some lines and share them as a picture.
- **Visualiser** — Moves with the song's own beat and takes the colours of its chords and cover.
- **Undo** — A song taken out of the queue comes back with one tap.

</details>

<details>
<summary><b>Developer and Diagnostics</b></summary>

- **Audio lab** — Settings → Advanced: waveform, spectrum, spectrogram (log or mel) and the **key**
  of what is playing. The FFT and the matrix product behind them have hand-written kernels for each
  ARM generation — NEON, SVE2, BF16 and **SME**, the matrix unit of armv9.2 — chosen at runtime by
  what the processor reports and by which one is measured fastest on it. The lab shows them and times
  each: on a Snapdragon 8 Elite Gen 5, SME computes the key's matrix product 9× faster than NEON.
- **In-app log capture** — Real-time `logcat` with colour-coded levels, tag/level filtering,
  autoscroll and export. Persisted to `filesDir`, so it survives a crash.
- **Tests** — Over 700 in the Rust engine (unit and end-to-end; clippy-clean and enforced in CI), 43
  in `rustify-server`, and about 600 in Kotlin across the app, the shared code and the shared
  interface — the common ones run on the JVM and on iOS too. `scripts/test.ps1` runs the engine and
  the app; CI runs every platform's.
- **Baseline profiles** — Faster startup via Jetpack ProfileInstaller.
- **Twelve languages** — English, Spanish, Brazilian Portuguese, French, German, Italian, Polish, Turkish,
  Indonesian, Russian, Japanese and Simplified Chinese, for the interface and the DJ's voice. Corrections from native speakers are
  welcome.
- **Report a problem** — From the app, after a crash or whenever you like. You see everything before it is
  sent; passwords and keys are taken out.

</details>

---

## Architecture

Rustify is a Kotlin app over a Rust engine, and the split is deliberate: everything that is a
*decision* — what a link means, which audio matches which track, what "previous" does, whether a
failure is worth retrying — lives in the core, in one place, testable without a phone. Kotlin keeps
what is genuinely each platform's.

The 3.x series made the engine stop assuming it runs on Android; the 5.x series used that to bring
the same app to Windows, Linux, macOS, iOS and the web:

| Piece | What it is |
| --- | --- |
| `core_engine/` | The Rust core. One JSON dispatcher, reached by JNI from Android and the desktop and by a C ABI (`include/rustify.h`) from iOS and the server. |
| `shared/` | Kotlin Multiplatform: models, the bridge to the core (`NativeEngine`), the queue player for the platforms that use the core's audio engine. |
| `sharedUi/` | Compose Multiplatform: the screens and `RustifyApp`, the root every platform draws. What only one platform can do goes behind four seams — `PlayerController`, `AppPlatform`, `AppServices`, `AppShell`. |
| `app/` | Android: Media3, Android Auto, widgets, the DSP offload, Gemini Nano. |
| `wear/` | The watch: Compose for Wear OS over `:shared`, joined to the phone by Google's Data Layer. No core of its own. |
| `desktopApp/` | Windows, Linux and macOS: a JVM app with jpackage installers, and `login/`, the Spotify sign-in window over the system webview (wry + tao). |
| `terminalApp/` | `rustify-tui`: the desktop's player and services drawn on a terminal (Mosaic, Compose's runtime over text cells), packaged with its own Java. |
| `iosApp/` | The iOS host (XcodeGen), embedding the shared interface as a framework. |
| `server/` | `rustify-server`: the core behind an HTTP API (axum), the web build of `sharedUi` (Kotlin/Wasm) as static files, and the sessions in front of both. |

### 1. The core engine (Rust)

`core_engine/`, compiled to `libcore_engine.so`:

| Module | What lives there |
| --- | --- |
| `env/` | The platform boundary: HTTP, storage, clock, background work, logging. `android.rs` is the only place `reqwest` appears; `mock.rs` is what makes the engine testable with no network; `schema.rs` versions everything persisted. |
| `spotify/` | The web client — GraphQL query hashes kept current, `sp_dc` session, token refresh, `Retry-After` — plus album, artist, playlist, track, search, browse, user, and the hand-rolled Canvas protobuf. |
| `youtube/` | RustyPipe 0.11 for YouTube Music, and a general YouTube scraper for the "find alternatives" dialog and the Explore tab. |
| `audio/` | Deezer's Blowfish/CBC stripe scheme. |
| `server/` | The local streaming server: disk cache, range requests, handles, the decrypt-in-transit proxy, and `lan.rs` — the single place that binds a real network interface. |
| `plugin/` | Other people's WebAssembly, run by an interpreter with no way out but what it was given. |
| `voice/`, `nn.rs`, `feel.rs`, `insight.rs`, `sounds/` | Hearing a song: its parts, beat, chords, mood, and what sounds like it. |
| `cores.rs` | How many processors to use for what, by how fast each is and the memory left. |
| `addon/` | The add-on protocol and its host security: resolve the name, judge every address it resolves to, pin the connection to what was approved. |
| `matcher/` | `algorithm.rs` matches a Spotify track to an audio source; `local.rs` matches it to a file on your phone. |
| `search/` | Accent-folding index and query, shared by every list in the app. |
| `player/` | The queue reducer: next, previous, repeat, end of queue. |
| `home.rs`, `dav.rs`, `far.rs` | Home Assistant by MQTT, music by WebDAV, and what is asked of one's own server. |
| `links/` | Every link shape Rustify reads or writes. |
| `listened/` | "Already heard" as a bitfield that survives a playlist being edited. |
| `calendar/` | Release dates at the three precisions Spotify actually returns. |
| `feeds/` | Internet radio and podcasts: search, charts, feeds, OPML. |
| `recognize.rs` | The fingerprint behind "what song is this?". |
| `metrics/`, `games/` | Statistics, smart playlists, the recap; the rules of the minigames. |
| `chromecast.rs` | Finding and driving Chromecasts (DLNA is in `shared/`). |
| `lights.rs`, `alarm.rs`, `playlists.rs` | What each light shows, when the alarm rings, playlists from elsewhere. |
| `export/` | The user-owned data export, and the deny-list of what must never be in it. |
| `types/id.rs` | `TrackId` / `PlaylistId` — content identity as a type rather than a string. |
| `errors.rs` | What kind of failure it was: `auth`, `rateLimited`, `transient`, `permanent`. |
| `adblock_engine.rs` | Brave's adblock-rust, parsing EasyList / uBO syntax for the in-app web player. |
| `dispatch.rs`, `request.rs` | The core's API: a method by name, its arguments and its answer as JSON, the same on every platform. |
| `jni_bridge.rs`, `ffi.rs` | The ways into it: JNI for Android and the desktop, a C ABI for iOS and `rustify-server`. |
| `engine/` | The audio engine for the platforms without Media3: decoding (Symphonia), output (cpal), and the effects. |

Five things the core is built on, each of them the answer to a bug that shipped:

- **Content identity is a type.** A track id is never inspected with `startsWith` or split on `:`.
  Two shipped crashes came from doing that by hand, and both are now unrepresentable. The Kotlin and
  Rust codecs are pinned by tests covering the same cases on each side.
- **Nothing touches the platform directly.** No `reqwest`, no filesystem, no clock outside `Env`.
  That is what a second platform would implement, and what `MockEnv` replaces in tests.
- **A JNI call blocks the thread that makes it.** So the rule lives in the API: anything that can
  touch the network or the disk is `suspend` over `Dispatchers.IO`, and the blocking `external fun`
  underneath it is private. No lock is ever held across an `.await` — that was a real ANR.
- **Failure kind travels as a field, not as prose.** The engine knows whether a failure was auth,
  rate limiting, transport, or final; flattening that into a sentence and recovering it with a regex
  is one rewording away from silently breaking every retry.
- **Persisted state is versioned.** New shape, new migration step — never a stored shape changed in
  place.

### 2. The Android client (Kotlin)

`app/`, handling the experience and the OS integration:

- **UI layer** — Jetpack Compose and Material 3 throughout, unidirectional state over `StateFlow`.
- **Playback service** — `AudioPlayerService` owns the `ExoPlayer` instance, the URL cache and its
  expiry, the retry logic, and the cast session when there is one.
- **Media session** — `RustifyForegroundService`, a Media3 `MediaLibraryService` bound to the lock
  screen and Bluetooth controls, exposing the browsable tree Android Auto reads.
- **Audio chain** — `AudioSourceChain`, the provider chain with configurable order and per-provider
  timeouts, shared by playback and downloads.
- **Bridge layer** — `bridge/` is the Kotlin half of every core contract: `TrackRef`, `LocalMatcher`,
  `PlayerQueue`, `SpotifyRepository` and the rest.
- **Google Drive sync** — Browser-based OAuth (PKCE, AppAuth) with the `drive.appdata` scope, over
  OkHttp and REST v3.

### 3. Casting, and the doors that are opened on purpose

Casting is the only feature that binds anything to a real network interface, and four independent
things hold it together: nothing is open until a cast session starts; the bind is to **one interface
address**, never `0.0.0.0` (the core refuses that, and refuses loopback too); every accepted
connection's peer address is checked against the one device being cast to, before a byte is read; and
it closes on stop, on failure, and when the switch goes off.

Two honest limits: the phone is the source, so if it sleeps or leaves the wifi the music stops — this
is not Spotify Connect — and networks that isolate clients from one another (hotels, cafés) make it
impossible.

`rustify-server` is the second door, and exists to be reached: loopback by default, a session in
front of everything, and every core method that takes a path or opens a port refused from the
browser. A page opened at the server's own machine needs nothing (the connection, the `Host` and the
browser all have to say so); anything else needs the account.

The desktop's MCP endpoint for AI agents is not a door to the network: off until Settings turns it on,
bound to 127.0.0.1, every request needs a token only your user can read, and a request with a
non-loopback `Host` or a web page's `Origin` is refused before the token is looked at.

### 4. What deliberately stays in Kotlin

Not everything belongs in the core, and the line is drawn on purpose. Shuffle stays in Kotlin because
the ordering is Rustify's own — a hand-queued block keeps its place behind the current track — and
the reducer refuses to hold a random source at all. Local music is deliberately **not** routed
through the local server: it already plays, and HTTP would add a hop, a port and a token to something
with no problem.

---

## Performance

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="tools/perf/performance-dark.svg">
  <img alt="Bar charts of the time and memory each part of Rustify takes, in 5.9.0 and 5.9.2" src="tools/perf/performance-light.svg">
</picture>

Medians of several runs with the machine otherwise idle; a single bar is a part that did not change. The
phone is an emulator, so read its seconds as a comparison between versions and not as what yours will
take. To measure again:

```bash
cd core_engine && cargo test --release --features mock-env --test perf -- --ignored --nocapture --test-threads=1
python tools/perf/android.py <serial> start   # also: screens, scan, memory
python tools/perf/chart.py                    # redraws the chart from tools/perf/results.json
```

---

## Building

### Prerequisites
- **JDK 21** and the **Rust toolchain** (`rustup`), for everything.
- **Android**: Android Studio (or the SDK), the **NDK**, and `cargo-ndk`:
  ```bash
  rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
  cargo install cargo-ndk
  ```
- **Linux desktop**: `libasound2-dev libdbus-1-dev pkg-config libwebkit2gtk-4.1-dev libgtk-3-dev`
  (and `rpm` to make the `.rpm`).
- **iOS**: a Mac with Xcode, `brew install xcodegen`, and the iOS Rust targets
  (`aarch64-apple-ios`, `aarch64-apple-ios-sim`).

The desktop and the web are opt-in Gradle properties, so an Android build never configures them. In
PowerShell, quote them (`"-Prustify.desktop=true"`).

### Android
`build.gradle.kts` invokes `cargo-ndk` to compile the Rust core before packaging the APKs (one per
ABI).

```bash
./gradlew assembleDebug        # debug
./gradlew assembleBenchmark    # release build (R8) under the debug key, installs beside the real app
./gradlew assembleRelease      # release
```

#### Google Drive in your own build

- **Through Google Play Services it works only in the official releases.** Google checks the key an app is
  signed with, and your build carries another one.
- **Through the browser it works in any build**, on every platform, with an OAuth client of your own: create
  one in the Google Cloud console with the Drive API on, and put `drive_appauth_client_id` and
  `drive_appauth_client_secret` in `local.properties` (or `DRIVE_APPAUTH_CLIENT_ID` /
  `DRIVE_APPAUTH_CLIENT_SECRET` in the environment).
- Without them the build has no Drive and everything else is the same. Your data can still be exported to a file from Settings.

### Windows, Linux, macOS

```bash
./gradlew -Prustify.desktop=true :desktopApp:run                              # run it
./gradlew -Prustify.desktop=true :desktopApp:packageDistributionForCurrentOS  # .msi/.exe, .deb/.rpm/AppImage or .dmg
```

The build compiles the core (`desktop-audio`) and the sign-in window for the host it runs on;
jpackage cannot cross-build, so each format is made on its own system.

The terminal one: `./gradlew -Prustify.desktop=true :terminalApp:terminalPackage` leaves it in
`terminalApp/build/terminal/rustify-tui`, and `tools/terminal/try-package.sh` opens it and gives it orders.

### iOS

```bash
tools/ios/build-core.sh     # the core as a static library, once per core change
cd iosApp && xcodegen generate && open Rustify.xcodeproj
```

Xcode builds the Kotlin side itself (the shared interface as a framework) in a pre-build step.

### Web and `rustify-server`

```bash
./gradlew -Prustify.web=true :sharedUi:wasmJsBrowserDistribution
cd server && cargo build --release
RUSTIFY_WEB_ROOT=../sharedUi/build/dist/wasmJs/productionExecutable target/release/rustify-server
```

### Tests

```powershell
pwsh scripts/test.ps1              # engine and app
pwsh scripts/test.ps1 -Rust        # engine only
pwsh scripts/test.ps1 -Kotlin      # app only
pwsh scripts/coverage.ps1          # engine coverage
./gradlew "-Prustify.desktop=true" :sharedUi:desktopTest   # shared interface, against the real core
cd server; cargo test              # rustify-server
```

Worth knowing: `assembleRelease` does not build the test sources, and the Gradle build never invokes
`cargo test`. Run the script.

### Sideloading with AOT optimization
The release APK embeds its baseline profiles (`assets/dexopt/baseline.prof`) for background
optimization. To force immediate AOT compilation, install the APK alongside its Dex Metadata (`.dm`):

```bash
# ARM64 devices
adb install-multiple app/build/outputs/apk/release/app-arm64-v8a-release.apk app/build/outputs/apk/release/baselineProfiles/0/app-arm64-v8a-release.dm

# 32-bit ARM devices
adb install-multiple app/build/outputs/apk/release/app-armeabi-v7a-release.apk app/build/outputs/apk/release/baselineProfiles/0/app-armeabi-v7a-release.dm

# x86_64 emulators
adb install-multiple app/build/outputs/apk/release/app-x86_64-release.apk app/build/outputs/apk/release/baselineProfiles/0/app-x86_64-release.dm
```

> `baselineProfiles/0/` holds the profile for API 31 and above, `1/` the one for API 28-30. These come
> out of Gradle's output directory: Android Studio's signed-APK wizard writes to `app/release/` instead
> and does not copy the `.dm` files there.

---

## Contributing

Contributions are welcome — open an Issue or a Pull Request. A few things worth knowing before you
start:

- Changes to the Rust core must compile for Android's three ABIs and the desktop, and the suites
  should pass (`pwsh scripts/test.ps1`, plus `:sharedUi:desktopTest` for the shared interface).
  CI builds and tests every platform, iOS included; `cargo clippy -- -D warnings` is enforced.
- **A screen is written once**, in `sharedUi/`. Nothing Android, JVM or `org.json` in `commonMain`;
  what only one platform can do goes behind one of the four seams, and a platform that lacks a
  feature says so (`can(...)`) rather than showing a button that does nothing.
- **A new core capability is two places**: an arm in `core_engine/src/request.rs` (with `METHODS` and
  `rustify.h`) and a `suspend` function in `CoreRequests.kt`. Every platform has it then. A method
  that takes a path must also be refused from the browser in `server/` (`core::vet`).
- Several contracts are deliberately stated in two languages — track ids, error kinds, the wire
  models, the Deezer stripe scheme — and each is pinned by tests covering the same cases on both
  sides. If you change one half, change the test on the other.
- Strings live in `composeResources`, in twelve languages; placeholders are positional (`%1$s`).
- The website is `site/`, plain files with no build step: `node tools/site/build.mjs build/site` puts it together.

---

## Support

Rustify is made in spare time and given away. If it is useful to you, you can
[buy me a coffee on Ko-fi](https://ko-fi.com/pablosoage) or
[sponsor me on GitHub](https://github.com/sponsors/PabloSoage). Nothing is locked behind it.

[![Ko-fi](https://img.shields.io/badge/Ko--fi-FF6433?style=for-the-badge&logo=kofi&logoColor=white)](https://ko-fi.com/pablosoage)
[![GitHub Sponsors](https://img.shields.io/badge/GitHub_Sponsors-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/PabloSoage)

---

## Acknowledgements

- Karaoke runs [SCNet](https://github.com/starrytong/SCNet) (Weinan Tong and others, MIT) as converted by
  [audiojs](https://huggingface.co/audiojs/scnet), and the songs are heard by [musicnn](https://github.com/jordipons/musicnn)
  (Jordi Pons, ISC). Both run on [rten](https://github.com/robertknight/rten).
- The app icon uses the logo of the
  [Lightkeepers](https://genshin-impact.fandom.com/wiki/Lightkeepers) from Genshin Impact.

---

## License

Copyright (C) 2026 Pablo Soage Rodas

This program is free software: you can redistribute it and/or modify it under the terms of the **GNU
General Public License v3.0** as published by the Free Software Foundation.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the `LICENSE`
file for more details.

You should have received a copy of the GNU General Public License along with this program. If not,
see https://www.gnu.org/licenses/.
