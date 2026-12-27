package com.ettiancoder.xinghe;

import static com.ettiancoder.xinghe.BatteryPolicy.*;
import static com.ettiancoder.xinghe.BatteryPolicy.Requests.Decision.ACCEPT;
import static com.ettiancoder.xinghe.BatteryPolicy.Requests.Decision.IGNORE;
import static org.junit.Assert.*;

import org.junit.Test;

public final class BatteryPolicyTest {
    private static final String ADDRESS = "A0:12:34:56:78:90";

    @Test public void bootRecoveryNeverTreatsForceStopOrDuplicateBroadcastAsFreshConsent() {
        assertTrue(canRecover(5, 6, 100, 0));
        assertTrue(canRecover(5, 6, 100, 99));
        assertFalse(canRecover(5, 6, 100, 101));
        assertFalse(canRecover(5, 5, 100, 0));
        assertFalse(canRecover(5, 4, 100, 0));
        assertFalse(canRecover(-1, 5, 100, 0));
        assertFalse(canRecover(5, 6, 0, 0));
    }

    @Test public void onlyCurrentAddressAndFreshSamplesQualify() {
        assertTrue(matches(ADDRESS, ADDRESS.toLowerCase(java.util.Locale.ROOT), 80, 85, 90));
        assertFalse(matches(ADDRESS, "A0:12:34:56:78:91", 80, 85, 90));
        assertFalse(matches(ADDRESS, ADDRESS, 80, 79, 90));
        assertFalse(matches(ADDRESS, ADDRESS, 80, 91, 90));
        assertFalse(matches(ADDRESS, ADDRESS, 0, 10, SCAN_MS * 1_000_000));
        assertFalse(matches("00:00:00:00:00:00", "00:00:00:00:00:00", 0, 0, 0));
        assertFalse(matches(null, null, 0, 0, 0));
    }

    @Test public void onlyOneBoundedManufacturerField() {
        byte[] valid = {7, -1, 5, 3, 1, 0, 64, 0};
        assertArrayEquals(valid, manufacturer(new byte[]{2, 1, 6, 7, -1, 5, 3, 1, 0, 64, 0, 0}));
        assertNull(manufacturer(new byte[]{2, 1, 6}));
        assertNull(manufacturer(new byte[]{7, -1, 5, 3, 1, 0, 64}));
        assertNull(manufacturer(new byte[]{5, -1, 5, 3, 1, 0, 2, 1, 6}));
        assertNull(manufacturer(new byte[]{7, -1, 5, 3, 1, 0, 64, 0, 7, -1, 5, 3, 1, 0, 50, 0}));
        assertNull(manufacturer(null));
    }

    @Test public void defaultsAndUnknownAdvertisementsAreNeverMeasured() {
        byte[] shortAd = {7, -1, 5, 3, 1, 0, 64, 0};
        byte[] longAd = {11, -1, 0, 0, 0, 0, 5, 4, 0, 1, 0, 100};
        assertEquals(1064, broadcast(shortAd, 5, 64));
        assertEquals(1100, broadcast(longAd, 4, 100));
        assertEquals(NO_AD, broadcast(shortAd, 0, 64));
        assertEquals(NO_AD, broadcast(shortAd, 5, 50));
        assertEquals(NO_AD, broadcast(null, 5, 50));
        assertEquals(NO_AD, broadcast(new byte[]{7, -1, 0, 1, 0, 0, 64, 0}, 5, 64));
        for (int value : new int[]{-1, 0, 101, 127, 255}) {
            shortAd[6] = (byte)value;
            assertEquals(NO_AD, broadcast(shortAd, 5, value));
        }
        assertEquals(0, measured(0));
        assertEquals(100, measured(100));
        assertEquals(BLE_ERROR, measured(-1));
        assertEquals(BLE_ERROR, measured(1001));
        assertTrue(describe(1064).contains("未验证"));
        assertTrue(describe(64).contains("实测"));
    }

    @Test public void noOverlapNoReplaysAndStaleAckDoesNotFinishNewRead() {
        Requests queue = new Requests();
        assertEquals(IGNORE, queue.offer(0));
        assertEquals(IGNORE, queue.offer(-42));
        assertEquals(ACCEPT, queue.offer(42));
        assertEquals(IGNORE, queue.offer(42));
        assertEquals(Requests.Decision.BUSY, queue.offer(43));
        assertFalse(queue.finish(43));
        assertTrue(queue.finish(42));
        assertEquals(IGNORE, queue.offer(42));
        assertEquals(IGNORE, queue.offer(43));
        assertEquals(ACCEPT, queue.offer(44));
        assertFalse(queue.finish(42));
        assertTrue(queue.finish(44));
    }
}
