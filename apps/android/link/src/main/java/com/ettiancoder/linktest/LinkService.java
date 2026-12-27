package com.ettiancoder.linktest;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/** A bounded loopback receiver. New peers require explicit approval on the phone. */
public final class LinkService extends Service {
    private static final String START = "com.ettiancoder.linktest.START";
    private static final String STOP = "com.ettiancoder.linktest.STOP";
    private static final String CHANNEL = "local_link";
    private static final int PORT = 38761;
    private static final long DURATION_MS = 5 * 60_000L;
    private static final String EXPIRED = "已满 5 分钟 · 测试已结束";
    private final Handler main = new Handler(Looper.getMainLooper());
    private Session active;

    public static void start(Context context) {
        context.startForegroundService(new Intent(context, LinkService.class).setAction(START));
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, LinkService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (active != null) {
            if (intent != null && STOP.equals(intent.getAction())
                    && active.id.equals(intent.getIdentifier())) {
                active.finish("已从通知停止测试");
            }
        } else if (intent != null && START.equals(intent.getAction())) {
            active = new Session();
            active.start();
        } else {
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    @Override public void onTimeout(int startId, int fgsType) {
        if (active != null) active.finish("系统已结束前台服务");
        else stopSelf();
    }

    @Override public void onDestroy() {
        if (active != null) active.release("本机测试已停止");
        super.onDestroy();
    }

    private final class Session implements Runnable {
        final String id = Long.toString(SystemClock.elapsedRealtimeNanos());
        final long end = SystemClock.elapsedRealtime() + DURATION_MS;
        final Pairing.Window pairing = Pairing.begin(end);
        // The worker owns the sockets. Closing them here also interrupts accept/read on cancellation.
        private volatile boolean stopped;
        private volatile ServerSocket listener;
        private volatile Socket current;
        private PowerManager.WakeLock wake;
        private final Set<String> seen = new HashSet<>();

        void start() {
            try {
                startForeground(1, notification(id), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                wake = getSystemService(PowerManager.class).newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "LinkTest:localEcho");
                wake.setReferenceCounted(false);
                wake.acquire(DURATION_MS + 2_000L);
                main.postDelayed(() -> finish(EXPIRED), end - SystemClock.elapsedRealtime());
                new Thread(this, "LinkTest-loopback").start();
            } catch (RuntimeException denied) {
                finish("服务启动失败 · 请检查前台服务权限");
            }
        }

        boolean live() {
            return !stopped && SystemClock.elapsedRealtime() < end;
        }

        @Override public void run() {
            try (ServerSocket server = new ServerSocket()) {
                listener = server;
                if (!live()) return;
                server.setReuseAddress(true);
                InetAddress loopback = InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
                server.bind(new InetSocketAddress(loopback, PORT), 4);
                server.setSoTimeout(1_000);
                main.post(() -> {
                    if (active == this && live()) LinkState.opened(end);
                });
                while (live()) {
                    Socket peer;
                    try {
                        peer = server.accept();
                    } catch (SocketTimeoutException poll) {
                        continue;
                    }
                    try (Socket socket = peer) {
                        current = socket;
                        if (live() && socket.getInetAddress().isLoopbackAddress()) echo(socket);
                    } catch (IOException dropped) {
                        // Malformed, stalled or disconnected peers must not stop the next test.
                    } finally {
                        current = null;
                    }
                }
                main.post(() -> finish(EXPIRED));
            } catch (BindException busy) {
                main.post(() -> finish("本机端口被占用 · 未启动监听"));
            } catch (IOException | RuntimeException failure) {
                main.post(() -> finish("本机连接异常 · 测试已停止"));
            }
        }

        // Accept exactly one ASCII line per connection, with a total deadline even for slow senders.
        private void echo(Socket peer) throws IOException {
            long until = Math.min(end, SystemClock.elapsedRealtime() + 1_500);
            BufferedInputStream input = new BufferedInputStream(peer.getInputStream(), 64);
            StringBuilder line = new StringBuilder(69);
            while (live()) {
                long left = until - SystemClock.elapsedRealtime();
                if (left <= 0) return;
                peer.setSoTimeout((int) left);
                int b = input.read();
                if (b == '\n') break;
                if (b < 32 || b > 126 || line.length() == 69) return;
                line.append((char) b);
            }
            if (!live() || SystemClock.elapsedRealtime() >= until) return;
            String request = line.toString();
            if (request.startsWith("PAIR ")) {
                // Never route pairing data through the test counters, history or notification.
                String answer = Pairing.receive(LinkService.this, pairing, request,
                        () -> main.postDelayed(Pairing::pending, Pairing.TIMEOUT));
                if (answer != null && live()) {
                    peer.getOutputStream().write(answer.getBytes(StandardCharsets.US_ASCII));
                }
                return;
            }
            String reply = LinkProtocol.reply(request);
            if (reply == null) return;
            String messageId = line.substring(5);
            if (seen.add(messageId)) {
                // Bound RAM and pending UI work even if another app floods this local test port.
                if (seen.size() > 4096) {
                    stopped = true;
                    main.post(() -> finish("消息数量过多 · 已停止测试"));
                    return;
                }
                String snapshot = displaySnapshot();
                main.post(() -> {
                    if (active == this) LinkState.received(messageId, snapshot);
                });
            }
            // The response is protocol-only. Device state never leaves this application.
            if (live()) peer.getOutputStream().write(reply.getBytes(StandardCharsets.US_ASCII));
        }

        void finish(String reason) {
            if (active != this) return;
            release(reason);
            stopSelf();
        }

        void release(String reason) {
            active = null;
            stopped = true;
            Pairing.stop(pairing);
            main.removeCallbacksAndMessages(null);
            close(listener);
            close(current);
            if (wake != null && wake.isHeld()) wake.release();
            stopForeground(STOP_FOREGROUND_REMOVE);
            LinkState.closed(reason);
        }
    }

    private static void close(Closeable socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) { }
    }

    private String displaySnapshot() {
        try {
            boolean locked = getSystemService(KeyguardManager.class).isDeviceLocked();
            boolean interactive = getSystemService(PowerManager.class).isInteractive();
            Display screen = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            String state = switch (screen == null ? Display.STATE_UNKNOWN : screen.getState()) {
                case Display.STATE_OFF -> "OFF";
                case Display.STATE_ON -> "ON";
                case Display.STATE_DOZE -> "DOZE";
                case Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND";
                case Display.STATE_ON_SUSPEND -> "ON_SUSPEND";
                case Display.STATE_VR -> "VR";
                default -> "未知";
            };
            return (locked ? "已锁定" : "未锁定") + (interactive ? " · 可交互" : " · 非交互")
                    + " · 屏幕 " + state;
        } catch (RuntimeException unavailable) {
            return "屏幕和锁定状态未获取";
        }
    }

    private Notification notification(String id) {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "本机通信测试", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, LinkService.class)
                .setAction(STOP).setIdentifier(id), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("星河接收")
                .setContentText("本机配对和通信测试中，最多运行 5 分钟")
                .setContentIntent(open).setOngoing(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this,
                        android.R.drawable.ic_menu_close_clear_cancel), "停止测试", stop).build())
                .build();
    }
}
