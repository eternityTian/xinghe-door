package com.ettiancoder.xinghe;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.provider.Settings;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Single-process, main-thread view state. No device address, receipt ID or secret in history. */
final class DailyState {
    static boolean running, checking;
    static String phase = "";
    static Runnable changed;

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("standby", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context) { return prefs(context).getBoolean("enabled", false); }
    static boolean boot(Context context) { return prefs(context).getBoolean("boot", false); }

    static void setEnabled(Context context, boolean enabled) {
        SharedPreferences.Editor edit = prefs(context).edit().putBoolean("enabled", enabled);
        if (enabled) edit.putInt("lastBoot", bootCount(context))
                .putLong("enabledAt", System.currentTimeMillis());
        edit.apply();
    }

    static int bootCount(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    static void setBoot(Context context, boolean value) {
        prefs(context).edit().putBoolean("boot", value).apply();
    }

    static String snapshot(Context context) {
        boolean locked = context.getSystemService(KeyguardManager.class).isDeviceLocked();
        boolean interactive = context.getSystemService(PowerManager.class).isInteractive();
        return (locked ? "已锁定" : "未锁定") + (interactive ? " · 亮屏交互" : " · 非交互");
    }

    static String history(Context context) {
        return prefs(context).getString("events", "");
    }

    static void note(Context context, String message) {
        String now = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(new Date());
        String[] lines = (now + "  " + message + "\n" + history(context)).split("\n", 9);
        StringBuilder shortLog = new StringBuilder();
        for (int i = 0; i < Math.min(8, lines.length); i++) {
            if (!lines[i].isEmpty()) {
                if (i != 0) shortLog.append('\n');
                shortLog.append(lines[i]);
            }
        }
        prefs(context).edit().putString("events", shortLog.toString()).apply();
        refresh();
    }

    static void refresh() { if (changed != null) changed.run(); }
}
