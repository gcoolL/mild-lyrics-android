#!/bin/sh
# Builds the signed release APK and puts it in dist/ under the name the
# updater looks for (any *.apk asset on a GitHub release of
# gcoolL/mild-lyrics-android whose tag is newer than the installed version).
#
# The release key is read from ~/.config/mild-lyrics-android/signing.properties
# (or -Pmild.signing=<file>); every release must use that same key.
#
# Publishing is left to you, e.g.:
#   gh release create v1.0.0 dist/mild-lyrics-1.0.0.apk --repo gcoolL/mild-lyrics-android --notes-file notes.md
set -eu
cd "$(dirname "$0")/.."
./gradlew -q :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
[ -f "$apk" ] || { echo "no signed APK: is the signing file there?" >&2; exit 1; }
ver=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
mkdir -p ../dist
cp "$apk" "../dist/mild-lyrics-$ver.apk"
echo "../dist/mild-lyrics-$ver.apk"
