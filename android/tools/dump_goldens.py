#!/usr/bin/env python3
"""Ask the desktop what it answers, and keep the answers.

The Android build is a rewrite, not a port, so nothing carries over on its own:
every rule the desktop learned by measurement -- how a TTML parses, what a blend
decides, where a syllable breaks, what the clock does with a reading that
disagrees with it -- has to be re-derived in Kotlin and can quietly be
re-derived wrong.

This runs the desktop's own functions over the corpus that is already on this
machine and writes what they said into `src/test/resources/goldens/`, where the
Kotlin tests read it back. A red test there means the port diverged from the
application it is a port of, which during a rewrite is the only question worth
asking.

It reads. It writes nothing outside `android/`, imports no Qt, touches no
network, and does not care whether the phone toolchain is installed yet.

    python3 android/tools/dump_goldens.py            # everything
    python3 android/tools/dump_goldens.py --only document
    python3 android/tools/dump_goldens.py --songs 40 # a smaller cut
"""
from __future__ import annotations

import argparse
import copy
import hashlib
import json
import pathlib
import os
import re
import sys
import time

HERE = pathlib.Path(__file__).resolve().parent
ANDROID = HERE.parent
# The desktop tree. By default the one this folder sits in; MILD_DESKTOP
# points elsewhere when the port is checked out on its own, and the newer
# desktop layout keeps its modules in mild-lyrics/ rather than aligner/.
ROOT = pathlib.Path(os.environ.get("MILD_DESKTOP") or next(
    (p for p in (ANDROID.parent, pathlib.Path.home() / "mild-lyrics") if (p / "mild-lyrics" / "lyric_sources.py").is_file()),
    ANDROID.parent))
sys.path.insert(0, str(ROOT / "pylibs"))
sys.path.insert(0, str(ROOT / "aligner"))
sys.path.insert(0, str(ROOT / "mild-lyrics"))

sys.path.insert(0, str(ROOT))

import desk                         # noqa: E402

LS = desk.whole("lyric_sources")
try:
    SL = desk.whole("lyric_doc")
except ImportError:                 # the desktop's name for it before December
    SL = desk.whole("spicy_lyrics")
import editor.model as M            # noqa: E402  (Qt-free, despite living there)
from words import genius_roman as GR           # noqa: E402

# Where each set lands. The module that has to reproduce it owns the file.
DOCUMENT = ANDROID / "core/document/src/test/resources/goldens"
SOURCES = ANDROID / "core/sources/src/test/resources/goldens"
SYLLABLES = ANDROID / "core/syllables/src/test/resources/goldens"
RENDER = ANDROID / "core/render/src/test/resources/goldens"
CLOCK = ANDROID / "core/clock/src/test/resources/goldens"
MEDIA = ANDROID / "core/clock/src/test/resources/goldens"

# The post-passes every fetched document goes through, in the order the walk
# applies them. Each is recorded separately so a Kotlin failure names the pass.
PASSES = ("close_holes", "no_overlap", "quiet_marks", "unlump")


def _say(msg: str) -> None:
    print(f"  {msg}", flush=True)


def _write(path: pathlib.Path, obj) -> int:
    """One golden file, sorted and stable, so a re-run diffs as nothing."""
    path.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(obj, ensure_ascii=False, sort_keys=True, indent=1)
    path.write_text(text + "\n", encoding="utf-8")
    return len(text)


def _corpus_ttml(limit: int) -> list[pathlib.Path]:
    """The hand-timed files in the repo root.

    These are the reader's own work rather than anything fetched, which is
    exactly what makes them the right corpus: they are the shapes this project
    actually writes, including the awkward ones.
    """
    found = sorted(p for p in ROOT.glob("*.ttml") if p.is_file())
    if not found:
        found = sorted(p for p in (ROOT / "lyrics").glob("*.ttml") if p.is_file())
    return found[:limit] if limit else found


# Goldens live in the repo, so they are capped on purpose. `passes` alone
# keeps every document five times over -- once as it arrived and once per pass
# -- and the whole sources cache would be well over a hundred megabytes of
# fixture. A sample spread across the sources is worth more than a bigger one
# that is all the same provider, so this takes a few of each.
PER_SOURCE = 6


def _corpus_cached(limit: int) -> list[pathlib.Path]:
    """Provider documents already on disk, a few from each source.

    Sorted by name inside each source and capped, so the same machine picks
    the same files every run and a re-dump diffs as nothing.
    """
    cache = LS.CACHE_DIR
    if not cache.is_dir():
        return []
    found = sorted(p for p in cache.glob("*.json")
                   if not p.name.endswith(".duet.json")
                   and p.name != "amll-index.json")
    if limit:
        return found[:limit]

    seen: dict[str, list[pathlib.Path]] = {}
    for path in found:
        rec = _stored(path)
        if rec is None:
            continue
        got = seen.setdefault(str(rec.get("source") or "?"), [])
        if len(got) < PER_SOURCE:
            got.append(path)
    return [path for _, paths in sorted(seen.items()) for path in paths]


def _stored(path: pathlib.Path) -> dict | None:
    """A cache record, or None if it is not one we can use."""
    try:
        rec = json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return None
    if not isinstance(rec, dict) or not isinstance(rec.get("doc"), dict):
        return None
    return rec


# ---- document: parse, render, round-trip ----------------------------------

def dump_document(limit: int) -> None:
    """Parsing a TTML and writing it back out again."""
    files = _corpus_ttml(limit)
    _say(f"document: {len(files)} hand-timed TTML file(s)")

    parsed, rendered, roundtrip, formats = [], [], [], []
    for path in files:
        xml = path.read_text(encoding="utf-8")
        doc = LS.parse_ttml(xml)
        if doc is None:
            _say(f"  ! {path.name} did not parse -- recorded as a refusal")
            parsed.append({"file": path.name, "doc": None})
            continue

        parsed.append({"file": path.name, "doc": doc})

        out = SL.render_ttml(doc, True)
        rendered.append({"file": path.name, "ttml": out})

        # The question that matters: does a re-parse of our own output say the
        # same thing? A port can render plausible XML that parses differently.
        #
        # Six of these files do not survive the first pass unchanged, and that
        # is normalisation rather than loss: a syllable's trailing space is
        # dropped, and a language the file declared is re-detected. Both settle
        # after ONE pass -- the second render is byte-identical to the first --
        # so what a port has to reproduce is the fixed point, not the input.
        # Asserting first-pass equality would be asserting something the
        # desktop does not do either.
        again = LS.parse_ttml(out)
        twice = SL.render_ttml(again, True)
        roundtrip.append({"file": path.name,
                          "stable": again == doc,
                          "settles": LS.parse_ttml(twice) == again,
                          "render_stable": twice == out,
                          "doc": again})

        formats.append({"file": path.name, "out": {
            fmt: SL.render(doc, fmt) for fmt in ("elrc", "lrc", "json", "text")
        }})

    _write(DOCUMENT / "parse_ttml.json", parsed)
    _write(DOCUMENT / "render_ttml.json", rendered)
    _write(DOCUMENT / "roundtrip.json", roundtrip)
    _write(DOCUMENT / "render_formats.json", formats)

    unstable = [r["file"] for r in roundtrip if not r["stable"]]
    if unstable:
        _say(f"  note: {len(unstable)} file(s) do not round-trip on the desktop "
             f"either -- recorded as they are, not as they ought to be")
    _say(f"  wrote parse_ttml, render_ttml, roundtrip, render_formats")


def dump_zwsp(limit: int) -> None:
    """The two ZWSP rules, which are deliberately not the same rule.

    The cache door strips the joiners outright; a parsed line substitutes a
    space for them. Getting these the same way round is the whole point of
    recording both against the same inputs.
    """
    seen: dict[str, None] = {}
    for path in _corpus_ttml(limit):
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        for item in LS._items(doc or {}):
            for group in [item.get("Lead") or {}] + list(item.get("Background") or []):
                for syl in group.get("Syllables") or []:
                    txt = str(syl.get("Text") or "")
                    if txt:
                        seen.setdefault(txt, None)

    # Plus the cases that make the rule visible whether or not the corpus
    # happens to contain them.
    for made in ("a​b", "​start", "end​", "a​​b",
                 "​", "plain", "  spaced  ", "wo​rd​s"):
        seen.setdefault(made, None)

    rows = [{"text": t,
             "stripped": SL.unzwsp(t, False),
             "spaced": SL.unzwsp(t, True)}
            for t in sorted(seen)]
    _write(DOCUMENT / "zwsp.json", rows)
    _say(f"zwsp: {len(rows)} distinct syllable text(s)")


def dump_cuts(limit: int) -> None:
    """Which language a cached lyric is in, and how its words are cut in it
    (the sung rule, with none of this desktop's kept corrections)."""
    import editor.syllables as SY
    from words import language as LG

    SY.override_for = lambda *_a, **_k: None
    langs, words, seen = [], {}, set()
    cache = pathlib.Path.home() / ".cache" / "mild-lyrics" / "sources"
    for path in sorted(cache.glob("*.json")):
        try:
            doc = json.loads(path.read_text(encoding="utf-8")).get("doc")
            items = LS._items(SL.payload(doc or {}))
            said = " ".join(SL.line_text(i) for i in items[:80] if isinstance(i, dict))
        except Exception:                                    # noqa: BLE001
            continue
        if not said.strip() or said in seen:
            continue
        seen.add(said)
        said = said[:6000]
        got = LG.guess(said)
        body = SL.payload(doc) or {}
        tag = str(body.get("LanguageISO2") or body.get("Language") or "")
        langs.append({"text": said, "tag": tag, "guess": got,
                      "checks": {c: LG.check(c, said)[0] for c in {tag, "en", "nl", "ja", "pcm", "und"}}})
        if got in ("nl", "en"):
            words.update({(got, w): None for w in said.split() if w.isascii() or got == "nl"})
    rare = [r for r in langs if r["guess"] != "en"]
    langs = rare[:500] + [r for r in langs if r["guess"] == "en"][:150]
    pick = sorted(k for k in words if k[0] == "nl") + [
        k for k in sorted(words) if k[0] == "en" and any(c.isupper() for c in k[1][1:])]
    pick += [("en", w) for w in "RedOne iPhone McGrady talkIng DeeJay's LoveGame (RedOne) OK".split()]
    pick += [("nl", w) for w in "oude liefde zeeën beetje betreft ophouden weglopen Duitsland belangrijk "
             "effetjes taaltje muntje yoghurt hyena milieu serieus nieuw emigreren probleem ontwaken "
             "yeah guys weekend huishouden heiligheid be-staat".split()]
    _write(DOCUMENT / "languages.json", langs)
    _write(DOCUMENT / "cuts.json", [{"lang": a, "word": w, "pieces": SY.split(w, "sung", a)}
                                    for a, w in pick if not SY.script(w) and any(c.isalpha() for c in w)])
    _say(f"cuts: {len(langs)} lyric(s), {len(pick)} word(s)")


def dump_lrc(limit: int) -> None:
    """LRC and eLRC in, the same document shape out."""
    rows = []
    for path in _corpus_ttml(limit):
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if doc is None:
            continue
        for fmt in ("lrc", "elrc"):
            text = SL.render(doc, fmt)
            rows.append({"file": path.name, "from": fmt, "text": text,
                         "doc": LS.parse_lrc(text)})
    _write(DOCUMENT / "parse_lrc.json", rows)
    _say(f"lrc: {len(rows)} reading(s)")


# ---- sources: the passes and the blends -----------------------------------

def dump_passes(limit: int) -> None:
    """Each post-pass on its own, against real provider output."""
    files = _corpus_cached(limit)
    _say(f"passes: {len(files)} cached provider document(s)")

    hand = _corpus_ttml(limit)
    _say(f"        plus {len(hand)} hand-timed file(s), which the reconciling "
         f"passes now treat differently from a blend")

    rows = []
    jobs = [(p, _stored(p)) for p in files]
    jobs += [(p, {"source": "ttml",
                  "doc": LS.parse_ttml(p.read_text(encoding="utf-8"))})
             for p in hand]
    for path, rec in jobs:
        if rec is None or not isinstance(rec.get("doc"), dict):
            continue
        doc = rec["doc"]
        entry = {"file": path.name, "source": rec.get("source", ""),
                 "blended": LS.blended(doc),
                 "before": doc, "after": {}}
        for name in PASSES:
            fn = getattr(LS, name)
            work = copy.deepcopy(doc)
            got = fn(work)
            # Some passes edit in place and return nothing; some hand a
            # document back. Record whichever one they actually produced.
            entry["after"][name] = got if isinstance(got, dict) else work
        rows.append(entry)

    _write(SOURCES / "passes.json", rows)
    _say(f"  wrote passes ({len(rows)} document(s), {len(PASSES)} pass(es) each)")


def _shaped(body, fold_wanted: bool):
    """The passes in the order the player really runs them.

    Mirrors `Fetcher._shaped` (`aligner/lyrics_gui.py:6280`) rather than
    calling it, because that one is a method on an object that wants a running
    window. The sequence is copied deliberately and is the thing most likely to
    drift out of step here -- if the player's order changes and this does not,
    the port will be checked against a pipeline that no longer exists.

    Recording this matters because `passes.json` records each pass ALONE, which
    is not how any document meets them: `close_holes` is gated on the document
    looking LRC-shaped, `no_overlap` runs last over whatever everything else
    left, and the fold passes only run when the document has ad-libs to fold.
    """
    fold = fold_wanted and LS.needs_adlibs(body)
    if fold:
        body = LS.fold_cries(body)
    body = LS.unlump(body)
    if LS.lrc_shaped(body):
        body = LS.close_holes(body)
    body = LS.quiet_marks(body)
    # Recorded HERE as well as at the end, because the port has every step of
    # this pipeline except the next one. Without the intermediate the only
    # thing a test could say is "the whole sequence differs", which is true
    # and useless; with it, the ported steps are checked exactly and the one
    # that is missing is the only thing left over.
    part = copy.deepcopy(body)
    if fold:
        body = LS.split_asides(body)
    return LS.no_overlap(body), fold, LS.no_overlap(part)


def dump_shaped(limit: int) -> None:
    """A document as the player would actually draw it."""
    rows = []
    for path in _corpus_cached(limit):
        rec = _stored(path)
        if rec is None:
            continue
        for want_fold in (False, True):
            got, folded, part = _shaped(copy.deepcopy(rec["doc"]), want_fold)
            rows.append({"file": path.name, "source": rec.get("source", ""),
                         "fold_wanted": want_fold, "folded": folded,
                         "before": rec["doc"], "after": got,
                         "without_split": part})
    # Every hand-timed file, not a sample of them. `no_overlap` now asks who
    # wrote the times before it clips anything, and a document nobody blended
    # is precisely what it leaves alone -- so these are the documents the rule
    # is ABOUT, and taking twelve of them alphabetically covered none of the
    # ones that changed.
    for path in _corpus_ttml(limit):
        body = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if body is None:
            continue
        for want_fold in (False, True):
            got, folded, part = _shaped(copy.deepcopy(body), want_fold)
            rows.append({"file": path.name, "source": "ttml",
                         "fold_wanted": want_fold, "folded": folded,
                         "before": body, "after": got,
                         "without_split": part})
    _write(SOURCES / "shaped.json", rows)
    same = sum(1 for r in rows if r["without_split"] == r["after"])
    _say(f"shaped: {len(rows)} run(s) through the player's own order, "
         f"{same} that split_asides left alone")


def dump_marks(limit: int) -> None:
    """The questions the shaping asks about a document before it acts.

    `blended` is the newest and the one that decides whether `no_overlap`
    touches a document at all: a file one hand timed in one pass against one
    clock has no second opinion in it, so where its syllables overlap that is
    what was heard. The others sit beside it and gate the rest of the sequence.
    """
    asks = ("blended", "lifted", "lrc_shaped", "needs_adlibs")
    rows = []
    for path in _corpus_cached(limit):
        rec = _stored(path)
        if rec is None:
            continue
        rows.append({"file": path.name, "source": rec.get("source", ""),
                     "marks": {a: bool(getattr(LS, a)(rec["doc"])) for a in asks}})
    for path in _corpus_ttml(limit):
        body = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if body is None:
            continue
        rows.append({"file": path.name, "source": "ttml",
                     "marks": {a: bool(getattr(LS, a)(body)) for a in asks}})
    _write(SOURCES / "marks.json", rows)
    yes = sum(1 for r in rows if r["marks"]["blended"])
    _say(f"marks: {len(rows)} document(s); blended() says yes to {yes}")


def dump_titles(limit: int) -> None:
    """How a title is matched to the recording that was asked for.

    This is what stands between a search and the wrong cut of a song: the
    docstring for `_same_cut` names Protostar's instrumental "Galaxies" coming
    back as "Galaxies (Rogue Remix)", four minutes flat against four minutes
    five, because it was the only hit anybody had synced.
    """
    names = []
    for path in _corpus_ttml(limit):
        stem = path.stem
        names.append(stem)
        if " - " in stem:
            names.append(stem.split(" - ", 1)[1])
    names += [
        "Galaxies", "Galaxies (Rogue Remix)", "Galaxies (RogueRemix)",
        "Galaxies - Instrumental", "Stronger", "Stronger (Radio Edit)",
        "Clocks", "Clocks - Live", "Clocks (Acoustic)", "Clocks (2011 Remaster)",
        "Song (feat. Someone)", "Song", "Song - Single", "Song (Deluxe)",
        "1979", "1979 - 2012 Remaster", "SPED UP", "sped-up", "nightcore mix",
    ]
    names = sorted(dict.fromkeys(n for n in names if n))

    one = [{"title": n, "norm": LS._norm(n),
            "cut_words": sorted(LS._cut_words(n)),
            "song_key": LS._song_key(n)} for n in names]

    # Pairs: every made-up name against every other, plus a sample of the
    # corpus against itself, since both directions matter and only one is
    # symmetric.
    made = names[-19:]
    pairs = []
    for a in made:
        for b in made:
            pairs.append({"theirs": a, "ours": b,
                          "same_cut": LS._same_cut(a, b),
                          "same_song": LS._same_song(a, b)})
    _write(SOURCES / "titles.json", {"one": one, "pairs": pairs})
    _say(f"titles: {len(one)} name(s), {len(pairs)} pair(s)")


def dump_lrclib(limit: int) -> None:
    """Which hit LRCLIB's answers get narrowed down to.

    No request is made. `_get` is replaced with a table of canned answers, so
    what is recorded is the provider's CHOOSING -- the part with the judgement
    in it -- rather than what a server felt like saying today. The Kotlin side
    stubs its own `Http` with the same table and must land on the same record.

    The shapes come from the provider's own docstring: /api/get answers with
    one record or nothing, /api/search answers with a list, and the list is
    where a wrong cut can win by being the only synced hit anybody has.
    """
    synced = "[00:10.00]One\n[00:14.00]Two\n[00:18.00]Three"
    other = "[00:11.50]Uno\n[00:15.50]Dos\n[00:19.50]Tres"

    def hit(name, dur, sync=True, instrumental=False, plain=""):
        return {"trackName": name, "duration": dur,
                "instrumental": instrumental,
                "syncedLyrics": (synced if sync else ""),
                "plainLyrics": plain}

    cases = [
        ("exact record answers, search never asked",
         {"get": hit("Clocks", 307.0)}, {"title": "Clocks", "artist": "Coldplay",
                                          "length": 307.0}),
        ("no exact record, one clean search hit",
         {"search": [hit("Clocks", 307.0)]},
         {"title": "Clocks", "artist": "Coldplay", "length": 307.0}),
        ("a remix must not answer for the song",
         {"search": [hit("Galaxies (Rogue Remix)", 245.0)]},
         {"title": "Galaxies", "artist": "Protostar", "length": 240.0}),
        ("...nor when it is the only synced hit",
         {"search": [hit("Galaxies (Rogue Remix)", 240.0),
                     hit("Galaxies", 240.0, sync=False, plain="one\ntwo")]},
         {"title": "Galaxies", "artist": "Protostar", "length": 240.0}),
        ("a hit more than four seconds out is not this recording",
         {"search": [hit("Clocks", 313.0)]},
         {"title": "Clocks", "artist": "Coldplay", "length": 307.0}),
        ("synced wins over plain at the same distance",
         {"search": [hit("Clocks", 307.0, sync=False, plain="a\nb"),
                     dict(hit("Clocks", 307.0), syncedLyrics=other)]},
         {"title": "Clocks", "artist": "Coldplay", "length": 307.0}),
        ("the nearest duration wins among synced hits",
         {"search": [dict(hit("Clocks", 304.0), syncedLyrics=other),
                     hit("Clocks", 307.0)]},
         {"title": "Clocks", "artist": "Coldplay", "length": 307.0}),
        ("an instrumental record is not a lyric",
         {"get": hit("Clocks", 307.0, instrumental=True)},
         {"title": "Clocks", "artist": "Coldplay", "length": 307.0}),
        ("no duration known, so the exact door is not used",
         {"search": [hit("Clocks", 307.0)]},
         {"title": "Clocks", "artist": "Coldplay", "length": 0.0}),
        ("nothing at all",
         {}, {"title": "Clocks", "artist": "Coldplay", "length": 307.0}),
        ("no artist, so nothing is asked",
         {"get": hit("Clocks", 307.0)}, {"title": "Clocks", "artist": "", "length": 307.0}),
    ]

    rows = []
    was = LS._get
    try:
        for why, answers, meta in cases:
            asked = []

            def fake(url, accept="*/*", _a=answers, _asked=asked):
                _asked.append(url)
                if "/api/get" in url and "get" in _a:
                    return json.dumps(_a["get"]).encode()
                if "/api/search" in url and "search" in _a:
                    return json.dumps(_a["search"]).encode()
                return None

            LS._get = fake
            got = LS.from_lrclib("t", meta)
            rows.append({"why": why, "meta": meta, "answers": answers,
                         "asked": asked, "doc": got})
    finally:
        LS._get = was

    _write(SOURCES / "lrclib.json", rows)
    found = sum(1 for r in rows if r["doc"])
    _say(f"lrclib: {len(rows)} case(s), {found} answered, "
         f"{len(rows) - found} refused")


def _canned(answers: dict):
    """A stand-in for `_get`, answering from a table keyed by URL fragment.

    Providers are recorded with the network replaced rather than called: what
    is worth pinning is which answer a provider settles on and how many
    requests it took to get there, and a server's mood on the day is neither.
    """
    asked = []

    def fake(url, accept="*/*"):
        asked.append(url)
        for frag, body in answers.items():
            if frag in url:
                if body is None:
                    return None
                if isinstance(body, bytes):
                    return body
                if isinstance(body, str):
                    return body.encode("utf-8")
                return json.dumps(body).encode("utf-8")
        return None

    return fake, asked


_TTML_ONE = """<?xml version="1.0" encoding="utf-8"?>
<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
    xml:lang="en">
 <body><div>
  <p begin="00:10.000" end="00:14.000" ttm:agent="v1"><span begin="00:10.000" end="00:11.000">Hel</span><span begin="00:11.000" end="00:12.000">lo </span><span begin="00:12.000" end="00:14.000">there</span></p>
 </div></body></tt>"""

_TTML_TWO = _TTML_ONE.replace("Hel", "Good").replace("lo ", "bye ")


def dump_amll(limit: int) -> None:
    """amll-ttml-db: by Spotify id first, then through its own index."""
    index = "\n".join(json.dumps(r) for r in [
        {"rawLyricFile": "a.ttml",
         "metadata": [["musicName", ["Clocks"]], ["artists", ["Coldplay"]]]},
        {"rawLyricFile": "b.ttml",
         "metadata": [["musicName", ["Galaxies"]], ["artists", ["Protostar"]]]},
        {"rawLyricFile": "c.ttml",
         "metadata": [["musicName", ["Galaxies (Rogue Remix)"]], ["artists", ["Protostar"]]]},
        {"rawLyricFile": "d.ttml",
         "metadata": [["musicName", ["Shared"]], ["artists", ["One", "Two"]]]},
    ])

    cases = [
        ("the Spotify id answers, the index is never built",
         "0aB1cD2eF3gH4iJ5kL6mN7", {"title": "Clocks", "artist": "Coldplay"},
         {"/spotify-lyrics/": _TTML_ONE}),
        ("no id copy, so the index is asked",
         "0aB1cD2eF3gH4iJ5kL6mN7", {"title": "Clocks", "artist": "Coldplay"},
         {"raw-lyrics-index": index, "/raw-lyrics/a.ttml": _TTML_TWO}),
        ("no id at all",
         "", {"title": "Clocks", "artist": "Coldplay"},
         {"raw-lyrics-index": index, "/raw-lyrics/a.ttml": _TTML_ONE}),
        ("a remix in the index must not answer for the song",
         "", {"title": "Galaxies", "artist": "Protostar"},
         {"raw-lyrics-index": index, "/raw-lyrics/c.ttml": _TTML_ONE}),
        ("one artist of several is enough to find it",
         "", {"title": "Shared", "artist": "Two"},
         {"raw-lyrics-index": index, "/raw-lyrics/d.ttml": _TTML_ONE}),
        ("a byline written with feat. is split before looking",
         "", {"title": "Shared", "artist": "One feat. Two"},
         {"raw-lyrics-index": index, "/raw-lyrics/d.ttml": _TTML_ONE}),
        ("nothing has it",
         "", {"title": "Nobody", "artist": "Nowhere"},
         {"raw-lyrics-index": index}),
        ("no byline, so the index cannot be keyed",
         "", {"title": "Clocks", "artist": ""}, {"raw-lyrics-index": index}),
    ]

    rows = []
    was_get, was_index = LS._get, LS.AMLL_INDEX
    spare = ANDROID / "tools" / ".amll-index-not-used.json"
    try:
        # Point the on-disk index somewhere that does not exist, so every case
        # builds it from the answer table rather than from this machine's cache.
        LS.AMLL_INDEX = spare
        for why, tid, meta, answers in cases:
            # `amll_index` writes what it fetched, and a later case would then
            # read it back and never ask again -- which made the request counts
            # depend on the order the cases ran in. Each starts with no index.
            try:
                spare.unlink()
            except Exception:
                pass
            fake, asked = _canned(answers)
            LS._get = fake
            got = LS.from_amll(tid, meta)
            rows.append({"why": why, "tid": tid, "meta": meta,
                         "answers": {k: (v if isinstance(v, str) else v)
                                     for k, v in answers.items()},
                         "asked": asked, "doc": got})
    finally:
        LS._get, LS.AMLL_INDEX = was_get, was_index
        try:
            spare.unlink()
        except Exception:
            pass

    _write(SOURCES / "amll.json", rows)
    found = sum(1 for r in rows if r["doc"])
    _say(f"amll: {len(rows)} case(s), {found} answered, {len(rows) - found} refused")


def dump_shared(limit: int) -> None:
    """The pieces more than one provider leans on.

    `_ne_bg` gets the most attention because it is the one that went wrong
    quietly: a bracket that opened and never closed used to swallow the rest of
    the line into a voice that never sang it.
    """
    credits = [
        ("Tory Lanez", "Tory Lanez"), ("Packy feat. Tory Lanez", "Tory Lanez"),
        ("Tory Lanez, Someone", "Someone, Tory Lanez"),
        ("Calvin Harris & Frank Ocean & Migos", "Calvin Harris"),
        ("", "Coldplay"), ("Coldplay", ""), ("", ""),
        ("YOASOBI", "\u30e8\u30a2\u30bd\u30d3"),
        ("A/B", "B"), ("A\u30fbB", "A"),
    ]
    who = [{"theirs": a, "ours": b,
            "names_theirs": LS._who(a), "names_ours": LS._who(b),
            "same_lead": LS._same_artist(a, b)[0],
            "same_any": LS._same_artist(a, b)[1]} for a, b in credits]

    def syl(text, start, end, part=False):
        return {"Text": text, "StartTime": start, "EndTime": end,
                "IsPartOfWord": part}

    lines = [
        ("nothing bracketed", [syl("Hel", 1.0, 1.5, True), syl("lo", 1.5, 2.0)]),
        ("a whole token bracketed",
         [syl("best ", 1.0, 1.5), syl("(Hahahaha)", 1.5, 2.5)]),
        ("a bracket opening mid-token",
         [syl("said (hey) to", 1.0, 3.0)]),
        ("the case that used to swallow the line",
         [syl("Do ", 1.0, 1.5), syl("(hey) ", 1.5, 2.0),
          syl("anybody ", 2.0, 2.5), syl("make it)", 2.5, 3.0)]),
        ("a bracket that never closes",
         [syl("Do ", 1.0, 1.5), syl("(hey ", 1.5, 2.0), syl("anybody", 2.0, 2.5)]),
        ("fullwidth brackets",
         [syl("\uff08Why\uff09 ", 1.0, 1.5), syl("Why was it easy", 1.5, 3.0)]),
        ("two groups in one line",
         [syl("a (one) b (two) c", 1.0, 5.0)]),
    ]
    bg = []
    for why, syls in lines:
        lead, groups = LS._ne_bg([dict(y) for y in syls])
        bg.append({"why": why, "syls": syls, "lead": lead, "groups": groups})

    notes = [
        ("\u7eaf\u97f3\u4e50\uff0c\u8bf7\u6b23\u8d4f", True),
        ("Instrumental", True), ("no lyrics", True),
        ("The lights go out", False), ("", False),
    ]
    inst = [{"text": t, "instrumental": LS._instrumental(
        [{"Text": t}] if t else [])} for t, _ in notes]

    _write(SOURCES / "shared.json",
           {"who": who, "backing": bg, "instrumental": inst})
    _say(f"shared: {len(who)} credit pair(s), {len(bg)} line(s), "
         f"{len(inst)} note(s)")


LIVE_TRACKS = [
    ("0BCPKOYdS2jbQ8iyB56Zns", "Clocks", "Coldplay",
     "A Rush of Blood to the Head", 307.0),
    ("5w9c2J52mkdntKOmRLeM2m", "Can't Hold Us", "Macklemore & Ryan Lewis",
     "The Heist", 258.0),
    ("3JvrhDOgAt6p7K8mDyZwRd", "In the End", "Linkin Park",
     "Hybrid Theory", 216.0),
    # A native title with a Latin artist, which is what a player says for this
    # repertoire and what the US storefront will not answer to: it files this
    # one as "Idol". Without a track in this shape the tape never asked a
    # second storefront, and the door that fix opened went untested.
    ("1hAloWiinXLPQUJxrJReb1", "アイドル", "YOASOBI", "THE BOOK 3", 211.7),
    # And a native title with a native artist on one side and a romanised one
    # on the other -- "感電" by "Kenshi Yonezu" is 感電 by 米津玄師 in `jp` --
    # so neither storefront writes both halves and the ISRC has to staple
    # them together.
    ("2eoJlT4ZSbTSsKXqNAqMyt", "感電", "Kenshi Yonezu", "STRAY SHEEP", 264.5),
]


def dump_live(limit: int) -> None:
    """Every provider asked for real, with the exchange written down.

    The synthetic tables elsewhere pin judgement -- which hit a provider picks
    out of a list somebody made up. This pins the other half: what the servers
    actually send, in the shapes they actually send it, including the ones no
    fixture would have thought to invent.

    Each request is recorded url -> body, and the Kotlin tests replay the
    recording rather than reaching out themselves. So the port is checked
    against real answers without either side depending on a server being up,
    or on it saying the same thing twice.

    Run this deliberately; it is the only part of this file that touches the
    network. Bodies are base64 so a KRC blob survives the round trip.
    """
    import base64
    import io
    import urllib.request

    providers = [
        ("lrclib", "from_lrclib"), ("amll", "from_amll"),
        ("netease", "from_netease"), ("kugou", "from_kugou"),
        ("qq", "from_qq"), ("mxm", "from_musixmatch"),
        ("bini", "from_bini"), ("unison", "from_unison"),
        ("genius", "from_genius"),
    ]
    # The desktop has dropped Musixmatch: a provider it no longer has is
    # skipped rather than ending the run (its old tape stays usable).
    providers = [(n, getattr(LS, f)) for n, f in providers if hasattr(LS, f)]
    # LyricsPlus is absent because it no longer exists on either side: it was
    # left out of the Android build by choice -- see tools/NOTES.md -- and has
    # since been taken out of the desktop chain altogether.

    # Taped at urlopen, not at `_get`. Half these providers have their own way
    # out -- NetEase builds its own Request for the Referer it needs,
    # Musixmatch for its app headers, Genius goes through another module
    # entirely -- so taping the shared helper caught only the ones that use it
    # and recorded nothing at all for three of them.
    real_open = urllib.request.urlopen

    class Taped(io.BytesIO):
        """A response already read, handed back as though it were fresh."""
        def __init__(self, body, status, headers):
            super().__init__(body)
            self.status = self.code = status
            self.headers = headers

        def info(self):
            return self.headers

        def geturl(self):
            return ""

        def __enter__(self):
            return self

        def __exit__(self, *a):
            self.close()
            return False

    rows = []
    try:
        for tid, title, artist, album, length in _corpus_live(limit):
            meta = {"title": title, "artist": artist, "album": album,
                    "length": length}
            for name, fn in providers:
                seen = {}

                def taping(req, *a, _seen=seen, **kw):
                    url = req.full_url if hasattr(req, "full_url") else str(req)
                    try:
                        r = real_open(req, *a, **kw)
                    except Exception:
                        # A request that FAILED is part of the exchange too.
                        # Taping only the successes left the replay unable to
                        # tell "this URL was never asked" from "this URL was
                        # asked and answered with nothing" -- and a provider
                        # that falls through to a second door on a 404 does
                        # the second thing.
                        _seen.setdefault(url, None)
                        raise
                    body = r.read()
                    _seen.setdefault(url, body)
                    return Taped(body, getattr(r, "status", 200), r.headers)

                urllib.request.urlopen = taping
                t0 = time.monotonic()
                try:
                    doc = fn(tid, meta)
                    err = ""
                except Exception as exc:                 # noqa: BLE001
                    doc, err = None, f"{type(exc).__name__}: {exc}"
                finally:
                    urllib.request.urlopen = real_open
                took = time.monotonic() - t0

                rows.append({
                    "provider": name, "tid": tid, "meta": meta,
                    "took": round(took, 2), "error": err,
                    "quality": LS.quality(doc) if doc else "none",
                    "lines": len(LS._items(doc)) if doc else 0,
                    "exchange": {u: (base64.b64encode(b).decode() if b else None)
                                 for u, b in seen.items()},
                    "bytes": sum(len(b or b"") for b in seen.values()),
                    "doc": doc,
                })
                _say(f"  {title[:18]:20} {name:11} {took:5.1f}s "
                     f"{len(seen):2} request(s) {rows[-1]['bytes'] / 1000:7.0f} kB -> "
                     f"{rows[-1]['quality']:9} {rows[-1]['lines']:3} lines"
                     + (f"  {err[:40]}" if err else ""))
    finally:
        urllib.request.urlopen = real_open

    _write(SOURCES / "live.json", rows)
    answered = sum(1 for r in rows if r["doc"])
    calls = sum(len(r["exchange"]) for r in rows)
    kb = sum(r["bytes"] for r in rows) / 1000
    _say(f"live: {len(rows)} ask(s), {answered} answered, "
         f"{calls} request(s) taped, {kb:.0f} kB")


def _corpus_live(limit: int):
    return LIVE_TRACKS[:limit] if limit else LIVE_TRACKS


def dump_hangul(limit: int) -> None:
    """Korean in Latin letters, against the standard's own worked examples.

    The thirteen the Revised Romanization publishes are here by name, because
    they are what the rule was checked against when it was written, plus every
    Korean line the corpus happens to carry.
    """
    words = [
        # The standard's worked examples.
        "\ud55c\uad6d\uc5b4", "\uc2e0\ub77c", "\ubc31\ub9c8", "\uc655\uc2ed\ub9ac",
        "\uc88b\uace0", "\ub193\ub2e4", "\ud574\ub3cb\uc774", "\uac19\uc774",
        "\uad6d\ub9dd", "\uc885\ub85c", "\uc548\uc591", "\uc57d\uc218",
        "\uc88b\uc740",
        # And the shapes that broke it before: a lone jamo, punctuation, a
        # mixed line, and nothing at all.
        "\uc0ac\ub791", "\uc548\ub155\ud558\uc138\uc694",
        "Hello \uc138\uc0c1", "\uc544\uc774\uc720 (IU)", "", " ",
        "\ub2e4\uc2dc \ub9cc\ub098\uc694",
    ]
    for path in _corpus_ttml(limit):
        body = LS.parse_ttml(path.read_text(encoding="utf-8"))
        for item in LS._items(body or {}):
            text = str(item.get("Text") or "").strip()
            if text and any("\uac00" <= c <= "\ud7a3" for c in text):
                words.append(text)

    rows = [{"text": w, "pieces": SL.hangul_pieces(w),
             "reading": SL.hangul_reading(w)}
            for w in sorted(dict.fromkeys(words))]
    _write(SYLLABLES / "hangul.json", rows)
    korean = sum(1 for r in rows if r["reading"] != r["text"])
    _say(f"hangul: {len(rows)} string(s), {korean} romanised")


def dump_kana(limit: int) -> None:
    """Kana in Latin letters, as pykakasi spells it.

    Generated rather than collected: there is not one Japanese line in this
    corpus, so a fixture drawn from it would test nothing. What is asked for
    instead is every kana on its own, every small-kana pair, every sokuon and
    long-mark shape, and a few hundred random runs of them -- which is a
    harsher test than real lyrics, because real lyrics do not contain
    \u30f4\u30a9\u30c3\u30fc.
    """
    import random

    k = SL._kakasi()
    if not k:
        _say("kana: pykakasi is not installed; nothing to compare against")
        return

    def rom(s):
        return "".join(x.get("hepburn", "") for x in k.convert(s))

    kana = [chr(c) for c in range(0x30A1, 0x30FB)]
    hira = [chr(c) for c in range(0x3041, 0x3097)]
    words = []
    words += kana + hira
    for a in kana:
        for b in "\u30a1\u30a3\u30a5\u30a7\u30a9\u30e3\u30e5\u30e7\u30ee":
            words.append(a + b)
    for a in kana:
        words.append("\u30c3" + a)
        words.append(a + "\u30fc")
    words += ["\u30fc", "\u30c3", "\u30fc\u30fc", "\u30c3\u30c3",
              "\u30c3\u30c1", "\u30ad\u30e3\u30c3\u30c8"]

    rnd = random.Random(11)
    pool = kana + hira
    for _ in range(400):
        words.append("".join(rnd.choice(pool) for _ in range(rnd.randint(2, 7))))

    rows = [{"kana": w, "romaji": rom(w)} for w in sorted(dict.fromkeys(words)) if w]
    _write(SYLLABLES / "kana.json", rows)
    _say(f"kana: {len(rows)} string(s)")


def dump_japanese(limit: int) -> None:
    """Japanese readings, line by line and syllable by syllable.

    Taken from the real hand-timed file rather than invented, because the thing
    under test is the SEGMENTER -- whether a word is read as a word -- and that
    only shows on real sentences.

    This is the one set the Kotlin side is not expected to match outright. It
    segments with Kuromoji where this segments with pykakasi, and the two carry
    different dictionaries; the spelling of a kana agrees by construction (see
    `kana.json`) but the choice of reading is a judgement each makes for
    itself. The test measures the agreement and says what it is.
    """
    if not SL._kakasi():
        _say("japanese: pykakasi is not installed; nothing to compare against")
        return

    rows = []
    for path in sorted(ROOT.glob("*.ttml")):
        body = LS.parse_ttml(path.read_text(encoding="utf-8"))
        items = LS._items(body or {})
        if not any(SL.KANA.search(str(i.get("Text") or "")) for i in items):
            continue
        for item in items:
            text = str(item.get("Text") or "").strip()
            if not text:
                continue
            syls = [str(y.get("Text") or "")
                    for y in ((item.get("Lead") or {}).get("Syllables") or [])]
            read, _owner = SL.line_readings(syls) if syls else ([], [])
            rows.append({"file": path.name, "text": text,
                         "whole": SL.reading(text),
                         "syllables": syls, "readings": read})
    _write(SYLLABLES / "japanese.json", rows)
    _say(f"japanese: {len(rows)} line(s) from "
         f"{len({r['file'] for r in rows})} file(s)")


ROMAN_TRACKS = [
    ("Odo", "Ado"), ("\u8e0a", "Ado"),
    ("Idol", "YOASOBI"), ("\u591c\u306b\u99c6\u3051\u308b", "YOASOBI"),
    ("Koi", "\u661f\u91ce\u6e90"),
    ("Nobody Has This Song At All", "Nobody"),
]


def dump_romanization(limit: int) -> None:
    """Somebody's romanisation of a song, found on Genius.

    Recorded for both spellings of the same song, because that is where it
    went wrong: searched under its romanised name, Ado's song returns a parody
    page filed as a romanisation and the genuine page not at all, and the fix
    is to find the SONG and follow its own translation link instead.
    """
    import base64
    import io
    import urllib.request

    token = LS.genius_token()
    if not token:
        _say("romanization: no Genius token on this machine; skipped")
        return

    real_open = urllib.request.urlopen

    class Taped(io.BytesIO):
        def __init__(self, body, status, headers):
            super().__init__(body)
            self.status = self.code = status
            self.headers = headers

        def info(self):
            return self.headers

        def geturl(self):
            return ""

        def __enter__(self):
            return self

        def __exit__(self, *a):
            self.close()
            return False

    rows = []
    try:
        for title, artist in (ROMAN_TRACKS[:limit] if limit else ROMAN_TRACKS):
            seen = {}

            def taping(req, *a, _seen=seen, **kw):
                url = req.full_url if hasattr(req, "full_url") else str(req)
                try:
                    r = real_open(req, *a, **kw)
                except Exception:
                    _seen.setdefault(url, None)
                    raise
                body = r.read()
                _seen.setdefault(url, body)
                return Taped(body, getattr(r, "status", 200), r.headers)

            urllib.request.urlopen = taping
            try:
                got = GR.find_romanization(token, title, artist, timeout=8.0)
            except Exception as exc:                     # noqa: BLE001
                got = None
                _say(f"  {title} raised {type(exc).__name__}: {exc}")
            finally:
                urllib.request.urlopen = real_open

            lines, hit = got if got else ([], None)
            rows.append({
                "title": title, "artist": artist,
                "page": (hit or {}).get("title") or "",
                "page_id": (hit or {}).get("id"),
                "lines": lines,
                "exchange": {u: (base64.b64encode(b).decode() if b else None)
                             for u, b in seen.items()},
            })
            _say(f"  {title[:20]:22}/{artist[:12]:14} {len(seen):2} request(s) -> "
                 f"{(rows[-1]['page'] or '(none)')[:44]}")
    finally:
        urllib.request.urlopen = real_open

    _write(SYLLABLES / "romanization.json", rows)
    found = sum(1 for r in rows if r["lines"])
    _say(f"romanization: {len(rows)} ask(s), {found} found")


def dump_pairing(limit: int) -> None:
    """Which line of one document answers for which line of another.

    Recorded over the same pairs `blend.json` uses, because this is the floor
    the blend stands on: get the pairing wrong and every timing after it is
    attached to the wrong words, which looks like a working document.

    The refusals matter as much as the pairings. `_pair` answers None where the
    donor is about a different recording, and the mismatched pairs here are
    exactly that case.
    """
    rows = []

    def one(why, base, donor):
        bit = LS._items(SL.payload(base))
        dit = LS._items(SL.payload(donor))
        if not bit or not dit:
            return
        a = [LS._key(SL.line_text(i)) for i in bit]
        b = [LS._key(SL.line_text(i)) for i in dit]
        pairs = LS._pair(bit, dit)
        rows.append({
            "case": why,
            "a": a, "b": b,
            "pairs": (None if pairs is None
                      else {str(k): v for k, v in sorted(pairs.items())}),
            "timely": (None if pairs is None else
                       {str(k): v for k, v in
                        sorted(LS._timely(dict(pairs), bit, dit).items())}),
            "coherent": (None if pairs is None
                         else LS._coherent(pairs, bit, dit)),
            "base": base, "donor": donor,
        })

    for name, base, donor in _real_pairs():
        one(f"real:{name}", base, donor)

    donors = []
    for path in _corpus_cached(0):
        rec = _stored(path)
        if rec is None:
            continue
        if len(LS._items(rec["doc"])) >= 8:
            donors.append((path.stem, rec["doc"]))
        if len(donors) >= (limit or 8):
            break
    for n, (tid, doc) in enumerate(donors):
        one(f"self:{tid}", doc, doc)
        one(f"shift:{tid}", doc, _shifted(doc, 0.42))
        one(f"thin:{tid}", doc, _thinned(doc, 3))
        other = donors[(n + 1) % len(donors)]
        if other[0] != tid:
            one(f"mismatch:{tid}", doc, other[1])

    _write(SOURCES / "pairing.json", rows)
    refused = sum(1 for r in rows if r["pairs"] is None)
    _say(f"pairing: {len(rows)} case(s), {refused} refused as another recording")


def dump_drift(limit: int) -> None:
    """How far two clocks over one recording sit apart, and how steadily."""
    import random

    rows = []

    def one(why, base, donor):
        bit = LS._items(SL.payload(base))
        dit = LS._items(SL.payload(donor))
        pairs = LS._pair(bit, dit)
        if pairs is None:
            return
        rows.append({
            "case": why, "base": base, "donor": donor,
            "pairs": {str(k): v for k, v in sorted(pairs.items())},
            "offsets": LS._offsets(bit, dit, pairs),
            "wander": LS._wander(bit, dit, pairs),
            "drift": {str(k): v for k, v in sorted(LS._drift(bit, dit, pairs).items())},
        })

    for name, base, donor in _real_pairs():
        one(f"real:{name}", base, donor)
    donors = []
    for path in _corpus_cached(0):
        rec = _stored(path)
        if rec is None:
            continue
        if len(LS._items(rec["doc"])) >= 8:
            donors.append((path.stem, rec["doc"]))
        if len(donors) >= (limit or 6):
            break
    rnd = random.Random(5)
    for tid, doc in donors:
        one(f"self:{tid}", doc, doc)
        one(f"shift:{tid}", doc, _shifted(doc, 0.42))
        one(f"stretch:{tid}", doc, _shifted(doc, 0.0, 1.004))
        # A donor whose lines wander rather than drift evenly.
        jumpy = copy.deepcopy(doc)
        for item in LS._items(jumpy):
            by = rnd.uniform(-1.2, 1.2)
            for holder in [item, item.get("Lead") or {}]:
                for k in ("StartTime", "EndTime"):
                    if isinstance(holder.get(k), (int, float)):
                        holder[k] = round(holder[k] + by, 3)
        one(f"jumpy:{tid}", doc, jumpy)

    # `_steadier` takes measurements, not documents, so it is asked directly.
    steady = []
    for mine in ((None, 0.0), (0.1, 0.0), (0.9, 0.0), (0.1, 0.5), (0.1, 0.2)):
        for theirs in ((None, None), (0.1, None), (0.9, 0.1), (0.1, 0.1), (0.1, 0.45)):
            steady.append({"mine": list(mine), "theirs": list(theirs),
                           "steadier": LS._steadier(mine, theirs)})

    # ...and `_between` is arithmetic over anchors.
    anchors = [(0.0, 0.5), (10.0, 10.8), (20.0, 21.4), (30.0, 31.0)]
    tween = [{"t": t, "at": LS._between(anchors, t)}
             for t in (-5.0, 0.0, 5.0, 10.0, 15.0, 20.0, 25.0, 30.0, 40.0)]

    _write(SOURCES / "drift.json",
           {"docs": rows, "steadier": steady,
            "between": {"anchors": [list(a) for a in anchors], "asked": tween}})
    _say(f"drift: {len(rows)} document pair(s), {len(steady)} steadier case(s)")


def dump_relay(limit: int) -> None:
    """Our words re-cut along somebody else's syllable boundaries.

    Taken from real document pairs, because the cases this has to survive are
    spelling disagreements between two real transcriptions, and nobody invents
    those convincingly. The made-up ones at the end are the shapes the
    docstrings name by hand: a contraction cut at its apostrophe, a masked
    word, a donor that holds two of our words in one token.
    """
    rows = []

    def one(why, text, syls, floor=None):
        got = (LS._relay(text, syls) if floor is None
               else LS._relay(text, syls, floor))
        rows.append({"why": why, "text": text, "syls": syls,
                     "floor": floor, "out": got})

    seen = 0
    for name, base, donor in _real_pairs():
        bit = LS._items(SL.payload(base))
        dit = LS._items(SL.payload(donor))
        pairs = LS._pair(bit, dit)
        if not pairs:
            continue
        for i, j in sorted(pairs.items()):
            syls = ((dit[j].get("Lead") or {}).get("Syllables") or [])
            if not syls:
                continue
            one(f"{name}:{i}", SL.line_text(bit[i]), syls)
            seen += 1
            if seen >= (limit or 120):
                break
        if seen >= (limit or 120):
            break

    def syl(text, s, e, part=False):
        return {"Text": text, "StartTime": s, "EndTime": e, "IsPartOfWord": part}

    made = [
        ("spelled the same",
         "Hello there", [syl("Hello ", 1.0, 1.5), syl("there", 1.5, 2.0)]),
        ("a letter dropped",
         "nothing left", [syl("nothin ", 1.0, 1.5), syl("left", 1.5, 2.0)]),
        ("a word masked",
         "the fucking thing",
         [syl("the ", 1.0, 1.2), syl("****ing ", 1.2, 1.8), syl("thing", 1.8, 2.2)]),
        ("a contraction cut at its apostrophe",
         "It's never too late",
         [syl("It ", 1.0, 1.2), syl("is ", 1.2, 1.4), syl("never ", 1.4, 1.8),
          syl("too ", 1.8, 2.0), syl("late", 2.0, 2.4)]),
        ("two of our words in one token",
         "let me go", [syl("let me ", 1.0, 1.8), syl("go", 1.8, 2.2)]),
        ("nothing alike at all",
         "Hello there", [syl("\u5b8c\u5168\u9055\u3046 ", 1.0, 1.5),
                         syl("\u3082\u306e", 1.5, 2.0)]),
        ("the donor has no timings",
         "Hello there", [{"Text": "Hello "}, {"Text": "there"}]),
        ("a looser floor lets it through",
         "nothing left", [syl("nothn ", 1.0, 1.5), syl("lft", 1.5, 2.0)]),
    ]
    for why, text, syls in made:
        one(f"made:{why}", text, syls)
    one("made:a looser floor lets it through (0.65)",
        "nothing left",
        [syl("nothn ", 1.0, 1.5), syl("lft", 1.5, 2.0)], floor=0.65)

    _write(SOURCES / "relay.json", rows)
    cut = sum(1 for r in rows if r["out"])
    _say(f"relay: {len(rows)} line(s), {cut} re-cut, {len(rows) - cut} refused")


def dump_restream(limit: int) -> None:
    """A donor read as one stream of syllables, cut at the base's line ends."""
    rows = []

    def one(why, base, donor):
        bit = LS._items(SL.payload(base))
        dit = LS._items(SL.payload(donor))
        if not bit or not dit:
            return
        rows.append({
            "why": why, "base": base, "donor": donor,
            "apart": sorted(LS._filed_apart({"Content": dit})),
            "restream": LS._restream(bit, dit),
        })

    for name, base, donor in _real_pairs():
        one(f"real:{name}", base, donor)
    donors = []
    for path in _corpus_cached(0):
        rec = _stored(path)
        if rec is None:
            continue
        if len(LS._items(rec["doc"])) >= 8:
            donors.append((path.stem, rec["doc"]))
        if len(donors) >= (limit or 6):
            break
    for n, (tid, doc) in enumerate(donors):
        one(f"self:{tid}", doc, doc)
        # A donor that breaks its lines somewhere else entirely: every pair of
        # lines joined into one, which is the case the re-stream exists for.
        merged = copy.deepcopy(doc)
        items = LS._items(merged)
        fused = []
        for i in range(0, len(items) - 1, 2):
            a, b = items[i], items[i + 1]
            syls = (((a.get("Lead") or {}).get("Syllables") or [])
                    + ((b.get("Lead") or {}).get("Syllables") or []))
            if not syls:
                continue
            fused.append({"Text": (a.get("Text") or "") + " " + (b.get("Text") or ""),
                          "StartTime": a.get("StartTime"), "EndTime": b.get("EndTime"),
                          "Lead": {"Syllables": syls,
                                   "StartTime": a.get("StartTime"),
                                   "EndTime": b.get("EndTime")}})
        if fused:
            merged["Content"] = fused
            one(f"merged:{tid}", doc, merged)
        other = donors[(n + 1) % len(donors)]
        if other[0] != tid:
            one(f"mismatch:{tid}", doc, other[1])

    # _unaside and _kin, asked directly.
    asides = [("Mind (Gonna run away, gonna run away)", ["gonnarunaway"]),
              ("Hello (yeah) there", ["yeah"]),
              ("Hello (yeah) there", []),
              ("Heard the catalog, you know I got some scars", ["youknow"])]
    aside = [{"text": t, "apart": a, "out": LS._unaside(t, set(a))} for t, a in asides]
    kin = [{"a": a, "b": b, "kin": LS._kin(a, b)} for a, b in
           [("yes", "yesyes"), ("woo", "woowoo"), ("youknow", "heardthecatalogyouknow"),
            ("", "yes"), ("abc", "abc")]]

    _write(SOURCES / "restream.json",
           {"docs": rows, "unaside": aside, "kin": kin})
    cut = sum(1 for r in rows if r["restream"])
    _say(f"restream: {len(rows)} pair(s), {cut} re-streamed")


def dump_graft(limit: int) -> None:
    """Lending a word-timed document's timings to a line-timed one's lines.

    Three things at once, because they only ever run together: `_retime`, which
    re-pairs a line the aligner put on the wrong repeat of itself; `_regroup`,
    which times the lines the two sides cut in different places; and
    `graft_syllables`, the whole path, which is the only thing that proves the
    two agree about what they hand each other.

    The base has to be line-timed and the donor word-timed or the graft stands
    down before it starts, so the inputs are made: a real document dropped to
    its line stamps is exactly the shape Spicy Lyrics arrives in.
    """
    rows = []

    def one(why, base, donor):
        bdoc, ddoc = SL.payload(base), SL.payload(donor)
        bit, dit = LS._items(bdoc), LS._items(ddoc)
        if not bit or not dit:
            return
        from difflib import SequenceMatcher
        a = [LS._key(SL.line_text(i)) for i in bit]
        b = [LS._key(SL.line_text(i)) for i in dit]
        sm = SequenceMatcher(None, a, b, autojunk=False)
        pairs = {i + k: j + k for i, j, n in sm.get_matching_blocks()
                 for k in range(n) if a[i + k]}
        mate = dict(pairs)
        mate.update(LS._near_pairs(a, b, mate))
        mate = LS._timely(mate, bit, dit)
        retimed = LS._retime(a, b, bit, dit, mate)
        mate2 = dict(mate)
        mate2.update(retimed)
        regrouped = LS._regroup(a, b, bit, dit, mate2)
        rows.append({
            "why": why, "base": base, "donor": donor,
            "mate": {str(k): v for k, v in sorted(mate.items())},
            "retime": {str(k): v for k, v in sorted(retimed.items())},
            "regroup": {str(k): {"start": v[0], "end": v[1], "syls": v[2]}
                        for k, v in sorted(regrouped.items())},
            "grafted": LS.graft_syllables(base, donor),
        })

    for name, base, donor in _real_pairs():
        one(f"real:{name}", _line_level(base), donor)
        one(f"swapped:{name}", _line_level(donor), base)

    donors = []
    for path in _corpus_cached(0):
        rec = _stored(path)
        if rec is None:
            continue
        if len(LS._items(rec["doc"])) >= 8 and LS.quality(rec["doc"]) == "syllable":
            donors.append((path.stem, rec["doc"]))
        if len(donors) >= (limit or 8):
            break
    for n, (tid, doc) in enumerate(donors):
        # The plain case: the same song, one side with its words' timings
        # taken away. Everything should come back.
        one(f"self:{tid}", _line_level(doc), doc)
        # A donor that cuts its lines somewhere else, which is what _regroup
        # is for -- every pair of lines fused into one.
        merged = copy.deepcopy(doc)
        items = LS._items(merged)
        fused = []
        for i in range(0, len(items) - 1, 2):
            a, b = items[i], items[i + 1]
            syls = (((a.get("Lead") or {}).get("Syllables") or [])
                    + ((b.get("Lead") or {}).get("Syllables") or []))
            if not syls:
                continue
            fused.append({"Text": (a.get("Text") or "") + " " + (b.get("Text") or ""),
                          "StartTime": a.get("StartTime"), "EndTime": b.get("EndTime"),
                          "Lead": {"Syllables": syls,
                                   "StartTime": a.get("StartTime"),
                                   "EndTime": b.get("EndTime")}})
        if fused:
            broken = copy.deepcopy(doc)
            broken["Content"] = fused
            one(f"fused:{tid}", _line_level(doc), broken)
            one(f"split:{tid}", _line_level(broken), doc)
        # A donor a long way off its own clock, which is what _retime sees.
        one(f"shifted:{tid}", _line_level(doc), _shifted(doc, 12.0))
        other = donors[(n + 1) % len(donors)]
        if other[0] != tid:
            one(f"mismatch:{tid}", _line_level(doc), other[1])

    # _retime, asked directly.
    #
    # The corpus never fires it: it needs the aligner to have taken the WRONG
    # repeat of a line and _timely to have thrown that pair out, leaving the
    # right repeat standing free -- a shape no pair of real documents here
    # happens to make. Built by hand rather than left untested, because a
    # function nothing exercises is a function nobody knows the port of.
    def _fake(rows):
        out = []
        for text, st in rows:
            ws = text.split()
            syls = [{"Text": w + (" " if k < len(ws) - 1 else ""),
                     "StartTime": st + k * 0.5, "EndTime": st + k * 0.5 + 0.5,
                     "IsPartOfWord": False} for k, w in enumerate(ws)]
            out.append({"Text": text, "StartTime": st,
                        "EndTime": st + len(syls) * 0.5,
                        "Lead": {"Syllables": syls, "StartTime": st,
                                 "EndTime": st + len(syls) * 0.5}})
        return out

    ours = _fake([("opening line", 0), ("caught in the middle", 20),
                  ("second verse", 30), ("caught in the middle", 40),
                  ("closing line", 60)])
    theirs = _fake([("opening line", 0), ("caught in the middle", 20),
                    ("second verse", 30), ("caught in the middle", 40),
                    ("closing line", 60), ("caught in the middle", 95)])
    far = _fake([("opening line", 0), ("caught in the middle", 20),
                 ("second verse", 30), ("caught in the middle", 71),
                 ("closing line", 60)])
    retimes = []
    for why, bit, dit, mate in (
            ("free repeat where it belongs", ours, theirs, {0: 0, 1: 1, 2: 2, 4: 4}),
            ("the wrong repeat taken instead", ours, theirs, {0: 0, 1: 5, 2: 2, 4: 4}),
            ("nothing near enough to be it", ours, far, {0: 0, 1: 1, 2: 2, 4: 4}),
            ("every donor line already spoken for", ours, ours,
             {0: 0, 1: 1, 2: 2, 3: 3, 4: 4}),
            ("no anchors to interpolate from", ours, theirs, {})):
        a = [LS._key(SL.line_text(i)) for i in bit]
        b = [LS._key(SL.line_text(i)) for i in dit]
        retimes.append({
            "why": why, "base": {"Type": "Syllable", "Content": bit},
            "donor": {"Type": "Syllable", "Content": dit},
            "mate": {str(k): v for k, v in sorted(mate.items())},
            "retime": {str(k): v for k, v in
                       sorted(LS._retime(a, b, bit, dit, mate).items())},
        })

    _write(SOURCES / "graft.json", {"pairs": rows, "retime": retimes})
    got = sum(1 for r in rows if r["grafted"])
    moved = (sum(len(r["retime"]) for r in rows)
             + sum(len(r["retime"]) for r in retimes))
    again = sum(len(r["regroup"]) for r in rows)
    _say(f"graft: {len(rows)} pair(s) and {len(retimes)} built by hand, "
         f"{got} grafted, {moved} line(s) re-timed, {again} re-grouped")


def dump_layout(limit: int) -> None:
    """Where the words go: the wrapping, with the font taken out of it.

    Qt and Android do not measure text the same way and never will, so a
    fixture of real pixel positions would compare two font stacks rather than
    two implementations. The measurer is stubbed instead -- every character is
    ten units wide -- and then the WRAPPING is a pure function of the text, the
    flags and the width, and the two sides have to agree about it exactly.

    What that pins is everything the algorithm actually decides: which pieces
    are one word, which word starts a new row, which piece is too wide to stand
    alone and gets cut per character, and where the split piece's timings land.
    """
    class Ruler:
        """A QFontMetricsF that measures in characters."""
        def horizontalAdvance(self, txt):
            return 10.0 * len(txt)

        def height(self):
            return 10.0

    L = _gui()
    # The non-Latin files first, and a width narrow enough to cut a word in
    # half. Without either, 657 lines wrapped and NOT ONE exercised the
    # per-character split -- which is the branch the whole thing exists for,
    # because a Japanese line carries no spaces and arrives as one token.
    files = _corpus_ttml(limit)
    said = {}
    for path in files:
        said[path] = bool(re.search(
            r"[\u3040-\u30ff\u4e00-\u9fff\uac00-\ud7af]",
            path.read_text(encoding="utf-8", errors="replace")))
    picked = ([p for p in files if said[p]] + [p for p in files if not said[p]])[:16]

    rows = []
    for path in sorted(picked):
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if doc is None:
            continue
        lines = SL.timeline(doc)
        for width in (60, 200, 380, 640):
            for n, ln in enumerate(lines[:14]):
                pieces = [tuple(y) for y in ln["syls"]]
                if not pieces:
                    continue
                fm = Ruler()
                shape = L.wrap_shape(pieces, fm, float(width), "left")
                stamped = L.stamp_rows(shape, pieces)
                rows.append({
                    "file": path.name, "line": n, "width": width,
                    "pieces": [list(pc) for pc in pieces],
                    "rows": [[list(f) for f in r] for r in shape[0]],
                    "chunks": {str(k): v for k, v in shape[1].items()},
                    "stamped": [[list(f) for f in r] for r in stamped],
                })
    # Lines no file of the corpus holds: read from the right, mixed, closing marks as
    # words of their own, and words cut between two letters.
    said = ["\u062d\u0628\u064a\u0628\u064a \u064a\u0627 \u0646\u0648\u0631 \u0627\u0644\u0639\u064a\u0646",
            "\u05e9\u05dc\u05d5\u05dd \u05dc\u05da my old friend \u05d5\u05e2\u05d5\u05d3 \u05d9\u05d5\u05dd",
            "\u0623\u0646\u0627 love you \u062c\u062f\u0627 , \u062d\u0628\u064a\u0628\u064a !",
            "hold me , darling ) tonight ? yes", "Supercalifragilistic Na-na-na-na-na-na-na \u0421\u0443\u043f\u0435\u0440\u043a\u0430\u043b\u0438\u0444\u0440\u0430\u0433\u0438"]
    for n, text in enumerate(said):
        for cut in (0, 2):                       # whole words, then split after every 2nd letter
            pieces, t = [], 1.0
            for word in text.split(" "):
                parts = [word[k:k + cut] for k in range(0, len(word), cut)] if cut else [word]
                for k, part in enumerate(parts):
                    pieces.append((t, t + 0.4, part, k < len(parts) - 1))
                    t += 0.4
            for width in (60, 130, 200, 640):
                for align in ("left", "right", "centre"):
                    shape = L.wrap_shape(pieces, Ruler(), float(width), align)
                    rows.append({
                        "file": "made up", "line": n, "width": width, "align": align,
                        "pieces": [list(pc) for pc in pieces],
                        "rows": [[list(f) for f in r] for r in shape[0]],
                        "chunks": {str(k): v for k, v in shape[1].items()},
                        "stamped": [[list(f) for f in r] for r in L.stamp_rows(shape, pieces)],
                    })
    _write(RENDER / "layout.json", rows)
    wrapped = sum(1 for r in rows if len(r["rows"]) > 1)
    cut = sum(1 for r in rows if r["chunks"])
    _say(f"layout: {len(rows)} line(s) at 4 width(s), "
         f"{wrapped} that wrapped, {cut} with a piece cut per character")


def dump_flow(limit: int) -> None:
    """The stack's arithmetic, with the font and the window stubbed out.

    `Flow` draws through a window it keeps as `self.v`, and almost all of it is
    pixels. Three things in it are not, and they are the three that decide what
    the reader sees moving:

      * `rise_plan` -- when each fragment sets off, and in what ORDER. The
        stamps are not always in reading order and the rise has to be.
      * `sung_edge` -- how far along a row the voice has got, walking a run
        from the start rather than taking the furthest lit fragment.
      * `word_lifts` -- how far each fragment has actually travelled, held down
        to whatever the one in front of it reached.

    None of them touch a glyph, so all three can be asked of a stub and the
    answers compared exactly.
    """
    L = _gui()
    RD = desk.whole("renderers")

    class Ruler:
        """A QFontMetricsF that measures in characters."""
        def horizontalAdvance(self, txt):
            return 10.0 * len(txt)

        def height(self):
            return 10.0

    class Window:
        """Just enough window for the arithmetic to run."""
        rise = 1.0
        blur_scale = 1.0
        browse = 0.0
        focus = 0
        float_up = 0.0

        def devicePixelRatioF(self):
            return 1.0

        def lyric_fm(self, _bg):
            return Ruler()

    flow = RD.Flow(Window())
    rows_out = []
    for path in _corpus_ttml(limit)[:10]:
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if doc is None:
            continue
        lines = SL.timeline(doc)
        for n, ln in enumerate(lines[:12]):
            pieces = [tuple(y) for y in ln["syls"]]
            if not pieces:
                continue
            fm = Ruler()
            rows = L.stamp_rows(L.wrap_shape(pieces, fm, 380.0, "left"), pieces)
            span = [t for f in (r for row in rows for r in row)
                    for t in (f[3], f[4]) if t is not None]
            if not span:
                continue
            lo, hi = min(span), max(span)
            asks = []
            for k in range(0, 25):
                at = round(lo - 0.5 + (hi - lo + 1.0) * k / 24.0, 4)
                asks.append({
                    "at": at,
                    "edges": [flow.sung_edge(row, at) for row in rows],
                    "lifts": [{str(f_i): lift for f_i, lift in d.items()}
                              for d in flow.frag_lifts(rows, 10.0 * 0.055, at)],
                })
            rows_out.append({
                "file": path.name, "line": n,
                "rows": [[list(f) for f in r] for r in rows],
                "rise_plan": [list(x) for x in flow.rise_plan(rows)],
                "asks": asks,
            })

    # The float-up flights and what focus does to a line, both of which are
    # pure arithmetic off the clock. `float_of` is deliberately clock-driven
    # and not wall-driven, so the same second of the song answers the same
    # twice -- which is the only reason it can be in a fixture at all.
    class Floaty(Window):
        float_up = 1.0

    floaty = RD.Flow(Floaty())
    flights = []
    for up in (0.5, 1.0, 2.0):
        Floaty.float_up = up
        for at in (10.0,):
            for pos in (9.9, 10.0, 10.1, 10.5, 11.0, 12.0, 14.0):
                got = floaty.float_of(at, pos)
                flights.append({"up": up, "at": at, "pos": pos,
                                "flight": list(got) if got else None})
    Floaty.float_up = 1.0
    dots = []
    for ln in ({"start": 10.0, "end": 30.0}, {"start": None, "end": 12.0}):
        for pos in (10.0, 20.0, 27.0, 28.5, 29.5, 30.0):
            got = floaty.dot_flights(ln, pos)
            dots.append({"line": ln, "pos": pos,
                         "dots": [list(d) if d else None for d in got] if got else None})

    class Focused(Window):
        focus = 0

    focus = []
    for n in (0, 1, 2, 4):
        Focused.focus = n
        f = RD.Flow(Focused())
        for dist in range(0, 8):
            got = f.focus_trim(dist)
            focus.append({"focus": n, "dist": dist,
                          "trim": list(got) if got else None})

    # The springs, stepped at a FIXED rate and written down frame by frame.
    #
    # This is the one thing in the renderer that cannot be checked by looking
    # at a single moment: a spring's position at t depends on every step taken
    # to get there, so the fixture is a trace and the port has to walk the same
    # one. Stepped rather than run off a clock for exactly that reason -- a
    # spring driven by the wall diverges between two machines within a second,
    # which is why `renderer.now` is injectable in the first place.
    springs = []
    for stiff, damp, mass in ((100.0, 10.0, 1.0),     # the default
                              (220.0, 32.6, 1.0),     # a fast song
                              (90.0, 15.0, 1.0),      # seeking
                              (100.0, 40.0, 1.0)):    # overdamped
        for delay in (0.0, 0.12):
            sp = RD.Spring(0.0)
            sp.set_params(stiff, damp, mass)
            trace = []
            for frame in range(90):
                if frame == 5:
                    sp.set_target(100.0, delay)
                if frame == 45:
                    # Re-aimed mid-flight, which is the case the velocity
                    # argument exists for.
                    sp.set_target(-40.0)
                sp.update(1.0 / 60.0)
                trace.append(round(sp.value, 9))
            springs.append({"stiff": stiff, "damp": damp, "mass": mass,
                            "delay": delay, "trace": trace,
                            "arrived": sp.arrived()})

    policy = [{"seeking": sk, "gap": g,
               "out": list(RD._spring_policy(sk, g))}
              for sk in (False, True)
              for g in (None, 0.05, 0.1, 0.25, 0.5, 0.8, 2.0)]

    # The AMLL column's decisions: is this a seek, did a tap land on a line,
    # and which line is the column built around. All three are arithmetic over
    # a sequence of frames -- `_focal` remembers what it answered last, and
    # `_seeking` remembers where the song was -- so like the springs they are
    # recorded as a WALK rather than as a set of independent questions.
    class Amlled(Window):
        """A window whose lines and focus a trace can drive."""
        def __init__(self, lines):
            self.lines = lines
            self._focus = 0
            self._live = []

        def focus_line(self, _pos):
            return self._focus

        def sounding(self, _pos):
            return self._live

    def _fake_lines(starts):
        return [{"start": st, "end": None if st is None else st + 2.0,
                 "text": f"line {k}", "background": False,
                 "syls": [], "opposite": False, "group": k}
                for k, st in enumerate(starts)]

    amll_rows = []
    lines = _fake_lines([0.0, 3.0, 6.0, 9.0, 12.0, 15.0, 18.0])
    for why, frames in (
            ("played straight through",
             [(0.0, 0.016, True, 0), (0.016, 0.016, True, 0),
              (1.0, 0.016, True, 0), (3.0, 0.016, True, 1),
              (3.1, 0.016, True, 1), (6.0, 0.016, True, 2)]),
            ("dragged along the bar",
             [(0.0, 0.016, True, 0), (9.0, 0.016, True, 3),
              (2.0, 0.016, True, 0), (15.0, 0.016, True, 5)]),
            ("tapped exactly on a line",
             [(0.0, 0.016, True, 0), (12.0, 0.016, True, 2),
              (12.1, 0.016, True, 2), (12.2, 0.016, True, 4)]),
            ("a frame that took a whole second",
             [(0.0, 0.016, True, 0), (1.0, 1.0, True, 0),
              (2.0, 1.0, True, 0)]),
            ("paused, and the clock stood still",
             [(6.0, 0.016, False, 2), (6.0, 0.016, False, 2),
              (6.0, 0.5, False, 2)]),
            ("the focus jumped backwards",
             # After a frame too long to call a seek: held three frames, then let back.
             [(9.0, 0.016, True, 3), (0.5, 5.0, True, 0),
              (0.6, 0.016, True, 0), (0.7, 0.016, True, 0),
              (0.8, 0.016, True, 0)])):
        win = Amlled(lines)
        am = RD.Amll(win)
        walk = []
        for pos, took, playing, says in frames:
            win._focus = says
            win._live = [says]
            sk = am._seeking(pos, took, playing)
            fc = am._focal(pos, len(lines), sk)
            says = SL.focus_index(lines, pos)       # what _focal itself asks
            walk.append({"pos": pos, "took": took, "playing": playing,
                         "focus": says, "seeking": sk, "focal": fc,
                         "clicked": am._clicked(pos, len(lines)),
                         "gap": am._gap(fc)})
        amll_rows.append({"why": why, "starts": [ln["start"] for ln in lines],
                          "walk": walk})

    # The pinned renderers' index: which lines get a place of their own, which
    # ad-lib hangs off which line, and what "the next one" means once an
    # ad-lib sits between two lines. That last is the whole reason `rank`
    # exists -- two lines sung one after the other are two apart with an
    # ad-lib between them, and anything alternating on the raw index puts both
    # in the same band, each printed through the last.
    class Held:
        def __init__(self, lines):
            self.lines = lines
            self.synced = True
            self._focus = 0
            self._live = []

        def focus_line(self, _pos):
            return self._focus

        def sounding(self, _pos):
            return self._live

        activation = {}

    def _voiced(spec):
        """(group, background, start) triples as the window's lines."""
        return [{"group": g, "background": bg, "start": st,
                 "end": None if st is None else st + 2.0,
                 "text": f"{'bg' if bg else 'ln'}{g}", "syls": [],
                 "opposite": False}
                for g, bg, st in spec]

    shapes = {
        "plain": [(0, False, 0.0), (1, False, 3.0), (2, False, 6.0)],
        "an ad-lib in every line": [
            (0, False, 0.0), (0, True, 1.0), (1, False, 3.0), (1, True, 4.0),
            (2, False, 6.0), (2, True, 7.0)],
        "an ad-lib that opens before its line": [
            (0, True, 0.0), (0, False, 0.5), (1, False, 3.0)],
        "nothing but backing vocals": [
            (0, True, 0.0), (1, True, 3.0), (2, True, 6.0)],
        "two ad-libs on one line": [
            (0, False, 0.0), (0, True, 0.5), (0, True, 1.2), (1, False, 4.0)],
    }
    pinned = []
    for why, spec in shapes.items():
        lines = _voiced(spec)
        win = Held(lines)
        pin = RD.Spotlight(win)
        rows = []
        for i in range(len(lines)):
            win._focus = i
            win._live = [i]
            rows.append({"i": i, "head": pin.head_of(i), "rank": pin.rank(i),
                         "adlibs": pin.adlibs_of(i),
                         "after": pin.after(i), "before": pin.before(i),
                         "current": list(pin.current(lines[i]["start"] or 0.0))})
        pinned.append({"why": why, "spec": [list(x) for x in spec],
                       "rows": rows})

    # The halo, asked across the range of word lengths and note lengths it
    # has to cover. Both answers are a fraction of the line height, so the
    # ruler's ten is the unit throughout.
    halo = []
    for core in ("I", "ill", "WOW", "apologize", "supercalifragilistic",
                 "\u5b8c\u74a7", "\u30a2\u30a4\u30c9\u30eb"):
        for held in (0.0, 0.05, 0.3, 0.7, 1.0):
            radius, strength = RD.Flow.glow_of(core, Ruler(), held)
            halo.append({"core": core, "held": held,
                         "radius": radius, "strength": strength})

    # The held-word emphasis: which words light up, how they are split into
    # characters, and how lit each character is as the note runs. This is what
    # makes the column read as Apple Music rather than as a karaoke bar, and
    # every part of it is arithmetic.
    emph = []
    for core, dur in (("stay", 2.4), ("understanding", 1.6), ("Titanium", 4.0),
                      ("o", 1.4), ("go", 0.6), ("compares", 14.7),
                      ("\u5b8c\u74a7", 1.2), ("F-", 1.1), ("a", 3.0)):
        emph.append({"core": core, "dur": dur,
                     "emphasized": getattr(RD.Amll, "emphasised", None) and RD.Amll.emphasised(core, dur) if hasattr(RD.Amll, "emphasised") else RD.Amll.emphasized(core, dur),
                     "graphemes": list(RD.Amll.graphemes(core))})

    class Emphy(Window):
        pop = 1.0
        glow_scale = 1.0
        syll_hold = 0.0

    amp = RD.Amll(Emphy())
    lit = []
    for core, s, e, last in (("stay", 10.0, 12.4, False),
                             ("Titanium", 5.0, 9.0, True),
                             ("compares", 0.0, 14.7, False),
                             ("o", 3.0, 4.4, False)):
        for k in range(0, 13):
            pos = round(s - 0.2 + (e - s + 0.6) * k / 12.0, 4)
            got = amp.emph_of(core, s, e, pos, Ruler(), last, False)
            lit.append({"core": core, "s": s, "e": e, "last": last, "pos": pos,
                        "parts": None if got is None else
                                 [[c[0], round(c[4], 9)] for c in got.parts],
                        "radius": None if got is None else got.radius,
                        "held": None if got is None else round(got.held, 9)})

    # The easings themselves, which everything above rides on.
    curves = [{"x": round(x / 20.0, 4),
               "emp": RD._emp_easing(x / 20.0),
               "ease_out": RD._EASE_OUT(x / 20.0)}
              for x in range(0, 21)]

    # The depth arithmetic, asked directly across its whole range.
    depth = []
    for dist in range(0, 9):
        for act in (0.0, 0.25, 0.5, 1.0):
            blur = 0.0 if dist == 0 else min(float(RD.MAX_BLUR), 1.4 * dist ** 1.35)
            blur *= (1.0 - act) * 1.0 * (1.0 - 0.0)
            falloff = max(0.10, 0.32 - 0.055 * max(0, dist - 1))
            depth.append({"dist": dist, "act": act,
                          "blur": blur, "falloff": falloff})

    _write(RENDER / "flow.json",
           {"lines": rows_out, "depth": depth, "halo": halo,
            "flights": flights, "dots": dots, "focus": focus,
            "springs": springs, "policy": policy, "amll": amll_rows,
            "pinned": pinned, "emph": emph, "lit": lit, "curves": curves})
    moved = sum(1 for r in rows_out for a in r["asks"]
                if any(d for d in a["lifts"]))
    _say(f"flow: {len(rows_out)} line(s), {sum(len(r['asks']) for r in rows_out)} "
         f"moment(s), {moved} with something in the air, "
         f"{len(depth)} depth(s), {len(halo)} halo(s), "
         f"{len(flights)} flight(s), {len(focus)} focus case(s), "
         f"{len(springs)} spring trace(s), {len(amll_rows)} amll walk(s), "
         f"{len(pinned)} pinned shape(s), {len(emph)} emphasis case(s), "
         f"{len(lit)} lit frame(s)")


def dump_quality(limit: int) -> None:
    """What the chain thinks a document is worth -- it decides the walk."""
    rows = []
    for path in _corpus_cached(limit):
        rec = _stored(path)
        if rec is None:
            continue
        rows.append({"file": path.name,
                     "source": rec.get("source", ""),
                     "quality": LS.quality(rec["doc"])})
    for path in _corpus_ttml(limit):
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        rows.append({"file": path.name, "source": "ttml",
                     "quality": LS.quality(doc)})
    _write(SOURCES / "quality.json", rows)
    _say(f"quality: {len(rows)} verdict(s)")


def _base_words(source: str) -> str:
    """What to call the document the lines came from.

    `_blend`'s second argument is not the lyric -- it is the NAME of whose
    words these are, and it goes straight into `_via`. Passing the lyric text
    there produces a document whose provenance line is the whole song, which
    is how this was wrong the first time.
    """
    return LS.BASE_WORDS.get(source, "Apple Music")


def _shifted(doc: dict, by: float, stretch: float = 1.0) -> dict:
    """The same document on a different clock.

    A real donor is never the same recording as the base -- it starts late, or
    it was timed against a copy that runs slightly long. Both are one line of
    arithmetic, and both are what the engine exists to absorb.
    """
    out = copy.deepcopy(doc)
    for item in LS._items(out):
        groups = [item.get("Lead") or {}] + list(item.get("Background") or [])
        for holder in [item] + groups:
            for key in ("StartTime", "EndTime"):
                was = holder.get(key)
                if isinstance(was, (int, float)):
                    holder[key] = round(was * stretch + by, 3)
            for syl in holder.get("Syllables") or []:
                for key in ("StartTime", "EndTime"):
                    was = syl.get(key)
                    if isinstance(was, (int, float)):
                        syl[key] = round(was * stretch + by, 3)
    return out


def _thinned(doc: dict, every: int) -> dict:
    """A donor missing lines the base has -- the common disagreement."""
    out = copy.deepcopy(doc)
    items = LS._items(out)
    keep = [it for n, it in enumerate(items) if n % every]
    if "Content" in out:
        out["Content"] = keep
    elif "Lines" in out:
        out["Lines"] = keep
    return out


def _untimed(doc: dict) -> dict:
    """The same words with no clock on them at all.

    A base like this is the case the blend exists for -- somebody's wording
    over somebody else's timing -- and it is also the case that makes the
    engine stand down, because a blend that places nothing is worse than the
    donor it was built from.
    """
    out = copy.deepcopy(doc)
    for item in LS._items(out):
        groups = [item.get("Lead") or {}] + list(item.get("Background") or [])
        for holder in [item] + groups:
            holder.pop("StartTime", None)
            holder.pop("EndTime", None)
            for syl in holder.get("Syllables") or []:
                syl.pop("StartTime", None)
                syl.pop("EndTime", None)
    out["Type"] = "Static"
    return out


def _line_only(doc: dict) -> dict:
    """A donor with line stamps and no words under them.

    This is the NetEase shape the engine has a named defence against: it pairs
    with every line and places nothing, so a blend built on it comes out bare
    while looking like it succeeded.
    """
    out = copy.deepcopy(doc)
    for item in LS._items(out):
        for group in [item.get("Lead") or {}] + list(item.get("Background") or []):
            group["Syllables"] = []
    out["Type"] = "Line"
    return out


def _line_level(doc: dict) -> dict:
    """Apple's shape: the words, line stamps, and no word timings.

    This is what a base really looks like in the chain -- 195 of the blend
    records in the cache carry `_lifted: True`, meaning the lines came in at
    line level and the donor supplied every word time under them. Blending
    from an already-syllable-timed base, which is what the first pass at these
    fixtures did, exercises almost none of the engine.
    """
    out = copy.deepcopy(doc)
    for item in LS._items(out):
        for group in [item.get("Lead") or {}] + list(item.get("Background") or []):
            for syl in group.get("Syllables") or []:
                syl.pop("StartTime", None)
                syl.pop("EndTime", None)
    out["Type"] = "Line"
    return out


def _reworded(doc: dict, mark: str = "zz") -> dict:
    """A donor that spells the song differently from the base.

    Apple writes "You've gotten me under your spell" where QQ Music writes it
    another way, and the pairing between them then fails on the lines that
    disagree. Marking every word is blunter than a real disagreement and makes
    the failure total rather than partial, which is what is wanted here: it is
    the shortest path to the branch, not a claim about how sources differ.
    """
    out = copy.deepcopy(doc)
    for item in LS._items(out):
        for group in [item.get("Lead") or {}] + list(item.get("Background") or []):
            for syl in group.get("Syllables") or []:
                was = str(syl.get("Text") or "")
                if was.strip():
                    syl["Text"] = was + mark
        if "Text" in item:
            item["Text"] = " ".join(w + mark for w in str(item["Text"]).split())
    return out


def _real_pairs() -> list[tuple[str, dict, dict]]:
    """Two documents for one song, where two genuinely exist on this machine.

    Three sources of them, all small and all honest: the repo keeps sibling
    files for songs it fetched twice (`Rise Up (Kugou)` beside `(QQ)`), the
    aligned cache sometimes holds a track the sources cache also has, and the
    player's index can name a cached track a repo file is about.
    """
    pairs: list[tuple[str, dict, dict]] = []

    # Siblings in the repo: the same stem, one of them parenthesised.
    import re as _re
    groups: dict[str, list[pathlib.Path]] = {}
    for path in sorted(ROOT.glob("*.ttml")):
        stem = _re.sub(r"\s*\((\?\?\?|Kugou|QQ|NetEase|Apple|Genius|spl|aml)\)\s*$",
                       "", path.stem, flags=_re.I)
        groups.setdefault(stem, []).append(path)
    for stem, found in groups.items():
        if len(found) < 2:
            continue
        a = LS.parse_ttml(found[0].read_text(encoding="utf-8"))
        b = LS.parse_ttml(found[1].read_text(encoding="utf-8"))
        if a and b:
            pairs.append((f"repo:{stem}", a, b))

    # A track the aligner wrote and the chain also cached.
    aligned = LS._cache_root() / "aligned"
    if aligned.is_dir():
        for path in sorted(aligned.glob("*.json")):
            twin = LS.CACHE_DIR / path.name
            if not twin.exists():
                continue
            rec, mine = _stored(twin), None
            try:
                mine = json.loads(path.read_text(encoding="utf-8"))
            except Exception:
                mine = None
            doc = mine.get("doc") if isinstance(mine, dict) else mine
            if rec and isinstance(doc, dict) and LS._items(doc):
                pairs.append((f"aligned:{path.stem}", doc, rec["doc"]))

    return pairs


def dump_blends(limit: int) -> None:
    """Apple's lines on somebody else's clock.

    `_blend` is the engine under all five named blends, so it is the engine
    that gets recorded rather than the five wrappers. Two kinds of input go in:
    the handful of genuine two-document songs this machine has, and real
    documents put deliberately out of step with themselves -- shifted, stretched
    and thinned -- because the engine's whole job is disagreement, and the
    corpus does not contain enough of it by accident.
    """
    import contextlib
    import io

    rows: list[dict] = []

    def run(name: str, base: dict, timing: dict, note: str,
            words: str = "Apple Music") -> None:
        quiet = io.StringIO()
        try:
            # The engine narrates what it matched; that is for a person
            # watching a fetch, not for a fixture.
            with contextlib.redirect_stdout(quiet):
                out = LS._blend(base, words, timing, None,
                                origin="apple", whose="timing")
                # `stand_down` is the second half of the rule, and its own
                # docstring asks measurement code to call it rather than keep
                # a copy that drifts. What it returns is what a fetch would
                # really have handed over.
                handed = LS.stand_down(out, timing, base, "timing")
        except Exception as exc:
            rows.append({"case": name, "kind": note,
                         "error": f"{type(exc).__name__}: {exc}"})
            return
        rows.append({"case": name, "kind": note, "words": words,
                     "base": base, "timing": timing,
                     "blended": out, "handed_over": handed})

    real = _real_pairs()
    for name, a, b in real:
        run(name, a, b, "real")

    # Perturbations, on cached documents that are worth perturbing.
    donors = []
    for path in _corpus_cached(0):
        rec = _stored(path)
        if rec is None:
            continue
        doc = rec["doc"]
        items = LS._items(doc)
        if len(items) >= 8 and any(
                (it.get("Lead") or {}).get("Syllables") for it in items):
            donors.append((path.stem, doc, str(rec.get("source") or "")))
        if len(donors) >= (limit or 12):
            break

    for tid, doc, source in donors:
        words = _base_words(source)
        run(f"shift:{tid}", doc, _shifted(doc, 0.42), "shifted", words)
        run(f"stretch:{tid}", doc, _shifted(doc, 0.0, 1.01), "stretched", words)
        run(f"thin:{tid}", doc, _thinned(_shifted(doc, 0.2), 4), "thinned", words)
        run(f"weakbase:{tid}", _untimed(doc), doc, "weak-base", words)
        run(f"lineonly:{tid}", doc, _line_only(doc), "line-only-donor", words)

        # The chain's real shape: a base at line level, a donor with the word
        # times. Whether the blend survives turns on whether the two spell the
        # song the same way.
        lines = _line_level(doc)
        run(f"lifted:{tid}", lines, doc, "lifted", words)
        run(f"standdown_words:{tid}", lines, _reworded(doc), "stood-down", words)
        run(f"standdown_partial:{tid}", lines, _thinned(doc, 2), "stood-down", words)

    # A donor that is a different song entirely. The words do not pair, so the
    # blend comes out barer than the document it was built from -- which is
    # the case `stand_down` exists for, and the one a wrong search hit causes.
    for n, (tid, doc, source) in enumerate(donors):
        other = donors[(n + 1) % len(donors)] if len(donors) > 1 else None
        if other and other[0] != tid:
            run(f"mismatch:{tid}", doc, other[1], "mismatched",
                _base_words(source))

    _write(SOURCES / "blend.json", rows)
    errs = sum(1 for r in rows if "error" in r)
    _say(f"blends: {len(rows)} case(s) -- {len(real)} real pair(s), "
         f"{len(donors)} donor(s) perturbed"
         + (f", {errs} refusal(s) recorded" if errs else ""))


# ---- syllables and readings ----------------------------------------------

def dump_syllables(limit: int) -> None:
    """Where a word breaks, per the rule the reader corrected by hand."""
    words: dict[str, None] = {}
    for path in _corpus_ttml(limit):
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        for item in LS._items(doc or {}):
            text = str(item.get("Text") or "")
            for word in text.split():
                clean = word.strip(".,!?;:\"'()[]{}—–-")
                if clean:
                    words.setdefault(clean, None)

    # The Dutch digraph-cluster case is the one that was got wrong once, so it
    # goes in whether or not today's corpus happens to carry it.
    for made in ("wachten", "lachen", "zeggen", "meisje", "schrijven",
                 "beautiful", "cannot", "I", "rhythm", "fire"):
        words.setdefault(made, None)

    rows = [{"word": w, "syllables": SL.syllabify(w)} for w in sorted(words)]
    _write(SYLLABLES / "syllabify.json", rows)
    _say(f"syllables: {len(rows)} distinct word(s)")


def dump_readings(limit: int) -> None:
    """Romanisation, where the line is not in the Latin alphabet."""
    lines: dict[str, None] = {}
    for path in _corpus_ttml(limit):
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        for item in LS._items(doc or {}):
            text = str(item.get("Text") or "").strip()
            if text and any(ord(ch) > 0x2E80 for ch in text):
                lines.setdefault(text, None)

    want = sorted(lines)
    rows = []
    if want:
        try:
            got = SL.readings(want)
            rows = [{"text": t, "reading": r} for t, r in zip(want, got or [])]
        except Exception as exc:
            _say(f"  ! readings unavailable ({type(exc).__name__}: {exc})")
    _write(SYLLABLES / "readings.json", rows)
    _say(f"readings: {len(rows)} line(s) "
         f"{'(none in the corpus need one)' if not rows else ''}")


def dump_timeline(limit: int) -> None:
    """The playback model: which syllable is live at a given moment.

    Written beside the syllables rather than the document, because `timeline`
    carries the per-syllable romanisation with it and that needs the reading
    engine -- so the port lives in the module that has one. The document is
    below it and cannot see it.

    Also `active_indices` and `focus_index`, asked at a spread of moments
    across each song: they are what turns a clock reading into the line a
    renderer lights, and a fixture of their answers pins the edges (before the
    first line, in the gaps, over an ad-lib, past the end) that reading the
    code alone would not.
    """
    # Not the first twelve alphabetically. Of the 62 files here only four are
    # written in a script that has a romanisation, and every one of them sorts
    # past the letter E -- so the obvious sample tested the whole reading half
    # of `timeline` against nothing at all. They go in first.
    files = _corpus_ttml(limit)
    said = {}
    for path in files:
        said[path] = bool(re.search(
            r"[\u3040-\u30ff\u4e00-\u9fff\uac00-\ud7af\u0400-\u04ff]",
            path.read_text(encoding="utf-8", errors="replace")))
    picked = ([p for p in files if said[p]]
              + [p for p in files if not said[p]])[:12]

    # Which scripts THIS machine can read, which is not the same question as
    # which scripts the code knows how to read. Japanese and Chinese each need
    # a package on the desktop and are bundled in the APK, so a reading the
    # desktop declines for want of pykakasi or pypinyin is not a reading the
    # port is wrong to produce. The test needs to be told which is which.
    readers = {"ja": bool(SL._kakasi()), "zh": bool(SL._pypinyin()), "ko": True}
    _say(f"  readers here: " + ", ".join(
        f"{k}={'yes' if v else 'no'}" for k, v in readers.items()))

    rows = []
    for path in sorted(picked):
        doc = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if doc is None:
            continue
        lines = SL.timeline(doc)
        spans = [t for ln in lines
                 for t in (ln.get("start"), ln.get("end")) if t is not None]
        lo = min(spans) if spans else 0.0
        hi = max(spans) if spans else 0.0
        asks = []
        for n in range(0, 61):
            t = round(lo - 2.0 + (hi - lo + 4.0) * n / 60.0, 3)
            asks.append({"at": t,
                         "active": SL.active_indices(lines, t),
                         "focus": SL.focus_index(lines, t),
                         "next": SL.focus_index(lines, t, 0.3, True)})
        # And every line's own edges, which is where an off-by-one lives.
        for ln in lines:
            for t in (ln.get("start"), ln.get("end"), ln.get("sung")):
                if t is None:
                    continue
                for d in (-0.001, 0.0, 0.001):
                    at = round(t + d, 4)
                    asks.append({"at": at,
                                 "active": SL.active_indices(lines, at),
                                 "focus": SL.focus_index(lines, at),
                                 "next": SL.focus_index(lines, at, 0.3, True)})
        # The parsed document travels WITH its timeline. Sourcing it from the
        # document module's own golden looked tidier and quietly skipped the
        # two files that mattered most: parse_ttml.json does not carry every
        # file this picks, and the Japanese and Chinese documents -- the only
        # ones with a reading to check -- were the ones missing.
        rows.append({"file": path.name, "doc": doc, "readers": readers,
                     "timeline": lines, "asks": asks})
    # Furigana, over the same documents. Written beside the timeline because
    # it is the same question asked one level up -- what goes OVER the words
    # rather than under them -- and needs the same readers.
    rubies = []
    for r in rows:
        doc = r["doc"]
        for n, ln in enumerate(SL.timeline(doc)[:14]):
            texts = [str(y[2]) for y in ln["syls"]]
            if not texts or not any(SL.SCRIPTED.search(t) for t in texts):
                continue
            jp = any(SL.KANA.search(SL.line_text(i) or "")
                     for i in LS._items(SL.payload(doc)))
            rubies.append({"file": r["file"], "line": n, "texts": texts,
                           "japanese": jp,
                           "ruby": [[list(x) for x in piece]
                                    for piece in SL.ruby(texts, jp)]})
    for row in rows:
        row["rubies"] = [x for x in rubies if x["file"] == row["file"]]

    _write(SYLLABLES / "timeline.json", rows)
    got = sum(len(r["asks"]) for r in rows)
    rom = sum(1 for r in rows for ln in r["timeline"] if ln["syls_roman"])
    over = sum(1 for r in rows for x in r["rubies"] if any(x["ruby"]))
    _say(f"timeline: {len(rows)} document(s), {got} moment(s) asked, "
         f"{rom} line(s) with a reading, {over} with something set over it")


# ---- what got written -----------------------------------------------------

def manifest() -> None:
    """A note of what is here and what it was made from.

    Goldens are only worth anything if you can tell whether they are stale, so
    each one carries its size and digest, and the set carries the revision of
    the chain that produced it.
    """
    files = []
    for root in (DOCUMENT, SOURCES, SYLLABLES, CLOCK, MEDIA):
        for path in sorted(root.glob("*.json")):
            if path.name == "MANIFEST.json":
                continue
            raw = path.read_bytes()
            files.append({
                "path": str(path.relative_to(ANDROID)),
                "bytes": len(raw),
                "sha1": hashlib.sha1(raw).hexdigest(),
            })
    note = {
        "made": time.strftime("%Y-%m-%d %H:%M:%S"),
        "revision": LS.REVISION,
        "sources": LS.SOURCES,
        "python": sys.version.split()[0],
        "files": files,
    }
    for root in (DOCUMENT, SOURCES, SYLLABLES, CLOCK, MEDIA):
        root.mkdir(parents=True, exist_ok=True)
        _write(root / "MANIFEST.json", note)
    total = sum(f["bytes"] for f in files)
    _say(f"manifest: {len(files)} file(s), {total / 1e6:.1f} MB")



# ---- clock and identity: the half that needs Qt ---------------------------
#
# Everything above runs on `lyric_sources` and `spicy_lyrics`, which are
# stdlib-only. The clock and the is-this-a-song rules live in `lyrics_gui`,
# which imports PyQt6 -- so it is imported here, inside the functions, under
# the offscreen platform, and only when these sets are asked for.

def _gui():
    """The window's modules, with no window and no complaint about having no screen."""
    import os
    os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
    # Port 0 dials nothing: without this an import can push at a running player.
    os.environ.setdefault("MILD_LYRICS_LINK_PORT", "0")
    return desk.whole("lyrics_gui")


def _reading(tid, status, pos, at, length=240.0, **extra) -> dict:
    """One reading off a transport, in the shape every transport returns."""
    got = {"tid": tid, "status": status, "pos": pos, "at": at,
           "volume": 0.5, "who": "golden", "grain": 0.0, "kind": "music",
           "source": "", "meta": {"title": "Golden", "artist": "Fixture",
                                  "album": "", "art": "", "length": length,
                                  "url": ""}}
    got.update(extra)
    return got


def _traces() -> list[tuple[str, str, list]]:
    """The situations the clock exists to survive, each as a reading trace.

    A trace is `(when, reading)` pairs on a clock this dumper controls, so the
    answers are the same on every machine and in every year. Real wall time
    would make a fixture that passes once.
    """
    out = []

    # Playback with nothing wrong: the baseline everything else deviates from.
    out.append(("steady", "a player that agrees with itself", [
        (t, _reading("aaa", "Playing", 10.0 + t, t)) for t in
        [round(0.25 * n, 3) for n in range(13)]]))

    # A seek: further than SLEW_MAX, so it is taken whole rather than eased.
    seek = [(t, _reading("aaa", "Playing", 10.0 + t, t))
            for t in [0.0, 0.25, 0.5, 0.75]]
    seek += [(t, _reading("aaa", "Playing", 90.0 + (t - 1.0), t))
             for t in [1.0, 1.25, 1.5, 1.75, 2.0]]
    out.append(("seek_forward", "a jump past SLEW_MAX is believed at once", seek))

    back = [(t, _reading("aaa", "Playing", 60.0 + t, t))
            for t in [0.0, 0.25, 0.5]]
    back += [(t, _reading("aaa", "Playing", 5.0 + (t - 0.75), t))
             for t in [0.75, 1.0, 1.25, 1.5]]
    out.append(("seek_back", "and so is a jump backwards", back))

    # A disagreement inside SLEW_MAX: eased out over SLEW_TIME, never jumped.
    slew = [(t, _reading("aaa", "Playing", 10.0 + t, t))
            for t in [0.0, 0.25, 0.5]]
    slew += [(t, _reading("aaa", "Playing", 10.0 + t + 0.3, t))
             for t in [0.75, 1.0, 1.25, 1.5, 1.75]]
    out.append(("slew", "a small disagreement is eased, not jumped", slew))

    # A player whose position is rounded to the second -- Firefox over MPRIS.
    # The reading repeats, then leaps a whole second; the clock must carry on
    # at 1x in between rather than stalling and lurching.
    coarse = []
    for n in range(24):
        t = round(0.25 * n, 3)
        coarse.append((t, _reading("aaa", "Playing", 10.0 + int(t), t,
                                   grain=1.0)))
    out.append(("coarse_grain", "a player that rounds to the second", coarse))

    # Stale: the same reading past STALE_HOLD, which stops being believed.
    stale = [(t, _reading("aaa", "Playing", 10.0 + t, t))
             for t in [0.0, 0.25, 0.5]]
    stale += [(t, _reading("aaa", "Playing", 10.5, t))
              for t in [0.75, 1.0, 1.5, 2.0, 2.5, 3.0, 3.5, 4.0]]
    out.append(("stale", "an unchanged reading is carried, then disbelieved",
                stale))

    # Pause and resume: the bias the clock measures for itself.
    un = [(t, _reading("aaa", "Playing", 10.0 + t, t))
          for t in [0.0, 0.25, 0.5, 0.75]]
    un += [(t, _reading("aaa", "Paused", 10.75, t))
           for t in [1.0, 1.25, 1.5]]
    un += [(t, _reading("aaa", "Playing", 10.75 + (t - 1.75), t))
           for t in [1.75, 2.0, 2.25, 2.5, 2.75, 3.0, 3.5, 4.0]]
    out.append(("unpause", "the resume bias, measured rather than assumed", un))

    # A different song: nothing from the last one may survive.
    turn = [(t, _reading("aaa", "Playing", 200.0 + t, t, length=210.0))
            for t in [0.0, 0.25, 0.5]]
    turn += [(t, _reading("bbb", "Playing", 0.0 + (t - 0.75), t, length=180.0))
             for t in [0.75, 1.0, 1.25, 1.5]]
    out.append(("track_change", "a new track resets the lot", turn))

    # Everything above is about a clock that has settled. A brand new Clock
    # handed a Playing reading is still inside its resume window
    # (RESUME_MEASURE, 2s), so it applies the unpause bias to a song that never
    # paused -- which is real behaviour, and which quietly put a flat quarter
    # second of lag on every trace here until the traces were moved clear of
    # it. So: shift them all past the window, and pin the cold start on its
    # own rather than letting it contaminate the rest.
    out = [(name, why, [(round(when + SETTLED, 6), dict(got, at=round(got["at"] + SETTLED, 6)))
                        for when, got in trace])
           for name, why, trace in out]

    out.append(("cold_start",
                "a clock just built is still measuring its resume bias", [
                    (t, _reading("aaa", "Playing", 10.0 + t, t)) for t in
                    [round(0.25 * n, 3) for n in range(14)]]))

    return out


# Past RESUME_MEASURE, so the resume window has closed and a trace measures
# only what it means to measure.
SETTLED = 3.0


def dump_clock(limit: int) -> None:
    """What the clock says, moment by moment, on a clock this controls."""
    L = _gui()
    was = L.mono
    rows = []
    try:
        for name, why, trace in _traces():
            clock = L.Clock()
            now = [0.0]
            L.mono = lambda: now[0]
            steps = []
            for n, (when, got) in enumerate(trace):
                now[0] = when
                # pin_pause would have the clock seek a paused player back to
                # where it says it is, which wants a transport. There is none.
                clock.apply(got, True, False)

                # Probe between this reading and the next, never past it. The
                # clock carries time forward from the last reading it was
                # given, so winding `now` back to take the next one makes time
                # run backwards -- which is not a thing that happens to a real
                # clock, and which showed up here as a flat quarter-second lag
                # on a trace where the player never disagreed with itself.
                nxt = trace[n + 1][0] if n + 1 < len(trace) else when + 0.25
                gap = max(0.0, nxt - when)
                probes = {}
                for share in (0.0, 0.25, 0.5, 0.75):
                    ahead = round(gap * share, 6)
                    now[0] = when + ahead
                    probes[f"+{ahead}"] = round(clock.position(), 6)
                steps.append({
                    "at": when, "gap": round(gap, 6), "gave": got,
                    "tid": clock.tid, "status": clock.status,
                    "position": probes,
                })
            rows.append({"trace": name, "why": why, "steps": steps})
    finally:
        L.mono = was

    _write(CLOCK / "traces.json", rows)
    _say(f"clock: {len(rows)} trace(s), "
         f"{sum(len(r['steps']) for r in rows)} reading(s)")


def dump_identity(limit: int) -> None:
    """Turning what a player says into a song.

    This is the rule that decides whether a browser tab is music, and what to
    call it when it is. It is the whole reason a phone can follow Firefox
    playing YouTube Music, so it is worth pinning hard.
    """
    L = _gui()

    titles = [
        # Packaging a video carries and a song does not.
        ("Rick Astley - Never Gonna Give You Up (Official Music Video)", ""),
        ("Coldplay - Clocks (Official Video)", ""),
        ("NF - The Search", "NFVEVO"),
        ("Linkin Park - In the End [Official HD Music Video]", ""),
        ("Kendrick Lamar - luther (with sza)", "KendrickLamarVEVO"),
        ("STARSET - Satellite", "STARSET - Topic"),
        ("Jane Remover - Music Baby", "Jane Remover - Topic"),
        ("underscores - Do It // official audio", ""),
        ("Ethel Cain - Crush | Official Audio", ""),
        ("slayr - promise (Lyrics)", ""),
        # An em dash and an en dash, which are not a hyphen.
        ("Gers Pardoel \u2014 Bagagedrager", ""),
        ("GIMS \u2013 J'me tire", ""),
        # Nothing to strip.
        ("Clocks", "Coldplay"),
        ("", ""),
        ("A Song With (Parentheses) In The Middle Of It", "Someone"),
        # A title that is only packaging would leave nothing behind.
        ("(Official Video)", ""),
    ]
    named = [{"title": t, "artist": a,
              "song": list(L.song_from_video(t, a)),
              "key": L.song_key(*L.song_from_video(t, a))}
             for t, a in titles]

    # song_key on its own: the same song must key the same every time, and a
    # different one must not.
    keys = [{"title": t, "artist": a, "key": L.song_key(t, a)} for t, a in [
        ("Clocks", "Coldplay"), ("clocks", "coldplay"),
        ("Clocks", "Coldplay "), (" Clocks", "Coldplay"),
        ("Clocks", "Radiohead"), ("Creep", "Radiohead"),
        ("", ""), ("\u4e0d\u8981\u505c\u6b62", "\u5468\u6770\u502b"),
    ]]

    songs = []
    for meta, who, longest, kind in [
        ({"title": "Clocks", "artist": "Coldplay", "length": 307.0,
          "url": "", "album": "A Rush of Blood to the Head"}, "spotify", 15.0, "music"),
        ({"title": "Clocks", "artist": "Coldplay", "length": 5.0,
          "url": "", "album": ""}, "spotify", 15.0, "music"),
        ({"title": "some lecture", "artist": "", "length": 4200.0,
          "url": "https://www.youtube.com/watch?v=x", "album": ""},
         "firefox", 15.0, "video"),
        ({"title": "Never Gonna Give You Up", "artist": "RickAstleyVEVO",
          "length": 213.0, "url": "https://music.youtube.com/watch?v=x",
          "album": ""}, "firefox", 15.0, "video"),
        ({"title": "a clip", "artist": "", "length": 12.0,
          "url": "https://www.youtube.com/watch?v=y", "album": ""},
         "firefox", 15.0, "video"),
        ({"title": "film.mkv", "artist": "", "length": 6000.0,
          "url": "file:///home/x/film.mkv", "album": ""}, "mpv", 15.0, ""),
        ({"title": "track.flac", "artist": "", "length": 240.0,
          "url": "file:///home/x/track.flac", "album": ""}, "mpv", 15.0, ""),
    ]:
        songs.append({"meta": meta, "who": who, "longest": longest,
                      "kind": kind,
                      "song": L.looks_like_a_song(meta, who, longest, kind)})

    _write(MEDIA / "song_from_video.json", named)
    _write(MEDIA / "song_key.json", keys)
    _write(MEDIA / "looks_like_a_song.json", songs)
    _say(f"identity: {len(named)} title(s), {len(keys)} key(s), "
         f"{len(songs)} song/not-song verdict(s)")



def _syl_out(s) -> dict:
    return {"text": s.text, "start": s.start, "end": s.end, "part": s.part}


def _group_out(g) -> dict:
    lo, hi = g.span()
    return {"syls": [_syl_out(s) for s in g.syls], "lead_in": g.lead_in,
            "text": g.text(), "span": [lo, hi], "words": g.words()}


def _doc_out(d) -> dict:
    return {
        "meta": d.meta,
        "timed_lines": d.timed_lines(),
        "duration": d.duration(),
        "lines": [{
            "lead": _group_out(ln.lead),
            "bg": [_group_out(g) for g in ln.bg],
            "agent": ln.agent, "start": ln.start, "end": ln.end,
            "text": ln.text(), "span": list(ln.span()), "timed": ln.timed,
        } for ln in d.lines],
    }


def dump_model(limit: int) -> None:
    """The typed document: a parsed body in, the editable shape out.

    `editor/model.py` is Qt-free and network-free on purpose, which is what
    makes it the one piece of the editor that ports straight across. What is
    recorded here is not only the shape but the things derived from it -- where
    a word ends, what a group's text reads as, when a line sounds -- because
    those are the answers a port gets subtly wrong.
    """
    rows = []
    for path in _corpus_ttml(limit):
        body = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if body is None:
            continue
        doc = M.from_body(body)
        rows.append({
            "file": path.name,
            "body": body,
            "doc": _doc_out(doc),
            "back": M.to_body(doc),
            "as_text": M.as_text(doc),
        })
    _write(DOCUMENT / "model.json", rows)
    _say(f"model: {len(rows)} document(s)")


def dump_words(limit: int) -> None:
    """Where a line breaks into words, French punctuation and all."""
    seen: dict[str, None] = {}
    for path in _corpus_ttml(limit):
        body = LS.parse_ttml(path.read_text(encoding="utf-8"))
        for item in LS._items(body or {}):
            text = str(item.get("Text") or "").strip()
            if text:
                seen.setdefault(text, None)
    for made in ("Ma direction ?", "Qui \u00eates-vous \u00bb", "\u00ab bonjour \u00bb",
                 "plain words here", "   leading and trailing   ",
                 "one", "", "a  double  space"):
        seen.setdefault(made, None)

    rows = [{"text": t, "words": M.words_in(t), "clean": M._clean_line(t)}
            for t in sorted(seen)]
    _write(DOCUMENT / "words_in.json", rows)
    _say(f"words: {len(rows)} line(s)")


# ---- editor ops: every edit the buttons make ------------------------------

EDIT = ANDROID / "core/edit/src/test/resources/goldens"
OPS_SONGS = 20


def _op_cases(doc) -> list[tuple[str, dict]]:
    """Deterministic arguments for every op, read off the document's shape.

    Chosen to land on real content -- the middle line, its second word, its
    first backing voice when it has one -- plus one case per op that must
    answer None, because the null IS the undo protocol and a port that
    answers "edited" for nothing breaks undo silently.
    """
    n = len(doc.lines)
    if n < 3:
        return []
    mid = n // 2
    ln = doc.lines[mid]
    words = len(ln.lead.words())
    syls = len(ln.lead.syls)
    bgl = next((i for i, x in enumerate(doc.lines) if x.bg), None)
    word = min(1, max(words - 1, 0))
    cut = max(1, len(ln.lead.syls[0].text) // 2) if syls else 1
    t0 = next((s.start for s in ln.lead.syls if s.timed), 1.0)
    out = [
        ("split_word", dict(idx=mid, voice=0, syl=0, cut=cut)),
        ("split_word", dict(idx=mid, voice=0, syl=0, cut=0)),
        ("split_at", dict(idx=mid, voice=0, syl=0, cuts=[1, 2])),
        ("syllabify", dict(idx=mid, voice=0)),
        ("syllabify", dict(idx=0, voice=0, resplit=True)),
        ("merge_syllables", dict(idx=mid, voice=0, lo=0, hi=min(2, syls - 1))),
        ("absorb_marks", dict()),
        ("join_words", dict(idx=mid, voice=0, word=0)),
        ("join_run", dict(picks=[[mid, 0, 0], [mid, 0, 1], [mid, 0, 2]])),
        ("join_as_one", dict(idx=mid, voice=0, word=0)),
        ("join_run_as_one", dict(picks=[[mid, 0, 0], [mid, 0, 1], [mid, 0, 3]])),
        ("break_words", dict(picks=[[i, 0, w] for i in range(n) for w in range(3)])),
        ("merge_words", dict(picks=[[i, 0, w] for i in range(n) for w in range(3)])),
        ("end_word", dict(idx=mid, voice=0, syl=0)),
        ("set_text", dict(idx=mid, voice=0, syl=0, text="two words")),
        ("set_text", dict(idx=mid, voice=0, syl=0, text="")),
        ("split_line", dict(idx=mid, word=word)),
        ("merge_lines", dict(idx=mid, count=3)),
        ("duplicate_lines", dict(indices=[0, mid])),
        ("duplicate_rows", dict(rows=[[mid, 0], [bgl if bgl is not None else 0, 1]])),
        ("delete_rows", dict(rows=[[mid, 0], [bgl if bgl is not None else 0, 1]])),
        ("delete_lines", dict(indices=[0, mid, 999])),
        ("insert_line", dict(at=mid, text="a new line here")),
        ("insert_adlib", dict(line=mid, text="ooh yeah")),
        ("move_lines", dict(indices=[mid, mid + 1], delta=-1)),
        ("move_lines", dict(indices=[0], delta=-1)),
        ("set_agent", dict(indices=[0, mid], agent="v2")),
        ("swap_agents", dict()),
        ("to_background", dict(idx=mid, lo=0, hi=min(1, syls - 1))),
        ("set_time", dict(idx=mid, voice=0, syl=0, start=t0 + 0.25)),
        ("sweep", dict(idx=mid, voice=0, frm=0, to=min(3, syls - 1), t_from=t0, t_to=t0 + 0.9)),
        ("untime", dict(idx=mid, voice=0, syls=[0, 1])),
        ("shift", dict(indices=[mid, [0, 0]], delta=0.3)),
        ("shift", dict(indices=[mid], delta=-100.0)),
        ("spread", dict(idx=mid, voice=0)),
        ("clear_times", dict(indices=[mid, [0, 0]])),
        ("snap_line_ends", dict()),
        ("insert_syllable", dict(idx=mid, voice=0, at=1, text="la")),
        ("delete_syllables", dict(idx=mid, voice=0, lo=0, hi=min(1, syls - 1))),
        ("move_word", dict(idx=mid, voice=0, word=0, delta=-1)),
        ("move_word", dict(idx=mid, voice=0, word=0, delta=1)),
        ("reorder_lines", dict(indices=[1, 2], to=mid)),
        ("reorder_lines", dict(indices=[1], to=1)),
        ("spread_rows", dict(rows=[mid, [mid + 1, 0]])),
        ("merge_runs", dict(lines=[0, 1, mid, mid + 1, mid + 2])),
        ("move_rows", dict(rows=[mid], delta=1)),
        ("delete_words", dict(picks=[[mid, 0, 0], [mid + 1, 0, 1]])),
        ("move_words", dict(picks=[[mid, 0, 0]], to_line=mid + 1, to_voice=0, at=1)),
        ("fill_gaps", dict(indices=list(range(n)))),
        ("lines_to_backing", dict(lines=[mid, mid + 1], delta=-1)),
        ("to_leads", dict(lines=list(range(n)))),
    ]
    if bgl is not None:
        out += [
            ("to_lead", dict(idx=bgl, which=0)),
            ("move_backing", dict(line=bgl, voice=1, to_line=max(bgl - 1, 0))),
            ("split_off_backing", dict(line=bgl, voice=1)),
            ("adlib_to_line", dict(line=bgl, voice=1)),
            ("split_backing_on", dict(line=bgl, voice=1, sep=",")),
            ("to_backing", dict(line=mid, voice=0, to_line=bgl if bgl != mid else 0)),
            ("move_rows", dict(rows=[[bgl, 1]], delta=1)),
            ("adlibs_to_lines", dict(rows=[[bgl, 1]])),
            ("split_off_backings", dict(rows=[[bgl, 1]])),
            ("split_backings_on", dict(rows=[[bgl, 1]], sep=",")),
            ("clear_times", dict(indices=[[bgl, 1]])),
        ]
    return out


def dump_ops(limit: int) -> None:
    """Every op, run on every corpus file, before and after.

    Rows are lists in the JSON where the desktop takes tuples; the Kotlin side
    reads a two-list as (line, voice) and a bare number as a whole line.
    """
    import copy
    O = desk.whole("editor.ops")
    rows = []
    # Capped: every op over every file is half a gigabyte of fixture, and
    # twenty songs already hold every shape the ops branch on.
    for path in _corpus_ttml(limit or OPS_SONGS):
        body = LS.parse_ttml(path.read_text(encoding="utf-8"))
        if body is None:
            continue
        base = M.from_body(body)
        before = M.to_body(base)
        for name, args in _op_cases(base):
            doc = copy.deepcopy(base)
            call = {k: ([tuple(x) if isinstance(x, list) else x for x in v]
                        if k in ("rows", "picks", "lines", "indices") and isinstance(v, list) else v)
                    for k, v in args.items()}
            if name in ("lines_to_backing", "to_leads"):
                call["lines"] = list(args["lines"])
            try:
                said = getattr(O, name)(doc, **call)
            except Exception as e:                       # noqa: BLE001
                said = f"!{type(e).__name__}"
            row = {"file": path.name, "op": name, "args": args, "said": said}
            if said is not None:
                row["after"] = M.to_body(doc)
            rows.append(row)
        rows.append({"file": path.name, "op": "_before", "args": {},
                     "said": None, "after": before})
    # The kept corrections steer `syllabify`, so the ones this desktop had
    # are recorded beside the cases they steered.
    import editor.syllables as SY
    rows.append({"file": "", "op": "_splits", "args": {}, "said": None,
                 "first": SY.overrides(), "also": SY.also_right()})
    _write(EDIT / "ops.json", rows)
    _say(f"ops: {len(rows)} case(s)")


SETS = {
    "live": (dump_live, dump_romanization),
    "cuts": (dump_cuts,),
    "document": (dump_document, dump_zwsp, dump_lrc,
                 dump_model, dump_words),
    "render": (dump_layout, dump_flow),
    "sources": (dump_passes, dump_shaped, dump_marks, dump_titles,
                dump_lrclib, dump_amll, dump_shared, dump_pairing, dump_drift, dump_relay, dump_restream,
                dump_quality, dump_blends, dump_graft),
    "syllables": (dump_syllables, dump_readings, dump_hangul, dump_kana,
                   dump_japanese, dump_timeline),
    "clock": (dump_clock,),
    "edit": (dump_ops,),
    "media": (dump_identity,),
}


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--only", choices=sorted(SETS), action="append",
                    help="just one set; repeatable")
    ap.add_argument("--songs", type=int, default=0,
                    help="cap the corpus, for a quick pass (0 = all)")
    args = ap.parse_args()

    want = args.only or sorted(SETS)
    t0 = time.monotonic()
    print(f"goldens from {ROOT}")
    for name in want:
        print(f"\n{name}")
        for fn in SETS[name]:
            fn(args.songs)
    print()
    manifest()
    print(f"\n  {time.monotonic() - t0:.0f}s")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
