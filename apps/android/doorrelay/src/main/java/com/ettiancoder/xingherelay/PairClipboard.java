package com.ettiancoder.xingherelay;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.os.PersistableBundle;

/** Main thread only. Keep a receipt in the relay process, never a second copy of the PIN. */
final class PairClipboard {
    private static final String MARK = "com.ettiancoder.xinghe.PAIR_COPY";
    private static PairClipboard last;
    private final String marker;
    private final long timestamp;

    PairClipboard(String marker, long timestamp) {
        this.marker = marker;
        this.timestamp = timestamp;
    }

    boolean matches(String other, long time) {
        return timestamp > 0 && time == timestamp && marker.equals(other);
    }

    static boolean canCopy(boolean live, String pin) {
        return live && pin != null && pin.matches("[0-9]{12}");
    }

    private static String marker(ClipDescription description) {
        PersistableBundle extras = description == null ? null : description.getExtras();
        return extras == null ? null : extras.getString(MARK);
    }

    static boolean copy(ClipboardManager clipboard, boolean live, String pin) {
        if (!canCopy(live, pin)) return false;
        try {
            String id = Protocol.nonce();
            ClipData clip = ClipData.newPlainText("星河配对码", pin);
            PersistableBundle extras = new PersistableBundle();
            // ClipDescription.EXTRA_IS_SENSITIVE, also on Android 12.
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            extras.putString(MARK, id);
            clip.getDescription().setExtras(extras);
            clipboard.setPrimaryClip(clip);
            last = null;
            ClipDescription written = clipboard.getPrimaryClipDescription();
            if (id.equals(marker(written))) last = new PairClipboard(id, written.getTimestamp());
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    // Only after the pairing window ends and the page has input focus again.
    // Missing or changed metadata means we leave the clipboard alone.
    static void clearIfOwned(ClipboardManager clipboard) {
        if (last == null) return;
        try {
            ClipDescription current = clipboard.getPrimaryClipDescription();
            if (current == null) return;
            if (last.matches(marker(current), current.getTimestamp())) clipboard.clearPrimaryClip();
            last = null;
        } catch (RuntimeException unavailable) {
            // The system may withdraw access as the activity loses focus.
        }
    }
}
