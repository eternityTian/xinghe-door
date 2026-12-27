"""Inspect the actual packaged Android manifest, including SDK contributions."""
import sys
import xml.etree.ElementTree as ET


def check(condition, reason):
    if not condition:
        raise SystemExit("Manifest verification failed: " + reason)


android = "{http://schemas.android.com/apk/res/android}"
name = android + "name"
package = "com.ettiancoder.xinghe"
lite = sys.argv[1:] == ["--lite"]
root = ET.parse(sys.stdin).getroot()
app = root.find("application")
check(root.get("package") == package and app.get(name) == package + ".DoorApplication",
      "application or migration entry")
check((root.get(android + "versionCode"), root.get(android + "versionName")) ==
      (("14", "1.0.0") if lite else ("13", "0.9.1")),
      "unexpected release version")
check(app.get(android + "allowBackup") == "false" and app.get(android + "usesCleartextTraffic") == "false"
      and app.get(android + "debuggable", "false") == "false", "backup, cleartext or debugging enabled")
expected = {"android.permission." + p for p in (
    "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "INTERNET", "ACCESS_NETWORK_STATE",
    "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_CONNECTED_DEVICE", "FOREGROUND_SERVICE_DATA_SYNC",
    "POST_NOTIFICATIONS", "WAKE_LOCK", "VIBRATE", "USE_BIOMETRIC", "HIDE_OVERLAY_WINDOWS",
    "RECEIVE_BOOT_COMPLETED"
)}
expected.update({package + ".permission.BLE_RECEIVER", package + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"})
if lite:
    expected -= {"android.permission.FOREGROUND_SERVICE_DATA_SYNC", "android.permission.ACCESS_NETWORK_STATE"}
actual = {node.get(name) for node in root if node.tag.startswith("uses-permission")}
check(actual == expected, "permission change: " + str(actual ^ expected))
check(root.find("queries") is None, "unexpected package visibility")
components = {node.get(name): node for node in app if node.tag in (
    "activity", "activity-alias", "service", "provider", "receiver"
)}
launchers = [k for k, node in components.items() if any(
    item.get(name) == "android.intent.category.LAUNCHER" for item in node.findall("intent-filter/category")
)]
check(launchers == [package + ".DoorActivity"], "unexpected launcher")
public = {k: node.get(android + "permission") for k, node in components.items()
          if node.get(android + "exported") != "false"}
allowed_exports = {
    package + ".DoorActivity": None,
    "androidx.profileinstaller.ProfileInstallReceiver": "android.permission.DUMP",
}
if not lite:
    allowed_exports[package + ".DoorSyncJob"] = "android.permission.BIND_JOB_SERVICE"
check(public == allowed_exports, "unexpected exported component")
processes = {
    ".DoorService": None, ".DoorBoot": None, "relay.MainActivity": ":relay",
    "relay.PairService": ":relay", "relay.DoorRelayService": ":relay",
}
if lite:
    check({n for n in components if n.startswith(package)} ==
          {package + suffix for suffix in processes} | {package + ".DoorActivity"}, "unexpected app component")
    check(components[package + ".DoorService"].get(android + "foregroundServiceType") in ("connectedDevice","0x10"),
          "Bluetooth foreground service type")
else:
    processes["cloud.CloudService"] = ":renew"
for suffix, process in processes.items():
    node = components.get(package + suffix)
    check(node is not None and node.get(android + "exported") == "false"
          and node.get(android + "process") == process, "private component " + suffix)
print("已核验单入口、权限、内部进程、开机与任务组件、备份及明文网络限制。")
