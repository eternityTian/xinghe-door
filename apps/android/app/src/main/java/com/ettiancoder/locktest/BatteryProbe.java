package com.ettiancoder.locktest;

import android.content.Context;

import com.ttlock.bl.sdk.api.TTLockClient;
import com.ttlock.bl.sdk.callback.GetBatteryLevelCallback;
import com.ttlock.bl.sdk.entity.LockError;
import com.ttlock.bl.sdk.util.LogUtil;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/** Single-use adapter. Only the real probe constructs this object. */
final class BatteryProbe implements GetBatteryLevelCallback, AutoCloseable {
    private final AtomicReference<BiConsumer<Integer, String>> receiver;
    private TTLockClient client;

    BatteryProbe(BiConsumer<Integer, String> receiver) {
        this.receiver = new AtomicReference<>(receiver);
    }

    void read(Context context, String lockData) {
        LogUtil.setDBG(false);
        client = TTLockClient.getDefault();
        client.prepareBTService(context.getApplicationContext());
        client.getBatteryLevel(lockData, this);
    }

    @Override public void onGetBatteryLevelSuccess(int percent) {
        if (percent >= 0 && percent <= 100) deliver(percent, "蓝牙读取成功 · 门锁电量 " + percent + "%");
        else deliver(-1, "读取失败 · 电量超出有效范围");
    }

    @Override public void onFail(LockError error) {
        // The SDK's error details can include device identifiers and internal logs.
        deliver(-1, error == null ? "蓝牙读取失败" : "蓝牙读取失败 · SDK 代码 " + error.getIntErrorCode());
    }

    private void deliver(int value, String message) {
        BiConsumer<Integer, String> callback = receiver.getAndSet(null);
        if (callback != null) callback.accept(value, message);
    }

    @Override public void close() {
        receiver.set(null);
        if (client != null) {
            TTLockClient previous = client;
            client = null;
            previous.stopBTService();
        }
    }
}
