#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
source tools/env.sh
python3 -IB tools/ttlock_check.py --live || code=$?
read -r -p "检查结束，按回车退出。" _
exit "${code:-0}"
