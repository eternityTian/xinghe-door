"""纯模拟测试。没有网络、ADB 或硬件依赖。"""

import getpass
import hashlib
import io
import json
import secrets
import unittest
import warnings
from unittest.mock import MagicMock, patch
from urllib.parse import parse_qs

import ttlock_check as t


NOW = 1_800_000_000_000
USB = b"List of devices attached\nTEST123 device usb:1-2 model:Test transport_id:1\n"


def page(items, index=1, pages=1, total=None):
    return {"list": items, "pages": str(pages), "pageNo": str(index), "pageSize": "1",
            "total": str(len(items) if total is None else total)}


class CheckTests(unittest.TestCase):
    def setup_mock(self, target, **kwargs):
        p = patch(target, **kwargs)
        self.addCleanup(p.stop)
        return p.start()

    def setUp(self):
        self.local_alias = self.setup_mock("ttlock_check.ALIAS_FILE")
        self.local_alias.read_text.side_effect = FileNotFoundError
        self.https = self.setup_mock("ttlock_check.http.client.HTTPSConnection")
        self.setup_mock("ttlock_check.ssl.SSLContext")
        self.proc = self.setup_mock("ttlock_check.subprocess.run", side_effect=AssertionError)
        self.connect = self.setup_mock("ttlock_check.socket.create_connection")
        self.clock = self.setup_mock("ttlock_check.now_ms", return_value=NOW)
        self.setup_mock("ttlock_check.time.monotonic", return_value=10)
        self.ready = self.setup_mock("ttlock_check.select.select", return_value=([1], [], []))
        self.stdin = self.setup_mock("ttlock_check.sys.stdin")
        self.stdin.readline.return_value = "\n"
        self.out, self.err = io.StringIO(), io.StringIO()
        self.out.isatty = self.err.isatty = lambda: True
        for name, stream in (("stdout", self.out), ("stderr", self.err)):
            p = patch("ttlock_check.sys." + name, stream)
            p.start()
            self.addCleanup(p.stop)
        self.alias = "test-door"
        self.secret = secrets.token_hex()
        self.key = {"lockAlias": self.alias, "lockMac": "01:02:03:04:05:06",
                    "keyStatus": "110401", "startDate": str(NOW - 1),
                    "endDate": NOW + 1, "lockData": self.secret,
                    "userType": "110302", "keyRight": "1", "remoteEnable": 2}
        self.read = self.setup_mock("ttlock_check.getpass.getpass")
        self.read.side_effect = [self.alias] + [self.secret] * 4
        self.http = self.https.return_value
        self.reply = self.http.getresponse.return_value
        self.reply.status = 200
        self.reply.read.side_effect = [json.dumps({"access_token": self.secret}).encode(),
                                       json.dumps(page([self.key])).encode()]

    def assert_redacted(self):
        output = self.out.getvalue() + self.err.getvalue()
        for value in (self.alias, self.secret, self.key["lockMac"]):
            self.assertNotIn(value, output)

    def test_default_alias_is_local_and_manual_entry_wins(self):
        self.local_alias.read_text.side_effect = None
        self.local_alias.read_text.return_value = self.alias + "\n"
        self.read.side_effect = ["", " another-door "]
        self.assertEqual(t.target_alias(), self.alias)
        self.assertEqual(t.target_alias(), "another-door")
        self.assert_redacted()

    def test_missing_alias_stops_before_login(self):
        self.read.side_effect = [""]
        self.assertEqual(t.main(["--live"]), 1)
        self.https.assert_not_called()

    def test_offline_default_rejects_unknown_args_and_redirects(self):
        self.assertEqual(t.main([]), 0)
        for args in (["--send"], ["--live", self.secret], ["--live", "--live"]):
            self.assertEqual(t.main(args), 2)
        self.stdin.isatty.return_value = False
        self.assertEqual(t.main(["--live"]), 1)
        self.read.assert_not_called()
        self.https.assert_not_called()
        self.assert_redacted()

    def test_echo_fallback_aborts(self):
        self.read.side_effect = lambda prompt: warnings.warn(self.secret, getpass.GetPassWarning)
        self.assertEqual(t.main(["--live"]), 1)
        self.https.assert_not_called()
        self.assert_redacted()

    def test_success_posts_only_two_forms(self):
        self.read.side_effect = [self.alias, self.secret, self.secret, "+86" + self.secret,
                                 self.secret + " "]
        self.assertEqual(t.main(["--live"]), 0)
        token, query = self.http.request.call_args_list
        self.assertEqual(token.args, ("POST", "/oauth2/token"))
        self.assertEqual(query.args, ("POST", "/v3/key/list"))
        self.assertEqual(self.https.call_args.args[0], "cnapi.ttlock.com")
        fields = parse_qs(token.kwargs["body"].decode())
        self.assertEqual(fields["password"], [hashlib.md5((self.secret + " ").encode()).hexdigest()])
        self.assertEqual(fields["username"], ["+86" + self.secret])
        self.assertEqual(parse_qs(query.kwargs["body"].decode())["lockAlias"], [self.alias])
        self.assertIn("有管理授权", self.out.getvalue())
        self.assert_redacted()
        self.proc.assert_not_called()
        self.connect.assert_not_called()

    def test_unsafe_paths_and_redirects_blocked(self):
        with self.assertRaises(t.CheckError):
            t.post("/forbidden", {})
        self.https.assert_not_called()
        self.reply.status = 302
        self.assertEqual(t.main(["--live"]), 1)
        self.assertEqual(self.http.request.call_count, 1)
        self.assert_redacted()

    def test_api_failures_do_not_leak(self):
        for body in ({"errcode": "10007", "errmsg": self.secret},
                     {"errcode": -999999, "errmsg": self.secret}, {"error": self.secret},
                     {"errcode": self.secret}, [], None):
            self.reply.read.side_effect = [json.dumps(body).encode()]
            with self.assertRaises(t.CheckError) as error:
                t.post(t.TOKEN, {})
            self.assertNotIn(self.secret, str(error.exception))
        self.reply.read.side_effect = OSError(self.secret)
        self.assertEqual(t.main(["--live"]), 1)
        self.assert_redacted()

    def test_all_pages_exact_match_only(self):
        other = dict(self.key, lockAlias=self.alias + "2")
        with patch.object(t, "post", side_effect=[page([other], 1, 2, 2),
                                                  page([self.key], 2, 2, 2)]) as post:
            self.assertIs(t.find_key(self.alias, "", ""), self.key)
            self.assertEqual(post.call_args.args[1]["pageNo"], 2)
        for responses in ([page([self.key], 1, 2, 2), page([self.key], 2, 2, 2)],
                          [page([self.key], 1, 2, 2), page([other], 1, 2, 2)],
                          [page([self.key], 1, 2, 2), page([], 2, 2, 2)],
                          [page([self.key], 1, 1, 2)], [page([], pages=0)], [page([other])]):
            with patch.object(t, "post", side_effect=responses), self.assertRaises(t.CheckError):
                t.find_key(self.alias, "", "")

    def test_validity_and_required_fields(self):
        checked = t.validate(dict(self.key, keyStatus=110401, keyRight=0, startDate=NOW), NOW)
        self.assertEqual(checked["keyStatus"], "110401")
        self.assertEqual(checked["startDate"], NOW)
        for change in ({"keyStatus": x} for x in ("110402", 110405, 110408, 110410, -1, True)):
            with self.assertRaises(t.CheckError):
                t.validate(dict(self.key, **change), NOW)
        for change in ({"endDate": NOW}, {"startDate": NOW + 1, "endDate": NOW + 2},
                       {"startDate": 0, "endDate": 0}, {"endDate": None}, {"endDate": 3.14},
                       {"lockMac": ""}, {"lockMac": "00:00:00:00:00:00"}, {"lockData": " "}):
            with self.assertRaises(t.CheckError):
                t.validate(dict(self.key, **change), NOW)

    def test_usb_rejects_ambiguous_or_non_usb_devices(self):
        for result in (USB + b"OTHER device usb:3\n", USB.replace(b"device ", b"unauthorized "),
                       USB.replace(b"usb:1-2 ", b""), USB.replace(b"TEST123", b"emulator-5554"),
                       USB.replace(b"TEST123", b"192.0.2.1:5555")):
            with patch.object(t, "adb", return_value=result), self.assertRaises(t.CheckError):
                t.usb_device()

    def test_libusb_must_match_usb_only_selector(self):
        row = USB.replace(b"usb:1-2 ", b"")
        with patch.object(t, "adb", side_effect=[row, b"TEST123"]) as adb:
            self.assertEqual(t.usb_device(), "TEST123")
            self.assertEqual(adb.call_args.args, ("-d", "get-serialno"))
        with patch.object(t, "adb", side_effect=[row, b"OTHER"]), self.assertRaises(t.CheckError):
            t.usb_device()

    def transfer(self, greeting=None, ack=b"OK\n", port=b"12345"):
        nonce = secrets.token_hex(32).encode()
        self.adb = self.setup_mock("ttlock_check.adb", side_effect=[USB, USB, nonce, port, b""])
        self.conn = self.connect.return_value.__enter__.return_value
        reader = self.conn.makefile.return_value.__enter__.return_value
        reader.readline.side_effect = [nonce + b"\n" if greeting is None else greeting, ack]

    def assert_forward_removed(self):
        self.assertEqual(self.adb.call_args.args, ("-s", "TEST123", "forward", "--remove", "tcp:12345"))
        self.assertNotIn(self.secret, str(self.adb.call_args_list))

    def test_confirmed_transfer_field_allowlist(self):
        self.transfer()
        self.assertEqual(t.main(["--live", "--send"]), 0)
        self.connect.assert_called_once_with(("127.0.0.1", 12345), timeout=5)
        self.conn.sendall.assert_called_once()
        line = self.conn.sendall.call_args.args[0]
        self.assertTrue(line.endswith(b"\n"))
        self.assertEqual(json.loads(line), {"startDate": NOW - 1, "endDate": NOW + 1,
                                           "keyStatus": "110401", "lockData": self.secret,
                                           "issuedAt": NOW})
        self.assert_forward_removed()
        self.assert_redacted()

    def test_bad_greeting_and_bad_port_block_send(self):
        self.transfer(greeting=b"wrong\n")
        self.assertEqual(t.main(["--live", "--send"]), 1)
        self.conn.sendall.assert_not_called()
        self.assert_forward_removed()
        self.adb.side_effect = [USB, USB, b"a" * 64, b"70000"]
        with self.assertRaises(t.CheckError):
            t.send(self.key, NOW, 10)
        self.assertEqual(self.connect.call_count, 1)

    def test_missing_ack_not_retried(self):
        self.transfer(ack=b"")
        self.assertEqual(t.main(["--live", "--send"]), 1)
        self.conn.sendall.assert_called_once()
        self.assert_forward_removed()
        self.assert_redacted()

    def test_cancelled_and_expired(self):
        self.transfer()
        self.stdin.readline.return_value = "x\n"
        with self.assertRaises(t.CheckError):
            t.send(self.key, NOW, 10)
        self.stdin.readline.return_value = "\n"
        self.adb.side_effect = [USB, USB]
        with self.assertRaises(t.CheckError):
            t.send(self.key, NOW - 90_000, 10)
        self.ready.return_value = ([], [], [])
        with self.assertRaises(t.CheckError):
            t.send(self.key, NOW, 10)
        self.connect.assert_not_called()

    def test_rechecks_key_after_handshake(self):
        self.transfer()
        self.clock.return_value = NOW + 1
        with self.assertRaises(t.CheckError):
            t.send(self.key, NOW, 10)
        self.conn.sendall.assert_not_called()
        self.assert_forward_removed()

    def test_oversize_message_refused(self):
        self.transfer()
        with self.assertRaises(t.CheckError):
            t.send(dict(self.key, lockData="字" * 22000), NOW, 10)
        self.conn.sendall.assert_not_called()
        self.assert_forward_removed()


if __name__ == "__main__":
    unittest.main()
