package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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

    private RingBridge() {}

    static void install(final Context ctx) {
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
        activeId = id;
        lastOpenAt = now;
        String title = (label == null || label.trim().isEmpty()) ? "手机闹钟" : label.trim();
        if (title.length() > 20) title = title.substring(0, 20);
        if (snoozeMin < 1 || snoozeMin > 60) snoozeMin = 5;

        Bundle b = new Bundle();
        b.putInt("notification_id", id);
        b.putInt("type", 0);
        b.putString("title", title);
        b.putLong("time", System.currentTimeMillis());
        b.putInt("snooze_delay", snoozeMin);
        send(c, b, id, "开始");
    }

    private static void close(Context c) {
        int id = activeId;
        if (id <= 0) {
            Log.i("[闹钟] 没有进行中的响铃，忽略结束事件");
            return;
        }
        activeId = -1;
        Bundle b = new Bundle();
        b.putInt("notification_id", id);
        b.putInt("type", 1);
        send(c, b, id, "结束");
    }

    private static void send(Context c, Bundle attr, int id, String what) {
        try {
            Intent it = new Intent("com.huawei.synergy.NOTIFY_MSG");
            it.setComponent(new ComponentName(Constants.PKG_HEALTH, "com.huawei.hwservicesmgr.ExternalPhoneService"));
            it.setIdentifier("bcbx_" + id + "_" + SystemClock.elapsedRealtime());
            it.putExtra("attribute", attr);
            c.startService(it);
            Log.i("[闹钟] 已向手环发送" + what + "消息 notifId=" + id);
        } catch (Throwable t) {
            Log.i("[闹钟] 发送" + what + "消息失败: " + t);
        }
    }
}
