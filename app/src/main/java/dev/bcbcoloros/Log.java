package dev.bcbcoloros;

import de.robv.android.xposed.XposedBridge;

final class Log {
    static volatile String proc = "?";

    private Log() {}

    static void i(String msg) {
        XposedBridge.log("[BCBX][" + proc + "] " + msg);
    }
}
