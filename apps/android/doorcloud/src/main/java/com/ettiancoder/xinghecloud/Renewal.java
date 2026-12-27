package com.ettiancoder.xinghecloud;

import static com.ettiancoder.xinghecloud.Rules.*;

import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Only these two form endpoints exist. Storage and network have no Android IPC privileges. */
final class Renewal {
    enum Route { TOKEN, LIST }

    interface Transport {
        Map<String,Object> post(Route route, Map<String,String> form) throws Failure;
    }

    interface Checkpoint {
        void save(Map<String,Object> profile) throws Failure;
    }

    static final class Output {
        final Map<String,Object> save, payload;
        Output(Map<String,Object> save, Map<String,Object> payload) {
            this.save = save;
            this.payload = payload;
        }
    }

    private final Transport network;
    private final LongSupplier clock;
    private final Target target;
    private String client, secret, access, refresh;
    private long rotate, cap, original;
    private Checkpoint checkpoint;

    Renewal(Transport network, LongSupplier clock, Target target) {
        this.network=network; this.clock=clock; this.target=target;
        this.cap=this.original=target.end;
    }

    Output bind(String id, String secret, String username, String password) throws Failure {
        client = text(id,1024,BAD_LOGIN).trim();
        this.secret = text(secret,1024,BAD_LOGIN).trim();
        require(clock.getAsLong() < target.end, REVOKED);
        String user = account(text(username,1024,BAD_LOGIN));
        require(password != null && !password.isEmpty() && password.length() <= 4096, BAD_LOGIN);
        token(Map.of("clientId",client,"clientSecret",this.secret,"username",user,"password",hash(password)),true);
        return synchronize();
    }

    static String account(String input) {
        String user = input.trim();
        String digits = user.replace('＋','+').replaceAll("[\\s() 　-]","");
        if (digits.matches("1[3-9][0-9]{9}")) return "+86"+digits;
        if (digits.matches("861[3-9][0-9]{9}")) return "+"+digits;
        if (digits.matches("[+]861[3-9][0-9]{9}")) return digits;
        return user;
    }

    Output resume(Map<String,Object> stored, Checkpoint checkpoint) throws Failure {
        require(stored != null, LOGIN);
        target.checkStored(stored);
        this.checkpoint=checkpoint;
        original = number(stored.get("end"));
        cap = Math.min(cap, number(stored.get("cap")));
        require(clock.getAsLong() < cap, REVOKED);
        client = text(stored.get("clientId"),1024,LOGIN);
        secret = text(stored.get("clientSecret"),1024,LOGIN);
        access = text(stored.get("access"),8192,LOGIN);
        refresh = text(stored.get("refresh"),8192,LOGIN);
        rotate = number(stored.get("rotate"));
        if (clock.getAsLong() >= rotate) renewToken();
        return synchronize();
    }

    private static long code(Map<String,Object> data) throws Failure {
        return data.containsKey("errcode") ? number(data.get("errcode")) : 0;
    }

    private static void check(Map<String,Object> data, long code, boolean login) throws Failure {
        // Whitelist diagnostic codes. Never relay the server message or a user-supplied value.
        if (code == 30006 || code == 30007 || code == 80000) throw new Failure(-(int)code);
        if (code == 10000 || code == 10001 || code == 10003 || code == 10004
                || code == 10007 || code == 10011 || code == 30008)
            throw new Failure(login ? -(int)code : LOGIN);
        if (code == -2018 || code == -2025) throw new Failure(REVOKED);
        require(code == 0 && !data.containsKey("error"), TRANSIENT);
    }

    private void renewToken() throws Failure {
        token(Map.of("clientId",client,"clientSecret",secret,"grant_type","refresh_token",
                "refresh_token",refresh),false);
        // A provider may invalidate the previous refresh token immediately. Only
        // a previously verified profile may checkpoint tokens before listing.
        if (checkpoint != null) checkpoint.save(record(cap));
    }

    private void token(Map<String,String> form, boolean first) throws Failure {
        long before = clock.getAsLong();
        Map<String,Object> data = network.post(Route.TOKEN, form);
        check(data, code(data), first);
        access = text(data.get("access_token"),8192,TRANSIENT);
        refresh = text(data.get("refresh_token"),8192,TRANSIENT);
        long seconds = number(data.get("expires_in"));
        require(seconds > 0 && seconds <= (MAX_END - before) / 1000, TRANSIENT);
        long ttl = seconds * 1000;
        rotate = before + ttl - Math.min(86_400_000L, ttl / 10);
    }

    private Output synchronize() throws Failure {
        // Discard all previous pages after refreshing. Never mix tokens in one lookup.
        for (int attempt=0; attempt<2; attempt++) {
            Pages pages = new Pages(target);
            for (int page=1; page<=MAX_PAGES; page++) {
                Map<String,Object> data = network.post(Route.LIST, Map.of("clientId",client,
                        "accessToken",access, "pageNo",String.valueOf(page),
                        "pageSize",String.valueOf(PAGE_SIZE), "date",String.valueOf(clock.getAsLong())));
                long error = code(data);
                if (error == 10004 && attempt == 0) { renewToken(); break; }
                check(data,error,false);
                if (!pages.add(data)) continue;
                Map<String,Object> payload = pages.result(clock.getAsLong());
                long end = number(payload.get("end"));
                require(end <= cap, REVOKED);
                return new Output(record(end),payload);
            }
        }
        throw new Failure(TRANSIENT);
    }

    private Map<String,Object> record(long end) {
        // An explicit allowlist prevents a server field, password or key payload
        // from becoming part of the long-lived token record.
        Map<String,Object> save = new HashMap<>();
        save.put("profile",target.profile);
        save.put("lockId",target.lock); save.put("keyId",target.key);
        save.put("mac",target.mac); save.put("hours",target.hours);
        save.put("end",original); save.put("cap",end);
        save.put("clientId",client); save.put("clientSecret",secret);
        save.put("access",access); save.put("refresh",refresh); save.put("rotate",rotate);
        return save;
    }
}
