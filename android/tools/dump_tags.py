#!/usr/bin/env python3
"""Song files for core/tags: short tones with tags the desktop's own library (mutagen) wrote, and
what the desktop says of each. Needs ffmpeg. `--check` reads what the phone's tests wrote back
(core/tags/build/written) with mutagen, against file_care's own writing of the same change."""
import json
import pathlib
import shutil
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
ROOT = pathlib.Path("~/mild-lyrics/mild-lyrics").expanduser()
sys.path.insert(0, str(ROOT))
from music import file_care as FC          # noqa: E402
from words import file_words as FW         # noqa: E402
import mutagen                  # noqa: E402
from sound import sound_quality as SQ      # noqa: E402
from mutagen import id3         # noqa: E402

OUT = HERE.parent / "core/tags/src/test/resources/goldens/tags"
DONE = HERE.parent / "core/tags/build/written"
NEW = {"title": "Neuer Titel: 夜に駆ける", "artist": "Someone Else", "album": ""}
LRC = "[00:01.00]First line\n[00:02.50]Zweite Zeile\n[00:04.00]三行目"
PNG = (b"\x89PNG\r\n\x1a\n" + b"\x00\x00\x00\rIHDR" + b"\x00\x00\x00\x01\x00\x00\x00\x01\x08\x02\x00\x00\x00\x90wS\xde"
       + b"\x00\x00\x00\x0cIDATx\x9cc\xf8\xcf\xc0\x00\x00\x03\x01\x01\x00\xc9\xfe\x92\xef" + b"\x00\x00\x00\x00IEND\xaeB`\x82")
JPG = b"\xff\xd8\xff\xe0" + bytes(range(256)) * 40 + b"\xff\xd9"

KINDS = {       # name: ffmpeg's arguments
    "vbr.mp3": ["-c:a", "libmp3lame", "-q:a", "2"], "cbr.mp3": ["-c:a", "libmp3lame", "-b:a", "192k"],
    "bare.mp3": ["-c:a", "libmp3lame", "-b:a", "128k", "-write_xing", "0"],
    "old.mp3": ["-c:a", "libmp3lame", "-b:a", "128k"], "two.mp3": ["-c:a", "libmp3lame", "-b:a", "128k"],
    "unsync.mp3": ["-c:a", "libmp3lame", "-b:a", "96k", "-ar", "22050", "-ac", "1"],
    "plain.flac": ["-c:a", "flac"], "hires.flac": ["-c:a", "flac", "-sample_fmt", "s32", "-ar", "96000"],
    "song.ogg": ["-c:a", "libvorbis", "-q:a", "5"], "song.opus": ["-c:a", "libopus", "-b:a", "96k"],
    "flac.oga": ["-c:a", "flac", "-f", "ogg"],
    "aac.m4a": ["-c:a", "aac", "-b:a", "160k"], "fast.m4a": ["-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart"],
    "pieces.m4a": ["-c:a", "aac", "-b:a", "128k", "-movflags", "+frag_keyframe+empty_moov"],
    "alac.m4a": ["-c:a", "alac"], "song.wav": ["-c:a", "pcm_s24le", "-ar", "48000"],
    "song.aiff": ["-c:a", "pcm_s16be"], "raw.aac": ["-c:a", "aac", "-b:a", "96k"],
}


# What a download starts from: YouTube's WebM and its M4A in pieces, and an MP3, with no tags at all.
FRESH = {
    "stereo.webm": ["-c:a", "libopus", "-b:a", "128k"], "mono.webm": ["-ac", "1", "-c:a", "libopus", "-b:a", "48k", "-frame_duration", "60"],
    "live.webm": ["-c:a", "libopus", "-b:a", "96k", "-f", "webm", "-live", "1", "-cluster_time_limit", "1000"],
    "dash.m4a": ["-c:a", "aac", "-b:a", "128k", "-movflags", "+dash+frag_keyframe+empty_moov+global_sidx"],
    "clean.mp3": ["-c:a", "libmp3lame", "-b:a", "128k"],
}
SONG = {"title": "Neuer Titel: 夜に駆ける", "artist": "First, Second", "album": "Das Album", "isrc": "USABC1234567", "lyrics": LRC}


def tag(p: pathlib.Path) -> None:
    n = p.name
    if n.endswith((".mp3", ".wav", ".aiff")):
        f = mutagen.File(p)
        if f.tags is None:
            f.add_tags()
        t = f.tags
        t.delall("TSSE")
        t.add(id3.TIT2(3, ["Ein Lied — タイトル"]))
        t.add(id3.TPE1(3, ["First", "Second"] if n != "cbr.mp3" else ["AC/DC"]))
        t.add(id3.TALB(3, ["Das Album"]))
        t.add(id3.TXXX(3, "ISRC-ish", ["keep me"]))
        t.add(id3.APIC(3, "image/png", 3, "", PNG))
        t.add(id3.APIC(3, "image/jpeg", 4, "back", JPG))
        if n != "cbr.mp3":
            t.add(id3.USLT(3, "eng", "", "plain words\nand more"))
        if n in ("vbr.mp3", "song.wav"):
            t.add(id3.SYLT(3, "eng", 2, 1, "", [("First ", 1000), ("line", 1400), ("\nZweite", 2500), ("\n三行目", 4000)]))
        if n == "cbr.mp3":
            t.update_to_v23()
            f.save(v2_version=3, v1=2)
        else:
            f.save()
        if n == "unsync.mp3":           # 2.3, all of it unsynchronised, with an extended header
            t.update_to_v23()
            f.save(v2_version=3)
            raw = p.read_bytes()
            size = sum((raw[6 + i] & 127) << (21 - 7 * i) for i in range(4))
            body = (6).to_bytes(4, "big") + b"\0\0\0\0\0\0" + raw[10:10 + size]
            out = bytearray()
            for i, b in enumerate(body):
                out.append(b)
                if b == 0xff and (i + 1 == len(body) or body[i + 1] >= 0xe0 or body[i + 1] == 0):
                    out.append(0)
            sz = bytes((len(out) >> (21 - 7 * i)) & 127 for i in range(4))
            p.write_bytes(b"ID3\x03\0\xc0" + sz + bytes(out) + raw[10 + size:])
        if n == "old.mp3":              # only the 128-byte tag at the end
            raw = p.read_bytes()
            size = sum((raw[6 + i] & 127) << (21 - 7 * i) for i in range(4))
            p.write_bytes(raw[10 + size:] + b"TAG" + b"Old title".ljust(30, b"\0") + b"Old artist".ljust(30, b"\0")
                          + b"Old album".ljust(30, b"\0") + b"1999" + bytes(30) + b"\x11")
        if n == "two.mp3":              # 2.2, three-letter frames
            raw = p.read_bytes()
            size = sum((raw[6 + i] & 127) << (21 - 7 * i) for i in range(4))

            def fr(k, b):
                return k + len(b).to_bytes(3, "big") + b
            body = (fr(b"TT2", b"\0Two point two") + fr(b"TP1", b"\1\xff\xfe" + "Künstler".encode("utf-16-le"))
                    + fr(b"TAL", b"\0An album") + fr(b"ULT", b"\0eng\0some words") + fr(b"PIC", b"\0PNG\3\0" + PNG) + bytes(200))
            sz = bytes((len(body) >> (21 - 7 * i)) & 127 for i in range(4))
            p.write_bytes(b"ID3\x02\0\0" + sz + body + raw[10 + size:])
        return
    if n.endswith(".m4a"):
        from mutagen.mp4 import MP4, MP4Cover
        f = MP4(p)
        f["\xa9nam"], f["\xa9ART"], f["\xa9alb"] = ["Ein Lied — タイトル"], ["First", "Second"], ["Das Album"]
        f["\xa9lyr"], f["covr"] = [LRC], [MP4Cover(PNG, MP4Cover.FORMAT_PNG)]
        f["----:com.apple.iTunes:ISRC"] = [b"USABC1234567"]
        f.save()
        return
    if n.endswith(".aac"):
        return
    f = mutagen.File(p)
    f["title"], f["artist"], f["album"] = ["Ein Lied — タイトル"], ["First", "Second"], ["Das Album"]
    f["ISRC"] = ["USABC1234567"]
    # past one page of an Ogg file, so what follows is numbered again when it goes
    f["LYRICS"] = [LRC + ("\n[00:05.00]" + "la " * 200) * (150 if n in ("song.opus", "song.ogg") else 1)]
    if n.endswith(".flac"):
        f.add_picture(FC._picture(PNG))
    else:
        import base64
        f["metadata_block_picture"] = [base64.b64encode(FC._picture(JPG).write()).decode()]
    f.save()


def said(p) -> dict:
    f = mutagen.File(str(p))
    out = {"sound": SQ.of(f, str(p)), "length": getattr(f.info, "length", 0), "words": FW.tagged(f.tags)}
    out["said"], out["full"] = SQ.said(out["sound"]), SQ.said(out["sound"], full=True)
    try:
        out["names"] = FC.read(p)
    except ValueError:
        out["names"] = None
    return out


def make() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    rows = {}
    for name, how in KINDS.items():
        p = OUT / name
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=f=330:d=4,volume=0.5", "-ac", "2", *how,
                        "-map_metadata", "-1", str(p)], check=True)
        tag(p)
        rows[name] = said(p)
    (OUT / "fresh").mkdir(exist_ok=True)
    for name, how in FRESH.items():
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=f=330:d=7.31,tremolo=f=3", "-ac", "2", *how,
                        "-map_metadata", "-1", "-fflags", "+bitexact", str(OUT / "fresh" / name)], check=True)
    (OUT / "tags.json").write_text(json.dumps({"files": rows, "new": NEW, "song": SONG}, ensure_ascii=False, indent=1))
    (OUT / "cover.jpg").write_bytes(JPG)
    print(f"  {len(rows)} files, {sum(f.stat().st_size for f in OUT.iterdir()) // 1024} KB")


def pictures(f) -> list:
    t = f.tags
    if hasattr(t, "getall"):
        return sorted((int(p.type), p.mime, bytes(p.data)) for p in t.getall("APIC"))
    if hasattr(f, "pictures"):
        return sorted((int(p.type), p.mime, p.data) for p in f.pictures)
    if "covr" in t:
        return [bytes(c) for c in t["covr"]]
    import base64
    from mutagen.flac import Picture
    return [Picture(base64.b64decode(x)).data for x in t.get("metadata_block_picture") or []]


def rest(f) -> dict:
    """Every other tag, for whether it stayed."""
    out = {}
    for k, v in (f.tags.items() if hasattr(f.tags, "items") else f.tags):
        if not k.startswith(("APIC", "covr", "metadata_block")):
            out[k] = str(getattr(v, "text", None) or v)
    return out


def sound(p) -> bytes:
    return subprocess.run(["ffmpeg", "-v", "error", "-i", str(p), "-map", "0:a", "-f", "s32le", "-"], check=True, capture_output=True).stdout


def alike(a: bytes, b: bytes) -> tuple[bytes, bytes]:
    """Two sounds up to the end of the shorter: ffmpeg rounds a WebM's end by up to a millisecond."""
    n = min(len(a), len(b)) if abs(len(a) - len(b)) <= 48 * 8 else None
    return a[:n], b[:n]


def check() -> int:
    bad = n = 0
    work = DONE / "desktop"
    work.mkdir(exist_ok=True)
    from music import downloads as DL
    for p in sorted((DONE / "fresh").iterdir()):        # a download's file, against the desktop's own
        src = work / ("fresh-" + p.stem + {".opus": ".webm"}.get(p.suffix, p.suffix))
        shutil.copy(OUT / "fresh" / src.name[6:], src)
        want = DL.rewrap(src) if src.suffix == ".webm" else src
        DL.write_tags(want, SONG, JPG)
        a, b = mutagen.File(p), mutagen.File(want)
        t = a.tags
        words = t.getall("USLT")[0].text if hasattr(t, "getall") else t["\xa9lyr" if p.suffix == ".m4a" else "lyrics"][0]
        isrc = {".mp3": lambda t: t["TSRC"].text, ".m4a": lambda t: [bytes(x).decode() for x in t["----:com.apple.iTunes:ISRC"]],
                ".opus": lambda t: t["isrc"]}[p.suffix]
        n += 1
        for what, x, y in (("names", FC.read(p), FC.read(want)), ("isrc", isrc(a.tags), isrc(b.tags)), ("pictures", pictures(a), pictures(b)),
                           ("length", round(a.info.length, 2), round(b.info.length, 2)), ("sound", *alike(sound(p), sound(want))), ("words", words, LRC)):
            if x != y:
                bad += 1
                print(f"  {p.name}: {what} differ: phone {len(x) if isinstance(x, bytes) else str(x)[:300]}\n      desktop {len(y) if isinstance(y, bytes) else str(y)[:300]}")
    for p in sorted(x for x in DONE.iterdir() if x.is_file()):
        how, name = p.name.split("-", 1)
        want = work / p.name
        shutil.copy(OUT / name, want)
        cover = {"names": None, "cover": JPG, "bare": b""}[how]
        FC.write(want, NEW if how == "names" else {}, cover)
        a, b = mutagen.File(p), mutagen.File(want)
        n += 1
        for what, x, y in (("names", FC.read(p), FC.read(want)), ("other tags", rest(a), rest(b)), ("pictures", pictures(a), pictures(b)),
                           ("length", round(a.info.length, 2), round(b.info.length, 2)), ("sound", sound(p), sound(OUT / name))):
            if x != y:
                bad += 1
                print(f"  {p.name}: {what} differ: phone {str(x)[:300]}\n      desktop {str(y)[:300]}")
    print(f"  {n} written files read back by mutagen, {bad} difference(s)")
    return bad


if __name__ == "__main__":
    sys.exit(check() if "--check" in sys.argv else make())
