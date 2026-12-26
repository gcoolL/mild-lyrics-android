#!/usr/bin/env python3
"""What the desktop reads pasted links as, for LinksTest: every form its own test lists, and each
service's recorded answers (tests/fixtures/pasted_links.json) read by it. No network.

    python3 android/tools/dump_links.py [desktop] [archive]"""
import ast, json, os, pathlib, sys
HERE = pathlib.Path(__file__).resolve().parents[1]
DESK = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "~/mild-lyrics").expanduser()
ARCH = pathlib.Path(sys.argv[2] if len(sys.argv) > 2 else "~/mild-lyrics-archive").expanduser()
sys.path[:0] = [str(DESK / "pylibs"), str(DESK / "mild-lyrics"), str(DESK)]
import desk as D
from online import pasted_links as PL                                                       # noqa: E402
SS = D.whole("stream_source")

test = (ARCH / "tests/test_pasted_links.py").read_text(encoding="utf-8")
forms = set()
for n in ast.walk(ast.parse(test)):                 # every text the desktop's test hands the parser
    if isinstance(n, ast.Constant) and isinstance(n.value, str) and (
            "://" in n.value or ".com/" in n.value or ":" in n.value or len(n.value) in range(5, 24)):
        forms.add(n.value)
for line in (ARCH / "tests/fixtures/link_forms.txt").read_text(encoding="utf-8").splitlines() if (
        ARCH / "tests/fixtures/link_forms.txt").exists() else ():
    forms.add(line.encode().decode("unicode_escape"))
found = [{"text": t, "is": list(PL.find(t)) if PL.find(t) else None, "url": PL.is_url(t)} for t in sorted(forms)]

REC = json.loads((ARCH / "tests/fixtures/pasted_links.json").read_text(encoding="utf-8"))
def served(table, key):
    if key not in REC[table]:
        raise LookupError(f"not in the recording: {table} {key}")
    return REC[table][key]
PL._page = lambda url, timeout=10.0: tuple(served("page", url))
PL._json = lambda url, timeout=10.0: served("json", url)
SS._embed = lambda kind, sid: served("embed", f"{kind}/{sid}")
SS._get = lambda url, data=None, timeout=10.0, raw=False: served("dzget", url)
read = []
for f in found:
    if not f["is"] or f["is"][0] in ("soundcloud",) or f["is"][1] == "short" or (f["is"][0], f["is"][1]) == ("youtube", "playlist"):
        continue
    row = lambda t: [t.get("name", ""), t.get("sub", ""), t.get("album", ""), int(t.get("ms") or 0), t.get("art", ""),
                     t["uri"] if (t.get("uri") or "").startswith("spotify:") else t.get("yt", "")]
    try:
        got = PL.resolve(PL.find(f["text"]))
    except Exception as e:                                                                 # noqa: BLE001
        if "not in the recording" in repr(e) or not isinstance(e, LookupError):
            continue
        read.append({"text": f["text"], "error": str(e)}); continue
    top = got.get("top_item")
    read.append({"text": f["text"], "choices": bool(got.get("choices")),
                 "top": top and [top["kind"], top["name"], top.get("sub", ""), top.get("art", "")],
                 "tracks": [row(t) for t in (got["tracks"] if not got.get("choices") else [])]})
out = HERE / "core/sources/src/test/resources/goldens/links.json"
out.write_text(json.dumps({"found": found, "read": read, "rec": REC}, ensure_ascii=False), encoding="utf-8")
print(f"{len(found)} forms, {len(read)} read, {out.stat().st_size >> 10} KB")
