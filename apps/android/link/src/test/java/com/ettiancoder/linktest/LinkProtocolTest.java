package com.ettiancoder.linktest;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class LinkProtocolTest {
    @Test public void exactRoundtrip() {
        for (String id : new String[]{"g0123456789a", "v1234567890123456789", "p" + "f".repeat(31)}) {
            assertEquals("PONG " + id + "\n", LinkProtocol.reply("PING " + id));
        }
    }

    @Test public void restrictedInput() {
        for (String input : new String[]{null, "", "PING abcdefghijk", "PING " + "0".repeat(33),
                "PING +12345678901", "PING 0123456789AB", "PING abcdefghijkl\n",
                "PING abcdefghijkl\r", "PING abcdefghijkl extra", "PONG abcdefghijkl",
                "OTHER abcdefghijkl", "PING 你好1234567890", "PING  abcdefghijkl"}) {
            assertNull(LinkProtocol.reply(input));
        }
    }
}
