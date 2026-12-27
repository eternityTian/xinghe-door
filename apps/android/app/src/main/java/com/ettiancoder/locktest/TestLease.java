package com.ettiancoder.locktest;

/** Short-lived, in-memory credential for a battery probe. All times are milliseconds. */
final class TestLease {
    private static final long MAX_LIFETIME_MS = 5 * 60_000L;
    private static final long MAX_SKEW_MS = 30_000L;

    private final long initialWallMs;
    private final long initialElapsedMs;
    private final long budgetMs;
    private long lastWallMs;
    private long lastElapsedMs;
    private String data;

    TestLease(String data, String status, long start, long end, long issuedAt,
              long nowWallMs, long nowElapsedMs) {
        // Check positive ranges before subtracting so even malformed timestamps cannot overflow.
        if (!"110401".equals(status) || !validData(data) || nowElapsedMs < 0
                || start <= 0 || nowWallMs < start || nowWallMs >= end
                || issuedAt < start || issuedAt >= end
                || Math.abs(nowWallMs - issuedAt) > MAX_SKEW_MS) {
            throw new IllegalArgumentException("测试凭据无效或已过期");
        }
        this.data = data;
        initialWallMs = lastWallMs = nowWallMs;
        initialElapsedMs = lastElapsedMs = nowElapsedMs;
        // A slow transfer consumes part of the five minutes. A fast issuer clock grants no extra time.
        long ageMs = Math.max(0L, nowWallMs - issuedAt);
        budgetMs = Math.min(MAX_LIFETIME_MS - ageMs, end - nowWallMs);
    }

    private static boolean validData(String value) {
        if (value == null || value.isEmpty() || value.length() > 65_536) return false;
        boolean hasContent = false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isISOControl(ch)) return false;
            if (!Character.isWhitespace(ch) && !Character.isSpaceChar(ch)) hasContent = true;
        }
        return hasContent;
    }

    synchronized long remainingMs(long nowWallMs, long nowElapsedMs) {
        if (data == null) return 0;
        if (nowWallMs < lastWallMs || nowElapsedMs < lastElapsedMs) {
            data = null;
            return 0;
        }
        lastWallMs = nowWallMs;
        lastElapsedMs = nowElapsedMs;
        long usedMs = Math.max(nowWallMs - initialWallMs, nowElapsedMs - initialElapsedMs);
        if (usedMs >= budgetMs) {
            data = null;
            return 0;
        }
        return budgetMs - usedMs;
    }

    synchronized String dataIfValid(long nowWallMs, long nowElapsedMs) {
        return remainingMs(nowWallMs, nowElapsedMs) > 0 ? data : null;
    }
}
