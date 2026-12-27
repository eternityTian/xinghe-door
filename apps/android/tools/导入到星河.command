#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
if [[ -x ../.tools/android-sdk/platform-tools/adb ]]; then
    export ANDROID_HOME="$PWD/../.tools/android-sdk"
fi
python3 -IB daily_import.py --live || code=$?
read -r -p "操作结束，按回车退出。" _
exit "${code:-0}"
