package com.ettiancoder.xinghe;

import android.app.Application;

public final class DoorApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        if (getPackageName().equals(Application.getProcessName())) Legacy.initialize(this);
    }
}
