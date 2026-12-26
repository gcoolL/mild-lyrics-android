#!/usr/bin/env python3
"""Lyric files in every format and what the desktop reads out of them and writes back, for FormatsTest.

    python3 android/tools/dump_formats.py [a.ttml ...]     (real TTMLs to write in each format, besides the made-up ones)"""
import base64, json, pathlib, sys, zlib
HERE = pathlib.Path(__file__).resolve().parents[1]
DESK = pathlib.Path("~/mild-lyrics").expanduser()
sys.path[:0] = [str(DESK / "pylibs"), str(DESK / "mild-lyrics"), str(DESK)]
import desk as D
from words import lyric_formats as LF                                                      # noqa: E402,E401
LS = D.whole("lyric_sources")
made = {
    "krc": ".krc|[ti:A & B]\n[ar:Someone]\n[offset:0]\n[1000,2000]<0,500,0>Rock <500,300,0>&amp; <800,400,0>ro<1200,300,0>ll "
           "<1500,200,0>(yeah<1700,300,0>) \n[4000,1000]<0,400,0>「quo<400,400,0>ted」",
    "yrc": ".yrc|[1000,2000](1000,500,0)Phone (1500,300,0)( (1800,400,0)Oh(2200,300,0)) (2500,200,0)\n[4000,900](4000,300,0)a(4300,300,0)b",
    "qrc": ".qrc|[ti:Song]\n[0,1500]Phone ((0,500)hey(500,300)) (800,200)you(1000,500)\n[2000,1000]la(2000,500)la(2500,500)",
    "qrc_xml": "|<?xml version=\"1.0\"?><QrcInfos><Lyric_1 LyricType=\"1\" LyricContent=\"[ti:X]&#10;[0,900]It&apos;s (0,400)me(400,500)\"/></QrcInfos>",
    "lys": ".lys|[ti:Duet]\n[4]I (1000,400)am(1400,500)\n[7](you(800,300) are)(1100,300)\n[5]No(3000,400) (3400,0)way(3500,300)\n[8]back(3900,200)",
    "lys_bg_first": "|[6]ooh(100,200)\n[3]a(400,100)\n[6]b(500,100)",
    "ass": ".ass|[Script Info]\nTitle: My Song\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
           "Dialogue: 0,0:00:01.00,0:00:03.00,Lead,v1,0,0,0,,{\\k50}Hel{\\k50}lo {\\k20}{\\kf80}there, you\n"
           "Dialogue: 0,0:00:00.50,0:00:01.20,Background,v1-bg,0,0,0,,{\\k40}(ooh {\\k30}yeah)\n"
           "Dialogue: 0,0:00:05.00,0:00:06.00,Duet,v2,0,0,0,,No {\\i1}karaoke{\\i0}\\Nhere\n"
           "Dialogue: 0,0:00:05.50,0:00:06.50,Background,x-bg,0,0,0,,(plain aside)\n"
           "Dialogue: 0,0:00:20.00,0:00:21.00,Background,x-bg,0,0,0,,{\\k50}far {\\k50}away",
    "srt": ".srt|1\r\n00:00:01,000 --> 00:00:02,500\r\n<i>One</i> line\r\nand two\r\n\r\n2\r\n00:01:01.250 --> 00:01:02.000\r\nLast\r\n",
    "srt_bare": "|1\n00:00:01,000 --> 00:00:02,500\nHello\n\n\n3\n00:00:04,000 --> 00:00:05,000\n\n",
    "elrc": ".lrc|[ti:E]\n[00:01.00]<00:01.00>One <00:01.50>two<00:02.00>\n[00:03.00] lead <00:03.40>in (<00:03.80>oh)\n[00:05.00]plain line\n[00:09.00]\n[00:20.00]<00:20.00>end",
    "lrc": ".lrc|[ti:L]\n[ar:A]\n[00:01.00]One\n[00:02.50][00:09.00]Two\n[00:04.00]Three",
    "lrc_once": "|[00:00.00]All\n[00:00.00]at once",
    "txt": ".txt|First line\n\n  Second line \n",
    "empty": "|  \n", "krc_none": ".krc|nothing here", "lys_none": ".lys|x",
}
files = {k: v.split("|", 1) for k, v in made.items()}
raw = {k: (s, t.encode()) for k, (s, t) in files.items()}
body = made["krc"].split("|", 1)[1].encode()
raw["krc_packed"] = ("", b"krc1" + bytes(b ^ LS.KRC_KEY[i % 16] for i, b in enumerate(zlib.compress(body))))
raw["bom"] = ("", "\ufeff[00:01.00]a\n[00:02.00]b".encode())
reads = [{"name": k, "suffix": s, "raw": base64.b64encode(b).decode(), "kind": "" if b[:4] == b"krc1" else LF._kind(b.decode("utf-8-sig"), s),
          "doc": LF.read_bytes(b, s)} for k, (s, b) in raw.items()]
docs = [r["doc"] for r in reads if r["doc"]]
docs.append({"Type": "Syllable", "Title": "T", "SyncedBy": ["me", "you"], "Content": [
    {"Text": "no times"}, {"Text": "line only", "StartTime": 1.234567, "EndTime": 2.5, "Background": [{"Text": "untimed"}]},
    {"Lead": {"Syllables": [{"Text": "a{b}", "StartTime": 3.005, "EndTime": 3.1, "IsPartOfWord": True}, {"Text": "c & d", "StartTime": 3.2, "EndTime": 3.0}]},
     "OppositeAligned": True, "Background": {"Syllables": [{"Text": "oh", "StartTime": 2.0, "EndTime": 2.4}], "LeadIn": True}}]})
docs += [d for d in (LF.read(p) for p in sys.argv[1:]) if d]
writes = [{"doc": d, "out": {f: list(LF.write(d, f, p)) for f in LF._WRITERS for p in [bool(i % 2)]}, "parens": bool(i % 2),
           "back": {f: LF.read_bytes(LF.write(d, f, bool(i % 2))[0].encode(), LF.SUFFIX[f]) for f in LF._WRITERS}} for i, d in enumerate(docs)]
p = HERE / "core/sources/src/test/resources/goldens/formats.json"
p.write_text(json.dumps([{"reads": reads, "writes": writes}], ensure_ascii=False), encoding="utf-8")
print(len(reads), "files read,", len(writes), "documents written")
