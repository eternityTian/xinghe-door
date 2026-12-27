"""Offline contract tests. No account, ADB server, physical device, or production call."""
import base64
import io
import json
import secrets
import sys
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

import daily_import as di

NOW = 1_800_000_000_000
CODE = "012345678901"


class TestDailyImport(unittest.TestCase):
    def setUp(self):
        self.key = dict(lockId="42", keyId=43, userType="110302", keyRight=1, keyStatus="110401",
                        lockMac="aa:bb:cc:01:02:03", startDate=str(NOW - 100), endDate=NOW + 1000,
                        lockData=secrets.token_hex(), noKeyPwd=secrets.token_hex())
        for target in ("tt.usb_device", "tt.adb", "tt.login", "tt.post", "socket.create_connection"):
            guard = patch("daily_import." + target, side_effect=AssertionError("unexpected external call"))
            guard.start()
            self.addCleanup(guard.stop)

    def test_explicit_live_and_tty_required(self):
        with redirect_stdout(io.StringIO()):
            self.assertEqual(di.main([]), 0)
            self.assertEqual(di.main(["--live", self.key["noKeyPwd"]]), 2)
        with patch.object(sys, "stdin") as input_stream:
            input_stream.isatty.return_value = False
            with self.assertRaises(di.tt.CheckError):
                di.run()

    def test_address_only_no_key_or_password(self):
        data = di.build_payload(self.key, NOW, NOW, False, 24)
        self.assertEqual(13, len(data))
        self.assertEqual("AA:BB:CC:01:02:03", data["mac"])
        self.assertNotIn(self.key["lockData"], json.dumps(data))
        self.assertNotIn(self.key["noKeyPwd"], json.dumps(data))
        active = di.build_payload(self.key, NOW, NOW, True, 168)
        self.assertEqual(14, len(active))
        self.assertEqual(active["lockData"], self.key["lockData"])
        self.assertNotIn(self.key["noKeyPwd"], json.dumps(active))

    def test_expired_revoked_wrong_identity_and_repeating_blocked(self):
        for changes in ({"keyStatus": 110405}, {"keyRight": "0"}, {"userType": 110301},
                        {"lockId": 0}, {"keyId": 2147483648}, {"startDate": NOW + 1},
                        {"endDate": NOW}, {"keyType": "4"}, {"weekDays": [1, 2]},
                        {"startDay": 0}, {"lockMac": "invalid"}, {"lockData": " "}):
            with self.subTest(changes=changes), self.assertRaises(di.tt.CheckError):
                di.build_payload(dict(self.key, **changes), NOW, NOW, True, 24)
        for hours in (0, 12, 48, 169):
            with self.assertRaises(di.tt.CheckError):
                di.build_payload(self.key, NOW, NOW, True, hours)

    @unittest.skipUnless(sys.platform == "darwin", "Mac CommonCrypto")
    def test_mac_java_vector(self):
        auth, enc = di.session(CODE, "a" * 32, "b" * 32, True, 24)
        box = di.seal(b"sample", enc, bytes(range(16)))
        self.assertEqual(box, "AAECAwQFBgcICQoLDA0OD+4UH2mnxJ4gIckaaevPo0o=")
        self.assertEqual(di.mac(auth, "server").hex(),
                         "fbd8264020f691674d788f7c0c5b40cff74826d39645d0a9c5fc14d9cafa957a")
        self.assertEqual(di.mac(auth, "client:" + box).hex(),
                         "648c930487ace5287ca70e7d3d333a2be38763b574b2b48cde74ba065cc1c487")

    def test_challenge_binds_mode_duration_and_both_nonces(self):
        def key(client="a", phone="b", cached=True, hours=24):
            return di.session(CODE, client * 32, phone * 32, cached, hours)[0]
        self.assertEqual(5, len({key(), key(client="c"), key(phone="d"), key(cached=False), key(hours=168)}))

    def test_exchange_and_impostor(self):
        for valid in (True, False):
            sent = []
            auth = di.session(CODE, "a" * 32, "b" * 32, valid, 24)[0]
            server = di.mac(auth, "server").hex()
            box = base64.b64encode(b"mock ciphertext").decode()
            receipt = di.mac(auth, "ok:" + box).hex()
            replies = f"CHALLENGE {'b' * 32} {server}\nOK {receipt}\n".encode()

            class Connection:
                def makefile(self, mode):
                    return io.BytesIO(replies)

                def sendall(self, line):
                    sent.append(line)

            with patch.object(di.secrets, "token_hex", return_value="a" * 32), \
                    patch.object(di, "seal", return_value=box), \
                    patch.object(di.tt, "now_ms", return_value=NOW), \
                    patch.object(di.time, "monotonic", return_value=10):
                if valid:
                    di.exchange(Connection(), self.key, NOW, 10, CODE, True, 24)
                    self.assertEqual(2, len(sent))
                    self.assertTrue(sent[1].startswith(b"SEND "))
                else:
                    with self.assertRaises(di.tt.CheckError):
                        di.exchange(Connection(), self.key, NOW, 10, CODE, True, 24)
                    self.assertEqual(1, len(sent))
                self.assertNotIn(self.key["lockData"].encode(), b"".join(sent))
                self.assertNotIn(CODE.encode(), b"".join(sent))
