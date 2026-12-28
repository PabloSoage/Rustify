"""Checks what `feel.rs` hears against songs whose genre is known, and prints the numbers it is calibrated with.

    cargo build --release --example feel_probe      (in core_engine/)
    python tools/feel/calibrate.py path/to/feel_probe folder

The folder holds one folder per genre with mono 22,050 Hz recordings in it (GTZAN has that shape).
"""
import pathlib, re, subprocess, sys, tempfile
from concurrent.futures import ThreadPoolExecutor

import numpy as np
import soundfile as sf

probe, songs = sys.argv[1], pathlib.Path(sys.argv[2])
genres = sorted(p.name for p in songs.iterdir() if p.is_dir())
source = (pathlib.Path(__file__).parents[2] / 'core_engine/src/feel.rs').read_text(encoding='utf8')
tags = re.findall(r'"([^"]+)"', source[source.index('pub const TAGS'):source.index('];')])

with tempfile.TemporaryDirectory() as raw:
    files, label = [], []
    for g, genre in enumerate(genres):
        for path in sorted((songs / genre).iterdir()):
            samples, rate = sf.read(path, dtype='float32')
            assert rate == 22050, path
            out = f'{raw}/{len(files)}.f32'
            (samples if samples.ndim == 1 else samples.mean(1)).tofile(out)
            files.append(out)
            label.append(g)
    hear = lambda some: subprocess.run([probe, '22050', *some], capture_output=True, text=True, check=True).stdout.strip().split('\n')
    with ThreadPoolExecutor() as pool:
        lines = sum(pool.map(hear, [files[i:i + 60] for i in range(0, len(files), 60)]), [])

heard, label = np.array([[float(v) for v in line.split()] for line in lines], np.float32), np.array(label)
z = (heard - heard.mean(0)) / heard.std(0)


def nearest(z, k=5):
    """How often the genre of a song is that of most of the five closest to it."""
    n = z / np.linalg.norm(z, axis=1, keepdims=True)
    like = n @ n.T
    np.fill_diagonal(like, -9)
    near = np.argsort(-like, 1)[:, :k]
    return np.mean([np.bincount(label[i], minlength=len(genres)).argmax() == l for i, l in zip(near, label)])


print(f'{len(z)} songs; same genre as the nearest five: {nearest(z):.3f}, as the core keeps them: '
      f'{nearest(np.clip(np.round(z * 32), -127, 127) / 32):.3f}')
for g, genre in enumerate(genres):
    mean = z[label == g].mean(0)
    print(genre, [(tags[i], round(float(mean[i]), 1)) for i in np.argsort(-mean)[:7]])
print('mean', ', '.join(f'{v:.2f}' for v in heard.mean(0)))
print('std', ', '.join(f'{v:.2f}' for v in heard.std(0)))
