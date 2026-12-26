"""The desktop's amll column over whole rows, for AmllWordsTest: which words bend and how each
letter stands (`emph_plan`), the light behind them as the fill crosses (`emph_glow`), and where
Japanese words start (`_ja_starts`). The lines are made up."""
"""Usage: python3 android/tools/dump_amll.py <desktop checkout> android/core/render/src/test/resources/goldens/amll.json"""
import json, sys, pathlib
desk, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
sys.path[:0] = [str(desk / "mild-lyrics"), str(desk)]
import os; os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
import desk as D; RD = D.whole("renderers")


class Ruler:
    def horizontalAdvance(self, txt): return 10.0 * len(txt)
    def height(self): return 10.0
    def ascent(self): return 8.0


class Font:
    def key(self): return "ruler"


class Glow:
    def __init__(self, w): self.w = w
    def width(self): return self.w
    def height(self): return 10.0
    def rect(self): return RD.QRectF(0, 0, self.w, 10.0).toRect()


class Window:
    rise = 1.0; blur_scale = 1.0; browse = 0.0; focus = 0; float_up = 0.0; edge = 1.0; jelly = 0.0
    def __init__(self, **kw): self.__dict__.update(kw)
    def devicePixelRatioF(self): return 1.0
    def lyric_fm(self, _bg): return Ruler()
    def _lyr_width(self): return 380.0
    def glow_pixmap(self, ch, _font, radius): return Glow(10.0 * len(ch) + radius * 6)


class Painter:
    """Takes down the opacity each halo is drawn at."""
    op = 1.0
    def setOpacity(self, o): self.op = o
    def __getattr__(self, _n): return lambda *_a, **_k: None


# A letter to every ten pixels, as the test's own ruler has it.
RD.Renderer.shaped_units = classmethod(lambda _c, txt, _f, _m: tuple(
    (g, 10.0 * i) for i, g in enumerate(RD.Amll.graphemes(txt))))
drawn = []
RD.blit = lambda p, box, _pm, _src=None: drawn.append(p.op)
RD.Renderer._masked = staticmethod(lambda gp, *_a: gp)

LOOKS = {
    "the reader's": dict(pop=0.75, glow_scale=0.2, pop_min=0.7, pop_linger=0.1, pop_glow=0.6),
    "amll preset": dict(pop=1.0, glow_scale=1.0, pop_min=0.0, pop_linger=1.0, pop_glow=0.0),
    "phone defaults": dict(pop=0.0, glow_scale=1.0, pop_min=0.4, pop_linger=0.0, pop_glow=0.0),
}
# Each row: (text, start, end) fragments.
LINES = {
    "quick syllables": [[("run", 0.0, 0.35), ("ning ", 0.35, 0.7), ("o", 0.7, 1.05), ("ver ", 1.05, 1.4),
                         ("wa", 1.4, 1.75), ("ter", 1.75, 2.1)]],
    "held at the end": [[("to", 0.0, 0.2), ("mor", 0.2, 0.5), ("row ", 0.5, 1.9), ("we ", 1.9, 2.1), ("go", 2.1, 2.3)]],
    "held at the start": [[("gol", 0.0, 1.2), ("den ", 1.2, 1.4), ("light", 1.4, 3.4)]],
    "a hole, one part held": [[("sail", 0.0, 1.5), ("ing ", 1.9, 2.1), ("home", 2.1, 2.4)]],
    "a hole, both held": [[("sail", 0.0, 1.5), ("ing ", 1.9, 3.3), ("home", 3.3, 3.6)]],
    "two rows": [[("ev", 0.0, 0.3), ("ery ", 0.3, 1.5), ("lan", 1.5, 1.8), ("tern ", 1.8, 2.0)],
                 [("burn", 2.0, 2.9), ("ing ", 2.9, 3.4), ("slow", 3.4, 5.4)]],
    "a stutter": [[("ba-", 0.0, 0.9), ("ba-", 0.9, 1.8), ("back ", 1.8, 3.0), ("now", 3.0, 3.2)]],
    "Japanese": [[(c, round(i * 0.3, 2), round(i * 0.3 + 0.3, 2)) for i, c in enumerate("きのうの空は青かった")]],
    "Chinese": [[("我", 0.0, 0.4), ("们", 0.4, 0.8), ("在", 0.8, 2.2), ("这", 2.2, 2.5), ("里", 2.5, 4.5)]],
}
SPLITS = ["きのうの空は青かった", "雨が降っている", "窓を開けて待ってる", "忘れちゃったのかな", "お茶を飲みながら話した",
          "電車に乗って海まで行こう", "カメラで星を撮ります", "Nightの色が見えない", "我们在这里"]


def rows_of(line):
    got = []
    for row in line:
        x, out_row = 0.0, []
        for t, s, e in row:
            out_row.append((x, 10.0 * len(t), t, s, e)); x += 10.0 * len(t)
        got.append(out_row)
    return got


frames = []
for look, kw in LOOKS.items():
    for name, line in LINES.items():
        amp = RD.Amll(Window(**kw))
        rows, fm = rows_of(line), Ruler()
        end = max(f[4] for r in rows for f in r)
        for k in range(0, 25):
            pos = round(-0.1 + (end + 1.0) * k / 24.0, 4)
            plan = amp.emph_plan(rows, pos, fm, False, Font())
            words = []
            for (r_i, f_i), em in sorted(plan.items()):
                x, w, txt, s, e = rows[r_i][f_i]
                frac = 1.0 if pos >= e else 0.0 if pos <= s else (pos - s) / (e - s)
                sweep = amp.sweep_of(rows[r_i], 0.0, pos, fm)
                lights = None
                if amp.fill_shows(sweep, x, w, frac, fm):
                    ed, soft = amp.fill_edge(sweep, x, w, frac), amp._fade(fm)
                    shifts = amp.emph_shifts(em, txt, Font(), fm)
                    lights = []
                    for i in range(len(em.parts)):
                        # One letter at a time, the word's own light kept, so a dark one is seen as 0.
                        one = RD.Emph([em.parts[i]], em.radius, em.held, em.lit, em.until, em.room)
                        drawn.clear()
                        amp.emph_glow(Painter(), one, RD.QPointF(x, 0.0), Font(), fm, 0.0, 1.0, ed, soft, [shifts[i]])
                        lights.append(round(drawn[0], 6) if drawn else 0.0)
                words.append({"row": r_i, "frag": f_i, "until": em.until and round(em.until, 6), "lights": lights,
                              "parts": [[c[0], round(c[1], 5), round(c[2], 5), round(c[3], 6), round(c[4], 6)]
                                        for c in em.parts]})
            frames.append({"look": look, "line": name, "pos": pos, "words": words})
splits = [{"text": t, "starts": (lambda s: None if s is None else sorted(s))(RD._ja_starts(t))} for t in SPLITS]
out.write_text(json.dumps({"looks": LOOKS, "lines": {k: rows_of(v) for k, v in LINES.items()},
                           "splits": splits, "frames": frames}, ensure_ascii=False, separators=(",", ":")))
print(len(frames), "frames;", sum(bool(f["words"]) for f in frames), "with a word held;", out.stat().st_size >> 10, "KB")
for s in splits:
    a = s["starts"] or []; print("|".join(s["text"][i:j] for i, j in zip(a, a[1:] + [None])) or s["text"] + " (none)")
for name in LINES:
    print(name, {look: sorted({"".join(p[0] for p in w["parts"]) for f in frames if f["look"] == look and f["line"] == name for w in f["words"]}) for look in LOOKS})
