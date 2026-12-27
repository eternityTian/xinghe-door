#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
case "${1:-}" in
    doorrelay) target=com.ettiancoder.xingherelay; launcher=.MainActivity ;;
    door) target=com.ettiancoder.xinghe; launcher=.DoorActivity ;;
    doorcloud) target=com.ettiancoder.xinghecloud; launcher=.CloudActivity ;;
    *) echo "使用 bash tools/install-door.sh doorcloud、doorrelay 或 door" >&2; exit 2 ;;
esac
bash tools/verify-daily-signature.sh --door
[[ "$(adb -d get-state)" == device ]] || { echo "请连接并授权本机 USB 调试"; exit 1; }
model="$(adb -d shell getprop ro.product.model | tr -d '\r')"
if [[ "$model" != 24115RA8EC && "$model" != "Redmi Note 14 Pro+"* ]]; then
    echo "未匹配测试用 Redmi，已停止。"; exit 1
fi
adb -d install -r "$1/build/outputs/apk/release/$1-release.apk"
adb -d shell am start -W -n "$target/$launcher"
adb -d shell pidof "$target"
