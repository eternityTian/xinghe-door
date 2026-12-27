package com.ettiancoder.xinghe;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;

final class DoorNotifications {
    static final int STANDBY = 70;
    static final String ALERTS = "door-events-1";
    static final String STATUS = "door-standby-1";
    private static final int EVENT = 71;

    static void create(Context c) {
        NotificationManager n = c.getSystemService(NotificationManager.class);
        n.createNotificationChannel(new NotificationChannel(STATUS, "开门待命", NotificationManager.IMPORTANCE_LOW));
        NotificationChannel a = new NotificationChannel(ALERTS, "开锁请求与结果", NotificationManager.IMPORTANCE_HIGH);
        a.setDescription("收到眼镜请求立即提醒，随后显示本次执行结果");
        a.enableVibration(true);
        a.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        n.createNotificationChannel(a);
    }

    static boolean enabled(Context c) {
        NotificationManager n = c.getSystemService(NotificationManager.class);
        if (!n.areNotificationsEnabled()) return false;
        for (String id : new String[]{STATUS, ALERTS}) {
            NotificationChannel ch = n.getNotificationChannel(id);
            if (ch == null || ch.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        return true;
    }

    private static Notification.Builder base(Context c, String channel) {
        PendingIntent open = PendingIntent.getActivity(c, 0,
                new Intent(c, DoorActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(c, channel)
                .setContentIntent(open).setSmallIcon(android.R.drawable.ic_lock_lock)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setLocalOnly(true);
    }

    static Notification standby(Context c, String instance, String description) {
        PendingIntent stop = PendingIntent.getService(c, 1, new Intent(c, DoorService.class)
                .setAction(DoorService.STOP).setIdentifier(instance), PendingIntent.FLAG_IMMUTABLE);
        return base(c,STATUS).setContentTitle("星河助手 · 眼镜开门")
                .setContentText(description).setOngoing(true).setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(c,
                        android.R.drawable.ic_menu_close_clear_cancel), "停止待命", stop).build()).build();
    }

    static boolean alert(Context c, String text, boolean test) {
        try {
            if (!enabled(c)) return false;
            Notification publicNotice = base(c,ALERTS).setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setContentTitle("星河助手").setContentText("有新的操作记录，解锁查看").build();
            Notification notice = base(c,ALERTS)
                    .setContentTitle(test ? "星河助手 · 开门演练" : "星河助手 · 门锁动态")
                    .setStyle(new Notification.BigTextStyle().bigText(text)).setContentText(text)
                    .setPublicVersion(publicNotice).setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_STATUS).build();
            c.getSystemService(NotificationManager.class).notify(EVENT, notice);
            return true;
        } catch (RuntimeException ignored) { return false; }
    }
}
