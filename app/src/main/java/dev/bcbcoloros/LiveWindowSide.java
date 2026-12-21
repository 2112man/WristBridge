package dev.bcbcoloros;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.service.notification.StatusBarNotification;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/**
 * v0.9.5 实况窗：运行在 com.android.systemui 进程，监听 ColorOS 流体云（LiveAlert）
 * 的增/改/删，转成事件广播给华为健康进程（com.huawei.health），由那边调华为原生推送服务。
 * hook 点与 Watch-bridge 的 SystemMoonWindowHook 一致：
 *   OplusLiveAlertNotificationsRepository.entryToLiveAlert / setLiveAlerts / access$notifyNotificationRemove / access$removeLiveAlert
 */
final class LiveWindowSide {

    private static final AtomicBoolean DONE = new AtomicBoolean(false);
    private static final Map<String, JSONObject> active = new LinkedHashMap<String, JSONObject>();
    private static final Map<String, JSONObject> pending = new LinkedHashMap<String, JSONObject>();
    private static final Set<ClassLoader> seededCls = new HashSet<ClassLoader>();
    private static Context ctx;
    private static Handler worker;
    private static volatile int dropLog = 0;
    private static volatile int dbgEntryLog = 0;
    private static volatile int dbgListLog = 0;
    private static volatile int dbgSeedlingLog = 0;
    private static volatile int dbgUiLog = 0;
    /** 卡片 sid -> 实况窗 key（支持多 App 并行） */
    /**
     * 通用兜底允许的 App（流体云 → 实况窗）。高德在专门分支，无需列入。
     * 不放开给所有 App 是因为系统应用（相册/设置/天气等）的种子卡片多是推荐/识别类噪声。
     */
    private static final Set<String> GENERIC_PKGS = new HashSet<String>(java.util.Arrays.asList(
            // 地图
            "com.baidu.BaiduMap", "com.tencent.map",
            // 出行/打车/票务
            "com.sdu.didi.psnger", "com.sdu.didi.gsui", "com.didiglobal.passenger",
            "com.sankuai.meituan.dispatch", "com.sankuai.meituan.dispatch.dache",
            "com.meituan.imeituan", "com.sankuai.meituan", "me.ele",
            "com.taobao.trip", "com.MobileTicket", "com.taobao.taobao", "com.jingdong.app.mall",
            // 音乐/播客
            "com.netease.cloudmusic", "com.tencent.qqmusic", "com.heytap.music",
            "com.kugou.android", "com.kuwo.player",
            // 时钟/录屏
            "com.coloros.alarmclock", "com.android.deskclock",
            "com.coloros.screenrecorder", "com.oplus.screenrecorder"
    ));
    private static final Map<String, String> sidToKey = new HashMap<String, String>();
    private static final Map<String, Runnable> pendingEnds = new HashMap<String, Runnable>();

    private LiveWindowSide() {
    }

    static void hook(final XC_LoadPackage.LoadPackageParam lp) {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                if (DONE.compareAndSet(false, true)) {
                    ctx = (Context) p.thisObject;
                    install(lp.classLoader);
                }
            }
        });
    }

    private static void install(ClassLoader cl) {
        try {
            HandlerThread ht = new HandlerThread("bcbx-livewindow");
            ht.start();
            worker = new Handler(ht.getLooper());
            Class<?> repo = XposedHelpers.findClassIfExists(
                    "com.oplus.systemui.statusbar.notification.livealert.data.repository.OplusLiveAlertNotificationsRepository", cl);
            if (repo == null) {
                Log.i("[实况] 未找到 LiveAlert Repository，跳过");
                return;
            }
            int hooked = 0;
            Class<?> entryCls = XposedHelpers.findClassIfExists(
                    "com.android.systemui.statusbar.notification.collection.NotificationEntry", cl);
            // 1) entryToLiveAlert(NotificationEntry, int, int, boolean)
            try {
                XposedHelpers.findAndHookMethod(repo, "entryToLiveAlert", entryCls, int.class, int.class, boolean.class,
                        new XC_MethodHook() {
                            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                                try {
                                    final StatusBarNotification sbn = ((StatusBarNotification)
                                            XposedHelpers.callMethod(p.args[0], "getSbn")).clone();
                                    final boolean promoted = (((Integer) p.args[1]).intValue() & 2) != 0;
                                    if (dbgEntryLog < 60) {
                                        dbgEntryLog++;
                                        Log.i("[实况] entryToLiveAlert pkg=" + sbn.getPackageName()
                                                + " a1=" + p.args[1] + " a2=" + p.args[2] + " a3=" + p.args[3]
                                                + " res=" + (p.getResult() != null));
                                    }
                                    worker.post(new Runnable() {
                                        public void run() {
                                            capture(sbn, promoted);
                                        }
                                    });
                                } catch (Throwable t) {
                                    Log.i("[实况] entryToLiveAlert 处理异常: " + t);
                                }
                            }
                        });
                hooked++;
            } catch (Throwable t) {
                Log.i("[实况] hook entryToLiveAlert 失败: " + t);
            }
            // 2) setLiveAlerts(List)：读取 this.liveAlertList 得到当前有效实况列表
            try {
                XposedHelpers.findAndHookMethod(repo, "setLiveAlerts", List.class, new XC_MethodHook() {
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        try {
                            final List<?> list = (List<?>) XposedHelpers.getObjectField(p.thisObject, "liveAlertList");
                            final List<StatusBarNotification> snbs = new ArrayList<StatusBarNotification>();
                            final Set<String> keys = new HashSet<String>();
                            StringBuilder raw = new StringBuilder();
                            if (list != null) {
                                for (Object o : list) {
                                    if (o == null) continue;
                                    int flag = ((Number) XposedHelpers.callMethod(o, "getEntryFlag")).intValue();
                                    StatusBarNotification sbn = (StatusBarNotification) XposedHelpers.callMethod(o, "getSbn");
                                    if (raw.length() < 600) {
                                        raw.append("[").append(sbn == null ? "null" : sbn.getPackageName())
                                                .append(" flag=").append(flag).append(" cls=").append(o.getClass().getSimpleName()).append("]");
                                    }
                                    if ((flag & 2) == 0) continue;
                                    if (sbn == null) continue;
                                    snbs.add(sbn.clone());
                                    keys.add(sbn.getKey());
                                }
                            }
                            if (dbgListLog < 40) {
                                dbgListLog++;
                                Log.i("[实况] setLiveAlerts size=" + (list == null ? -1 : list.size())
                                        + " kept=" + snbs.size() + " raw=" + raw);
                            }
                            worker.post(new Runnable() {
                                public void run() {
                                    onList(snbs, keys);
                                }
                            });
                        } catch (Throwable t) {
                            Log.i("[实况] setLiveAlerts 处理异常: " + t);
                        }
                    }
                });
                hooked++;
            } catch (Throwable t) {
                Log.i("[实况] hook setLiveAlerts 失败: " + t);
            }
            // 3) 删除路径
            try {
                XposedBridge.hookAllMethods(repo, "access$notifyNotificationRemove", new XC_MethodHook() {
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        try {
                            if (p.args != null && p.args.length > 1 && p.args[1] instanceof StatusBarNotification) {
                                final String key = ((StatusBarNotification) p.args[1]).getKey();
                                worker.post(new Runnable() {
                                    public void run() {
                                        end(key);
                                    }
                                });
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                hooked++;
            } catch (Throwable t) {
                Log.i("[实况] hook access$notifyNotificationRemove 失败: " + t);
            }
            try {
                XposedBridge.hookAllMethods(repo, "access$removeLiveAlert", new XC_MethodHook() {
                    protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                        try {
                            final String key = String.valueOf(XposedHelpers.callMethod(p.args[1], "getKey"));
                            worker.post(new Runnable() {
                                public void run() {
                                    end(key);
                                }
                            });
                        } catch (Throwable ignored) {
                        }
                    }
                });
                hooked++;
            } catch (Throwable t) {
                Log.i("[实况] hook access$removeLiveAlert 失败: " + t);
            }
            Log.i("[实况] SystemUI 实况窗 hook 已装 count=" + hooked + " repo=" + repo.getSimpleName());
            // v0.9.8：先尝试主 CL，再通过 SeedlingPluginManager.onPluginConnected 拿插件 CL 再 hook
            hookSeedlingCl(cl);
            hookSeedlingPluginManager(cl);
        } catch (Throwable t) {
            Log.i("[实况] SystemUI install 失败: " + t);
        }
    }

    private static void hookSeedlingPluginManager(final ClassLoader cl) {
        try {
            Class<?> cPluginMgr = XposedHelpers.findClassIfExists(
                    "com.oplus.systemui.statusbar.seeding.SeedlingPluginManager", cl);
            if (cPluginMgr == null) {
                Log.i("[实况] 未找到 SeedlingPluginManager");
                return;
            }
            XposedBridge.hookAllMethods(cPluginMgr, "onPluginConnected", new XC_MethodHook() {
                protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                    try {
                        if (p.args == null || p.args.length == 0 || p.args[0] == null) return;
                        Object plugin = p.args[0];
                        ClassLoader pcl = plugin.getClass().getClassLoader();
                        Log.i("[实况] onPluginConnected plugin=" + plugin.getClass().getName() + " cl=" + pcl);
                        hookSeedlingCl(pcl);
                    } catch (Throwable t) {
                        Log.i("[实况] onPluginConnected 处理异常: " + t);
                    }
                }
            });
            Log.i("[实况] SeedlingPluginManager hook 已装");
        } catch (Throwable t) {
            Log.i("[实况] hookSeedlingPluginManager 失败: " + t);
        }
    }

    private static void hookSeedlingCl(ClassLoader pcl) {
        if (pcl == null) return;
        synchronized (seededCls) {
            if (!seededCls.add(pcl)) return;
        }
        try {
            Class<?> cMgr = XposedHelpers.findClassIfExists(
                    "com.oplus.pantanal.seedling.update.SeedlingUpdateManager", pcl);
            Log.i("[实况] seedling CL=" + pcl + " SeedlingUpdateManager=" + (cMgr != null));
            if (cMgr == null) return;
            XC_MethodHook cb = new XC_MethodHook() {
                protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                    try {
                        if (dbgSeedlingLog >= 80) return;
                        dbgSeedlingLog++;
                        Log.i("[实况] seedling " + p.method.getName() + " args:" + dumpArgs(p.args));
                    } catch (Throwable t) {
                        Log.i("[实况] seedling 日志异常: " + t);
                    }
                }
            };
            XposedBridge.hookAllMethods(cMgr, "updateAllCardData", cb);
            XposedBridge.hookAllMethods(cMgr, "updateData", cb);
            Log.i("[实况] seedling 诊断 hook 已装 cl=" + pcl);
            // v0.9.10：pantanal 卡片数据入口 pantanal.app.seedling.b (SeedlingCardImpl) 的 h/e(PantanalUIData)
            try {
                Class<?> cCard = XposedHelpers.findClassIfExists("pantanal.app.seedling.b", pcl);
                if (cCard == null) {
                    Log.i("[实况] 未找到 pantanal.app.seedling.b");
                } else {
                    XC_MethodHook uiCb = new XC_MethodHook() {
                        protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                            try {
                                if (p.args != null && p.args.length > 0 && p.args[0] != null) {
                                    onCardUiData(p.thisObject, p.args[0]);
                                }
                            } catch (Throwable t) {
                                Log.i("[实况] UIData 处理异常: " + t);
                            }
                        }
                    };
                    XposedBridge.hookAllMethods(cCard, "h", uiCb);
                    XposedBridge.hookAllMethods(cCard, "e", uiCb);
                    // 生命周期：卡片销毁/释放后延时 15s 结束对应实况窗（有新数据会取消）
                    XC_MethodHook lifeCb = new XC_MethodHook() {
                        protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                            try {
                                String sid = "";
                                try {
                                    sid = String.valueOf(XposedHelpers.callMethod(p.thisObject, "getServiceId"));
                                } catch (Throwable ignored) {
                                }
                                String mn = p.method.getName();
                                if ("onHide".equals(mn)) return; // 仅诊断用，不联动
                                final String k = sidToKey.get(sid);
                                if (k != null) {
                                    Log.i("[实况] 卡片生命周期 " + mn + " sid=" + sid + " key=" + k);
                                    if ("onDestroy".equals(mn) || "release".equals(mn)) {
                                        scheduleEnd(sid, k);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    };
                    XposedBridge.hookAllMethods(cCard, "onDestroy", lifeCb);
                    XposedBridge.hookAllMethods(cCard, "release", lifeCb);
                    XposedBridge.hookAllMethods(cCard, "onHide", lifeCb);
                    Log.i("[实况] pantanal 卡片数据 hook 已装");
                }
            } catch (Throwable t) {
                Log.i("[实况] hook pantanal 数据失败: " + t);
            }
        } catch (Throwable t) {
            Log.i("[实况] hookSeedlingCl 失败: " + t);
        }
    }

    /** 从 card_unique_key（如 10000227&0&20_sid=536878696_rk=..）里取稳定的 sid */
    private static String sidOf(String ckey) {
        if (ckey == null) return "";
        int i = ckey.indexOf("sid=");
        if (i < 0) return "";
        int j = i + 4;
        int e = j;
        while (e < ckey.length()) {
            char c = ckey.charAt(e);
            if (c == '_' || c == '&' || c == '|') break;
            e++;
        }
        return ckey.substring(j, e);
    }

    private static String clean(Object o) {
        if (o == null) return "";
        String s = String.valueOf(o).trim();
        return "null".equals(s) ? "" : s;
    }

    /** 文本是否适合展示（过滤链接/图片/纯数字/过长） */
    private static boolean goodText(String s) {
        if (s == null) return false;
        s = s.trim();
        if (s.isEmpty() || s.length() > 50) return false;
        String l = s.toLowerCase();
        if (l.contains("://") || l.startsWith("data:image") || l.startsWith("content:")
                || l.startsWith("drawable") || l.startsWith("res:")) return false;
        if (l.matches("[0-9.%-]+")) return false;
        if (l.matches(".*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}.*")) return false; // UUID 等机器串
        return true;
    }

    /** 高德导航：distanceWithUnit + operation + where */
    private static String amapText(JSONObject ui) {
        String dist = clean(ui.optString("distanceWithUnit", ""));
        String opText = clean(ui.optString("operation", ""));
        String where = clean(ui.optString("where", ""));
        boolean showWhere = ui.optBoolean("isShowWhere", true);
        StringBuilder tb = new StringBuilder();
        if (!dist.isEmpty()) tb.append(dist);
        if (showWhere && !opText.isEmpty()) {
            if (tb.length() > 0) tb.append(' ');
            tb.append(opText);
        }
        if (showWhere && !where.isEmpty()) {
            if (tb.length() > 0) tb.append(' ');
            tb.append(where);
        }
        return tb.toString().trim();
    }

    private static final String[] GENERIC_KEYS = {
            "subTitle", "subtitle", "content", "text", "desc", "description", "message", "msg",
            "status", "tips", "tip", "title", "mainTitle", "headline", "name", "where", "address",
            "poiName", "roadName", "timeText", "remainTimeText", "progressText"
    };

    /** 通用兜底：从 ui_data 里挑 1~2 个像文案的字符串；不行再退回 SeedlingUIData 的 title/des */
    private static String genericText(JSONObject ui, Object pui) {
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new HashSet<String>();
        int parts = 0;
        for (String k : GENERIC_KEYS) {
            String v = clean(ui.optString(k, ""));
            if (goodText(v) && seen.add(v)) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(v);
                parts++;
                if (parts >= 2) break;
            }
        }
        if (sb.length() == 0) {
            try {
                Iterator<String> it = ui.keys();
                while (it.hasNext() && parts < 2) {
                    Object v = ui.opt(it.next());
                    if (!(v instanceof String)) continue;
                    String sv = clean(v);
                    if (goodText(sv) && seen.add(sv)) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(sv);
                        parts++;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (sb.length() == 0) {
            try {
                Object su = XposedHelpers.callMethod(pui, "getSeedlingUIData");
                if (su != null) {
                    String t = clean(XposedHelpers.callMethod(su, "getTitle"));
                    String d = clean(XposedHelpers.callMethod(su, "getDes"));
                    if (goodText(t)) sb.append(t);
                    if (goodText(d)) {
                        if (sb.length() > 0) sb.append(' ');
                        sb.append(d);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.toString().trim();
    }

    private static String appLabel(String pkg) {
        try {
            if (ctx != null) {
                CharSequence cs = ctx.getPackageManager().getApplicationLabel(
                        ctx.getPackageManager().getApplicationInfo(pkg, 0));
                if (cs != null && cs.length() > 0) return cs.toString();
            }
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    /**
     * 流体云卡片数据（pantanal 通道推给 SystemUI 插件的 ui_data JSON）统一入口：
     *   options.dataSourcePkgName = 来源 App
     *   card_unique_key 里 sid= 稳定标识一次会话；
     *   高德走专门映射（距离+动作+路名，标题"高德导航"），其它 App 走通用兜底（App 名 + ui_data 文案）。
     */
    private static void onCardUiData(Object card, Object pui) {
        if (pui == null || !"PantanalUIData".equals(pui.getClass().getSimpleName())) return;
        String js = null;
        try {
            Object d = XposedHelpers.callMethod(pui, "getData");
            if (d instanceof byte[]) js = new String((byte[]) d, "UTF-8");
        } catch (Throwable t) {
            return;
        }
        if (js == null || js.length() < 10) return;
        JSONObject root;
        try {
            root = new JSONObject(js);
        } catch (Throwable t) {
            return;
        }
        JSONObject opt = root.optJSONObject("options");
        String srcPkg = opt == null ? "" : opt.optString("dataSourcePkgName", "");
        if (srcPkg.isEmpty()) return;
        if ("com.android.systemui".equals(srcPkg) || "dev.bcbcoloros".equals(srcPkg)) return;
        JSONObject ui = root.optJSONObject("ui_data");
        if (ui == null) ui = new JSONObject();
        String ckey = root.optString("card_unique_key", "");
        String sid = sidOf(ckey);
        if (sid.isEmpty()) sid = "x";

        boolean isAmap = "com.autonavi.minimap".equals(srcPkg);
        if (!isAmap && !GENERIC_PKGS.contains(srcPkg)) {
            if (dbgUiLog < 20) {
                dbgUiLog++;
                String raw = ui.toString();
                Log.i("[实况] 跳过未适配应用 pkg=" + srcPkg + " key=" + ckey
                        + " ui=" + (raw.length() > 200 ? raw.substring(0, 200) : raw));
            }
            return;
        }
        String title = isAmap ? "高德导航" : appLabel(srcPkg);
        String text = isAmap ? amapText(ui) : genericText(ui, pui);
        if (text == null || text.trim().isEmpty()) {
            if (dbgUiLog < 15) {
                dbgUiLog++;
                String raw = ui.toString();
                Log.i("[实况] 未识别卡片 pkg=" + srcPkg + " key=" + ckey
                        + " ui=" + (raw.length() > 300 ? raw.substring(0, 300) : raw));
            }
            return;
        }
        text = text.trim();
        String key = isAmap ? ("bcbx:amap:" + sid) : ("bcbx:seed:" + srcPkg + ":" + sid);
        try {
            // 同一 sid 有新数据：取消待执行的结束
            cancelPendingEnd(sid);
            JSONObject old = active.get(key);
            if (old != null && text.equals(old.optString("text")) && title.equals(old.optString("title"))) {
                return;
            }
            String prev = sidToKey.get(sid);
            if (prev != null && !prev.equals(key)) {
                end(prev);
            }
            sidToKey.put(sid, key);
            boolean exists = old != null;
            JSONObject ev = new JSONObject()
                    .put("key", key)
                    .put("nativeId", MoonPayload.identity(key))
                    .put("package", srcPkg)
                    .put("title", title)
                    .put("text", text)
                    .put("progress", -1)
                    .put("operation", exists ? 1 : 0)
                    .put("atMs", System.currentTimeMillis());
            pending.put(key, ev);
            Log.i("[实况] " + (isAmap ? "高德导航" : "流体云") + " " + (exists ? "更新" : "新建")
                    + " pkg=" + srcPkg + " title=" + title + " text=" + text
                    + " sid=" + sid + " key=" + ckey);
            flush();
        } catch (Throwable e) {
            Log.i("[实况] 卡片事件异常: " + e);
        }
    }

    private static void scheduleEnd(final String sid, final String key) {
        Runnable oldR = pendingEnds.remove(sid);
        if (oldR != null) worker.removeCallbacks(oldR);
        Runnable r = new Runnable() {
            public void run() {
                pendingEnds.remove(sid);
                if (key.equals(sidToKey.get(sid))) {
                    Log.i("[实况] 卡片已销毁且 15s 无新数据，结束实况窗 key=" + key);
                    sidToKey.remove(sid);
                    end(key);
                }
            }
        };
        pendingEnds.put(sid, r);
        worker.postDelayed(r, 15000);
        Log.i("[实况] 卡片销毁，安排 15s 后结束实况窗 key=" + key);
    }

    private static void cancelPendingEnd(String sid) {
        Runnable r = pendingEnds.remove(sid);
        if (r != null) {
            worker.removeCallbacks(r);
            Log.i("[实况] 有新数据，取消待执行的结束 sid=" + sid);
        }
    }

    private static String dumpArgs(Object[] args) {
        StringBuilder sb = new StringBuilder();
        if (args == null) return sb.toString();
        for (Object a : args) {
            if (a == null) { sb.append(" null"); continue; }
            String cn = a.getClass().getSimpleName();
            try {
                if (a instanceof JSONObject) {
                    String js = a.toString();
                    sb.append(" json=").append(js.length() > 1500 ? js.substring(0, 1500) : js);
                } else if ("SeedlingCardOptions".equals(cn)) {
                    sb.append(" opts{pkg=").append(XposedHelpers.callMethod(a, "getDataSourcePkgName"))
                            .append(", pageId=").append(XposedHelpers.callMethod(a, "getPageId"))
                            .append(", remindType=").append(XposedHelpers.callMethod(a, "getRemindType"))
                            .append(", grade=").append(XposedHelpers.callMethod(a, "getGrade")).append("}");
                } else if ("SeedlingCard".equals(cn)) {
                    sb.append(" card{serviceId=").append(XposedHelpers.callMethod(a, "getServiceId"))
                            .append(", instance=").append(XposedHelpers.callMethod(a, "getServiceInstanceId"))
                            .append(", widget=").append(XposedHelpers.callMethod(a, "getWidgetCode")).append("}");
                } else {
                    String v = String.valueOf(a);
                    sb.append(" ").append(cn).append("=").append(v.length() > 100 ? v.substring(0, 100) : v);
                }
            } catch (Throwable e) {
                sb.append(" ").append(cn).append("(dump err ").append(e).append(")");
            }
        }
        return sb.toString();
    }

    private static void onList(List<StatusBarNotification> snbs, Set<String> keys) {
        try {
            Set<String> known = new HashSet<String>(active.keySet());
            known.addAll(pending.keySet());
            for (String k : known) {
                if (k != null && k.startsWith("bcbx:")) continue;
                if (!keys.contains(k)) end(k);
            }
            for (StatusBarNotification sbn : snbs) {
                capture(sbn, true);
            }
        } catch (Throwable t) {
            Log.i("[实况] onList 异常: " + t);
        }
    }

    private static boolean appCanBePromoted(StatusBarNotification sbn) {
        try {
            Object svc = XposedHelpers.callStaticMethod(NotificationManager.class, "getService");
            return Boolean.TRUE.equals(XposedHelpers.callMethod(svc, "appCanBePromoted",
                    sbn.getPackageName(), Integer.valueOf(sbn.getUid())));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void capture(StatusBarNotification sbn, boolean z) {
        try {
            String key = sbn.getKey();
            if (!(z && appCanBePromoted(sbn))) {
                if (dropLog < 60) {
                    dropLog++;
                    Log.i("[实况] 跳过（未提升/不可提升） pkg=" + sbn.getPackageName() + " z=" + z
                            + " key=" + key);
                }
                end(key);
                return;
            }
            Notification n = sbn.getNotification();
            if (n == null || (n.flags & 512) != 0) {
                end(key);
                return;
            }
            String title = str(n.extras, "android.title");
            String text = str(n.extras, "android.text");
            if (text.isEmpty()) text = str(n.extras, "android.bigText");
            if (text.isEmpty()) text = str(n.extras, "android.subText");
            if (title.isEmpty()) {
                try {
                    title = String.valueOf(ctx.getPackageManager().getApplicationLabel(
                            ctx.getPackageManager().getApplicationInfo(sbn.getPackageName(), 0)));
                } catch (Throwable ignored) {
                }
            }
            if (text.isEmpty()) {
                if (dropLog < 60) {
                    dropLog++;
                    Log.i("[实况] 跳过（无正文） key=" + key + " title=" + title);
                }
                return;
            }
            int progress = -1;
            if (n.extras != null && !n.extras.getBoolean("android.progressIndeterminate", false)) {
                int max = n.extras.getInt("android.progressMax", 0);
                int cur = n.extras.getInt("android.progress", -1);
                if (max > 0 && cur >= 0 && cur <= max) {
                    progress = (int) (((long) cur * 100L) / max);
                }
            }
            JSONObject old = active.get(key);
            if (old != null && title.equals(old.optString("title")) && text.equals(old.optString("text"))
                    && progress == old.optInt("progress", -1)) {
                return;
            }
            int identity = MoonPayload.identity(key);
            JSONObject ev = new JSONObject()
                    .put("key", key)
                    .put("nativeId", identity)
                    .put("package", sbn.getPackageName())
                    .put("title", title)
                    .put("text", text)
                    .put("progress", progress)
                    .put("operation", old != null ? 1 : 0)
                    .put("atMs", System.currentTimeMillis());
            pending.put(key, ev);
            Log.i("[实况] 捕获 pkg=" + sbn.getPackageName() + " op=" + ev.optInt("operation")
                    + " progress=" + progress + " title=" + title + " text=" + text);
            flush();
        } catch (Throwable t) {
            Log.i("[实况] capture 异常: " + t);
        }
    }

    private static void end(String key) {
        JSONObject ev = active.get(key);
        if (ev == null) ev = pending.get(key);
        if (ev == null) return;
        try {
            pending.put(key, new JSONObject(ev.toString()).put("operation", 2).put("atMs", System.currentTimeMillis()));
            Log.i("[实况] 结束 key=" + key);
            flush();
        } catch (Throwable ignored) {
        }
    }

    private static void flush() {
        Iterator<Map.Entry<String, JSONObject>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, JSONObject> en = it.next();
            JSONObject ev = en.getValue();
            if (System.currentTimeMillis() - ev.optLong("atMs") > 120000) {
                it.remove();
                continue;
            }
            String json;
            try {
                json = MoonPayload.nativeJson(ev, ev.optInt("operation")).toString();
            } catch (Throwable t) {
                Log.i("[实况] 组包失败: " + t);
                it.remove();
                continue;
            }
            boolean sent = false;
            try {
                Intent i = new Intent(Constants.ACTION_MOON_EVENT);
                i.setPackage(Constants.PKG_HEALTH);
                i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                i.putExtra("json", json);
                i.putExtra(Constants.MOON_TOKEN_KEY, Constants.MOON_TOKEN);
                ctx.sendBroadcast(i);
                sent = true;
            } catch (Throwable t) {
                Log.i("[实况] 广播失败: " + t);
            }
            if (sent) {
                if (ev.optInt("operation") == 2) {
                    active.remove(en.getKey());
                } else {
                    active.put(en.getKey(), ev);
                }
                it.remove();
                Log.i("[实况] 已发送事件 key=" + en.getKey() + " op=" + ev.optInt("operation"));
            }
        }
    }

    private static String str(Bundle b, String key) {
        if (b == null) return "";
        CharSequence cs = b.getCharSequence(key);
        return cs == null ? "" : cs.toString().trim();
    }
}
