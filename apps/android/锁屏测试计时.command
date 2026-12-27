#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
bash tools/watch.sh || code=$?
read -r -p "计时结束，按回车退出。" _
exit "${code:-0}"
