#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
source tools/env.sh
python3 -IB tools/ttlock_check.py --live --send || code=$?
read -r -p "操作结束，按回车退出。" _
exit "${code:-0}"
