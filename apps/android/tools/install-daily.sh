#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
case "${1:-}" in
    relay) target=com.ettiancoder.xingherelay ;;
    daily) target=com.ettiancoder.xinghe ;;
    *) echo "使用 bash tools/install-daily.sh relay 或 daily" >&2; exit 2 ;;
esac
bash tools/verify-daily-signature.sh
[[ "$(adb -d get-state)" == device ]] || { echo "请连接并授权本机 USB 调试"; exit 1; }
model="$(adb -d shell getprop ro.product.model | tr -d '\r')"
if [[ "$model" != 24115RA8EC && "$model" != "Redmi Note 14 Pro+"* ]]; then
    echo "未匹配测试用 Redmi，已停止。"; exit 1
fi
adb -d install -r "$1/build/outputs/apk/release/$1-release.apk"
adb -d shell am start -W -n "$target/.MainActivity"
adb -d shell pidof "$target"
