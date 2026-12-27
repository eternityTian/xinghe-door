#!/usr/bin/env bash
# Offline verification, no hardware or account access.
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
[[ -f .tools/daily-signing/release.p12 ]] || {
  echo "首次本机构建可运行 bash tools/init-daily-signing.sh。已有安装包请先恢复原签名。"; exit 1;
}
bash tools/build.sh --offline :door:lintRelease :doorrelay:lintRelease :door:testReleaseUnitTest :doorrelay:testReleaseUnitTest \
  :door:assembleRelease :doorrelay:assembleRelease :doorcloud:lintRelease :doorcloud:testReleaseUnitTest :doorcloud:assembleRelease
bash tools/verify-daily-signature.sh --door
(cd tools && python3 -B -m unittest discover -p 'test_*.py')
cd ../StarDoor
npm test
npm run check
npm run lint
node_modules/.bin/tsc --noEmit
npm run build
node_modules/.bin/rapp verify build/StarDoor.rpk
