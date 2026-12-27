package com.ettiancoder.xingherelay;

import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProtocolTest {
    // Synthetic fixture shared with the TypeScript client. Not a provisioned key.
    private static final String C = "22".repeat(16), S = "33".repeat(16);
    private static final String PROOF = "PROVE c59d617dd38fd67eb14795b2159ce80fc855806d37b6f83e8214bd9863f99ac5";
    private static final String READ = "READ bcf88d9f6989586d95f24ccb0f1c8704fd8911ca82a87125d32529b73cce111b";
    private static Protocol pair() { return new Protocol(true,"PAIR " + C, S); }
    private static Protocol read() { return new Protocol(false,"HELLO " + C, S); }
    private static SecretKey key() throws Exception { return pair().derive("012345678901"); }

    @Test public void pairingAndNewAuthenticatedSessions() throws Exception {
        Protocol p = pair();
        assertEquals("CHALLENGE " + S + "\n", p.challenge());
        assertTrue(p.verify(key(), PROOF));
        assertEquals("PAIRED fb0fcaad59ab5ff6aec26102b3842570acd4fccb513787c7eccbe35e5505a4d5\n", p.paired(key()));
        for (int i = 0; i < 2; i++) {
            Protocol r = read();
            assertTrue(r.verify(key(), READ));
            assertEquals("RESULT 1074 3795a86e17af9f8999bd47ed8c031155be3535a723946c973b173c04cb374588\n",
                    r.result(key(), 1074));
        }
    }

    @Test public void wrongOrShortCodeNeverAuthorizes() throws Exception {
        Protocol p = pair();
        assertThrows(IllegalArgumentException.class, () -> p.derive("123456"));
        assertFalse(p.verify(p.derive("012345678900"), PROOF));
        assertFalse(p.verify(key(), PROOF));
        assertThrows(IllegalStateException.class, () -> p.paired(key()));
    }

    @Test public void singleUseAndNonceBinding() throws Exception {
        Protocol first = read();
        assertTrue(first.verify(key(), READ));
        assertFalse(first.verify(key(), READ));
        assertFalse(new Protocol(false,"HELLO " + C, "44".repeat(16)).verify(key(), READ));
        assertFalse(new Protocol(false,"HELLO " + S, S).verify(key(), READ));
        assertTrue(first.result(key(),0).startsWith("RESULT 0 "));
        assertThrows(IllegalStateException.class, () -> first.result(key(), 50));
    }

    @Test public void messagesHaveDistinctPurposes() throws Exception {
        assertFalse(pair().verify(key(), READ));
        assertFalse(read().verify(key(), PROOF));
        assertThrows(IllegalStateException.class, () -> read().result(key(), 100));
        Protocol p = pair();
        assertTrue(p.verify(key(), PROOF));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 90));
        assertThrows(IllegalArgumentException.class, () -> new Protocol(true,"HELLO " + C, S));
        assertThrows(IllegalArgumentException.class, () -> new Protocol(false,"HELLO " + C + " ", S));
        assertThrows(IllegalArgumentException.class, () -> new Protocol(false,"HELLO 1", S));
    }

    @Test public void resultsAreStrictlyBounded() {
        for (int i : new int[]{-9,101,999,1000,1101,Integer.MAX_VALUE}) assertFalse(Protocol.valid(i));
        for (int i : new int[]{-8,-1,0,99,100,1001,1100}) assertTrue(Protocol.valid(i));
    }

    private static Socket stream(String line) {
        return new Socket() {
            final InputStream in = new ByteArrayInputStream(line.getBytes(StandardCharsets.US_ASCII));
            @Override public void setSoTimeout(int ms) {}
            @Override public InputStream getInputStream() { return in; }
        };
    }

    @Test public void frameLengthsAndDeadlines() throws Exception {
        assertEquals(PROOF, Protocol.line(stream(PROOF + "\n"), () -> 800));
        for (String bad : new String[]{PROOF + "a\n", "x".repeat(1000), READ, READ + "\r\n"})
            assertThrows(IOException.class, () -> Protocol.line(stream(bad), () -> 500));
        assertThrows(IOException.class, () -> Protocol.line(stream(READ + "\n"), () -> 0));
    }

    @Test public void listenerStaysLocalAndValuesAreFresh() throws Exception {
        assertTrue(Protocol.local(38772).getAddress().isLoopbackAddress());
        assertEquals("127.0.0.1",Protocol.local(38771).getAddress().getHostAddress());
        assertTrue(Protocol.pin().matches("[0-9]{12}"));
        assertTrue(Protocol.nonce().matches("[0-9a-f]{32}"));
        assertNotEquals(Protocol.nonce(),Protocol.nonce());
    }
}
