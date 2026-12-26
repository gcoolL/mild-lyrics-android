#!/usr/bin/env python3
"""The desktop's smart playlists over made-up songs, for SmartTest:
python3 tools/dump_smart.py, then ./gradlew :player:testDebugUnitTest --tests '*SmartTest*'"""
import json
import pathlib
import random
import sys

sys.path[:0] = [str(pathlib.Path(p).expanduser()) for p in ("~/mild-lyrics/mild-lyrics", "~/mild-lyrics")]
from music import smart_playlists as SP        # noqa: E402

NOW, D = 1_800_000_000.0, 86400
rnd = random.Random(7)
WHO = ["Ado", "Linkin Park", "Coldplay, Guest", "Björk", "The Weeknd", "Y", "Ado, Giga"]
WORDS = ["Odo", "Numb", "Yellow", "Numb - Live at Rock", "Jóga", "Skip Me", "After Hours", "Clocks (Remix)", "Show", "Halo", "Numb (feat. X)", "昼 - Hiru", "Blue"]


def song() -> dict:
    """A song at random; one song has one album and one length wherever it comes from."""
    s = {"name": rnd.choice(WORDS), "sub": rnd.choice(WHO)}
    own = random.Random(repr(SP.key_of(s)))
    return dict(s, album=own.choice(["", "Meteora", "Zed", "Parachutes"]), ms=own.choice([0, 95_000, 200_000, 260_000, 400_000]))


log = [dict(song(), t=NOW - rnd.randrange(0, 200) * D - 1, s=200, len=200) for _ in range(220)] + \
      [dict(song(), t=NOW - rnd.randrange(0, 200) * D, s=6, len=200, skip=True) for _ in range(60)]
liked, here = [song() for _ in range(12)], [song() for _ in range(25)]
cat = [[dict(song(), name=f"New {i} {a}", sub=a) for i in range(14)] + [song()] for a in ("Ado", "Coldplay", "Else")]
R = lambda f, op, v="": {"f": f, "op": op, "v": v}      # noqa: E731
RULES = [SP.NEW, {"rules": [], "limit": 0, "order": "title"}]
for k, (_l, ops, kind) in SP.FIELDS.items():
    for op in ops:
        for v in {"number": (0, 2, 5), "days": (3, 45), "minutes": (2, 3.5), "text": ("ado", "met"), "lyrics": tuple(SP.LYRICS), "": ("",)}[kind]:
            RULES.append({"rules": [R(k, op, v)], "limit": 0, "order": rnd.choice([o for o in SP.ORDERS if o != "random"])})
for _ in range(60):
    rs = rnd.sample([r["rules"][0] for r in RULES if r["rules"]], rnd.randrange(1, 4))
    RULES.append({"any": rnd.random() < .4, "fresh": rnd.random() < .5, "rules": rs, "limit": rnd.choice(SP.LIMITS), "order": rnd.choice([o for o in SP.ORDERS if o != "random"])})
RULES += [{"rules": [R("nope", "is"), R("plays", "??", "x"), R("artist", SP.HAS, "  ")], "limit": 7, "order": "?"}]
KIND = lambda r: {0: "w", 1: "l", 2: "r", 3: "n", 4: None}[len(r["name"] + r["sub"]) % 5]        # noqa: E731
songs = SP.pool(log, liked, [], here, NOW)
said = lambda es: [[e["row"]["name"], e["row"]["sub"], e["plays"], e["recent"], e["skips"], e["liked"], e["here"]] for e in es]      # noqa: E731
out = []
for raw in RULES:
    r = SP.clean(raw)
    new = SP.fresh(songs, r, cat, SP.pick(songs, dict(r, limit=0), now=NOW, kind_of=KIND), NOW, kind_of=KIND) if r["fresh"] else []
    out.append({"rules": raw, "clean": r, "said": SP.said(r), "new": said(new), "got": said(SP.pick(songs, r, now=NOW, kind_of=KIND, new=new))})
to = pathlib.Path(__file__).resolve().parent.parent / "player/src/test/resources/goldens/smart.json"
to.write_text(json.dumps({"now": NOW, "log": log, "liked": liked, "here": here, "cat": cat, "pool": said(songs), "cases": out}, ensure_ascii=False))
print("  written", to, len(out), "playlists,", sum(len(c["got"]) for c in out), "songs")
