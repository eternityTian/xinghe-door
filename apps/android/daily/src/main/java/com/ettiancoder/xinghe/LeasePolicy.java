package com.ettiancoder.xinghe;

import java.util.regex.Pattern;

/** The cache lifetime is an upper bound. It never extends the original eKey. */
final class LeasePolicy {
    static final long SKEW = 90_000;
    static final long WAIT = -1;
    static final long INVALID = -2;
    private static final Pattern MAC = Pattern.compile("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}");

    private LeasePolicy() {}

    static boolean validId(long value) { return value > 0 && value <= Integer.MAX_VALUE; }

    static boolean validMac(String mac) {
        return mac != null && MAC.matcher(mac).matches()
                && !mac.equals("00:00:00:00:00:00") && !mac.equals("FF:FF:FF:FF:FF:FF");
    }

    static long until(long start, long end, long issued, long hours) {
        if ((hours != 24 && hours != 168) || start <= 0 || start > issued
                || end <= issued || end > 253402271999999L) return INVALID;
        return Math.min(end, issued + hours * 3_600_000L);
    }

    // Use elapsed time through sleep. After reboot also require an independent clock reading.
    static long check(boolean sameBoot, long wall, long elapsed, long anchor, long anchorElapsed,
                      long highWater, long network, long expiry) {
        if (wall <= 0 || elapsed < 0 || anchor <= 0 || anchorElapsed < 0 || highWater < anchor
                || wall >= expiry || highWater >= expiry) return INVALID;
        long now;
        if (sameBoot) {
            if (elapsed < anchorElapsed) return INVALID;
            long projected = anchor + (elapsed - anchorElapsed);
            if (projected < anchor || wall + 5_000 < Math.max(projected, highWater)) return INVALID;
            now = Math.max(highWater, Math.max(projected, wall));
        } else {
            if (network <= 0 || network < highWater || wall < highWater
                    || Math.abs(wall - network) > 5_000) return WAIT;
            now = Math.max(network, wall);
        }
        return now >= expiry ? INVALID : now;
    }
}
