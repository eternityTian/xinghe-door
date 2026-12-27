package com.ettiancoder.xinghe;

import static com.ettiancoder.xinghe.BatteryPolicy.*;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.ttlock.bl.sdk.api.ExtendedBluetoothDevice;
import com.ttlock.bl.sdk.api.TTLockClient;
import com.ttlock.bl.sdk.callback.GetBatteryLevelCallback;
import com.ttlock.bl.sdk.entity.LockError;
import com.ttlock.bl.sdk.util.LogUtil;

import java.util.Collections;
import java.util.Locale;
import java.util.function.IntConsumer;

/** One main-thread transaction. Broadcast-only imports never fetch lockData. */
final class BatteryReader extends ScanCallback implements AutoCloseable, GetBatteryLevelCallback {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final KeyVault.Info grant;
    private final long end = SystemClock.elapsedRealtime() + READ_MS;
    private IntConsumer done;
    private BluetoothLeScanner scanner;
    private TTLockClient sdk;
    private long scanStartNs;
    private volatile boolean closed;

    BatteryReader(Context context, KeyVault.Info grant, IntConsumer callback) {
        app = context.getApplicationContext();
        this.grant = grant;
        done = callback;
    }

    static boolean permitted(Context context) {
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    void start() {
        try {
            if (!permitted(app)) { finish(DENIED); return; }
            BluetoothManager manager = app.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            if (adapter == null || !adapter.isEnabled()) { finish(BLE_ERROR); return; }
            LogUtil.setDBG(false);
            main.postDelayed(() -> finish(TIMEOUT), READ_MS);
            if (grant.cached) {
                new Thread(this::load, "Xinghe-vault").start();
            } else {
                String mac = grant.mac.toUpperCase(Locale.ROOT);
                if (!matches(mac, mac, 0, 0, 0)) { finish(REIMPORT); return; }
                scanner = adapter.getBluetoothLeScanner();
                if (scanner == null) { finish(BLE_ERROR); return; }
                ScanFilter filter = new ScanFilter.Builder().setDeviceAddress(mac).build();
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_BALANCED).setReportDelay(0).build();
                scanStartNs = SystemClock.elapsedRealtimeNanos();
                scanner.startScan(Collections.singletonList(filter), settings, this);
                main.postDelayed(() -> finish(NO_AD), SCAN_MS);
            }
        } catch (SecurityException denied) {
            finish(DENIED);
        } catch (RuntimeException | LinkageError error) {
            finish(BLE_ERROR);
        }
    }

    private void load() {
        try {
            if (closed) return;
            String key = KeyVault.requireData(app, grant.tag);
            if (!closed) main.post(() -> measure(key));
        } catch (KeyVault.Failure failure) {
            int code = failure.code == AUTH ? AUTH : REIMPORT;
            main.post(() -> finish(code));
        } catch (RuntimeException error) {
            main.post(() -> finish(REIMPORT));
        }
    }

    private boolean authorized() {
        KeyVault.Info current = KeyVault.info(app);
        return current != null && grant.tag.equals(current.tag) && current.cached == grant.cached
                && grant.expiresAt == current.expiresAt && grant.mac.equalsIgnoreCase(current.mac);
    }

    private void measure(String key) {
        if (closed) return;
        try {
            if (key == null || key.isEmpty() || !authorized()) { finish(REIMPORT); return; }
            if (SystemClock.elapsedRealtime() >= end) { finish(TIMEOUT); return; }
            if (!permitted(app)) { finish(DENIED); return; }
            sdk = TTLockClient.getDefault();
            sdk.prepareBTService(app);
            sdk.getBatteryLevel(key, this);
        } catch (SecurityException denied) {
            finish(DENIED);
        } catch (RuntimeException | LinkageError error) {
            finish(BLE_ERROR);
        }
    }

    @Override public void onScanResult(int type, ScanResult result) {
        if (closed || result == null) return;
        main.post(() -> inspect(result));
    }

    private void inspect(ScanResult sample) {
        if (closed || scanner == null || sample.getScanRecord() == null || sample.getDevice() == null) return;
        try {
            if (!matches(grant.mac, sample.getDevice().getAddress(), scanStartNs,
                    sample.getTimestampNanos(), SystemClock.elapsedRealtimeNanos())) return;
            byte[] field = manufacturer(sample.getScanRecord().getBytes());
            if (field == null) return;
            ExtendedBluetoothDevice ad = new ExtendedBluetoothDevice(sample.getDevice(), sample.getRssi(), field);
            if (ad.isDfuMode() || ad.isTelinkGatewayDfuMode() || ad.isSettingMode()
                    || !grant.mac.equalsIgnoreCase(ad.getAddress())) return;
            int result = broadcast(field, ad.getLockType(), ad.getBatteryCapacity());
            if (result > 1000) finish(result);
        } catch (SecurityException denied) {
            finish(DENIED);
        } catch (RuntimeException | LinkageError ignored) {
            // Unknown or incomplete advertisements are never interpreted as a level.
        }
    }

    @Override public void onScanFailed(int code) { main.post(() -> finish(BLE_ERROR)); }
    @Override public void onGetBatteryLevelSuccess(int level) { main.post(() -> finish(measured(level))); }
    @Override public void onFail(LockError error) { main.post(() -> finish(BLE_ERROR)); }

    private void finish(int result) {
        if (closed) return;
        if (SystemClock.elapsedRealtime() >= end) result = TIMEOUT;
        try {
            if (!authorized()) result = REIMPORT;
        } catch (RuntimeException unavailable) {
            result = REIMPORT;
        }
        IntConsumer callback = done;
        close();
        callback.accept(result);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        done = null;
        main.removeCallbacksAndMessages(null);
        try {
            if (scanner != null) scanner.stopScan(this);
        } catch (SecurityException revoked) {
            // Permission can be withdrawn mid-scan. The callback is already
            // invalidated. Do not request a new permission from a service.
        } catch (RuntimeException ignored) { }
        try {
            if (sdk != null) sdk.stopBTService();
        } catch (RuntimeException | LinkageError ignored) { }
        scanner = null;
        sdk = null;
    }
}
