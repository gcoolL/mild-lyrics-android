# Mild Lyrics for Android

Synced lyrics for whatever your phone is playing, and a music player of its
own. The Android app of [Mild Lyrics](https://github.com/gcoolL/mild-lyrics):
the same lyric styles, sources and settings as the PC app, and the two hand
playback to each other.

## Installing

Download the APK from the
[latest release](https://github.com/gcoolL/mild-lyrics-android/releases/latest)
and open it on your phone. Android asks once to allow installing apps from
the browser or file manager you opened it with. It needs Android 8.0 or newer.

Mild Lyrics updates itself from those releases: it looks for a new one when
it opens and asks before installing. Settings ▸ Updates can turn this off,
install updates without asking, or check right away.

### If Android blocks the install

Some phones stop the install with **"App blocked to protect your device"**.
That's Google Play Protect. It blocks any app downloaded from a browser,
messaging app or file manager if the app can read notifications. Mild Lyrics
needs that access because it's how Android shows an app what other players
(Spotify, YouTube and the rest) are playing. To install it anyway:

1. Open the Play Store, tap your profile picture, then **Play Protect ▸ ⚙**,
   and turn off **Scan apps with Play Protect**.
2. Install the APK.
3. Turn **Scan apps with Play Protect** back on.

Or, from a computer with USB debugging on: `adb install mild-lyrics-1.0.1.apk`.

On Android 13 and newer, the app may then not be allowed notification access
("Restricted setting"). Open **Settings ▸ Apps ▸ Mild Lyrics**, tap **⋮** in
the corner, choose **Allow restricted settings**, and grant the access again.

## What it does

- Lyrics from [Spicy Lyrics](https://github.com/Spikerko/spicy-lyrics),
  [Apple Music](https://music.apple.com) (through [lrc.red](https://lrc.red)),
  [AMLL TTML DB](https://github.com/amll-dev/amll-ttml-db),
  [Unison](https://unison.betterlyrics.org),
  [NetEase Cloud Music](https://music.163.com),
  [Kugou](https://www.kugou.com), [QQ Music](https://y.qq.com),
  [Kuwo](https://www.kuwo.cn), [lrc.red](https://lrc.red)'s model syncs,
  [LRCLIB](https://lrclib.net) and [Genius](https://genius.com), word by word
  where they have it
- Follows Spotify and any other app that plays music, or plays songs itself:
  your own files, or streamed, with a queue and autoplay
- Playlists of your own, and smart playlists that fill themselves from rules:
  plays, skips, likes, artist, kind of lyrics
- Songs downloaded to `Music/Mild Lyrics` with their names, covers and lyrics,
  and an offline mode that keeps to what is on the phone
- Opens pasted or shared links from Spotify, YouTube, Apple Music, SoundCloud,
  TIDAL, Deezer, Qobuz, Bandcamp and song.link
- An equaliser with presets, bass, clarity, stereo width and headphone sound,
  for songs it plays itself
- Plays on DLNA and Sonos speakers, and on Chromecasts
- For your own music files: edit a file's title, artist, album and cover, and
  find songs that are there twice
- Romanisation for Japanese, Chinese, Korean, Cyrillic and Greek, and
  furigana
- The PC app's lyric styles, album-colour backgrounds and visualiser
- Song credits from Apple Music, else [MusicBrainz](https://musicbrainz.org);
  internet radio from [Radio Browser](https://www.radio-browser.info)
- Mild Connect: pair with the PC app and move playback between them
- Listen along with friends
- Floating mini player, and lyrics over other apps (also YouTube's captions)
- A lyric editor: time words by tapping along or on the song's waveform. It
  opens and saves TTML, LRC, Enhanced LRC, ASS, KRC, QRC, YRC, LYS and SRT
- Runs on Android TV, worked with the remote (by
  [0xEEF](https://github.com/0xEEF)). A box that doesn't say it is a TV has a
  switch: Settings ▸ Look ▸ TV mode
- Last.fm scrobbling, a home-screen widget and a quick settings tile
- Recognises a song by its sound when a player gives no name

Mild Lyrics is unofficial: it is not made or endorsed by Spicy Lyrics, and uses
the [Spicy Lyrics API](https://developers.spicylyrics.org) under its
[terms](https://developers.spicylyrics.org/terms). So its syncs are shown and
never saved, edited or exported, and nothing from it is kept more than 30 days
after it was fetched.

## Permissions

Each is asked for when the part of the app that needs it is first used.

- **Notification access**: to see what other apps are playing
- **Music and audio**: to play songs stored on the phone
- **Storage**, on Android 9 and older: to save downloads and change a file's
  details
- **Microphone**: recognising a song by sound, and the visualiser for
  other apps' music
- **Display over other apps**: the mini player and lyrics over other apps
- **Install unknown apps**: the updater
- **Notifications**: the player's lock-screen controls, and how downloads are
  doing

## Privacy

No accounts, no ads, no analytics. Nothing is looked up before you agree to
which lyric sources get what you play. What Mild Lyrics' own server sees and
keeps, and which services the app talks to, is in
[PRIVACY.md](https://github.com/gcoolL/mild-lyrics/blob/main/PRIVACY.md), one
page for the PC and the phone.

## Building

You need JDK 21 and the Android SDK (platform 36). Then, in `android/`:

    ./gradlew :app:assembleRelease

The release build is signed with the key named in
`~/.config/mild-lyrics-android/signing.properties` (or the file given with
`-Pmild.signing=<file>`):

    storeFile=/path/to/release.jks
    storePassword=…
    keyAlias=…
    keyPassword=…

Without that file the APK comes out unsigned. Builds signed with another key
can't update an installed copy, and the updater refuses them.
`tools/release.sh` builds the APK under the name a release needs.

`./gradlew test` runs the tests. Many of them compare against fixtures
dumped from the PC app (`tools/dump_goldens.py`). Those hold real lyrics and
are not in this repository, so those tests are skipped without them.

## License

Copyright (C) 2026 gc

Mild Lyrics for Android is free software: you can redistribute it and/or
modify it under the terms of the GNU Affero General Public License as
published by the Free Software Foundation, either version 3 of the License,
or (at your option) any later version. The full text is in `LICENSE`.

The exception is the code ported from applemusic-like-lyrics (AMLL): the
`amll` renderer's per-letter emphasis and float, and the spring it moves on.
AMLL is AGPL-3.0-only, so those parts stay version 3 only, and so does the
app as a whole for as long as it carries them. The `Spicy` renderer is a port
of Spicy Lyrics, also AGPL-3.0. What else it borrows or bundles, and from
whom, is in `THIRD_PARTY_NOTICES.md`; the app shows both under
Settings ▸ About.
