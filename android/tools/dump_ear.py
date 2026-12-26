"""The desktop's fingerprint of a made-up sound (recognise.even, recognise.peaks), for EarPrintTest. dump_ear.py [mild-lyrics folder]"""
import math, os, sys
sys.path.insert(0, os.path.join(sys.argv[1] if len(sys.argv) > 1 else os.path.expanduser("~/mild-lyrics"), "mild-lyrics"))
import numpy as np
from music import recognise as R

SR, SECS = 16000, 6


def sound():
    """Chords that change twice a second, under bursts of a gliding tone and a little noise."""
    out, seed = [], 12345
    for i in range(SR * SECS):
        t = i / SR
        chord = int(t * 2)
        v = sum(0.02 * math.sin(2 * math.pi * (220 * 2 ** (((chord * 5 + k * 4) % 24) / 12)) * (k + 1) * t) for k in range(4))
        talk = 0.4 * max(0.0, math.sin(2 * math.pi * 2.3 * t)) ** 2
        v += talk * sum(math.sin(2 * math.pi * h * (140 * t + 6 * math.sin(2 * math.pi * 0.9 * t))) / h for h in range(1, 12)) / 3
        seed = (seed * 1103515245 + 12345) % 2 ** 31
        v += (seed / 2 ** 31 - 0.5) * 0.004
        out.append(v)
    return np.array(out, np.float32)


x = sound()
to = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../player/src/test/resources/earprint.txt")
os.makedirs(os.path.dirname(to), exist_ok=True)
y = R.even(x)
with open(to, "w") as f:
    for name, s in (("plain", x), ("even", y)):
        for band, ps in sorted(R.peaks(s).items()):
            for p in ps:
                print(name, band, *p, file=f)
    print("sound", *(f"{v:.6f}" for v in y[::997]), file=f)
print(sum(1 for _ in open(to)), "lines")
