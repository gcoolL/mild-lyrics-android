"""The desktop's answers for the Troll rows that are arithmetic: the Periodic table's
spelling, numbers and readings, and how a word bends under Jelly lines. For TrollTest.

Usage: python3 android/tools/dump_troll.py <desktop checkout> android/core/render/src/test/resources/goldens/troll.json"""
import json
import os
import pathlib
import random
import sys
import types

desk, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
sys.path[:0] = [str(desk / "mild-lyrics"), str(desk)]
os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
import desk as D  # noqa: E402
from words import periodic as PT  # noqa: E402

L, RD = D.whole("lyrics_gui"), D.whole("renderers")


class Ruler:
    def horizontalAdvance(self, txt): return 10.0 * len(txt)
    def height(self): return 10.0


LINES = ["mistake", "reaching", "But I've heard \u00c9T\u00c9 \u0130", "o-oh, on and on", "cos 99 isn't no", "\u4eca\u65e5 is fine",
         "", "  a  b ", "Unununium", "ph\u01d2ne caf\u00e9", "\u041f\u0440\u0438\u0432\u0435\u0442 you"]
words = pathlib.Path("/usr/share/dict/american-english")
if words.exists():
    LINES += [w.strip() for w in words.read_text(encoding="utf-8").splitlines()[::60]]
spell = [{"text": t, "spelt": PT.spell(t)[0], "marks": [list(m) for m in PT.spell(t)[1]]} for t in LINES]

rnd = random.Random(7)
SAID = ["fascinating people never know", "but I've mistaken every one of them", "fit a scone", "hold on, hold on",
        "sincerely, no one", "caf\u00e9 at nine", "cos I can"]
numbered, rows = [], []
for text in SAID * 6:
    base = []
    for n, word in enumerate(text.split()):
        cuts = sorted({0, len(word), *(rnd.randrange(1, len(word)) for _ in range(rnd.randrange(0, 3)) if len(word) > 1)})
        for k, (a, b) in enumerate(zip(cuts, cuts[1:])):
            at = len(base) * 0.5
            base.append((at, at + 0.5, word[a:b], b < len(word)))
    for mode in PT.MODES[1:]:
        view = types.SimpleNamespace(periodic=mode)
        got = L.LyricsView.periodic_pieces(view, {}, base, "x")
        numbered.append({"mode": mode, "base": [list(p) for p in base], "got": [list(p) for p in got]})
        if mode not in PT.READS:
            continue
        # Wrapped by hand: a row is a fixed run of fragments, a word's last one with its space.
        frags = [(p[2] + ("" if p[3] or i == len(got) - 1 else " "), p[0], p[1]) for i, p in enumerate(got)]
        per = rnd.choice((3, 5, 99))
        wrapped = []
        for i in range(0, len(frags), per):
            x, row = 0.0, []
            for txt, s, e in frags[i:i + per]:
                row.append((x, 10.0 * len(txt), txt, s, e))
                x += 10.0 * len(txt)
            wrapped.append(row)
        marks = L.LyricsView.periodic_rows(view, wrapped, Ruler(), Ruler())
        rows.append({"mode": mode, "rows": [[list(f) for f in r] for r in wrapped],
                     "marks": [[list(m) for m in r] for r in marks]})


class Window:
    rise = 1.0; blur_scale = 1.0; browse = 0.0; focus = 0; float_up = 0.0
    pop = 1.0; glow_scale = 1.0; syll_hold = 0.0; pop_min = 0.4; pop_linger = 0.0; pop_glow = 0.0; jelly = 1.0
    def devicePixelRatioF(self): return 1.0
    def lyric_fm(self, _bg): return Ruler()


lit = []
for jelly, linger, bar, pop in ((1.0, 0.0, 0.4, 1.0), (2.5, 1.0, 0.0, 1.0), (1.0, 0.1, 0.4, 0.0), (0.5, 0.5, 0.9, 2.0)):
    w = Window(); w.jelly, w.pop_linger, w.pop_min, w.pop = jelly, linger, bar, pop
    amp = RD.Amll(w)
    for core, s, e, last in (("in", 1.0, 1.12, False), ("stay", 10.0, 12.4, False), ("people", 5.0, 5.4, True), ("a", 2.0, 2.3, False),
                             ("never", 0.0, 0.7, False)):
        for k in range(0, 13):
            pos = round(s - 0.2 + (e - s + 0.8) * k / 12.0, 4)
            got = amp.emph_of(core, s, e, pos, Ruler(), last, False)
            lit.append({"core": core, "s": s, "e": e, "last": last, "pos": pos, "linger": linger, "jelly": jelly, "bar": bar, "pop": pop,
                        "parts": None if got is None else
                                 [[c[0], round(c[4], 9), round(c[2], 6), round(c[3], 9)] for c in got.parts],
                        "room": None if got is None else got.room})
out.write_text(json.dumps({"spell": spell, "pieces": numbered, "rows": rows, "jelly": lit}, ensure_ascii=False))
print(len(spell), "lines spelt;", len(numbered), "lines of pieces;", len(rows), "wrapped;", len(lit), "frames,",
      sum(1 for r in lit if r["parts"]), "lit")
