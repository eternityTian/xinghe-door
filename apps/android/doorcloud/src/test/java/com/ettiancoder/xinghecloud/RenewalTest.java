package com.ettiancoder.xinghecloud;

import static com.ettiancoder.xinghecloud.Rules.*;
import static com.ettiancoder.xinghecloud.Renewal.Route.*;
import static org.junit.Assert.*;

import org.junit.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Offline only: all transport inputs and outputs are synthetic in-memory maps. */
public final class RenewalTest {
    private static final String PROFILE="aa".repeat(16), MAC="12:34:56:AA:BB:CC";
    private static final long NOW=1_800_000_000_000L, END=NOW+7L*86_400_000L;
    private final AtomicLong clock = new AtomicLong(NOW);
    private final Queue<Map<String,Object>> replies = new ArrayDeque<>();
    private final List<Renewal.Route> routes = new ArrayList<>();
    private final List<Map<String,String>> sent = new ArrayList<>();
    private final List<Map<String,Object>> checkpoints = new ArrayList<>();
    private final Renewal.Transport fake = (route,fields) -> {
        routes.add(route); sent.add(fields);
        return replies.remove();
    };

    private static Target target() throws Failure {
        return new Target(PROFILE,12,21,MAC,END,168);
    }

    private static Map<String,Object> row() {
        return new HashMap<>(Map.of("lockId",12,"keyId",21,"lockMac",MAC.toLowerCase(Locale.ROOT),
                "userType","110302","keyStatus","110401","keyRight",1,
                "startDate",NOW-10_000,"endDate",END,"lockData","synthetic-only"));
    }

    private static Map<String,Object> token(String id) {
        return Map.of("access_token","a-"+id,"refresh_token","r-"+id,"expires_in",1000);
    }

    private static Map<String,Object> page(Map<String,Object> row) {
        return Map.of("pageNo",1,"pageSize",50,"pages",1,"total",1,"list",List.of(row));
    }

    private Renewal.Output bind() throws Failure {
        return new Renewal(fake,clock::get,target()).bind("app","secret","user","abc");
    }

    private Renewal.Output resume(Map<String,Object> profile) throws Failure {
        return new Renewal(fake,clock::get,target()).resume(profile,checkpoints::add);
    }

    private Map<String,Object> provisioned() throws Failure {
        replies.add(token("1"));
        replies.add(page(row()));
        return bind().save;
    }

    @Test public void isolatedEndpointsAndMinimalPayload() throws Exception {
        replies.add(token("1"));
        Map<String,Object> item = row();
        item.put("noKeyPwd","not-exported");
        item.put("lockAlias","not-exported");
        replies.add(page(item));
        Renewal.Output out=bind();
        assertEquals(List.of(TOKEN,LIST),routes);
        assertEquals("900150983cd24fb0d6963f7d28e17f72",sent.get(0).get("password"));
        assertEquals(Set.of("clientId","clientSecret","username","password"),sent.get(0).keySet());
        assertEquals(Set.of("clientId","accessToken","date","pageNo","pageSize"),sent.get(1).keySet());
        assertEquals(14,out.payload.size());
        assertEquals(MAC,out.payload.get("mac"));
        assertEquals(true,out.payload.get("cached"));
        assertEquals("period",out.payload.get("kind"));
        assertEquals("synthetic-only",out.payload.get("lockData"));
        assertEquals(NOW,out.payload.get("issued"));
        assertEquals(END,out.payload.get("end"));
        assertEquals(Set.of("profile","lockId","keyId","mac","end","cap","hours","clientId",
                "clientSecret","access","refresh","rotate"),out.save.keySet());
        for (String key : List.of("lockData","password","username","noKeyPwd","lockAlias"))
            assertFalse(out.save.containsKey(key));
        for (String key : List.of("clientId","clientSecret","access","refresh","noKeyPwd","lockAlias"))
            assertFalse(out.payload.containsKey(key));
    }

    @Test public void earlyRotationUsesOnlyRefreshThenPersistsRotatedPair() throws Exception {
        Map<String,Object> profile=provisioned();
        clock.addAndGet(910_000);
        replies.add(token("2"));
        replies.add(page(row()));
        Renewal.Output out=resume(profile);
        assertEquals(List.of(TOKEN,LIST,TOKEN,LIST),routes);
        assertEquals("refresh_token",sent.get(2).get("grant_type"));
        assertEquals("r-1",sent.get(2).get("refresh_token"));
        assertFalse(sent.get(2).containsKey("password"));
        assertEquals("a-2",sent.get(3).get("accessToken"));
        assertEquals("r-2",out.save.get("refresh"));
        assertEquals("r-2",checkpoints.get(0).get("refresh"));
    }

    @Test public void invalidTokenRefreshIsBoundedAndRestartsPagination() throws Exception {
        Map<String,Object> profile=provisioned();
        replies.add(Map.of("pageNo",1,"pageSize",1,"pages",2,"total",2,"list",List.of(row())));
        replies.add(Map.of("errcode","10004"));
        replies.add(token("2"));
        replies.add(Map.of("errcode",10004));
        assertEquals(LOGIN,assertThrows(Failure.class,()->resume(profile)).code);
        assertEquals(List.of(TOKEN,LIST,LIST,LIST,TOKEN,LIST),routes);
        assertEquals("1",sent.get(5).get("pageNo"));
        assertEquals(1,checkpoints.size());
        assertEquals("r-2",checkpoints.get(0).get("refresh"));
    }

    @Test public void failedListingAfterRefreshCanResumeWithNewTokens() throws Exception {
        Map<String,Object> stored=provisioned();
        assertTrue(checkpoints.isEmpty());
        stored.put("cap",END-5000);
        replies.add(Map.of("errcode",10004));
        replies.add(token("replaced"));
        replies.add(Map.of("errcode",30006));
        assertEquals(-30006,assertThrows(Failure.class,()->resume(stored)).code);
        Map<String,Object> recovered=checkpoints.get(0);
        assertEquals("r-replaced",recovered.get("refresh"));
        assertEquals(END-5000,recovered.get("cap"));
        assertFalse(recovered.containsKey("lockData"));
        Map<String,Object> shorter=row();
        shorter.put("endDate",END-5000);
        replies.add(page(shorter));
        assertEquals(END-5000,resume(recovered).payload.get("end"));
        assertEquals("a-replaced",sent.get(sent.size()-1).get("accessToken"));
    }

    @Test public void failedCheckpointStopsBeforeNextNetworkRequest() throws Exception {
        Map<String,Object> stored=provisioned();
        replies.add(Map.of("errcode",10004));
        replies.add(token("replaced"));
        Failure failure=assertThrows(Failure.class,()->new Renewal(fake,clock::get,target())
                .resume(stored, fresh -> { throw new Failure(TRANSIENT); }));
        assertEquals(TRANSIENT,failure.code);
        assertEquals(List.of(TOKEN,LIST,LIST,TOKEN),routes);
    }

    @Test public void partialPagesAndRepeatsAreTransientNotAuthoritative() throws Exception {
        Pages pages=new Pages(target());
        Map<String,Object> first=Map.of("pageNo",1,"pageSize",1,"pages",2,"total",2,"list",List.of(row()));
        assertFalse(pages.add(first));
        assertEquals(TRANSIENT,assertThrows(Failure.class,()->pages.result(NOW)).code);
        Map<String,Object> second=new HashMap<>(first);
        second.put("pageNo",2);
        assertEquals(TRANSIENT,assertThrows(Failure.class,()->pages.add(second)).code);
        Map<String,Object> broken=new HashMap<>(page(row()));
        broken.put("total",2);
        assertEquals(TRANSIENT,assertThrows(Failure.class,()->new Pages(target()).add(broken)).code);
    }

    @Test public void absentTargetOnlyRevokedAfterCompletePages() throws Exception {
        Pages pages=new Pages(target());
        assertTrue(pages.add(Map.of("pageNo",1,"pageSize",50,"pages",0,"total",0,"list",List.of())));
        assertEquals(REVOKED,assertThrows(Failure.class,()->pages.result(NOW)).code);
        Map<String,Object> other=row();
        other.put("keyId",22);
        Pages full=new Pages(target());
        assertFalse(full.add(Map.of("pageNo",1,"pageSize",1,"pages",2,"total",2,"list",List.of(other))));
        assertTrue(full.add(Map.of("pageNo",2,"pageSize",1,"pages",2,"total",2,"list",List.of(row()))));
        assertEquals(21,full.result(NOW).get("keyId"));
    }

    @Test public void explicitRevocationAndWrongTargetNeverAccepted() throws Exception {
        for (Map.Entry<String,?> change : List.of(
                Map.entry("keyStatus","110402"),Map.entry("keyStatus",110405),
                Map.entry("keyStatus",110408),Map.entry("keyStatus",110410),
                Map.entry("keyRight",0),Map.entry("userType",110301),Map.entry("keyType",4),
                Map.entry("weekDays",List.of(1)),Map.entry("startDay",1),Map.entry("endDay",2),
                Map.entry("lockId",44),Map.entry("keyId",22),Map.entry("lockMac","12:34:56:AA:BB:EE"),
                Map.entry("startDate",0),Map.entry("startDate",NOW+1),
                Map.entry("endDate",1),Map.entry("endDate",NOW),Map.entry("endDate",END+1))) {
            Map<String,Object> bad=row();
            bad.put(change.getKey(),change.getValue());
            Pages pages=new Pages(target());
            pages.add(page(bad));
            assertEquals(REVOKED,assertThrows(Failure.class,()->pages.result(NOW)).code);
        }
    }

    @Test public void scopeOfStoredProfileAndShortestEndAreEnforced() throws Exception {
        Map<String,Object> saved=provisioned();
        saved.put("profile","bb".repeat(16));
        assertEquals(LOGIN,assertThrows(Failure.class,()->resume(saved)).code);
        saved.put("profile",PROFILE);
        saved.put("keyId",22);
        assertEquals(REVOKED,assertThrows(Failure.class,()->resume(saved)).code);
        assertEquals(2,routes.size());
        saved.put("keyId",21);
        Map<String,Object> shorter=row();
        shorter.put("endDate",END-1000);
        replies.add(page(shorter));
        Renewal.Output shortResult=resume(saved);
        assertEquals(END-1000,shortResult.save.get("cap"));
        replies.add(page(row()));
        assertEquals(REVOKED,assertThrows(Failure.class,()->resume(shortResult.save)).code);
    }

    @Test public void incorrectLoginAndQuotaDifferFromRevocation() throws Exception {
        replies.add(Map.of("errcode",10007));
        assertEquals(-10007,assertThrows(Failure.class,this::bind).code);
        replies.add(Map.of("errcode",30006));
        assertEquals(-30006,assertThrows(Failure.class,this::bind).code);
        assertThrows(Failure.class,()->number(1.0));
        assertThrows(Failure.class,()->number(true));
        assertThrows(Failure.class,()->number(" 1"));
        assertThrows(Failure.class,()->new Target(PROFILE,12,21,"00:00:00:00:00:00",END,168));
    }

    @Test public void normalizeMainlandAccountsWithoutChangingOtherNames() throws Exception {
        for (String name : List.of("13900000000"," 8613900000000 ","+8613900000000","＋86 139-0000-0000")) {
            replies.add(token("1"));
            replies.add(page(row()));
            new Renewal(fake,clock::get,target()).bind("app","secret",name,"abc");
            assertEquals("+8613900000000",sent.get(sent.size()-2).get("username"));
        }
        for (String name : List.of("test-user@example.invalid","user-1","+441234567890","1390000"))
            assertEquals(name,Renewal.account(name));
    }

    @Test public void onlySafeDiagnosticCodesLeaveLogin() throws Exception {
        for (int code : List.of(10000,10001,10003,10004,10007,10011,30006,30007,30008,80000)) {
            replies.add(Map.of("errcode",code,"errmsg","private"));
            Failure failure=assertThrows(Failure.class,this::bind);
            assertEquals(-code,failure.code);
            assertNull(failure.getMessage());
        }
        replies.add(Map.of("errcode",99999,"errmsg","private"));
        assertEquals(TRANSIENT,assertThrows(Failure.class,this::bind).code);
        assertFalse(routes.contains(LIST));
        assertTrue(checkpoints.isEmpty());
    }
}
