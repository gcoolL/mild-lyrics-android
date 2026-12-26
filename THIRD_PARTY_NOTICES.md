# Third-party notices

Mild Lyrics for Android is licensed under the GNU Affero General Public
License, version 3 or (at your option) any later version, except for the code
ported from AMLL, which is version 3 only (see `LICENSE` and the README).
Parts of it are ports of other people's code, and the APK carries data and
libraries made by others. They are listed here with their licenses.

This file is also packed into the APK (`assets/licences/`), next to the
font's `OFL.txt`.


## Ported code

### applemusic-like-lyrics (AMLL)

<https://github.com/amll-dev/applemusic-like-lyrics>
Copyright (C) Steve-xmh and the AMLL contributors.
Licensed under the GNU Affero General Public License, version 3 only.

`core/render/.../Amll.kt`, `Emphasis.kt` and `Spring.kt`: the `amll`
renderer's per-letter emphasis and float and the solved spring it moves on,
ported through the desktop's `renderers.py`.

### spicetify-visualizer (NCS Visualizer)

<https://github.com/Konsl/spicetify-visualizer>
Copyright (c) Konsl and the spicetify-visualizer contributors.
Licensed under the MIT License (text below).

`feature/viewer/.../Ncs.kt`: the `ncs` visualiser, the dot sheet displaced by
fractal noise and held in a feathered sphere sized by loudness, ported through
the desktop's `ncs_viz.py`.

### Spicy Lyrics

<https://github.com/Spikerko/spicy-lyrics>
Copyright (C) Spikerko and the Spicy Lyrics contributors.
Licensed under the GNU Affero General Public License, version 3.

`core/render/.../Spicy.kt`: the `Spicy` renderer, ported through the
desktop's `renderers.py`.

### spr

<https://github.com/Fraktality/spr>
Copyright (c) 2023 Fractality.
Licensed under the MIT License (text below).

In `core/render/.../Spicy.kt`, the stepped spring, as Spicy Lyrics ships it.

### QQMusicDES

<https://github.com/wangqr/QQMusicDES>
Copyright (c) 2019 wangqr.
Licensed under the MIT License (text below).

`core/sources/.../QrcDes.kt`: the DES that decrypts QQ Music's QRC files.

### crypto-algorithms

<https://github.com/B-Con/crypto-algorithms>
By Brad Conte, released into the public domain.

The textbook DES that QQMusicDES is built on. No license applies; credited
at the author's request.

### Kawarp

<https://github.com/better-lyrics/kawarp>
Copyright (c) 2026 Better Lyrics.
Licensed under the MIT License (text below).

`feature/viewer/.../Kawarp.kt`: the Kawarp background (tint, Kawase blur,
simplex domain warp), ported through the desktop's `kawarp.py`.

### SongRec

<https://github.com/marin-m/SongRec>
By marin-m and contributors. Licensed under the GNU General Public License,
version 3.

In `app/.../Recognise.kt`, the Shazam signature, written after SongRec's
implementation of the format.

### Lucide

<https://lucide.dev>
Copyright (c) for portions of Lucide are held by Cole Bemis 2013-2022 as part
of Feather (MIT). All other copyright (c) for Lucide are held by Lucide
Contributors 2022. Licensed under the ISC License (text below).

In `app/.../Mild.kt`, the icon outlines.


## Bundled data

### Outfit

<https://github.com/Outfitio/Outfit-Fonts>
Copyright 2021 The Outfit Project Authors.
Licensed under the SIL Open Font License, version 1.1: the full text is in
`android/app/src/main/assets/fonts/OFL.txt`, which ships beside the font.

### pypinyin's dictionary

<https://github.com/mozillazg/python-pinyin>
Copyright (c) 2016 mozillazg, 闲耘.
Licensed under the MIT License (text below).

`core/syllables/src/main/resources/pinyin.tsv.gz`: pypinyin's readings and
phrase table, exported for the Chinese romanisation.


### MIT KEMAR HRTF measurements

<https://sound.media.mit.edu/resources/KEMAR.html>
Copyright 1994 MIT Media Laboratory. Bill Gardner and Keith Martin, "HRTF
Measurements of a KEMAR Dummy-Head Microphone", MIT Media Lab Perceptual
Computing Technical Report #280, 1994. Provided free with no restrictions on
use, provided the authors are cited.

`player/src/main/res/raw/kemar_crossfeed_48k.wav` (the desktop's
`hrtf/kemar-crossfeed-48k.wav`) is derived from two of its "normal pinna"
head-related impulse responses (azimuth 30 degrees at 0 elevation, near and far
ear): the far ear's response relative to the near one's, at half strength,
equalized and resampled to 48 kHz, for the "Spatial" headphone sound.


## Libraries in the APK

Fetched by Gradle at build time, not copied into this repository.

- **NewPipe Extractor** (<https://github.com/TeamNewPipe/NewPipeExtractor>),
  GNU General Public License, version 3, with its dependencies Rhino
  (Mozilla Public License 2.0) and TeamNewPipe's nanojson.
- **Kuromoji** (<https://github.com/atilika/kuromoji>), Apache License 2.0,
  with the mecab-ipadic dictionary; its NOTICE is reproduced below.
- **AndroidX, Jetpack Compose, Media3 and WorkManager**
  (<https://developer.android.com/jetpack>), Apache License 2.0.
- **Kotlin standard library, kotlinx.coroutines and kotlinx.serialization**
  (<https://github.com/Kotlin>), Apache License 2.0.
- **OkHttp** (<https://square.github.io/okhttp/>), Apache License 2.0.
- **ZXing** (<https://github.com/zxing/zxing>), Apache License 2.0.
- **SnakeYAML Engine** (<https://bitbucket.org/snakeyaml/snakeyaml-engine>),
  Apache License 2.0.
- **Haze** (<https://github.com/chrisbanes/haze>), Apache License 2.0.
- **Google Play services code scanner and Cast framework**, under the Android
  Software Development Kit License; not open source. They are only called
  for scanning a pairing code and for casting.

The Apache License 2.0: <https://www.apache.org/licenses/LICENSE-2.0>.

### Kuromoji NOTICE

    #### Kuromoji Japanese Morphological Analyzer

    Copyright 2010-2015 Atilika Inc. and contributors (see `CONTRIBUTORS.md`)

    This software also includes a binary and/or source version of data from
    `mecab-ipadic-2.7.0-20070801`, which can be obtained from 

    - http://atilika.com/releases/mecab-ipadic/mecab-ipadic-2.7.0-20070801.tar.gz
    - http://jaist.dl.sourceforge.net/project/mecab/mecab-ipadic/2.7.0-20070801/mecab-ipadic-2.7.0-20070801.tar.gz

    #### mecab-ipadic-2.7.0-20070801 Notice

        Nara Institute of Science and Technology (NAIST),
        the copyright holders, disclaims all warranties with regard to this
        software, including all implied warranties of merchantability and
        fitness, in no event shall NAIST be liable for
        any special, indirect or consequential damages or any damages
        whatsoever resulting from loss of use, data or profits, whether in an
        action of contract, negligence or other tortuous action, arising out
        of or in connection with the use or performance of this software.

        A large portion of the dictionary entries
        originate from ICOT Free Software.  The following conditions for ICOT
        Free Software applies to the current dictionary as well.

        Each User may also freely distribute the Program, whether in its
        original form or modified, to any third party or parties, PROVIDED
        that the provisions of Section 3 ("NO WARRANTY") will ALWAYS appear
        on, or be attached to, the Program, which is distributed substantially
        in the same form as set out herein and that such intended
        distribution, if actually made, will neither violate or otherwise
        contravene any of the laws and regulations of the countries having
        jurisdiction over the User or the intended distribution itself.

        NO WARRANTY

        The program was produced on an experimental basis in the course of the
        research and development conducted during the project and is provided
        to users as so produced on an experimental basis.  Accordingly, the
        program is provided without any warranty whatsoever, whether express,
        implied, statutory or otherwise.  The term "warranty" used herein
        includes, but is not limited to, any warranty of the quality,
        performance, merchantability and fitness for a particular purpose of
        the program and the nonexistence of any infringement or violation of
        any right of any third party.

        Each user of the program will agree and understand, and be deemed to
        have agreed and understood, that there is no warranty whatsoever for
        the program and, accordingly, the entire risk arising from or
        otherwise connected with the program is assumed by the user.

        Therefore, neither ICOT, the copyright holder, or any other
        organization that participated in or was otherwise related to the
        development of the program and their respective officials, directors,
        officers and other employees shall be held liable for any and all
        damages, including, without limitation, general, special, incidental
        and consequential damages, arising out of or otherwise in connection
        with the use or inability to use the program or any product, material
        or result produced or otherwise obtained by using the program,
        regardless of whether they have been advised of, or otherwise had
        knowledge of, the possibility of such damages at any time during the
        project or thereafter.  Each user will be deemed to have agreed to the
        foregoing by his or her commencement of use of the program.  The term
        "use" as used herein includes, but is not limited to, the use,
        modification, copying and distribution of the program and the
        production of secondary products from the program.

        In the case where the program, whether in its original form or
        modified, was distributed or delivered to or received by a user from
        any person, organization or entity other than ICOT, unless it makes or
        grants independently of ICOT any specific warranty to the user in
        writing, such person, organization or entity, will also be exempted
        from and not be held liable to the user for any such damages as noted
        above as far as the program is concerned.


## MIT License

Applies to spr, QQMusicDES, Kawarp, spicetify-visualizer and pypinyin, each under its own copyright line above.

    Permission is hereby granted, free of charge, to any person obtaining a copy
    of this software and associated documentation files (the "Software"), to deal
    in the Software without restriction, including without limitation the rights
    to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
    copies of the Software, and to permit persons to whom the Software is
    furnished to do so, subject to the following conditions:

    The above copyright notice and this permission notice shall be included in all
    copies or substantial portions of the Software.

    THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
    IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
    FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
    AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
    LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
    OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
    SOFTWARE.


## ISC License

Permission to use, copy, modify, and/or distribute this software for any
purpose with or without fee is hereby granted, provided that the above
copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY
SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION
OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR IN
CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
