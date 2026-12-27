package com.ettiancoder.xingherelay;

import android.app.*;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.GeneralSecurityException;
import javax.crypto.SecretKey;

/** A user opens this one-time window, then enters the code in the local RayNeo host. */
public final class PairService extends Service {
    private static final String CHANNEL = "door-pairing";
    private static final String STOP = "cancel-pair";
    static volatile String message = "";
    static volatile PairService current;
    static Runnable onWindowChanged;
    volatile String pin;
    volatile long end;
    private final String window = Protocol.nonce();
    private volatile boolean cancelled;
    private volatile ServerSocket server;
    private volatile Socket peer;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean registered;
    private final BroadcastReceiver sleep = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) cancel();
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    private Notification notice() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "临时配对", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, PairService.class)
                .setAction(STOP).setIdentifier(window), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(RelayEdition.ICON)
                .setContentTitle(RelayEdition.UNIFIED ? "星河助手 · 眼镜配对" : "星河配对 · 仅限本机")
                .setContentText("90 秒内有效，锁屏即取消")
                .setContentIntent(open).setOngoing(true).setTimeoutAfter(90_000)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null, "取消", stop).build()).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || !Intent.ACTION_RUN.equals(intent.getAction())) {
            if (current == null || (intent != null && STOP.equals(intent.getAction())
                    && window.equals(intent.getIdentifier()))) cancel();
            return START_NOT_STICKY;
        }
        if (current != null || cancelled) return START_NOT_STICKY;
        try {
            startForeground(17, notice());
            current = this;
            DoorRelayService.disconnect();
            end = SystemClock.elapsedRealtime() + 90_000;
            message = "正在准备配对";
            IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(sleep, filter, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(sleep, filter);
            registered = true;
            if (onWindowChanged != null) onWindowChanged.run();
            main.postDelayed(this::cancel, 90_000);
            new Thread(this::listen, "Door-pair-window").start();
        } catch (RuntimeException unavailable) {
            message = "系统未允许配对，请解锁手机后重试";
            cancel();
        }
        return START_NOT_STICKY;
    }

    boolean live() {
        KeyguardManager guard = getSystemService(KeyguardManager.class);
        return !cancelled && current == this && SystemClock.elapsedRealtime() < end
                && !guard.isKeyguardLocked() && !guard.isDeviceLocked()
                && getSystemService(PowerManager.class).isInteractive();
    }

    private void listen() {
        try (ServerSocket listener = new ServerSocket()) {
            server = listener;
            if (PairKey.load(this) != null || !live()) return;
            listener.setReuseAddress(true);
            listener.bind(Protocol.local(Protocol.PAIR_PORT), 1);
            listener.setSoTimeout(350);
            if (!live()) return;
            pin = Protocol.pin();
            message = "请切换到雷鸟「星河开门」粘贴或手动输入。复制不延长有效期，锁屏会取消配对。";
            int attempts = 0;
            while (live() && attempts < 3) {
                Socket next;
                try { next = listener.accept(); }
                catch (SocketTimeoutException ignored) { continue; }
                try (Socket socket = next) {
                    peer = socket;
                    if (!live() || !socket.getInetAddress().isLoopbackAddress()) continue;
                    attempts++;
                    long until = Math.min(end, SystemClock.elapsedRealtime() + 4_000);
                    Protocol p = Protocol.pairing(Protocol.line(socket,
                            () -> until - SystemClock.elapsedRealtime()), Protocol.nonce());
                    Protocol.write(socket, p.challenge());
                    String proof = Protocol.line(socket, () -> until - SystemClock.elapsedRealtime());
                    String code = pin;
                    if (code == null || !live()) break;
                    SecretKey candidate = p.derive(code);
                    if (!p.verify(candidate, proof) || SystemClock.elapsedRealtime() >= until) {
                        Protocol.write(socket, "DENIED\n");
                        continue;
                    }
                    saveAndConfirm(socket, p, candidate, until);
                    return;
                } catch (IOException | IllegalArgumentException malformed) {
                    // Malformed requests count toward the same limit. Never log frames.
                } finally { peer = null; }
            }
            if (current == this) message = attempts >= 3 ? "尝试次数已用完，请重新生成" : "配对已结束";
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            if (current == this) message = "无法配对，请检查端口和手机安全设置";
        } finally {
            pin = null;
            main.post(this::cancel);
        }
    }

    private void saveAndConfirm(Socket socket, Protocol proof, SecretKey candidate, long until)
            throws GeneralSecurityException {
        synchronized (PairKey.class) {
            if (!live() || SystemClock.elapsedRealtime() >= until) return;
            boolean inserted = false;
            try {
                SecretKey stored = PairKey.insert(this, candidate);
                inserted = true;
                pin = null;
                if (!live() || SystemClock.elapsedRealtime() >= until) throw new IOException();
                Protocol.write(socket, proof.paired(stored));
                if (!live()) throw new IOException();
                message = RelayEdition.UNIFIED ? "已配对，请返回助手首页并先演练" : "已配对，请前往「星河助手」单独授权";
            } catch (GeneralSecurityException | IOException | RuntimeException failure) {
                if (current == this) message = "配对未确认，请重新生成配对码";
                if (inserted) {
                    try { PairKey.revoke(this); }
                    catch (IOException failed) { throw new GeneralSecurityException(); }
                }
            }
        }
    }

    void cancel() {
        if (cancelled) return;
        cancelled = true;
        if (current == this) {
            if (message.startsWith("请切换") || message.startsWith("正在准备")) message = "配对窗口已关闭";
            current = null;
            if (onWindowChanged != null) onWindowChanged.run();
        }
        pin = null;
        main.removeCallbacksAndMessages(null);
        if (registered) {
            registered = false;
            unregisterReceiver(sleep);
        }
        close(peer);
        close(server);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onTimeout(int startId) { cancel(); }
    @Override public void onTimeout(int startId, int type) { cancel(); }
    @Override public void onDestroy() { cancel(); super.onDestroy(); }

    static void close(Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }
}
