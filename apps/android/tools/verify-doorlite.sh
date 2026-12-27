#!/usr/bin/env bash
# No attached device or live account needed.
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
bash tools/build.sh --offline :doorlite:testReleaseUnitTest :doorlite:lintRelease :doorlite:assembleRelease
bt="$ANDROID_HOME/build-tools/35.0.0"
apk=doorlite/build/outputs/apk/release/doorlite-release.apk
"$bt/zipalign" -c -P 16 4 "$apk"
cert_digest() {
    "$bt/apksigner" verify --print-certs "$1" | awk '/^Signer #1 certificate SHA-256 digest:/ {print $NF}'
}
signer="$(cert_digest "$apk")"
[[ "$signer" =~ ^[0-9a-f]{64}$ ]] || { echo "APK 签名无效" >&2; exit 1; }
legacy=doorall/build/outputs/apk/release/doorall-release.apk
if [[ -f "$legacy" ]]; then
    [[ "$signer" == "$(cert_digest "$legacy")" ]] || { echo "原助手签名不一致" >&2; exit 1; }
    echo "已确认与一体版签名一致。"
fi
apkanalyzer manifest print "$apk" | python3 -B tools/check-doorall-manifest.py --lite
python3 -B - "$apk" <<'PY'
from zipfile import ZipFile
import re,sys
with ZipFile(sys.argv[1]) as apk:
    dex = [apk.read(n) for n in apk.namelist() if re.fullmatch(r'classes\d*\.dex',n)]
    assert dex
    for name in ('xinghecloud/', 'xinghe/KeyVault;', 'xinghe/DoorLogin;', 'xinghe/DoorSync',
                 'xinghe/UsbImport;', 'cnapi.ttlock.com'):
        if any(name.encode() in data for data in dex): raise SystemExit('含旧凭据或云端模块 ' + name)
print("已检查 APK 不含旧钥匙库、USB 导入、通通锁云端登录和续期模块。")
PY
echo "星河助手轻量版验证通过。输出文件 $apk"
