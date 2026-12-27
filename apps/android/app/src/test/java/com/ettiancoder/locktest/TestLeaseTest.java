package com.ettiancoder.locktest;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class TestLeaseTest {
    private static final String DATA = "synthetic-test-data";
    private static final String OK = "110401";
    private static final long NOW = 1_800_000_000_000L;
    private static final long ELAPSED = 12_345L;
    private static final long START = NOW - 60_000L;
    private static final long END = NOW + 600_000L;

    private TestLease lease(long issuedAt) {
        return new TestLease(DATA, OK, START, END, issuedAt, NOW, ELAPSED);
    }

    @Test public void rejectsOtherStatusesAndDoesNotExposeInput() {
        for (String status : new String[] {null, "", "110402", " 110401", "110401 ", "synthetic-status"}) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> new TestLease(DATA, status, START, END, NOW, NOW, ELAPSED));
            assertFalse(failure.toString().contains(DATA));
            assertFalse(failure.toString().contains("synthetic-status"));
        }
        assertFalse(lease(NOW).toString().contains(DATA));
    }

    @Test public void checksDataLimitAndRejectsControlCharacters() {
        String limit = "x".repeat(65_536);
        TestLease accepted = new TestLease(limit, OK, START, END, NOW, NOW, ELAPSED);
        assertEquals(limit, accepted.dataIfValid(NOW, ELAPSED));
        for (String bad : new String[] {null, "", "   ", limit + "x", DATA + "\n",
                "x\tY", "x\0Y", "x\rY", "x\u007fY", "x\u009fY"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new TestLease(bad, OK, START, END, NOW, NOW, ELAPSED));
        }
    }

    @Test public void bothIssueAndImportMustBeInsideHalfOpenAuthorizationInterval() {
        TestLease first = new TestLease(DATA, OK, NOW, NOW + 1, NOW, NOW, 0);
        assertEquals(1L, first.remainingMs(NOW, 0));
        assertNull(first.dataIfValid(NOW + 1, 0));
        for (long[] invalid : new long[][] {
                {0, END, NOW}, {-1, END, NOW}, {NOW + 1, END, NOW + 1},
                {START, NOW, NOW - 1}, {NOW, END, NOW - 1}, {START, NOW + 1, NOW + 1},
                {START, END, Long.MIN_VALUE}, {START, Long.MAX_VALUE, Long.MAX_VALUE - 1}
        }) {
            assertThrows(IllegalArgumentException.class, () ->
                    new TestLease(DATA, OK, invalid[0], invalid[1], invalid[2], NOW, ELAPSED));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new TestLease(DATA, OK, START, END, NOW, NOW, -1));
    }

    @Test public void onlyAcceptsThirtySecondsOfSkewAndNeverAddsExtraTime() {
        assertThrows(IllegalArgumentException.class, () -> lease(NOW - 30_001));
        assertThrows(IllegalArgumentException.class, () -> lease(NOW + 30_001));
        assertEquals(270_000L, lease(NOW - 30_000).remainingMs(NOW, ELAPSED));
        assertEquals(300_000L, lease(NOW + 30_000).remainingMs(NOW, ELAPSED));
    }

    @Test public void eitherClockCanExpireTheLeaseEvenIfTheOtherStops() {
        for (int wall : new int[] {0, 1}) {
            TestLease value = lease(NOW);
            assertEquals(DATA, value.dataIfValid(NOW, ELAPSED));
            long beforeWall = NOW + wall * 299_999L;
            long beforeElapsed = ELAPSED + (1 - wall) * 299_999L;
            assertEquals(1L, value.remainingMs(beforeWall, beforeElapsed));
            assertEquals(DATA, value.dataIfValid(beforeWall, beforeElapsed));
            assertNull(value.dataIfValid(beforeWall + wall, beforeElapsed + (1 - wall)));
            assertEquals(0L, value.remainingMs(NOW, ELAPSED));
            assertNull(value.dataIfValid(NOW, ELAPSED));
        }
    }

    @Test public void earlierAuthorizationEndBoundsBothClocks() {
        TestLease value = new TestLease(DATA, OK, START, NOW + 100, NOW, NOW, ELAPSED);
        assertEquals(100L, value.remainingMs(NOW, ELAPSED));
        assertEquals(1L, value.remainingMs(NOW + 99, ELAPSED + 90));
        assertNull(value.dataIfValid(NOW + 99, ELAPSED + 100));
        assertNull(value.dataIfValid(NOW, ELAPSED));
    }

    @Test public void rollbackSinceLastReadRevokesEvenAboveInitialTime() {
        for (boolean wall : new boolean[] {false, true}) {
            TestLease value = lease(NOW);
            assertEquals(DATA, value.dataIfValid(NOW + 10, ELAPSED + 10));
            assertEquals(0L, value.remainingMs(NOW + (wall ? 9 : 11), ELAPSED + (wall ? 11 : 9)));
            assertNull(value.dataIfValid(NOW + 12, ELAPSED + 12));
        }
    }

    @Test public void doesNotOverflowNearClockLimits() {
        long last = Long.MAX_VALUE;
        TestLease nearEnd = new TestLease(DATA, OK, last - 1, last, last - 1, last - 1, last - 1);
        assertEquals(1L, nearEnd.remainingMs(last - 1, last - 1));
        assertNull(nearEnd.dataIfValid(last, last));
        assertEquals(0L, lease(NOW).remainingMs(NOW, last));
        assertEquals(0L, lease(NOW).remainingMs(last, ELAPSED));
        assertEquals(0L, lease(NOW).remainingMs(Long.MIN_VALUE, ELAPSED));
    }
}
