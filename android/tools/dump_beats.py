#!/usr/bin/env python3
"""The desktop editor's beat grid of a few made-up songs, for BeatsTest.
Usage: python3 android/tools/dump_beats.py [<desktop checkout>]"""
import json
import pathlib
import sys

import numpy as np

HERE = pathlib.Path(__file__).resolve().parents[1]
DESK = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path.home() / "mild-lyrics"
OUT = HERE / "player/src/test/resources/goldens"
sys.path[:0] = [str(DESK), str(DESK / "mild-lyrics")]
from editor.audio import beats as B       # noqa: E402

rng = np.random.default_rng(7)


def hit(n, f, fall, noise=0.0):
    t = np.arange(n) / B.SR
    return np.exp(-t / fall) * ((1 - noise) * np.sin(2 * np.pi * f * t) + noise * rng.standard_normal(n))


def song(secs, bpm, parts, lead=0.0):
    x = 0.002 * rng.standard_normal(int(secs * B.SR))
    for f, fall, noise, level, off in parts:
        h, t = hit(int(0.2 * B.SR), f, fall, noise), lead + off * 60 / bpm
        while t < secs - 0.3:
            i = int(t * B.SR)
            x[i:i + len(h)] += level * h
            t += 60 / bpm
    return x


SONGS = {
    "clicks150": song(16, 150, [(1500, 0.01, 0.5, 0.6, 0)]),
    "kick_and_hat": song(20, 124, [(60, 0.08, 0, 0.6, 0), (6000, 0.02, 0.95, 0.25, 0.5)], 0.7),
    "slow": song(24, 72, [(70, 0.1, 0, 0.5, 0), (2500, 0.05, 0.6, 0.3, 0)], 2.0),
    "noise": 0.1 * rng.standard_normal(8 * B.SR),
    "short": song(3, 120, [(1000, 0.02, 0.3, 0.5, 0)]),
    "silence": np.zeros(8 * B.SR),
}
OUT.mkdir(parents=True, exist_ok=True)
rows = {}
for name, x in SONGS.items():
    pcm = (np.clip(x, -1, 1) * 32767).astype("<i2")
    (OUT / f"beats-{name}.s16").write_bytes(pcm.tobytes())
    beats, bpm = B.track((pcm / 32768).astype("float32"))
    rows[name] = {"beats": [round(float(b), 6) for b in beats], "bpm": round(float(bpm), 4),
                  "half": [round(float(b), 6) for b in B.grid(beats, 2)]}
    print(f"  {name}: {len(beats)} beats, {bpm:.2f} bpm")
(OUT / "beats.json").write_text(json.dumps(rows))
