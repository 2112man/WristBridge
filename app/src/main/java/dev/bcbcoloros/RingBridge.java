package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 华为健康 DaemonService 一侧：把手机闹钟响铃“翻译”成华为的手机闹钟消息发给手环。
 * 消息格式来自对原版 BandClockBridge 1.6.4 的反编译，并已对照华为健康 17.0.11.300：
 *   Intent: action=com.huawei.synergy.NOTIFY_MSG，组件=ExternalPhoneService，startService
 *   extra attribute(Bundle)：开始(type=0)=notification_id,type,title,time,snooze_delay；关闭(type=1)=notification_id,type
 * 华为健康还要求：有已连接主设备、手环具备闹钟联动能力、闹钟同步开关为开，否则消息会被忽略（只能实测）。
 */
final class RingBridge {
    private static final AtomicInteger SEQ = new AtomicInteger(3000);
    private static volatile int activeId = -1;
    private static volatile long lastOpenAt = 0;
    private static volatile Context appCtx;
    private static final String PREFS = "bcbx-ring";

    private RingBridge() {}

    static void install(final Context ctx) {
        appCtx = ctx;
        // DaemonService 可能被系统回收后重建；恢复正在响的闹钟通知 id 和序号，避免结束事件丢失/ID 复用。
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            activeId = sp.getInt("active", -1);
            SEQ.set(sp.getInt("seq", 3000));
        } catch (Throwable t) {
            Log.i("[闹钟] 恢复响铃状态失败: " + t);
        }
        ConfigCenter.addListener(new Runnable() {
            public void run() {
                if (!ConfigCenter.isEnabled(ConfigCenter.KEY_ALARM_LINK) && activeId > 0) {
                    Log.i("[闹钟] 闹钟联动被关闭，结束正在手环上响的闹钟通知");
                    close(appCtx);
                }
            }
        });
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                if (a == null) return;
                boolean ok;
                if (Constants.ACTION_RING_EVENT.equals(a)) {
                    ok = Constants.PKG_CLOCK.equals(Shared.sentFrom(this)) || Shared.debugToken(i);
                } else {
                    ok = Shared.debugToken(i); // RING_TEST 仅限调试口令
                }
                if (!ok) {
                    Log.i("[闹钟] 拒绝响铃事件：发送方=" + Shared.sentFrom(this));
                    return;
                }
                handle(c, i);
            }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Constants.ACTION_RING_EVENT);
        f.addAction(Constants.ACTION_RING_TEST);
        try {
            ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            Log.i("[闹钟] 已注册响铃事件接收器");
        } catch (Throwable t) {
            Log.i("[闹钟] 注册响铃事件接收器失败: " + t);
        }
    }

    private static void handle(Context c, Intent i) {
        String ev = i.getStringExtra("event");
        if (ev == null) return;
        if (!ConfigCenter.isEnabled(ConfigCenter.KEY_ALARM_LINK)) {
            Log.i("[闹钟] 闹钟联动已关闭，忽略事件 event=" + ev);
            return;
        }
        Log.i("[闹钟] 收到响铃事件 event=" + ev);
        if ("START".equals(ev)) {
            open(c, i.getStringExtra("label"), i.getIntExtra("snooze", 5));
        } else if ("DISMISS".equals(ev) || "SNOOZE".equals(ev)) {
            close(c);
        }
    }

    private static void open(Context c, String label, int snoozeMin) {
        long now = SystemClock.elapsedRealtime();
        if (activeId > 0 && now - lastOpenAt < 15000) {
            Log.i("[闹钟] 15 秒内重复开始，忽略");
            return;
        }
        int id = SEQ.incrementAndGet();
        String title = (label == null || label.trim().isEmpty()) ? "手机闹钟" : label.trim();
        if (title.codePointCount(0, title.length()) > 20) {
            title = title.substring(0, title.offsetByCodePoints(0, 20));
        }
        if (snoozeMin < 1 || snoozeMin > 60) snoozeMin = 5;

        Bundle b = new Bundle();
        b.putInt("notification_id", id);
        b.putInt("type", 0);
        b.putString("title", title);
        b.putLong("time", System.currentTimeMillis());
        b.putInt("snooze_delay", snoozeMin);
        if (send(c, b, id, "开始")) {
            activeId = id;
            lastOpenAt = now;
            persist(0, id);
        }
    }

    private static void close(Context c) {
        int id = activeId;
        if (id <= 0) {
            Log.i("[闹钟] 没有进行中的响铃，忽略结束事件");
            return;
        }
        Bundle b = new Bundle();
        b.putInt("notification_id", id);
        b.putInt("type", 1);
        if (send(c, b, id, "结束")) {
            activeId = -1;
            persist(1, id);
        }
    }

    private static void persist(int mode, int id) {
        try {
            Context c = appCtx;
            if (c == null) return;
            SharedPreferences.Editor ed = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            if (mode == 0) ed.putInt("active", id);
            else if (mode == 1) ed.putInt("active", -1);
            ed.putInt("seq", id);
            ed.commit();
        } catch (Throwable t) {
            Log.i("[闹钟] 保存响铃状态失败: " + t);
        }
    }

    private static boolean send(Context c, Bundle attr, int id, String what) {
        try {
            Intent it = new Intent("com.huawei.synergy.NOTIFY_MSG");
            it.setComponent(new ComponentName(Constants.PKG_HEALTH, "com.huawei.hwservicesmgr.ExternalPhoneService"));
            it.setIdentifier("bcbx_" + id + "_" + SystemClock.elapsedRealtime());
            it.putExtra("attribute", attr);
            if (c.startService(it) == null) {
                Log.i("[闹钟] 发送" + what + "消息失败: startService 返回 null");
                return false;
            }
            Log.i("[闹钟] 已向手环发送" + what + "消息 notifId=" + id);
            return true;
        } catch (Throwable t) {
            Log.i("[闹钟] 发送" + what + "消息失败: " + t);
            return false;
        }
    }

    static void fillStatus(org.json.JSONObject o) {
        try {
            o.put("ringing", activeId > 0);
            o.put("activeId", activeId);
        } catch (Throwable ignored) {
        }
    }
}
