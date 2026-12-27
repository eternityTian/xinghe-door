package com.ettiancoder.xingherelay;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.SecretKey;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ProtocolTest {
    // The synthetic AES-GCM fixtures are shared with StarDoor/test/door.test.mjs.
    private static final String C = "22".repeat(16), S = "33".repeat(16), TAG = "44".repeat(16);
    private static final String IV = "22".repeat(12);
    private static final String PIN = "012345678901";
    private static final String META = "{\"lockId\":314,\"keyId\":159,\"mac\":\"01:23:45:67:89:AB\","
            + "\"start\":1699999900000,\"end\":1700003600000,\"issued\":1699999990000,\"expiresAt\":1700000900000";
    private static final String REAL = META + ",\"lockData\":\"PRIVATE_钥匙+/=\"}";
    private static final String TEST = META + "}";
    private record Vector(boolean auto, String mode, String offer, String encrypted, String reply) {
        String commit() { return "COMMIT2 " + IV + " " + encrypted; }
        String hello() { return (auto ? "BLE2 AUTO " : "BLE2 VOICE ") + C; }
        int arm() { return mode.equals("TEST") ? Protocol.TEST : Protocol.VOICE; }
        Protocol protocol() { return Protocol.request(hello(), S, arm(), TAG); }
    }
    private static final Vector[] VECTORS = {
        new Vector(false, "VOICE",
                "b1ea7ef40916b0b44822909e0d8576a2cff6554d569f4747d0cdcaf1c593bc8b",
                "F8JIwFbLNZywL49q9mcTgBbH6w9mqZ8srKd3s7vh7DfE6dePgd4tOBTw7qD5o8//IiZFcc2GDqOixIjR/AB6rCw0O7BP6g/LQrtclCLOAtA54b4m+JREk2whlkhJVsQJdBMyOJF2LgH+VXjK7/JoKsr8nrn6vQFYCCEibc4pPpT2BZi/1YEEk5TfW5o8j5Ge9LS8zXDHUbNBjfFyw6gc72uHe0sHYdAiJeJuBVV6RvlCCVPqNyrw9igjyg2UlA==",
                "ef38ab04700bfc6a65d7f6afe2e953c7a8d10aed6b507458cab4791959aa2bed"),
        new Vector(true, "AUTO",
                "0774da21515ce54c6fd145309bbd548dd1377967da7eae66780af7ceee9815a0",
                "K5xBdWyr4LGz+CPOLTywl+LGJiQWyK/KvKOu4MlZVqglR2yHZJZKNlOS/HnnYYbEo4rVWDKN4+3RhCMgM53W9VUX6+3zBOdk9Gmpwr8oYa43FXgUoCJp03LNCrmwwJlZOGZAcd7aCwe4RSnZwATOZnd9o9TR+X7L7F+RLYWl5p28Ly9j1qHMU2zt79+xZtKAW7QxBVapZHcShMA48LRkn3MVbDtZn5MigoKaBlUZmintfcbpkX5OU6rHQHi66w==",
                "544e79e88d4e5ebd08df9d24549550fb2c26ed9d564d866568edee50a4113efb"),
        new Vector(false, "TEST",
                "901b5de513bfc4f5c70f1658c240b15de15e01eb03ca8cbbbcbe542827ecb4df",
                "H4H5diiqzHusXaBkjrkGvEIrupupokR0yevjMxwRi8e/pOtoD4Nc1K+QAwNDhRK/YYYopcwy3BOnMyDux5ceKNtHInJUVchdt+kUdoahG377DlfamdL0phz3/0Mk0hTf/W4+4hQ3+/Ie3dk5pzLG/mmdKKEVXtR+x2sRZNKK5t+99VQYhd9rrezHwV48U15Ros9Z4MuEvnI3e1XLxaE0",
                "eeb9769cbfb841a9ffea37fb74038656a3b68a93d0bb2e548c0d4bdc0946c088"),
        new Vector(true, "TEST",
                "324bb6bf94bc8aa822b218e0706aabc18481948c678bc3b0355eb1ac232af64c",
                "By7aE87OktEsy5lZgOJZzGmeBDcjbJFx3Q2UGB47H1xhU1zyuzC3Cjk4cA5+B9QRg0/Pq0XBSLWdjprKhyosKnJTVxl0hkb8LJiI7xg+G0yUUY1gtAsx3MXZufb5EcWbP6x5B1HaPEnPXlP/zgjnfXKRZbzJHZcOGI4GhEjvAiWjtMat1hkCvEUEjY6G/DmkOxA5K/e3Pz321YFRlgB/",
                "e726879aa47732e3a8122cbd817bcb15ac377561196635b51abdb141d64635de"),
    };

    private static Protocol link() { return Protocol.pairing("LINK " + C, S); }
    private static SecretKey key() throws Exception { return link().derive(PIN); }

    @Test public void oldPairingIsCompatibleButLegacyDoorVerbsNeverStart() throws Exception {
        Protocol p = link();
        assertEquals("CHALLENGE " + S + "\n", p.challenge());
        assertEquals("e53eb604ccb25c624b900bd0a60f9c483f86337085a4b86e4aa2a48f2dff6c53",
                new String(key().getEncoded(), StandardCharsets.US_ASCII));
        String proof = "PROVE 08543dd18f63c38961f9191a324ab9b316c45edf39580b60fe3bf2cb50ae9268";
        assertTrue(p.verify(key(), proof));
        assertFalse(p.verify(key(), proof));
        assertEquals("PAIRED 15e9a42b9e046b41aa8f603f2da85a23b1f092005d55e6e0669de8b7d39c11d6\n",
                p.paired(key()));
        assertThrows(IllegalStateException.class, () -> p.paired(key()));
        for (String prefix : new String[]{"LINK ", "AUTO ", "DOOR ", "BLE2 ", "BLE2 TEST ", "BLE2 VOICE  "})
            assertThrows(IllegalArgumentException.class, () -> Protocol.request(prefix + C, S, 1, TAG));
        assertThrows(IllegalArgumentException.class, () -> Protocol.request("BLE2 VOICE " + C, S, 2, TAG));
        assertThrows(IllegalArgumentException.class, () -> Protocol.pairing("BLE2 AUTO " + C, S));
    }

    @Test public void interoperabilityBothTriggersAndRehearsalWithExactlyOneCommitAndAnswer() throws Exception {
        for (Vector v : VECTORS) {
            Protocol p = v.protocol();
            assertEquals(v.auto, p.automatic);
            assertNull(p.open(key(), v.commit()));
            assertEquals("OFFER2 " + S + " " + v.mode + " " + TAG + " " + v.offer + "\n", p.offer(key()));
            assertThrows(IllegalStateException.class, () -> p.offer(key()));
            assertThrows(IllegalStateException.class, () -> p.result(key(), 1));
            boolean test = v.arm() == Protocol.TEST;
            assertEquals(test ? TEST : REAL, p.open(key(), v.commit()));
            assertNull(p.open(key(), v.commit()));
            int code = test ? 2 : 1;
            assertThrows(IllegalStateException.class, () -> p.result(key(), 3 - code));
            assertEquals("DONE2 " + code + " " + v.reply + "\n", p.result(key(), code));
            assertThrows(IllegalStateException.class, () -> p.result(key(), -4));
        }
    }

    @Test public void crossModeChallengeTagPairAndIvSubstitutionCannotAuthenticate() throws Exception {
        for (Vector v : VECTORS) {
            for (Vector other : VECTORS) {
                if (other == v) continue;
                reject(v.protocol(), other.commit());
            }
            reject(Protocol.request(v.hello(), C, v.arm(), TAG), v.commit());
            reject(Protocol.request(v.hello(), S, v.arm(), C), v.commit());
            reject(Protocol.request(v.hello().replace(C, S), S, v.arm(), TAG), v.commit());
            reject(v.protocol(), v.commit().replace(IV, "11".repeat(12)));
            reject(v.protocol(), v.commit().substring(0, 33) + "!" + v.encrypted.substring(1));
            reject(v.protocol(), v.commit().substring(0, 33) + "X" + v.encrypted.substring(1));
            reject(v.protocol(), v.commit().substring(0, v.commit().length() - 4) + "AAAA");
            Protocol p = v.protocol();
            p.offer(key());
            assertNull(p.open(link().derive("012345678902"), v.commit()));
        }
    }

    private void reject(Protocol p, String frame) throws Exception {
        p.offer(key());
        assertNull(p.open(key(), frame));
        assertNull(p.open(key(), VECTORS[0].commit()));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 1));
    }

    @Test public void malformedOrPlaintextCommitConsumesTheAttempt() throws Exception {
        Vector v = VECTORS[0];
        for (String bad : new String[]{null, "", REAL, "COMMIT " + C + C, v.commit() + " ",
                v.commit().replace("=", ""), v.commit().replace("COMMIT2", "COMMIT"),
                "COMMIT2 " + IV + " " + "A".repeat(Protocol.MAX_COMMIT)})
            reject(v.protocol(), bad);
        assertEquals(4000, Protocol.window(Protocol.TEST));
        assertTrue(Protocol.fresh(100, 4099, 4000));
        assertFalse(Protocol.fresh(100, 4100, 4000));
        assertFalse(Protocol.fresh(100, 99, 4000));
    }

    private static Socket fake(String data) {
        return new Socket() {
            final InputStream input = new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));
            @Override public InputStream getInputStream() { return input; }
            @Override public void setSoTimeout(int millis) { assertTrue(millis > 0 && millis <= 4000); }
        };
    }

    @Test public void boundedFramingRejectsExtraBytesTimeoutAndOverlongMessages() throws Exception {
        String max = "Z".repeat(Protocol.MAX_COMMIT);
        assertEquals(max, Protocol.envelope(fake(max + "\n"), () -> 100L));
        for (String bad : new String[]{"", "x", "x\ry\n", "x\ny\n", "锁\n", max + "X\n"})
            assertThrows(IOException.class, () -> Protocol.envelope(fake(bad), () -> 100L));
        assertThrows(IOException.class, () -> Protocol.line(fake("x".repeat(72) + "\n"), () -> 100L));
        AtomicLong budget = new AtomicLong(3);
        assertThrows(IOException.class, () -> Protocol.envelope(fake(max + "\n"), budget::getAndDecrement));
    }
}
