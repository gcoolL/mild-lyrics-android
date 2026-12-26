"""The desktop's current held-word emphasis, frame by frame, for EmphasisTest."""
"""Usage: python3 android/tools/dump_emph.py <desktop checkout> android/core/render/src/test/resources/goldens/emph.json"""
import json, sys, pathlib
desk, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
sys.path.insert(0, str(desk / "mild-lyrics"))
sys.path.insert(0, str(desk))
import os; os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
import desk as D; RD = D.whole("renderers")

class Ruler:
    def horizontalAdvance(self, txt): return 10.0 * len(txt)
    def height(self): return 10.0

class Window:
    rise = 1.0; blur_scale = 1.0; browse = 0.0; focus = 0; float_up = 0.0
    pop = 1.0; glow_scale = 1.0; syll_hold = 0.0; pop_min = 0.0; pop_linger = 0.0; pop_glow = 0.0; jelly = 0.0
    def devicePixelRatioF(self): return 1.0
    def lyric_fm(self, _bg): return Ruler()

lit = []
for linger in (0.0, 0.1, 1.0):
    w = Window(); w.pop_linger = linger
    amp = RD.Amll(w)
    for core, s, e, last in (("stay", 10.0, 12.4, False), ("Titanium", 5.0, 9.0, True),
                             ("compares", 0.0, 14.7, False), ("o", 3.0, 4.4, False)):
        for k in range(0, 13):
            pos = round(s - 0.2 + (e - s + 0.6) * k / 12.0, 4)
            got = amp.emph_of(core, s, e, pos, Ruler(), last, False)
            lit.append({"core": core, "s": s, "e": e, "last": last, "pos": pos, "linger": linger,
                        "parts": None if got is None else
                                 [[c[0], round(c[4], 9), round(c[2], 6), round(c[3], 9)] for c in got.parts],
                        "radius": None if got is None else got.radius,
                        "room": None if got is None else got.room})
out.write_text(json.dumps({"lit": lit}, ensure_ascii=False, indent=1))
print(len(lit), "frames;", sum(1 for r in lit if r["parts"]), "lit")
