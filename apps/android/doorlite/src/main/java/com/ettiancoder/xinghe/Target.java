package com.ettiancoder.xinghe;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

/** Only rehearsed identity, original cutoff and anti-rollback clock anchors survive a request. */
final class Target {
    private static final String PREFS = "door-lite-binding-v1";
    final String digest, pair, tail;
    final long end;
    private final long now;

    private Target(SharedPreferences p, long now) {
        digest = p.getString("digest","");
        pair = p.getString("pair","");
        tail = p.getString("tail","");
        end = p.getLong("end",0);
        this.now = now;
    }

    static boolean rehearse(Context c, Lease metadata, String pair) {
        int boot = DoorBoot.count(c);
        long wall = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime();
        if (metadata.data != null || !metadata.validAt(wall) || boot < 0) return false;
        return c.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().clear()
                .putString("digest",metadata.digest(pair)).putString("pair",pair)
                .putString("tail",metadata.tail()).putLong("end",metadata.end)
                .putInt("boot",boot).putLong("wall",wall).putLong("elapsed",elapsed)
                .putLong("high",wall).commit();
    }

    private static long networkTime() {
        if (Build.VERSION.SDK_INT >= 33) {
            try { return SystemClock.currentNetworkTimeClock().millis(); }
            catch (RuntimeException ignored) { /* Wait for a trusted time sample after boot. */ }
        }
        return 0;
    }

    static Target load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        if (!p.contains("digest")) return null;
        int boot = DoorBoot.count(c);
        if (boot < 0) return null;
        boolean same = p.getInt("boot",-1) == boot;
        long wall = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime();
        long high = p.getLong("high",0);
        long now = LeasePolicy.check(same,wall,elapsed,p.getLong("wall",0),p.getLong("elapsed",0),
                high,same ? 0 : networkTime(),p.getLong("end",0));
        if (now <= 0) return null;
        Target target = new Target(p,now);
        if (!target.digest.matches("[a-f0-9]{64}") || !target.pair.matches("[a-f0-9]{32}")
                || !target.tail.matches("[A-F0-9]{4}")) return null;
        if ((!same || now - high >= 60_000) && !p.edit().putInt("boot",boot)
                .putLong("wall",now).putLong("elapsed",elapsed).putLong("high",now).commit()) return null;
        return target;
    }

    boolean matches(String tag, String expectedPair) {
        return digest.equals(tag) && pair.equals(expectedPair);
    }

    boolean allows(Lease lease) { return lease.authorizes(pair,digest,end,now); }

    long remaining() { return end - now; }
}
