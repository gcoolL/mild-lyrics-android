#!/usr/bin/env python3
"""What the desktop calls a download's file and folder, and what it compares songs by:
python3 tools/dump_downloads.py, then ./gradlew :player:testDebugUnitTest --tests '*HeardStoreTest*'"""
import json
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path("~/mild-lyrics/mild-lyrics").expanduser()))
from music import downloads as DL          # noqa: E402
from music import file_care as FC          # noqa: E402
from music import heard_store as HS        # noqa: E402
from music import offline_songs as OF      # noqa: E402
import stream_source as SS      # noqa: E402

NAMES = ["AC/DC: Live?", "...hidden", "con", "COM1", "  Trailing. ", "a" * 140, "夜に駆ける", 'He said "hi" <3', "", ".", "Tab\there", "🎵" * 60]
SONGS = [("Papercut", "Linkin Park", "Hybrid Theory"), ("Take Me to the Beach (feat. Ado)", "Imagine Dragons, Ado", ""), ("", "", ""),
         ("What's Up?", "4 Non Blondes", "Bigger, Better, Faster, More!"), ("Track", "Tyler, The Creator", "IGOR")]
TITLES = [("Papercut - Live at BBC1", "Papercut"), ("Papercut", "Papercut"), ("Papercut (2020 Remaster)", "Papercut"), ("Song", ""), ("", "Card"),
          ("Clocks - Acoustic", "Clocks (Acoustic)"), ("Numb / Encore", "Numb"), ("Faded (Slowed)", "Faded")]
WHO = [("Take Me to the Beach (feat. Ado)", "Imagine Dragons, Ado"), ("Don’t Stop", "Fleetwood Mac & Friends"), ("Song", "A x B feat. C"), ("Vämpp", "Björk")]
# (title, artist, ms): songs there twice
COPIES = [("Numb", "Linkin Park", 187000), ("numb!", "LINKIN PARK, Jay-Z", 188500), ("Numb (Live)", "Linkin Park", 187500), ("Numb", "Linkin Park", 195000), ("Numb", "Linkin Park", 197400),
          ("Track 1", "", 1000), ("Track 1", "", 1090), ("Track 1", "", 5000), ("Jóga", "Björk", 300000), ("Joga", "Bjork", 302500), ("???", "A", 5), ("Don’t", "X", 9000), ("Dont", "x", 9000)]
# (id, title, artist, album, number, path or "", cover)
HERE = [(1, "One", "Rag'n'Bone Man", "Human", 1, "/m/a/1.mp3", ""), (2, "Two", "Rag'n'Bone Man", "Human (Deluxe)", 2, "/m/a/2.mp3", ""),
        (3, "Human", "The Killers", "Human", 0, "", "k.jpg"), (4, "Three", "The Killers", "Day & Age", 3, "/m/b/3.mp3", ""),
        (9, "First saved later", "X", "Dl", 0, "/m/dl/z.opus", ""), (7, "Saved first", "X", "Dl", 0, "/m/dl/a.opus", ""),
        (0, "S1", "Anna", "Film", 0, "", "f.jpg"), (0, "S2", "Ben, Anna", "Film", 0, "", "f.jpg"), (0, "S3", "Cleo", "Film", 0, "", "f.jpg"),
        (11, "s1", "Anna", "Film", 0, "/m/film/s1.opus", ""), (12, "Lone", "Y", "Lone (Single)", 1, "/m/l/1.mp3", ""), (13, "None", "Y", "", 0, "/m/l/2.mp3", "")]


class Home(OF.Offline):
    """As much of Home as the albums ask for."""
    resolver = type("R", (), {"ids": {}})()
    v = type("V", (), {"cover_here": staticmethod(lambda _u: True)})()
    local_item = staticmethod(lambda t: t)

    def all_here(self):
        return [{"title": t, "artist": a, "album": al, "n": n, "path": p, "art": c, "mt": i} for i, t, a, al, n, p, c in HERE]


OUT = pathlib.Path(__file__).resolve().parent.parent / "player/src/test/resources/goldens/downloads.json"
OUT.write_text(json.dumps({
    "clean": [[n, DL.clean_name(n)] for n in NAMES],
    "place": [[*s, str(DL.place(pathlib.Path("/m"), dict(zip(("title", "artist", "album"), s))).relative_to("/m"))] for s in SONGS],
    "own": [[a, b, DL.own_title(a, b)] for a, b in TITLES],
    "plain": [[s, SS.norm(s)] for s in [t for t, _ in WHO] + ["[aether]", "Clocks - Acoustic", "Dance with Somebody"]],
    "names": [[t, a, sorted(map(list, OF.names_of({"title": t, "artist": a})))] for t, a in WHO],
    "here": HERE, "albums": [[a["name"], a["by"], [t["title"] for t in a["tracks"]]] for a in Home()._albums_here()],
    "copies": COPIES, "twice": [[r["n"] for r in g] for g in FC.twice([{"title": t, "artist": a, "ms": ms, "path": f"/m/{i}", "n": i} for i, (t, a, ms) in enumerate(COPIES)])],
    "caps": [[c, HS.cap_of(c)] for c in HS.SIZES],
}, ensure_ascii=False, indent=1))
print("  written", OUT)
