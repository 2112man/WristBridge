package dev.bcbcoloros;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.service.notification.StatusBarNotification;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class HealthSide {
    private static volatile Context appCtx;
    private static volatile ClassLoader appCl;
    private static final AtomicBoolean DONE = new AtomicBoolean(false);
    private static final AtomicInteger BAT_LOG = new AtomicInteger(0);
    private static final AtomicInteger DIAG = new AtomicInteger(0);
    private static final AtomicInteger CONN_LOG = new AtomicInteger(0);

    private HealthSide() {
    }

    static Context appContext() {
        return appCtx;
    }

    static void hook(final XC_LoadPackage.LoadPackageParam lp) {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                if (HealthSide.DONE.compareAndSet(false, true)) {
                    HealthSide.appCtx = (Context) p.thisObject;
                    HealthSide.appCl = lp.classLoader;
                    HealthSide.install(lp.classLoader);
                    if ("com.huawei.health".equals(lp.processName)) {
                        // v0.9.5 实况窗：接收 SystemUI 转来的流体云事件，用华为健康自己的服务推给设备
                        HealthSide.installMoonPush(HealthSide.appCtx);
                    }
                    if ("com.huawei.health:DaemonService".equals(lp.processName)) {
                        StatusPusher.install(HealthSide.appCtx);
                        RingBridge.install(HealthSide.appCtx);
                        // v0.6 健康数据采集：华为 HiHealth 数据落库时捕获
                        HuaweiCapture.install(HealthSide.appCtx, lp.classLoader);
                    }
                    if ("com.huawei.health".equals(lp.processName)) {
                        StatusCenter.register(HealthSide.appCtx, "huawei_main");
                    } else if ("com.huawei.health:DaemonService".equals(lp.processName)) {
                        StatusCenter.register(HealthSide.appCtx, "huawei_daemon");
                    } else if ("com.huawei.health:PhoneService".equals(lp.processName)) {
                        StatusCenter.register(HealthSide.appCtx, "huawei_phone");
                    }
                }
            }
        });
    }

    static void install(ClassLoader cl) {
        hookQuiet(cl, "com.huawei.hwservicesmgr.ExternalPhoneService", "onStartCommand", new XC_MethodHook() {
            protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                Intent in = (Intent) p.args[0];
                if (in == null || !"alarm_clock_msg_from_device".equals(in.getAction())) {
                    return;
                }
                int id = in.getIntExtra("notification_id", 0);
                int act = in.getIntExtra("action", 0);
                Log.i("[闹钟] 手环操作 notifId=" + id + " action=" + act);
                if (id <= 0 || id >= 100000) {
                    return;
                }
                if (!ConfigCenter.isEnabled(ConfigCenter.KEY_ALARM_LINK)) {
                    Log.i("[闹钟] 闹钟联动已关闭，忽略手环结束/贪睡操作");
                    return;
                }
                if (act == 2) {
                    HealthSide.sendClock("STOP");
                } else if (act == 1) {
                    HealthSide.sendClock("SNOOZE");
                }
            }
        }, Intent.class, Integer.TYPE, Integer.TYPE);
        XC_MethodHook connHook = new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                HealthSide.onConnectionEvent(p.args[0], p.args[1] instanceof Integer ? ((Integer) p.args[1]).intValue() : -1);
            }
        };
        // 17.0.11.300 及以前：ngk.b(DeviceInfo, int)
        hookQuiet(cl, "ngk", "b", connHook,
                "com.huawei.health.devicemgr.business.entity.DeviceInfo", Integer.TYPE);
        // 17.0.11.310：mpf.a(DeviceInfo, int, DeviceStatusParam)
        hookQuiet(cl, "mpf", "a", connHook,
                "com.huawei.health.devicemgr.business.entity.DeviceInfo", Integer.TYPE,
                "com.huawei.datatype.DeviceStatusParam");
        XC_MethodHook batteryHook = new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                HealthSide.onBatteryEvent((String) p.args[0], ((Integer) p.args[1]).intValue(), true);
            }
        };
        // 旧版 nci.e / 新版 nci.b，签名都是 (String mac, int level)
        hookQuiet(cl, "nci", "e", batteryHook, String.class, Integer.TYPE);
        hookQuiet(cl, "nci", "b", batteryHook, String.class, Integer.TYPE);
        HealthSide.installBatteryReceiver();
        HealthSide.syncBatteryFromCache();
        hookQuiet(cl, "oeb", "d", new XC_MethodHook() {
            protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                String key = (String) p.args[0];
                String txt = (String) p.args[1];
                if (HealthSide.DIAG.incrementAndGet() <= 20) {
                    Log.i("[诊断] oeb.d 收到回复 keyMatch=" + "bandclock_remote_dnd".equals(key)
                            + " keyLen=" + (key == null ? -1 : key.length())
                            + " textLen=" + (txt != null ? txt.length() : -1));
                }
                if ("bandclock_remote_dnd".equals(key)) {
                    String op = CommandParser.parse((String) p.args[1], false);
                    Log.i("远程通知回复命中 key，解析为 op=" + op);
                    if (op != null && HealthSide.isOpAllowed(op)) {
                        HealthSide.send(op);
                    } else if (op != null) {
                        Log.i("功能开关已关闭，忽略指令 op=" + op);
                    }
                    p.setResult(null);
                }
            }
        }, String.class, String.class);
        hookQuiet(cl, "nel", "e", new XC_MethodHook() {
            protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                String op = CommandParser.parse((String) p.args[1], true);
                if (op == null) {
                    return;
                }
                if (!HealthSide.isOpAllowed(op)) {
                    Log.i("快捷回复命中指令但功能开关已关闭 op=" + op);
                    p.setResult(null);
                    return;
                }
                String pkg = "?";
                try {
                    pkg = ((StatusBarNotification) p.args[0]).getPackageName();
                } catch (Throwable ignored) {
                }
                Log.i("快捷回复命中指令 op=" + op + " 来源通知包=" + pkg);
                HealthSide.send(op);
                p.setResult(null);
            }
        }, StatusBarNotification.class, String.class);
    }

    /**
     * v0.9.5 实况窗：主进程注册广播接收器，接收 SystemUI hook 转来的推送 JSON，
     * 调华为健康自己的 HandleIntentService（ACTION_NOTIFICATION_PUSH）推给已连接设备。
     */
    static void installMoonPush(final Context c) {
        try {
            android.content.IntentFilter f = new android.content.IntentFilter(Constants.ACTION_MOON_EVENT);
            android.content.BroadcastReceiver r = new android.content.BroadcastReceiver() {
                public void onReceive(Context context, Intent i) {
                    try {
                        if (i == null) return;
                        String debugId = i.getStringExtra("debug_id");
                        String debugNonce = i.getStringExtra("debug_nonce");
                        String json = i.getStringExtra("json");
                        if (json == null || json.length() == 0) {
                            sendDebugResult(context, debugId, debugNonce, false, "事件为空");
                            return;
                        }
                        if (json.length() > 8192) {
                            Log.i("[实况] 拒绝超长事件 len=" + json.length());
                            sendDebugResult(context, debugId, debugNonce, false, "事件过长");
                            return;
                        }
                        org.json.JSONObject ev;
                        try {
                            ev = new org.json.JSONObject(json);
                        } catch (Throwable bad) {
                            Log.i("[实况] 拒绝非法 JSON");
                            sendDebugResult(context, debugId, debugNonce, false, "JSON 非法");
                            return;
                        }
                        // v0.9.11：getSentFromPackage/getSentFromUid 在 ColorOS 17 上返回空，改用内部口令校验
                        String tk = i.getStringExtra(Constants.MOON_TOKEN_KEY);
                        if (!Constants.MOON_TOKEN.equals(tk)) {
                            Log.i("[实况] 拒绝未授权事件");
                            sendDebugResult(context, debugId, debugNonce, false, "口令校验失败");
                            return;
                        }
                        int op = ev.optInt("notification.live.operation", 0);
                        String key = ev.optString("notificationKey", "");
                        boolean allowed = op == 2 || ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE);
                        if (allowed && op != 2) {
                            if (key.startsWith("bcbx:amap:")) {
                                allowed = ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_AMAP);
                            } else if (key.startsWith("bcbx:seed:")) {
                                allowed = ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_GENERIC);
                            }
                        }
                        if (!allowed) {
                            Log.i("[实况] 功能开关已关闭，忽略事件 op=" + op + " key=" + key);
                            sendDebugResult(context, debugId, debugNonce, false, "实况窗开关已关闭");
                            return;
                        }
                        String from = "systemui";
                        Intent svc = new Intent();
                        svc.setClassName("com.huawei.health", "com.huawei.hwdevice.phoneprocess.service.HandleIntentService");
                        svc.setAction("com.huawei.bone.ACTION_NOTIFICATION_PUSH");
                        svc.putExtra("LIVE_NOTIFICATION_PUSH_TYPE", "LIVE_NOTIFICATION_PUSH");
                        svc.putExtra("LIVE_NOTIFICATION_PUSH_JSON_STRING", json);
                        Object comp = c.startService(svc);
                        Log.i("[实况] 已提交华为健康推送 from=" + from + " len=" + json.length() + " comp=" + (comp != null));
                        sendDebugResult(context, debugId, debugNonce, comp != null,
                                comp != null ? "已提交华为健康" : "华为 startService 返回 null");
                    } catch (Throwable t) {
                        Log.i("[实况] 实况窗推送失败: " + t);
                        try {
                            sendDebugResult(context, i == null ? null : i.getStringExtra("debug_id"),
                                    i == null ? null : i.getStringExtra("debug_nonce"), false, "推送异常: " + t);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };
            c.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            Log.i("[实况] 华为侧实况窗推送接收器已注册");
        } catch (Throwable t) {
            Log.i("[实况] installMoonPush 失败: " + t);
        }
    }

    private static void sendDebugResult(Context ctx, String debugId, String debugNonce, boolean ok, String msg) {
        if (ctx == null || debugId == null || debugId.length() == 0) return;
        try {
            Intent r = new Intent(StatusCenter.ACTION_MOON_RESULT);
            r.setPackage("dev.bcbcoloros");
            r.putExtra("debug_id", debugId);
            r.putExtra("debug_nonce", debugNonce);
            r.putExtra("ok", ok);
            r.putExtra("msg", msg);
            ctx.sendBroadcast(r);
        } catch (Throwable ignored) {
        }
    }

    private static void onConnectionEvent(Object deviceInfo, int state) {
        try {
            if (deviceInfo == null) return;
            String rel = strOf(deviceInfo, "getRelationship");
            String nm = strOf(deviceInfo, "getDeviceName");
            if (CONN_LOG.incrementAndGet() <= 20) {
                Log.i("[连接] state=" + state + " relationship=" + rel
                        + " nameLen=" + (nm == null ? -1 : nm.length()));
            }
            if (rel == null || rel.isEmpty() || rel.toLowerCase().contains("main")) {
                if (state == 2) {
                    MdBridge.onConnection(true, nm);
                } else if (state == 3 || state == 4) {
                    MdBridge.onConnection(false, nm);
                }
            }
        } catch (Throwable t) {
            Log.i("[连接] 处理失败: " + t);
        }
    }

    private static void installBatteryReceiver() {
        if (appCtx == null) return;
        try {
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) return;
                    if (!"com.huawei.bone.action.BATTERY_LEVEL".equals(intent.getAction())) return;
                    String mac = intent.getStringExtra("DEVICE_MAC");
                    int level = intent.getIntExtra("BATTERY_LEVEL", -1);
                    onBatteryEvent(mac, level, true);
                }
            };
            IntentFilter filter = new IntentFilter("com.huawei.bone.action.BATTERY_LEVEL");
            appCtx.registerReceiver(r, filter, Context.RECEIVER_EXPORTED);
            Log.i("hook OK BATTERY_LEVEL receiver");
        } catch (Throwable t) {
            Log.i("hook FAIL BATTERY_LEVEL receiver : " + t);
        }
    }

    /** 状态页刷新时主动读华为健康缓存，避免只等下一次电量回调。 */
    static void syncBatteryFromCache() {
        try {
            if (appCl == null || appCtx == null) return;
            Class<?> nci = XposedHelpers.findClassIfExists("nci", appCl);
            if (nci == null) return;
            String mac = ConfigCenter.readBandMac(appCtx);
            int level = readCachedBattery(nci, mac);
            if (level < 0 || level > 100) {
                String compact = mac.replace(":", "");
                if (!compact.equals(mac)) level = readCachedBattery(nci, compact);
            }
            if (level >= 0 && level <= 100) {
                onBatteryEvent(mac, level, false);
            }
        } catch (Throwable t) {
            Log.i("读取电量缓存失败: " + t);
        }
    }

    private static int readCachedBattery(Class<?> nci, String id) {
        // 新版 nci.c(String)，旧版 nci.b(String)
        for (String method : new String[] {"c", "b"}) {
            try {
                Object v = XposedHelpers.callStaticMethod(nci, method, id);
                if (v instanceof Integer) {
                    int level = ((Integer) v).intValue();
                    if (level >= 0 && level <= 100) return level;
                }
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    private static void onBatteryEvent(String deviceId, int level, boolean fromHook) {
        if (level < 0 || level > 100) return;
        if (!batteryIdMatches(deviceId)) {
            if (BAT_LOG.incrementAndGet() <= 8) {
                Log.i("忽略非目标设备电量 id=" + deviceId + " level=" + level);
            }
            return;
        }
        if (fromHook && BAT_LOG.incrementAndGet() <= 8) {
            Log.i("手环电量 " + level + "% id=" + deviceId);
        }
        BatteryNotifier.update(appCtx, level);
        MdBridge.onBattery(level, fromHook);
    }

    /** nci.e 的第一个参数是 DEVICE_MAC。能识别成 MAC 时必须对上当前匹配手环。 */
    static boolean batteryIdMatches(String deviceId) {
        if (deviceId == null || deviceId.isEmpty() || appCtx == null) return true;
        String got = normalizeMac(deviceId);
        if (got.length() != 12) return true;
        String expect = normalizeMac(ConfigCenter.readBandMac(appCtx));
        return expect.length() != 12 || expect.equals(got);
    }

    private static String normalizeMac(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f')) {
                sb.append(Character.toUpperCase(c));
            }
        }
        return sb.toString();
    }

    static String strOf(Object o, String getter) {
        try {
            Object r = XposedHelpers.callMethod(o, getter);
            if (r == null) {
                return null;
            }
            return String.valueOf(r);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isOpAllowed(String op) {
        if (op == null) return false;
        if (Constants.OP_TOGGLE_DND.equals(op) || op.startsWith("DND_")) {
            return ConfigCenter.isEnabled(ConfigCenter.KEY_ALLOW_DND);
        }
        if (Constants.OP_TOGGLE_HOTSPOT.equals(op) || op.startsWith("HOTSPOT_")) {
            return ConfigCenter.isEnabled(ConfigCenter.KEY_ALLOW_HOTSPOT);
        }
        return true;
    }

    private static void hookQuiet(ClassLoader cl, String cls, String method, XC_MethodHook cb, Object... types) {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(cls, cl);
            if (c == null) {
                return;
            }
            Object[] args = new Object[types.length + 1];
            System.arraycopy(types, 0, args, 0, types.length);
            args[types.length] = cb;
            XposedHelpers.findAndHookMethod(c, method, args);
            Log.i("hook OK " + cls + "." + method);
        } catch (Throwable t) {
            Log.i("hook FAIL " + cls + "." + method + " : " + t);
        }
    }

    static void sendClock(String op) {
        if (!ConfigCenter.isEnabled(ConfigCenter.KEY_ALARM_LINK)) {
            Log.i("[闹钟] 闹钟联动已关闭，不发送 " + op);
            return;
        }
        Intent i = new Intent("dev.bcbcoloros.ALARM_CMD");
        i.setPackage("com.coloros.alarmclock");
        i.putExtra("op", op);
        if (broadcastShared(i)) {
            Log.i("[闹钟] 已转发给时钟 op=" + op);
        }
    }

    static void send(String op) {
        if (!isOpAllowed(op)) {
            Log.i("功能开关已关闭，不执行 op=" + op);
            return;
        }
        Intent i = new Intent("dev.bcbcoloros.BAND_ACTION");
        i.setPackage("android");
        i.putExtra("op", op);
        if (broadcastShared(i)) {
            Log.i("已发送指令 op=" + op);
        }
    }

    static boolean broadcastShared(Intent i) {
        return Shared.broadcast(appCtx, i);
    }
}
