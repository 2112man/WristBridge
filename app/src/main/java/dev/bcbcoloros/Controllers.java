package dev.bcbcoloros;

import android.app.NotificationManager;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.provider.Settings;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.Executor;

/** 勿扰与热点的实际执行（在 system_server 中运行）。 */
final class Controllers {
    private Controllers() {}

    static void run(Context ctx, String op) {
        if (op == null) return;
        try {
            switch (op) {
                case Constants.OP_TOGGLE_DND:
                case Constants.OP_DND_ON:
                case Constants.OP_DND_OFF:
                    dnd(ctx, op);
                    break;
                case Constants.OP_TOGGLE_HOTSPOT:
                case Constants.OP_HOTSPOT_ON:
                case Constants.OP_HOTSPOT_OFF:
                    hotspot(ctx, op);
                    break;
                default:
                    Log.i("未知指令: " + op);
            }
        } catch (Throwable t) {
            Log.i("执行 " + op + " 失败: " + t);
        }
    }

    // ------------------------------------------------------------------ 勿扰

    static boolean isDndOn(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        int filter = nm.getCurrentInterruptionFilter();
        int zen = Settings.Global.getInt(ctx.getContentResolver(), "zen_mode", 0);
        return (filter != NotificationManager.INTERRUPTION_FILTER_ALL
                && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN) || zen > 0;
    }

    private static void dnd(Context ctx, String op) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        boolean on = isDndOn(ctx);
        boolean wantOn;
        if (Constants.OP_DND_ON.equals(op)) wantOn = true;
        else if (Constants.OP_DND_OFF.equals(op)) wantOn = false;
        else wantOn = !on;
        int target = wantOn ? Constants.DND_ON_FILTER : NotificationManager.INTERRUPTION_FILTER_ALL;
        nm.setInterruptionFilter(target);
        Log.i("勿扰 " + (on ? "开" : "关") + " -> 目标过滤级别=" + target + "，设置后=" + nm.getCurrentInterruptionFilter());
    }

    // ------------------------------------------------------------------ 热点

    static boolean isHotspotOn(Context ctx) {
        try {
            WifiManager wm = ctx.getSystemService(WifiManager.class);
            Method m = WifiManager.class.getMethod("isWifiApEnabled");
            return (Boolean) m.invoke(wm);
        } catch (Throwable ignored) {
        }
        try {
            Object tm = ctx.getSystemService("tethering");
            String[] ifaces = (String[]) tm.getClass().getMethod("getTetheredIfaces").invoke(tm);
            return ifaces != null && ifaces.length > 0;
        } catch (Throwable t) {
            Log.i("无法读取热点状态: " + t);
            return false;
        }
    }

    private static void hotspot(Context ctx, String op) throws Exception {
        boolean on = isHotspotOn(ctx);
        boolean wantOn;
        if (Constants.OP_HOTSPOT_ON.equals(op)) wantOn = true;
        else if (Constants.OP_HOTSPOT_OFF.equals(op)) wantOn = false;
        else wantOn = !on;
        Log.i("热点 当前=" + (on ? "开" : "关") + " 目标=" + (wantOn ? "开" : "关"));
        if (wantOn == on) return;

        Object tm = ctx.getSystemService("tethering");
        if (tm == null) throw new IllegalStateException("tethering 服务为空");
        if (wantOn) startTethering(ctx, tm);
        else stopTethering(tm);
    }

    private static Object noopProxy(String ifaceName) throws Exception {
        Class<?> cb = Class.forName(ifaceName);
        return Proxy.newProxyInstance(cb.getClassLoader(), new Class<?>[]{cb}, new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                Log.i("热点回调: " + method.getName() + (args != null && args.length > 0 ? " args=" + args[0] : ""));
                return null;
            }
        });
    }

    private static void startTethering(Context ctx, Object tm) throws Exception {
        Executor ex = ctx.getMainExecutor();
        Object cb = noopProxy("android.net.TetheringManager$StartTetheringCallback");
        Class<?> cbClass = Class.forName("android.net.TetheringManager$StartTetheringCallback");
        try {
            // 日志已证实在 ColorOS 17 上仍存在：startTethering(int, Executor, StartTetheringCallback)
            Method m = tm.getClass().getMethod("startTethering", int.class, Executor.class, cbClass);
            m.invoke(tm, 0, ex, cb);
            Log.i("热点：已调用 startTethering(int)");
            return;
        } catch (Throwable t) {
            Log.i("startTethering(int) 失败，改用 TetheringRequest: " + t);
        }
        Object req = buildRequest();
        Method m = tm.getClass().getMethod("startTethering", req.getClass(), Executor.class, cbClass);
        m.invoke(tm, req, ex, cb);
        Log.i("热点：已调用 startTethering(TetheringRequest)");
    }

    private static void stopTethering(Object tm) throws Exception {
        Method stop;
        try {
            stop = tm.getClass().getMethod("stopTethering", int.class);
        } catch (NoSuchMethodException e) {
            // 仅方法签名缺失时才回退；实际调用抛异常不能升级为“关闭所有共享”，
            // 否则会把 USB / 蓝牙共享一起断掉。
            Log.i("stopTethering(int) 不存在，改用 stopAllTethering: " + e);
            tm.getClass().getMethod("stopAllTethering").invoke(tm);
            return;
        }
        stop.invoke(tm, 0);
        Log.i("热点：已调用 stopTethering(int)");
    }

    /** 日志证实 ColorOS 17 的请求类是嵌套类 TetheringManager$TetheringRequest，Builder(int) 构造。 */
    private static Object buildRequest() throws Exception {
        Class<?> b = Class.forName("android.net.TetheringManager$TetheringRequest$Builder");
        Constructor<?> k = b.getConstructor(int.class);
        Object builder = k.newInstance(0);
        return b.getMethod("build").invoke(builder);
    }
}
