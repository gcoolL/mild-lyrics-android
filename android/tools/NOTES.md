# The golden harness, and what it found

`dump_goldens.py` runs the desktop's own functions over the corpus already on
this machine and writes what they said into each module's
`src/test/resources/goldens/`. A red Kotlin test there means the port diverged
from the application it is a port of, which during a rewrite is the only
question worth asking.

    python3 android/tools/dump_goldens.py             # everything, ~4s
    python3 android/tools/dump_goldens.py --only clock
    python3 android/tools/dump_goldens.py --songs 6   # a quick cut

Five sets, `document` `sources` `syllables` `clock` `media`. The first three
need only `lyric_sources` and `lyric_doc`, which are stdlib-only and import
in 0.06s. `clock` and `media` need `lyrics_gui` and therefore PyQt6, imported
inside those functions under `QT_QPA_PLATFORM=offscreen` and
`MILD_LYRICS_LINK_PORT=0` -- port 0 dials nothing, so a dump cannot push at a
running player.

**The goldens are not in git.** They are 60 MB, they are generated, and they
are made of cached lyrics and listening history. `.gitignore` excludes
`android/**/src/test/resources/goldens/`; the dumper rebuilds them. Only the
tools are committed, which is 40 KB.

## What it found in the desktop

**A TTML does not round-trip on the first pass, and that is fine.** Six of 59
files change when parsed, rendered and re-parsed: a syllable's trailing space
is dropped (`"Even "` becomes `"Even"`) and a declared language is re-detected
(`pcm` becomes `en`). It is normalisation, not loss -- all 59 settle by the
second pass, and all 59 render byte-identically both times. So the port must
assert **the fixed point, not first-pass equality**; asserting the latter would
be asserting something the desktop does not do either. `roundtrip.json` carries
`stable`, `settles` and `render_stable` for exactly this.

**A brand new `Clock` applies an unpause bias to a song that never paused.**
`RESUME_MEASURE` is 2s and `_resumed_at` starts at zero, so a freshly built
clock handed a Playing reading is inside its resume window and quietly adds
`unpause_delay` (0.25s). This put a flat quarter-second of lag on every trace
here until the traces were moved past it. Traces now start at `SETTLED = 3.0`,
and `cold_start` pins the startup behaviour on its own rather than letting it
contaminate the rest.

**`mono()` is `perf_counter`, not `monotonic`,** and `lyrics_gui.py`'s
docstring for it is worth reading before writing the Kotlin clock: a 15.6ms
clock granularity is visible on screen, in the fill sweeping through a word and
in how far a spring travels. The Android equivalent is `System.nanoTime()`.
`SystemClock.uptimeMillis()` is the coarse one and is the mistake to avoid.

## Two API misreadings, so they are not repeated

**`_blend`'s second argument is a NAME, not the lyric.** It goes straight into
`_via` (`lyric_sources.py:3488`). Passing the song text there produced
documents whose provenance line was the whole song. The real call site (`:2469`)
passes `BASE_WORDS[source]` or `_words_from(local)` -- "Apple Music", "LRCLIB",
"this machine". Read the parameter as `base_name`.

**`stand_down` is the other half of the rule.** `_blend` alone is not what a
fetch hands over; `stand_down(out, donor, base, alone)` (`:2473`) decides
whether the blend was worth it, and its own docstring asks measurement code to
call it rather than keep a copy that drifts. The goldens record both.

## Coverage, honestly

- **document** -- 59 hand-timed TTMLs: parse, render, round-trip, the four
  output formats, 118 LRC readings, 12 timelines, 4811 distinct syllable texts
  through both ZWSP rules.
- **sources** -- 72 cached documents, six per source so all sixteen providers
  are represented rather than the first seventy alphabetically; each through
  all four post-passes; 131 quality verdicts; 76 blend cases.
- **syllables** -- 3659 distinct words. Only 2 lines in the corpus need
  romanisation, so `readings.json` is nearly empty and proves little.
- **clock** -- 9 traces: steady, seek forward and back, slew, coarse grain,
  stale, unpause, track change, cold start. Each isolates one behaviour;
  steady/seek/track-change agree with the player exactly and only the traces
  that should deviate do.
- **media** -- 16 titles through `song_from_video`, 8 `song_key`s, 7
  is-this-a-song verdicts.

**`stand_down` fires on 23 of 112 blend cases**, and finding the trigger took
looking at the cache rather than guessing. 37 of the 232 cached blend records
carry `_alone` with a DONOR's name in it -- `netease`, `lrclib`, `qq`,
`kugou` -- which can only come from `stand_down`, because `_blend`'s own
no-donor branch writes the BASE's name there. So it fires on roughly one blend
in six in real use.

What triggers it is the shape of the base. The first pass at these fixtures
blended from an already-syllable-timed base, and from there the engine has
almost nothing to do: the blend is never thinner than the donor, so it never
stands down. The chain's real base is Apple at **line level** -- the words,
line stamps, and no word timings, which is what `_lifted: True` on 195 of the
cached records means. Give it that, plus a donor that either spells the song
differently or is missing lines, and the pairing partially fails, the blend
comes back line level, `_thinner` is true, and it stands down to the donor with
`_alone` set -- the same shape as the 37 real records.

The `eval-jar` that `aligner/eval_blends.py` fills would be the richer source,
but it is not on this machine and filling it is a network fetch per donor.

## Corpus on this machine

59 hand-timed TTMLs in the repo root; 699 records in the sources cache across
16 sources; 8 in the aligned cache; 87 songs in the player index. The index
keeps only the first two lines per song, so it is no good for matching a repo
file to a cached track -- match on its `title`/`artist` fields, and expect only
a handful to overlap. Genuine two-document pairs are scarce: three sibling
files in the repo (`Rise Up (Kugou)` beside `(QQ)`) and one track both caches
hold.

## Building

**The toolchain was here all along.** JDK 21 and Gradle 9.7.1 are installed;
they are simply not on `PATH`, so a bare `java -version` says "command not
found" and looks like nothing is installed. Set it and everything works:

    export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
    cd android && gradle :core:document:test

Only the **Android SDK** is genuinely missing -- it is not in the official Arch
repos, it is AUR (`android-sdk-cmdline-tools-latest`) or Android Studio. That
blocks the phone modules and nothing else: `core/document`, `core/sources`,
`core/clock` and `core/syllables` are Android-free JVM code on purpose, so they
compile and test now. `settings.gradle.kts` includes only those, and the phone
modules join it when the SDK arrives.

## Green as of now

    core/document   zwsp    4811 strings,      0 disagreeing
                    words   1988 lines,        0 faults
                    model   59 documents,
                            3237 lines,        0 faults

The model check is the one worth trusting: it compares not just the shape but
everything derived from it -- each syllable's text, `part` flag and times, each
group's rendered text, its word grouping, its lead-in flag and its span, and
each line's agent, text, span and timed-ness -- against what `editor/model.py`
says for the same input. Written to `Text.kt`, `Model.kt`, `Body.kt`.

Kotlin 2.2.0, `jvmToolchain(21)`, `kotlinx-serialization-json` for the envelope
(the JsonElement tree API only, never `@Serializable`: the document shape
varies per source and a generated serialiser would fight it).

## Testing on a device

There is an emulator now, and it should be used before anything is handed over
to a phone. Two faults reached a real device before it existed -- a regex the
JVM accepts and Android's ICU engine rejects, and black text on a black
background -- and neither was catchable by a unit test, because unit tests do
not run on Android.

    # boot it headless, so no window appears over anything
    export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
    export ANDROID_SDK_ROOT=$HOME/Android/Sdk
    $ANDROID_SDK_ROOT/emulator/emulator -avd mild -no-window -no-audio \
        -no-boot-anim -gpu swiftshader_indirect -no-snapshot &

    adb wait-for-device
    android/tools/devicetest.sh                    # all on-device tests
    android/tools/devicetest.sh lyrics.app.NowPlayingTest
    adb exec-out screencap -p > shot.png           # and look at it

The AVD is `mild`: API 34, x86_64, 1080x2400 at 420dpi. It is deliberately not
the API the app compiles against -- minSdk is 26 and a second API level is
worth having in the loop.

**Granting notification access needs `cmd`, not `settings`.** Writing
`enabled_notification_listeners` with `settings put` records the string and
`dumpsys notification` will show it under "Has user set", but the listener is
never bound and `MediaSessionManager` still refuses with "Missing permission to
control media". `cmd notification allow_listener <component>` is the one that
enables and binds it. `devicetest.sh` does this after installing, because
installing clears it.

## What the framework actually does with a position

Measured on API 34, because the reader was written against the opposite
assumption: **`MediaController.getPlaybackState()` returns a position already
advanced to now**, with `lastPositionUpdateTime` moved along with it. Publish
65.000s and read 402ms later and it says 65.402, stamped now.

The stamping in `NowPlaying.readOne` is kept anyway. That behaviour is the
framework being helpful, not a guarantee: a session whose state has gone stale
-- an app that stopped updating, an older platform, a playback speed of zero --
reports an old position with an old stamp, and carrying THAT forward as though
it were fresh would run the words permanently ahead of the song. Stamping the
reading when its position was true makes both cases arrive at the same answer,
and `aPlayingSessionKeepsUpWithTheClock` pins which one is in play.

## The passes are not applied the way `passes.json` tests them

`close_holes`, `no_overlap` and `quiet_marks` have no caller in
`lyric_sources.py` at all -- only `unlump` does, inside `_blend`. The player
applies them, in `Fetcher._shaped` (`viewer/fetch_words.py`), and the order and
the gates are the substance:

    fold = fold_wanted and needs_adlibs(body)
    if fold:  body = fold_cries(body)
    body = unlump(body)
    if lrc_shaped(body):  body = close_holes(body)
    body = quiet_marks(body)
    if fold:  body = split_asides(body)
    return no_overlap(body)          # last, over whatever the rest left

`passes.json` records each pass ALONE, against a document none of them would
meet in that state. It is worth keeping as unit-level parity, but on its own it
would let a port reproduce four functions perfectly and still draw a different
document. `shaped.json` records the sequence above -- 158 runs, both with the
fold wanted and without.

It mirrors the player's order rather than calling it, because `_shaped` is a
method on an object that wants a running window. **That copy is the thing most
likely to drift**: if the player's order changes and `_shaped` in
`dump_goldens.py` does not, the port gets checked against a pipeline that no
longer exists.

## A blind spot the harness had, and how it showed

`no_overlap` was narrowed (543780f) to run over blends only: a document one
hand timed in one pass against one clock has no second opinion in it, so where
its syllables overlap that is what was heard. The commit predicted "29 of its
72 entries go stale" in these goldens.

**Nothing went stale.** `passes.json` and `shaped.json` came back byte for byte
identical, same sha1, across a change that demonstrably alters what the player
draws -- on Linkin Park's "In the End" the echo's `know` keeps its end at
29.398 where the old rule clipped it to 28.952.

The reason is sampling, not luck. `dump_passes` only ever walked the sources
cache, and `dump_shaped` took `_corpus_ttml(limit)[:12]` -- the first twelve
hand-timed files alphabetically, which reach "Erika" and stop. The documents
the change is about were not in the fixtures at all.

So: both sets now cover **every** hand-timed file, and `marks.json` records the
four questions the shaping asks before it acts -- `blended`, `lifted`,
`lrc_shaped`, `needs_adlibs` -- because those gates now decide as much as the
passes do. 132 documents; `blended()` says yes to 18, all of them cached
blends, and to none of the 59 hand-timed files.

The lesson worth keeping: a golden set that samples is only as good as what it
samples toward, and "the sha1 did not move" is as much a reason to go looking
as a reason to relax.

## Sources on Android

Ten, not twelve. Two are left out and for different reasons.

**Spicy Lyrics Community** is not in this build. It could be now: when this was
written it was read over the Chrome DevTools protocol out of a Spicetify
extension's cache inside a running desktop Spotify, and there was no port of it
to write — but the desktop asks its API over HTTP for a track id instead, which
is a request a phone can make as easily. What it needs is a key that ships
(`sl_pk_...`, issued with the "no Origin header" allowance, since nothing here
is a browser) and a Spotify track id to ask about, which this build has
wherever it knows the song at all. It is a provider in `lyric_sources.py` with
the other ten now, so porting it is porting one more `from_*`.

**LyricsPlus** is gone from both builds. It was left out here by choice -- it
was answering 403 to everything at the time of writing, so nothing could be
verified against it, and what it brought when it did answer was line-level
from a source ranked next to last precisely because its line-level copy is not
worth much. `_musixmatch`'s own docstring says the scrape behind it cost ten
seconds of the walk, inside the round the blends wait on, for a document
ranked below almost everything that had already answered; on a phone that
trade was worse, not better. The desktop reached the same conclusion and took
it out, so the two builds now agree by arithmetic rather than by choice.

So the Android registry is:

    apple(bini) · amll · unison · netease · kugou · qq · lrclib · mxm
    · local · genius

plus the five blends. `local` is repurposed: on the desktop it reads what the
GPU aligner wrote, and nothing on a phone aligns, so it reads the TTML the
reader imported into `Documents/Mild Lyrics/Lyrics` instead.

## The blend engine, all of it

Ported and green against `blend.json` (112 cases) and `graft.json` (48 pairs
plus 5 built by hand): `_blend` itself, `_peel_bracket`, `_peel_aside`,
`_place_dark`, `_lift_strays`, `_regroup`, `_retime`, `graft_syllables`,
`stand_down`/`_reworded`/`_thinner`/`_short_of`, `unlump`, `_agree`,
`_outliers`, `_last_end`, `_slide`, `_stamped`, `_our_words`, `_fits`,
`_spoken_for`, `_doubled`, `_a_cry`, `_mark_only`, `_unclosed`, `in_order`
and `_clock`. Zero faults, including the 53 cases the desktop stands down.

Four things the port had to be told rather than inferred.

**`setdefault` leaves a mark.** `_lift_strays` reaches a line's backing groups
through `ln.setdefault("Background", [])`, and a line that gets that far and is
*then* turned down keeps an empty `Background` it did not have before. Two of
the 112 cases differ by exactly that and nothing else. A Kotlin port that
builds the list locally and writes it back only on success is cleaner and
wrong; the key has to go on at the same moment Python's does.

**`id()` is not `hashCode()`.** `spoken` is a set of object identities, and a
donor's two lines can be the same shout spelled the same way. `Ids` wraps an
`IdentityHashMap`, because a `Set<JsonObject>` would mark both when one is
lifted, and `System.identityHashCode` is not a promise of uniqueness.

**Python's `round` goes to even.** `_regroup` shares a donor's syllables out by
`round(want * len(syls))`, so `round(2.5)` is 2 and not 3 — one syllable on the
wrong side of a line break. `Math.rint`, not `Math.round`.

**`_retime` never fires on this corpus.** It needs the aligner to have taken
the wrong repeat of a line *and* `_timely` to have thrown that pair out, with
the right repeat still standing free — a shape no pair of documents on this
machine happens to make. It is goldened on five cases built by hand instead,
which is better than the alternative of shipping a function nobody has ever
seen run.

### Where the blends sit in the walk

`with_blends` runs on what the walk already collected and asks the network for
nothing: a blend is Apple's lines on somebody else's clock, so it only has
anything to add where the lines on the table are not word-timed already — and
where they are, the walk stopped before the donors were asked at all. That is
the same economy the desktop gets from `fallback` giving up early, reached from
the other end.

Two deliberate departures from `_blended`:

* there is no `local` pick, because `local` on the desktop is Spicy Lyrics'
  own document, and this build does not ask for it;
* there is no LRCLIB fall-back ask, because LRCLIB is already in the walk and
  its answer is in `above` by the time a blend is built.

## The US storefront romanises, and BiniLyrics files by ISRC

The two together lose most of the Japanese catalogue, on the desktop as well
as here.

`_apple_song` searched `.../v1/catalog/us`, which writes YOASOBI's アイドル as
"Idol", Ado's うっせぇわ as "Usseewa" and 唱 as "Show". A player says what its
own catalogue says, which for this repertoire is the native title, so
`_same_song` threw every row away, no ISRC came back — and the ISRC is the
only key BiniLyrics has. The name query missed too, because Bini's index is
keyed on the romanised title as well. Measured over eight Japanese-titled
tracks, **two** got word-timed lyrics from BiniLyrics; the other six got
nothing at all.

The fix asks the storefront that writes the names the way the player does
(kana → `jp`, Hangul → `kr`, Han → `jp` and `tw`, since Han alone does not say
which language it is), and only for names in those scripts — a Latin title
still costs one request. All eight now come back word-timed, and Clocks is
untouched.

The half that needed more than a second storefront: Spotify hands over a
**native title with a romanised artist** — "感電" by "Kenshi Yonezu" — and
neither storefront writes both. `us` has it romanised throughout, `jp` has
感電 by 米津玄師. Dropping either half of the test is worse than missing the
song: every Kenshi Yonezu track of about the right length matches on the
artist alone, and the first of them is a different song (砂の惑星, four seconds
away). So `_confirmed` keeps all three tests and staples the two writings
together by ISRC — a recording **named** by one storefront and **billed** by
the other, at the right length in both. It is a stricter check than either
storefront can make on its own.

### What the tape caught on the way in

Adding 感電 (264.5s) to `live.json` immediately failed two replays with
"asked a URL the desktop did not": `duration=265` against Bini and
`f_subtitle_length=265` against Musixmatch, where the desktop asked 264.

`round(264.5)` is **264** in Python — halves go to the even neighbour —
and `Math.round` gives 265. Every place this port mirrors a Python `round`
now goes through `pyRound` (`Math.rint`, or `BigDecimal.setScale(HALF_EVEN)`
for the `round(x, n)` form, which is how `round(2.675, 2)` comes out 2.67 on
both sides). Eight call sites: Bini's duration, Musixmatch's `q_duration` and
`f_subtitle_length`, LRCLIB's duration, `_steady`, the relay's interpolated
cuts, QQ's millisecond keys, and the Japanese reading split.

None of the three Latin tracks in the tape has a half-second length, which is
why it took a Japanese track to find it.

### And BiniLyrics' two doors now open together

The desktop opens them with `_parallel`; this port ran them one after the
other. That cost nothing while the ISRC door was one search, and doubled how
long Bini took once it became two. Timed against the desktop's own recorded
figures over the five taped tracks, the two are now level (0.4–1.2s each).
`Walk.blame` is synchronized for it: a provider with two doors open files both
under the same walk.

## core/document, finished — and the playback model

The output half of the document layer is ported: `render_ttml` and
`render(body, fmt)` for ttml/elrc/lrc/json/text, and the `timeline` /
`active_indices` / `focus_index` / `last_moment` / `karaoke` model under them.

**TTML is byte-identical on all 59 documents**, and the plain formats with it.
That is the bar on purpose: these files are what the editor saves and what a
phone hands back to a desktop, so an exporter that reordered the attributes
would quietly stop being interchangeable with the one that wrote the other
files on this machine. Only `--format json` is compared as a structure, because
the fixture's own copy of each document was written with `sort_keys=True` and
so is not in the order Python handed to `json.dumps` -- the difference is the
fixture's, not the port's.

### The language check is not decoration

`render_ttml` narrows a declared language against the words, and four of the
files here declare `pcm` over plain English. Skipping that check -- which I did
first, on the grounds that it was a module of its own -- put `xml:lang="pcm"`
into four exports. `aligner/language.py` is 97 lines and is now ported whole.
`script_of` reads each character's Unicode NAME through `Character.getName`
rather than its script property, because the two disagree about a handful of
marks (the prolonged sound mark is script COMMON and named KATAKANA-HIRAGANA)
and agreeing with the desktop is the point.

### Where the text helpers live now

`line_text`, `line_start`, `syllables_text` and `line_end` moved down into
`core/document`, and the providers import them. The copies in `core/sources`
had drifted: `lineText` skipped `unzwsp` and treated a present-but-empty `Text`
as absent, which would have read a blank line's syllables back onto it. The
whole sources suite is still green on the faithful ones, so the copies were
only ever accidentally harmless.

### timeline lives with the readers, not the document

A row carries its own romanisation, and that needs Kuromoji and the pinyin
table -- which sit in `core/syllables`, above `core/sources`, above
`core/document`. The document module cannot see them, so `timeline` is in
`core/syllables` and the golden moved with it.

Two blind spots found while goldening it, both mine:

* the sample was the **first twelve files alphabetically**, and of the 62 here
  only four are written in a script with a romanisation -- every one of them
  sorting past E. The whole reading half of `timeline` was being checked
  against nothing. The non-Latin files go in first now.
* the test then sourced each document from `parse_ttml.json`, which does not
  carry every file the timeline picks -- and the two it was missing were the
  Japanese and Chinese ones. The parsed document travels **inside**
  `timeline.json` now.

### Two readers, two dictionaries, one honest test

`pypinyin` is not installed in the interpreter that writes the goldens, so the
desktop declines to romanise Chinese and the fixture records that. The APK
bundles the table and reads it. That is the intended difference, not a fault,
so the fixture now records which readers the desktop had (`ja=yes, zh=no,
ko=yes`) and rows the desktop could not read are held to "reads it at all"
instead of "reads it identically".

Japanese is the other way: both sides read it, with different dictionaries.
Every timing and every document-derived syllable matches exactly; the WORDS
agree 71% of the time on a measure that counts the word-grouping flag as well
as the letters. Neither engine is authoritative -- of the six lines that
disagree in 夜に駆ける, Kuromoji is right on five (higa, kimino, goshi, atta,
wakat-ta) and pykakasi on one (futari). The test measures and prints that, with
a floor below today's figure so a real dictionary change shows up and a normal
one does not fail the build.

**Still not ported:** `syllabify` (the English syllable heuristic), so
`timeline`'s `split` parameter takes only its default "none" -- the mode that
invents no boundaries. The other two subdivide words and need it.

## Following the right player, and asking again after a failure

Three faults, reported as "it prefers Spotify" and "FE!N does not fetch Apple
Music".

**FE!N was never a chain fault.** Asked on the desktop, on the JVM in four
metadata shapes, and on the device itself, `from_bini` answers word-timed for
it every time -- 67 lines on the desktop, 68 on the port, which is the two
ISRCs Apple has for it (`USSM12305010`, `USSM12305823`) landing in a different
order. What was wrong was upstream of the chain, and there were two of them.

**A failed fetch was permanent.** `fetchFor` marked a track as asked *before*
the walk ran, so a chain that threw once -- no network yet at launch, DNS not
up -- left that song with no lyrics for as long as the app stayed open, and
nothing on screen said why. The answers are keyed per track now, a failure is
not filed as an answer, and a track that failed is asked again on a doubling
backoff from 4s to 2 minutes. Which is exactly the shape of "it doesn't fetch
Apple Music all so well": not a provider that answers badly, a provider that
was never asked a second time.

**Every title was being unpacked.** `song_from_video` ran on every session,
where the desktop runs it on every session *but the trusted one* -- MPRIS skips
Spotify, SMTC skips its own app, the macOS transport skips its own and Apple
Music. My first fix got the shape backwards and gated on a list of browsers,
which is a list nobody can finish. It is an allow-list now: Spotify, Apple
Music, ourselves; everything else is a page heading until proven otherwise, and
the browsers are covered by not being on it.

The unpacking is conservative enough that it was not mangling FE!N -- measured,
it returns every one of eight ordinary player titles unchanged, "Shiawase -
VIP" and "luther (with sza)" included -- but running it on a source the desktop
trusts is a chance to be wrong for nothing.

### The player is now the reader's to choose

`RANK` puts Spotify first because Spotify is the one with a real track id to
give. That is a good default and a bad thing to be stuck with: a phone with
Spotify paused in the background follows that rather than the app actually
playing. The header says which player it is following and opens a list of every
session holding one; picking one pins it in `SharedPreferences`, and a pin that
is no longer holding a session costs nothing because the order simply falls
back to the ranking.

### And the verdicts are always on screen

The per-source line (`apple:syllable  amll:none  …`) used to appear only when
nothing at all was found, which is the one case where it tells you least. The
interesting failure is a source answering *badly*, not a source not answering.

## core/render, begun: the layout layer

`Flow` is ~1180 lines on a ~436-line base, and it does not stand on its own --
every line of it asks the window where the words went. That layout is
`lyrics_gui.py`'s, not the renderer's: `advance`, `split_to_fit`, `wrap_shape`,
`stamp_rows`. So that is the first slice, and it is done.

Hand wrapping, deliberately, as the plan says: the column is measured fragment
by fragment because every fragment is a syllable with its own timing, and a
text engine that laid the line out as a string would give back a line rather
than the box each syllable ended up in.

### Measuring in characters is what makes it checkable

Qt and Android do not measure text the same way and never will, so a fixture of
real pixel positions would compare two font stacks rather than two
implementations. Both sides measure in characters instead -- ten units each --
and then the wrapping is a pure function of the text, the flags and the width,
and has to agree exactly. It does: **876 lines at four widths, 418 that
wrapped, 57 with a piece cut per character, 0 faults.**

What that pins is everything the algorithm decides: which pieces are one word,
which word starts a new row, which piece is too wide to stand alone and is cut
per character, and where the split piece's timings land afterwards.

### The same blind spot, a third time

The first run was 657 lines, 418 of which wrapped, and **not one** exercised the
per-character split -- the branch the whole function exists for, because a
Japanese line carries no spaces and arrives as a single unbreakable token. The
sample was the first sixteen files alphabetically again, and the widths were
all wide enough that no Latin word had to be cut either. Non-Latin files first
and a width of 60 fixed it: 57 lines now take that branch.

Three times now the obvious sample has been the wrong one, always the same way.
Worth stating as a rule rather than a habit: **a corpus sample that is not
chosen against the branch being tested is a sample of the easy case.**

### Also ported

The `Renderer` contract itself -- `lineRects`, `contentH`, `stacked`,
`lineScale`, `scaleAbout`, `wordsOf`, `spanOf`. `wordsOf` carries over the
hyphen rule whole, because it is the difference between "a-po-lo-gize" (one
word the timing cut up, which must rise together) and "F- R- I- E- N- D- S" (a
spell-out, where the voice arrives at each piece separately).

**Next:** `Flow` itself -- the stack's `plan`/`rects`/`paint`, the fill, the
rise, and the distance opacity. The blur is a mip-chain of cached bitmaps on
the desktop and translates directly, but it is the last thing to do, not the
first.

## Flow draws

The stack is on the screen: the column is one canvas, the renderer decides
where every line and every syllable goes, and the fill sweeps a word at a time
with the reading filling under it in step.

Ported: `plan`, `rects`, `paint`, `line_ox`, `line_align`, `vfade`, the
distance falloff, `rise_plan`, `frag_lifts`/`word_lifts`, `sung_edge`,
`fill_pen`, the pop, and `draw_base`/the fill.

### Checking a renderer without comparing pixels

Almost all of `Flow` is pixels, and Qt and Android will never agree about
those. Three things in it are not, and they are the three that decide what the
reader sees MOVING:

* `rise_plan` -- when each fragment sets off, and in what ORDER. The stamps are
  not always in reading order: a line with an ad-lib written into it can have
  its last word starting before its second-to-last, because the two really are
  sung across each other. The eye reads forwards, so the rise has to.
* `sung_edge` -- how far along a row the voice has got, walking a RUN from the
  start rather than taking the furthest lit fragment, which would run the light
  out to a word the voice is nowhere near.
* `frag_lifts` -- how far each fragment has actually travelled, held down to
  whatever the one in front of it reached.

None of them touch a glyph, so all three are asked of a stub on both sides and
compared exactly: **2,950 moments across 118 lines, 2,490 with something in the
air, 0 faults**, plus the depth falloff across its whole range.

### The bug the screen found that no fixture would have

The first build drew **Clocks under アイドル's header** -- the right source, the
right line count, the previous song's words. `plan()` caches the column layout,
and I had keyed it on the width, the alignment and the type sizes. On the
desktop that key is enough because the plan lives in the WINDOW's layout cache,
which every new lyric empties. Here the renderer holds it, so it has to notice
the document changing by itself. The lines are in the key now.

Worth keeping: the goldens check what a renderer COMPUTES, and that was right
all along. What was wrong was when it recomputed, which only running it showed.

### Not yet

* **The depth blur.** `distanceBlur` computes it and agrees with the desktop to
  the digit; nothing draws it. The column is ordered by opacity alone, which is
  one of its two depth cues. It is a mip-chain of cached bitmaps and slots in
  behind that function without moving anything else.
* The glow, the clouds, the zero-g and float-up trolls, the spin, ruby above
  the line, dots for an instrumental break, and the credits footer.
* `line_at` -- turning a tap into a seek. `lineRects` is already left behind in
  content space for it, which was the point of the contract.

## The rest of the stack

Ported since: the depth blur, the halo, furigana above the words, the
instrumental dots, the credits footer, the float-up flights, the focus band,
the spin, and `line_at` -- which is now wired to a tap and seeks the player
being followed.

### Checking the parts that are not pixels

Every one of these has arithmetic under it that touches no glyph, and that is
what the fixture holds. All against the desktop, all exact:

| | |
|---|---|
| wrapping | 876 lines at four widths, 418 wrapped, 57 cut per character |
| rise and fill | 2,950 moments, 2,490 with something in the air |
| depth falloff | 36 cases across its whole range |
| halo | 35 cases, seven word shapes by five note lengths |
| flights | 15 words in the air, 22 dots |
| focus band | 32 cases, 17 of them taken off the screen |
| furigana | 39 lines, 25 with a reading set over them |

### Two rules re-learned

**The blur is a mip chain, not a blur API.** `RenderEffect` is API 31 and this
ships to 26, `RenderScript` is deprecated, and both would be a DIFFERENT blur
from the one the column's look was tuned against. Halving and doubling through
`createScaledBitmap` is the same arithmetic on the same pixels.

**A guard in the wrong place is a second copy of a rule.** `focus_trim` on the
desktop has no check for focus being switched off, because its only caller
already asks. I added one, and it answered differently from the desktop for
every distance -- for a setting neither of them ever asks about. The fixture
caught it immediately. The guard belongs at the call site, where it was.

### What the blur cache had to learn that the desktop's did not

`plan()` caches the column layout, and the desktop keys it on the width, the
alignment and the type sizes -- which is enough there because the plan lives in
the WINDOW's cache and every new lyric empties it. Here the renderer holds it.
The first build drew Clocks under アイドル's header: right source, right line
count, previous song's words. The lines are in the key now, and `LineCache` is
cleared on a new document for the same reason.

### Still out

* **Clouds and zero-g.** Both need physics the window holds -- a drift per word
  that accumulates across frames -- rather than arithmetic off the clock. They
  are the two trolls that cannot be put in a fixture the way the flights can,
  which is also why they are last.
* **The other six renderers**: `amll` (springs, and the note about pacing its
  clock applies), `snap`, `spotlight`, `karaoke`, `word`, `cards`.
* Drag to scroll, pinch to size, long-press for the line menu. `lineRects` is
  there for all of them; only the tap is wired.

## All seven renderers

`flow`, `amll`, `snap`, `spotlight`, `karaoke`, `word`, `cards` -- picked from
the header and remembered, because a reader who picks `amll` picks it for the
app and not for this song.

`Pinned` came over whole with them: the index that says which lines get a place
of their own, `head_of`/`adlibs_of`/`rank`/`current`/`after`/`before`, the
shared `draw_row`/`draw_block`/`draw_adlibs`, and `static_page` -- which hands
a document with no clock to the stack rather than drawing nothing, because
these renderers are about WHERE THE VOICE IS and a page with no clock has no
voice to be anywhere.

### The springs are a trace, not a moment

`amll` is the only renderer whose look cannot be checked by asking it about a
single moment: a spring's position at t depends on every step taken to get
there. So the fixture is a TRACE -- eight of them, stepped at a fixed 60 Hz,
90 frames each, including a re-aim mid-flight, which is the case the velocity
argument exists for. **720 frames, 0 faults.**

Stepped and not run off a clock, which is the whole reason `now` is injectable
on the view: a spring driven by the wall diverges between two machines inside a
second, and a test that painted as fast as it could would be measuring the
machine. The desktop's own note says the same thing about `renderer.now`.

`_speed`'s clamp came over with a comment because it is not a rounding detail:
the solved curve answers the TARGET for any t below zero, so a centred
difference reaching back past zero reads the whole remaining distance as
covered in a millisecond -- a velocity a thousand times too big, handed
straight back by the next re-aim. Measured on the desktop: at a 1 ms step the
value tracks 50 behind, and at 0.9 ms it is -infinity inside 3000 frames.

### What the fixtures hold now

| | |
|---|---|
| wrapping | 876 lines × 4 widths, 418 wrapped, 57 cut per character |
| rise and fill | 2,950 moments, 2,490 with something in the air |
| springs | 8 traces, 720 frames |
| spring policy | 14 cases |
| the amll column | 6 walks, 25 frames, 13 seeks, 14 taps on a line |
| the pinned index | 5 shapes, 19 lines, 5 with an ad-lib |
| depth, halo, flights, focus | 36 + 35 + 37 + 32 cases |
| every renderer | one frame each, drawn without throwing |

### The bug the device found and no fixture would have

`spotlight` drew an empty window. The app was computing "which line is
sounding" over the TIMELINE's rows and drawing over the COLUMN's lines, and the
two are not the same list: the interlude breaks are in one and not the other.
During a gap nothing was sounding, so the renderers that build a frame around
the line being sung had no frame to build. `flow`, `amll`, `snap` and `cards`
all draw every line they are given and hid it completely.

The breaks are folded in before anything indexes the lines now, so the index
that says which line is sounding is the index the renderer draws at, and the
map between the two lists is gone rather than corrected.

### Not ported, and now on purpose

The clouds and zero-g trolls. Both need a per-word drift that accumulates
across frames and lives on the window, not arithmetic off the clock -- so
unlike the flights they cannot go in a fixture, which is the same reason they
were last on the list before.

## The settings, and the viewer

`DEFAULTS` and `settings_dict` came over whole, minus what a phone cannot
answer: the eight `align_*` knobs for a forced aligner there is none of,
`viz`/`viz_mode`/`beat` (all three read Spotify's audio analysis),
`src_spicy` (that source is not in this build), the clouds and
zero-g trolls, and `font` (the desktop's picker walks the system's families;
the type here is bundled). Everything else is on one screen, in the order the
desktop's own menu uses -- a reader who knows where a setting is there should
not have to learn a new place for it.

**SharedPreferences, not DataStore**, which the plan named. DataStore is a
Flow, and the renderers read a dozen of these EVERY FRAME, so it would have to
be collected into a cached snapshot anyway and the cache would be the thing the
renderer actually read. This is that cache without the layer over it. What the
plan was asking for -- not `gui.json`, not a file in the reader's home -- holds
either way.

### What the viewer added

`feature/viewer` is a real module now: the artwork cache, the header, the
backgrounds, the gestures, the settings screen, and the screen that arranges
them.

* **Artwork at phone sizes.** One display copy at `min(screenWidth, 640)` and a
  96px thumb, JPEG q85, decoded through `inSampleSize` computed from the target
  -- a 1000×1000 ARGB_8888 decode is 4 MB of heap to throw away. The session's
  own bitmap is preferred over its URI where it has one: it is already decoded
  and it is certainly for this recording, which a URL need not be. The wall is
  the cover at 40×40 blown back up, because nothing past forty survives the
  blur.
* **Edge to edge, under the cutout.** `shortEdges` below API 30 and `always`
  from 30, so the artwork bleeds in both orientations; everything that SAYS
  anything is kept inside `safeDrawing` by the screen. Wide screens get the
  desktop's side-panel layout, which is what `panel` and `art_side` are for.
* **The touch the desktop never had.** `renderers.py` says so outright: no
  QTouchEvent, no gestures, and AMLL's own drag engine deliberately not
  ported. So drag-to-scroll with the four-second hold, fling with decay, pinch
  to size, long-press, double-tap and the scrub bar are all net-new, built on
  the one thing every renderer does leave behind -- `lineRects` in content
  space and `lineAt` to turn a point into a line.

### `bg_dim` does not touch the mesh

My first mesh multiplied its alpha by `(1 - bg_dim)`, which is an invention:
the desktop's `_mesh_a` is `255 * f * mesh_tint` and nothing else. `bg_dim`
dims the ARTWORK. At the default dim of 0.65 -- the value most readers will
never have touched -- the mesh came out almost black, and the setting that was
supposed to control it, `mesh_tint`, looked broken.

The blobs are the desktop's arithmetic now, to the constant: phase `i * 2.399`,
centres at `0.5 + 0.40·sin(1.9t + φ)` and `0.5 + 0.40·cos(1.4t + 1.7φ)`, radius
`span · (0.46 + 0.15·sin(1.1t + φ))`, and stops at 0.65 / 0.22 / 0. The wash and
the veil came with them.

## The player

`player/` is Media3: ExoPlayer behind a `MediaSessionService`, a `MediaStore`
scan for the library, a play history on disk, and the radio.

**The session is not only for the lock screen.** The viewer reads whatever is
playing through `MediaSessionManager`, so publishing one is also how OUR player
is found by OUR viewer -- which is why `com.mildlyrics` is in the reader's
TRUSTED list and why the session the test harness holds is read exactly like
Spotify's. One code path in the viewer for every player, ours included.
Verified end to end on the emulator: play a track from the library, go back,
and the header says "following Mild Lyrics" with the bar moving and the chain
already asking for its words.

### The clock between the answers

`LocalPlayer`'s interpolator came over whole (`Clockwork`): a player reports
its position a few times a second and lyric time is drawn sixty times a second,
so the position is carried forward on a monotonic clock and only CORRECTED by
what the player says. Both guards came with it -- `GRACE` (a move of ours is
not argued with for half a second, because the readings arriving during a seek
are from before it) and `JUMP` (under a quarter of a second the two are saying
the same thing in different words).

### The radio is new work, so it is tested against its own claims

There is no desktop fixture for this one: the desktop has no built-in player
and nothing to recommend from. So every test is a claim from the algorithm's
own docstring, each written to fail if the term it is about is removed -- plays
and completion with an exponential half-life, the first-order Markov term on
what actually followed what, artist and album affinity with a skip counting
AGAINST, the bonus for a track that has words on disk, the forty-track refusal,
the two-in-a-row artist cap, and sampling from the top rather than taking the
argmax.

**Two of my own tests were wrong before the code was.** One gave every track
the same artist and then asserted forty were refused for being recent -- the
artist-run rule was refusing them too, so it was testing two things at once.
The other asked twelve radios seeded 1..12 for one pick each and expected
variety: `java.util.Random(n).nextDouble()` for small sequential n is very
nearly the same number every time, because the seed is scrambled by a single
multiply. That measured the seeding, not the sampler. Drawing repeatedly from
ONE radio shows what was actually wanted, and the `Random` is now held and
commented for the same reason.

### Still out

* **Streaming.** NewPipeExtractor, so the radio can go past the edge of the
  library. The plan's shape holds -- resolve to a progressive audio stream,
  hand the URL to ExoPlayer, cache the resolution briefly because the URLs
  expire -- and a streamed track carries the same identity as anything else,
  so the lyrics and the header work on it unchanged.
* A visible, reorderable Up Next queue. `fillUp` keeps three ahead; nothing
  shows them yet.
* Audio-feature proximity (tempo and loudness from the decoded stream), which
  is the one term in the plan's list the radio does not yet have.

## The look: theirs, with flow

The Android defaults are no longer the desktop's `DEFAULTS` table. They are
read off the reader's own live `~/.config/mild-lyrics/gui.json`, with
`renderer` set to `flow` because that is what they asked for on a phone. So the
app opens looking like the thing they already use rather than like a fresh
install of it:

| | |
|---|---|
| background | `mesh`, style `veil`, tint 0.4, dim 0.4 |
| depth blur | **0** -- off |
| pop | **0** -- off |
| rise | 1.0 |
| glow / word_glow | 1.0 / 0.4 |
| sung / duet colour | `auto` / `album tint` |
| romanisation | `under`, furigana on |
| scroll lead | 0.1 |
| focus | 0 -- the whole column |

`syll_hold` 0.3 was in that file too, and is gone (2026-12-23). The desktop
dropped it soon after ("Hold per syllable"), so its amll column judges the WORD
by Shortest pop; the phone went on judging each syllable, with no preset or
desktop copy ever putting it back, and lit 18,985 words over the desktop's own
files where the desktop at 0.7s lights 4,535. Every test had it at 0.
`AmllWordsTest` now asks whole rows against the desktop (`dump_amll.py`), and
`WordEmphasisTest` draws through the app's own default settings.

To look at the column rather than test it, draw it on the GPU: on a software
canvas an ALPHA_8 picture under a gradient (`Flow.glide`) takes the gradient in
the picture's own space, so a whole syllable looks lit at once. It is not, on a
phone.

Three things had to be ported before those settings could mean anything, all
of them things the defaults table had left switched off:

**`word_glow`** -- the OTHER glow. The halo the fill draws comes up under the
syllable being sung and goes out behind it, so exactly one word is lit at a
time. This one stays: every word the voice has passed goes on glowing, and what
travels along the line is the EDGE of it. Nothing is rasterised twice to get
it -- `bake` already keeps one drawing of the line per blur level and it takes
a colour, so the light is that same drawing in the sung colour at a wider
level, added rather than laid over. Added, because that is what light does:
laid over normally it is a grey film on the background between the words.

**`sung_color = auto`** -- the fill lifted out of the cover. `palette_of` came
over whole: a 48x48 histogram bucketed by hue/saturation/value, near-black and
near-grey dropped because they carry no colour and swamp dark art, and a hue
already taken refused so that the second colour is a second colour rather than
the first one darker. `auto` is then that hue desaturated hard and taken to
full value -- a fill at the cover's own saturation is a second album cover
written across the words. The duet tint takes the palette's NEXT hue, which the
cover actually has, rather than shifting the first.

**The held-word emphasis** -- `emphasized`, `graphemes`, `emph_of` and the two
beziers. A word the singer HOLDS does not simply fill: it lights one character
at a time, each set off a little after the one before, on a curve that comes up
one way and leaves another. The gate is a RATE and not a ceiling, which is the
one place the desktop parts from AMLL -- written as a ceiling it says a word of
more than seven letters is never a performance however long it is held, which
is how "Titanium" sat unlit through four seconds of its own chorus.

Checked against the desktop: the gate on nine words, the character split, 52
frames of one held word lighting letter by letter, and the easings at 21
points. **0 faults.**

It is wired into `amll` and not into `flow`, which is where the desktop has it.
That is deliberate: putting it in the stack would be me choosing a look rather
than porting one. With `flow` and these settings the column already carries the
trailing glow, the per-word halo, the rise and the album tint, and `amll` is
one tap away in the header.

**Not verified on a device.** The emulator was shut down at the reader's
request -- it was holding ~80% of a core and the Gradle daemon another 5.5 GB
-- and these defaults change a great deal of what is drawn. Every JVM suite
passes and everything new here is goldened, but nobody has looked at it.

## The player, finished (0.20)

The four pieces the plan's §10 listed and the port did not have.

**The audio-feature term.** `Feel.kt` measures two numbers off the file --
tempo and RMS loudness -- and the radio scores a candidate partly on how near
it sounds to what just finished. Two numbers and no more, because those are
the two that survive a rough measurement; key and "danceability" would be
numbers invented with confidence and the radio would weigh them as if they
meant something.

The tempo cost an afternoon and the lesson is worth keeping. Reading the
highest autocorrelation bin answers **42.7 BPM for a 128 BPM track**. A block
is 11.6 ms, a beat period is almost never a whole number of them -- at 128 BPM
it is 40.375 -- so the energy at the true lag is split between bins 40 and 41,
while the third harmonic at 121.125 lands nearly on a bin and keeps all of its
own. So each candidate period is scored as a comb (itself plus three harmonics,
weighted 1/k) on a quarter-block grid, and then the FUNDAMENTAL is preferred:
among candidates within a tenth of the best, the shortest lag wins. Without
that last rule a 175 BPM track reads as 87.6 -- the two scored 0.2672 against
0.2576, which is how close that ambiguity really is.

`sure` is measured, not chosen: white noise and a held tone both score about
four on comb prominence and neither has a beat in them; a click track scores
seventeen to twenty-nine. So four is nothing and twenty is certain. Both are
asserted in `FeelTest`, so if either starts reading as confident the test says
so before the radio starts grouping tracks by a tempo nobody played.

Measuring is a background chore on one low-priority thread: the playing track
first, then a trickle through the library with a pause between each, and only
after something has been played -- a library that measured itself on first
launch would spend a phone's battery answering a question nobody had asked.

**Up Next, visible and reorderable.** Visible matters more than it sounds: a
radio that chooses for you is only trustworthy if you can see what it chose
before it plays, or every odd pick looks like a bug and there is no way to tell
the difference. The reorder is hand-rolled over fixed-height rows -- twenty
lines -- rather than a dependency whose release notes are mostly Compose
version drift. Only the handle starts a drag, because a list that reorders from
anywhere cannot also scroll.

**Streaming.** `Streamer` is the seam and `YouTubeMusic` is the NewPipe
implementation behind it; the radio reaches for it when the library has nothing
left it is allowed to play. "Run out" is not "empty" -- a small library whose
every track is inside the recent window is exactly the case this is for.

It is **off by default** (`radio_stream`). With it on, running out of library
makes this app fetch pages from YouTube over the reader's own connection, and
that is a thing to be asked for rather than assumed. Off, the radio stops at
the edge of the phone, as it did before.

Jitpack is in the repository list for this, narrowed by group prefix --
`com.github.TeamNewPipe.*`, which has to be a prefix because the submodules are
published under a longer group of the same name. With just the exact group the
parent pom resolves and every artifact under it does not.

**Transport.** Play, skip, speed and a sleep timer, on the queue screen. The
lock screen has the first three and the notification has them too, but neither
is reachable with the lyrics on screen, which is where this app expects the
reader to be looking. The sleep timer PAUSES: whoever set it meant to fall
asleep, and the queue should still be there in the morning.

**R8.** Release now shrinks -- 28 MB debug becomes 17 MB -- and
`proguard-rules.pro` keeps the extractor and Rhino, which reach Java classes by
name from the site's own JavaScript. Written when the dependency landed rather
than when the release is cut, because a missing rule here is a crash that only
ever happens to somebody else.

**Still not verified on a device.** Same reason as above.

## Why the phone looked like another app (0.21)

Held up next to the desktop with gc's own settings -- `--renderer flow --roman
under --furigana --bg mesh --mesh-style veil --mesh-tint 0.4 --bg-dim 0.4
--focus 0 --glow 1 --word-glow 0.4` -- the port was wrong in four ways, and
three of them were mechanical rather than matters of taste.

**The face.** `FONT_STACK` is Outfit first, resolved against what the machine
has. A phone has none of them and resolves to Roboto, so the app was set in
the system's own UI face: it read as a settings screen. Outfit ships as one
110 KB variable file and is now in the assets, drawn at the desktop's own
weights -- **Black** for the lyric, Bold for the romanisation and the
furigana, DemiBold for the chrome. The design leans on those differences and a
single weight everywhere loses it.

Fallback is the part worth remembering: a `Typeface` built from one asset has
a font collection of exactly one font, and Android will not look outside it --
every kanji would be a tofu box. `Typeface.CustomFallbackBuilder` with
`setSystemFallback("sans-serif")` is what puts the system's fonts behind it,
and it arrived in API 29. Below that the system face is used unchanged.

**The size.** `lyric_px` is `max(19, min(46, width * 0.0255))`. A phone is
411dp wide, so that rule lands on its FLOOR and hands the smallest type the
desktop will ever draw to the smallest screen -- fourteen lines at once where
the desktop shows seven. On a compact screen the height is read as well.

**The chrome.** Which player is followed, which renderer is drawing, what each
source answered, and the links to settings and the library were four lines of
blue text stacked between the header and the first lyric. They are behind the
header's `⋯` now, where the desktop keeps them (a menu).

**The canvas did not clip.** Compose does not clip a `Canvas` for you, and a
scrolling column draws well past both ends of its box. The line above the top
one was painted over the title and the progress bar.

## The doubled romanisation

Two separate faults, both visible as a reading written twice.

**A whole second copy of the row.** `bake` -- the picture the glow and the
blurred far lines are made from -- takes the ruby height back off before
placing the romanisation, exactly as the desktop's live path does
(`ry += fm.height() * 0.10 - fm.ascent() - ruh + rfm.ascent()`). `drawBase`
did not. So the sharp text and its own glow put that row a furigana-height
apart, and what the screen showed was the romanisation twice, a dim one over a
sharp one. One term.

**A reading repeated on the wrapped row.** `setsOver` walked the line's
syllables from the beginning for EVERY row, while counting characters within
the row -- so the second row of a wrapped line was handed the first row's
readings. 見惚れているかのような恋 / するような carried みほ over both halves. The
desktop keeps one running fragment index across the rows; so does this now.

**Not fixed, and not a bug in the drawing:** Kuromoji and pykakasi disagree
about words. 二人 is ふたり on the desktop and に・にん here, and the romaji
follows the same split. That is the dictionary substitution recorded in the
timeline notes, and it is the one thing on this screen that cannot be fixed by
moving pixels.

**Also missing:** only `flow` draws the romanisation and the furigana. The
desktop draws them under `amll` too -- a reader who switches renderer on the
phone loses their readings without being told.

## Everything the settings screen was lying about (0.22)

A knob that changes nothing is worse than a missing one: it invites the reader
to believe they have tried something. Fifteen of them did nothing.

**Read by nobody, now wired:** `offset` (the words are drawn at
`position - offset` and a tap seeks to `line.start + offset`, exactly where
`track_offset` sits on the desktop), `roman` (off / instead / under -- every
document with a reading drew it under the line whatever the reader chose),
`scroll_lead` (`focus_index` has taken it since the desktop had it and nothing
passed it), `unpause_mode` and `unpause_delay`, `any_player` and `song_max`,
the five blend toggles, and the source list and its order -- the walk always
asked the shipped nine, in the shipped order, whatever the screen said.

**`any_player` deserves its own line.** Wiring it meant wiring the vetting it
switches off, and the vetting was *missing*: `looks_like_a_song` was ported and
called by nothing, so a lecture, a podcast or any YouTube video was handed to
nine lyric providers like a song.

**Named rather than shown:** motion artwork, background fade, volume bar, view
modes, review marks, uncensoring, rejoining split words, asking Genius for a
romanisation, filling untimed lines, resync, fetching ahead, NetEase grafting.
The settings are still stored, so the day one is ported the reader's choice is
already there.

**`blur` shipped at 0.0 and the desktop ships 1.0.** Most of why the column
looked flat beside the desktop's: every line equally sharp, with only the
opacity saying which was being sung. The defaults are now checked against
gui.json by a script rather than by eye; the only three that differ on purpose
are the renderer (flow, as asked), the two people lists (empty), and the Genius
token (never shipped).

## Scrolling, and why it did not

**Four gesture handlers, one pointer stream.** Taps in one `pointerInput`, pan
and pinch in a second, the fling in a third. Modifiers see the stream in order
and the first to consume a change ends it for the rest -- so the pan handler
ate every move before the fling handler could measure one. The column scrolled
under a finger and stopped dead on release; a flick did nothing. It is one
handler now, where drag, press, tap, double-tap and pinch are mutually
exclusive by construction.

**The pinch wrote a preference per frame**, and every write rebuilt every face
in the column, because the faces are keyed on the size. The scale is held in
hand while the fingers are down and written once on release.

**Lag.** A line picture is an allocation the size of the line -- at a phone's
width and the new type size, a megabyte and a half. Putting a finger on the
column takes `browse` to one, which takes every line's blur to zero at once,
and the column was baking a bitmap for every line on the way past. Below half a
level of blur the text is drawn directly, which is what the picture would have
held anyway. Measured on the emulator over six hard swipes: **janky frames
32.4% → 7.4%, 90th percentile 44ms → 32ms.** The cache budget also comes from
`ActivityManager.getMemoryClass()/8` now instead of a flat 24 MB.

## Three screens, one state

`libraryOpen`, `queueOpen` and `settingsOpen` were three booleans tested in a
fixed order, each returning early -- so "Up next", tapped from the library, set
its flag behind a library that was still true and nothing happened. One `Where`
now, and the system back button works on every screen.

## Lyrics that survive a flight

`DocCache` ports `_store`/`_cached`/`_touch`/`sweep`: the answer AND the
question (which sources were allowed, in what order, under whose roster), a
miss ageing from when it was taken (six hours) and a hit ageing from when it
was last USED (thirty days, touched on read). Checked on the emulator with
**wifi and data switched off**: the song came up with its words, from disk,
having asked nobody.

The document is stored as it ARRIVED, not as it is drawn -- shaping is what the
settings make of it, and a record that baked them in would be thrown away every
time one moved.

## The renderers, all seven

Walked through on the device: every one draws, and switching between them keeps
the position now (`view.snap` puts the column on the sung line at once instead
of easing from an offset that meant something under the old renderer).

`spotlight`, `karaoke`, `word` and `cards` draw no romanisation and no
furigana. **That is faithful** -- the desktop's `Pinned` class has no `rrows`
either -- and an earlier note in this file claiming otherwise was wrong.

## The background

It is nearly black on both, measured: (8,12,15) on the desktop against
(13,9,25) here, with gc's own settings. `mesh_style = veil` is a flat field by
definition. What makes the desktop's livelier is the **visualiser** -- `viz`
1.0, `viz_mode` bloom -- which reads Spotify's audio analysis and cannot be had
on a phone. The mesh now takes `bg_dim` over the top as `scene_layer` does, and
the header's cover is 72dp rather than 54dp. Motion artwork is still the one
piece of the plan's liveliness that is not ported.

## 2026-12-24: the desktop's big files are folders

`lyric_sources`, `lyrics_gui`, `renderers`, `stream_source`, `home_page` and `editor/ops` are each spread over a
folder now, and their front doors pass on only what the desktop itself uses. `desk.py`'s `whole(name)` answers for
every file of one: a private name is found wherever it is, and setting one (`LS._get = fake`, `RD.blit`, `L.mono`)
reaches every file that took it. Set on the front door alone it changes nothing, silently, and a dump then asks the
network or runs on the real clock. It works on the older one-file desktop too, and without `lyrics_gui.py`.

Every dump but `dump_autoplay.py`, `dump_ear.py` and `dump_lyricsfile.py` (they need the network or files of their own)
was run on the desktop before and after: the same goldens to the byte, but for `live.json`, which lists fewer requests.
Apple's page and the amll-ttml-db index are not asked again right after a failure any more.

Later that day the desktop's loose files went into folders as well (`home_data` is `music/home_data.py`, `spotify_match`
`editor/versions/spotify_match.py`, and so on; the table is in the desktop's `docs/style.md`). The dumps import them from
there, so they need a desktop checkout from after that. `split_word`, `duplicate_lines` and `delete_lines` have no caller
left on the desktop and stay there for `dump_goldens.py`, which `OpsTest` and the phone's editor are checked against.
