#!/usr/bin/env bash
# Only this test APK's local, non-sensitive summary. Reads never start a service.
set -euo pipefail
source "$(dirname "$0")/env.sh"
target=com.ettiancoder.linktest
adb -d exec-out run-as "$target" cat shared_prefs/link.xml | python3 -IB -c '
import sys, xml.etree.ElementTree as ET
try:
    root = ET.fromstring(sys.stdin.buffer.read(16384))
except ET.ParseError:
    sys.exit("没有读到星河接收记录，请确认已连接 USB 并运行过本机接收。")
attrs = {child.get("name"):child.get("value") for child in root}
print("最近一轮  眼镜收件", attrs.get("glasses",0), " 自检", attrs.get("checks",0))
print(root.findtext("string[@name=\"events\"]", "") or "暂无记录")
'
