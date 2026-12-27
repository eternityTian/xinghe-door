"""星河日常版导入。默认不连接云端或设备。仅供本人在可信 Mac 终端手动操作。"""
import base64
import ctypes
import getpass
import hashlib
import hmac
import json
from pathlib import Path
import re
import secrets
import signal
import socket
import sys
import time

# -I excludes the working directory. Only load the sibling read-only client.
sys.path.insert(0, str(Path(__file__).resolve().parent))
import ttlock_check as tt


def build_payload(key, now, checked_at, cached, hours):
    checked = tt.validate(key, now)
    if (hours not in (24, 168) or type(cached) is not bool or
            not checked["startDate"] <= checked_at <= now < checked_at + 90_000):
        raise tt.CheckError("导入时限异常，请重新检查。")
    if tt.number(key.get("userType")) != 110302 or tt.number(key.get("keyRight")) != 1:
        raise tt.CheckError("未确认当前为授权管理员，请在通通锁 App 核对。")
    if (tt.number(key.get("keyType", 0)) == 4 or
            any(name in key for name in ("weekDays", "startDay", "endDay"))):
        raise tt.CheckError("本工具仅支持普通限期钥匙，不支持循环授权。")
    lock_id, key_id = (tt.number(key.get(field)) for field in ("lockId", "keyId"))
    if not all(0 < v <= 2_147_483_647 for v in (lock_id, key_id)):
        raise tt.CheckError("无法确认锁或钥匙的唯一编号，请重新核对。")
    fields = {"site": "cn", "kind": "period", "status": 110401, "type": 110302, "right": 1,
              "lockId": lock_id, "keyId": key_id, "mac": key["lockMac"].upper(),
              "start": checked["startDate"], "end": checked["endDate"], "issued": checked_at,
              "hours": hours, "cached": cached}
    if cached:
        fields["lockData"] = checked["lockData"]
    return fields


def mac(key, text):
    return hmac.digest(key, text.encode("ascii"), "sha256")


def session(code, client, phone, cached, hours):
    mode = "key" if cached else "mac"
    salt = f"XH1|{client}|{phone}|{mode}|{hours}".encode("ascii")
    master = hashlib.pbkdf2_hmac("sha256", code.encode("ascii"), salt, 150_000)
    return mac(master, "auth"), mac(master, "enc")


def seal(data, key, iv):
    """Mac CommonCrypto kCCEncrypt / AES-256-CBC / PKCS7. Caller authenticates IV and ciphertext."""
    if len(data) > 69_000 or len(key) != 32 or len(iv) != 16:
        raise tt.CheckError("数据长度异常，未传输。")
    crypt = ctypes.CDLL("/usr/lib/libSystem.B.dylib").CCCrypt
    uint, size, buf = ctypes.c_uint32, ctypes.c_size_t, ctypes.c_void_p
    crypt.argtypes = (uint, uint, uint, buf, size, buf, buf, size, buf, size, ctypes.POINTER(size))
    crypt.restype = ctypes.c_int32
    target, used = ctypes.create_string_buffer(len(data) + 16), size()
    if crypt(0, 0, 1, key, len(key), iv, data, len(data), target, len(target), ctypes.byref(used)):
        raise tt.CheckError("本机无法加密，已停止。")
    return base64.b64encode(iv + target.raw[:used.value]).decode("ascii")


def exchange(conn, key, checked_at, since, code, cached, hours):
    client = secrets.token_hex(16)
    conn.sendall(f"HELLO {client}\n".encode("ascii"))
    with conn.makefile("rb") as reader:
        response = re.fullmatch(rb"CHALLENGE ([a-f0-9]{32}) ([a-f0-9]{64})\n", reader.readline(109))
        if response is None:
            raise tt.CheckError("手机握手失败，请确认正在接收且使用 USB 调试。")
        auth, enc = session(code, client, response[1].decode(), cached, hours)
        if not hmac.compare_digest(mac(auth, "server").hex().encode(), response[2]):
            raise tt.CheckError("手机身份核验失败。请核对一次性口令、模式和期限。未发送数据。")
        tt.check_timeout(checked_at, since)
        fields = build_payload(key, tt.now_ms(), checked_at, cached, hours)
        raw = json.dumps(fields, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        box = seal(raw, enc, secrets.token_bytes(16))
        signature = mac(auth, "client:" + box).hex()
        conn.sendall(f"SEND {box} {signature}\n".encode("ascii"))
        expected = ("OK " + mac(auth, "ok:" + box).hex() + "\n").encode("ascii")
        if not hmac.compare_digest(reader.readline(69), expected):
            raise tt.CheckError("未确认导入，请在手机上核对结果。不会自动重试。")


def send(device, key, checked_at, since, code, cached, hours):
    tt.check_timeout(checked_at, since)
    if tt.usb_device() != device:
        raise tt.CheckError("USB 设备已变化，未发送。")
    target = ("-s", device)
    raw = tt.adb(*target, "forward", "tcp:0", "localabstract:xinghe.daily.import.v1")
    if not re.fullmatch(rb"[1-9][0-9]{0,4}", raw) or int(raw) > 65535:
        raise tt.CheckError("USB 转发失败，未发送。")
    port = int(raw)
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=15) as conn:
            exchange(conn, key, checked_at, since, code, cached, hours)
    except OSError:
        raise tt.CheckError("USB 传输中断，请核对手机接收状态。不会自动重试。") from None
    finally:
        try:
            tt.adb(*target, "forward", "--remove", f"tcp:{port}")
        except tt.CheckError:
            print("无法确认转发已清理，请停止接收并断开 USB。", file=sys.stderr)


def confirmation(since):
    def timeout(*_):
        raise tt.CheckError("等待确认已超时，请重新检查。")

    remaining = 90 - (time.monotonic() - since)
    if remaining <= 0:
        timeout()
    previous = signal.signal(signal.SIGALRM, timeout)
    try:
        signal.setitimer(signal.ITIMER_REAL, remaining)
        return tt.hidden("90 秒内输入手机显示的 12 位一次性口令并回车确认导入，留空取消 > ")
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        signal.signal(signal.SIGALRM, previous)


def run():
    if not all(stream.isatty() for stream in (sys.stdin, sys.stdout, sys.stderr)):
        raise tt.CheckError("请直接在可信终端运行，请勿录屏或使用管道、重定向。")
    print("星河本机导入 · 仅查询中国站令牌和钥匙列表，不修改门锁。所有输入隐藏。")
    print("1  只导入本机授权与蓝牙地址，不传钥匙内容。")
    print("2  在手机加密缓存限期钥匙。离线期间不能及时获知冻结、撤销或时限变更。")
    print("如授权发生变化，请立即在手机清除。若要求联网校验，请勿选择缓存。")
    mode = tt.hidden("确认只用于本人获准使用的门锁，输入 1 或 2 > ")
    if mode not in ("1", "2"):
        raise tt.CheckError("未确认导入方式，已取消。")
    cached = mode == "2"
    days = tt.hidden("保留期限，1 表示 24 小时，7 表示 7 天。输入 1 或 7 > ")
    if days not in ("1", "7"):
        raise tt.CheckError("未选择期限，已取消。")
    hours = int(days) * 24
    device = tt.usb_device()
    alias = tt.target_alias()
    key = tt.find_key(alias, *tt.login())
    checked_at, since = tt.now_ms(), time.monotonic()
    build_payload(key, checked_at, checked_at, cached, hours)
    tt.report(key, tt.validate(key, checked_at))
    print("请在手机前台选择同一方式和期限并启动接收。")
    print(("缓存钥匙" if cached else "仅导入地址") + f" · 最长 {hours} 小时，原钥匙到期即失效。")
    code = confirmation(since)
    if not re.fullmatch(r"[0-9]{12}", code):
        raise tt.CheckError("未确认口令，已取消。")
    send(device, key, checked_at, since, code, cached, hours)
    print("手机已确认导入，请断开 USB 调试。")


def main(args):
    if args != ["--live"]:
        print("只在自己的 Mac 上手动运行 python3 -IB daily_import.py --live。请勿附带任何凭据。")
        return 0 if not args or args == ["--help"] else 2
    try:
        run()
        return 0
    except tt.CheckError as error:
        print(str(error), file=sys.stderr)
    except (EOFError, KeyboardInterrupt, getpass.GetPassWarning):
        print("已中止，请检查终端是否支持隐藏输入。", file=sys.stderr)
    except Exception:
        print("导入中止，详细错误已隐藏。请检查本机终端环境和手机状态。", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
