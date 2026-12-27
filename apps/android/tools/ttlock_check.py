"""国区通通锁限期电子钥匙自检。默认离线，只有 --live 才访问生产服务。"""

import getpass
import hashlib
import hmac
import http.client
import json
import os
import re
import select
import shutil
import socket
import ssl
import subprocess
import sys
import time
import warnings
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import urlencode


TOKEN = "/oauth2/token"
LIST = "/v3/key/list"
MAX_RESPONSE = 4 * 1024 * 1024
MAX_PAGES = 100
PAGE_SIZE = 50
ALIAS_FILE = Path(__file__).resolve().parents[1] / ".tools" / "lock-alias"
CN = timezone(timedelta(hours=8))
USAGE = """用法  python3 -I ttlock_check.py --live [--send]
默认只显示帮助。--live 登录通通锁中国站并只读检查限期电子钥匙。
--send 通过 USB 调试把本次测试所需的钥匙数据交给手机，需另行确认。
请在可信终端手动输入，勿在命令行附带任何账号、密码或密钥。"""


class CheckError(Exception):
    """只允许静态说明和经过白名单校验的内容进入终端。"""


def now_ms():
    return time.time_ns() // 1_000_000


def number(value):
    if type(value) is int or (isinstance(value, str) and re.fullmatch(r"-?[0-9]{1,19}", value)):
        return int(value)
    raise CheckError("返回数值缺失或格式异常，请在通通锁 App 核对钥匙信息。")


def text_field(value):
    if not isinstance(value, str) or not value.strip() or value != value.strip():
        raise CheckError("返回的必要字段为空或格式异常，已停止。")
    return value


ERRORS = {
    10000: "请确认国区应用已审核通过并核对 clientId。",
    10001: "请核对同一国区应用的 clientId 和 clientSecret。",
    10003: "缺少访问令牌，请重新检查。",
    10004: "令牌已失效或未授权，请核对授权状态。",
    10007: "请核对收到钥匙的通通锁 App 登录账号和密码，手机号请核对区号。",
    30006: "接口调用次数超限，请检查开放平台额度。",
    30007: "本月调用次数超限，请检查开放平台额度。",
    30008: "请确认通通锁账号与应用均属于中国站。",
    80000: "请同步电脑时间。",
    -2018: "当前账号没有权限，请确认钥匙授权。",
}


def post(path, fields):
    # 只允许两个固定路径。直接 TLS 连接，不使用代理、不跟随跳转、不记录 TLS 密钥。
    if path not in (TOKEN, LIST):
        raise CheckError("禁止访问非检查接口。")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.load_default_certs()
    conn = http.client.HTTPSConnection("cnapi.ttlock.com", timeout=12, context=context)
    try:
        conn.request("POST", path, body=urlencode(fields).encode("ascii"),
                     headers={"Content-Type": "application/x-www-form-urlencoded"})
        response = conn.getresponse()
        raw = response.read(MAX_RESPONSE + 1)
        if len(raw) > MAX_RESPONSE:
            raise CheckError("返回内容过大，已停止。")
        data = json.loads(raw)
    except (OSError, http.client.HTTPException):
        raise CheckError("连接通通锁中国站失败，请检查网络、系统时间及证书。") from None
    except ValueError:
        raise CheckError("通通锁返回内容无法解析，请检查站点及网络。") from None
    finally:
        conn.close()
    if not isinstance(data, dict):
        raise CheckError("接口返回格式异常。")
    code = number(data.get("errcode", 0))
    if code in ERRORS:
        raise CheckError(f"通通锁错误 {code}。{ERRORS[code]}")
    if code or "error" in data or response.status != 200:
        raise CheckError("接口请求失败或返回未收录的错误，详情已隐藏。")
    return data


def hidden(prompt):
    # 禁止 getpass 在系统不能关闭回显时回退到普通输入。
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        return getpass.getpass(prompt)


def target_alias():
    try:
        default = ALIAS_FILE.read_text(encoding="utf-8").strip()
    except FileNotFoundError:
        default = ""
    except (OSError, UnicodeError):
        raise CheckError("无法读取本机默认别名，请检查 .tools/lock-alias。") from None
    hint = "（回车使用本机默认值）" if default else ""
    alias = hidden(f"目标门锁的准确别名{hint} > ").strip() or default
    if not alias or len(alias.splitlines()) != 1:
        raise CheckError("请填写一个完整的锁别名，未登录。")
    return alias


def login():
    client_id = hidden("国区应用 clientId > ").strip()
    secret = hidden("同一应用的 clientSecret > ").strip()
    username = hidden("收到钥匙的通通锁 App 账号（手机号含区号，如 +86）> ").strip()
    password = hidden("通通锁 App 登录密码（原文，非门锁密码）> ")
    if not all((client_id, secret, username, password)):
        raise CheckError("必填项为空，未登录。")
    # 国区 OAuth2 密码模式要求对原文的 UTF-8 字节取 32 位小写 MD5。
    data = post(TOKEN, {"clientId": client_id, "clientSecret": secret,
                        "username": username, "password": hashlib.md5(password.encode()).hexdigest()})
    return client_id, text_field(data.get("access_token"))


def find_key(alias, client_id, token):
    """云端别名查询是模糊匹配。核对分页完整性，在所有页中只接受唯一精确匹配。"""
    match = None
    expected = None
    for page in range(1, MAX_PAGES + 1):
        result = post(LIST, {"clientId": client_id, "accessToken": token,
                             "lockAlias": alias, "pageNo": page, "pageSize": PAGE_SIZE,
                             "date": now_ms()})
        items = result.get("list")
        pages, total = number(result.get("pages")), number(result.get("total"))
        size = number(result.get("pageSize"))
        if expected is None:
            expected = (pages, total, size)
        if (not isinstance(items, list) or number(result.get("pageNo")) != page
                or not 0 < size <= 1000 or total < 0 or pages > MAX_PAGES
                or (pages, total, size) != expected
                or (pages != (total + size - 1) // size and not (total == 0 and pages == 1))
                or len(items) != min(size, total - (page - 1) * size)):
            raise CheckError("分页数据不完整、已变化或超出检查范围，无法确认目标唯一。")
        for item in items:
            if not isinstance(item, dict):
                raise CheckError("钥匙列表格式异常，无法确认目标唯一。")
            if item.get("lockAlias") == alias:
                if match is not None:
                    raise CheckError("存在多把同名钥匙，无法唯一确认目标，请先在 App 核对。")
                match = item
        if page >= pages:
            break
    if match is None:
        raise CheckError("没有同名钥匙。请核对别名、收钥匙的 App 账号、中国站及授权。")
    return match


def validate(key, now):
    status = number(key.get("keyStatus"))
    if status != 110401:
        reason = {110402: "待接收", 110405: "已冻结", 110408: "已删除", 110410: "已重置"}
        raise CheckError("钥匙" + reason.get(status, "状态未收录") + "，请先在 App 核对。")
    start, end = number(key.get("startDate")), number(key.get("endDate"))
    if not 0 < start < end <= 253402271999999:
        raise CheckError("无法确认限期钥匙的起止时间。此工具仅支持明确起止时间的钥匙。")
    if now < start:
        raise CheckError("钥匙尚未生效，请核对授权时间和电脑时钟。")
    if now >= end:
        raise CheckError("钥匙已到期，请联系发钥匙方核对。")
    mac = key.get("lockMac")
    if not isinstance(mac, str) or not re.fullmatch(r"(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}", mac):
        raise CheckError("缺少有效的锁蓝牙地址，无法继续。")
    if mac.upper() in ("00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF"):
        raise CheckError("锁蓝牙地址无效。")
    return {"lockData": text_field(key.get("lockData")), "startDate": start, "endDate": end,
            "keyStatus": "110401", "issuedAt": now}


def report(key, checked):
    start, end = (datetime.fromtimestamp(checked[x] / 1000, CN)
                  for x in ("startDate", "endDate"))
    role = {"0": "未标记管理授权", "1": "有管理授权"}.get(str(key.get("keyRight")), "管理授权未知")
    print(f"唯一匹配，钥匙状态正常，{role}，蓝牙字段齐全。")
    print(f"有效期（北京时间） {start:%Y-%m-%d %H:%M:%S} 至 {end:%Y-%m-%d %H:%M:%S}")
    print("仅完成云端检查，尚未验证蓝牙通信。")


def adb(*args):
    home = os.getenv("ANDROID_HOME")
    binary = os.path.join(home, "platform-tools", "adb") if home else None
    if not binary or not os.access(binary, os.X_OK):
        binary = shutil.which("adb")
    if not binary:
        raise CheckError("找不到 adb，请设置 ANDROID_HOME 或将 platform-tools 加入 PATH。")
    # 不继承远程 adb 服务器配置和调试日志设置。
    env = {k: v for k, v in os.environ.items()
           if not k.startswith(("ADB_", "ANDROID_ADB_")) and k != "ANDROID_SERIAL"}
    try:
        proc = subprocess.run([binary, *args], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, env=env, timeout=8, check=True)
        return proc.stdout.strip()
    except (OSError, subprocess.SubprocessError):
        raise CheckError("USB 调试失败，请核对手机授权、调试包和接收页面。") from None


def usb_device():
    rows = adb("devices", "-l").splitlines()
    if len(rows) != 2 or rows[0].strip() != b"List of devices attached":
        raise CheckError("请仅连接一台已授权 USB 调试的真机，并断开模拟器和无线调试。")
    fields = rows[1].split()
    if (len(fields) < 2 or fields[1] != b"device"
            or not re.fullmatch(rb"[A-Za-z0-9][A-Za-z0-9_.-]*", fields[0])
            or fields[0].startswith(b"emulator-")):
        raise CheckError("未确认唯一已授权的 USB 真机，请在手机上核对调试授权。")
    # adb 使用 libusb 时可省略 usb: 字段。-d 只能选择 USB 设备，序列号也必须匹配。
    if not any(field.startswith(b"usb:") and len(field) > 4 for field in fields[2:]):
        if adb("-d", "get-serialno") != fields[0]:
            raise CheckError("未能验证 USB 设备身份，请关闭无线调试并重新插入数据线。")
    return fields[0].decode("ascii")


def check_timeout(checked_at, since):
    if time.monotonic() - since >= 90 or not 0 <= now_ms() - checked_at < 90_000:
        raise CheckError("检查结果已超时或时钟已更改，请重新检查。")


def send(key, checked_at, since):
    device = usb_device()
    print("请先在手机手点「接收钥匙」，按回车发送。输入其他内容取消，检查后 90 秒内有效。",
          flush=True)
    remaining = 90 - (time.monotonic() - since)
    if remaining <= 0 or not select.select([sys.stdin], [], [], remaining)[0]:
        raise CheckError("等待确认已超时，未发送。")
    if sys.stdin.readline(2) != "\n":
        raise CheckError("已取消，未发送。")
    check_timeout(checked_at, since)
    if usb_device() != device:
        raise CheckError("USB 设备发生变化，未发送。")
    target = ("-s", device)
    nonce = adb(*target, "exec-out", "run-as", "com.ettiancoder.locktest", "cat", "files/transfer.id")
    if not re.fullmatch(rb"[0-9a-f]{64}", nonce):
        raise CheckError("未取得一次性握手码，请确认已在手机上点「接收钥匙」。")
    raw_port = adb(*target, "forward", "tcp:0", "localabstract:xinghe.locktest.v1")
    if not re.fullmatch(rb"[1-9][0-9]{0,4}", raw_port) or int(raw_port) > 65535:
        raise CheckError("USB 转发端口无效，未发送。")
    port = int(raw_port)
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=5) as conn:
            with conn.makefile("rb") as reader:
                if not hmac.compare_digest(reader.readline(65), nonce + b"\n"):
                    raise CheckError("手机握手校验失败，未发送。")
                check_timeout(checked_at, since)
                payload = validate(key, now_ms())
                line = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode() + b"\n"
                if len(line) > 65536:
                    raise CheckError("钥匙数据过大，未发送。")
                conn.sendall(line)
                if reader.readline(3) != b"OK\n":
                    raise CheckError("未收到成功回执，请核对手机状态。不会自动重试。")
    except OSError:
        raise CheckError("USB 通道异常，请核对手机状态。不会自动重试。") from None
    finally:
        try:
            adb(*target, "forward", "--remove", f"tcp:{port}")
        except CheckError:
            print("未能确认临时转发已关闭，请停止手机接收并断开 USB。", file=sys.stderr)
    print("手机已确认接收。测试钥匙仅在手机内存中保留最多 5 分钟。")


def main(args):
    if not args or args in (["-h"], ["--help"]):
        print(USAGE)
        return 0
    if sorted(args) not in (["--live"], ["--live", "--send"]):
        print(USAGE, file=sys.stderr)
        return 2
    try:
        if not all(stream.isatty() for stream in (sys.stdin, sys.stdout, sys.stderr)):
            raise CheckError("请直接在可信交互终端运行，禁用管道、重定向和日志录制。")
        print("将访问通通锁中国站，只获取令牌和名下钥匙列表。以下输入不回显。")
        alias = target_alias()
        key = find_key(alias, *login())
        checked_at, since = now_ms(), time.monotonic()
        report(key, validate(key, checked_at))
        if "--send" in args:
            send(key, checked_at, since)
        return 0
    except CheckError as error:
        print(str(error), file=sys.stderr)
    except (KeyboardInterrupt, EOFError, getpass.GetPassWarning):
        print("操作已中止，请检查终端是否支持隐藏输入。", file=sys.stderr)
    except Exception:
        # 网络库、系统或解析异常可能含原始数据，不直接打印异常或堆栈。
        print("检查异常，详细内容已隐藏。请核对终端与运行环境。", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
