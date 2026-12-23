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
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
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
    private static volatile boolean installed = false;
    private static volatile int activeCount = 0;
    private static volatile int pendingCount = 0;
    private static volatile long lastEventAt = 0L;
    private static volatile int lastEventOp = -1;
    private static volatile String lastEventTitle = "";
    private static volatile String lastEventText = "";
    private static final Object DEBUG_LOCK = new Object();
    private static final int DEBUG_MAX = 50;
    private static final int DEBUG_RAW_MAX = 6000;
    private static JSONArray debugRecords = new JSONArray();
    private static File debugFile;
    private static long debugSeq = 0;
    private static boolean debugDirty = false;
    private static boolean debugPersistScheduled = false;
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
                    StatusCenter.register(ctx, "systemui");
                }
            }
        });
    }

    private static void install(ClassLoader cl) {
        try {
            HandlerThread ht = new HandlerThread("bcbx-livewindow");
            ht.start();
            worker = new Handler(ht.getLooper());
            installed = true;
            initDebugStore(ctx);
            ConfigCenter.addListener(new Runnable() {
                public void run() {
                    final Handler w = worker;
                    if (w != null) {
                        w.post(new Runnable() {
                            public void run() { reconcileConfig(); }
                        });
                    }
                }
            });
            Class<?> repo = XposedHelpers.findClassIfExists(
                    "com.oplus.systemui.statusbar.notification.livealert.data.repository.OplusLiveAlertNotificationsRepository", cl);
            if (repo == null) {
                Log.i("[实况] 未找到 LiveAlert Repository，跳过");
                // 通知通道与 Seedling 通道相互独立；Repository 改名不应连带关闭插件通道。
                hookSeedlingCl(cl);
                hookSeedlingPluginManager(cl);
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
                                if (p.hasThrowable()) return;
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
                        if (p.hasThrowable()) return;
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
                        if (p.hasThrowable()) return;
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
                                    final Object cardObj = p.thisObject;
                                    final Object uiObj = p.args[0];
                                    // 所有实况窗状态（active/pending/sidToKey/pendingEnds）只在 worker 线程读写。
                                    // 插件回调线程不能直接进 onCardUiData，否则会与 flush()/onList() 竞争。
                                    if (worker != null) {
                                        worker.post(new Runnable() {
                                            public void run() {
                                                onCardUiData(cardObj, uiObj);
                                            }
                                        });
                                    }
                                }
                            } catch (Throwable t) {
                                Log.i("[实况] UIData 处理异常: " + t);
                            }
                        }
                    };
                    XposedBridge.hookAllMethods(cCard, "h", uiCb);
                    XposedBridge.hookAllMethods(cCard, "e", uiCb);
                    // 生命周期：卡片销毁/释放后延时 3s 结束对应实况窗（有新数据会取消）
                    XC_MethodHook lifeCb = new XC_MethodHook() {
                        protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                            try {
                                final String mn = p.method.getName();
                                if ("onHide".equals(mn)) return; // 仅诊断用，不联动
                                final Object cardObj = p.thisObject;
                                if (worker == null) return;
                                worker.post(new Runnable() {
                                    public void run() {
                                        handleCardLifecycle(mn, cardObj);
                                    }
                                });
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

    /** 在 worker 线程处理插件卡片生命周期，避免跨线程操作 sidToKey / pendingEnds。 */
    private static void handleCardLifecycle(String mn, Object cardObj) {
        try {
            String sid = "";
            try {
                sid = String.valueOf(XposedHelpers.callMethod(cardObj, "getServiceId"));
            } catch (Throwable ignored) {
            }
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

    /**
     * 高德文案提取，兼容多个高德卡片版本：
     * - 驾车：distanceWithUnit + operation + where；
     * - 骑行/步行导航：primaryInfo（如“59米后左转”/“8米后通过阶梯”）；
     * - 公交/地铁导航：行程提醒卡、步行到站卡等使用 titleInLock / capsuleLeftText+capsuleRightText / cardPrimaryInfo。
     */
    private static String amapText(JSONObject ui) {
        String dist = clean(ui.optString("distanceWithUnit", ""));
        String opText = clean(ui.optString("operation", ""));
        String where = clean(ui.optString("where", ""));
        if (!dist.isEmpty() || !opText.isEmpty() || !where.isEmpty()) {
            boolean showWhere = ui.optBoolean("isShowWhere", true);
            StringBuilder tb = new StringBuilder();
            if (!dist.isEmpty()) tb.append(dist);
            // isShowWhere 只控制地点；转向动作（进入/左转/右转）无论是否显示地点都必须保留。
            if (!opText.isEmpty()) {
                if (tb.length() > 0) tb.append(' ');
                tb.append(opText);
            }
            if (showWhere && !where.isEmpty()) {
                if (tb.length() > 0) tb.append(' ');
                tb.append(where);
            }
            return tb.toString().trim();
        }
        String primary = clean(ui.optString("primaryInfo", ""));
        if (!primary.isEmpty()) return primary;
        String titleLock = clean(ui.optString("titleInLock", ""));
        if (!titleLock.isEmpty()) return titleLock;
        String capsuleLeft = clean(ui.optString("capsuleLeftText", ""));
        String capsuleRight = clean(ui.optString("capsuleRightText", ""));
        if (!capsuleLeft.isEmpty()) return (capsuleLeft + capsuleRight).trim();
        String cardPrimary = clean(ui.optString("cardPrimaryInfo", ""));
        if (!cardPrimary.isEmpty()) return cardPrimary;
        String cardSecondary = clean(ui.optString("cardSecondaryInfo", ""));
        if (!cardSecondary.isEmpty()) return cardSecondary;
        String rightInfo = clean(ui.optString("rightInfo", ""));
        if (!rightInfo.isEmpty()) return rightInfo;
        return "";
    }

    /**
     * 支付宝里哈啰单车小程序 Seedling 卡（10000806/10000810，sid=536879012）：
     * title=骑行中, desc=费用实时计价中, rideStart=骑行时长：, rideTime=约1分钟
     * → 合并为第一行状态：「骑行中 · 费用实时计价中 · 骑行时长约1分钟」。
     */
    private static String helloBikeText(JSONObject ui) {
        String title = clean(ui.optString("title", ""));
        String desc = clean(ui.optString("desc", ""));
        String rideDesc = clean(ui.optString("rideDesc", ""));
        String rideStart = clean(ui.optString("rideStart", ""));
        String rideTime = clean(ui.optString("rideTime", ""));
        StringBuilder sb = new StringBuilder();
        if (!title.isEmpty()) sb.append(title);
        if (!desc.isEmpty() && !desc.equals(title)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(desc);
        }
        if (!rideDesc.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(rideDesc);
        } else if (!rideTime.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(rideStart.isEmpty() ? "骑行时长：" : rideStart).append(rideTime);
        }
        return sb.toString().trim();
    }

    private static final String[] GENERIC_KEYS = {
            "subTitle", "subtitle", "content", "text", "desc", "description", "message", "msg",
            "status", "tips", "tip", "title", "mainTitle", "headline", "name", "where", "address",
            "poiName", "roadName", "timeText", "remainTimeText", "progressText",
            "shortTitle", "ticker", "brand", "shortContent", "notificationTitle"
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
        handleUiJson(js, pui, null, null);
    }

    /**
     * 调试注入：把一段伪造的高德 Seedling 原始 JSON 喂进与真实卡片完全相同的处理链路
     * （解析 → amapText → 开关门控 → pending → HealthSide → 华为 → 手环）。
     * 只允许 UI 进程经 StatusCenter 的 UID 校验通道调用；不触碰高德 App。
     */
    static void injectDebugSeedling(final String js, final boolean endOnly, final String debugId, final String debugNonce) {
        final Handler w = worker;
        if (w == null) {
            Log.i("[实况] 调试注入失败：worker 未就绪");
            return;
        }
        w.post(new Runnable() {
            public void run() {
                try {
                    Log.i("[实况] 调试注入 Seedling endOnly=" + endOnly + " len=" + (js == null ? 0 : js.length()));
                    JSONObject root = new JSONObject(js == null || js.length() == 0 ? "{}" : js);
                    JSONObject opt = root.optJSONObject("options");
                    String srcPkg = opt == null ? "" : opt.optString("dataSourcePkgName", "");
                    if (endOnly) {
                        String ckey = root.optString("card_unique_key", "");
                        String sid = sidOf(ckey);
                        if (sid.isEmpty()) sid = "h" + Integer.toHexString(ckey.hashCode());
                        String key = (srcPkg != null && srcPkg.length() > 0 && !"com.autonavi.minimap".equals(srcPkg))
                                ? ("bcbx:seed:" + srcPkg + ":" + sid) : ("bcbx:amap:" + sid);
                        cancelPendingEnd(sid);
                        sidToKey.remove(sid);
                        end(key, debugId, debugNonce);
                        recordDebug("seedling", srcPkg, key, "", "", -1, 2, js, "ended", "调试注入结束");
                    } else {
                        handleUiJson(js, null, debugId, debugNonce);
                    }
                } catch (Throwable t) {
                    Log.i("[实况] 调试注入异常: " + t);
                }
            }
        });
    }

    /** onCardUiData 取到的字节与调试注入的原始 JSON 共用的处理函数（务必在 worker 线程调用）。 */
    private static void handleUiJson(String js, Object pui, String debugId, String debugNonce) {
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
        // 调试注入可选元数据：让模拟卡也能使用华为实况窗进度可视化模板（如高德打车 TAXI）。
        JSONObject dbgMeta = root.optJSONObject("__bcbxDebug");
        int dbgProgress = dbgMeta == null ? -1 : dbgMeta.optInt("progress", -1);
        String dbgEvent = dbgMeta == null ? "" : dbgMeta.optString("event", "");
        int dbgLiveType = dbgMeta == null ? 0 : dbgMeta.optInt("liveType", 0);
        String ckey = root.optString("card_unique_key", "");
        String sid = sidOf(ckey);
        if (sid.isEmpty()) {
            // 不能把所有无 sid 的卡片都映射到同一个 "x"，否则不同 App 会互相结束实况窗。
            if (ckey.isEmpty()) {
                recordDebug("seedling", srcPkg, "", "", "", -1, 0, js, "skipped", "缺少 card_unique_key");
                return;
            }
            sid = "h" + Integer.toHexString(ckey.hashCode());
        }

        boolean isAmap = "com.autonavi.minimap".equals(srcPkg);
        boolean isAlipay = "com.eg.android.AlipayGphone".equals(srcPkg);
        // 支付宝内的哈啰单车小程序 Seedling 卡（ui 带 rideTime/rideDesc/rideStart）。
        boolean isHelloBike = isAlipay && (ui.has("rideTime") || ui.has("rideDesc") || ui.has("rideStart"));
        String key = isAmap ? ("bcbx:amap:" + sid) : ("bcbx:seed:" + srcPkg + ":" + sid);
        String routeText;
        if (isAmap) {
            routeText = amapText(ui);
            if (routeText == null || routeText.trim().isEmpty()) {
                // 高德打车等新卡片可能使用现有优先级之外的字段：兜底走通用文案提取，尽量把可读文字带给手环。
                String fallback = genericText(ui, pui);
                if (fallback != null && !fallback.trim().isEmpty()) {
                    routeText = fallback;
                    Log.i("[实况] 高德卡片走通用兜底文案 pkg=" + srcPkg + " title=" + routeText);
                }
            }
        } else if (isHelloBike) {
            routeText = helloBikeText(ui);
            if (routeText == null || routeText.trim().isEmpty()) {
                routeText = genericText(ui, pui);
            }
        } else {
            routeText = genericText(ui, pui);
        }
        // 高德/哈啰单车统一交换版式：第一行 title=状态文案，第二行 text=固定应用名。
        String title = (isAmap || isHelloBike) ? (routeText == null ? "" : routeText.trim()) : appLabel(srcPkg);
        String text = isAmap ? "高德导航" : (isHelloBike ? "哈啰单车" : routeText);
        boolean masterOn = ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE);
        boolean sourceOn = isAmap ? ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_AMAP)
                : ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_GENERIC);
        if (!masterOn || !sourceOn) {
            recordDebug("seedling", srcPkg, key, title, text, -1, 0, js, "skipped",
                    !masterOn ? "实况窗总开关关闭" : (isAmap ? "高德导航开关关闭" : "通用实况窗开关关闭"));
            return;
        }
        if (!isAmap && !isHelloBike && !GENERIC_PKGS.contains(srcPkg)) {
            recordDebug("seedling", srcPkg, key, title, text, -1, 0, js, "skipped", "未适配应用");
            if (dbgUiLog < 20) {
                dbgUiLog++;
                String raw = ui.toString();
                Log.i("[实况] 跳过未适配应用 pkg=" + srcPkg + " key=" + ckey
                        + " ui=" + (raw.length() > 200 ? raw.substring(0, 200) : raw));
            }
            return;
        }
        if (routeText == null || routeText.trim().isEmpty()) {
            recordDebug("seedling", srcPkg, key, title, text == null ? "" : text, -1, 0, js, "skipped", "无可用文案");
            if (dbgUiLog < 15) {
                dbgUiLog++;
                String raw = ui.toString();
                Log.i("[实况] 未识别卡片 pkg=" + srcPkg + " key=" + ckey
                        + " ui=" + (raw.length() > 300 ? raw.substring(0, 300) : raw));
            }
            return;
        }
        routeText = routeText.trim();
        if (isAmap) {
            title = routeText;
            text = "高德导航";
        } else if (isHelloBike) {
            title = routeText;
            text = "哈啰单车";
        } else {
            text = routeText;
        }
        try {
            // 同一 sid 有新数据：取消待执行的结束
            cancelPendingEnd(sid);
            JSONObject old = active.get(key);
            if ((debugId == null || debugId.length() == 0) && old != null
                    && text.equals(old.optString("text")) && title.equals(old.optString("title"))) {
                recordDebug("seedling", srcPkg, key, title, text, -1, 1, js, "unchanged", "内容未变化");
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
                    .put("progress", dbgProgress)
                    .put("operation", exists ? 1 : 0)
                    .put("atMs", System.currentTimeMillis());
            if (dbgEvent != null && dbgEvent.length() > 0) ev.put("event", dbgEvent);
            if (dbgLiveType > 0) ev.put("liveType", dbgLiveType);
            if (debugId != null && debugId.length() > 0) {
                ev.put("debugId", debugId);
                if (debugNonce != null) ev.put("debugNonce", debugNonce);
            }
            recordDebug("seedling", srcPkg, key, title, text, dbgProgress, exists ? 1 : 0, js, "forwarded", "");
            pending.put(key, ev);
            pendingCount = pending.size();
            Log.i("[实况] " + (isAmap ? "高德导航" : (isHelloBike ? "哈啰单车" : "流体云")) + " " + (exists ? "更新" : "新建")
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
                    Log.i("[实况] 卡片已销毁且 3s 无新数据，结束实况窗 key=" + key);
                    sidToKey.remove(sid);
                    end(key);
                }
            }
        };
        pendingEnds.put(sid, r);
        worker.postDelayed(r, 3000);
        Log.i("[实况] 卡片销毁，安排 3s 后结束实况窗 key=" + key);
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
                recordLiveDebug(sbn, z, "skipped", "未提升/不可提升", 0);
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
                recordLiveDebug(sbn, z, "skipped", n == null ? "通知为空" : "FLAG_ONLY_ALERT_ONCE", 0);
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
                recordLiveDebug(sbn, z, "skipped", "无正文", 0);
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
            if (!ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE)) {
                recordLiveDebug(sbn, z, "skipped", "实况窗总开关关闭", 0);
                return;
            }
            deliverLiveAlert(key, sbn.getPackageName(), title, text, progress, null, null, sbn, z);
        } catch (Throwable t) {
            Log.i("[实况] capture 异常: " + t);
        }
    }

    /** LiveAlert（OPPO 通知型流体云）统一入队：真实通知与调试仿真共用。 */
    private static void deliverLiveAlert(String key, String pkg, String title, String text, int progress,
                                         String debugId, String debugNonce, StatusBarNotification sbn, boolean promoted) {
        try {
            boolean isDebug = debugId != null && debugId.length() > 0;
            JSONObject old = active.get(key);
            if (!isDebug && old != null && title.equals(old.optString("title")) && text.equals(old.optString("text"))
                    && progress == old.optInt("progress", -1)) {
                if (sbn != null) recordLiveDebug(sbn, promoted, "unchanged", "内容未变化", old != null ? 1 : 0);
                return;
            }
            JSONObject ev = new JSONObject()
                    .put("key", key)
                    .put("nativeId", MoonPayload.identity(key))
                    .put("package", pkg)
                    .put("title", title)
                    .put("text", text)
                    .put("progress", progress)
                    .put("operation", old != null ? 1 : 0)
                    .put("atMs", System.currentTimeMillis());
            if (isDebug) {
                ev.put("debugId", debugId);
                if (debugNonce != null) ev.put("debugNonce", debugNonce);
            }
            if (sbn != null) recordLiveDebug(sbn, promoted, "forwarded", "", old != null ? 1 : 0);
            else recordDebug("livealert", pkg, key, title, text, progress, old != null ? 1 : 0,
                    "", "forwarded", "");
            pending.put(key, ev);
            pendingCount = pending.size();
            if (sbn != null) {
                Log.i("[实况] 捕获 pkg=" + pkg + " op=" + ev.optInt("operation")
                        + " progress=" + progress + " title=" + title + " text=" + text);
            } else {
                Log.i("[实况] 调试 LiveAlert pkg=" + pkg + " op=" + ev.optInt("operation")
                        + " progress=" + progress + " title=" + title + " text=" + text);
            }
            flush();
        } catch (Throwable t) {
            Log.i("[实况] LiveAlert 处理异常: " + t);
        }
    }

    /** 调试注入：伪造一条 LiveAlert 事件（endOnly=true 时结束该 key 的活动卡片）。 */
    static void injectDebugLiveAlert(final String js, final boolean endOnly, final String debugId, final String debugNonce) {
        final Handler w = worker;
        if (w == null) {
            Log.i("[实况] 调试注入 LiveAlert 失败：worker 未就绪");
            return;
        }
        w.post(new Runnable() {
            public void run() {
                try {
                    Log.i("[实况] 调试注入 LiveAlert endOnly=" + endOnly + " len=" + (js == null ? 0 : js.length()));
                    JSONObject root = new JSONObject(js == null || js.length() == 0 ? "{}" : js);
                    String pkg = root.optString("pkg", "");
                    String key = root.optString("key", "");
                    if (key.isEmpty()) key = "bcbx:livealert:debug:" + pkg;
                    if (endOnly) {
                        end(key, debugId, debugNonce);
                        recordDebug("livealert", pkg, key, "", "", -1, 2, js, "ended", "调试注入结束");
                        return;
                    }
                    String title = root.optString("title", "");
                    String text = root.optString("text", "");
                    int progress = root.optInt("progress", -1);
                    if (!ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE)) {
                        recordDebug("livealert", pkg, key, title, text, progress, 0, js, "skipped", "实况窗总开关关闭");
                        return;
                    }
                    if (text == null || text.isEmpty()) {
                        recordDebug("livealert", pkg, key, title, text, progress, 0, js, "skipped", "无正文");
                        return;
                    }
                    deliverLiveAlert(key, pkg, title, text, progress, debugId, debugNonce, null, true);
                } catch (Throwable t) {
                    Log.i("[实况] 调试注入 LiveAlert 异常: " + t);
                }
            }
        });
    }

    private static void recordLiveDebug(StatusBarNotification sbn, boolean promoted, String status, String reason, int op) {
        try {
            Notification n = sbn.getNotification();
            String title = "";
            String text = "";
            int progress = -1;
            if (n != null) {
                if (n.extras != null) {
                    title = str(n.extras, "android.title");
                    text = str(n.extras, "android.text");
                    if (text.isEmpty()) text = str(n.extras, "android.bigText");
                    if (text.isEmpty()) text = str(n.extras, "android.subText");
                    if (!n.extras.getBoolean("android.progressIndeterminate", false)) {
                        int max = n.extras.getInt("android.progressMax", 0);
                        int cur = n.extras.getInt("android.progress", -1);
                        if (max > 0 && cur >= 0 && cur <= max) progress = (int) (((long) cur * 100L) / max);
                    }
                }
            }
            JSONObject raw = new JSONObject();
            raw.put("channel", "livealert");
            raw.put("package", sbn.getPackageName());
            raw.put("key", sbn.getKey());
            raw.put("promoted", promoted);
            raw.put("flags", n == null ? -1 : n.flags);
            raw.put("title", title);
            raw.put("text", text);
            raw.put("progress", progress);
            recordDebug("livealert", sbn.getPackageName(), sbn.getKey(), title, text, progress, op,
                    raw.toString(), status, reason);
        } catch (Throwable ignored) {
        }
    }

    private static void end(String key) {
        end(key, null, null);
    }

    private static void end(String key, String debugId, String debugNonce) {
        JSONObject ev = active.get(key);
        if (ev == null) ev = pending.get(key);
        if (ev == null) return;
        try {
            JSONObject out = new JSONObject(ev.toString()).put("operation", 2).put("atMs", System.currentTimeMillis());
            if (debugId != null && debugId.length() > 0) {
                out.put("debugId", debugId);
                if (debugNonce != null) out.put("debugNonce", debugNonce);
            } else {
                // 普通生命周期结束不带调试回执，避免重复回执到旧的调试条目。
                out.remove("debugId");
                out.remove("debugNonce");
            }
            pending.put(key, out);
            pendingCount = pending.size();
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
                if (ev.has("debugId")) {
                    i.putExtra("debug_id", ev.optString("debugId"));
                    i.putExtra("debug_nonce", ev.optString("debugNonce"));
                }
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
                activeCount = active.size();
                pendingCount = pending.size();
                lastEventAt = System.currentTimeMillis();
                lastEventOp = ev.optInt("operation");
                lastEventTitle = ev.optString("title");
                lastEventText = ev.optString("text");
                Log.i("[实况] 已发送事件 key=" + en.getKey() + " op=" + ev.optInt("operation"));
            }
        }
    }

    private static String str(Bundle b, String key) {
        if (b == null) return "";
        CharSequence cs = b.getCharSequence(key);
        return cs == null ? "" : cs.toString().trim();
    }

    static void fillStatus(org.json.JSONObject o) {
        try {
            o.put("installed", installed);
            o.put("enabled", ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE));
            o.put("amapEnabled", ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_AMAP));
            o.put("genericEnabled", ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_GENERIC));
            o.put("activeCount", activeCount);
            o.put("pendingCount", pendingCount);
            o.put("lastEventAt", lastEventAt);
            o.put("lastEventOp", lastEventOp);
            o.put("lastEventTitle", lastEventTitle);
            o.put("lastEventText", lastEventText);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isBlockedKey(String key) {
        if (!ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE)) return true;
        if (key != null && key.startsWith("bcbx:amap:")) {
            return !ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_AMAP);
        }
        if (key != null && key.startsWith("bcbx:seed:")) {
            return !ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE_GENERIC);
        }
        return false;
    }

    /** 配置变化后在 worker 线程收尾：丢弃被关闭来源的待发事件，并给已显示卡片发 op=2。 */
    private static void reconcileConfig() {
        try {
            for (Iterator<Map.Entry<String, JSONObject>> it = pending.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, JSONObject> en = it.next();
                if (en.getValue().optInt("operation", 0) != 2 && isBlockedKey(en.getKey())) {
                    it.remove();
                    Log.i("[实况] 配置关闭，丢弃待发事件 key=" + en.getKey());
                }
            }
            for (String key : new ArrayList<String>(active.keySet())) {
                if (!isBlockedKey(key)) continue;
                JSONObject ev = active.get(key);
                if (ev == null) continue;
                pending.put(key, new JSONObject(ev.toString())
                        .put("operation", 2).put("atMs", System.currentTimeMillis()));
                Log.i("[实况] 配置关闭，结束活动卡片 key=" + key);
            }
            for (Iterator<Map.Entry<String, String>> it = sidToKey.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, String> en = it.next();
                if (!isBlockedKey(en.getValue())) continue;
                Runnable r = pendingEnds.remove(en.getKey());
                if (r != null && worker != null) worker.removeCallbacks(r);
                it.remove();
            }
            pendingCount = pending.size();
            flush();
        } catch (Throwable t) {
            Log.i("[实况] reconcileConfig 异常: " + t);
        }
    }

    private static final Runnable DEBUG_PERSIST = new Runnable() {
        public void run() {
            synchronized (DEBUG_LOCK) {
                debugPersistScheduled = false;
                if (debugDirty) persistDebugLocked();
            }
        }
    };

    private static void initDebugStore(Context c) {
        synchronized (DEBUG_LOCK) {
            try {
                if (debugFile == null) debugFile = new File(c.getFilesDir(), "bcbx_live_debug.json");
                if (debugFile.exists() && debugFile.length() > 0) {
                    String s = new String(Files.readAllBytes(debugFile.toPath()), StandardCharsets.UTF_8);
                    JSONArray arr = new JSONArray(s);
                    debugRecords = arr;
                    while (debugRecords.length() > DEBUG_MAX) debugRecords.remove(0);
                }
            } catch (Throwable t) {
                Log.i("[实况] 读取调试记录失败: " + t);
                debugRecords = new JSONArray();
            }
        }
    }

    private static void recordDebug(String channel, String pkg, String key, String title, String text,
                                    int progress, int op, String raw, String status, String reason) {
        try {
            if (debugFile == null && ctx != null) initDebugStore(ctx);
            if (raw != null && raw.length() > DEBUG_RAW_MAX) {
                raw = raw.substring(0, DEBUG_RAW_MAX) + "…(truncated)";
            }
            long now = System.currentTimeMillis();
            JSONObject r = new JSONObject();
            r.put("id", now + "-" + (++debugSeq));
            r.put("time", now);
            r.put("channel", channel == null ? "" : channel);
            r.put("pkg", pkg == null ? "" : pkg);
            r.put("key", key == null ? "" : key);
            r.put("title", title == null ? "" : title);
            r.put("text", text == null ? "" : text);
            r.put("progress", progress);
            r.put("op", op);
            r.put("raw", raw == null ? "" : raw);
            r.put("status", status == null ? "" : status);
            r.put("reason", reason == null ? "" : reason);
            synchronized (DEBUG_LOCK) {
                debugRecords.put(r);
                while (debugRecords.length() > DEBUG_MAX) debugRecords.remove(0);
                debugDirty = true;
                if (!debugPersistScheduled && worker != null) {
                    debugPersistScheduled = true;
                    worker.postDelayed(DEBUG_PERSIST, 1500L);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void persistDebugLocked() {
        try {
            if (debugFile == null) return;
            byte[] data = debugRecords.toString().getBytes(StandardCharsets.UTF_8);
            File tmp = new File(debugFile.getParentFile(), debugFile.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
            }
            if (!tmp.renameTo(debugFile)) {
                Files.write(debugFile.toPath(), data);
                tmp.delete();
            }
            debugDirty = false;
        } catch (Throwable t) {
            Log.i("[实况] 保存调试记录失败: " + t);
        }
    }

    static JSONArray debugRecordsSnapshot() {
        synchronized (DEBUG_LOCK) {
            try {
                return new JSONArray(debugRecords.toString());
            } catch (Throwable t) {
                return new JSONArray();
            }
        }
    }

    static void clearDebugRecords() {
        synchronized (DEBUG_LOCK) {
            debugRecords = new JSONArray();
            debugDirty = true;
            persistDebugLocked();
        }
    }
}
