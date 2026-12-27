package com.ettiancoder.linktest;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Updated on the main thread by the service and activity. Only display-safe data is saved. */
final class LinkState {
    private static SharedPreferences prefs;
    private static long end;
    private static boolean opening;
    private static int glasses;
    private static int checks;
    private static String reason = "";

    private LinkState() {}

    static void init(Context context) {
        if (prefs != null) return;
        prefs = context.getApplicationContext().getSharedPreferences("link", Context.MODE_PRIVATE);
        glasses = prefs.getInt("glasses", 0);
        checks = prefs.getInt("checks", 0);
        reason = prefs.getString("reason", "");
        if (prefs.getBoolean("running", false)) closed("上次接收已中断");
    }

    static boolean requestStart() {
        if (opening || active()) return false;
        opening = true;
        return true;
    }

    static void opened(long endElapsedMs) {
        opening = false;
        end = endElapsedMs;
        reason = "";
        glasses = checks = 0;
        note("开始接收 · 本轮计数已清零");
    }

    static void received(String id, String snapshot) {
        if (!active()) return;
        // These prefixes are labels supplied by the sender, not proof of identity.
        String source;
        if (id.startsWith("g")) {
            source = "眼镜旋钮";
            glasses++;
        } else if (id.startsWith("v")) {
            source = "眼镜语音";
            glasses++;
        } else if (id.startsWith("adb")) {
            source = "USB 自检";
            checks++;
        } else if (id.startsWith("p")) {
            source = "手机自检";
            checks++;
        } else {
            source = "其他来源";
        }
        String suffix = id.substring(id.length() - 6).toUpperCase(Locale.ROOT);
        note("收到 " + source + "  #" + suffix + "\n" + snapshot);
    }

    static void closed(String message) {
        opening = false;
        end = 0;
        reason = message;
        note(message);
    }

    static void note(String message) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        String[] old = history().split("\n\n");
        StringBuilder rows = new StringBuilder(time).append("    ").append(message);
        for (int i = 0; i < Math.min(11, old.length); i++) {
            if (!old[i].isEmpty()) rows.append("\n\n").append(old[i]);
        }
        prefs.edit().putString("events", rows.toString()).putBoolean("running", active())
                .putInt("glasses", glasses).putInt("checks", checks).putString("reason", reason).apply();
    }

    static boolean active() { return end != 0; }
    static boolean opening() { return opening; }
    static long secondsLeft() { return Math.max(0, (end - SystemClock.elapsedRealtime() + 999) / 1000); }
    static int glasses() { return glasses; }
    static int checks() { return checks; }
    static String reason() { return reason; }
    static String history() { return prefs.getString("events", ""); }
}
