package dev.bcbcoloros;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 华为健康进程一侧：把手环电量、连接状态推给设备空间进程。
 * 电量来自主进程的 nci.e；连接状态来自 PhoneService 的 ngk.b（两个进程各发各的，只带自己已知的字段）。
 */
final class MdBridge {
    private static final long RESEND_MS = 60_000;
    private static volatile int battery = -1;
    private static volatile long batteryAt = 0L;
    private static volatile int connState = -1; // -1 未知，0 断开，1 已连接
    private static volatile String name = null;
    private static final AtomicBoolean LOOP_STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean RESTORED = new AtomicBoolean(false);
    private static final Handler H = new Handler(Looper.getMainLooper());

    private MdBridge() {}

    /** 收到一次新的电量数据（只有手环在线时才会有）。live=true 表示来自 nci.e 实报。 */
    static void onBattery(int level) {
        onBattery(level, true);
    }

    static void onBattery(int level, boolean live) {
        restoreIfNeeded();
        boolean changed = battery != level;
        battery = level;
        if (live || changed || batteryAt <= 0L) {
            batteryAt = System.currentTimeMillis();
        }
        persist();
        send(live || changed);
        startLoop();
    }

    /** 主手环连接状态变化。 */
    static void onConnection(boolean connected, String deviceName) {
        restoreIfNeeded();
        connState = connected ? 1 : 0;
        if (deviceName != null && !deviceName.isEmpty()) name = deviceName;
        persist();
        Log.i("[连接] 状态 -> " + (connected ? "已连接" : "已断开"));
        send(false);
        startLoop();
    }

    private static void startLoop() {
        if (!LOOP_STARTED.compareAndSet(false, true)) return;
        H.postDelayed(new Runnable() {
            @Override
            public void run() {
                send(false); // 设备空间进程可能重启，定时补发（不带“新电量”标记）
                H.postDelayed(this, RESEND_MS);
            }
        }, RESEND_MS);
    }

    private static void send(boolean fresh) {
        restoreIfNeeded();
        if (battery < 0 && connState < 0) return;
        Intent i = new Intent(Constants.ACTION_MD_SNAPSHOT);
        i.setPackage(Constants.PKG_MYDEVICES);
        if (battery >= 0) i.putExtra("battery", battery);
        if (batteryAt > 0) i.putExtra("batteryAt", batteryAt);
        if (connState >= 0) i.putExtra("connected", connState == 1);
        if (name != null) i.putExtra("name", name);
        i.putExtra("fresh", fresh);
        HealthSide.broadcastShared(i);
    }

    static void fillStatus(org.json.JSONObject o) {
        try {
            restoreIfNeeded();
            HealthSide.syncBatteryFromCache();
            o.put("battery", battery);
            o.put("batteryAt", batteryAt);
            o.put("connState", connState);
            if (name != null) o.put("name", name);
        } catch (Throwable ignored) {
        }
    }

    private static void restoreIfNeeded() {
        if (!RESTORED.compareAndSet(false, true)) return;
        Context ctx = HealthSide.appContext();
        if (ctx == null) {
            RESTORED.set(false);
            return;
        }
        try {
            SharedPreferences p = ctx.getSharedPreferences("bcbx_md_bridge", Context.MODE_PRIVATE);
            if (battery < 0) {
                battery = p.getInt("battery", -1);
                batteryAt = p.getLong("batteryAt", 0L);
            }
            if (connState < 0) connState = p.getInt("connState", -1);
            if (name == null) name = p.getString("name", null);
        } catch (Throwable ignored) {
        }
    }

    private static void persist() {
        Context ctx = HealthSide.appContext();
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences("bcbx_md_bridge", Context.MODE_PRIVATE).edit()
                    .putInt("battery", battery)
                    .putLong("batteryAt", batteryAt)
                    .putInt("connState", connState)
                    .putString("name", name)
                    .apply();
        } catch (Throwable ignored) {
        }
    }
}
