package com.ettiancoder.xingherelay;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ProtocolTest {
    // Synthetic interoperability vector shared with StarDoor. No real pairing data.
    private static final String C = "22".repeat(16), S = "33".repeat(16), TAG = "44".repeat(16);
    private static final String PIN = "012345678901";
    private static final String K = "e53eb604ccb25c624b900bd0a60f9c483f86337085a4b86e4aa2a48f2dff6c53";
    private static final String PROVE = "PROVE 08543dd18f63c38961f9191a324ab9b316c45edf39580b60fe3bf2cb50ae9268";
    private static final String COMMIT = "COMMIT 716da57ba824b60aa8708daecd6884a2c3cd3bcc5d54f66f8195aea9ccefa72b";

    private static Protocol link() { return Protocol.pairing("LINK " + C, S); }
    private static Protocol voice() { return Protocol.request("DOOR " + C, S, 1, TAG); }
    private static SecretKey key() throws Exception { return link().derive(PIN); }

    @Test public void linkTranscriptMatchesClientAndCannotBeReused() throws Exception {
        Protocol p = link();
        assertEquals("CHALLENGE " + S + "\n", p.challenge());
        assertEquals(K, new String(p.derive(PIN).getEncoded(), StandardCharsets.US_ASCII));
        assertTrue(p.verify(key(), PROVE));
        assertFalse(p.verify(key(), PROVE));
        assertEquals("PAIRED 15e9a42b9e046b41aa8f603f2da85a23b1f092005d55e6e0669de8b7d39c11d6\n",
                p.paired(key()));
        assertThrows(IllegalStateException.class, () -> p.paired(key()));
    }

    @Test public void voiceInteroperabilityAndExactlyOneResult() throws Exception {
        Protocol p = voice();
        assertEquals("OFFER " + S + " VOICE " + TAG
                + " 709ea08cab9a4727f9449a95f481084a557efc5212bab20b6e09cd038989f4e6\n", p.offer(key()));
        assertThrows(IllegalStateException.class, () -> p.offer(key()));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 1));
        assertTrue(p.verify(key(), COMMIT));
        assertFalse(p.verify(key(), COMMIT));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 2));
        assertEquals("DONE 1 6a99f2b63169483083e6e2b5a429a03539136d9011f9b8dce1b949f402ca0df8\n",
                p.result(key(), 1));
        assertThrows(IllegalStateException.class, () -> p.result(key(), -4));
    }

    @Test public void simulationNeverReportsARealAction() throws Exception {
        Protocol p = Protocol.request("DOOR " + C, S, Protocol.TEST, TAG);
        assertTrue(p.offer(key()).startsWith("OFFER " + S + " TEST " + TAG + " "));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key());
        StringBuilder proof = new StringBuilder("COMMIT ");
        for (byte b : mac.doFinal(("COMMIT " + C + " " + S + " TEST " + TAG)
                .getBytes(StandardCharsets.US_ASCII))) {
            proof.append(Character.forDigit((b >>> 4) & 15, 16));
            proof.append(Character.forDigit(b & 15, 16));
        }
        assertTrue(p.verify(key(), proof.toString()));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 1));
        assertTrue(p.result(key(), 2).startsWith("DONE 2 "));
    }

    @Test public void malformedOrWrongProofConsumesTheOnlyAttemptOnThatSocket() throws Exception {
        Protocol wrong = link();
        wrong.challenge();
        assertFalse(wrong.verify(wrong.derive("012345678902"), PROVE));
        assertFalse(wrong.verify(key(), PROVE));
        assertThrows(IllegalStateException.class, () -> wrong.paired(key()));
        for (String code : new String[]{"123456", "1234567890123", " 12345678901", "A12345678901"})
            assertThrows(IllegalArgumentException.class, () -> link().derive(code));
        for (String bad : new String[]{PROVE, "READ " + K, "COMMIT " + K, "COMMIT " + K.toUpperCase(),
                COMMIT + " ", "", null}) {
            Protocol p = voice();
            p.offer(key());
            assertFalse(p.verify(key(), bad));
            assertFalse(p.verify(key(), COMMIT));
        }
    }

    @Test public void commitBindsEveryFieldAndCannotCrossSessions() throws Exception {
        for (Protocol p : new Protocol[]{
                Protocol.request("DOOR " + S, S, 1, TAG),
                Protocol.request("DOOR " + C, TAG, 1, TAG),
                Protocol.request("DOOR " + C, S, 0, TAG),
                Protocol.request("DOOR " + C, S, 1, C)}) {
            p.offer(key());
            assertFalse(p.verify(key(), COMMIT));
        }
        assertFalse(voice().verify(key(), COMMIT));
        assertThrows(IllegalArgumentException.class, () -> voice().derive(PIN));
        assertThrows(IllegalStateException.class, () -> link().offer(key()));
    }

    @Test public void fixedGrammarNoLegacyOrAdditionalModes() {
        if (!RelayEdition.UNIFIED) {
            assertThrows(IllegalArgumentException.class, () -> Protocol.request("AUTO " + C, S, 1, TAG));
            assertThrows(IllegalArgumentException.class, () -> Protocol.request("AUTO " + C, S, 0, TAG));
        }
        for (String hello : new String[]{"HELLO " + C, "PAIR " + C, "DOOR " + C + " ",
                "DOOR 123", "DOOR " + "A".repeat(32), "DOOR " + C + " " + TAG, null}) {
            assertThrows(IllegalArgumentException.class, () -> Protocol.request(hello, S, 1, TAG));
            assertThrows(IllegalArgumentException.class, () -> Protocol.pairing(hello, S));
        }
        for (int mode : new int[]{-1, 2, 3, Integer.MAX_VALUE}) {
            assertFalse(Protocol.arm(mode, TAG));
            assertFalse(Protocol.valid(mode, -1));
            assertThrows(IllegalArgumentException.class, () -> Protocol.request("DOOR " + C, S, mode, TAG));
            assertThrows(IllegalArgumentException.class, () -> Protocol.window(mode));
        }
        for (String tag : new String[]{null, "", "f".repeat(31), TAG + "0", "A".repeat(32)})
            assertFalse(Protocol.arm(0, tag));
        assertTrue(Protocol.arm(0, TAG));
        assertTrue(Protocol.arm(1, TAG));
    }

    @Test public void resultAndTimeBoundaries() {
        for (int mode : new int[]{0, 1}) {
            for (int code = -7; code <= -1; code++) assertTrue(Protocol.valid(mode, code));
            for (int code : new int[]{-8, 0, 3, 100, 1001}) assertFalse(Protocol.valid(mode, code));
            assertEquals(4_000, Protocol.window(mode));
        }
        assertFalse(Protocol.valid(0, 1));
        assertFalse(Protocol.valid(1, 2));
        assertTrue(Protocol.fresh(100, 1599, 1500));
        assertFalse(Protocol.fresh(100, 1600, 1500));
        assertFalse(Protocol.fresh(100, 99, 1500));
        assertFalse(Protocol.fresh(10, 27_010, 27_000));
    }

    private static Socket stream(String frame) {
        return new Socket() {
            final InputStream in = new ByteArrayInputStream(frame.getBytes(StandardCharsets.US_ASCII));
            @Override public void setSoTimeout(int millis) {}
            @Override public InputStream getInputStream() { return in; }
        };
    }

    @Test public void boundedAsciiFramesRequireATimelyLineEnding() throws Exception {
        assertEquals(COMMIT, Protocol.line(stream(COMMIT + "\n"), () -> 1000));
        for (String frame : new String[]{COMMIT, COMMIT + "x\n", PROVE + "\r\n", "\0\n", "x".repeat(400)})
            assertThrows(IOException.class, () -> Protocol.line(stream(frame), () -> 1000));
        AtomicLong remaining = new AtomicLong(COMMIT.length() + 1L);
        assertThrows(IOException.class, () -> Protocol.line(stream(COMMIT + "\n"), remaining::getAndDecrement));
    }

    @Test public void listenerIsLoopbackOnlyAndRandomIdsHaveExactShape() throws Exception {
        for (int port : new int[]{38781, 38782}) {
            assertEquals("127.0.0.1", Protocol.local(port).getAddress().getHostAddress());
            assertEquals(port, Protocol.local(port).getPort());
        }
        assertThrows(IllegalArgumentException.class, () -> Protocol.local(38772));
        assertTrue(Protocol.pin().matches("[0-9]{12}"));
        assertTrue(Protocol.id(Protocol.nonce()));
        assertTrue(Protocol.requestId() > 0);
        assertNotEquals(Protocol.nonce(), Protocol.nonce());
    }
}
