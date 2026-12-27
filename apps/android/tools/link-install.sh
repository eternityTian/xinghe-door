#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
apk=link/build/outputs/apk/debug/link-debug.apk
target=com.ettiancoder.linktest
if [[ "$(adb -d get-state)" != device ]]; then echo "请连接并授权唯一 USB 真机"; exit 1; fi
model="$(adb -d shell getprop ro.product.model | tr -d '\r')"
if [[ "$model" != 24115RA8EC && "$model" != "Redmi Note 14 Pro+"* ]]; then
    echo "未匹配本次测试用 Redmi，请核对 USB 设备。"; exit 1
fi
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify "$apk"
adb -d install -r "$apk"
if [[ "${1:-}" == --start ]]; then
    adb -d shell run-as "$target" mkdir -p files
    adb -d shell run-as "$target" touch files/start.once
fi
adb -d shell am start -W -n "$target/.MainActivity"
adb -d shell pidof "$target"
