package com.ettiancoder.xinghe;

import android.app.Application;
import android.content.SharedPreferences;

/** Migrate before any service, boot receiver, job or activity in the controller process. */
public final class DoorApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        if (!getPackageName().equals(Application.getProcessName())) return;
        SharedPreferences p = DoorJournal.prefs(this);
        if (p.getBoolean(FirstRun.COMPLETE, false)) return;

        // A previously paired or signed-in standalone service has a different UID.
        // Neither import its credentials nor assume that its files were removed.
        boolean upgraded = !p.getAll().isEmpty();
        SharedPreferences.Editor next = p.edit();
        for (String key : p.getAll().keySet())
            if (FirstRun.retire(key)) next.remove(key);
        if (!next.putBoolean(FirstRun.COMPLETE,true).commit())
            throw new IllegalStateException("无法保存升级状态，已停止");

        // Existing timers must not re-arm or contact external apps. Leave any
        // interrupted-operation marker, cooldown, event history and local KeyVault intact.
        DoorSyncJob.reconcile(this);
        if (upgraded) DoorJournal.note(this,"已升级到单应用版 · 请重新配对眼镜并登录续期。旧版待命已关闭。");
    }
}
