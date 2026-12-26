"""The desktop's NCS pictures and loudness curve, for NcsTest.

Usage: python3 android/tools/dump_ncs.py <desktop checkout> android/feature/viewer/src/test/resources/goldens/ncs.json"""
import base64
import json
import pathlib
import random
import sys

desk, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
sys.path.insert(0, str(desk / "mild-lyrics"))
from drawing import ncs_viz as NV  # noqa: E402

shots = []
ncs = NV.NCS()
for seed, side, offset, amp in ((11, 140, 0.0, 0.0), (11, 140, 3.37, 0.42), (11, 140, 3.99, 0.42), (11, 140, 4.01, 0.8),
                                (902, 320, 57.123, 0.9), (902, 640, 210.5, 0.25)):
    ncs.reset(seed)
    ncs.place(offset, amp)
    sharp, glow = ncs.frame(side)
    shots.append({"tables": [[int(v) for v in o.p[:256]] for o in ncs.noise], "side": side, "offset": offset, "amp": amp,
                  "sharp": base64.b64encode(sharp.tobytes()).decode(), "glow": base64.b64encode(glow.tobytes()).decode()})
rnd = random.Random(4)
rows, t = [], 0.4
for _ in range(400):
    rows.append((round(t, 4), round(-4 - 40 * rnd.random() ** 2, 3)))
    t += 0.02 + 0.2 * rnd.random()
curve = NV.Curve(rows, [])
at = [round(-0.3 + (t + 2.0) * k / 300, 4) for k in range(301)]
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(json.dumps({"shots": shots, "rows": rows,
                           "curve": [[p, curve.average(p), curve.offset(p)] for p in at]}))
print(len(shots), "pictures,", len(at), "places on the curve")
