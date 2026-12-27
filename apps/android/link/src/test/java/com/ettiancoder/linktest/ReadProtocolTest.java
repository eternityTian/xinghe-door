package com.ettiancoder.linktest;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReadProtocolTest {
    private static final String KEY = "11".repeat(32);
    private static final String CLIENT = "HELLO " + "22".repeat(16);
    private static final String NONCE = "33".repeat(16);
    private static final String READ = "READ 7272a1e3fc42be44a60e050b005d672791c8f9d86a5b9600ee28d2df8b63ce83";

    @Test public void crossLanguage() throws Exception {
        ReadProtocol p = new ReadProtocol(KEY, CLIENT, NONCE);
        assertEquals("CHALLENGE " + NONCE + "\n", p.challenge());
        assertTrue(p.accept(READ));
        assertFalse(p.accept(READ));
        assertEquals("RESULT 74 f53aec15666ebb5a5debbaa3eb6018855baf2276a14a958d2ab39e871497f41a\n", p.reply(74));
        assertThrows(IllegalStateException.class, () -> p.reply(74));
        ReadProtocol error = new ReadProtocol(KEY, CLIENT, NONCE);
        assertTrue(error.accept(READ));
        assertEquals("RESULT -5 3782b8a35538ba17c3a01b54ef01b434210b12dc5e3cf501fdce13cb50feaad7\n", error.reply(-5));
    }

    @Test public void rejectStaleAndMalformed() throws Exception {
        for (ReadProtocol p : new ReadProtocol[]{new ReadProtocol(KEY, CLIENT, "44".repeat(16)),
                new ReadProtocol(KEY, "HELLO " + NONCE, NONCE), new ReadProtocol("aa".repeat(32), CLIENT, NONCE)}) {
            assertFalse(p.accept(READ));
            assertThrows(IllegalStateException.class, () -> p.reply(77));
        }
        for (String request : new String[]{null, "", READ + "\r", READ + " ", READ.toUpperCase(), "PING x"}) {
            ReadProtocol p = new ReadProtocol(KEY, CLIENT, NONCE);
            assertFalse(p.accept(request));
            assertFalse(p.accept(READ));
        }
        assertThrows(IllegalArgumentException.class, () -> new ReadProtocol(KEY, CLIENT+"\n", NONCE));
        for (int n : new int[]{101,-6}) {
            ReadProtocol p = new ReadProtocol(KEY, CLIENT, NONCE);
            assertTrue(p.accept(READ));
            assertThrows(IllegalStateException.class, () -> p.reply(n));
        }
    }
}
