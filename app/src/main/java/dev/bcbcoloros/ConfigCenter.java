package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/**
 * 跨进程功能开关。
 *
 * 唯一持久存储是 Settings.Global 的 bcbx_cfg_<key>（0/1），任何目标进程都能只读读取；
 * 只有 dev.bcbcoloros（UI 进程）能通过系统服务里的接收器写入。各进程缓存一份，
 * 收到 CONFIG_CHANGED 后重新读取并通知已注册的监听器。所有开关默认 true，保持旧版行为。
 */
final class ConfigCenter {
    static final String KEY_HEALTH = "health_sync";
    static final String KEY_LIVE = "live_window";
    static final String KEY_LIVE_AMAP = "live_amap";
    static final String KEY_LIVE_GENERIC = "live_generic";
    static final String KEY_ALLOW_DND = "allow_dnd_control";
    static final String KEY_ALLOW_HOTSPOT = "allow_hotspot_control";
    static final String KEY_ALARM_LINK = "alarm_link";
    static final String KEY_BATTERY_NOTIFICATION = "battery_notification";

    static final String ACTION_SET = "dev.bcbcoloros.UI_CONFIG_SET";
    static final String ACTION_SET_BAND_MAC = "dev.bcbcoloros.UI_BAND_MAC_SET";
    static final String ACTION_CHANGED = "dev.bcbcoloros.UI_CONFIG_CHANGED";
    private static final String SETTINGS_PREFIX = "bcbx_cfg_";
    private static final String SETTING_BAND_MAC = "bcbx_band_mac";
    private static final String UI_PKG = "dev.bcbcoloros";

    static final String[] ALL_KEYS = {
            KEY_HEALTH, KEY_LIVE, KEY_LIVE_AMAP, KEY_LIVE_GENERIC,
            KEY_ALLOW_DND, KEY_ALLOW_HOTSPOT, KEY_ALARM_LINK, KEY_BATTERY_NOTIFICATION
    };

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Map<String, Boolean> CACHE = defaults();
    private static volatile Context appCtx;
    private static volatile long lastCheck = 0L;

    private ConfigCenter() {}

    private static Map<String, Boolean> defaults() {
        Map<String, Boolean> m = new LinkedHashMap<>();
        for (String k : ALL_KEYS) m.put(k, Boolean.TRUE);
        return Collections.unmodifiableMap(m);
    }

    private static String settingsKey(String key) {
        return SETTINGS_PREFIX + key;
    }

    /** 目标进程启动时调用：读取持久配置并监听变更广播。 */
    static void install(Context ctx) {
        if (ctx == null || !INSTALLED.compareAndSet(false, true)) return;
        appCtx = ctx;
        try {
            reload(ctx);
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    reload(c);
                }
            }, new IntentFilter(ACTION_CHANGED), Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            INSTALLED.set(false);
            Log.i("[配置] 安装失败: " + t);
        }
    }

    static boolean isEnabled(String key) {
        // 兜底：后台进程可能收不到广播/被 ColorOS 冻结；热路径最多每 1.5 秒重新读一次持久配置。
        Context c = appCtx;
        if (c != null) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastCheck > 1500L) {
                lastCheck = now;
                reload(c);
            }
        }
        Map<String, Boolean> cache = CACHE;
        Boolean v = cache.get(key);
        return v == null || v.booleanValue();
    }

    /** UI 进程读取全量配置（Settings.Global 对所有应用可读）。 */
    static Map<String, Boolean> readAll(Context ctx) {
        Map<String, Boolean> m = new LinkedHashMap<>();
        for (String k : ALL_KEYS) m.put(k, Boolean.TRUE);
        if (ctx == null) return m;
        try {
            for (String k : ALL_KEYS) {
                m.put(k, Settings.Global.getInt(ctx.getContentResolver(), settingsKey(k), 1) != 0);
            }
        } catch (Throwable t) {
            Log.i("[配置] 读取失败: " + t);
        }
        return m;
    }

    private static void reload(Context ctx) {
        Map<String, Boolean> fresh = readAll(ctx);
        Map<String, Boolean> old = CACHE;
        CACHE = Collections.unmodifiableMap(fresh);
        if (!old.equals(fresh)) {
            Log.i("[配置] 已更新 " + fresh);
            notifyListeners();
        }
    }

    static void addListener(Runnable r) {
        if (r != null) LISTENERS.addIfAbsent(r);
    }

    private static void notifyListeners() {
        for (Runnable r : LISTENERS) {
            try { r.run(); } catch (Throwable t) { Log.i("[配置] 监听器异常: " + t); }
        }
    }

    /** UI 进程调用：请求 system_server 写配置；写成功后由 system_server 广播 CONFIG_CHANGED。 */
    static void requestSet(Context ctx, String key, boolean enabled) {
        if (ctx == null || key == null) return;
        Intent i = new Intent(ACTION_SET);
        i.setPackage("android");
        i.putExtra("key", key);
        i.putExtra("value", enabled);
        Shared.broadcast(ctx, i);
    }

    /** UI 进程调用：请求 system_server 写入手环蓝牙 MAC（用于没有自动识别到设备的场景）。 */
    static void requestSetBandMac(Context ctx, String mac) {
        if (ctx == null || mac == null) return;
        try {
            Intent i = new Intent(ACTION_SET_BAND_MAC);
            i.setPackage("android");
            i.putExtra("mac", mac);
            Shared.broadcast(ctx, i);
        } catch (Throwable t) {
            Log.i("[配置] 请求设置设备 MAC 失败: " + t);
        }
    }

    /** 读取当前匹配的手环 MAC；未配置或非法时返回默认值。 */
    static String readBandMac(Context ctx) {
        if (ctx != null) {
            try {
                String v = Settings.Global.getString(ctx.getContentResolver(), SETTING_BAND_MAC);
                if (v != null) {
                    v = v.trim().toUpperCase(java.util.Locale.ROOT);
                    if (v.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}")) return v;
                }
            } catch (Throwable ignored) {
            }
        }
        return Constants.BAND_MAC_DEFAULT;
    }

    /** 仅 system_server 调用：校验 UI UID 后写 Settings.Global。 */
    static void handleSetBandMacRequest(Context ctx, BroadcastReceiver receiver, Intent i) {
        if (ctx == null || i == null) return;
        try {
            int appUid = ctx.getPackageManager().getPackageUid(UI_PKG, 0);
            int sender = receiver.getSentFromUid();
            if (sender != appUid) {
                Log.i("[配置] 拒绝非 UI 的 MAC 设置请求 sender=" + sender);
                return;
            }
            String mac = i.getStringExtra("mac");
            if (mac == null) return;
            mac = mac.trim().toUpperCase(java.util.Locale.ROOT);
            if (!mac.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}")) {
                Log.i("[配置] 拒绝非法 MAC=" + mac);
                return;
            }
            boolean ok = Settings.Global.putString(ctx.getContentResolver(), SETTING_BAND_MAC, mac);
            Log.i("[配置] 设置设备 MAC=" + mac + " ok=" + ok);
        } catch (Throwable t) {
            Log.i("[配置] 写设备 MAC 失败: " + t);
        }
    }

    /** 仅 system_server 进程调用（SystemSide 的导出接收器已校验发送方 UID）。 */
    static void handleSetRequest(Context ctx, BroadcastReceiver receiver, Intent i) {
        if (ctx == null || i == null) return;
        try {
            int appUid = ctx.getPackageManager().getPackageUid(UI_PKG, 0);
            int sender = receiver.getSentFromUid();
            if (sender != appUid) {
                Log.i("[配置] 拒绝非 UI 配置请求 sender=" + sender);
                return;
            }
            String key = i.getStringExtra("key");
            if (key == null || !isKnownKey(key)) {
                Log.i("[配置] 忽略未知开关 key=" + key);
                return;
            }
            boolean value = i.getBooleanExtra("value", true);
            boolean ok = Settings.Global.putInt(ctx.getContentResolver(), settingsKey(key), value ? 1 : 0);
            Log.i("[配置] 设置 " + key + "=" + value + " ok=" + ok);
            reload(ctx);
            broadcastChanged(ctx);
        } catch (Throwable t) {
            Log.i("[配置] 写配置失败: " + t);
        }
    }

    private static boolean isKnownKey(String key) {
        for (String k : ALL_KEYS) if (k.equals(key)) return true;
        return false;
    }

    private static void broadcastChanged(Context ctx) {
        String[] targets = {
                "com.huawei.health", "com.heytap.health", "com.heytap.mydevices",
                "com.coloros.alarmclock", "com.android.systemui"
        };
        for (String pkg : targets) {
            try {
                Intent i = new Intent(ACTION_CHANGED);
                i.setPackage(pkg);
                i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                ctx.sendBroadcast(i);
            } catch (Throwable t) {
                Log.i("[配置] 广播变更到 " + pkg + " 失败: " + t);
            }
        }
    }

    /** 供状态页/诊断输出的可读配置快照。 */
    static JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<String, Boolean> e : CACHE.entrySet()) {
                o.put(e.getKey(), e.getValue().booleanValue());
            }
        } catch (Throwable ignored) {
        }
        return o;
    }
}
