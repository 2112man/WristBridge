package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import de.robv.android.xposed.XposedHelpers;

/** 跨进程广播的公共工具：发送时共享身份，接收时读取发送方包名。 */
final class Shared {
    private Shared() {}

    static boolean broadcast(Context c, Intent i) {
        if (c == null) {
            Log.i("没有 Context，无法发送广播");
            return false;
        }
        Bundle opts = null;
        try {
            Class<?> bo = Class.forName("android.app.BroadcastOptions");
            Object o = bo.getMethod("makeBasic").invoke(null);
            bo.getMethod("setShareIdentityEnabled", boolean.class).invoke(o, true);
            opts = (Bundle) bo.getMethod("toBundle").invoke(o);
        } catch (Throwable t) {
            Log.i("无法开启共享身份（接收方会拒绝）: " + t);
        }
        try {
            c.sendBroadcast(i, null, opts);
            return true;
        } catch (Throwable t) {
            Log.i("发送广播失败: " + t);
            return false;
        }
    }

    static String sentFrom(BroadcastReceiver r) {
        try {
            return (String) XposedHelpers.callMethod(r, "getSentFromPackage");
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean debugToken(Intent i) {
        return Constants.DEBUG_ALLOW_SHELL && Constants.DEBUG_TOKEN.equals(i.getStringExtra(Constants.EXTRA_TOKEN));
    }
}
