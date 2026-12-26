#!/usr/bin/env python3
"""Autoplay's lists as the desktop makes them, with every answer the services gave, for AutoListsTest:
the phone reads the same answers and must come to the same songs. Asks YouTube Music and Deezer.

    python3 android/tools/dump_autoplay.py"""
import concurrent.futures as CF, io, json, pathlib, sys, threading, types, urllib.parse
HERE = pathlib.Path(__file__).resolve().parents[1]
DESK = pathlib.Path("~/mild-lyrics").expanduser()
sys.path[:0] = [str(DESK / "pylibs"), str(DESK / "mild-lyrics"), str(DESK)]
from music import autoplay as AP
import desk as D                                                           # noqa: E402
HP, SS, LG = D.whole("home_page"), D.whole("stream_source"), D.whole("lyrics_gui")
clean = LG.LyricsView.clean_video

REC, lock, real = {}, threading.Lock(), SS.urllib.request.urlopen
def key(url, body):
    u = urllib.parse.urlsplit(url)
    if body:
        b = json.loads(body)
        return u.path + " " + json.dumps({k: b[k] for k in sorted(b) if k in ("videoId", "query", "params", "browseId")}, ensure_ascii=False)
    return u.path + " " + json.dumps(sorted(urllib.parse.parse_qsl(u.query)), ensure_ascii=False)
def opened(req, *a, **k):
    url = req if isinstance(req, str) else req.full_url
    body = None if isinstance(req, str) else req.data
    if "deezer.com" not in url and "youtubei" not in url:
        return real(req, *a, **k)
    with real(req, *a, **k) as r:
        got = r.read()
    with lock:
        REC[key(url, body)] = got.decode("utf-8", "replace")
    return io.BytesIO(got)
SS.urllib.request.urlopen = opened

def fake(cls):
    class Fake(cls):
        def __init__(self): self.held, self.bad, self.clean = {}, set(), clean
        def want(self, key, js, keep=None, first=False):
            if key in self.held or key in self.bad: return
            try: self.held[key] = js()
            except Exception: self.bad.add(key)                                             # noqa: BLE001
        def get(self, key): return self.held.get(key)
        def failed(self, key): return key in self.bad
        def found(self, q): return self.held.get("search:" + q)
    return Fake

def run(seed):
    home = types.SimpleNamespace(dz=fake(SS.Deezer)(), yt=fake(SS.YouTube)(), online=False, src_tally={},
                                 resolver=types.SimpleNamespace(yt_of=lambda t: t.get("yt", ""), busy=(), ids={}, key=lambda t: ""))
    for n, f in {n: f for c in reversed(HP.Home.__mro__) for n, f in vars(c).items()}.items():      # and its parts
        if n.startswith(("_auto", "auto_", "dz_artist_of")) and callable(f):
            setattr(home, n, types.MethodType(f, home))
    for _ in range(40):
        out, waiting, failed = home.auto_candidates([seed])
        if not waiting: break
    name = lambda s: s.replace("dz:deezer:artist:", "dz:").replace("dz-top:deezer:artist:", "dz-top:")
    return {"seed": {k: seed.get(k, "") for k in ("title", "artist", "album", "yt")}, "waiting": waiting,
            "theme": home._auto_theme, "junk": home._auto_junk, "hood": home._auto_hood,
            "lists": {name(k): v for k, v in home._auto_lists.items()},
            "songs": [[AP.title_of(t), AP.artist_of(t), name(t["_src"]), t["_n"], round(t["_fused"], 6)] for t in out]}

def seed_of(q, title, artist, album=""):
    r = next((t for t in SS.yt_songs(q)["tracks"] if AP.norm(t["name"]) == AP.norm(title)), None) if q else None
    return {"title": title, "artist": artist, "artists": [{"name": artist}], "album": album or (r or {}).get("album", ""), "yt": (r or {}).get("yt", "")}

ASK = [("Flip Reset Kaskade Rocket League", "Flip Reset", "Kaskade", "Rocket League x Monstercat - Legacy"),
       ("It's Been So Long The Living Tombstone", "It's Been So Long", "The Living Tombstone"),
       ("Don't Mine at Night Minecraft Parody", "Don't Mine at Night", "BebopVox"),
       ("Blinding Lights The Weeknd", "Blinding Lights", "The Weeknd"),
       ("Spring Day BTS", "봄날", "BTS"), ("Second & Sebring Of Mice & Men", "Second & Sebring", "Of Mice & Men"),
       ("So Good AL3JANDRO", "So Good", "AL3JANDRO")]
seeds = [seed_of(*a) for a in ASK]
seeds += [dict(title="CAN'T STOP THE FEELING!", artist="Justin Timberlake", album="TROLLS (Original Motion Picture Soundtrack)", yt="6p3E7OMw52g"),
          dict(title="Mine Song (A Minecraft Parody)", artist="ShadyVox", album="", yt="")]
with CF.ThreadPoolExecutor(3) as ex:
    runs = list(ex.map(run, seeds))
TITLES = sorted({(t.get("title", ""), t.get("album", "")) for f in (pathlib.Path("~/.config/mild-lyrics/plays.jsonl").expanduser(),)
                 if f.exists() for t in map(json.loads, f.read_text(encoding="utf-8").splitlines()[-6000:]) if isinstance(t, dict)})
TITLES += [("Don't Mine at Night - Minecraft Parody", ""), ("Cookin (from GTAVI: The Album)", ""), ("Lose My Mind [From F1® The Movie]", ""),
           ("#SpongebobChaseFreestyle", ""), ("Just Monika: a Doki Doki Literature Club Song", ""), ("Hello Neighbor Song (Get Out)", ""),
           ("Love Song", ""), ("Gangsta Rap", ""), ("Sonic Rap", ""), ("Flip Reset", "Rocket League: Sideswipe (Original Soundtrack), Vol. 1"),
           ("Enemy (From the series Arcane League of Legends)", ""), ("Mine Song (A Minecraft Parody)", "")]
gold = {"runs": runs, "rec": REC, "themes": [[t, a, AP.theme_of(t, a)] for t, a in TITLES],
        "scripts": [[t, a, AP.script({"title": t, "artist": a})] for t, a in {(r[0], "") for r in TITLES} | {("봄날", "BTS"), ("夜に駆ける", "YOASOBI"), ("123", "Кино")}]}
p = HERE / "player/src/test/resources/goldens/autoplay.json"
p.parent.mkdir(parents=True, exist_ok=True)
p.write_text(json.dumps(gold, ensure_ascii=False), encoding="utf-8")
print(len(REC), "answers", len(TITLES), "titles", p.stat().st_size >> 10, "KB")
for r in runs:
    print(r["seed"]["title"], "|", r["seed"]["yt"], r["theme"], "junk", r["junk"], "waiting", r["waiting"], len(r["songs"]), r["songs"][:3])
