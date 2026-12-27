#!/usr/bin/env bash
# Offline verification. Does not connect to the phone, cloud or Bluetooth.
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
bash tools/verify.sh --offline
bash tools/build.sh --offline :link:testDebugUnitTest :link:assembleDebug
bt="$ANDROID_HOME/build-tools/35.0.0"
app=app/build/outputs/apk/debug/app-debug.apk
relay=link/build/outputs/apk/debug/link-debug.apk
signer() {
    "$bt/apksigner" verify --print-certs "$1" | grep '^Signer #1 certificate SHA-256 digest:'
}
test "$(signer "$app")" = "$(signer "$relay")"
relay_perms="$("$bt/aapt" dump permissions "$relay")"
grep -Fq 'android.permission.INTERNET' <<< "$relay_perms"
if grep -Eq 'android.permission.(BLUETOOTH|RECORD_AUDIO|ACCESS_FINE_LOCATION|ACCESS_COARSE_LOCATION)' <<< "$relay_perms"; then
    echo "Unexpected Bluetooth, microphone or location permission in relay" >&2
    exit 1
fi
echo "Android packages have matching signers and separate permissions."
cd ../../examples/LinkTest
npm test
npm run check
npm run lint
