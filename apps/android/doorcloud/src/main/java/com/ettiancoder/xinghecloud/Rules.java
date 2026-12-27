package com.ettiancoder.xinghecloud;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Fail closed. No exception contains a response value or secret. */
final class Rules {
    static final int OK=1, TRANSIENT=-1, LOGIN=-2, REVOKED=-3, BAD_LOGIN=-4;
    static final int PAGE_SIZE=50, MAX_PAGES=100;
    static final long MAX_END=253402271999999L;
    static final class Failure extends Exception {
        final int code;
        Failure(int code) { this.code = code; }
    }

    static void require(boolean valid, int code) throws Failure {
        if (!valid) throw new Failure(code);
    }

    static String text(Object value, int max, int code) throws Failure {
        require(value instanceof String && !((String)value).trim().isEmpty()
                && ((String)value).length() <= max, code);
        return (String)value;
    }

    static long number(Object value) throws Failure {
        if (value instanceof Integer || value instanceof Long) return ((Number)value).longValue();
        if (value instanceof String s && s.matches("-?[0-9]{1,19}")) {
            try { return Long.parseLong(s); } catch (NumberFormatException ignored) { }
        }
        throw new Failure(TRANSIENT);
    }

    static String hash(String password) throws Failure {
        byte[] raw = password.getBytes(StandardCharsets.UTF_8);
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(raw);
            StringBuilder out = new StringBuilder(32);
            for (byte b : digest) out.append(Character.forDigit((b >>> 4) & 15, 16))
                    .append(Character.forDigit(b & 15, 16));
            Arrays.fill(digest, (byte)0);
            return out.toString();
        } catch (NoSuchAlgorithmException e) { throw new Failure(TRANSIENT); }
        finally { Arrays.fill(raw, (byte)0); }
    }

    static boolean validProfile(String p) { return p != null && p.matches("[a-f0-9]{32}"); }

    static final class Target {
        final String profile, mac;
        final int lock, key, hours;
        final long end;
        Target(String profile, int lock, int key, String mac, long end, int hours) throws Failure {
            require(validProfile(profile) && lock > 0 && key > 0 && mac != null
                    && mac.matches("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")
                    && !"00:00:00:00:00:00".equals(mac) && !"FF:FF:FF:FF:FF:FF".equals(mac)
                    && end > 0 && end <= MAX_END && (hours == 24 || hours == 168), REVOKED);
            this.profile=profile; this.lock=lock; this.key=key; this.mac=mac; this.end=end; this.hours=hours;
        }

        void checkStored(Map<String,Object> record) throws Failure {
            require(profile.equals(record.get("profile")), LOGIN);
            require(lock == number(record.get("lockId")) && key == number(record.get("keyId"))
                    && mac.equals(record.get("mac")) && end <= number(record.get("end"))
                    && hours == number(record.get("hours")), REVOKED);
        }
    }

    static final class Pages {
        private final Target target;
        private final Set<Long> seen = new HashSet<>();
        private long total=-1, size, count;
        private int next=1;
        private Map<?,?> match;

        Pages(Target target) { this.target = target; }

        boolean add(Map<String,Object> page) throws Failure {
            long n = number(page.get("pageNo")), pages = number(page.get("pages"));
            long all = number(page.get("total")), per = number(page.get("pageSize"));
            require(n == next && n <= MAX_PAGES && all >= 0 && all <= MAX_PAGES * 1000L
                    && per > 0 && per <= 1000 && pages <= MAX_PAGES && (pages == (all+per-1)/per
                    || (all == 0 && pages == 1)) && (n <= pages || (all == 0 && n == 1)), TRANSIENT);
            require(total == -1 || (total == all && size == per && count == pages), TRANSIENT);
            total=all; size=per; count=pages;
            require(page.get("list") instanceof List<?>, TRANSIENT);
            List<?> rows = (List<?>)page.get("list");
            require(rows.size() == Math.min(per, all - (n-1)*per), TRANSIENT);
            for (Object item : rows) {
                require(item instanceof Map<?,?>, TRANSIENT);
                Map<?,?> row = (Map<?,?>)item;
                long id = number(row.get("keyId"));
                require(id > 0 && seen.add(id), TRANSIENT);
                if (id == target.key) match = row;
            }
            next++;
            return n == pages || all == 0;
        }

        Map<String,Object> result(long now) throws Failure {
            require(total >= 0 && seen.size() == total && next > count, TRANSIENT);
            require(match != null && number(match.get("lockId")) == target.lock
                    && target.mac.equalsIgnoreCase(text(match.get("lockMac"),17,TRANSIENT)), REVOKED);
            require(number(match.get("keyStatus")) == 110401 && number(match.get("userType")) == 110302
                    && number(match.get("keyRight")) == 1, REVOKED);
            if (match.containsKey("keyType")) require(number(match.get("keyType")) == 0, REVOKED);
            for (String k : new String[]{"weekDays","startDay","endDay","cycleConfig","cycles",
                    "cycleType","recurring","recurringInfo","startTime","endTime"})
                require(!match.containsKey(k), REVOKED);
            long start = number(match.get("startDate")), end = number(match.get("endDate"));
            require(0 < start && start <= now && now < end && end <= target.end, REVOKED);
            Map<String,Object> out = new LinkedHashMap<>();
            out.put("site","cn"); out.put("kind","period"); out.put("status",110401);
            out.put("type",110302); out.put("right",1); out.put("lockId",target.lock);
            out.put("keyId",target.key); out.put("mac",target.mac); out.put("start",start);
            out.put("end",end); out.put("issued",now); out.put("hours",target.hours);
            out.put("cached",true); out.put("lockData",text(match.get("lockData"),65536,TRANSIENT));
            return out;
        }
    }
}
