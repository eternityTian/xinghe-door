package com.ettiancoder.locktest;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

/** One binding, one request. Only integer control fields cross the application boundary. */
final class BatteryBridge implements ServiceConnection, AutoCloseable {
    private static final String PACKAGE = "com.ettiancoder.linktest";
    private static final int ARM = 1, READY = 2, QUERY = 3, RESULT = 4, ACK = 5, FAILED = 6, CANCEL = 7;
    static final int READ_FAILED = -1, TIMEOUT = -2, CANCELLED = -3, EXPIRED = -4, UNAVAILABLE = -5;

    interface Listener {
        void ready();
        void query();
        void ended(String reason);
    }

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger local = new Messenger(main);
    private Messenger remote;
    private int uid, request;
    private boolean bindingAttempted, armed, sent, closed, remoteEnded;

    BatteryBridge(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void bind() {
        PackageManager pm = context.getPackageManager();
        try {
            uid = pm.getPackageUid(PACKAGE, 0);
            if (pm.checkSignatures(context.getPackageName(), PACKAGE) != PackageManager.SIGNATURE_MATCH) {
                listener.ended("星河接收签名不一致 · 未连接");
                return;
            }
            Intent intent = new Intent().setClassName(PACKAGE, PACKAGE + ".BatteryRelayService");
            bindingAttempted = true;
            if (!context.bindService(intent, this, Context.BIND_AUTO_CREATE)) {
                listener.ended("请更新星河接收后再试");
            }
            else main.postDelayed(() -> {
                if (!armed) listener.ended("连接星河接收超时");
            }, 8_000);
        } catch (PackageManager.NameNotFoundException missing) {
            listener.ended("请先安装星河接收");
        } catch (RuntimeException denied) {
            listener.ended("连接失败 · 请检查星河接收版本和权限");
        }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (closed || remote != null) return;
        int seconds = (int) Math.min(300, ProbeState.remainingMs() / 1000);
        if (seconds < 1) {
            listener.ended("本次钥匙已过期");
            return;
        }
        remote = new Messenger(binder);
        if (!send(ARM, seconds, 0)) listener.ended("星河接收连接失败");
    }

    private boolean receive(Message message) {
        if (closed || remote == null || message.sendingUid != uid) return true;
        switch (message.what) {
            case READY -> {
                if (!armed) {
                    armed = true;
                    listener.ready();
                }
            }
            case QUERY -> {
                if (armed && request == 0 && message.arg1 > 0) {
                    request = message.arg1;
                    listener.query();
                }
            }
            case ACK -> {
                if (sent && message.arg1 == request) {
                    remoteEnded = true;
                    listener.ended("");
                }
            }
            case FAILED -> {
                remoteEnded = true;
                listener.ended(message.arg1 == 1 ? "请先在星河接收完成配对" : "星河接收已停止或不可用");
            }
        }
        return true;
    }

    void respond(int value) {
        if (closed || sent || request <= 0) return;
        sent = true;
        if (send(RESULT, request, value)) {
            main.postDelayed(() -> listener.ended("接收端未确认回执"), 2_000);
        } else listener.ended("回传电量失败");
    }

    private boolean send(int what, int a, int b) {
        Message message = Message.obtain(null, what, a, b);
        message.replyTo = local;
        try {
            remote.send(message);
            return true;
        } catch (RemoteException | RuntimeException unavailable) {
            return false;
        }
    }

    @Override public void onServiceDisconnected(ComponentName name) { disconnected(); }
    @Override public void onBindingDied(ComponentName name) { disconnected(); }
    @Override public void onNullBinding(ComponentName name) { disconnected(); }

    private void disconnected() {
        if (closed) return;
        remoteEnded = true;
        listener.ended("星河接收已断开");
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        if (remote != null && !remoteEnded) {
            if (request > 0 && !sent) send(RESULT, request, CANCELLED);
            send(CANCEL, 0, 0);
        }
        remote = null;
        if (bindingAttempted) {
            bindingAttempted = false;
            try { context.unbindService(this); } catch (IllegalArgumentException ignored) { }
        }
    }
}
