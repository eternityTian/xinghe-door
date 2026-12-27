#!/usr/bin/env bash
set -euo pipefail
umask 077
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
dir=.tools/daily-signing
if [[ -e "$dir" ]]; then
    [[ -s "$dir/release.p12" && -s "$dir/release.pass" ]] || {
        echo "签名目录不完整，请恢复原签名备份。"; exit 1; }
    exit 0
fi
mkdir -m 700 "$dir"
openssl rand -hex 32 > "$dir/release.pass"
"$JAVA_HOME/bin/keytool" -genkeypair -alias daily -storetype PKCS12 \
  -keystore "$dir/release.p12" -storepass:file "$dir/release.pass" \
  -keyalg EC -groupname secp256r1 -validity 11000 -dname "CN=Xinghe Local Daily" -noprompt
chmod 600 "$dir/release.pass" "$dir/release.p12"
