package com.ettiancoder.linktest;

import org.junit.Test;

import static org.junit.Assert.*;

public class PairingTest {
    private static final String FIRST = "ab".repeat(32);
    private static final String OTHER = "01".repeat(32);
    private static final String LINE = "PAIR " + FIRST;
    private final Pairing.Window window = new Pairing.Window(300_000);

    @Test public void exactFormatAndAsciiFingerprint() {
        for (String input : new String[]{null, "", "PAIR ", "Pair " + FIRST,
                "PAIR " + "AB".repeat(32), LINE + "0", LINE.substring(0, 68),
                LINE + "\r", LINE + "\n", "PAIR  " + FIRST, "PAIR " + "g".repeat(64),
                "PING " + FIRST, "PAIR " + FIRST + " extra"}) {
            assertNull(window.reply(input, null, 10));
        }
        assertNull(window.pending(10));
        assertEquals("PENDING 271A413B\n", window.reply(LINE, null, 10));
        assertEquals("271A413B", window.pending(10).number);
    }

    @Test public void cannotOverwriteOrExtend() {
        window.reply(LINE, null, 0);
        Pairing.Prompt original = window.pending(1);
        assertNull(window.reply("PAIR " + OTHER, null, 20));
        assertEquals("PENDING 271A413B\n", window.reply(LINE, null, 89_999));
        assertSame(original, window.pending(89_999));
        assertNull(window.pending(90_000));
        assertNull(window.take(original, 90_000));
    }

    @Test public void mustApproveExactRequestOnce() {
        window.reply(LINE, null, 0);
        Pairing.Prompt previous = window.pending(1);
        window.clear();
        assertNull(window.pending(2));
        window.reply(LINE, null, 3);
        assertNull(window.take(previous, 4));
        Pairing.Prompt current = window.pending(5);
        assertEquals(FIRST, window.take(current, 6));
        assertNull(window.take(current, 7));
        assertEquals("PAIRED 271A413B\n", window.reply(LINE, FIRST, 8));
        assertNull(window.reply("PAIR " + OTHER, FIRST, 9));
        assertNull(window.pending(10));
    }

    @Test public void expiresWithReceiverEvenForLateRequests() {
        window.reply(LINE, null, 299_999);
        Pairing.Prompt last = window.pending(299_999);
        assertEquals(300_000, last.until);
        assertNull(window.take(last, 300_000));
        assertNull(window.reply(LINE, FIRST, 300_000));
        assertNull(window.reply(LINE, null, 300_001));
    }
}
