package com.ettiancoder.locktest;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** The only durable data is a short, sanitized local diagnostic history. */
final class ProbeState {
    enum Bridge { OFF, CONNECTING, WAITING, READING, SENDING }
    private static Bridge bridge = Bridge.OFF;
    private static final Handler timer = new Handler(Looper.getMainLooper());
    private static final Runnable expire = ProbeState::remainingMs;
    private static SharedPreferences history;
    private static TestLease lease;
    private static boolean running;
    private static boolean real;
    private static long due;
    private static String latest = "";

    private ProbeState() {}

    static synchronized void init(Context context) {
        history = context.getSharedPreferences("probe", Context.MODE_PRIVATE);
        latest = history.getString("last", "");
        if (history.getBoolean("running", false)) {
            record("上次测试中断 · 未自动恢复");
        }
    }

    static synchronized void load(TestLease incoming) {
        if (running || lease != null) throw new IllegalStateException();
        lease = incoming;
        if (remainingMs() <= 0) throw new IllegalArgumentException();
        record("已接收 · 仅本次蓝牙读取有效");
    }

    static synchronized void clear() {
        timer.removeCallbacks(expire);
        lease = null;
    }

    static synchronized long remainingMs() {
        if (lease == null) return 0;
        long left = lease.remainingMs(System.currentTimeMillis(), SystemClock.elapsedRealtime());
        timer.removeCallbacks(expire);
        if (left <= 0) {
            clear();
            record("本次钥匙已过期");
        } else {
            timer.postDelayed(expire, left);
        }
        return left;
    }

    static synchronized String lockData() {
        if (!running || !real || lease == null) return null;
        return lease.dataIfValid(System.currentTimeMillis(), SystemClock.elapsedRealtime());
    }

    static synchronized boolean begin(boolean isReal, int seconds, boolean fromGlasses) {
        if (running) return false;
        if (!isReal) clear();
        running = true;
        real = isReal;
        due = SystemClock.elapsedRealtime() + seconds * 1000L;
        bridge = fromGlasses ? Bridge.CONNECTING : Bridge.OFF;
        record(fromGlasses ? "正在连接星河接收" :
                (real ? "蓝牙电量" : "本地模拟") + " · " + (seconds == 0 ? "立即执行" : seconds + " 秒后执行"));
        return true;
    }

    static synchronized Bridge bridge() { return bridge; }

    static synchronized void bridge(Bridge phase, String event) {
        bridge = phase;
        record(event);
    }

    static synchronized void finish(String message) {
        running = false;
        bridge = Bridge.OFF;
        clear();
        record(message);
    }

    static synchronized void record(String message) {
        String stamp = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        latest = message;
        String[] rows = events().split("\n");
        StringBuilder contents = new StringBuilder(stamp + "  " + message);
        for (int i = 0; i < Math.min(rows.length, 11); i++) {
            if (!rows[i].isEmpty()) contents.append('\n').append(rows[i]);
        }
        history.edit().putBoolean("running", running).putString("last", latest)
                .putString("events", contents.toString()).apply();
    }

    static synchronized String events() { return history.getString("events", ""); }
    static synchronized boolean active() { return running; }
    static synchronized String latest() { return latest; }
    static synchronized boolean usingBle() { return running && real; }
    static synchronized long secondsToGo() {
        return Math.max(0L, (due - SystemClock.elapsedRealtime() + 999L) / 1000L);
    }
}
