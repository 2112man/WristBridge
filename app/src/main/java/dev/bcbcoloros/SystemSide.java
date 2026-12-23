package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.HandlerThread;

import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** system_server 一侧：接收指令广播并执行。 */
final class SystemSide {
    private static final AtomicBoolean DONE = new AtomicBoolean(false);

    private SystemSide() {}

    static void hook(final LoadPackageParam lp) {
        Class<?> ams = XposedHelpers.findClassIfExists("com.android.server.am.ActivityManagerService", lp.classLoader);
        if (ams == null) {
            Log.i("找不到 ActivityManagerService");
            return;
        }
        XposedBridge.hookAllMethods(ams, "systemReady", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!DONE.compareAndSet(false, true)) return;
                try {
                    Context ctx = (Context) XposedHelpers.getObjectField(p.thisObject, "mContext");
                    register(ctx);
                } catch (Throwable t) {
                    Log.i("注册接收器失败: " + t);
                }
            }
        });
    }

    private static void register(final Context ctx) {
        HandlerThread ht = new HandlerThread("bcbx-exec");
        ht.start();
        Handler h = new Handler(ht.getLooper());
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                if (i != null && ConfigCenter.ACTION_SET.equals(i.getAction())) {
                    ConfigCenter.handleSetRequest(c, this, i);
                    return;
                }
                if (i != null && ConfigCenter.ACTION_SET_BAND_MAC.equals(i.getAction())) {
                    ConfigCenter.handleSetBandMacRequest(c, this, i);
                    return;
                }
                int uid = -1;
                try {
                    // Android 14+：发送方必须开启“共享身份”才能拿到 uid；拿不到一律拒绝
                    uid = (Integer) XposedHelpers.callMethod(this, "getSentFromUid");
                } catch (Throwable ignored) {
                }
                if (!allowed(c, uid, i)) {
                    Log.i("拒绝指令：发送方 uid=" + uid);
                    return;
                }
                String op = i.getStringExtra(Constants.EXTRA_OP);
                Log.i("收到指令 op=" + op + " fromUid=" + uid);
                Controllers.run(c, op);
            }
        };
        IntentFilter filter = new IntentFilter(Constants.ACTION_BAND);
        filter.addAction(ConfigCenter.ACTION_SET);
        filter.addAction(ConfigCenter.ACTION_SET_BAND_MAC);
        ctx.registerReceiver(r, filter, null, h, Context.RECEIVER_EXPORTED);
        Log.i("已在 system_server 注册指令接收器");
        StatusCenter.register(ctx, "system_server");
    }

    private static boolean allowed(Context ctx, int uid, Intent i) {
        if (uid < 0) {
            // 拿不到发送方 uid：仅调试版且口令正确才放行
            return Constants.DEBUG_ALLOW_SHELL
                    && Constants.DEBUG_TOKEN.equals(i.getStringExtra(Constants.EXTRA_TOKEN));
        }
        try {
            int healthUid = ctx.getPackageManager().getPackageUid(Constants.PKG_HEALTH, 0);
            if (uid == healthUid) return true;
        } catch (Throwable ignored) {
        }
        // root/shell 的调试通道同样必须携带口令；不能只凭 UID 放行。
        return Constants.DEBUG_ALLOW_SHELL && (uid == 0 || uid == 2000)
                && Constants.DEBUG_TOKEN.equals(i.getStringExtra(Constants.EXTRA_TOKEN));
    }
}
