package com.ettiancoder.xinghe;

import java.security.SecureRandom;

/** Main-thread only. A reboot, process death or new service cannot resurrect a permit. */
final class DoorPermit {
    static final int TEST = 0, VOICE = 1;
    static final int SUCCESS = 1, REHEARSED = 2, NOT_SENT = -1, AUTH = -2, NO_BT = -3,
            UNKNOWN = -4, BUSY = -5, EXPIRED = -6, REFUSED = -7;
    static final long MAX_DURATION = 7L * 24 * 60 * 60_000;
    static final long FRESH_MS = 1500;
    private static final SecureRandom RANDOM = new SecureRandom();

    final int mode;
    final String keyTag;
    final String tag;
    final long issued;
    private long deadline;
    private boolean committed, spent, cancelled;
    private long confirmedAt;
    private int request;

    // The lite service has no local lease to rotate. Its verified binding only
    // limits how long it can wait for a request. The per-request lease and
    // FRESH_MS are still checked independently immediately before dispatch.
    static DoorPermit forBoundTarget(String digest, long now, long serviceEnd, long targetRemaining) {
        if (digest == null || !digest.matches("[a-f0-9]{64}") || now < 0 || serviceEnd <= now || targetRemaining <= 0)
            throw new IllegalArgumentException();
        long wait = Math.min(serviceEnd - now,targetRemaining);
        DoorPermit p = new DoorPermit(VOICE,digest,now,Math.min(wait,MAX_DURATION));
        p.deadline = Math.addExact(now,wait);
        return p;
    }

    DoorPermit(int mode, String keyTag, long start, long duration) {
        if (start < 0 || duration <= 0 || duration > MAX_DURATION || mode < TEST || mode > VOICE
                || keyTag == null || (mode == TEST) != keyTag.isEmpty())
            throw new IllegalArgumentException();
        this.mode = mode;
        this.keyTag = keyTag;
        this.issued = start;
        this.deadline = Math.addExact(start, duration);
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        StringBuilder b = new StringBuilder(32);
        for (byte v : nonce) b.append(Character.forDigit((v >>> 4) & 15,16))
                .append(Character.forDigit(v & 15,16));
        this.tag = b.toString();
    }

    boolean waiting(long now) {
        return !cancelled && !committed && !spent && now >= issued && now < deadline;
    }

    boolean renewed(String key, long now, long remaining) {
        if (mode != VOICE || !keyTag.equals(key) || !waiting(now)
                || remaining <= 0 || remaining > MAX_DURATION) return false;
        deadline = Math.addExact(now,remaining);
        return true;
    }

    boolean commit(int id, int requestedMode, String session, long sentAt, long now) {
        if (!waiting(now) || requestedMode != mode || !tag.equals(session) || id <= 0 ||
                sentAt < issued || sentAt > now || now - sentAt >= FRESH_MS) return false;
        request = id;
        confirmedAt = sentAt;
        committed = true;
        return true;
    }

    boolean spend(int id, String currentKey, long now) {
        if (cancelled || !committed || spent || id != request || mode == TEST
                || now < confirmedAt || now >= deadline || now - confirmedAt >= FRESH_MS
                || !keyTag.equals(currentKey)) return false;
        spent = true;
        return true;
    }

    void cancel() { cancelled = true; }

    static String describe(int code) {
        return switch (code) {
            case SUCCESS -> "门锁返回开锁成功，请现场核实";
            case REHEARSED -> "演练成功 · 未向门锁发送指令";
            case AUTH -> "未执行 · 请解锁手机并重新授权";
            case NO_BT -> "未执行 · 请检查蓝牙与附近设备权限";
            case EXPIRED -> "未执行 · 请求或授权已过期";
            case REFUSED -> "未执行 · 已拒绝请求";
            case NOT_SENT -> "未向门锁发送指令";
            case UNKNOWN -> "结果未知 · 请现场检查门锁，切勿重复发送";
            default -> "本次未执行";
        };
    }
}
