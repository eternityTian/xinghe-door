"""Measure one public HELLO exchange via USB. No pairing, READ or Bluetooth."""
import re
import secrets
import socket
import subprocess
import time

def adb(*args):
    return subprocess.check_output(["adb", "-d", *args], text=True, timeout=8).strip()

def check():
    port = adb("forward", "tcp:0", "tcp:38772")
    if not re.fullmatch(r"[1-9][0-9]{0,4}",port):
        raise RuntimeError("转发失败")
    try:
        start = time.monotonic()
        with socket.create_connection(("127.0.0.1", int(port)), timeout=6) as conn:
            conn.sendall(("HELLO " + secrets.token_hex(16) + "\n").encode("ascii"))
            with conn.makefile("rb") as reader:
                reply = reader.readline(48)
            if not re.fullmatch(rb"CHALLENGE [0-9a-f]{32}\n", reply):
                print("本机中继未待命或未响应")
                return 1
            print("本机中继握手响应 %d ms，未请求电量。" % ((time.monotonic() - start)*1000))
            return 0
    except OSError:
        print("本机中继无响应或超时")
        return 1
    finally:
        adb("forward", "--remove", "tcp:" + port)

if __name__ == "__main__":
    raise SystemExit(check())
