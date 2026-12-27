package com.ettiancoder.locktest;

import android.app.Application;

public final class LockTestApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        UsbTransfer.removeHandshake(this);
        ProbeState.init(this);
    }
}
