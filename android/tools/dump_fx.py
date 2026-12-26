"""The desktop's Stereo Enhancer on one piece of sound, setting by setting, for ChainTest.

Usage: python3 android/tools/dump_fx.py <desktop checkout> android/player/src/test/resources/goldens/fx.json"""
import base64
import json
import pathlib
import subprocess
import sys

import numpy as np

desk, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
sys.path.insert(0, str(desk / "mild-lyrics"))
from sound import enhancer as E  # noqa: E402

RATE, N = 48000, 512 * 40
rng = np.random.default_rng(3)
t = np.arange(N) / RATE
noise = rng.standard_normal((N, 2)) * 0.05
x = np.stack([0.3 * np.sin(2 * np.pi * 90 * t) + 0.15 * np.sin(2 * np.pi * 1200 * t), 0.25 * np.sin(2 * np.pi * 90 * t + 0.4)
              + 0.1 * np.sin(2 * np.pi * 5200 * t)], 1) + noise
x[N // 2:N // 2 + 3000] *= 2.6                      # a loud part: the compressor and limiter have work
mono = np.repeat(x[:, :1], 2, 1)
b64 = lambda a: base64.b64encode(np.asarray(a, np.float32).tobytes()).decode()   # noqa: E731

CASES = {
    "flat": {}, "eq": {"bands": [6, 5, 4, 2, 0, -3, 0, 2, 4, -6], "preamp": -3}, "eq15": {"bands": [1, -2, 3] * 5, "bass": 5, "clarity": 4},
    "harmonics": {"bass_harm": 0.8, "excite": 0.7}, "comp": {"comp": 0.7}, "wide": {"width": 1.6, "width_top": 1.3, "centre": 2},
    "narrow": {"width": 0.4, "bass_mono": False}, "swap": {"swap": True, "balance": 0.3}, "mono": {"mono": True, "balance": -0.4},
    "speakers": {"speakers": 0.9}, "loud": {"preamp": 9}, "room": {"room": "room", "room_mix": 0.4},
}
cases = []


def go(name, state, inp, change=None):
    c = E.Chain(RATE, E.State.from_dict({"on": True, **state}))
    made = []
    for i in range(0, N, 512):
        if change and i == 512 * 12:
            c.set_state(E.State.from_dict({"on": True, **change}))
        made.append(c.process(inp[i:i + 512].astype(np.float32)))
    cases.append({"name": name, "state": state, "change": change, "mono": inp is mono, "out": b64(np.concatenate(made))})


for name, st in CASES.items():
    go(name, st, x)
go("mono song", {"mono_widen": 0.8}, mono)
go("changed", {"bands": [4] * 10, "width": 0.5}, x, {"bands": [-4] * 10, "width": 1.5, "speakers": 0.5, "comp": 0.4})

# Headphone sound: ffmpeg's filters, as gapless_player hands them over (its limiter left off).
hrir = desk / "mild-lyrics" / "hrtf" / "kemar-crossfeed-48k.wav"
quiet = (x * 0.3).astype(np.float32)
for name, args in (("crossfeed", ["-af", "crossfeed=strength=0.25"]),
                   ("spatial", ["-i", str(hrir), "-filter_complex", "[0:a:0]aformat=channel_layouts=stereo[s];"
                                "[s][1:a]headphone=map=FL|FR:hrir=multich:gain=5.7[o]", "-map", "[o]"])):
    head, tail = args[:2] if name == "spatial" else [], args[2:] if name == "spatial" else args
    got = subprocess.run(["ffmpeg", "-v", "error", "-f", "f32le", "-ar", str(RATE), "-ac", "2", "-i", "pipe:0", *head, *tail,
                          "-f", "f32le", "-ar", str(RATE), "-ac", "2", "pipe:1"], input=quiet.tobytes(), capture_output=True, check=True).stdout
    cases.append({"name": name, "space": name, "state": {}, "quiet": True, "out": b64(np.frombuffer(got, np.float32)[:2 * N])})
ir = E.room_ir("room", RATE)
f, db = E.response(E.State.from_dict(CASES["eq15"]), RATE, 64)
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(json.dumps({"rate": RATE, "x": b64(x), "cases": cases, "room": [b64(ir[:, 0]), b64(ir[:, 1])],
                           "response": [round(float(v), 6) for v in db], "to15": E.resample_bands([6, 5, 4, 2, 0, 0, 1, -2, 3, 1], 15),
                           "presets": {k: E.apply_preset(E.State(), v).to_dict() for k, v in E.PRESETS.items()}}))
print(len(cases), "cases of", N, "frames")
