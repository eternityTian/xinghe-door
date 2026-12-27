package com.ettiancoder.xinghe;

import static com.ettiancoder.xinghe.BatteryPolicy.*;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;

/** User-visible standby. The only route to BLE is a verified relay QUERY. */
public final class BatteryService extends Service {
    private static final String RELAY = "com.ettiancoder.xingherelay";
    private static final String START = "xinghe.START", CHECK = "xinghe.CHECK", STOP = "xinghe.STOP";
    private static final String CHANNEL = "standby";
    private static final int NOTIFICATION = 6;
    private static final int ARM = 1, READY = 2, QUERY = 3, RESULT = 4, ACK = 5, FAIL = 6, CANCEL = 7, NACK = 8;
    private static BatteryService live;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String instance = Long.toString(SystemClock.elapsedRealtimeNanos());
    private final Requests requests = new Requests();
    private long deadline;
    private boolean check, retryUsed, stopped;
    private Bridge bridge;
    private BatteryReader reader;
    private PowerManager.WakeLock wake;
    private int pending;
    private boolean sent;

    static boolean notifications(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled()
                && (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    static void start(Context context, boolean check) {
        if (live != null) return;
        try {
            context.startForegroundService(new Intent(context, BatteryService.class)
                    .setAction(check ? CHECK : START));
        } catch (RuntimeException denied) {
            DailyState.setEnabled(context, false);
            DailyState.note(context, "系统未允许启动，请打开星河助手重试");
        }
    }

    static void stop(Context context) {
        DailyState.setEnabled(context, false);
        if (live != null) live.end("已停止待命");
        else context.stopService(new Intent(context, BatteryService.class));
    }

    @Override public IBinder onBind(Intent ignored) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action)) {
            if (live == this && instance.equals(intent.getIdentifier())) end("已从通知停止");
            else if (live == null) stopSelf(startId);
            return live == this && !check ? START_STICKY : START_NOT_STICKY;
        }
        if (live == this) return check ? START_NOT_STICKY : START_STICKY;
        if (stopped || !(START.equals(action) || CHECK.equals(action)
                || (intent == null && DailyState.enabled(this)))) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        live = this;
        check = CHECK.equals(action);
        try {
            if (!notifications(this)) {
                end("请允许前台通知后再开启");
                return START_NOT_STICKY;
            }
            if (!check && !BatteryReader.permitted(this)) {
                end("请允许附近设备权限");
                return START_NOT_STICKY;
            }
            startForeground(NOTIFICATION, notification("正在连接星河配对"), check
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            long now = SystemClock.elapsedRealtime();
            KeyVault.Info grant = KeyVault.info(this);
            if (check) {
                if (grant != null || KeyVault.expiresAt(this) > System.currentTimeMillis()) {
                    end("已有授权，不能启动无钥匙自检");
                    return START_NOT_STICKY;
                }
                DailyState.setEnabled(this, false);
                deadline = now + CHECK_MS;
            } else {
                if (!getSystemService(KeyguardManager.class).isDeviceSecure()) {
                    end("请先设置手机锁屏密码");
                    return START_NOT_STICKY;
                }
                long left = KeyVault.expiresAt(this) - System.currentTimeMillis();
                if (left <= 0 || (grant == null && !DailyState.enabled(this))) {
                    end(left > 0 ? "请先联网校时再试" : "授权已失效，请重新导入");
                    return START_NOT_STICKY;
                }
                deadline = now + left;
            }
            DailyState.running = true;
            DailyState.checking = check;
            DailyState.phase = "正在连接星河配对";
            DailyState.refresh();
            main.postDelayed(this::expire, Math.max(1, deadline - SystemClock.elapsedRealtime()));
            connect();
        } catch (RuntimeException failure) {
            end("启动失败，请检查蓝牙、通知和系统后台限制");
        }
        return check || stopped ? START_NOT_STICKY : START_STICKY;
    }

    private void connect() {
        if (stopped || expired()) return;
        bridge = new Bridge();
        bridge.connect();
    }

    private void phase(String value) {
        DailyState.phase = value;
        DailyState.refresh();
        try {
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(value));
        } catch (RuntimeException ignored) { }
    }

    private void expire() {
        if (!check) KeyVault.info(this); // Let the vault evict an expired credential.
        end(check ? "无钥匙自检已结束" : "授权到期，请重新导入");
    }

    private boolean expired() {
        if (SystemClock.elapsedRealtime() < deadline
                && (check || KeyVault.expiresAt(this) > System.currentTimeMillis())) return false;
        expire();
        return true;
    }

    private void query(int id) {
        if (stopped || expired()) return;
        if (!notifications(this)) { end("通知已关闭，待命已停止"); return; }
        switch (requests.offer(id)) {
            case IGNORE -> { return; }
            case BUSY -> { bridge.send(RESULT, id, BUSY); return; }
            case ACCEPT -> pending = id;
        }
        try {
            wake = getSystemService(PowerManager.class).newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "Xinghe:BatteryQuery");
            wake.setReferenceCounted(false);
            wake.acquire(READ_MS + 3_000);
            DailyState.note(this, (check ? "自检收到请求 · " : "收到查询 · ") + DailyState.snapshot(this));
            if (check) { answer(id, REIMPORT); return; }
            if (!getSystemService(KeyguardManager.class).isDeviceSecure()) {
                answer(id, AUTH);
                return;
            }
            KeyVault.Info grant = KeyVault.info(this);
            if (grant == null) { answer(id, REIMPORT); return; }
            phase(grant.cached ? "正在读取门锁电量" : "正在查找门锁广播");
            reader = new BatteryReader(this, grant, value -> answer(id, value));
            reader.start();
        } catch (RuntimeException | LinkageError unavailable) {
            answer(id, BLE_ERROR);
        }
    }

    private final Runnable noAck = () -> {
        if (pending != 0 && sent) {
            DailyState.note(this, "星河配对未确认回执");
            finishRequest();
        }
    };

    private void answer(int id, int value) {
        if (stopped || sent || pending != id || bridge == null || expired()) return;
        sent = true;
        if (reader != null) reader.close();
        reader = null;
        DailyState.note(this, check ? "自检回传未导入 · 未使用蓝牙" : describe(value));
        if (!bridge.send(RESULT, id, value)) {
            bridge.lost();
            return;
        }
        main.postDelayed(noAck, 2_000);
    }

    private void finishRequest() {
        main.removeCallbacks(noAck);
        requests.finish(pending);
        pending = 0;
        sent = false;
        if (reader != null) reader.close();
        reader = null;
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
        if (!stopped && bridge != null && bridge.ready) {
            if (expired()) return;
            phase(standby());
        }
    }

    private String standby() {
        if (check) return "无钥匙自检中 · 5 分钟";
        return KeyVault.info(this) == null ? "等待系统联网校时" : "已待命 · 等待眼镜查询";
    }

    private final class Bridge implements ServiceConnection {
        private final Handler handler = new Handler(Looper.getMainLooper(), this::receive);
        private final Messenger local = new Messenger(handler);
        private Messenger peer;
        private int uid;
        private boolean bound, ready;

        void connect() {
            try {
                PackageManager pm = getPackageManager();
                uid = pm.getPackageUid(RELAY, 0);
                if (!trusted(uid)) { end("星河配对签名不一致"); return; }
                Intent intent = new Intent().setClassName(RELAY, RELAY + ".BatteryRelayService");
                bound = true;
                if (!bindService(intent, this, Context.BIND_AUTO_CREATE)) {
                    end("请先安装匹配版本的星河配对");
                    return;
                }
                handler.postDelayed(() -> {
                    if (bridge == this && !ready) end("连接星河配对超时");
                }, 8_000);
            } catch (PackageManager.NameNotFoundException missing) {
                end("请先安装星河配对");
            } catch (RuntimeException denied) {
                end("请检查星河配对的签名与权限");
            }
        }

        private boolean trusted(int sender) {
            try {
                PackageManager pm = getPackageManager();
                return sender == uid && uid == pm.getPackageUid(RELAY, 0)
                        && pm.checkSignatures(getPackageName(), RELAY) == PackageManager.SIGNATURE_MATCH;
            } catch (PackageManager.NameNotFoundException | RuntimeException denied) {
                return false;
            }
        }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (bridge != this || peer != null) return;
            if (!RELAY.equals(name.getPackageName()) || !trusted(uid)) { end("配对服务身份不符"); return; }
            peer = new Messenger(binder);
            if (!send(ARM, 0, 0)) lost();
        }

        private boolean receive(Message message) {
            if (bridge != this || stopped || peer == null || !trusted(message.sendingUid)) return true;
            switch (message.what) {
                case READY -> {
                    if (ready || expired()) return true;
                    ready = true;
                    DailyState.setEnabled(BatteryService.this, !check);
                    phase(standby());
                    DailyState.note(BatteryService.this, DailyState.phase);
                }
                case QUERY -> { if (ready) query(message.arg1); }
                case ACK, NACK -> {
                    if (pending > 0 && pending == message.arg1 && (sent || message.what == NACK)) {
                        DailyState.note(BatteryService.this, message.what == ACK
                                ? "星河配对已确认回执" : "本次回传失败，可重新查询");
                        finishRequest();
                    }
                }
                case FAIL -> end(message.arg1 == 1 ? "请到星河配对生成配对码并完成配对" : "星河配对不可用");
            }
            return true;
        }

        boolean send(int what, int arg1, int arg2) {
            if (peer == null) return false;
            Message message = Message.obtain(null, what, arg1, arg2);
            message.replyTo = local;
            try {
                peer.send(message);
                return true;
            } catch (RemoteException | RuntimeException disconnected) { return false; }
        }

        @Override public void onBindingDied(ComponentName name) { lost(); }
        @Override public void onNullBinding(ComponentName name) { lost(); }
        @Override public void onServiceDisconnected(ComponentName name) { lost(); }

        void lost() {
            if (bridge != this || stopped) return;
            if (retryUsed) { end("配对连接已中断，请手动重新开启"); return; }
            retryUsed = true;
            detach();
            finishRequest();
            phase("连接中断 · 尝试重新连接");
            main.postDelayed(BatteryService.this::connect, 2_000);
        }

        void detach() {
            bridge = null;
            handler.removeCallbacksAndMessages(null);
            send(CANCEL, 0, 0);
            peer = null;
            if (bound) {
                bound = false;
                try { unbindService(this); } catch (IllegalArgumentException ignored) { }
            }
        }
    }

    private void end(String reason) {
        if (stopped) return;
        stopped = true;
        if (live == this) live = null;
        main.removeCallbacksAndMessages(null);
        if (bridge != null) {
            if (pending != 0 && !sent) bridge.send(RESULT, pending, OFFLINE);
            bridge.detach();
        }
        finishRequest();
        DailyState.running = DailyState.checking = false;
        DailyState.setEnabled(this, false);
        DailyState.phase = reason;
        DailyState.note(this, reason);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onTimeout(int startId, int type) { end("系统限制，待命已停止"); }
    @Override public void onDestroy() {
        if (live == this) end("服务已停止");
        super.onDestroy();
    }

    private Notification notification(String detail) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "眼镜查询待命", NotificationManager.IMPORTANCE_LOW));
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, BatteryService.class).setAction(STOP).setIdentifier(instance), flags);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(check ? "星河助手 · 无钥匙自检" : "星河助手 · 门锁电量")
                .setContentText(detail)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this,
                        android.R.drawable.ic_menu_close_clear_cancel), "停止", stop).build())
                .build();
    }
}
