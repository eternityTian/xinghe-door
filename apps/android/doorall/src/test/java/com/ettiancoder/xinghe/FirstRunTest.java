package com.ettiancoder.xinghe;

import org.junit.Test;
import static org.junit.Assert.*;

public final class FirstRunTest {
    @Test public void upgradeMustNotRestoreLegacyStandbyOrExternalRenewal() {
        assertTrue(DoorEdition.UNIFIED);
        for (String key : new String[]{"optIn","pairId","armedAt","armedBoot","renew.profile",
                "renew.tag","renew.wipe","renew.reason","renew.last","renew.message"}) {
            assertTrue(key, FirstRun.retire(key));
        }
    }

    @Test public void preserveInterruptionMarkersCooldownHistoryAndUserSettings() {
        for (String key : new String[]{"pending","couldMove","sentAt","boot","events",
                "bootEnabled", FirstRun.COMPLETE}) {
            assertFalse(key, FirstRun.retire(key));
        }
    }
}
