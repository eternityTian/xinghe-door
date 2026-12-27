package com.ettiancoder.xinghe;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.ettiancoder.xinghe.DoorPermit.*;

public class DoorPermitTest {
    private final DoorPermit p = new DoorPermit(VOICE, "one", 100, 5000);
    private boolean commit() { return p.commit(42,VOICE,p.tag,120,130); }

    @Test public void boundTargetCanWaitThroughDeepSleepButNeverPastEitherCutoff() {
        String target = "a".repeat(64);
        long now = MAX_DURATION + 200;
        for (long extra : new long[]{0, 5000}) {
            DoorPermit bound = forBoundTarget(target,100,now + 100 + extra,now + 5000 - extra);
            assertTrue(bound.waiting(now));
            assertFalse(bound.waiting(now + 100));
            assertFalse(bound.commit(7,VOICE,bound.tag,now - FRESH_MS,now));
            assertTrue(bound.commit(7,VOICE,bound.tag,now,now));
            assertFalse(bound.spend(7,target,now + 100));
        }
    }

    @Test public void acceptsExactlyOnce() {
        assertFalse(p.spend(42,"one",120));
        assertTrue(commit());
        assertFalse(commit());
        assertFalse(p.waiting(140));
        assertTrue(p.spend(42,"one",150));
        assertFalse(p.spend(42,"one",160));
    }

    @Test public void rejectsWrongBindingAndReplays() {
        DoorPermit other = new DoorPermit(VOICE, "one", 100, 5000);
        assertNotEquals(other.tag,p.tag);
        assertTrue(p.tag.matches("[0-9a-f]{32}"));
        for (String tag : new String[]{other.tag, null, "", "junk"})
            assertFalse(p.commit(42,VOICE,tag,120,130));
        assertFalse(p.commit(42,TEST,p.tag,120,130));
        assertFalse(p.commit(0,VOICE,p.tag,120,130));
        assertFalse(p.commit(-1,VOICE,p.tag,120,130));
        assertTrue(commit());
        assertFalse(p.spend(42,"two",140));
        assertFalse(p.spend(43,"one",140));
        assertFalse(other.spend(42,"one",140));
    }

    @Test public void rejectsFutureStaleAndDelayedCommits() {
        assertFalse(p.commit(42,VOICE,p.tag,99,110));
        assertFalse(p.commit(42,VOICE,p.tag,111,110));
        assertFalse(p.commit(42,VOICE,p.tag,120,120 + FRESH_MS));
        assertTrue(commit());
        assertFalse(p.spend(42,"one",119));
        assertFalse(p.spend(42,"one",120 + FRESH_MS));
    }

    @Test public void rechecksDeadlineJustBeforeDispatch() {
        assertFalse(p.commit(42,VOICE,p.tag,5090,5100));
        DoorPermit fresh = new DoorPermit(VOICE,"one",100,5000);
        assertTrue(fresh.commit(42,VOICE,fresh.tag,5090,5099));
        assertFalse(fresh.spend(42,"one",5100));
    }

    @Test public void demoCanNeverSpend() {
        DoorPermit sim = new DoorPermit(TEST,"",100,MAX_DURATION);
        assertFalse(sim.commit(42,VOICE,sim.tag,105,110));
        assertTrue(sim.commit(42,TEST,sim.tag,105,110));
        assertFalse(sim.spend(42,"",120));
        assertFalse(sim.spend(42,"one",120));
    }

    @Test public void cancellationIsFinal() {
        assertTrue(commit());
        p.cancel();
        assertFalse(p.spend(42,"one",151));
        assertFalse(commit());
        DoorPermit fresh = new DoorPermit(VOICE,"one",100,5000);
        fresh.cancel();
        assertFalse(fresh.commit(42,VOICE,fresh.tag,150,151));
    }

    @Test public void rejectsInvalidGrants() {
        assertThrows(IllegalArgumentException.class, () -> new DoorPermit(VOICE,"",0,1));
        assertThrows(IllegalArgumentException.class, () -> new DoorPermit(TEST,"one",0,1));
        assertThrows(IllegalArgumentException.class, () -> new DoorPermit(2,"one",0,1));
        assertThrows(IllegalArgumentException.class, () -> new DoorPermit(VOICE,"one",0,0));
        assertThrows(IllegalArgumentException.class, () -> new DoorPermit(VOICE,"one",0,MAX_DURATION+1));
    }
}
