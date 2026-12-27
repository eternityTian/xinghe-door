package com.ettiancoder.xinghe;

import static com.ettiancoder.xinghe.DoorPermit.*;

import android.Manifest;
import android.app.KeyguardManager;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.ttlock.bl.sdk.api.TTLockClient;
import com.ttlock.bl.sdk.callback.ControlLockCallback;
import com.ttlock.bl.sdk.constant.ControlAction;
import com.ttlock.bl.sdk.entity.ControlLockResult;
import com.ttlock.bl.sdk.entity.LockError;
import com.ttlock.bl.sdk.util.LogUtil;

import java.util.function.IntConsumer;
import java.util.function.Predicate;

/** Single authenticated local action. No request data retained by the callback object. */
final class DoorOperation implements AutoCloseable, ControlLockCallback {
    private final Context app;
    private final Predicate<Lease> takePermit;
    private final Handler main = new Handler(Looper.getMainLooper());
    private IntConsumer done;
    private TTLockClient client;
    private volatile boolean closed;
    private boolean submitted;
    private long deadline;

    DoorOperation(Context context, Predicate<Lease> takePermit, IntConsumer done) {
        this.app = context.getApplicationContext();
        this.takePermit = takePermit;
        this.done = done;
    }

    static boolean permitted(Context c) {
        return c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean ready() {
        BluetoothManager bm = app.getSystemService(BluetoothManager.class);
        return permitted(app) && bm != null && bm.getAdapter() != null && bm.getAdapter().isEnabled();
    }

    void start(Lease lease) {
        if (closed || deadline != 0) return;
        deadline = SystemClock.elapsedRealtime() + 20_000;
        main.postDelayed(() -> finish(submitted ? UNKNOWN : EXPIRED), 20_000);
        try {
            if (lease == null || lease.data == null || !app.getSystemService(KeyguardManager.class).isDeviceSecure()) {
                finish(AUTH); return;
            }
            if (!ready()) { finish(NO_BT); return; }
            LogUtil.setDBG(false);
            client = TTLockClient.getDefault();
            client.prepareBTService(app);
            if (closed || !takePermit.test(lease) || !lease.validAt(System.currentTimeMillis())) {
                finish(EXPIRED); return;
            }
            submitted = true;
            client.controlLock(ControlAction.UNLOCK, lease.data, lease.mac, this);
        } catch (RuntimeException | LinkageError unavailable) {
            finish(submitted ? UNKNOWN : NOT_SENT);
        }
    }

    @Override public void onControlLockSuccess(ControlLockResult result) {
        boolean ok = result != null && result.getControlAction() == ControlAction.UNLOCK;
        main.post(() -> finish(submitted && ok ? SUCCESS : UNKNOWN));
    }

    @Override public void onFail(LockError ignored) {
        // SDK failure is not proof the bolt never moved.
        main.post(() -> finish(submitted ? UNKNOWN : NOT_SENT));
    }

    boolean wasSubmitted() { return submitted; }

    private void finish(int result) {
        if (closed) return;
        if (SystemClock.elapsedRealtime() >= deadline) result = submitted ? UNKNOWN : EXPIRED;
        IntConsumer callback = done;
        close();
        callback.accept(result);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        done = null;
        try { if (client != null) client.stopBTService(); }
        catch (RuntimeException | LinkageError ignored) {}
        client = null;
    }
}
