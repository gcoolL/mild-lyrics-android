#!/bin/bash
# Run the on-device tests, granting notification access first.
#
# Installing the app clears the grant, and without it MediaSessionManager
# refuses with "Missing permission to control media" rather than returning
# nothing -- so the grant has to be re-applied on every run, after the install.
set -u
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}"
export ANDROID_SDK_ROOT="$HOME/Android/Sdk" ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

LISTENER=com.mildlyrics/lyrics.media.MildNotificationListener

# Install first, then grant, then run without reinstalling.
./gradlew -q :app:installDebug :app:installDebugAndroidTest || exit 1
# `settings put` only writes the string; the system does not rebind on it and
# MediaSessionManager still refuses. `cmd notification allow_listener` is the
# one that actually enables and binds the service.
adb shell cmd notification allow_listener "$LISTENER" >/dev/null
echo "enabled: $(adb shell dumpsys notification | grep -A1 'All notification listeners' | tail -1 | tr -d ' \r')"

CLASS="${1:-}"
ARGS=""
[ -n "$CLASS" ] && ARGS="-e class $CLASS"
adb shell am instrument -w $ARGS \
  com.mildlyrics.test/androidx.test.runner.AndroidJUnitRunner 2>&1
