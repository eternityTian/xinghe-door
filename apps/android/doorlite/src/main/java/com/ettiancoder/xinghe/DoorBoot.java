package com.ettiancoder.xinghe;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.*;
import android.os.Build;
import android.os.UserManager;
import android.provider.Settings;

/** BOOT_COMPLETED is protected by Android and delivered only after the first unlock. */
public final class DoorBoot extends BroadcastReceiver {
    static int count(Context c) {
        return Settings.Global.getInt(c.getContentResolver(),Settings.Global.BOOT_COUNT,-1);
    }

    private static long userStop(Context c) {
        long last = 0;
        try {
            for (ApplicationExitInfo exit : c.getSystemService(ActivityManager.class)
                    .getHistoricalProcessExitReasons(c.getPackageName(),0,16)) {
                if (exit.getReason() == ApplicationExitInfo.REASON_USER_REQUESTED
                        || exit.getReason() == ApplicationExitInfo.REASON_USER_STOPPED)
                    last = Math.max(last,exit.getTimestamp());
            }
        } catch (RuntimeException unavailable) { return Long.MAX_VALUE; }
        return last;
    }

    @Override public void onReceive(Context c, Intent event) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(event.getAction()) || Build.VERSION.SDK_INT < 33
                || !c.getSystemService(UserManager.class).isUserUnlocked()) return;
        if (!Legacy.ready()) return;
        if (DoorJournal.mode != DoorJournal.NONE || DoorService.running()) return;
        DoorNotifications.create(c);
        if (DoorJournal.interrupted(c)) return;
        SharedPreferences p = DoorJournal.prefs(c);
        int count = count(c);
        int previous = p.getInt("armedBoot",-1);
        if (!p.contains("optIn") || count <= previous) return;
        if (!DoorRecovery.bootAllowed(p.getBoolean("bootEnabled",false), previous, count,
                p.getLong("armedAt",0),userStop(c),p.getString("optIn",null),
                p.getString("pairId",null),p.contains("pending"))) {
            DoorService.disarm(c);
            DoorJournal.note(c,"开机未恢复 · 请手动启用待命");
            return;
        }
        // Claim this boot once. A second broadcast (e.g. leaving force-stop) cannot re-arm.
        if (!p.edit().putInt("armedBoot",count).commit()) return;
        try {
            c.startForegroundService(new Intent(c,DoorService.class).setAction(DoorService.BOOT));
        } catch (RuntimeException denied) {
            DoorService.disarm(c);
            DoorJournal.note(c,"系统未允许开机恢复，请手动启用");
            DoorNotifications.alert(c,"开机未恢复，请手动启用待命",false);
        }
    }
}
