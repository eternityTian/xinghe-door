package com.ettiancoder.xinghe;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Entirely synthetic one-request leases. No SDK, sockets or storage. */
public final class LeaseTest {
    private static final long T = 2_000_000_000_000L;
    private static final long DAY = 86_400_000L;
    private static final long END = T + 7 * DAY;
    private static final String PAIR = "aa".repeat(16);

    private static Map<String,Object> sample(boolean test) {
        Map<String,Object> m = new HashMap<>();
        m.put("mac","AA:BB:CC:DD:EE:12");
        m.put("lockId",1L);
        m.put("keyId",2L);
        m.put("start",T - 60_000);
        m.put("end",END);
        m.put("issued",T);
        m.put("expiresAt",T + DAY);
        if (!test) m.put("lockData","synthetic");
        return m;
    }

    private static void invalid(String name,Object value) {
        Map<String,Object> fields = sample(false);
        fields.put(name,value);
        assertThrows(IllegalArgumentException.class, () -> new Lease(fields,false,T));
    }

    @Test public void testNeverAcceptsRealCredentialsAndRealModeRequiresThem() {
        assertThrows(IllegalArgumentException.class, () -> new Lease(sample(false),true,T));
        assertThrows(IllegalArgumentException.class, () -> new Lease(sample(true),false,T));
        Lease test = new Lease(sample(true),true,T);
        assertNull(test.data);
        assertEquals("EE12",test.tail());
        assertFalse(test.authorizes(PAIR,test.digest(PAIR),END,T));
    }

    @Test public void strictFieldsOnly() {
        for (String key : sample(false).keySet()) {
            Map<String,Object> fields = sample(false);
            fields.remove(key);
            fields.put("extra",1L);
            assertThrows(IllegalArgumentException.class, () -> new Lease(fields,false,T));
        }
        invalid("lockId",0L);
        invalid("keyId",-1L);
        invalid("keyId",2_147_483_648L);
        invalid("lockId","123");
        invalid("expiresAt",(double) T + DAY);
        invalid("alias","not accepted");
        invalid("mac",null);
        invalid("mac","aa:bb:cc:dd:ee:12");
        invalid("mac","00:00:00:00:00:00");
        invalid("mac","FF:FF:FF:FF:FF:FF");
    }

    @Test public void dataSizeIsMeasuredInUtf8Bytes() {
        invalid("lockData"," ");
        invalid("lockData",null);
        invalid("lockData","A".repeat(65537));
        invalid("lockData","锁".repeat(21846));
        invalid("lockData",String.valueOf((char)0xD800));
        Map<String,Object> fields = sample(false);
        fields.put("lockData","锁".repeat(21845) + "x");
        assertNotNull(new Lease(fields,false,T).data);
    }

    @Test public void finiteOriginalGrantAndLocalLifetimeAreBothMandatory() {
        invalid("start",0L);
        invalid("start",T+1);
        invalid("issued",T+1);
        invalid("end",T);
        invalid("end",Long.MAX_VALUE);
        invalid("end",T+DAY-1);
        invalid("expiresAt",T);
        invalid("expiresAt",T+DAY+1);
        assertThrows(IllegalArgumentException.class, () -> new Lease(sample(false),false,T+DAY));
        Lease valid = new Lease(sample(false),false,T);
        assertFalse(valid.validAt(T-1));
        assertTrue(valid.validAt(T));
        assertTrue(valid.validAt(T+DAY-1));
        assertFalse(valid.validAt(T+DAY));
    }

    @Test public void samePairLockAndKeyRemainValidForFreshDataOnlyWithinApprovedOriginalGrant() {
        Lease test = new Lease(sample(true),true,T);
        String tag = test.digest(PAIR);
        Map<String,Object> refreshed = sample(false);
        refreshed.put("issued",T + DAY);
        refreshed.put("expiresAt",T + 2 * DAY);
        refreshed.put("lockData","rotated");
        Lease current = new Lease(refreshed,false,T+DAY);
        assertTrue(current.authorizes(PAIR,tag,END,T+DAY));
        assertFalse(current.authorizes(PAIR,tag,END-1,T+DAY));
        assertFalse(current.authorizes(PAIR,tag,END,T+2*DAY));
        assertFalse(current.authorizes("ff".repeat(16),tag,END,T+DAY));
        assertThrows(IllegalArgumentException.class, () -> current.digest(""));
    }

    @Test public void rejectAnotherLockEvenWithIdenticalTailOrChangedKeyOrLongerAuthorization() {
        String tag = new Lease(sample(true),true,T).digest(PAIR);
        for (String key : new String[]{"mac","lockId","keyId","end"}) {
            Map<String,Object> changed = sample(false);
            changed.put(key,switch (key) {
                case "mac" -> "AB:BB:CC:DD:EE:12";
                case "end" -> END + 1;
                default -> 3L;
            });
            assertFalse(new Lease(changed,false,T).authorizes(PAIR,tag,END,T));
        }
    }

    @Test public void clockRollbackAndMissingPostBootNetworkSampleCannotSilentlyRestore() {
        assertEquals(LeasePolicy.INVALID,LeasePolicy.check(true,T,12_000,T,0,T,0,END));
        assertEquals(LeasePolicy.WAIT,LeasePolicy.check(false,T+100,100,T,0,T,0,END));
        assertEquals(T+100,LeasePolicy.check(false,T+100,100,T,0,T,T+100,END));
        assertEquals(LeasePolicy.INVALID,LeasePolicy.check(true,END,7*DAY,T,0,T,0,END));
    }
}
