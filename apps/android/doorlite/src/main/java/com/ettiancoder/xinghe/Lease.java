package com.ettiancoder.xinghe;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/** A single authenticated IPC payload. Never persist this or pass it to an SDK callback. */
final class Lease {
    final String mac, data;
    final long expiresAt, end, issued;
    private final long lockId, keyId;

    private static long number(Map<String,Object> fields, String name) {
        Object value = fields.get(name);
        if (value instanceof Long n && n > 0) return n;
        throw new IllegalArgumentException();
    }

    private static String string(Map<String,Object> fields, String name) {
        if (fields.get(name) instanceof String value) return value;
        throw new IllegalArgumentException();
    }

    Lease(Map<String,Object> fields, boolean test, long now) {
        if (fields.size() != (test ? 7 : 8)) throw new IllegalArgumentException();
        mac = string(fields,"mac");
        lockId = number(fields,"lockId");
        keyId = number(fields,"keyId");
        long start = number(fields,"start");
        end = number(fields,"end");
        issued = number(fields,"issued");
        expiresAt = number(fields,"expiresAt");
        if (!LeasePolicy.validMac(mac) || !LeasePolicy.validId(lockId) || !LeasePolicy.validId(keyId)
                || expiresAt > LeasePolicy.until(start,end,issued,24) || !validAt(now))
            throw new IllegalArgumentException();
        data = test ? null : string(fields,"lockData");
        if (!test && (data.length() > 65536 || data.trim().isEmpty()
                || !StandardCharsets.UTF_8.newEncoder().canEncode(data)
                || data.getBytes(StandardCharsets.UTF_8).length > 65536))
            throw new IllegalArgumentException();
    }

    boolean validAt(long now) { return issued <= now && now < expiresAt; }

    String tail() { return mac.replace(":","").substring(8); }

    String digest(String pairId) {
        if (pairId == null || !pairId.matches("[0-9a-f]{32}")) throw new IllegalArgumentException();
        try {
            String identity = "xinghe-lite-v1 " + pairId + " " + mac + " " + lockId + " " + keyId;
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.US_ASCII));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hash) hex.append(Character.forDigit((b >>> 4) & 15,16))
                    .append(Character.forDigit(b & 15,16));
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(); }
    }

    boolean authorizes(String pairId, String expectedDigest, long approvedEnd, long now) {
        return data != null && validAt(now) && end <= approvedEnd && digest(pairId).equals(expectedDigest);
    }
}
