package dev.bcbcoloros;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * 在 com.huawei.health:DaemonService 里向手环推送“手机状态”虚拟通知。
 * 格式来自对原版 BandClockBridge 1.6.4 的反编译分析（13 个字段，均已在 17.0.11.300 中确认字段名仍存在）。
 * 能否在手环上稳定显示并支持回复，需要实机验证。
 */
final class StatusPusher {
    private static final long DEBOUNCE_MS = 1500;
    private static final long INITIAL_DELAY_MS = 30000;
    private static final long SAME_TEXT_MIN_INTERVAL_MS = 30000;

    private static volatile boolean hotspotKnown = false;
    private static volatile boolean hotspotOn = false;
    private static volatile String lastText = null;
    private static volatile long lastPushAt = 0;

    private StatusPusher() {}

    static void install(final Context ctx) {
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable normal = new Runnable() {
            @Override
            public void run() {
                push(ctx, false);
            }
        };
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                if (a == null) return;
                if (Constants.ACTION_PUSH_DEBUG.equals(a)) {
                    if (!(Constants.DEBUG_ALLOW_SHELL
                            && Constants.DEBUG_TOKEN.equals(i.getStringExtra(Constants.EXTRA_TOKEN)))) {
                        Log.i("拒绝调试推送：口令不对");
                        return;
                    }
                    push(c, true);
                    return;
                }
                if ("android.net.wifi.WIFI_AP_STATE_CHANGED".equals(a)) {
                    int st = i.getIntExtra("wifi_state", -1);
                    if (st == 13) {
                        hotspotKnown = true;
                        hotspotOn = true;
                    } else if (st == 11) {
                        hotspotKnown = true;
                        hotspotOn = false;
                    } else if (st != 14) {
                        return; // 过渡状态不推送
                    }
                }
                h.removeCallbacks(normal);
                h.postDelayed(normal, DEBOUNCE_MS); // 下一次闹钟变化会先发 null 再发新值，需要去抖
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Constants.ACTION_PUSH_DEBUG);
        f.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        f.addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED);
        f.addAction("android.net.wifi.WIFI_AP_STATE_CHANGED");
        try {
            ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            Log.i("状态推送：已注册监听（勿扰/下一次闹钟/热点变化），30 秒后首次推送");
        } catch (Throwable t) {
            Log.i("状态推送：注册监听失败: " + t);
            return;
        }
        h.postDelayed(normal, INITIAL_DELAY_MS);
    }

    private static void push(Context ctx, boolean force) {
        try {
            String text = buildText(ctx);
            long now = System.currentTimeMillis();
            if (!force && text.equals(lastText) && now - lastPushAt < SAME_TEXT_MIN_INTERVAL_MS) {
                return;
            }
            // 华为的时延统计要求 when < posttime < onPosted，所以错开 1ms
            Bundle b = new Bundle();
            b.putString("notification_key", Constants.REMOTE_KEY);
            b.putLong("data_extra_noty_when", now - 2);
            b.putLong("data_extra_noty_posttime", now - 1);
            b.putLong("data_extra_on_notification_posted", now);
            b.putInt("type", 127);
            b.putString("packagename", "org.telegram.messenger");
            b.putString("title", "手机状态");
            b.putInt("title_type", 3);
            b.putString("data_category", "msg");
            b.putString("text", text);
            b.putInt("text_type", 1);
            b.putInt("data_noty_id", 9001);
            b.putString("data_extra_noty_key", Constants.REMOTE_KEY);

            Intent it = new Intent();
            it.setComponent(new ComponentName(Constants.PKG_HEALTH,
                    "com.huawei.hwdevice.phoneprocess.service.HandleIntentService"));
            it.setAction("com.huawei.bone.ACTION_NOTIFICATION_PUSH");
            it.putExtras(b);
            ComponentName started = ctx.startService(it);
            if (started == null) {
                Log.i("推送手机状态失败：startService 返回 null");
                return;
            }
            lastText = text;
            lastPushAt = now;
            Log.i("已推送手机状态（" + text.replace('\n', '|') + "）force=" + force);
        } catch (Throwable t) {
            Log.i("推送手机状态失败: " + t);
        }
    }

    private static String buildText(Context ctx) {
        StringBuilder sb = new StringBuilder();
        try {
            AlarmManager.AlarmClockInfo info = ctx.getSystemService(AlarmManager.class).getNextAlarmClock();
            if (info != null) sb.append("下个闹钟 ").append(fmtAlarm(info.getTriggerTime())).append('\n');
        } catch (Throwable ignored) {
        }
        try {
            int f = ctx.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
            boolean on = f != NotificationManager.INTERRUPTION_FILTER_ALL
                    && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
            sb.append("免打扰 ").append(on ? "已开启" : "已关闭").append('\n');
        } catch (Throwable ignored) {
        }
        sb.append("热点 ").append(isHotspotOn(ctx) ? "已开启" : "已关闭");
        return sb.toString();
    }

    private static boolean isHotspotOn(Context ctx) {
        if (hotspotKnown) return hotspotOn;
        try {
            WifiManager wm = ctx.getSystemService(WifiManager.class);
            return (Boolean) WifiManager.class.getMethod("isWifiApEnabled").invoke(wm);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String fmtAlarm(long ms) {
        Calendar now = Calendar.getInstance();
        Calendar at = Calendar.getInstance();
        at.setTimeInMillis(ms);
        boolean sameDay = now.get(Calendar.YEAR) == at.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == at.get(Calendar.DAY_OF_YEAR);
        long within = ms - now.getTimeInMillis();
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (sameDay || (within >= 0 && within < 24L * 3600 * 1000 && at.get(Calendar.DAY_OF_YEAR) != now.get(Calendar.DAY_OF_YEAR))) {
            return (sameDay ? "" : "明天 ") + hm.format(new Date(ms));
        }
        return new SimpleDateFormat("M月d日 HH:mm", Locale.getDefault()).format(new Date(ms));
    }
}
