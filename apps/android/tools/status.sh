#!/usr/bin/env bash
# Read only this debug application's explicitly sanitized local test record.
set -euo pipefail
source "$(dirname "$0")/env.sh"
adb -d exec-out run-as com.ettiancoder.locktest cat shared_prefs/probe.xml | python3 -IB -c '
import sys, xml.etree.ElementTree as ET
try:
    doc = ET.fromstring(sys.stdin.buffer.read(16000))
except ET.ParseError:
    print("尚未读到本应用的测试记录，可能是首次启动或 USB 未连接。")
else:
    rows = doc.findtext("string[@name=\"events\"]", "")
    print("\n".join(rows.splitlines()[:6]) or "暂无记录")
'
