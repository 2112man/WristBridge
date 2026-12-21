package dev.bcbcoloros;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

final class HealthSide {
    private static volatile Context appCtx;
    private static final AtomicBoolean DONE = new AtomicBoolean(false);
    static volatile int batteryLevel = -1;
    private static final AtomicInteger BAT_LOG = new AtomicInteger(0);
    private static final AtomicInteger DIAG = new AtomicInteger(0);
    private static final AtomicInteger CONN_LOG = new AtomicInteger(0);

    private HealthSide() {
    }

    static void hook(final XC_LoadPackage.LoadPackageParam lp) {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                if (HealthSide.DONE.compareAndSet(false, true)) {
                    HealthSide.appCtx = (Context) p.thisObject;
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
                if (act == 2) {
                    HealthSide.sendClock("STOP");
                } else if (act == 1) {
                    HealthSide.sendClock("SNOOZE");
                }
            }
        }, Intent.class, Integer.TYPE, Integer.TYPE);
        hookQuiet(cl, "ngk", "b", new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                try {
                    int st = ((Integer) p.args[1]).intValue();
                    Object di = p.args[0];
                    String rel = HealthSide.strOf(di, "getRelationship");
                    String nm = HealthSide.strOf(di, "getDeviceName");
                    if (HealthSide.CONN_LOG.incrementAndGet() <= 20) {
                        Log.i("[连接] ngk.b state=" + st + " relationship=" + rel
                                + " nameLen=" + (nm == null ? -1 : nm.length()));
                    }
                    if (rel == null || rel.isEmpty() || rel.toLowerCase().contains("main")) {
                        if (st == 2) {
                            MdBridge.onConnection(true, nm);
                        } else if (st == 3 || st == 4) {
                            MdBridge.onConnection(false, nm);
                        }
                    }
                } catch (Throwable t) {
                    Log.i("[连接] 处理失败: " + t);
                }
            }
        }, "com.huawei.health.devicemgr.business.entity.DeviceInfo", Integer.TYPE);
        hookQuiet(cl, "nci", "e", new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                int level = ((Integer) p.args[1]).intValue();
                if (level >= 0 && level <= 100) {
                    HealthSide.batteryLevel = level;
                    if (HealthSide.BAT_LOG.incrementAndGet() <= 5) {
                        Log.i("手环电量 " + level + "%");
                    }
                    BatteryNotifier.update(HealthSide.appCtx, level);
                    MdBridge.onBattery(level);
                }
            }
        }, String.class, Integer.TYPE);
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
                    if (op != null) {
                        HealthSide.send(op);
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
                        String json = i.getStringExtra("json");
                        if (json == null || json.length() == 0) return;
                        // v0.9.11：getSentFromPackage/getSentFromUid 在 ColorOS 17 上返回空，改用内部口令校验
                        String tk = i.getStringExtra(Constants.MOON_TOKEN_KEY);
                        if (!Constants.MOON_TOKEN.equals(tk)) {
                            Log.i("[实况] 拒绝未授权事件 tk=" + tk);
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
                    } catch (Throwable t) {
                        Log.i("[实况] 实况窗推送失败: " + t);
                    }
                }
            };
            c.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            Log.i("[实况] 华为侧实况窗推送接收器已注册");
        } catch (Throwable t) {
            Log.i("[实况] installMoonPush 失败: " + t);
        }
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
        Intent i = new Intent("dev.bcbcoloros.ALARM_CMD");
        i.setPackage("com.coloros.alarmclock");
        i.putExtra("op", op);
        if (broadcastShared(i)) {
            Log.i("[闹钟] 已转发给时钟 op=" + op);
        }
    }

    static void send(String op) {
        Intent i = new Intent("dev.bcbcoloros.BAND_ACTION");
        i.setPackage("android");
        i.putExtra("op", op);
        if (broadcastShared(i)) {
            Log.i("已发送指令 op=" + op);
        }
    }

    static boolean broadcastShared(Intent i) {
        Context c = appCtx;
        if (c == null) {
            Log.i("没有 Context，无法发送广播");
            return false;
        }
        Bundle opts = null;
        try {
            Class<?> bo = Class.forName("android.app.BroadcastOptions");
            Object o = bo.getMethod("makeBasic").invoke(null);
            bo.getMethod("setShareIdentityEnabled", Boolean.TYPE).invoke(o, true);
            opts = (Bundle) bo.getMethod("toBundle").invoke(o);
        } catch (Throwable t) {
            Log.i("无法开启共享身份（接收方会拒绝）: " + t);
        }
        try {
            c.sendBroadcast(i, null, opts);
            return true;
        } catch (Throwable t2) {
            Log.i("发送广播失败: " + t2);
            return false;
        }
    }
}
