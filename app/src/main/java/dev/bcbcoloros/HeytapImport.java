package dev.bcbcoloros;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v0.6 OPPO 健康侧导入器（运行在 com.heytap.health 默认主进程）：
 * 从中转队列取华为手环健康点，调用 OPPO 健康进程内 API 写入。
 * 参考 Watch-bridge 的已验证链路：
 *   SportHealthDataAPI.getInstance().insertSportHealthData(DataInsertOption{table, datas})
 */
final class HeytapImport {

    private static volatile Context ctx;
    private static ClassLoader cl;
    private static final AtomicBoolean DONE = new AtomicBoolean(false);

    // ---- 反射解析结果 ----
    private static Object api;
    private static Class<?> cInsertOption;
    private static Class<?> cHeartRate, cSpo2, cStress;
    private static Class<?> cSportDataStat, cSportDataDetail;
    private static Class<?> cSleep, cSleepDataStat;
    private static Class<?> cPhysStatus, cPhysStat;
    private static Class<?> cDeleteOption;
    private static Class<?> cObserver;

    private static volatile String ssoid;
    private static String deviceId = Constants.BAND_MAC_DEFAULT;

    private static final LinkedBlockingQueue<String> Q = new LinkedBlockingQueue<String>();
    private static Handler main;
    private static final Uri Q_PENDING = Uri.parse("content://" + Constants.QUEUE_AUTHORITY + "/pending");
    private static final Uri Q_BUMP = Uri.parse("content://" + Constants.QUEUE_AUTHORITY + "/bump");
    private static final Uri Q_DEL = Uri.parse("content://" + Constants.QUEUE_AUTHORITY + "/del");
    private static final Uri BASE_URI = Uri.parse("content://" + Constants.QUEUE_AUTHORITY);

    private static final String PREFS = "bcbx-health";
    private static final long SLEEP_GAP_MS = 30 * 60000L;

    private HeytapImport() {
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

    /** v0.9.4：在 com.heytap.health:SportDaemonService 进程里只安装“读时补齐 stress”hook（读表转换在该进程执行） */
    static void hookDaemon(final XC_LoadPackage.LoadPackageParam lp) {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                if (DONE.compareAndSet(false, true)) {
                    cl = lp.classLoader;
                    hookHrvReadEnrich();
                    Log.i("[卡] 守护进程读时补齐 hook 安装完成 proc=" + lp.processName);
                }
            }
        });
    }

    private static void install(ClassLoader l) {
        cl = l;
        main = new Handler(Looper.getMainLooper());
        resolve();
        hookSsoidObservers();
        deviceId = prefs().getString("dev", Constants.BAND_MAC_DEFAULT);
        qdbInit();
        fixCalPrefs();
        registerDiagReceiver();
        hookHrvReadEnrich();   // v0.9.3：原来的 hookHrvCard 方向不对（卡片"身心状态"本来就在），改为补齐 stress 字段
        startWorker();
        Log.i("[导] 安装完成 api=" + (api != null ? "OK" : "null")
                + " deviceUniqueId=" + deviceId);
        Q.offer("drain");
        Q.offer("diag");
    }

    /** v0.6.4 一次性迁移：修正 v0.6.3 把华为热量(cal)多乘 1000 导致的错误日累计 */
    private static void fixCalPrefs() {
        try {
            SharedPreferences sp = prefs();
            if (sp.getBoolean("cal_fixed_v064", false)) return;
            Map<String, ?> all = sp.getAll();
            SharedPreferences.Editor ed = sp.edit();
            int n = 0;
            for (Map.Entry<String, ?> en : all.entrySet()) {
                String k = en.getKey();
                if (!k.startsWith("day_")) continue;
                Object v = en.getValue();
                if (!(v instanceof String)) continue;
                String[] p = ((String) v).split(",");
                if (p.length < 3) continue;
                try {
                    long cal = Long.parseLong(p[2]);
                    if (cal > 50000000L) {
                        cal = cal / 1000L;
                        ed.putString(k, p[0] + "," + p[1] + "," + cal);
                        ed.remove("dayins_" + k.substring(4));
                        n++;
                    }
                } catch (Throwable ignored) {
                }
            }
            ed.putBoolean("cal_fixed_v064", true);
            ed.commit();
            if (n > 0) Log.i("[导] 修复历史热量累计 " + n + " 天");
        } catch (Throwable t) {
            Log.i("[导] fixCalPrefs 异常: " + t);
        }
    }

    // ---------------- 反射解析 ----------------

    private static void resolve() {
        try {
            api = XposedHelpers.callStaticMethod(
                    find("com.heytap.databaseengine.api.SportHealthDataAPI"), "getInstance");
        } catch (Throwable t) {
            Log.i("[导] SportHealthDataAPI.getInstance 失败: " + t);
        }
        cInsertOption = find("com.heytap.databaseengine.option.DataInsertOption");
        cHeartRate = find("com.heytap.databaseengine.model.HeartRate");
        cSpo2 = find("com.heytap.databaseengine.model.bloodoxygensaturation.BloodOxygenSaturation");
        cStress = find("com.heytap.databaseengine.model.stress.Stress");
        cSportDataStat = find("com.heytap.databaseengine.model.SportDataStat");
        cSportDataDetail = find("com.heytap.databaseengine.model.SportDataDetail");
        cSleep = find("com.heytap.databaseengine.model.Sleep");
        cSleepDataStat = find("com.heytap.databaseengine.model.SleepDataStat");
        cPhysStatus = find("com.heytap.databaseengine.model.physicalMental.PhysicalMentalStatus");
        cPhysStat = find("com.heytap.databaseengine.model.physicalMental.PhysicalMentalStat");
        cDeleteOption = find("com.heytap.databaseengine.option.DataDeleteOption");
        try {
            cObserver = Class.forName("io.reactivex.rxjava3.core.Observer", true, cl);
        } catch (Throwable t) {
            Log.i("[导] Observer 类加载失败: " + t);
        }
    }

    private static Class<?> find(String name) {
        try {
            return XposedHelpers.findClassIfExists(name, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---------------- ssoid ----------------

    private static void hookSsoidObservers() {
        try {
            Class<?> dro = find("com.heytap.databaseengine.option.DataReadOption");
            if (dro != null) {
                XposedHelpers.findAndHookMethod(dro, "setSsoid", String.class, new XC_MethodHook() {
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        Object a = p.args[0];
                        if (a instanceof String) noteSsoid((String) a);
                    }
                });
            }
        } catch (Throwable t) {
            Log.i("[导] setSsoid 观察 hook 失败: " + t);
        }
        try {
            Class<?> au = find("com.heytap.databaseengineservice.store.AccountUtil");
            if (au != null) {
                XposedBridge.hookAllMethods(au, "getSsoid", new XC_MethodHook() {
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        Object r = p.getResult();
                        if (r instanceof String) noteSsoid((String) r);
                    }
                });
            }
        } catch (Throwable t) {
            Log.i("[导] AccountUtil 观察 hook 失败: " + t);
        }
    }

    private static void noteSsoid(String s) {
        if (usable(s) && !s.equals(ssoid)) {
            ssoid = s;
            Log.i("[导] 观察到 ssoid（长度 " + s.length() + "）");
        }
    }

    private static String readSsoid() {
        // 1) 主进程账号管理器 com.heytap.health.account.impl.manager.o（静态单例字段 m）
        try {
            Class<?> c = find("com.heytap.health.account.impl.manager.o");
            if (c != null) {
                Object inst = c.getField("m").get(null);
                if (inst != null) {
                    Object v = XposedHelpers.callMethod(inst, "getSsoid");
                    if (v instanceof String && usable((String) v)) return (String) v;
                }
            }
        } catch (Throwable ignored) {
        }
        // 2) AccountUtil.INSTANCE.getSsoid()
        try {
            Class<?> c = find("com.heytap.databaseengineservice.store.AccountUtil");
            if (c != null) {
                Object inst = c.getField("INSTANCE").get(null);
                if (inst != null) {
                    Object v = XposedHelpers.callMethod(inst, "getSsoid");
                    if (v instanceof String && usable((String) v)) return (String) v;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean usable(String s) {
        return s != null && s.length() > 0 && s.length() <= 512
                && !"com.heytap.health".equals(s);
    }

    private static String ensureSsoid() {
        if (usable(ssoid)) return ssoid;
        String s = readSsoid();
        if (usable(s)) {
            ssoid = s;
            Log.i("[导] ssoid 已获取（长度 " + s.length() + "）");
        }
        return ssoid;
    }

    // ---------------- 队列读取（v0.6.3：队列存在 OPPO 健康进程自己的私库 bcbx_import.db） ----------------

    private static android.database.sqlite.SQLiteDatabase qdb;

    private static void qdbInit() {
        try {
            qdb = ctx.openOrCreateDatabase("bcbx_import.db", Context.MODE_PRIVATE, null);
            qdb.execSQL("CREATE TABLE IF NOT EXISTS queue("
                    + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "ts INTEGER,"
                    + "type INTEGER,"
                    + "payload TEXT,"
                    + "state INTEGER DEFAULT 0)");
        } catch (Throwable t) {
            Log.i("[导] qdb 初始化失败: " + t);
        }
    }

    /** 华为健康进程经广播送来的批次，由 registerDiagReceiver 的 HEALTH_RECORD 分支调用 */
    private static void ingestBatch(String batch) {
        if (batch == null || batch.length() == 0) return;
        try {
            org.json.JSONArray arr = new org.json.JSONArray(batch);
            if (qdb == null) qdbInit();
            if (qdb == null) return;
            int n = 0;
            qdb.beginTransaction();
            try {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    qdb.execSQL("INSERT INTO queue(ts,type,payload,state) VALUES(?,?,?,0)",
                            new Object[]{Long.valueOf(System.currentTimeMillis()),
                                    Integer.valueOf(o.optInt("t", 0)), o.toString()});
                    n++;
                }
                qdb.setTransactionSuccessful();
            } finally {
                qdb.endTransaction();
            }
            Log.i("[导] 收到批次 " + n + " 条（累计待处理 " + pendingCount() + "）");
        } catch (Throwable t) {
            Log.i("[导] ingestBatch 失败: " + t);
        }
    }

    private static int pendingCount() {
        Cursor c = null;
        try {
            if (qdb == null) return 0;
            c = qdb.rawQuery("SELECT count(*) FROM queue WHERE state<5", null);
            if (c.moveToFirst()) return c.getInt(0);
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) { }
        }
        return 0;
    }

    private static List<Row> queryPending() {
        List<Row> out = new ArrayList<Row>();
        Cursor c = null;
        try {
            if (qdb == null) qdbInit();
            if (qdb == null) return out;
            c = qdb.rawQuery("SELECT _id, ts, type, payload FROM queue WHERE state=0 ORDER BY _id LIMIT 400", null);
            int iId = c.getColumnIndex("_id");
            int iType = c.getColumnIndex("type");
            int iPayload = c.getColumnIndex("payload");
            while (c.moveToNext()) {
                try {
                    JSONObject o = new JSONObject(c.getString(iPayload));
                    Row r = new Row();
                    r.id = c.getLong(iId);
                    r.type = o.optInt("t", c.getInt(iType));
                    r.s = o.optLong("s", 0);
                    r.e = o.optLong("e", r.s);
                    r.v = o.optDouble("v", 0);
                    r.m = o.optString("m", null);
                    out.add(r);
                } catch (Throwable t) {
                    // 坏行直接删
                    try {
                        long id = c.getLong(iId);
                        del(one(id));
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            Log.i("[导] 读队列失败: " + t);
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) { }
        }
        return out;
    }

    private static void done(List<Long> ids) {
        mutate(null, ids);
    }

    private static void bump(List<Long> ids) {
        mutate("bump", ids);
    }

    private static void del(List<Long> ids) {
        mutate(null, ids);
    }

    private static List<Long> one(long id) {
        List<Long> l = new ArrayList<Long>(1);
        l.add(Long.valueOf(id));
        return l;
    }

    private static void mutate(String op, List<Long> ids) {
        if (ids.isEmpty()) return;
        try {
            if (qdb == null) qdbInit();
            if (qdb == null) return;
            StringBuilder in = new StringBuilder();
            Object[] args = new Object[ids.size()];
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) in.append(',');
                in.append('?');
                args[i] = ids.get(i);
            }
            if ("bump".equals(op)) {
                // 重试计数 +1；重试超过 5 次的直接丢弃
                qdb.execSQL("UPDATE queue SET state=state+1 WHERE _id IN (" + in + ")", args);
                qdb.execSQL("DELETE FROM queue WHERE state>=5");
            } else {
                qdb.execSQL("DELETE FROM queue WHERE _id IN (" + in + ")", args);
            }
        } catch (Throwable t) {
            Log.i("[导] mutate 失败: " + t);
        }
    }

    // ---------------- 主循环 ----------------

    private static void startWorker() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                for (;;) {
                    try {
                        String cmd = Q.poll(20, TimeUnit.SECONDS);
                        if (cmd == null) {
                            // v0.7 定期兜底：让没有 awake 段的睡眠夜/残留队列也能被处理
                            drain();
                        } else if ("drain".equals(cmd)) {
                            drain();
                        } else if ("purge_sleep".equals(cmd)) {
                            purgeSleep();
                        } else if ("diag".equals(cmd)) {
                            diag();
                        } else if ("hrvfix".equals(cmd)) {
                            hrvFix();
                        }
                    } catch (Throwable t2) {
                        Log.i("[导] worker 异常: " + t2);
                        try {
                            Thread.sleep(5000);
                        } catch (InterruptedException ignored) {
                        }
                    }
                }
            }
        }, "bcbx-import");
        t.setDaemon(true);
        t.start();
    }

    private static void drain() {
        try {
            if (api == null || cInsertOption == null) {
                Log.i("[导] API 未就绪，等待下次");
                return;
            }
            String ss = ensureSsoid();
            if (!usable(ss)) {
                Log.i("[导] 无有效 ssoid（请确认已登录），等待观察");
                return;
            }
            autoHrvFix(ss);
            List<Row> rows = queryPending();
            if (rows.isEmpty()) return;
            Log.i("[导] drain 开始，队列 " + rows.size() + " 行");
            List<Row> stepRows = new ArrayList<Row>();
            List<Row> sleepRows = new ArrayList<Row>();
            List<Row> direct = new ArrayList<Row>();
            for (Row r : rows) {
                int t = r.type;
                if (t == 2 || t == 3 || t == 4) stepRows.add(r);
                else if (t >= 22101 && t <= 22107) sleepRows.add(r);
                else direct.add(r);
            }
            handleDirect(direct, ss);
            handleSteps(stepRows, ss);
            handleSleep(sleepRows, ss);
            // v0.7 队列还有剩余则续排（历史回填会积压大量行）
            if (pendingCount() > 0) {
                Q.offer("drain");
            }
        } catch (Throwable t) {
            Log.i("[导] drain 异常: " + t);
        }
    }

    // ---------------- v0.7.1 清除本设备睡眠数据（供分桶修复后重来） ----------------

    private static void purgeSleep() {
        try {
            if (api == null || cDeleteOption == null) {
                Log.i("[导] purgeSleep: API 未就绪 deleteOption=" + (cDeleteOption != null));
                return;
            }
            String ss = ensureSsoid();
            if (!usable(ss)) return;
            long now = System.currentTimeMillis();
            purgeTable(Constants.T_SLEEP, ss, 0L, now + 86400000L);
            purgeTable(Constants.T_SLEEPSTAT, ss, 0L, now + 86400000L);
            SharedPreferences sp = prefs();
            Map<String, ?> all = sp.getAll();
            SharedPreferences.Editor ed = sp.edit();
            int n = 0;
            for (String k : all.keySet()) {
                if (k.startsWith("slpn_") || k.startsWith("slp_") || k.startsWith("slpstate_")) {
                    ed.remove(k);
                    n++;
                }
            }
            ed.commit();
            Log.i("[导] 睡眠数据已清除（本地缓冲 " + n + " 项）");
        } catch (Throwable t) {
            Log.i("[导] purgeSleep 异常: " + t);
        }
    }

    private static void purgeTable(int table, String ss, long start, long end) {
        try {
            Object opt = cDeleteOption.newInstance();
            XposedHelpers.callMethod(opt, "setDataTable", Integer.valueOf(table));
            XposedHelpers.callMethod(opt, "setSsoid", ss);
            XposedHelpers.callMethod(opt, "setDeviceUniqueId", deviceId);
            XposedHelpers.callMethod(opt, "setStartTime", Long.valueOf(start));
            XposedHelpers.callMethod(opt, "setEndTime", Long.valueOf(end));
            Object obs = XposedHelpers.callMethod(api, "deleteSportHealthData", opt);
            int code = awaitWrite(obs);
            Log.i("[导] 表" + table + " 删除完成 code=" + code);
        } catch (Throwable t) {
            Log.i("[导] purgeTable 失败 table=" + table + ": " + t);
        }
    }

    // ---------------- v0.9.3 身心状态（HRV）卡片：补齐 stress 字段 ----------------

    /**
     * 首页“身心状态”卡片就是 DataType.HRV（标题串 health_hrv_title=身心状态），卡片本来就在列表里；
     * 之前不显示数据的原因是：1074 的读取 SQL 带 stress_state > 0 过滤，而导入时 1073 只写了
     * value(RMSSD)、stress/stressState 都是 0，1074 也只写了 avgHrv/minHrv/maxHrv。
     * 阈值与 OPPO 数据库引擎 StatPhysicalMental 保持一致：
     *   状态值 score = clamp(round(RMSSD ms), 1, 100)
     *   等级 state：1..24→1(适当放松)  25..49→2(状态正常)  50..74→3(状态不错)  75..100→4(状态优秀)
     */
    private static int hrvScore(double hrv) {
        int s = (int) Math.round(hrv);
        if (s < 1) s = 1;
        if (s > 100) s = 100;
        return s;
    }

    private static int hrvState(int score) {
        if (score < 25) return 1;
        if (score < 50) return 2;
        if (score < 75) return 3;
        return 4;
    }

    /**
     * 读时兜底：OPPO 健康把 DB 行转成模型时（PhysicalMentalStore.d / PhysicalMentalStatStore.d），
     * 老数据的 stress/stressState/avgStress 为 0，这里现场按 HRV 值补齐，保证首页卡片、历史曲线立即可用。
     */
    private static volatile int DBG_STATUS_LOG = 0;
    private static volatile int DBG_STAT_LOG = 0;

    private static void hookHrvReadEnrich() {
        int hooked = 0;
        try {
            final Class<?> cStatus = find("com.heytap.databaseengineservice.store.business.physicalmental.PhysicalMentalStore");
            if (cStatus != null) {
                XposedBridge.hookAllMethods(cStatus, "d", new XC_MethodHook() {
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        try {
                            Object res = p.getResult();
                            if (!(res instanceof List)) return;
                            List<?> list = (List<?>) res;
                            int filled = 0;
                            int lastVal = 0, lastStress = 0, lastState = 0;
                            for (Object o : list) {
                                if (o == null) continue;
                                if (!"PhysicalMentalStatus".equals(o.getClass().getSimpleName())) continue;
                                int value = ((Integer) XposedHelpers.callMethod(o, "getValue")).intValue();
                                int stress = ((Integer) XposedHelpers.callMethod(o, "getStress")).intValue();
                                int state = ((Integer) XposedHelpers.callMethod(o, "getStressState")).intValue();
                                int sc = hrvScore(value);
                                if (stress <= 0) { XposedHelpers.callMethod(o, "setStress", Integer.valueOf(sc)); filled++; }
                                if (state <= 0) XposedHelpers.callMethod(o, "setStressState", Integer.valueOf(hrvState(sc)));
                                lastVal = value; lastStress = sc; lastState = hrvState(sc);
                            }
                            if (filled > 0 && DBG_STATUS_LOG < 5) {
                                DBG_STATUS_LOG++;
                                Log.i("[卡] 读补齐 status n=" + list.size() + " filled=" + filled
                                        + " 末点 value=" + lastVal + " stress=" + lastStress + " state=" + lastState);
                            }
                        } catch (Throwable t) {
                            if (DBG_STATUS_LOG < 5) { DBG_STATUS_LOG++; Log.i("[卡] 读补齐 status 异常: " + t); }
                        }
                    }
                });
                hooked++;
            }
            final Class<?> cStat = find("com.heytap.databaseengineservice.store.business.physicalmental.PhysicalMentalStatStore");
            if (cStat != null) {
                XposedBridge.hookAllMethods(cStat, "d", new XC_MethodHook() {
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        try {
                            Object res = p.getResult();
                            if (!(res instanceof List)) return;
                            List<?> list = (List<?>) res;
                            int filled = 0;
                            for (Object o : list) {
                                if (o == null) continue;
                                if (!"PhysicalMentalStat".equals(o.getClass().getSimpleName())) continue;
                                int avgHrv = ((Integer) XposedHelpers.callMethod(o, "getAvgHrv")).intValue();
                                int avgStress = ((Integer) XposedHelpers.callMethod(o, "getAvgStress")).intValue();
                                int state = ((Integer) XposedHelpers.callMethod(o, "getStressState")).intValue();
                                if (avgHrv > 0) {
                                    int sc = hrvScore(avgHrv);
                                    if (avgStress <= 0) { XposedHelpers.callMethod(o, "setAvgStress", Integer.valueOf(sc)); filled++; }
                                    if (state <= 0) XposedHelpers.callMethod(o, "setStressState", Integer.valueOf(hrvState(sc)));
                                }
                            }
                            if (filled > 0 && DBG_STAT_LOG < 5) {
                                DBG_STAT_LOG++;
                                Log.i("[卡] 读补齐 stat n=" + list.size() + " filled=" + filled);
                            }
                        } catch (Throwable t) {
                            if (DBG_STAT_LOG < 5) { DBG_STAT_LOG++; Log.i("[卡] 读补齐 stat 异常: " + t); }
                        }
                    }
                });
                hooked++;
            }
            Log.i("[卡] HRV 读时补齐 hook 已装 count=" + hooked);
        } catch (Throwable t) {
            Log.i("[卡] hookHrvReadEnrich 失败: " + t);
        }
    }

    /** v0.9.3 修复：读近 31 天 1073 原始点（本模块写入的），按天重算并写入 1074（含 avgStress/minStress/maxStress/stressState） */
    private static void hrvFix() {
        try {
            if (api == null || cPhysStat == null) {
                Log.i("[卡] hrvFix: API/模型未就绪 api=" + (api != null) + " stat=" + (cPhysStat != null));
                return;
            }
            String ss = ensureSsoid();
            if (!usable(ss)) {
                Log.i("[卡] hrvFix: 无有效 ssoid");
                return;
            }
            long now = System.currentTimeMillis();
            Calendar c0 = Calendar.getInstance();
            c0.setTimeInMillis(now);
            c0.set(Calendar.HOUR_OF_DAY, 0);
            c0.set(Calendar.MINUTE, 0);
            c0.set(Calendar.SECOND, 0);
            c0.set(Calendar.MILLISECOND, 0);
            long today0 = c0.getTimeInMillis();
            // 每天累计: [0]count [1]sumHrv [2]minHrv [3]maxHrv [4]sumScore [5]minScore [6]maxScore
            //           [7]minHrvTs [8]maxHrvTs [9]minScoreTs [10]maxScoreTs
            Map<Integer, double[]> acc = new LinkedHashMap<Integer, double[]>();
            int total = 0;
            for (int d = 0; d <= 30; d++) {
                long ds = today0 - d * 86400000L;
                long de = ds + 86400000L - 1;
                List<Object> list = readTable(Constants.T_HRV, ss, ds, de, 0);
                if (list == null || list.isEmpty()) continue;
                for (Object o : list) {
                    try {
                        String dc = (String) XposedHelpers.callMethod(o, "getDataClient");
                        if (dc == null || !dc.equals(deviceId)) continue; // 只修本模块写入的点
                        long ts = ((Long) XposedHelpers.callMethod(o, "getStartTimestamp")).longValue();
                        int value = ((Integer) XposedHelpers.callMethod(o, "getValue")).intValue();
                        if (value <= 0) continue;
                        int date = ymd(ts);
                        Integer key = Integer.valueOf(date);
                        double[] a = acc.get(key);
                        if (a == null) {
                            a = new double[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
                            acc.put(key, a);
                        }
                        int sc = hrvScore(value);
                        if (a[0] == 0) {
                            a[2] = value; a[3] = value;
                            a[5] = sc; a[6] = sc;
                            a[7] = ts; a[8] = ts;
                            a[9] = ts; a[10] = ts;
                        } else {
                            if (value < a[2]) { a[2] = value; a[7] = ts; }
                            if (value > a[3]) { a[3] = value; a[8] = ts; }
                            if (sc < a[5]) { a[5] = sc; a[9] = ts; }
                            if (sc > a[6]) { a[6] = sc; a[10] = ts; }
                        }
                        a[0] += 1;
                        a[1] += value;
                        a[4] += sc;
                        total++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (acc.isEmpty()) {
                Log.i("[卡] hrvFix: 未读到本设备的 1073 数据（ssoid 长度 " + ss.length() + " dev=" + deviceId + "）");
                return;
            }
            int ok = 0;
            for (Map.Entry<Integer, double[]> en : acc.entrySet()) {
                int date = en.getKey().intValue();
                double[] a = en.getValue();
                int n = (int) a[0];
                if (n <= 0) continue;
                int avgHrv = (int) Math.round(a[1] / n);
                int minHrv = (int) Math.round(a[2]);
                int maxHrv = (int) Math.round(a[3]);
                int avgScore = (int) Math.round(a[4] / n);
                int minScore = (int) Math.round(a[5]);
                int maxScore = (int) Math.round(a[6]);
                int state = hrvState(avgScore);
                try {
                    Object o = cPhysStat.newInstance();
                    XposedHelpers.callMethod(o, "setSsoid", ss);
                    XposedHelpers.callMethod(o, "setDataClient", deviceId);
                    XposedHelpers.callMethod(o, "setDate", Integer.valueOf(date));
                    XposedHelpers.callMethod(o, "setAvgHrv", Integer.valueOf(avgHrv));
                    XposedHelpers.callMethod(o, "setMinHrv", Integer.valueOf(minHrv));
                    XposedHelpers.callMethod(o, "setMaxHrv", Integer.valueOf(maxHrv));
                    XposedHelpers.callMethod(o, "setAvgStress", Integer.valueOf(avgScore));
                    XposedHelpers.callMethod(o, "setMinStress", Integer.valueOf(minScore));
                    XposedHelpers.callMethod(o, "setMaxStress", Integer.valueOf(maxScore));
                    XposedHelpers.callMethod(o, "setMinStressTimestamp", Long.valueOf((long) a[9]));
                    XposedHelpers.callMethod(o, "setMaxStressTimestamp", Long.valueOf((long) a[10]));
                    XposedHelpers.callMethod(o, "setStressState", Integer.valueOf(state));
                    List<Object> l = new ArrayList<Object>(1);
                    l.add(o);
                    int code = insertTable(Constants.T_HRVSTAT, l);
                    if (code == 0) ok++;
                    Log.i("[卡] hrvFix date=" + date + " n=" + n + " avgHrv=" + avgHrv
                            + " score=" + avgScore + " state=" + state + " code=" + code);
                } catch (Throwable t) {
                    Log.i("[卡] hrvFix 写 " + date + " 异常: " + t);
                }
            }
            Log.i("[卡] hrvFix 完成 点数=" + total + " 天=" + acc.size() + " 成功=" + ok);
        } catch (Throwable t) {
            Log.i("[卡] hrvFix 异常: " + t);
        }
    }

    private static void autoHrvFix(String ss) {
        try {
            SharedPreferences sp = prefs();
            if (sp.getBoolean("hrvfix_v093", false)) return;
            if (api == null || cPhysStat == null) return;
            Log.i("[卡] 首次启动自动执行 hrvFix");
            hrvFix();
            sp.edit().putBoolean("hrvfix_v093", true).commit();
        } catch (Throwable t) {
            Log.i("[卡] autoHrvFix 异常: " + t);
        }
    }

    /** 通用读表（用 Observer 代理等结果，返回模型列表；失败/空返回空列表） */
    private static List<Object> readTable(int table, String ss, long start, long end, int count) {
        final List<Object> out = new ArrayList<Object>();
        try {
            Class<?> cReadOpt = find("com.heytap.databaseengine.option.DataReadOption");
            if (cReadOpt == null || cObserver == null) return out;
            Object opt = cReadOpt.newInstance();
            XposedHelpers.callMethod(opt, "setDataTable", Integer.valueOf(table));
            XposedHelpers.callMethod(opt, "setSsoid", ss);
            XposedHelpers.callMethod(opt, "setStartTime", Long.valueOf(start));
            XposedHelpers.callMethod(opt, "setEndTime", Long.valueOf(end));
            if (count > 0) XposedHelpers.callMethod(opt, "setCount", Integer.valueOf(count));
            Object observable = XposedHelpers.callMethod(api, "readSportHealthData", opt);
            final CountDownLatch latch = new CountDownLatch(1);
            Object obs = Proxy.newProxyInstance(cl, new Class<?>[]{cObserver}, new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    String n = method.getName();
                    if ("onNext".equals(n)) {
                        try {
                            Object bean = args[0];
                            int code = ((Integer) XposedHelpers.callMethod(bean, "getErrorCode")).intValue();
                            Object obj = XposedHelpers.callMethod(bean, "getObj");
                            if (code == 0 && obj instanceof List) out.addAll((List<?>) obj);
                        } catch (Throwable ignored) {
                        }
                    } else if ("onError".equals(n) || "onComplete".equals(n)) {
                        latch.countDown();
                    }
                    return null;
                }
            });
            XposedHelpers.callMethod(observable, "subscribe", obs);
            latch.await(20, TimeUnit.SECONDS);
        } catch (Throwable t) {
            Log.i("[卡] readTable 异常 table=" + table + ": " + t);
        }
        return out;
    }

    // ---------------- 心率/血氧/压力（直接点） ----------------

    private static void handleDirect(List<Row> rows, String ss) {
        if (rows.isEmpty()) return;
        List<Object> hr = new ArrayList<Object>();
        List<Long> idsHr = new ArrayList<Long>();
        List<Object> spo2 = new ArrayList<Object>();
        List<Long> idsSpo2 = new ArrayList<Long>();
        List<Object> stress = new ArrayList<Object>();
        List<Long> idsStress = new ArrayList<Long>();
        List<Object> hrv = new ArrayList<Object>();
        List<Long> idsHrv = new ArrayList<Long>();
        List<Row> hrvRows = new ArrayList<Row>();
        for (Row r : rows) {
            try {
                if (r.type == 2002 || r.type == 2018 || r.type == 2105) {
                    if (r.v < 40 || r.v > 220) { del(one(r.id)); continue; }
                    hr.add(buildHr(r, ss));
                    idsHr.add(Long.valueOf(r.id));
                } else if (r.type == 2103) {
                    if (r.v < 60 || r.v > 100) { del(one(r.id)); continue; }
                    spo2.add(buildSpo2(r, ss));
                    idsSpo2.add(Long.valueOf(r.id));
                } else if (r.type == 2034) {
                    if (r.v < 1 || r.v > 100) { del(one(r.id)); continue; }
                    stress.add(buildStress(r, ss));
                    idsStress.add(Long.valueOf(r.id));
                } else if (r.type == 500044) {
                    // v0.8.0 HRV（RMSSD，ms）→ 表 1073 PhysicalMentalStatus
                    if (r.v < 1 || r.v > 200) { del(one(r.id)); continue; }
                    hrv.add(buildHrv(r, ss));
                    idsHrv.add(Long.valueOf(r.id));
                    hrvRows.add(r);
                } else {
                    // 未知类型：丢弃
                    del(one(r.id));
                }
            } catch (Throwable t) {
                Log.i("[导] 直接点构建失败 type=" + r.type + ": " + t);
                bump(one(r.id));
            }
        }
        insertBatch(Constants.T_HR, hr, idsHr);
        insertBatch(Constants.T_SPO2, spo2, idsSpo2);
        insertBatch(Constants.T_STRESS, stress, idsStress);
        insertBatch(Constants.T_HRV, hrv, idsHrv);
        if (!hrvRows.isEmpty()) {
            updateHrvStats(hrvRows, ss);
        }
    }

    /** v0.8.0 HRV → 表 1073 PhysicalMentalStatus（用 setDataClient 而非 setDeviceUniqueId，type=0 连续） */
    private static Object buildHrv(Row r, String ss) throws Exception {
        Object o = cPhysStatus.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", ss);
        XposedHelpers.callMethod(o, "setDataClient", deviceId);
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", Long.valueOf(r.s));
        XposedHelpers.callMethod(o, "setType", Integer.valueOf(0));
        XposedHelpers.callMethod(o, "setValue", Integer.valueOf((int) Math.round(r.v)));
        // v0.9.3：身心状态值/等级（1074 查询带 stress_state>0 过滤，卡片显示也依赖这两个字段）
        int sc = hrvScore(r.v);
        XposedHelpers.callMethod(o, "setStress", Integer.valueOf(sc));
        XposedHelpers.callMethod(o, "setStressState", Integer.valueOf(hrvState(sc)));
        XposedHelpers.callMethod(o, "setDisplay", Integer.valueOf(1));
        return o;
    }

    /** v0.8.0 HRV 日汇总 → 表 1074 PhysicalMentalStat（按天累计 min/avg/max） */
    private static void updateHrvStats(List<Row> hrvRows, String ss) {
        try {
            if (cPhysStat == null) return;
            SharedPreferences sp = prefs();
            // 按日期分组聚合本轮的点，并与已存统计合并
            Map<Integer, double[]> byDate = new HashMap<Integer, double[]>();
            for (Row r : hrvRows) {
                int d = ymd(r.s);
                double[] acc = byDate.get(d);
                if (acc == null) {
                    double[] old = readHrvPref(sp, d);
                    acc = new double[]{old[0], old[1], old[2], old[3]}; // min, max, sum, count
                    byDate.put(d, acc);
                }
                if (acc[3] == 0) {
                    acc[0] = r.v;
                    acc[1] = r.v;
                } else {
                    if (r.v < acc[0]) acc[0] = r.v;
                    if (r.v > acc[1]) acc[1] = r.v;
                }
                acc[2] += r.v;
                acc[3] += 1;
            }
            for (Map.Entry<Integer, double[]> en : byDate.entrySet()) {
                int date = en.getKey().intValue();
                double[] a = en.getValue();
                int avg = (int) Math.round(a[2] / a[3]);
                int min = (int) Math.round(a[0]);
                int max = (int) Math.round(a[1]);
                // v0.9.3：同时写身心状态统计（avgStress 决定等级，stress_state>0 才能被 1074 读出）
                int avgScore = hrvScore(a[2] / a[3]);
                int minScore = hrvScore(a[0]);
                int maxScore = hrvScore(a[1]);
                int state = hrvState(avgScore);
                Object o = cPhysStat.newInstance();
                XposedHelpers.callMethod(o, "setSsoid", ss);
                XposedHelpers.callMethod(o, "setDataClient", deviceId);
                XposedHelpers.callMethod(o, "setDate", Integer.valueOf(date));
                XposedHelpers.callMethod(o, "setAvgHrv", Integer.valueOf(avg));
                XposedHelpers.callMethod(o, "setMinHrv", Integer.valueOf(min));
                XposedHelpers.callMethod(o, "setMaxHrv", Integer.valueOf(max));
                XposedHelpers.callMethod(o, "setAvgStress", Integer.valueOf(avgScore));
                XposedHelpers.callMethod(o, "setMinStress", Integer.valueOf(minScore));
                XposedHelpers.callMethod(o, "setMaxStress", Integer.valueOf(maxScore));
                XposedHelpers.callMethod(o, "setStressState", Integer.valueOf(state));
                List<Object> l = new ArrayList<Object>(1);
                l.add(o);
                int code = insertTable(Constants.T_HRVSTAT, l);
                if (code == 0) {
                    sp.edit().putString("hrvstat_" + date,
                            a[0] + "," + a[1] + "," + a[2] + "," + a[3]).commit();
                    Log.i("[导] HRV 日统计写入成功 date=" + date + " avg=" + avg
                            + " min=" + min + " max=" + max + " score=" + avgScore + " state=" + state);
                } else {
                    Log.i("[导] HRV 日统计写入失败 code=" + code + " date=" + date);
                }
            }
        } catch (Throwable t) {
            Log.i("[导] updateHrvStats 异常: " + t);
        }
    }

    private static double[] readHrvPref(SharedPreferences sp, int date) {
        double[] out = new double[]{0, 0, 0, 0};
        try {
            String s = sp.getString("hrvstat_" + date, null);
            if (s == null) return out;
            String[] p = s.split(",");
            if (p.length >= 4) {
                out[0] = Double.parseDouble(p[0]);
                out[1] = Double.parseDouble(p[1]);
                out[2] = Double.parseDouble(p[2]);
                out[3] = Double.parseDouble(p[3]);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static Object buildHr(Row r, String ss) throws Exception {
        Object o = cHeartRate.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", ss);
        XposedHelpers.callMethod(o, "setDeviceUniqueId", deviceId);
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", Long.valueOf(r.s));
        XposedHelpers.callMethod(o, "setDisplay", Integer.valueOf(1));
        XposedHelpers.callMethod(o, "setSyncStatus", Integer.valueOf(0));
        XposedHelpers.callMethod(o, "setHeartRateType", Integer.valueOf(r.type == 2105 ? 5 : 0));
        XposedHelpers.callMethod(o, "setHeartRateValue", Integer.valueOf((int) Math.round(r.v)));
        XposedHelpers.callMethod(o, "setReliability", Integer.valueOf(1));
        return o;
    }

    private static Object buildSpo2(Row r, String ss) throws Exception {
        Object o = cSpo2.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", ss);
        XposedHelpers.callMethod(o, "setDeviceUniqueId", deviceId);
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", Long.valueOf(r.s));
        XposedHelpers.callMethod(o, "setDisplay", Integer.valueOf(1));
        XposedHelpers.callMethod(o, "setSyncStatus", Integer.valueOf(0));
        XposedHelpers.callMethod(o, "setBloodOxygenSaturationType", Integer.valueOf(10));
        XposedHelpers.callMethod(o, "setBloodOxygenSaturationValue",
                Integer.valueOf((int) Math.round(r.v)));
        return o;
    }

    private static Object buildStress(Row r, String ss) throws Exception {
        Object o = cStress.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", ss);
        XposedHelpers.callMethod(o, "setDeviceUniqueId", deviceId);
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", Long.valueOf(r.s));
        XposedHelpers.callMethod(o, "setDisplay", Integer.valueOf(1));
        XposedHelpers.callMethod(o, "setSyncStatus", Integer.valueOf(0));
        XposedHelpers.callMethod(o, "setStressType", Integer.valueOf(0));
        XposedHelpers.callMethod(o, "setStressValue", Integer.valueOf((int) Math.round(r.v)));
        return o;
    }

    // ---------------- 步数（日汇总 + 分钟明细） ----------------

    private static void handleSteps(List<Row> rows, String ss) {
        if (rows.isEmpty()) return;
        SharedPreferences sp = prefs();
        Map<Integer, List<Row>> byDate = new HashMap<Integer, List<Row>>();
        for (Row r : rows) {
            Integer d = Integer.valueOf(ymd(r.s));
            List<Row> l = byDate.get(d);
            if (l == null) {
                l = new ArrayList<Row>();
                byDate.put(d, l);
            }
            l.add(r);
        }
        for (Map.Entry<Integer, List<Row>> en : byDate.entrySet()) {
            int date = en.getKey().intValue();
            handleStepDay(sp, date, en.getValue(), ss);
        }
    }

    private static void handleStepDay(SharedPreferences sp, int date, List<Row> rows, String ss) {
        try {
            // 1) 新分钟 -> 明细行（只写步数；距离/热量只进日汇总）
            // 指纹按类型分开：stp_<date>_<type>_<minuteStart>
            List<Object> models = new ArrayList<Object>();
            List<Long> detailIds = new ArrayList<Long>();
            List<String> detailFps = new ArrayList<String>();
            List<Long> otherIds = new ArrayList<Long>();
            List<String> otherFps = new ArrayList<String>();
            long addSteps = 0, addDist = 0, addCal = 0;
            for (Row r : rows) {
                if (r.v <= 0) { del(one(r.id)); continue; }
                long minuteStart = r.s - r.s % 60000L;
                String fp = "stp_" + date + "_" + r.type + "_" + minuteStart;
                if (sp.contains(fp)) { del(one(r.id)); continue; }
                long val = Math.round(r.v);
                if (r.type == 2) {
                    try {
                        Object o = cSportDataDetail.newInstance();
                        XposedHelpers.callMethod(o, "setSsoid", ss);
                        XposedHelpers.callMethod(o, "setDeviceUniqueId", deviceId);
                        XposedHelpers.callMethod(o, "setStartTimestamp", Long.valueOf(minuteStart));
                        XposedHelpers.callMethod(o, "setEndTimestamp", Long.valueOf(minuteStart + 60000L));
                        XposedHelpers.callMethod(o, "setSteps", Integer.valueOf((int) Math.min(350, val)));
                        XposedHelpers.callMethod(o, "setCalories", Long.valueOf(0L));
                        XposedHelpers.callMethod(o, "setDistance", Integer.valueOf(0));
                        XposedHelpers.callMethod(o, "setWorkout", Integer.valueOf(0));
                        XposedHelpers.callMethod(o, "setSportMode", Integer.valueOf(-1));
                        XposedHelpers.callMethod(o, "setDisplay", Integer.valueOf(1));
                        XposedHelpers.callMethod(o, "setDeviceType", "Watch");
                        XposedHelpers.callMethod(o, "setTimezone", tz());
                        XposedHelpers.callMethod(o, "setSyncStatus", Integer.valueOf(0));
                        models.add(o);
                        detailIds.add(Long.valueOf(r.id));
                        detailFps.add(fp);
                        addSteps += val;
                    } catch (Throwable t) {
                        bump(one(r.id));
                        continue;
                    }
                } else if (r.type == 3) {
                    otherIds.add(Long.valueOf(r.id));
                    otherFps.add(fp);
                    addDist += val;
                } else if (r.type == 4) {
                    otherIds.add(Long.valueOf(r.id));
                    otherFps.add(fp);
                    addCal += Math.round(r.v);
                }
            }
            int code = models.isEmpty() ? 0 : insertTable(Constants.T_DETAIL, models);
            if (code != 0) {
                Log.i("[导] 分钟明细写入失败 code=" + code + " date=" + date);
                bump(detailIds);
                return;
            }
            done(detailIds);
            done(otherIds);
            if (!detailFps.isEmpty() || !otherFps.isEmpty()) {
                Log.i("[导] 分钟明细写入成功 明细=" + detailFps.size()
                        + " 距离热量=" + otherFps.size() + " date=" + date);
            }
            // 2) 记指纹 + 日累计
            String dayK = "day_" + date;
            long[] cur = readDay(sp, dayK);
            long steps = cur[0] + addSteps;
            long dist = cur[1] + addDist;
            long cal = cur[2] + addCal;
            SharedPreferences.Editor ed = sp.edit();
            for (String fp : detailFps) ed.putBoolean(fp, true);
            for (String fp : otherFps) ed.putBoolean(fp, true);
            ed.putString(dayK, steps + "," + dist + "," + cal);
            ed.commit();
            // 3) 日汇总
            if (addSteps > 0 || addDist > 0 || addCal > 0) {
                insertDayStat(sp, date, steps, dist, cal, ss);
            }
        } catch (Throwable t) {
            Log.i("[导] handleStepDay 异常: " + t);
        }
    }

    private static void insertDayStat(SharedPreferences sp, int date,
                                      long steps, long dist, long cal, String ss) {
        try {
            String insK = "dayins_" + date;
            String last = sp.getString(insK, null);
            String now = steps + "," + dist + "," + cal;
            if (now.equals(last)) return;
            Object o = cSportDataStat.newInstance();
            XposedHelpers.callMethod(o, "setSsoid", ss);
            XposedHelpers.callMethod(o, "setDeviceUniqueId", deviceId);
            XposedHelpers.callMethod(o, "setDate", Integer.valueOf(date));
            XposedHelpers.callMethod(o, "setSportMode", Integer.valueOf(-3));
            XposedHelpers.callMethod(o, "setTotalSteps", Integer.valueOf((int) steps));
            XposedHelpers.callMethod(o, "setTimezone", tz());
            XposedHelpers.callMethod(o, "setTotalCalories", Long.valueOf(cal));
            XposedHelpers.callMethod(o, "setTotalDistance", Integer.valueOf((int) dist));
            XposedHelpers.callMethod(o, "setTotalMoveAboutTimes", Integer.valueOf(0));
            XposedHelpers.callMethod(o, "setSyncStatus", Integer.valueOf(0));
            XposedHelpers.callMethod(o, "setUpdateTimestamp", Long.valueOf(dayStartMs(date)));
            List<Object> l = new ArrayList<Object>(1);
            l.add(o);
            int code = insertTable(Constants.T_DAYSTAT, l);
            if (code == 0) {
                sp.edit().putString(insK, now).commit();
                Log.i("[导] 日汇总写入成功 date=" + date + " steps=" + steps
                        + " dist=" + dist + " cal=" + cal);
                refreshTodayCache(date, steps);
            } else {
                Log.i("[导] 日汇总写入失败 code=" + code + " date=" + date);
            }
        } catch (Throwable t) {
            Log.i("[导] insertDayStat 异常: " + t);
        }
    }

    private static long[] readDay(SharedPreferences sp, String k) {
        long[] out = new long[]{0, 0, 0};
        String s = sp.getString(k, null);
        if (s == null) return out;
        try {
            String[] p = s.split(",");
            if (p.length >= 3) {
                out[0] = Long.parseLong(p[0]);
                out[1] = Long.parseLong(p[1]);
                out[2] = Long.parseLong(p[2]);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    // 当天步数缓存：让首页“今日步数”立即可见（同 UID 走 provider 直接放行）
    private static void refreshTodayCache(int date, long steps) {
        try {
            if (date != ymd(System.currentTimeMillis())) return;
            ContentValues cv = new ContentValues();
            cv.put("step", Long.valueOf(steps));
            Uri u = Uri.parse("content://com.heytap.health.sporthealthprovider/self/sport");
            ctx.getContentResolver().update(u, cv, null, null);
            Log.i("[导] 已刷新当天步数缓存 steps=" + steps);
        } catch (Throwable t) {
            Log.i("[导] 缓存刷新失败（不影响入库）: " + t);
        }
    }

    // ---------------- 睡眠 ----------------

    private static void handleSleep(List<Row> rows, String ss) {
        if (rows.isEmpty()) return;
        SharedPreferences sp = prefs();
        for (Row r : rows) {
            try {
                if (r.e <= r.s) { del(one(r.id)); continue; }
                // v0.7.1 固定分桶：以"中午 12 点"为夜的分界（前一日 12:00 ~ 当日 12:00 为同一夜）
                // 回填数据按类型分组乱序到达也能归到同一夜
                long nightKey = ymd(r.s - 12 * 3600000L);
                appendSeg(sp, nightKey, r);
                del(one(r.id));
            } catch (Throwable t) {
                Log.i("[导] 睡眠段入缓冲失败: " + t);
                bump(one(r.id));
            }
        }
        // 扫描缓冲：完整的夜写库
        long now = System.currentTimeMillis();
        Map<String, ?> all = sp.getAll();
        for (Map.Entry<String, ?> en : all.entrySet()) {
            String k = en.getKey();
            if (!k.startsWith("slpn_")) continue;
            long nightStart;
            try {
                nightStart = Long.parseLong(k.substring(5));
            } catch (Throwable ignored) {
                continue;
            }
            if (sp.contains("slp_" + nightStart)) {
                sp.edit().remove(k).commit();
                continue;
            }
            String json = (String) en.getValue();
            if (json == null) continue;
            try {
                JSONArray segs = new JSONArray(json);
                if (segs.length() == 0) continue;
                long lastEnd = 0;
                boolean hasAwake = false;
                for (int i = 0; i < segs.length(); i++) {
                    JSONArray a = segs.getJSONArray(i);
                    if (a.getLong(1) > lastEnd) lastEnd = a.getLong(1);
                    if (mapStage(a.getInt(2)) == 5) {
                        hasAwake = true;
                    }
                }
                long quiet = now - lastEnd;
                // v0.7.1 完成判定：有清醒段且安静 30 分钟；或长时间安静 6 小时（兜底，无清醒段夜晚/历史回填）
                if ((hasAwake && quiet > SLEEP_GAP_MS) || quiet > 6 * 3600000L) {
                    writeNight(sp, nightStart, segs, ss);
                } else if (quiet > 4 * 24 * 3600000L) {
                    // 超过 4 天仍无新段的缓冲：丢弃
                    sp.edit().remove(k).commit();
                    Log.i("[导] 丢弃超时睡眠缓冲 key=" + nightStart);
                }
            } catch (Throwable t) {
                Log.i("[导] 睡眠缓冲解析异常: " + t);
            }
        }
    }

    private static void appendSeg(SharedPreferences sp, long nightStart, Row r) {
        String k = "slpn_" + nightStart;
        String cur = sp.getString(k, null);
        JSONArray segs;
        if (cur == null) {
            segs = new JSONArray();
        } else {
            try {
                segs = new JSONArray(cur);
            } catch (org.json.JSONException e) {
                segs = new JSONArray();
            }
        }
        JSONArray a = new JSONArray();
        a.put(r.s);
        a.put(r.e);
        a.put(r.type);
        segs.put(a);
        sp.edit().putString(k, segs.toString()).commit();
    }

    private static int mapStage(int huaweiStage) {
        switch (huaweiStage) {
            case 22103:
                return 2; // 深睡
            case 22106:
                return 3; // REM（推测，真机验证）
            case 22104:
                return 5; // 清醒
            case 22101:
            case 22102:
            case 22105:
            default:
                return 4; // 浅睡
        }
    }

    private static void writeNight(SharedPreferences sp, long nightStart, JSONArray segs, String ss) {
        try {
            segs = sortSegs(segs);
            String phaseK = "slpstate_" + nightStart;
            String phase = sp.getString(phaseK, "none");
            long[] st = sleepStats(segs);
            long deepMin = st[0], lightMin = st[1], remMin = st[2], wakeMin = st[3];
            long fallAsleepMs = st[4], sleepOutMs = st[5];
            if (!"rows".equals(phase)) {
                List<Object> rows = new ArrayList<Object>();
                int n = segs.length();
                for (int i = 0; i < n; i++) {
                    JSONArray a = segs.getJSONArray(i);
                    long s = a.getLong(0);
                    long e = a.getLong(1);
                    int mapped = mapStage(a.getInt(2));
                    for (long t = s; t < e; t += 60000L) {
                        long te = Math.min(t + 60000L, e);
                        Object o = cSleep.newInstance();
                        XposedHelpers.callMethod(o, "setSsoid", ss);
                        XposedHelpers.callMethod(o, "setDeviceUniqueId", deviceId);
                        XposedHelpers.callMethod(o, "setStartTimestamp", Long.valueOf(t));
                        XposedHelpers.callMethod(o, "setEndTimestamp", Long.valueOf(te));
                        XposedHelpers.callMethod(o, "setSleepState", Integer.valueOf(mapped));
                        XposedHelpers.callMethod(o, "setDisplay", Integer.valueOf(1));
                        XposedHelpers.callMethod(o, "setSyncStatus", Integer.valueOf(0));
                        XposedHelpers.callMethod(o, "setDataVersion", Integer.valueOf(11));
                        rows.add(o);
                    }
                }
                // v0.7.1 分块写入（每块 200 行），防止整夜一次插入过大批量失败
                int total = rows.size();
                int code = 0;
                for (int from = 0; from < total; from += 200) {
                    List<Object> chunk = rows.subList(from, Math.min(from + 200, total));
                    code = insertTable(Constants.T_SLEEP, new ArrayList<Object>(chunk));
                    if (code != 0) break;
                }
                if (code != 0) {
                    Log.i("[导] 睡眠段写入失败 code=" + code + " 行数=" + total);
                    return;
                }
                Log.i("[导] 睡眠段写入成功 " + total + " 行 night=" + nightStart);
                sp.edit().putString(phaseK, "rows").commit();
            }
            if (!"stat".equals(phase)) {
                Object o = cSleepDataStat.newInstance();
                XposedHelpers.callMethod(o, "setSsoid", ss);
                XposedHelpers.callMethod(o, "setDeviceUniqueId", deviceId);
                XposedHelpers.callMethod(o, "setDate", Integer.valueOf(sleepDate(sleepOutMs)));
                XposedHelpers.callMethod(o, "setFallAsleep", Long.valueOf(dayMin(fallAsleepMs)));
                XposedHelpers.callMethod(o, "setSleepOut", Long.valueOf(dayMin(sleepOutMs)));
                XposedHelpers.callMethod(o, "setTotalSleepTime", Long.valueOf(deepMin + lightMin + remMin));
                XposedHelpers.callMethod(o, "setTotalDeepSleepTime", Long.valueOf(deepMin));
                XposedHelpers.callMethod(o, "setTotalLightlySleepTime", Long.valueOf(lightMin));
                XposedHelpers.callMethod(o, "setTotalRemTime", Long.valueOf(remMin));
                XposedHelpers.callMethod(o, "setTotalWakeUpTime", Long.valueOf(wakeMin));
                XposedHelpers.callMethod(o, "setSyncStatus", Integer.valueOf(0));
                XposedHelpers.callMethod(o, "setTimezone", tz());
                List<Object> l = new ArrayList<Object>(1);
                l.add(o);
                int code = insertTable(Constants.T_SLEEPSTAT, l);
                if (code != 0) {
                    Log.i("[导] 睡眠日统计写入失败 code=" + code);
                    return;
                }
                Log.i("[导] 睡眠日统计写入成功 date=" + sleepDate(sleepOutMs)
                        + " 总时长=" + (deepMin + lightMin + remMin) + "分");
            }
            sp.edit().putString("slp_" + nightStart, "1")
                    .remove("slpn_" + nightStart)
                    .remove(phaseK)
                    .commit();
        } catch (Throwable t) {
            Log.i("[导] writeNight 异常: " + t);
        }
    }

    /** 回填数据乱序到达，写库前按开始时间排序 */
    private static JSONArray sortSegs(JSONArray segs) {
        try {
            int n = segs.length();
            ArrayList<long[]> list = new ArrayList<long[]>(n);
            for (int i = 0; i < n; i++) {
                JSONArray a = segs.getJSONArray(i);
                list.add(new long[]{a.getLong(0), a.getLong(1), a.getInt(2)});
            }
            java.util.Collections.sort(list, new java.util.Comparator<long[]>() {
                public int compare(long[] x, long[] y) {
                    if (x[0] < y[0]) return -1;
                    if (x[0] > y[0]) return 1;
                    return 0;
                }
            });
            JSONArray out = new JSONArray();
            for (int i = 0; i < list.size(); i++) {
                long[] a = list.get(i);
                JSONArray b = new JSONArray();
                b.put(a[0]);
                b.put(a[1]);
                b.put((int) a[2]);
                out.put(b);
            }
            return out;
        } catch (Throwable t) {
            return segs;
        }
    }

    private static long[] sleepStats(JSONArray segs) {
        long deepMin = 0, lightMin = 0, remMin = 0, wakeMin = 0;
        long fallAsleepMs = -1, sleepOutMs = -1;
        int n = segs.length();
        for (int i = 0; i < n; i++) {
            try {
                JSONArray a = segs.getJSONArray(i);
                long s = a.getLong(0);
                long e = a.getLong(1);
                int mapped = mapStage(a.getInt(2));
                if (mapped != 5 && fallAsleepMs < 0) fallAsleepMs = s;
                if (e > sleepOutMs) sleepOutMs = e;
                long minutes = Math.max(1, Math.round((e - s) / 60000d));
                if (mapped == 2) deepMin += minutes;
                else if (mapped == 3) remMin += minutes;
                else if (mapped == 5) wakeMin += minutes;
                else lightMin += minutes;
            } catch (Throwable ignored) {
            }
        }
        if (fallAsleepMs < 0) {
            try {
                fallAsleepMs = segs.getJSONArray(0).getLong(0);
            } catch (Throwable ignored) {
                fallAsleepMs = 0;
            }
        }
        if (sleepOutMs < 0) {
            try {
                sleepOutMs = segs.getJSONArray(n - 1).getLong(1);
            } catch (Throwable ignored) {
                sleepOutMs = 0;
            }
        }
        return new long[]{deepMin, lightMin, remMin, wakeMin, fallAsleepMs, sleepOutMs};
    }

    // ---------------- 写入 API ----------------

    private static void insertBatch(int table, List<Object> models, List<Long> ids) {
        if (models.isEmpty()) return;
        int code = insertTable(table, models);
        if (code == 0) {
            done(ids);
            Log.i("[导] 表" + table + " 写入成功 " + models.size() + " 条");
        } else {
            bump(ids);
            Log.i("[导] 表" + table + " 写入失败 code=" + code);
        }
    }

    private static int insertTable(int table, List<Object> models) {
        try {
            Object opt = cInsertOption.newInstance();
            XposedHelpers.callMethod(opt, "setDataTable", Integer.valueOf(table));
            XposedHelpers.callMethod(opt, "setDatas", models);
            Object observable = XposedHelpers.callMethod(api, "insertSportHealthData", opt);
            return awaitWrite(observable);
        } catch (Throwable t) {
            Log.i("[导] insertTable 异常 table=" + table + ": " + t);
            return -1;
        }
    }

    private static int awaitWrite(Object observable) {
        if (cObserver == null) return -1;
        final CountDownLatch latch = new CountDownLatch(1);
        final int[] code = new int[]{-1};
        try {
            Object obs = Proxy.newProxyInstance(cl, new Class<?>[]{cObserver}, new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    String n = method.getName();
                    if ("onSubscribe".equals(n)) return null;
                    if ("onNext".equals(n)) {
                        try {
                            Object bean = args[0];
                            code[0] = ((Integer) XposedHelpers.callMethod(bean, "getErrorCode")).intValue();
                        } catch (Throwable ignored) {
                        }
                        return null;
                    }
                    if ("onError".equals(n)) {
                        code[0] = -2;
                        latch.countDown();
                        return null;
                    }
                    if ("onComplete".equals(n)) {
                        latch.countDown();
                        return null;
                    }
                    return null;
                }
            });
            XposedHelpers.callMethod(observable, "subscribe", obs);
            latch.await(20, TimeUnit.SECONDS);
            return code[0];
        } catch (Throwable t) {
            Log.i("[导] awaitWrite 异常: " + t);
            return -1;
        }
    }

    // ---------------- 时间工具 ----------------

    private static Calendar cal(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c;
    }

    private static int ymd(long ms) {
        Calendar c = cal(ms);
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100
                + c.get(Calendar.DAY_OF_MONTH);
    }

    private static long dayStartMs(int date) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(0);
        c.set(date / 10000, (date / 100) % 100 - 1, date % 100, 0, 0, 0);
        return c.getTimeInMillis();
    }

    private static int dayMin(long ms) {
        Calendar c = cal(ms);
        int h = c.get(Calendar.HOUR_OF_DAY);
        return (h < 20 ? h + 24 : h) * 60 + c.get(Calendar.MINUTE);
    }

    private static int sleepDate(long wakeMs) {
        Calendar c = cal(wakeMs);
        if (c.get(Calendar.HOUR_OF_DAY) >= 20) c.add(Calendar.DAY_OF_MONTH, 1);
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100
                + c.get(Calendar.DAY_OF_MONTH);
    }

    private static String tz() {
        return TimeZone.getDefault().getID();
    }

    // ---------------- 注册与诊断 ----------------

    private static void registerDiagReceiver() {
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Constants.ACTION_HEALTH_SYNC);
            f.addAction(Constants.ACTION_HEALTH_DIAG);
            f.addAction(Constants.ACTION_HEALTH_DEVICE);
            f.addAction(Constants.ACTION_HEALTH_RECORD);
            f.addAction(Constants.ACTION_HEALTH_PURGE_SLEEP);
            f.addAction(Constants.ACTION_HEALTH_HRV_FIX);
            BroadcastReceiver r = new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) {
                    String a = i.getAction();
                    if (Constants.ACTION_HEALTH_RECORD.equals(a)) {
                        // v0.6.3 数据通道：华为健康进程广播 -> OPPO 健康进程内队列
                        int uid = -1;
                        try { uid = getSentFromUid(); } catch (Throwable ignored) {}
                        if (!(uid == android.os.Process.myUid() || uidIsHuawei(c, uid))) return;
                        ingestBatch(i.getStringExtra("batch"));
                        Q.offer("drain");
                        return;
                    }
                    if (!Shared.debugToken(i)) return;
                    if (Constants.ACTION_HEALTH_SYNC.equals(a)) {
                        Log.i("[导] 收到 HEALTH_SYNC");
                        Q.offer("drain");
                    } else if (Constants.ACTION_HEALTH_DIAG.equals(a)) {
                        Q.offer("diag");
                    } else if (Constants.ACTION_HEALTH_PURGE_SLEEP.equals(a)) {
                        Log.i("[导] 收到 PURGE_SLEEP");
                        Q.offer("purge_sleep");
                    } else if (Constants.ACTION_HEALTH_HRV_FIX.equals(a)) {
                        Log.i("[卡] 收到 HEALTH_HRV_FIX");
                        Q.offer("hrvfix");
                    } else if (Constants.ACTION_HEALTH_DEVICE.equals(a)) {
                        String d = i.getStringExtra(Constants.EXTRA_DEVICE);
                        if (d != null && d.length() > 0) {
                            deviceId = d;
                            prefs().edit().putString("dev", d).commit();
                            Log.i("[导] deviceUniqueId 更新为 " + d);
                        }
                    }
                }
            };
            ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            Log.i("[导] 调试接收器已注册");
        } catch (Throwable t) {
            Log.i("[导] 调试接收器注册失败: " + t);
        }
    }

    /** 广播来源校验：发送方 UID 必须是华为健康 */
    private static boolean uidIsHuawei(Context c, int uid) {
        try {
            if (uid < 0) return false;
            String[] pkgs = c.getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if ("com.huawei.health".equals(p)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void diag() {
        StringBuilder sb = new StringBuilder("[导] 诊断:");
        sb.append(" api=").append(api != null ? "OK" : "null");
        sb.append(" insertOption=").append(cInsertOption != null);
        sb.append(" HeartRate=").append(cHeartRate != null);
        sb.append(" SpO2=").append(cSpo2 != null);
        sb.append(" Stress=").append(cStress != null);
        sb.append(" SportDataStat=").append(cSportDataStat != null);
        sb.append(" SportDataDetail=").append(cSportDataDetail != null);
        sb.append(" Sleep=").append(cSleep != null);
        sb.append(" SleepDataStat=").append(cSleepDataStat != null);
        sb.append(" Observer=").append(cObserver != null);
        sb.append(" ssoid=").append(usable(ssoid) ? ("长度" + ssoid.length()) : "无");
        sb.append(" dev=").append(deviceId);
        Log.i(sb.toString());
        int n = queryPending().size();
        Log.i("[导] 队列待处理: " + n + " 行");
        purgePrefs();
    }

    private static void purgePrefs() {
        try {
            SharedPreferences sp = prefs();
            int cutoff = ymd(System.currentTimeMillis()) - 400000;
            Map<String, ?> all = sp.getAll();
            int removed = 0;
            for (String k : all.keySet()) {
                if (k.startsWith("stp_")) {
                    String num = k.substring(4, 12);
                    try {
                        if (Integer.parseInt(num) < cutoff) {
                            sp.edit().remove(k).commit();
                            removed++;
                        }
                    } catch (Throwable ignored) {
                    }
                } else if (k.startsWith("day_") || k.startsWith("dayins_")) {
                    String num = k.substring(k.indexOf('_') + 1);
                    try {
                        if (num.length() >= 8 && Integer.parseInt(num.substring(0, 8)) < cutoff) {
                            sp.edit().remove(k).commit();
                            removed++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (removed > 0) Log.i("[导] 清理过期指纹 " + removed + " 条");
        } catch (Throwable t) {
            Log.i("[导] purgePrefs 异常: " + t);
        }
    }

    private static SharedPreferences prefs() {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static class Row {
        long id;
        int type;
        long s;
        long e;
        double v;
        String m;
    }
}
