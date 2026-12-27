#!/usr/bin/env bash
# Offline build only. Does not talk to a phone, a lock or a cloud account.
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
bash tools/build.sh --offline :doorall:testReleaseUnitTest :doorall:lintRelease :doorall:assembleRelease
bt="$ANDROID_HOME/build-tools/35.0.0"
apk=doorall/build/outputs/apk/release/doorall-release.apk
"$bt/zipalign" -c -P 16 4 "$apk"
cert_digest() {
    "$bt/apksigner" verify --print-certs "$1" | awk '/^Signer #1 certificate SHA-256 digest:/ {print $NF}'
}
signer="$(cert_digest "$apk")"
[[ "$signer" =~ ^[0-9a-f]{64}$ ]] || { echo "APK 签名验证失败" >&2; exit 1; }
# Compare the public certificates when upgrading an existing 3-APK workspace.
legacy=door/build/outputs/apk/release/door-release.apk
if [[ -f "$legacy" ]]; then
    [[ "$signer" == "$(cert_digest "$legacy")" ]] || { echo "与旧主应用 APK 签名不一致" >&2; exit 1; }
    echo "已核对旧版主应用 APK，签名一致。"
else
    echo "未找到旧主应用 APK。已验证新 APK 签名，未比较升级签名。" >&2
fi

apkanalyzer manifest print "$apk" | python3 -B tools/check-doorall-manifest.py
echo "星河助手单应用版验证通过。输出文件 $apk"
