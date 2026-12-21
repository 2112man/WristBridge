package dev.bcbcoloros;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 在手机通知栏常驻显示手环电量（由华为健康进程发出，电量来自 nci.e 的实机验证数据）。 */
final class BatteryNotifier {
    private static final String CHANNEL = "bcbx_battery";
    private static final int ID = 0xBC01;
    private static final long SAME_LEVEL_REFRESH_MS = 10 * 60 * 1000;

    private static volatile int lastLevel = -1;
    private static volatile long lastAt = 0;

    private BatteryNotifier() {}

    static void update(Context ctx, int level) {
        if (ctx == null || level < 0 || level > 100) return;
        long now = System.currentTimeMillis();
        if (level == lastLevel && now - lastAt < SAME_LEVEL_REFRESH_MS) return;
        lastLevel = level;
        lastAt = now;
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "手环电量",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            String t = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(now));
            Notification n = new Notification.Builder(ctx, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
                    .setContentTitle("手环电量 " + level + "%")
                    .setContentText("更新于 " + t)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setCategory(Notification.CATEGORY_STATUS)
                    .build();
            nm.notify(ID, n);
        } catch (Throwable t) {
            Log.i("电量通知失败: " + t);
        }
    }
}
