#!/usr/bin/env python3
"""A small library nobody wrote, for the walkthrough's local music: sixteen songs of four kinds, synthesised here, with
their tags, a cover and one with its words. Nothing but Python: the runner has no ffmpeg.

    demo-songs.py FOLDER
"""
import array, colorsys, math, os, random, struct, sys, zlib

RATE, SECONDS = 22050, 32
SONGS = {
    "drone": [("Mira Solvang", "Winter Echoes", ["Silent Harbor", "Amber Ocean", "Distant Letters", "Glass Morning"])],
    "dance": [("Velvet Mirrors", "Neon Avenue", ["Electric Skies", "Midnight Machine", "Golden Signals", "Broken Mirrors"])],
    "pluck": [("June Prairie", "Quiet Highway", ["Paper Lanterns", "Falling Garden", "Copper River", "Northern Dust"])],
    "noise": [("Iron Hollow", "Burning Horizon", ["Crimson Embers", "Restless Shadows", "Hollow Satellites", "Wild Machine"])],
}
SUNG = ("Juno Vale", "Slow Weather", "Harbour Lights")
WORDS = ["walking home along the harbour lights", "counting every window on the way", "silver letters nobody will send",
         "until the morning finds the bay", "and the tide keeps time for me", "slow and steady, slow and free"]


def sound(kind, seed):
    r = random.Random(seed)
    root, minor = r.choice([48, 50, 52, 53, 55, 57]), r.random() < 0.5
    beat = 60 / {"drone": 62, "dance": 124, "pluck": 88, "noise": 152, "sung": 96}[kind] * r.uniform(0.96, 1.04)
    turns = r.choice([[0, 5, 3, 4], [0, 3, 4, 0], [0, 4, 5, 3]])
    scale = [0, 2, 3, 5, 7, 8, 10] if minor else [0, 2, 4, 5, 7, 9, 11]
    hz = lambda step: 440 * 2 ** ((root + scale[step % 7] + 12 * (step // 7) - 69) / 12)
    mix = [0.0] * (RATE * SECONDS)

    def note(at, length, f, level, shape, decay):
        first = int(at * RATE)
        for i in range(min(int(length * RATE), len(mix) - first)):
            t = i / RATE
            wave = shape(f * t % 1.0, t)
            mix[first + i] += level * wave * min(1, t * 60, (length - t) * 30) * math.exp(-t * decay)

    sine = lambda p, _: math.sin(2 * math.pi * p)
    saw = lambda p, _: 2 * p - 1
    soft = lambda p, _: math.sin(2 * math.pi * p) + 0.4 * math.sin(4 * math.pi * p) + 0.2 * math.sin(6 * math.pi * p)
    voice = lambda p, t: soft((p + 0.02 * math.sin(2 * math.pi * 5.5 * t)) % 1, t)
    harsh = lambda p, _: max(-0.6, min(0.6, 3 * (2 * p - 1)))
    hiss = lambda p, _: r.uniform(-1, 1)
    kick = lambda p, t: math.sin(2 * math.pi * 55 * t + 6 * (1 - math.exp(-t * 40)))
    for b in range(int(SECONDS / beat)):
        at, chord = b * beat, turns[b // 4 % 4]
        if kind == "drone" and b % 4 == 0:
            for n in (0, 2, 4, 7): note(at, 4 * beat, hz(chord + n), 0.12, sine, 0.15)
        if kind == "dance":
            note(at, 0.25, 1, 0.55, kick, 12); note(at + beat / 2, 0.05, 1, 0.16, hiss, 50)
            for n in (0, 2, 4): note(at + beat / 2, beat / 2, hz(chord + n + 7), 0.07, saw, 6)
            note(at, beat / 2, hz(chord) / 2, 0.22, saw, 3)
        if kind in ("pluck", "sung"):
            for k, n in enumerate((0, 4, 7, 4)): note(at + k * beat / 4, 0.7, hz(chord + n), 0.16, soft, 5)
        if kind == "noise":
            note(at, 0.12, 1, 0.5, kick, 18); note(at + beat / 2, 0.12, 1, 0.35, hiss, 22)
            for k in range(4): note(at + k * beat / 4, beat / 4, hz(chord) / 2, 0.22, harsh, 1); note(at + k * beat / 4, beat / 4, hz(chord + 4) / 2, 0.18, harsh, 1)
        if kind == "sung" and b % 8 < 6: note(at, beat, hz(chord + r.choice([7, 9, 11])), 0.3, voice, 0.5)
    top = max(map(abs, mix)) or 1
    return array.array("h", (int(26000 * v / top) for v in mix)).tobytes()


def cover(seed):
    r = random.Random(seed); n, h = 300, r.random()
    ink = lambda d, s, v: bytes(int(255 * c) for c in colorsys.hsv_to_rgb((h + d) % 1, s, v))
    rows = []
    for y in range(n):
        base, disc, bar = ink(0.08 * y / n, 0.75, 0.25 + 0.55 * y / n), ink(0.12, 0.45, 1), ink(0.02, 0.8, 0.45)
        line = bar if y > 200 and y // 9 % 2 else base
        half = math.sqrt(max(0, 65 ** 2 - (y - 120) ** 2))
        rows.append(b"\0" + b"".join(disc if abs(x - 150) < half else line for x in range(n)))
    chunk = lambda k, d: struct.pack(">I", len(d)) + k + d + struct.pack(">I", zlib.crc32(k + d))
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 2, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(b"".join(rows))) + chunk(b"IEND", b"")


def tags(artist, album, title, number, picture):
    frame = lambda k, d: k + struct.pack(">I", len(d)) + b"\0\0" + d
    text = lambda k, v: frame(k, b"\0" + v.encode("latin-1"))
    body = text(b"TIT2", title) + text(b"TPE1", artist) + text(b"TALB", album) + text(b"TRCK", str(number)) + frame(b"APIC", b"\0image/png\0\3\0" + picture)
    size = bytes(len(body) >> s & 0x7F for s in (21, 14, 7, 0))
    return b"ID3\3\0\0" + size + body


def write(folder, kind, artist, album, title, number, seed, picture):
    chunk = lambda k, d: k + struct.pack("<I", len(d)) + d + b"\0" * (len(d) % 2)
    body = chunk(b"fmt ", struct.pack("<HHIIHH", 1, 1, RATE, RATE * 2, 2, 16)) + chunk(b"data", sound(kind, seed)) + chunk(b"id3 ", tags(artist, album, title, number, picture))
    with open(os.path.join(folder, title + ".wav"), "wb") as f:
        f.write(b"RIFF" + struct.pack("<I", len(body) + 4) + b"WAVE" + body)


def main(folder):
    seed = 0
    for kind, records in SONGS.items():
        for artist, album, titles in records:
            picture = cover(album)
            for number, title in enumerate(titles, 1):
                seed += 1
                write(folder, kind, artist, album, title, number, seed, picture)
    artist, album, title = SUNG
    write(folder, "sung", artist, album, title, 1, 99, cover(album))
    with open(os.path.join(folder, title + ".lrc"), "w", encoding="utf-8") as f:
        f.writelines(f"[00:{2 + 5 * i:02}.00]{line}\n" for i, line in enumerate(WORDS))


if __name__ == "__main__":
    main(sys.argv[1])
