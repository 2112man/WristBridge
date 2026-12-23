package dev.bcbcoloros;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * ColorOS 时钟（com.coloros.alarmclock 17.9.10）一侧。
 * Hook 点来自对该版本的反编译分析（未真机验证）：
 *  - 响铃开始：AlarmService.onStartCommand(action=START_ALARM) 之后，当前闹钟在字段 g / 静态 xd0.j
 *  - 响铃结束：AlarmStateManager.p(Context,t7)=关闭，AlarmStateManager.t(Context,t7)=贪睡
 *  - 执行停止/贪睡：在时钟进程内直接调用上面的 p / t
 * t7、xd0 等是混淆名，仅适用于 17.9.10；时钟更新后需要重新核对。
 */
final class ClockSide {
    private static final AtomicBoolean DONE = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Context appCtx;
    private static ClassLoader loader;
    private static Method stopM, snoozeM;
    private static volatile String lastStartKey = "";
    private static volatile long lastStartAt = 0;

    private ClockSide() {}

    static void hook(final LoadPackageParam lp) {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!DONE.compareAndSet(false, true)) return;
                appCtx = (Context) p.thisObject;
                loader = lp.classLoader;
                try {
                    installAll();
                } catch (Throwable t) {
                    Log.i("[时钟] 安装失败: " + t);
                }
                StatusCenter.register(appCtx, "alarmclock");
            }
        });
    }

    private static void installAll() {
        safe("命令接收器", new Runnable() { public void run() { registerCmdReceiver(); } });
        safe("响铃开始", new Runnable() { public void run() { hookRingStart(); } });
        safe("响铃结束", new Runnable() { public void run() { hookStateMethods(); } });
        safe("倒计时实况窗", new Runnable() { public void run() { ClockCountdown.install(appCtx); } });
        Log.i("[时钟] 已安装（stop=" + (stopM != null) + " snooze=" + (snoozeM != null) + "）");
    }

    private static void safe(String what, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            Log.i("[时钟] 安装 " + what + " 失败: " + t);
        }
    }

    // ------------------------------------------------------------ 当前响铃对象

    private static Object currentRing() {
        try {
            Class<?> c = XposedHelpers.findClassIfExists("xd0", loader);
            return c == null ? null : XposedHelpers.getStaticObjectField(c, "j");
        } catch (Throwable t) {
            return null;
        }
    }

    private static long idOf(Object t7) {
        try {
            return XposedHelpers.getLongField(t7, "c");
        } catch (Throwable t) {
            return -1;
        }
    }

    // ------------------------------------------------------------ 响铃开始 / 结束 -> 华为健康

    private static void hookRingStart() {
        Class<?> svc = XposedHelpers.findClassIfExists("com.oplus.alarmclock.alert.AlarmService", loader);
        if (svc == null) {
            Log.i("[时钟] 找不到 AlarmService");
            return;
        }
        XposedBridge.hookAllMethods(svc, "onStartCommand", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                Intent in = (Intent) p.args[0];
                if (in == null || !"START_ALARM".equals(in.getAction())) return;
                Object t7 = null;
                try {
                    t7 = XposedHelpers.getObjectField(p.thisObject, "g");
                } catch (Throwable ignored) {
                }
                if (t7 == null) t7 = currentRing();
                if (t7 == null) {
                    Log.i("[时钟] START_ALARM 但取不到当前闹钟对象");
                    return;
                }
                notifyRing("START", t7);
            }
        });
        Log.i("[时钟] hook AlarmService.onStartCommand");
    }

    private static void hookStateMethods() {
        Class<?> asm = XposedHelpers.findClassIfExists("com.oplus.alarmclock.alarmclock.AlarmStateManager", loader);
        if (asm == null) {
            Log.i("[时钟] 找不到 AlarmStateManager");
            return;
        }
        for (Method m : asm.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != void.class) continue;
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != 2 || ps[0] != Context.class || !Parcelable.class.isAssignableFrom(ps[1])) continue;
            final String ev;
            if ("p".equals(m.getName())) {
                stopM = m;
                ev = "DISMISS";
            } else if ("t".equals(m.getName())) {
                snoozeM = m;
                ev = "SNOOZE";
            } else {
                continue;
            }
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    Object t7 = p.args[1];
                    Object cur = currentRing();
                    // 只在“正在响的这一条”结束时通知，避免删除/修改未来闹钟时误报
                    if (t7 == null || cur == null || idOf(cur) != idOf(t7)) return;
                    notifyRing(ev, t7);
                }
            });
            Log.i("[时钟] hook AlarmStateManager." + m.getName() + " -> " + ev);
        }
    }

    private static void notifyRing(String event, Object t7) {
        try {
            if (!ConfigCenter.isEnabled(ConfigCenter.KEY_ALARM_LINK)) return;
            long id = idOf(t7);
            long time = XposedHelpers.getLongField(t7, "j");
            if ("START".equals(event)) {
                String key = id + ":" + time;
                long now = System.currentTimeMillis();
                if (key.equals(lastStartKey) && now - lastStartAt < 5000) return; // 同一次响铃去重
                lastStartKey = key;
                lastStartAt = now;
            }
            String label = "";
            int snooze = 5;
            try {
                Object l = XposedHelpers.callMethod(t7, "d");
                if (l != null) label = String.valueOf(l);
            } catch (Throwable ignored) {
            }
            try {
                Object q = XposedHelpers.getObjectField(t7, "q");
                snooze = XposedHelpers.getIntField(q, "D");
            } catch (Throwable ignored) {
            }
            Intent i = new Intent(Constants.ACTION_RING_EVENT);
            i.setPackage(Constants.PKG_HEALTH);
            i.putExtra("event", event);
            i.putExtra("label", label);
            i.putExtra("snooze", snooze);
            i.putExtra("time", time);
            Log.i("[时钟] 响铃事件 " + event + " scheduleId=" + id + " 贪睡分钟=" + snooze);
            Shared.broadcast(appCtx, i);
        } catch (Throwable t) {
            Log.i("[时钟] 发送响铃事件失败: " + t);
        }
    }

    // ------------------------------------------------------------ 华为健康 -> 时钟：停止 / 贪睡

    private static void registerCmdReceiver() {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String from = Shared.sentFrom(this);
                if (!(Constants.PKG_HEALTH.equals(from) || Shared.debugToken(i))) {
                    Log.i("[时钟] 拒绝命令：发送方=" + from);
                    return;
                }
                final String op = i.getStringExtra(Constants.EXTRA_OP);
                Log.i("[时钟] 收到命令 op=" + op);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        doCmd(op);
                    }
                });
            }
        };
        appCtx.registerReceiver(r, new IntentFilter(Constants.ACTION_ALARM_CMD), null, null, Context.RECEIVER_EXPORTED);
        Log.i("[时钟] 已注册命令接收器");
    }

    private static void doCmd(String op) {
        Object cur = currentRing();
        if (cur == null) {
            Log.i("[时钟] 当前没有正在响的闹钟，忽略 " + op);
            return;
        }
        Method m = Constants.OP_ALARM_STOP.equals(op) ? stopM : Constants.OP_ALARM_SNOOZE.equals(op) ? snoozeM : null;
        if (m == null) {
            Log.i("[时钟] 未找到对应方法，op=" + op);
            return;
        }
        try {
            m.invoke(null, appCtx, cur);
            Log.i("[时钟] 已执行 " + op + "（" + m.getName() + "）");
        } catch (Throwable t) {
            Log.i("[时钟] 执行 " + op + " 失败: " + t);
        }
    }
}
