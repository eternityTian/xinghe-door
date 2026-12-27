package com.ettiancoder.xinghe;

import com.ettiancoder.xinghe.RenewalPolicy.Target;
import org.junit.Test;
import static org.junit.Assert.*;

public final class RenewalPolicyTest {
    private static final long DAY = 86_400_000L;
    private static final long NOW = 1_900_000_000_000L;
    private static final long START = NOW - 4 * DAY;
    private static final long END = NOW + 10 * DAY;
    private static final String MAC = "A0:12:34:56:78:90";
    private static final Target CURRENT = grant(END);

    private static Target grant(long end) {
        return new Target("tag", 1, 2, MAC, end, 24);
    }

    private static boolean permits(Target stored, Target expected, Target next) {
        return RenewalPolicy.permits(stored, expected, next, NOW - 2 * DAY, START, NOW, NOW);
    }

    @Test public void freshCloudCheckCanReplaceAnExpiredLocalCacheWithoutExtendingTheGrant() {
        assertTrue(LeasePolicy.until(START, END, NOW - 2 * DAY, 24) < NOW);
        assertTrue(permits(CURRENT, CURRENT, grant(END)));
        assertEquals(NOW + DAY, LeasePolicy.until(START, END, NOW, 24));
        assertTrue(permits(CURRENT, CURRENT, grant(NOW + 1)));
        assertEquals(NOW + 1, LeasePolicy.until(START, NOW + 1, NOW, 24));
        assertFalse(permits(CURRENT, CURRENT, grant(NOW)));
        assertFalse(permits(CURRENT, CURRENT, grant(END + 1)));
        assertFalse(permits(grant(NOW), grant(NOW), grant(END)));
        assertFalse(permits(null, CURRENT, CURRENT));
    }

    @Test public void shortenedDeadlineCannotBeUndoneByStaleOrLongerResponses() {
        Target shorter = grant(NOW + DAY);
        assertTrue(permits(CURRENT, CURRENT, shorter));
        assertFalse(permits(shorter, CURRENT, shorter));
        assertFalse(permits(shorter, shorter, CURRENT));
        assertTrue(permits(shorter, shorter, grant(NOW + 5000)));
    }

    @Test public void everyPinMustMatchBothTheCurrentRecordAndIncomingResponse() {
        for (Target other : new Target[]{
                null, new Target("other", 1, 2, MAC, END, 24),
                new Target("tag", 2, 2, MAC, END, 24),
                new Target("tag", 1, 3, MAC, END, 24),
                new Target("tag", 1, 2, "A0:12:34:56:78:91", END, 24),
                new Target("tag", 1, 2, MAC, END, 168)}) {
            assertFalse(permits(CURRENT, other, CURRENT));
            assertFalse(permits(CURRENT, CURRENT, other));
        }
        Target week = new Target("tag", 1, 2, MAC, END, 168);
        assertTrue(permits(week, week, week));
        assertEquals(NOW + 7 * DAY, LeasePolicy.until(START, END, NOW, 168));
    }

    @Test public void matchingButMalformedPinsAreRejected() {
        for (Target bad : new Target[]{
                new Target("", 1, 2, MAC, END, 24), new Target(null, 1, 2, MAC, END, 24),
                new Target("tag", 0, 2, MAC, END, 24), new Target("tag", 1, -1, MAC, END, 24),
                new Target("tag", 1, 2, MAC, END, 25), new Target("tag", 1, 2, null, END, 24),
                new Target("tag", 1, 2, "FF:FF:FF:FF:FF:FF", END, 24)}) {
            assertFalse(permits(bad, bad, bad));
        }
    }

    @Test public void staleFutureReplayedAndNotYetEffectiveResponsesCannotRefresh() {
        for (long at : new long[]{NOW - LeasePolicy.SKEW, NOW + LeasePolicy.SKEW})
            assertTrue(RenewalPolicy.permits(CURRENT, CURRENT, CURRENT, START, START, at, NOW));
        for (long at : new long[]{NOW - LeasePolicy.SKEW - 1, NOW + LeasePolicy.SKEW + 1,
                Long.MIN_VALUE, Long.MAX_VALUE, -1, 0})
            assertFalse(RenewalPolicy.permits(CURRENT, CURRENT, CURRENT, START, START, at, NOW));
        assertFalse(RenewalPolicy.permits(CURRENT, CURRENT, CURRENT, NOW, START, NOW, NOW));
        assertFalse(RenewalPolicy.permits(CURRENT, CURRENT, CURRENT, NOW, START, NOW - 1, NOW));
        assertFalse(RenewalPolicy.permits(CURRENT, CURRENT, CURRENT, START, NOW + 1, NOW + 1, NOW));
        assertFalse(RenewalPolicy.permits(CURRENT, CURRENT, CURRENT, START, NOW, NOW - 1, NOW));
    }

    @Test public void rebootWaitsForNetworkEvenWhenUntrustedWallAlreadyLooksExpired() {
        assertEquals(LeasePolicy.WAIT, RenewalPolicy.clock(false, END, 10, START, 2, NOW, 0, END));
        assertEquals(LeasePolicy.WAIT, RenewalPolicy.clock(false, END, 10, START, 2, NOW, NOW, END));
        assertEquals(LeasePolicy.WAIT, RenewalPolicy.clock(false, NOW, 10, START, 2, NOW, NOW - 1, END));
        assertEquals(NOW, RenewalPolicy.clock(false, NOW, 10, START, 2, NOW, NOW, END));
        assertEquals(LeasePolicy.INVALID, RenewalPolicy.clock(false, END, 10, START, 2, NOW, END, END));
    }

    @Test public void sameBootRejectsRollbackAndUsesElapsedTimeAcrossSleep() {
        assertEquals(LeasePolicy.INVALID, RenewalPolicy.clock(true, NOW - 5001, 100, NOW, 100, NOW, 0, END));
        assertEquals(LeasePolicy.INVALID, RenewalPolicy.clock(true, NOW, 99, NOW, 100, NOW, 0, END));
        assertEquals(NOW + 1000, RenewalPolicy.clock(true, NOW, 1100, NOW, 100, NOW, 0, END));
        assertEquals(LeasePolicy.INVALID, RenewalPolicy.clock(true, NOW, 1100, NOW, 100, NOW, 0, NOW + 1000));
    }
}
