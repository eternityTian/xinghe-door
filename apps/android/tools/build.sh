#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
if [[ $# -eq 0 ]]; then set -- :app:testDebugUnitTest :app:assembleDebug; fi
if [[ -x "$LOCKTEST_ROOT/.tools/gradle-8.13/bin/gradle" ]]; then
    exec gradle --console=plain "$@"
fi
exec ./gradlew --console=plain "$@"
