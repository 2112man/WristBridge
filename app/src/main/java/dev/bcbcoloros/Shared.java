package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import de.robv.android.xposed.XposedHelpers;

/* JADX INFO: loaded from: classes2.dex */
final class Shared {
    private Shared() {
    }

    static boolean broadcast(Context c, Intent i) {
        if (c == null) {
            Log.i("没有 Context，无法发送广播");
            return false;
        }
        Bundle opts = null;
        try {
            Class<?> bo = Class.forName("android.app.BroadcastOptions");
            Object o = bo.getMethod("makeBasic", new Class[0]).invoke(null, new Object[0]);
            bo.getMethod("setShareIdentityEnabled", Boolean.TYPE).invoke(o, true);
            opts = (Bundle) bo.getMethod("toBundle", new Class[0]).invoke(o, new Object[0]);
        } catch (Throwable t) {
            // 接收方依赖 getSentFromUid/getSentFromPackage 做校验，没有共享身份必然被拒。
            Log.i("无法开启共享身份，取消发送: " + t);
            return false;
        }
        if (opts == null) {
            Log.i("无法开启共享身份，取消发送: BroadcastOptions.toBundle() 返回 null");
            return false;
        }
        try {
            c.sendBroadcast(i, null, opts);
            return true;
        } catch (Throwable t2) {
            Log.i("发送广播失败: " + t2);
            return false;
        }
    }

    static String sentFrom(BroadcastReceiver r) {
        try {
            return (String) XposedHelpers.callMethod(r, "getSentFromPackage", new Object[0]);
        } catch (Throwable th) {
            return null;
        }
    }

    static boolean debugToken(Intent i) {
        if (!Constants.DEBUG_ALLOW_SHELL) {
            return false;
        }
        return i != null && Constants.DEBUG_TOKEN.equals(i.getStringExtra(Constants.EXTRA_TOKEN));
    }
}
