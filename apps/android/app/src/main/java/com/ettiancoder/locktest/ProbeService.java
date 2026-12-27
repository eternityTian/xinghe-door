package com.ettiancoder.locktest;

import android.Manifest;
import android.app.AlarmManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;

/** One user-started test per process. All state transitions run on the main thread. */
public final class ProbeService extends Service {
    private static final String START = "com.ettiancoder.locktest.START";
    private static final String CANCEL = "com.ettiancoder.locktest.CANCEL";
    private static final String CHANNEL = "probe";
    private static final int NOTIFICATION = 1;
    private static final long READ_TIMEOUT_MS = 25_000;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Run active;

    public static void start(Context context, boolean real, int delaySeconds) {
        if (delaySeconds < 0 || delaySeconds > 120) throw new IllegalArgumentException("delaySeconds");
        context.startForegroundService(new Intent(context, ProbeService.class).setAction(START)
                .putExtra("real", real).putExtra("delay", delaySeconds));
    }

    static void waitForGlasses(Context context) {
        context.startForegroundService(new Intent(context, ProbeService.class).setAction(START)
                .putExtra("glasses", true).putExtra("real", true).putExtra("delay", 0));
    }

    public static void cancel(Context context) {
        context.stopService(new Intent(context, ProbeService.class));
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (active != null) {
            if (intent != null && CANCEL.equals(intent.getAction())
                    && active.id.equals(intent.getIdentifier())) {
                active.finish("已取消测试");
            }
            return START_NOT_STICKY;
        }
        if (intent == null || !START.equals(intent.getAction())) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean real = intent.getBooleanExtra("real", false);
        boolean glasses = intent.getBooleanExtra("glasses", false);
        int delay = intent.getIntExtra("delay", -1);
        if (delay < 0 || delay > 120 || (glasses && (!real || delay != 0))) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ProbeState.begin(real, delay, glasses)) {
            active = new Run(real, delay, glasses);
            active.start();
        }
        return START_NOT_STICKY;
    }

    @Override public void onTimeout(int startId, int fgsType) {
        if (active != null) active.finish("系统限制 · 前台服务已超时");
        else stopSelf();
    }

    @Override public void onDestroy() {
        if (active != null) active.release("服务已停止 · 已取消测试");
        super.onDestroy();
    }

    private final class Run implements BatteryBridge.Listener {
        final String id = Long.toString(SystemClock.elapsedRealtimeNanos());
        final boolean real;
        final long started = SystemClock.elapsedRealtime();
        final long startUptime = SystemClock.uptimeMillis();
        final long due;
        final BatteryBridge bridge;
        final long grantEnd;
        long deadline;
        String pendingResult;
        final AlarmManager clock = getSystemService(AlarmManager.class);
        final AlarmManager.OnAlarmListener alarm = () -> whenDue("定时器");
        boolean dispatched;
        boolean alarmSet;
        PowerManager.WakeLock wakeLock;
        BatteryProbe battery;

        Run(boolean real, int delay, boolean glasses) {
            this.real = real;
            due = started + delay * 1000L;
            bridge = glasses ? new BatteryBridge(ProbeService.this, this) : null;
            grantEnd = glasses ? started + ProbeState.remainingMs() : 0;
            deadline = glasses ? grantEnd : due + READ_TIMEOUT_MS;
        }

        void start() {
            try {
                startForeground(NOTIFICATION, notification(real, bridge != null, id), real
                        ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                        : ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                wakeLock = getSystemService(PowerManager.class).newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "LockTest:delayedProbe");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(deadline - SystemClock.elapsedRealtime() + 5_000);
                if (bridge != null) {
                    // This route never schedules an automatic read. Only query() can start BLE.
                    checkExpiry();
                    if (active == this) bridge.bind();
                    return;
                }
                // Handler time excludes deep sleep. Also schedule an elapsed-time callback
                // bound to this running service; neither path may start a second operation.
                if (due > SystemClock.elapsedRealtime()) {
                    try {
                        clock.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, due,
                                "LockTest-probe", alarm, handler);
                        alarmSet = true;
                    } catch (RuntimeException denied) {
                        ProbeState.record("系统定时器不可用 · 继续进程内计时");
                    }
                }
                handler.post(() -> whenDue("进程计时"));
            } catch (RuntimeException e) {
                finish("测试未启动 · 请检查前台服务和系统权限");
            }
        }

        long remainingGrant() {
            return Math.min(grantEnd - SystemClock.elapsedRealtime(), ProbeState.remainingMs());
        }

        void checkExpiry() {
            if (active != this || pendingResult != null) return;
            long remaining = remainingGrant();
            if (remaining <= 0) {
                if (dispatched) complete(BatteryBridge.EXPIRED, "钥匙已过期 · 已停止读取");
                else finish("钥匙已过期 · 未执行读取");
            } else {
                handler.postDelayed(this::checkExpiry, Math.min(1_000, remaining));
            }
        }

        @Override public void ready() {
            if (active != this) return;
            if (remainingGrant() <= 0) finish("本次钥匙已过期");
            else ProbeState.bridge(ProbeState.Bridge.WAITING, "已连接星河接收 · 等待眼镜查询");
        }

        @Override public void query() {
            if (active != this || dispatched) return;
            dispatched = true;
            ProbeState.bridge(ProbeState.Bridge.READING, "收到眼镜查询" + displaySnapshot());
            long left = remainingGrant();
            if (left <= 0) {
                complete(BatteryBridge.EXPIRED, "本次钥匙已过期");
                return;
            }
            deadline = SystemClock.elapsedRealtime() + Math.min(READ_TIMEOUT_MS, left);
            read();
        }

        @Override public void ended(String reason) {
            if (active != this) return;
            if (pendingResult == null) finish(reason);
            else finish(pendingResult + " · " + (reason.isEmpty() ? "星河接收已确认" : reason));
        }

        void cancelAlarm() {
            if (alarmSet) {
                alarmSet = false;
                try { clock.cancel(alarm); } catch (RuntimeException ignored) { }
            }
        }

        void whenDue(String via) {
            if (bridge != null || active != this || dispatched) return;
            long now = SystemClock.elapsedRealtime();
            if (now < due) {
                handler.postDelayed(() -> whenDue("进程计时"), due - now);
                return;
            }
            dispatched = true;
            cancelAlarm();
            long elapsed = now - started;
            long sleep = Math.max(0, elapsed - (SystemClock.uptimeMillis() - startUptime));
            long late = now - due;
            ProbeState.record(via + " · 实际 " + elapsed + " ms · 休眠约 " + sleep + " ms");
            if (now >= deadline || (real && late > 5_000)) {
                finish("计时延迟过长 · 未执行测试");
                return;
            }
            read();
        }

        void read() {
            ProbeState.record((real ? "读取前" : "模拟前") + displaySnapshot());
            handler.postDelayed(() -> complete(BatteryBridge.TIMEOUT, "测试超时 · 未收到回执"),
                    Math.max(0, deadline - SystemClock.elapsedRealtime()));
            if (!real) {
                final boolean initiallyLocked = lockedAndIdle();
                handler.postDelayed(() -> {
                    if (active != this) return;
                    long actualLateness = SystemClock.elapsedRealtime() - due - 400;
                    String summary = actualLateness > 2_000 ? "模拟延迟" :
                            initiallyLocked && lockedAndIdle() ? "锁屏模拟通过" : "模拟完成 · 未确认锁屏";
                    complete(0, summary + " · 未使用蓝牙");
                }, 400);
                return;
            }
            try {
                if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    complete(BatteryBridge.UNAVAILABLE, "未读取 · 缺少附近设备权限");
                    return;
                }
                BluetoothManager manager = getSystemService(BluetoothManager.class);
                BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
                if (adapter == null || !adapter.isEnabled()) {
                    complete(BatteryBridge.UNAVAILABLE, "未读取 · 蓝牙未开启或不可用");
                    return;
                }
                // Recheck expiry after the delay. The credential never enters an Intent or timer.
                String data = ProbeState.lockData();
                if (data == null || data.isEmpty()) {
                    complete(BatteryBridge.EXPIRED, "未读取 · 请重新载入有效钥匙");
                    return;
                }
                battery = new BatteryProbe((value, message) -> handler.post(() -> complete(value, message)));
                battery.read(ProbeService.this, data);
            } catch (SecurityException e) {
                complete(BatteryBridge.UNAVAILABLE, "读取失败 · 请检查附近设备权限");
            } catch (RuntimeException | LinkageError e) {
                complete(BatteryBridge.READ_FAILED, "读取失败 · 蓝牙服务或 SDK 不可用");
            }
        }

        void complete(int value, String message) {
            if (active != this || pendingResult != null) return;
            if (bridge != null && remainingGrant() <= 0) {
                value = BatteryBridge.EXPIRED;
                message = "本次钥匙已过期";
            } else if (SystemClock.elapsedRealtime() >= deadline) {
                value = BatteryBridge.TIMEOUT;
                message = "测试超时 · 未收到有效回执";
            }
            if (bridge == null) {
                finish(message);
                return;
            }
            pendingResult = message;
            handler.removeCallbacksAndMessages(null);
            ProbeState.clear();
            ProbeState.bridge(ProbeState.Bridge.SENDING, "读取结束" + displaySnapshot());
            pendingResult = closeBattery(pendingResult);
            bridge.respond(value);
        }

        void finish(String message) {
            if (active != this) return;
            release(message);
            stopSelf();
        }

        String closeBattery(String message) {
            try {
                if (battery != null) battery.close();
            } catch (RuntimeException | LinkageError e) {
                message += " · SDK 清理异常";
            } finally {
                battery = null;
            }
            return message;
        }

        void release(String message) {
            active = null;
            cancelAlarm();
            handler.removeCallbacksAndMessages(null);
            String snapshot = displaySnapshot();
            try {
                if (bridge != null) bridge.close();
            } finally {
                message = closeBattery(message);
                if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
                stopForeground(STOP_FOREGROUND_REMOVE);
                ProbeState.finish(message + snapshot);
            }
        }
    }

    private Notification notification(boolean real, boolean glasses, String id) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "锁屏测试", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags);
        PendingIntent cancel = PendingIntent.getService(this, 1, new Intent(this, ProbeService.class)
                .setAction(CANCEL).setIdentifier(id), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(glasses ? "眼镜电量查询" : real ? "蓝牙电量测试" : "本地模拟测试")
                .setContentText(glasses ? "仅响应一次查询，钥匙过期后自动停止" :
                        real ? "仅尝试读取一次电量，结束后自动停止" : "等待本地回执，不使用蓝牙")
                .setContentIntent(open)
                .setOngoing(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this,
                        android.R.drawable.ic_menu_close_clear_cancel), "取消测试", cancel).build())
                .build();
    }

    private boolean lockedAndIdle() {
        return getSystemService(KeyguardManager.class).isDeviceLocked()
                && !getSystemService(PowerManager.class).isInteractive();
    }

    private String displaySnapshot() {
        try {
            boolean locked = getSystemService(KeyguardManager.class).isDeviceLocked();
            boolean interactive = getSystemService(PowerManager.class).isInteractive();
            Display screen = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            return " · 设备" + (locked ? "已锁定" : "未锁定")
                    + " · " + (interactive ? "可交互" : "非交互") + " · 屏幕 "
                    + displayName(screen == null ? Display.STATE_UNKNOWN : screen.getState());
        } catch (RuntimeException unavailable) {
            // A failed diagnostic must not prevent releasing the radio and wake lock.
            return " · 屏幕和锁定状态未获取";
        }
    }

    private static String displayName(int state) {
        return switch (state) {
            case Display.STATE_OFF -> "OFF";
            case Display.STATE_ON -> "ON";
            case Display.STATE_DOZE -> "DOZE";
            case Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND";
            case Display.STATE_ON_SUSPEND -> "ON_SUSPEND";
            case Display.STATE_VR -> "VR";
            default -> "未知";
        };
    }
}
