package com.ettiancoder.xinghe;

/** Pure checks for an authenticated cloud refresh of an existing, finite grant. */
final class RenewalPolicy {
    private RenewalPolicy() {}

    static final class Target {
        final String tag, mac;
        final int lockId, keyId, hours;
        final long end;

        Target(String tag, int lockId, int keyId, String mac, long end, int hours) {
            this.tag = tag;
            this.lockId = lockId;
            this.keyId = keyId;
            this.mac = mac;
            this.end = end;
            this.hours = hours;
        }

        private boolean sameIdentity(Target other) {
            return other != null && tag != null && !tag.isEmpty() && tag.equals(other.tag)
                    && LeasePolicy.validMac(mac) && mac.equals(other.mac)
                    && LeasePolicy.validId(lockId) && lockId == other.lockId
                    && LeasePolicy.validId(keyId) && keyId == other.keyId
                    && (hours == 24 || hours == 168) && hours == other.hours;
        }
    }

    static boolean fresh(long issued, long now) {
        return issued > 0 && now > 0 && Math.abs(issued - now) <= LeasePolicy.SKEW;
    }

    // A later response cannot undo a shorter deadline accepted by a previous refresh.
    // The old local cache deadline is intentionally irrelevant once cloud proof is fresh.
    static boolean permits(Target stored, Target expected, Target next, long priorIssued,
                           long start, long issued, long now) {
        return stored != null && stored.sameIdentity(expected) && stored.end == expected.end
                && stored.sameIdentity(next) && next.end <= stored.end
                && start <= now && priorIssued > 0 && issued > priorIssued && fresh(issued, now)
                && LeasePolicy.until(start, next.end, issued, next.hours) > now;
    }

    static long clock(boolean sameBoot, long wall, long elapsed, long anchor, long anchorElapsed,
                      long highWater, long network, long keyEnd) {
        // After a reboot the wall clock can be temporarily far ahead, even beyond keyEnd.
        // Wait for a trustworthy clock before making an irreversible expiry decision.
        if (!sameBoot && (network <= 0 || wall <= 0 || network < highWater || wall < highWater
                || Math.abs(wall - network) > 5000)) return LeasePolicy.WAIT;
        return LeasePolicy.check(sameBoot, wall, elapsed, anchor, anchorElapsed, highWater,
                network, keyEnd);
    }
}
