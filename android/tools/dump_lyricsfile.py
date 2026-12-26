#!/usr/bin/env python3
"""Real LRCLIB word files and the documents the desktop reads out of them, for LyricsfileTest.

    python3 android/tools/dump_lyricsfile.py answer.json...     (LRCLIB /api/search answers)"""
import json, pathlib, sys
HERE = pathlib.Path(__file__).resolve().parents[1]
DESK = pathlib.Path("~/mild-lyrics").expanduser()
sys.path[:0] = [str(DESK / "pylibs"), str(DESK / "mild-lyrics"), str(DESK)]
import desk as D                                                                           # noqa: E402
LS = D.whole("lyric_sources")
seen, out = set(), []
for f in sys.argv[1:]:
    for r in json.loads(pathlib.Path(f).read_text(encoding="utf-8")):
        t = r.get("lyricsfile")
        if t and t not in seen:
            seen.add(t)
            out.append({"id": r["id"], "file": t, "doc": LS.parse_lyricsfile(t)})
p = HERE / "core/sources/src/test/resources/goldens/lyricsfile.json"
p.write_text(json.dumps(out, ensure_ascii=False), encoding="utf-8")
print(len(out), "files,", sum(bool(r["doc"]) for r in out), "worded")
