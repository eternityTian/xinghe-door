#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
bt="$ANDROID_HOME/build-tools/35.0.0"
daily=daily/build/outputs/apk/release/daily-release.apk
relay=relay/build/outputs/apk/release/relay-release.apk
bridge=BATTERY_BRIDGE
if [[ ${1:-} == --door ]]; then
    daily=door/build/outputs/apk/release/door-release.apk
    relay=doorrelay/build/outputs/apk/release/doorrelay-release.apk
    bridge=DOOR_BRIDGE
elif [[ $# != 0 ]]; then
    exit 2
fi
# Compare against the local certificate as well as the other APK.
sigdir=.tools/daily-signing
expected="$("$JAVA_HOME/bin/keytool" -exportcert -storetype PKCS12 -keystore "$sigdir/release.p12" \
  -storepass:file "$sigdir/release.pass" -alias daily | shasum -a 256 | cut -d' ' -f1)"
packages=("$relay" "$daily")
if [[ "$bridge" == DOOR_BRIDGE ]]; then
    packages+=(doorcloud/build/outputs/apk/release/doorcloud-release.apk)
fi
for f in "${packages[@]}"; do
    "$bt/zipalign" -c -P 16 4 "$f"
    actual="$("$bt/apksigner" verify --print-certs "$f" | awk '/^Signer #1 certificate SHA-256 digest:/ {print $NF}')"
    [[ -n "$expected" && "$actual" == "$expected" ]] || { echo "APK 签名不匹配" >&2; exit 1; }
    manifest="$("$bt/aapt" dump xmltree "$f" AndroidManifest.xml)"
    grep -Eq 'android:allowBackup.*=\(type 0x12\)0x0$' <<< "$manifest"
    if grep -Eq 'android:debuggable.*0xffffffff' <<< "$manifest"; then echo "拒绝调试包" >&2; exit 1; fi
    perms="$("$bt/aapt" dump permissions "$f")"
    if grep -Eq 'android.permission.(RECORD_AUDIO|ACCESS_FINE_LOCATION|ACCESS_COARSE_LOCATION|READ_EXTERNAL_STORAGE|WRITE_EXTERNAL_STORAGE)' <<< "$perms"; then
        echo "检测到多余的敏感权限" >&2; exit 1
    fi
    if [[ "$f" == "$daily" ]]; then
        grep -Fxq 'package: com.ettiancoder.xinghe' <<< "$perms"
        grep -Fq 'android.permission.BLUETOOTH_CONNECT' <<< "$perms"
        grep -Fq "com.ettiancoder.xingherelay.permission.$bridge" <<< "$perms"
        if [[ "$bridge" == DOOR_BRIDGE ]]; then
            grep -Fq 'android.permission.POST_NOTIFICATIONS' <<< "$perms"
            grep -Fq 'android.permission.USE_BIOMETRIC' <<< "$perms"
            grep -Fq 'DoorService' <<< "$manifest"
            grep -Fq 'DoorBoot' <<< "$manifest"
            grep -Fq 'DoorSyncJob' <<< "$manifest"
            grep -Fq 'com.ettiancoder.xinghecloud.permission.RENEW' <<< "$perms"
        fi
        if grep -Fq 'android.permission.INTERNET' <<< "$perms"; then echo "蓝牙端获得网络权限" >&2; exit 1; fi
    elif [[ "$f" == "$relay" ]]; then
        grep -Fxq 'package: com.ettiancoder.xingherelay' <<< "$perms"
        grep -Fq 'android.permission.INTERNET' <<< "$perms"
        if [[ "$bridge" == DOOR_BRIDGE ]]; then
            grep -Fq 'com.ettiancoder.xingherelay.permission.DOOR_BRIDGE' <<< "$manifest"
            grep -Fq 'DoorRelayService' <<< "$manifest"
            grep -Eq 'android:protectionLevel.*=\(type 0x11\)0x2$' <<< "$manifest"
        fi
        if grep -Fq 'android.permission.BLUETOOTH' <<< "$perms"; then echo "配对端获得蓝牙权限" >&2; exit 1; fi
    else
        grep -Fxq 'package: com.ettiancoder.xinghecloud' <<< "$perms"
        grep -Fq 'android.permission.INTERNET' <<< "$perms"
        grep -Fq 'com.ettiancoder.xinghecloud.permission.RENEW' <<< "$manifest"
        grep -Fq 'CloudService' <<< "$manifest"
        grep -Eq 'android:protectionLevel.*=\(type 0x11\)0x2$' <<< "$manifest"
        if grep -Eq 'BLUETOOTH|DOOR_BRIDGE|BATTERY_BRIDGE' <<< "$perms"; then echo "同步组件权限异常" >&2; exit 1; fi
    fi
done
echo "${#packages[@]} 个 APK 均为本机独立签名，调试、备份已禁用，权限分离通过。"
