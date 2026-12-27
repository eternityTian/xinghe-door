#!/usr/bin/env bash
# Monitor a single user-started simulation. Stay idle while the phone counts down.
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$LOCKTEST_ROOT"
initial="$(bash tools/status.sh)"
echo "请在手机选择 30 秒，再点「模拟锁屏测试」。看到倒计时就锁屏。"
for n in {1..45}; do
    rows="$(bash tools/status.sh)"
    if [[ "$rows" != "$initial" && "${rows%%$'\n'*}" == *'本地模拟 · 30 秒后执行'* ]]; then
        echo "模拟已启动。保持手机锁屏，35 秒后将核对记录。"
        sleep 35
        after="$(bash tools/status.sh)"
        if [[ "$after" == "$rows" ]]; then
            echo "到时仍未收到回执。请解锁后再核对最近记录。"
        else
            echo "现在可以解锁手机。"
        fi
        printf '%s\n' "$after" | head -4
        exit 0
    fi
    sleep 2
done
echo "没有发现新的 30 秒模拟，请检查 USB 和调试授权。"
exit 1
