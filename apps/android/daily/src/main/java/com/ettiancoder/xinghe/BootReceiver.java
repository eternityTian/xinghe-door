package com.ettiancoder.xinghe;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.UserManager;

/** One post-unlock boot attempt only. No direct boot, alarms, polling or automatic BLE read. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Build.VERSION.SDK_INT < 33
                || !context.getSystemService(UserManager.class).isUserUnlocked()
                || !DailyState.boot(context) || !DailyState.enabled(context)
                || DailyState.running) return;
        // Android 15+ can also deliver BOOT_COMPLETED when leaving a stopped state.
        // A force-stop followed by opening the app is not a reboot or fresh consent.
        int boot = DailyState.bootCount(context);
        int previous = DailyState.prefs(context).getInt("lastBoot", -1);
        long enabledAt = DailyState.prefs(context).getLong("enabledAt", 0);
        long stoppedAt = 0;
        try {
            for (ApplicationExitInfo exit : context.getSystemService(ActivityManager.class)
                    .getHistoricalProcessExitReasons(context.getPackageName(), 0, 10)) {
                if (exit.getReason() == ApplicationExitInfo.REASON_USER_REQUESTED
                        || exit.getReason() == ApplicationExitInfo.REASON_USER_STOPPED) {
                    stoppedAt = Math.max(stoppedAt, exit.getTimestamp());
                }
            }
        } catch (RuntimeException unavailable) {
            DailyState.note(context, "无法确认上次停止原因，请手动开启");
            return;
        }
        if (!BatteryPolicy.canRecover(previous, boot, enabledAt, stoppedAt)) {
            if (stoppedAt >= enabledAt) DailyState.setEnabled(context, false);
            return;
        }
        DailyState.prefs(context).edit().putInt("lastBoot", boot).apply();
        BatteryService.start(context, false);
    }
}
