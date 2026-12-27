package com.ettiancoder.xingherelay;

import javax.crypto.SecretKey;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic client fixtures. No device, network, real pairing or electronic key. */
public final class AutoProtocolTest {
    private static final String C = "22".repeat(16), S = "33".repeat(16), TAG = "44".repeat(16);
    private static final String AUTO = "COMMIT 974cd0ebbe1b57ea21490d94fe3fed00c4e6ef1e590bcd49921f20ec9bded9fc";
    private static final String TEST = "COMMIT faec6b09b5a041ac7fa9d78ce77b4332b38768846698fdfa609a118a415f0bda";
    private static final String VOICE = "COMMIT 716da57ba824b60aa8708daecd6884a2c3cd3bcc5d54f66f8195aea9ccefa72b";

    private static SecretKey key() throws Exception {
        return Protocol.pairing("LINK " + C, S).derive("012345678901");
    }

    @Test public void automaticMatchesClientAndCompletesOnce() throws Exception {
        Protocol p = Protocol.request("AUTO " + C, S, Protocol.VOICE, TAG);
        assertTrue(p.automatic);
        assertEquals("OFFER " + S + " AUTO " + TAG
                + " 2e966c4b2bb27fdd809b4f0bad80da370c1f029f69e01b82e52c69d873bcd249\n", p.offer(key()));
        assertTrue(p.verify(key(), AUTO));
        assertFalse(p.verify(key(), AUTO));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 2));
        assertEquals("DONE 1 7561a65931b90262584f55d724b9c2d6b8b116ad602e19c44d3a14faed7472cd\n",
                p.result(key(), 1));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 1));
    }

    @Test public void automaticRehearsalCanOnlyReportSimulatedSuccess() throws Exception {
        Protocol p = Protocol.request("AUTO " + C, S, Protocol.TEST, TAG);
        assertTrue(p.automatic);
        assertEquals("OFFER " + S + " TEST " + TAG
                + " 5c3b65753846df24db7f75b21a42657047db85a8f3b84d6f40948103f27c612b\n", p.offer(key()));
        assertTrue(p.verify(key(), TEST));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 1));
        assertEquals("DONE 2 6b645fd621eb07edea44ddef04910378b16517ec3177a72c58f3c03808f79ec2\n",
                p.result(key(), 2));
    }

    private static void rejects(String verb, int mode, String commit) throws Exception {
        Protocol p = Protocol.request(verb + " " + C, S, mode, TAG);
        assertEquals(verb.equals("AUTO"), p.automatic);
        p.offer(key());
        assertFalse(p.verify(key(), commit));
        assertThrows(IllegalStateException.class, () -> p.result(key(), 1));
    }

    @Test public void triggersAndRehearsalsCannotExchangeProofs() throws Exception {
        rejects("AUTO", Protocol.VOICE, VOICE);
        rejects("DOOR", Protocol.VOICE, AUTO);
        rejects("AUTO", Protocol.TEST, AUTO);
        rejects("AUTO", Protocol.VOICE, TEST);
        rejects("DOOR", Protocol.TEST, TEST);
    }

    @Test public void malformedTriggersAndPairingRejectAuto() {
        assertThrows(IllegalArgumentException.class, () -> Protocol.pairing("AUTO " + C, S));
        for (String first : new String[]{"auto " + C, "AUTO  " + C, "AUTO " + C + " ", "AUTO " + S + C}) {
            assertThrows(IllegalArgumentException.class, () -> Protocol.request(first, S, Protocol.VOICE, TAG));
        }
    }
}
