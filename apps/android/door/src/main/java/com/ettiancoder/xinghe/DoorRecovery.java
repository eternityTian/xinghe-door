package com.ettiancoder.xinghe;

/** No command survives a reboot. Only the user's idle waiting state can be restored. */
final class DoorRecovery {
    static boolean bootAllowed(boolean enabled, int previous, int current, long approvedAt,
                               long lastStop, String tag, String pairId, boolean pending) {
        return enabled && !pending && previous >= 0 && current > previous &&
                approvedAt > 0 && lastStop < approvedAt && tag != null && !tag.isEmpty()
                && pairId != null && pairId.matches("[a-f0-9]{32}");
    }

    static boolean sameGrant(String expected, String actual, boolean cached) {
        return cached && expected != null && !expected.isEmpty() && expected.equals(actual);
    }

    static long left(long wall, long until) {
        return wall <= 0 || until <= wall ? 0 : Math.min(DoorPermit.MAX_DURATION, until - wall);
    }
}
