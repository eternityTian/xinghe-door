#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
python3 -IB -m unittest discover -s tools -p 'test_*.py'
bash tools/build.sh "$@" :app:testDebugUnitTest :app:assembleDebug
apk=app/build/outputs/apk/debug/app-debug.apk
bt="$ANDROID_HOME/build-tools/35.0.0"
"$bt/apksigner" verify --verbose "$apk"
"$bt/zipalign" -c -P 16 4 "$apk"
permissions="$("$bt/aapt" dump permissions "$apk")"
printf '%s\n' "$permissions"
if grep -Eq 'android.permission.(INTERNET|RECORD_AUDIO|ACCESS_FINE_LOCATION|ACCESS_COARSE_LOCATION|ACCESS_BACKGROUND_LOCATION|READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE)' <<< "$permissions"; then
    echo 'Unexpected permission in read-only build' >&2
    exit 1
fi
shasum -a 256 "$apk"
