package com.ettiancoder.xinghe;

import static com.ettiancoder.xinghe.DoorPermit.*;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Local status and a write-ahead marker. Never persist a command to retry. */
final class DoorJournal {
    static final int NONE = -1;
    static int mode = NONE;
    static String phase = "";
    static Runnable changed;
    static boolean busy;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("door-events-v1", Context.MODE_PRIVATE);
    }

    static void refresh() { if (changed != null) changed.run(); }

    static String history(Context c) { return prefs(c).getString("events", ""); }

    static String snapshot(Context c) {
        boolean locked = c.getSystemService(KeyguardManager.class).isDeviceLocked();
        boolean awake = c.getSystemService(PowerManager.class).isInteractive();
        return (locked ? "已锁屏" : "未锁屏") + (awake ? " · 亮屏" : " · 息屏");
    }

    private static boolean append(Context c, String message, SharedPreferences.Editor editor) {
        String time = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
        String[] lines = (time + "  " + message + "\n" + history(c)).split("\n", 51);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < Math.min(50, lines.length); i++) {
            if (!lines[i].isEmpty()) {
                if (i != 0) out.append('\n');
                out.append(lines[i]);
            }
        }
        return editor.putString("events", out.toString()).commit();
    }

    static void note(Context c, String s) { append(c, s, prefs(c).edit()); refresh(); }

    static boolean begin(Context c, String label, boolean test) {
        if (prefs(c).contains("pending")) return false;
        // A process loss anywhere from COMMIT through delivery must not restore standby.
        return append(c, label + (test ? "收到演练请求" : "收到开锁请求") + " · " + snapshot(c),
                prefs(c).edit().remove("optIn").remove("pairId")
                        .putString("pending",label).putBoolean("couldMove",false));
    }

    private static int boot(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    static boolean coolingDown(Context c) {
        SharedPreferences p = prefs(c);
        if (!p.contains("sentAt")) return false;
        int current = boot(c);
        if (current < 0) return true;
        long now = SystemClock.elapsedRealtime();
        long previous = p.getInt("boot",-1) == current ? p.getLong("sentAt",now) : 0;
        return now - previous < 30_000L;
    }

    static boolean submit(Context c, String label) {
        if (!label.equals(prefs(c).getString("pending", "")) || prefs(c).getBoolean("couldMove",false))
            return false;
        int current = boot(c);
        return current >= 0 && !coolingDown(c) && prefs(c).edit().putBoolean("couldMove", true)
                .putLong("sentAt",SystemClock.elapsedRealtime()).putInt("boot",current).commit();
    }

    static boolean finish(Context c, String label, int code) {
        if (!label.equals(prefs(c).getString("pending", ""))) return false;
        return append(c, label + describe(code),
                prefs(c).edit().remove("pending").remove("couldMove").remove("optIn").remove("pairId"));
    }

    static boolean interrupted(Context c) {
        SharedPreferences store = prefs(c);
        String label = store.getString("pending", null);
        if (label == null) return false;
        int code = store.getBoolean("couldMove", true) ? UNKNOWN : NOT_SENT;
        finish(c, label, code);
        phase = "上次中断 · " + describe(code);
        DoorNotifications.alert(c, phase, false);
        return true;
    }
}
