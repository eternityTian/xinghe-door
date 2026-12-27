package com.ettiancoder.xingherelay;

import android.app.*;
import android.content.Intent;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.GeneralSecurityException;
import javax.crypto.SecretKey;

/** User starts this short, one-time window, then switches to the RayNeo host. */
public final class PairService extends Service {
    private static final String CHANNEL = "pairing";
    private static final String STOP = "stop";
    static volatile String message = "";
    static volatile PairService current;
    volatile String pin;
    volatile long end;
    private volatile boolean cancelled;
    private volatile ServerSocket server;
    private volatile Socket peer;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override public IBinder onBind(Intent intent) { return null; }

    private Notification notice() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "临时配对", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, PairService.class)
                .setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.orbit)
                .setContentTitle("星河配对 · 仅限本机").setContentText("90 秒内有效，锁屏即取消")
                .setContentIntent(open).setOngoing(true).setTimeoutAfter(90000)
                .addAction(new Notification.Action.Builder(null, "取消", stop).build()).build();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || !Intent.ACTION_RUN.equals(intent.getAction())) {
            cancel();
        } else if (current == null && !cancelled) {
            startForeground(17, notice());
            current = this;
            end = SystemClock.elapsedRealtime() + 90000;
            message = "正在准备配对";
            main.postDelayed(this::cancel, 90000);
            new Thread(this::listen, "Pair-window").start();
        }
        return START_NOT_STICKY;
    }

    private boolean live() {
        return !cancelled && SystemClock.elapsedRealtime() < end &&
                !getSystemService(KeyguardManager.class).isKeyguardLocked()
                && getSystemService(PowerManager.class).isInteractive();
    }

    private void listen() {
        try (ServerSocket listener = new ServerSocket()) {
            server = listener;
            if (PairKey.load() != null || !live()) return;
            listener.setReuseAddress(true);
            listener.bind(Protocol.local(38771), 1);
            listener.setSoTimeout(500);
            pin = Protocol.pin();
            message = "请切换到雷鸟应用，在「星河电量」输入下方数字";
            int attempts = 0;
            while (live() && attempts < 3) {
                Socket next;
                try { next = listener.accept(); }
                catch (SocketTimeoutException ignored) { continue; }
                try (Socket socket = next) {
                    peer = socket;
                    if (!live() || !socket.getInetAddress().isLoopbackAddress()) continue;
                    attempts++;
                    long until = Math.min(end, SystemClock.elapsedRealtime() + 4000);
                    Protocol p = new Protocol(true, Protocol.line(socket,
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
                    synchronized (this) {
                        if (!live()) break;
                        SecretKey stored = PairKey.insert(candidate);
                        pin = null;
                        message = "已配对，请前往「星河助手」";
                        try { Protocol.write(socket, p.paired(stored)); }
                        catch (IOException e) { message = "回执中断，请解除后重配"; }
                        return;
                    }
                } catch (IOException | IllegalArgumentException invalid) {
                    // Never log raw bytes, PINs, or key material.
                } finally { peer = null; }
            }
            if (!cancelled) message = attempts >= 3 ? "尝试次数已用完，请重新生成" : "配对已结束";
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            if (!cancelled) message = "无法配对，请检查端口和手机安全设置";
        } finally { main.post(this::cancel); }
    }

    synchronized void cancel() {
        if (cancelled) return;
        cancelled = true;
        if (pin != null && message.startsWith("请切换")) message = "配对窗口已关闭";
        pin = null;
        if (current == this) current = null;
        main.removeCallbacksAndMessages(null);
        close(peer);
        close(server);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onTimeout(int startId) { cancel(); }
    @Override public void onDestroy() { cancel(); super.onDestroy(); }

    static void close(Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) {}
    }
}
