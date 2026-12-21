package dev.bcbcoloros;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class ModuleEntry implements IXposedHookLoadPackage {
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        try {
            if ("android".equals(lp.packageName) || "android".equals(lp.processName)
                    || "system".equals(lp.processName) || "system_server".equals(lp.processName)) {
                // v0.9.17：LSPosed 给 system_server 的 packageName/processName 组合在不同版本里不同，放宽判断
                Log.proc = "system_server";
                Log.i("加载 system_server pkg=" + lp.packageName + " proc=" + lp.processName);
                SystemSide.hook(lp);
            } else if ("com.heytap.mydevices".equals(lp.packageName)) {
                Log.proc = lp.processName;
                if ("com.heytap.mydevices".equals(lp.processName)) {
                    MyDevicesSide.hook(lp);
                }
            } else if ("com.coloros.alarmclock".equals(lp.packageName)) {
                Log.proc = lp.processName;
                if ("com.coloros.alarmclock".equals(lp.processName)) {
                    ClockSide.hook(lp);
                }
            } else if ("com.huawei.health".equals(lp.packageName)) {
                Log.proc = lp.processName;
                HealthSide.hook(lp);
            } else if ("com.heytap.health".equals(lp.packageName)) {
                Log.proc = lp.processName;
                if ("com.heytap.health".equals(lp.processName)) {
                    // v0.6 健康导入：只在 OPPO 健康默认主进程生效
                    HeytapImport.hook(lp);
                } else if ("com.heytap.health:SportDaemonService".equals(lp.processName)) {
                    // v0.9.4：读表转换 PhysicalMentalStore.d 在该进程执行，读时补齐 hook 装在这里
                    HeytapImport.hookDaemon(lp);
                }
            } else if ("com.android.systemui".equals(lp.packageName)) {
                // v0.9.5 实况窗：SystemUI 流体云（LiveAlert）hook
                Log.proc = lp.processName;
                if ("com.android.systemui".equals(lp.processName)) {
                    LiveWindowSide.hook(lp);
                }
            }
        } catch (Throwable t) {
            Log.i("handleLoadPackage 异常: " + t);
        }
    }
}
