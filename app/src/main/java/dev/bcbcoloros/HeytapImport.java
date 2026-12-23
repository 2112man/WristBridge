package dev.bcbcoloros;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/* JADX INFO: loaded from: classes2.dex */
final class HeytapImport {
    private static final String PREFS = "bcbx-health";
    private static final long SLEEP_GAP_MS = 1800000;
    private static Object api;
    private static Class<?> cDeleteOption;
    private static Class<?> cHeartRate;
    private static Class<?> cInsertOption;
    private static Class<?> cObserver;
    private static Class<?> cPhysStat;
    private static Class<?> cPhysStatus;
    private static Class<?> cSleep;
    private static Class<?> cSleepDataStat;
    private static Class<?> cSpo2;
    private static Class<?> cSportDataDetail;
    private static Class<?> cSportDataStat;
    private static Class<?> cStress;
    private static ClassLoader cl;
    private static volatile Context ctx;
    private static Handler main;
    private static SQLiteDatabase qdb;
    private static volatile String ssoid;
    private static final AtomicBoolean DONE = new AtomicBoolean(false);
    private static volatile String deviceId = "F8:3B:7E:0A:24:D3";
    private static final LinkedBlockingQueue<String> Q = new LinkedBlockingQueue<>();
    private static final Uri Q_PENDING = Uri.parse("content://dev.bcbcoloros.healthqueue/pending");
    private static final Uri Q_BUMP = Uri.parse("content://dev.bcbcoloros.healthqueue/bump");
    private static final Uri Q_DEL = Uri.parse("content://dev.bcbcoloros.healthqueue/del");
    private static final Uri BASE_URI = Uri.parse("content://dev.bcbcoloros.healthqueue");
    private static volatile int DBG_STATUS_LOG = 0;
    private static volatile int DBG_STAT_LOG = 0;
    private static volatile long lastIngestAt = 0L;
    private static volatile long lastWriteAt = 0L;

    private HeytapImport() {
    }

    static void hook(final XC_LoadPackage.LoadPackageParam lp) {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new Object[]{new XC_MethodHook() { // from class: dev.bcbcoloros.HeytapImport.1
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                if (HeytapImport.DONE.compareAndSet(false, true)) {
                    HeytapImport.ctx = (Context) p.thisObject;
                    HeytapImport.install(lp.classLoader);
                    StatusCenter.register(HeytapImport.ctx, "oppo_main");
                }
            }
        }});
    }

    static void hookDaemon(final XC_LoadPackage.LoadPackageParam lp) {
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new Object[]{new XC_MethodHook() { // from class: dev.bcbcoloros.HeytapImport.2
            protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                if (HeytapImport.DONE.compareAndSet(false, true)) {
                    HeytapImport.cl = lp.classLoader;
                    HeytapImport.hookHrvReadEnrich();
                    Log.i("[卡] 守护进程读时补齐 hook 安装完成 proc=" + lp.processName);
                    StatusCenter.register((Context) p.thisObject, "oppo_daemon");
                }
            }
        }});
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void install(ClassLoader l) {
        cl = l;
        main = new Handler(Looper.getMainLooper());
        resolve();
        hookSsoidObservers();
        deviceId = prefs().getString("dev", "F8:3B:7E:0A:24:D3");
        qdbInit();
        fixCalPrefs();
        registerDiagReceiver();
        hookHrvReadEnrich();
        startWorker();
        ConfigCenter.addListener(new Runnable() {
            public void run() {
                if (ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH)) Q.offer("drain");
            }
        });
        Log.i("[导] 安装完成 api=" + (api != null ? "OK" : "null") + " deviceUniqueId=" + deviceId);
        Q.offer("drain");
        Q.offer("diag");
        try {
            Intent rq = new Intent(Constants.ACTION_HEALTH_RESYNC);
            rq.setPackage("com.huawei.health");
            rq.putExtra("tk", Constants.HEALTH_TK);
            Shared.broadcast(ctx, rq);
        } catch (Throwable ignored) {
        }
    }

    private static void fixCalPrefs() {
        char c;
        try {
            SharedPreferences sp = prefs();
            char c2 = 0;
            if (sp.getBoolean("cal_fixed_v064", false)) {
                return;
            }
            Map<String, ?> all = sp.getAll();
            SharedPreferences.Editor ed = sp.edit();
            int n = 0;
            for (Map.Entry<String, ?> en : all.entrySet()) {
                String k = en.getKey();
                if (k.startsWith("day_")) {
                    Object v = en.getValue();
                    if (v instanceof String) {
                        String[] p = ((String) v).split(",");
                        if (p.length >= 3) {
                            try {
                                long cal = Long.parseLong(p[2]);
                                if (cal <= 50000000) {
                                    c = c2;
                                } else {
                                    c = c2;
                                    try {
                                        ed.putString(k, p[c] + "," + p[1] + "," + (cal / 1000));
                                        ed.remove("dayins_" + k.substring(4));
                                        n++;
                                    } catch (Throwable th) {
                                    }
                                }
                            } catch (Throwable th2) {
                                c = c2;
                            }
                            c2 = c;
                        }
                    }
                }
            }
            ed.putBoolean("cal_fixed_v064", true);
            ed.commit();
            if (n > 0) {
                Log.i("[导] 修复历史热量累计 " + n + " 天");
            }
        } catch (Throwable t) {
            Log.i("[导] fixCalPrefs 异常: " + t);
        }
    }

    private static void resolve() {
        try {
            api = XposedHelpers.callStaticMethod(find("com.heytap.databaseengine.api.SportHealthDataAPI"), "getInstance", new Object[0]);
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
        } catch (Throwable t2) {
            Log.i("[导] Observer 类加载失败: " + t2);
        }
    }

    private static Class<?> find(String name) {
        try {
            return XposedHelpers.findClassIfExists(name, cl);
        } catch (Throwable th) {
            return null;
        }
    }

    private static void hookSsoidObservers() {
        try {
            Class<?> dro = find("com.heytap.databaseengine.option.DataReadOption");
            if (dro != null) {
                XposedHelpers.findAndHookMethod(dro, "setSsoid", new Object[]{String.class, new XC_MethodHook() { // from class: dev.bcbcoloros.HeytapImport.3
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        Object a = p.args[0];
                        if (a instanceof String) {
                            HeytapImport.noteSsoid((String) a);
                        }
                    }
                }});
            }
        } catch (Throwable t) {
            Log.i("[导] setSsoid 观察 hook 失败: " + t);
        }
        try {
            Class<?> au = find("com.heytap.databaseengineservice.store.AccountUtil");
            if (au != null) {
                XposedBridge.hookAllMethods(au, "getSsoid", new XC_MethodHook() { // from class: dev.bcbcoloros.HeytapImport.4
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        Object r = p.getResult();
                        if (r instanceof String) {
                            HeytapImport.noteSsoid((String) r);
                        }
                    }
                });
            }
        } catch (Throwable t2) {
            Log.i("[导] AccountUtil 观察 hook 失败: " + t2);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void noteSsoid(String s) {
        if (usable(s) && !s.equals(ssoid)) {
            ssoid = s;
            Log.i("[导] 观察到 ssoid（长度 " + s.length() + "）");
        }
    }

    private static String readSsoid() {
        Object inst;
        Object inst2;
        Class<?> c = find("com.heytap.health.account.impl.manager.o");
        try {
            if (c != null && (inst2 = c.getField("m").get(null)) != null) {
                Object v = XposedHelpers.callMethod(inst2, "getSsoid", new Object[0]);
                if ((v instanceof String) && usable((String) v)) {
                    return (String) v;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> c2 = find("com.heytap.databaseengineservice.store.AccountUtil");
            if (c2 != null && (inst = c2.getField("INSTANCE").get(null)) != null) {
                Object v2 = XposedHelpers.callMethod(inst, "getSsoid", new Object[0]);
                if ((v2 instanceof String) && usable((String) v2)) {
                    return (String) v2;
                }
            }
        } catch (Throwable th) {
        }
        return null;
    }

    private static boolean usable(String s) {
        return s != null && s.length() > 0 && s.length() <= 512 && !"com.heytap.health".equals(s);
    }

    private static String ensureSsoid() {
        if (usable(ssoid)) {
            return ssoid;
        }
        String s = readSsoid();
        if (usable(s)) {
            ssoid = s;
            Log.i("[导] ssoid 已获取（长度 " + s.length() + "）");
        }
        return ssoid;
    }

    private static void qdbInit() {
        try {
            qdb = ctx.openOrCreateDatabase("bcbx_import.db", 0, null);
            qdb.execSQL("CREATE TABLE IF NOT EXISTS queue(_id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,type INTEGER,payload TEXT,state INTEGER DEFAULT 0)");
            qdb.execSQL("CREATE TABLE IF NOT EXISTS processed_seq(seq INTEGER PRIMARY KEY,ts INTEGER)");
            qdb.execSQL("DELETE FROM processed_seq WHERE ts < ?", new Object[]{Long.valueOf(System.currentTimeMillis() - 30L * 86400000L)});
        } catch (Throwable t) {
            Log.i("[导] qdb 初始化失败: " + t);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static boolean ingestBatch(String batch, long seq) {
        if (batch == null || batch.length() == 0) return false;
        boolean txn = false;
        try {
            JSONArray arr = new JSONArray(batch);
            if (qdb == null) qdbInit();
            if (qdb == null) return false;
            qdb.beginTransaction();
            txn = true;
            // 重播是常态（ACK 丢失/定时重发）：同一 seq 只能入队一次，但重复到达仍要再次回 ACK。
            if (seq > 0) {
                Cursor c = qdb.rawQuery("SELECT 1 FROM processed_seq WHERE seq=?", new String[]{String.valueOf(seq)});
                boolean seen = c.moveToFirst();
                c.close();
                if (seen) {
                    qdb.setTransactionSuccessful();
                    qdb.endTransaction();
                    txn = false;
                    Log.i("[导] 重复批次 seq=" + seq + " 已在队列/已处理，跳过入队");
                    return true;
                }
            }
            int n = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    qdb.execSQL("INSERT INTO queue(ts,type,payload,state) VALUES(?,?,?,0)",
                            new Object[]{Long.valueOf(System.currentTimeMillis()), Integer.valueOf(o.optInt("t", 0)), o.toString()});
                    n++;
                }
            }
            if (seq > 0) {
                qdb.execSQL("INSERT OR REPLACE INTO processed_seq(seq,ts) VALUES(?,?)",
                        new Object[]{Long.valueOf(seq), Long.valueOf(System.currentTimeMillis())});
            }
            qdb.setTransactionSuccessful();
            qdb.endTransaction();
            txn = false;
            lastIngestAt = System.currentTimeMillis();
            Log.i("[导] 收到批次 " + n + " 条 seq=" + seq + "（累计待处理 " + pendingCount() + "）");
            return true;
        } catch (Throwable t) {
            Log.i("[导] ingestBatch 失败 seq=" + seq + ": " + t);
            if (txn) {
                try { qdb.endTransaction(); } catch (Throwable ignored) {}
            }
            return false;
        }
    }

    private static int pendingCount() {
        Cursor c = null;
        int i = 0;
        try {
            try {
                if (qdb == null) {
                    if (0 != 0) {
                        try {
                            c.close();
                        } catch (Throwable th) {
                        }
                    }
                    return 0;
                }
                c = qdb.rawQuery("SELECT count(*) FROM queue WHERE state<5", null);
                if (c.moveToFirst()) {
                    i = c.getInt(0);
                    if (c != null) {
                        try {
                            c.close();
                        } catch (Throwable th2) {
                        }
                    }
                    return i;
                }
                if (c != null) {
                    c.close();
                }
            } catch (Throwable th3) {
                if (c != null) {
                    c.close();
                }
            }
        } catch (Throwable th4) {
        }
        return i;
    }

    private static List<Row> queryPending() {
        List<Row> out = new ArrayList<>();
        Cursor c = null;
        try {
            try {
                if (qdb == null) {
                    qdbInit();
                }
                if (qdb == null) {
                    if (0 != 0) {
                        try {
                            c.close();
                        } catch (Throwable th) {
                        }
                    }
                    return out;
                }
                // bump() 会把失败行置为 state=1..4，必须继续取出重试；到 state>=5 才由 bump 丢弃。
                c = qdb.rawQuery("SELECT _id, ts, type, payload FROM queue WHERE state<5 ORDER BY state, _id LIMIT 400", null);
                int iId = c.getColumnIndex("_id");
                int iType = c.getColumnIndex("type");
                int iPayload = c.getColumnIndex("payload");
                while (c.moveToNext()) {
                    try {
                        JSONObject o = new JSONObject(c.getString(iPayload));
                        Row r = new Row();
                        r.id = c.getLong(iId);
                        r.type = o.optInt("t", c.getInt(iType));
                        r.s = o.optLong("s", 0L);
                        r.e = o.optLong("e", r.s);
                        r.v = o.optDouble("v", 0.0d);
                        r.m = o.optString("m", null);
                        out.add(r);
                    } catch (Throwable th2) {
                        long id = c.getLong(iId);
                        del(one(id));
                    }
                }
                if (c != null) {
                    c.close();
                }
            } catch (Throwable t) {
                try {
                    Log.i("[导] 读队列失败: " + t);
                    if (c != null) {
                        c.close();
                    }
                } catch (Throwable th3) {
                    if (c != null) {
                        try {
                            c.close();
                        } catch (Throwable th4) {
                        }
                    }
                    throw th3;
                }
            }
        } catch (Throwable th5) {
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
        List<Long> l = new ArrayList<>(1);
        l.add(Long.valueOf(id));
        return l;
    }

    private static void mutate(String op, List<Long> ids) {
        if (ids.isEmpty()) {
            return;
        }
        try {
            if (qdb == null) {
                qdbInit();
            }
            if (qdb == null) {
                return;
            }
            StringBuilder in = new StringBuilder();
            Object[] args = new Object[ids.size()];
            for (int i = 0; i < ids.size(); i++) {
                if (i > 0) {
                    in.append(',');
                }
                in.append('?');
                args[i] = ids.get(i);
            }
            if ("bump".equals(op)) {
                qdb.execSQL("UPDATE queue SET state=state+1 WHERE _id IN (" + ((Object) in) + ")", args);
                qdb.execSQL("DELETE FROM queue WHERE state>=5");
            } else {
                qdb.execSQL("DELETE FROM queue WHERE _id IN (" + ((Object) in) + ")", args);
            }
        } catch (Throwable t) {
            Log.i("[导] mutate 失败: " + t);
        }
    }

    private static void startWorker() {
        Thread t = new Thread(new Runnable() { // from class: dev.bcbcoloros.HeytapImport.5
            /* JADX INFO: Infinite loop detected, blocks: 42, insns: 0 */
            @Override // java.lang.Runnable
            public void run() {
                while (true) {
                    try {
                        String cmd = (String) HeytapImport.Q.poll(20L, TimeUnit.SECONDS);
                        if (cmd == null) {
                            HeytapImport.drain();
                        } else if ("drain".equals(cmd)) {
                            HeytapImport.drain();
                        } else if ("purge_sleep".equals(cmd)) {
                            HeytapImport.purgeSleep();
                        } else if ("diag".equals(cmd)) {
                            HeytapImport.diag();
                        } else if ("hrvfix".equals(cmd)) {
                            HeytapImport.hrvFix();
                        }
                    } catch (Throwable t2) {
                        Log.i("[导] worker 异常: " + t2);
                        try {
                            Thread.sleep(5000L);
                        } catch (InterruptedException e) {
                        }
                    }
                }
            }
        }, "bcbx-import");
        t.setDaemon(true);
        t.start();
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void drain() {
        try {
            if (!ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH)) return;
            if (api != null && cInsertOption != null) {
                String ss = ensureSsoid();
                if (!usable(ss)) {
                    Log.i("[导] 无有效 ssoid（请确认已登录），等待观察");
                    return;
                }
                autoHrvFix(ss);
                List<Row> rows = queryPending();
                List<Row> stepRows = new ArrayList<>();
                List<Row> sleepRows = new ArrayList<>();
                List<Row> direct = new ArrayList<>();
                if (!rows.isEmpty()) {
                    Log.i("[导] drain 开始，队列 " + rows.size() + " 行");
                    for (Row r : rows) {
                        int t = r.type;
                        if (t == 2 || t == 3 || t == 4) {
                            stepRows.add(r);
                        } else if (t < 22101 || t > 22107) {
                            direct.add(r);
                        } else {
                            sleepRows.add(r);
                        }
                    }
                    handleDirect(direct, ss);
                    handleSteps(stepRows, ss);
                }
                // 即使队列为空也要扫描睡眠缓冲，否则最后一夜要等到下一条新数据到来才会定稿。
                handleSleep(sleepRows, ss);
                if (pendingCount() > 0) {
                    Q.offer("drain");
                }
                return;
            }
            Log.i("[导] API 未就绪，等待下次");
        } catch (Throwable t2) {
            Log.i("[导] drain 异常: " + t2);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void purgeSleep() {
        try {
            if (api != null && cDeleteOption != null) {
                String ss = ensureSsoid();
                if (usable(ss)) {
                    long now = System.currentTimeMillis();
                    purgeTable(1010, ss, 0L, now + 86400000);
                    purgeTable(1011, ss, 0L, now + 86400000);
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
                    return;
                }
                return;
            }
            Log.i("[导] purgeSleep: API 未就绪 deleteOption=" + (cDeleteOption != null));
        } catch (Throwable t) {
            Log.i("[导] purgeSleep 异常: " + t);
        }
    }

    private static int purgeTable(int table, String ss, long start, long end) {
        try {
            Object opt = cDeleteOption.newInstance();
            XposedHelpers.callMethod(opt, "setDataTable", new Object[]{Integer.valueOf(table)});
            XposedHelpers.callMethod(opt, "setSsoid", new Object[]{ss});
            XposedHelpers.callMethod(opt, "setDeviceUniqueId", new Object[]{deviceId});
            XposedHelpers.callMethod(opt, "setStartTime", new Object[]{Long.valueOf(start)});
            XposedHelpers.callMethod(opt, "setEndTime", new Object[]{Long.valueOf(end)});
            Object obs = XposedHelpers.callMethod(api, "deleteSportHealthData", new Object[]{opt});
            int code = awaitWrite(obs);
            Log.i("[导] 表" + table + " 删除完成 code=" + code);
            return code;
        } catch (Throwable t) {
            Log.i("[导] purgeTable 失败 table=" + table + ": " + t);
            return -1;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static int hrvScore(double hrv) {
        int s = (int) Math.round(hrv);
        if (s < 1) {
            s = 1;
        }
        if (s > 100) {
            return 100;
        }
        return s;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static int hrvState(int score) {
        if (score < 25) {
            return 1;
        }
        if (score < 50) {
            return 2;
        }
        return score < 75 ? 3 : 4;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void hookHrvReadEnrich() {
        int hooked = 0;
        try {
            Class<?> cStatus = find("com.heytap.databaseengineservice.store.business.physicalmental.PhysicalMentalStore");
            if (cStatus != null) {
                XposedBridge.hookAllMethods(cStatus, "d", new XC_MethodHook() { // from class: dev.bcbcoloros.HeytapImport.6
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        try {
                            Object res = p.getResult();
                            if (res instanceof List) {
                                List<?> list = (List) res;
                                int filled = 0;
                                int lastVal = 0;
                                int lastStress = 0;
                                int lastState = 0;
                                for (Object o : list) {
                                    if (o != null && "PhysicalMentalStatus".equals(o.getClass().getSimpleName())) {
                                        int value = ((Integer) XposedHelpers.callMethod(o, "getValue", new Object[0])).intValue();
                                        int stress = ((Integer) XposedHelpers.callMethod(o, "getStress", new Object[0])).intValue();
                                        int state = ((Integer) XposedHelpers.callMethod(o, "getStressState", new Object[0])).intValue();
                                        int sc = HeytapImport.hrvScore(value);
                                        if (stress <= 0) {
                                            XposedHelpers.callMethod(o, "setStress", new Object[]{Integer.valueOf(sc)});
                                            filled++;
                                        }
                                        if (state <= 0) {
                                            XposedHelpers.callMethod(o, "setStressState", new Object[]{Integer.valueOf(HeytapImport.hrvState(sc))});
                                        }
                                        lastVal = value;
                                        lastStress = sc;
                                        lastState = HeytapImport.hrvState(sc);
                                    }
                                }
                                if (filled > 0 && HeytapImport.DBG_STATUS_LOG < 5) {
                                    HeytapImport.DBG_STATUS_LOG++;
                                    Log.i("[卡] 读补齐 status n=" + list.size() + " filled=" + filled + " 末点 value=" + lastVal + " stress=" + lastStress + " state=" + lastState);
                                }
                            }
                        } catch (Throwable t) {
                            if (HeytapImport.DBG_STATUS_LOG < 5) {
                                HeytapImport.DBG_STATUS_LOG++;
                                Log.i("[卡] 读补齐 status 异常: " + t);
                            }
                        }
                    }
                });
                hooked = 0 + 1;
            }
            Class<?> cStat = find("com.heytap.databaseengineservice.store.business.physicalmental.PhysicalMentalStatStore");
            if (cStat != null) {
                XposedBridge.hookAllMethods(cStat, "d", new XC_MethodHook() { // from class: dev.bcbcoloros.HeytapImport.7
                    protected void afterHookedMethod(XC_MethodHook.MethodHookParam p) {
                        try {
                            Object res = p.getResult();
                            if (res instanceof List) {
                                List<?> list = (List) res;
                                int filled = 0;
                                for (Object o : list) {
                                    if (o != null && "PhysicalMentalStat".equals(o.getClass().getSimpleName())) {
                                        int avgHrv = ((Integer) XposedHelpers.callMethod(o, "getAvgHrv", new Object[0])).intValue();
                                        int avgStress = ((Integer) XposedHelpers.callMethod(o, "getAvgStress", new Object[0])).intValue();
                                        int state = ((Integer) XposedHelpers.callMethod(o, "getStressState", new Object[0])).intValue();
                                        if (avgHrv > 0) {
                                            int sc = HeytapImport.hrvScore(avgHrv);
                                            if (avgStress <= 0) {
                                                XposedHelpers.callMethod(o, "setAvgStress", new Object[]{Integer.valueOf(sc)});
                                                filled++;
                                            }
                                            if (state <= 0) {
                                                XposedHelpers.callMethod(o, "setStressState", new Object[]{Integer.valueOf(HeytapImport.hrvState(sc))});
                                            }
                                        }
                                    }
                                }
                                if (filled > 0 && HeytapImport.DBG_STAT_LOG < 5) {
                                    HeytapImport.DBG_STAT_LOG++;
                                    Log.i("[卡] 读补齐 stat n=" + list.size() + " filled=" + filled);
                                }
                            }
                        } catch (Throwable t) {
                            if (HeytapImport.DBG_STAT_LOG < 5) {
                                HeytapImport.DBG_STAT_LOG++;
                                Log.i("[卡] 读补齐 stat 异常: " + t);
                            }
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

    /* JADX INFO: Access modifiers changed from: private */
    /* JADX WARN: Multi-variable type inference failed */
    /* JADX WARN: Unreachable blocks removed: 1, instructions: 1 */
    private static boolean hrvFix() {
        try {
            if (api == null || cPhysStat == null) {
                Log.i("[卡] hrvFix: API/模型未就绪 api=" + (api != null) + " stat=" + (cPhysStat != null));
                return false;
            }
            String ss = ensureSsoid();
            if (!usable(ss)) {
                Log.i("[卡] hrvFix: 无有效 ssoid");
                return false;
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
            boolean readFailed = false;
            for (int d = 0; d <= 30; d++) {
                long ds = today0 - d * 86400000L;
                long de = ds + 86400000L - 1;
                List<Object> list = readTable(Constants.T_HRV, ss, ds, de, 0);
                if (list == null) { readFailed = true; continue; }
                if (list.isEmpty()) continue;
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
                return true; // 没有可修复数据不算失败，避免每个 drain 都重复全量扫描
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
            if (readFailed) Log.i("[卡] hrvFix 有日期读取超时，本次不写一次性标记");
            return !readFailed && ok == acc.size();
        } catch (Throwable t) {
            Log.i("[卡] hrvFix 异常: " + t);
            return false;
        }
    }

    private static void autoHrvFix(String ss) {
        try {
            SharedPreferences sp = prefs();
            if (!sp.getBoolean("hrvfix_v093", false) && api != null && cPhysStat != null) {
                Log.i("[卡] 首次启动自动执行 hrvFix");
                if (hrvFix()) {
                    sp.edit().putBoolean("hrvfix_v093", true).commit();
                }
            }
        } catch (Throwable t) {
            Log.i("[卡] autoHrvFix 异常: " + t);
        }
    }

    private static List<Object> readTable(int table, String ss, long start, long end, int count) {
        final List<Object> out = new ArrayList<>();
        try {
            Class<?> cReadOpt = find("com.heytap.databaseengine.option.DataReadOption");
            if (cReadOpt != null && cObserver != null) {
                Object opt = cReadOpt.newInstance();
                XposedHelpers.callMethod(opt, "setDataTable", new Object[]{Integer.valueOf(table)});
                XposedHelpers.callMethod(opt, "setSsoid", new Object[]{ss});
                XposedHelpers.callMethod(opt, "setStartTime", new Object[]{Long.valueOf(start)});
                XposedHelpers.callMethod(opt, "setEndTime", new Object[]{Long.valueOf(end)});
                if (count > 0) {
                    XposedHelpers.callMethod(opt, "setCount", new Object[]{Integer.valueOf(count)});
                }
                Object observable = XposedHelpers.callMethod(api, "readSportHealthData", new Object[]{opt});
                final CountDownLatch latch = new CountDownLatch(1);
                Object obs = Proxy.newProxyInstance(cl, new Class[]{cObserver}, new InvocationHandler() { // from class: dev.bcbcoloros.HeytapImport.8
                    @Override // java.lang.reflect.InvocationHandler
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        String n = method.getName();
                        if ("onNext".equals(n)) {
                            try {
                                Object bean = args[0];
                                int code = ((Integer) XposedHelpers.callMethod(bean, "getErrorCode", new Object[0])).intValue();
                                Object obj = XposedHelpers.callMethod(bean, "getObj", new Object[0]);
                                if (code != 0 || !(obj instanceof List)) {
                                    return null;
                                }
                                out.addAll((List) obj);
                                return null;
                            } catch (Throwable th) {
                                return null;
                            }
                        }
                        if ("onError".equals(n) || "onComplete".equals(n)) {
                            latch.countDown();
                            return null;
                        }
                        return null;
                    }
                });
                XposedHelpers.callMethod(observable, "subscribe", new Object[]{obs});
                if (!latch.await(20L, TimeUnit.SECONDS)) {
                    Log.i("[卡] readTable 超时 table=" + table + " 已收 " + out.size() + " 条");
                    return null; // 超时不返回半截结果，避免 hrvFix 用不完整数据覆盖 1074
                }
                return out;
            }
            return null;
        } catch (Throwable t) {
            Log.i("[卡] readTable 异常 table=" + table + ": " + t);
            return null;
        }
    }

    private static void handleDirect(List<Row> rows, String ss) {
        if (rows.isEmpty()) {
            return;
        }
        List<Object> hr = new ArrayList<>();
        List<Long> idsHr = new ArrayList<>();
        List<Object> spo2 = new ArrayList<>();
        List<Long> idsSpo2 = new ArrayList<>();
        List<Object> stress = new ArrayList<>();
        List<Long> idsStress = new ArrayList<>();
        List<Object> hrv = new ArrayList<>();
        List<Long> idsHrv = new ArrayList<>();
        List<Row> hrvRows = new ArrayList<>();
        for (Row r : rows) {
            try {
                if (r.type == 2002 || r.type == 2018 || r.type == 2105) {
                    if (r.v < 40.0d || r.v > 220.0d) {
                        del(one(r.id));
                    } else {
                        hr.add(buildHr(r, ss));
                        idsHr.add(Long.valueOf(r.id));
                    }
                } else if (r.type == 2103) {
                    if (r.v < 60.0d || r.v > 100.0d) {
                        del(one(r.id));
                    } else {
                        spo2.add(buildSpo2(r, ss));
                        idsSpo2.add(Long.valueOf(r.id));
                    }
                } else if (r.type == 2034) {
                    if (r.v < 1.0d || r.v > 100.0d) {
                        del(one(r.id));
                    } else {
                        stress.add(buildStress(r, ss));
                        idsStress.add(Long.valueOf(r.id));
                    }
                } else if (r.type != 500044) {
                    del(one(r.id));
                } else if (r.v < 1.0d || r.v > 200.0d) {
                    del(one(r.id));
                } else {
                    hrv.add(buildHrv(r, ss));
                    idsHrv.add(Long.valueOf(r.id));
                    hrvRows.add(r);
                }
            } catch (Throwable t) {
                Log.i("[导] 直接点构建失败 type=" + r.type + ": " + t);
                bump(one(r.id));
            }
        }
        insertBatch(1008, hr, idsHr);
        insertBatch(1014, spo2, idsSpo2);
        insertBatch(1017, stress, idsStress);
        boolean hrvSaved = insertBatch(1073, hrv, idsHrv);
        // 1073 失败时不计入 hrvstat_，否则重试会重复累计、日统计虚高。
        if (hrvSaved && !hrvRows.isEmpty()) {
            updateHrvStats(hrvRows, ss);
        }
    }

    private static Object buildHrv(Row r, String ss) throws Exception {
        Object o = cPhysStatus.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", new Object[]{ss});
        XposedHelpers.callMethod(o, "setDataClient", new Object[]{deviceId});
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", new Object[]{Long.valueOf(r.s)});
        XposedHelpers.callMethod(o, "setType", new Object[]{0});
        XposedHelpers.callMethod(o, "setValue", new Object[]{Integer.valueOf((int) Math.round(r.v))});
        int sc = hrvScore(r.v);
        XposedHelpers.callMethod(o, "setStress", new Object[]{Integer.valueOf(sc)});
        XposedHelpers.callMethod(o, "setStressState", new Object[]{Integer.valueOf(hrvState(sc))});
        XposedHelpers.callMethod(o, "setDisplay", new Object[]{1});
        return o;
    }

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
        double[] out = {0.0d, 0.0d, 0.0d, 0.0d};
        try {
            String s = sp.getString("hrvstat_" + date, null);
            if (s == null) {
                return out;
            }
            String[] p = s.split(",");
            if (p.length >= 4) {
                out[0] = Double.parseDouble(p[0]);
                out[1] = Double.parseDouble(p[1]);
                out[2] = Double.parseDouble(p[2]);
                out[3] = Double.parseDouble(p[3]);
            }
        } catch (Throwable th) {
        }
        return out;
    }

    private static Object buildHr(Row r, String ss) throws Exception {
        Object o = cHeartRate.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", new Object[]{ss});
        XposedHelpers.callMethod(o, "setDeviceUniqueId", new Object[]{deviceId});
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", new Object[]{Long.valueOf(r.s)});
        XposedHelpers.callMethod(o, "setDisplay", new Object[]{1});
        XposedHelpers.callMethod(o, "setSyncStatus", new Object[]{0});
        XposedHelpers.callMethod(o, "setHeartRateType", new Object[]{Integer.valueOf(r.type == 2105 ? 5 : 0)});
        XposedHelpers.callMethod(o, "setHeartRateValue", new Object[]{Integer.valueOf((int) Math.round(r.v))});
        XposedHelpers.callMethod(o, "setReliability", new Object[]{1});
        return o;
    }

    private static Object buildSpo2(Row r, String ss) throws Exception {
        Object o = cSpo2.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", new Object[]{ss});
        XposedHelpers.callMethod(o, "setDeviceUniqueId", new Object[]{deviceId});
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", new Object[]{Long.valueOf(r.s)});
        XposedHelpers.callMethod(o, "setDisplay", new Object[]{1});
        XposedHelpers.callMethod(o, "setSyncStatus", new Object[]{0});
        XposedHelpers.callMethod(o, "setBloodOxygenSaturationType", new Object[]{10});
        XposedHelpers.callMethod(o, "setBloodOxygenSaturationValue", new Object[]{Integer.valueOf((int) Math.round(r.v))});
        return o;
    }

    private static Object buildStress(Row r, String ss) throws Exception {
        Object o = cStress.newInstance();
        XposedHelpers.callMethod(o, "setSsoid", new Object[]{ss});
        XposedHelpers.callMethod(o, "setDeviceUniqueId", new Object[]{deviceId});
        XposedHelpers.callMethod(o, "setDataCreatedTimestamp", new Object[]{Long.valueOf(r.s)});
        XposedHelpers.callMethod(o, "setDisplay", new Object[]{1});
        XposedHelpers.callMethod(o, "setSyncStatus", new Object[]{0});
        XposedHelpers.callMethod(o, "setStressType", new Object[]{0});
        XposedHelpers.callMethod(o, "setStressValue", new Object[]{Integer.valueOf((int) Math.round(r.v))});
        return o;
    }

    private static void handleSteps(List<Row> rows, String ss) {
        if (rows.isEmpty()) {
            return;
        }
        SharedPreferences sp = prefs();
        Map<Integer, List<Row>> byDate = new HashMap<>();
        for (Row r : rows) {
            Integer d = Integer.valueOf(ymd(r.s));
            List<Row> l = byDate.get(d);
            if (l == null) {
                l = new ArrayList<>();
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
            Set<String> seenFp = new HashSet<String>();
            long addSteps = 0, addDist = 0, addCal = 0;
            for (Row r : rows) {
                if (r.v <= 0) { del(one(r.id)); continue; }
                long minuteStart = r.s - r.s % 60000L;
                String fp = "stp_" + date + "_" + r.type + "_" + minuteStart;
                // 同一批里也可能有重复分钟；只查 SharedPreferences 看不到本批尚未落盘的指纹。
                if (sp.contains(fp) || !seenFp.add(fp)) { del(one(r.id)); continue; }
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
                        addSteps += Math.min(350, val); // 与写入明细的步数上限保持一致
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

    private static void insertDayStat(SharedPreferences sp, int date, long steps, long dist, long cal, String ss) {
        Throwable t = null;
        try {
            String insK = "dayins_" + date;
            try {
                String last = sp.getString(insK, null);
                String now = steps + "," + dist + "," + cal;
                if (now.equals(last)) {
                    return;
                }
                Object o = cSportDataStat.newInstance();
                XposedHelpers.callMethod(o, "setSsoid", new Object[]{ss});
                XposedHelpers.callMethod(o, "setDeviceUniqueId", new Object[]{deviceId});
                XposedHelpers.callMethod(o, "setDate", new Object[]{Integer.valueOf(date)});
                XposedHelpers.callMethod(o, "setSportMode", new Object[]{-3});
                XposedHelpers.callMethod(o, "setTotalSteps", new Object[]{Integer.valueOf((int) steps)});
                XposedHelpers.callMethod(o, "setTimezone", new Object[]{tz()});
                XposedHelpers.callMethod(o, "setTotalCalories", new Object[]{Long.valueOf(cal)});
                XposedHelpers.callMethod(o, "setTotalDistance", new Object[]{Integer.valueOf((int) dist)});
                XposedHelpers.callMethod(o, "setTotalMoveAboutTimes", new Object[]{0});
                XposedHelpers.callMethod(o, "setSyncStatus", new Object[]{0});
                XposedHelpers.callMethod(o, "setUpdateTimestamp", new Object[]{Long.valueOf(dayStartMs(date))});
                List<Object> l = new ArrayList<>(1);
                l.add(o);
                int code = insertTable(1002, l);
                if (code != 0) {
                    Log.i("[导] 日汇总写入失败 code=" + code + " date=" + date);
                } else {
                    sp.edit().putString(insK, now).commit();
                    Log.i("[导] 日汇总写入成功 date=" + date + " steps=" + steps + " dist=" + dist + " cal=" + cal);
                    refreshTodayCache(date, steps);
                }
            } catch (Throwable th) {
                t = th;
                Log.i("[导] insertDayStat 异常: " + t);
            }
        } catch (Throwable th2) {
            t = th2;
        }
    }

    private static long[] readDay(SharedPreferences sp, String k) {
        long[] out = {0, 0, 0};
        String s = sp.getString(k, null);
        if (s == null) {
            return out;
        }
        try {
            String[] p = s.split(",");
            if (p.length >= 3) {
                out[0] = Long.parseLong(p[0]);
                out[1] = Long.parseLong(p[1]);
                out[2] = Long.parseLong(p[2]);
            }
        } catch (Throwable th) {
        }
        return out;
    }

    private static void refreshTodayCache(int date, long steps) {
        try {
            if (date != ymd(System.currentTimeMillis())) {
                return;
            }
            ContentValues cv = new ContentValues();
            cv.put("step", Long.valueOf(steps));
            Uri u = Uri.parse("content://com.heytap.health.sporthealthprovider/self/sport");
            ctx.getContentResolver().update(u, cv, null, null);
            Log.i("[导] 已刷新当天步数缓存 steps=" + steps);
        } catch (Throwable t) {
            Log.i("[导] 缓存刷新失败（不影响入库）: " + t);
        }
    }

    private static void handleSleep(List<Row> rows, String ss) {
        SharedPreferences sp = prefs();
        for (Row r : rows) {
            try {
                if (r.e <= r.s) {
                    del(one(r.id));
                } else {
                    long nightKey = ymd(r.s - 43200000L);
                    appendSeg(sp, nightKey, r);
                    del(one(r.id));
                }
            } catch (Throwable t) {
                Log.i("[导] 睡眠段入缓冲失败: " + t);
                bump(one(r.id));
            }
        }
        long now = System.currentTimeMillis();
        Map<String, ?> all = sp.getAll();
        for (Map.Entry<String, ?> en : all.entrySet()) {
            String k = en.getKey();
            if (k == null || !k.startsWith("slpn_")) {
                continue;
            }
            try {
                long nightStart = Long.parseLong(k.substring(5));
                String json = (String) en.getValue();
                if (json == null) {
                    continue;
                }
                JSONArray segs = new JSONArray(json);
                if (segs.length() == 0) {
                    continue;
                }
                long lastEnd = 0;
                long minStart = Long.MAX_VALUE;
                boolean hasAwake = false;
                for (int i = 0; i < segs.length(); i++) {
                    JSONArray a = segs.getJSONArray(i);
                    long s0 = a.getLong(0);
                    long e0 = a.getLong(1);
                    if (e0 > lastEnd) {
                        lastEnd = e0;
                    }
                    if (s0 < minStart) {
                        minStart = s0;
                    }
                    if (mapStage(a.getInt(2)) == 5) {
                        hasAwake = true;
                    }
                }
                long quiet = now - lastEnd;
                if (sp.contains("slp_" + nightStart)) {
                    long writtenEnd = sp.getLong("slp_end_" + nightStart, 0L);
                    if (lastEnd > writtenEnd + 60000L) {
                        Log.i("[导] 睡眠夜补全重写 night=" + nightStart + " 旧末=" + writtenEnd + " 新末=" + lastEnd);
                        int pc = purgeTable(1010, ss, minStart - 1000L, lastEnd + 60000L);
                        if (pc == 0) {
                            int d0 = (int) nightStart;
                            purgeTable(1011, ss, dayStartMs(d0) - 1, dayStartMs(d0) + 86400000L + 1);
                            int d1 = sleepDate(lastEnd);
                            if (d1 != d0) {
                                purgeTable(1011, ss, dayStartMs(d1) - 1, dayStartMs(d1) + 86400000L + 1);
                            }
                            sp.edit().remove("slpstate_" + nightStart).commit();
                            writeNight(sp, nightStart, segs, ss);
                        } else {
                            Log.i("[导] 睡眠夜重写跳过：旧数据删除失败 code=" + pc + " night=" + nightStart);
                        }
                    } else if (quiet > 345600000L) {
                        sp.edit().remove(k).commit();
                        Log.i("[导] 清理已定稿超时睡眠缓冲 key=" + nightStart);
                    }
                    continue;
                }
                int hourNow = hourOf(now);
                boolean morningWindow = hourNow >= 6 && hourNow < 22;
                if ((hasAwake && morningWindow && quiet > SLEEP_GAP_MS) || quiet > 21600000L) {
                    writeNight(sp, nightStart, segs, ss);
                } else if (quiet > 345600000L) {
                    sp.edit().remove(k).commit();
                    Log.i("[导] 丢弃超时睡眠缓冲 key=" + nightStart);
                }
            } catch (Throwable t) {
                Log.i("[导] 睡眠缓冲处理异常: " + t);
            }
        }
    }

    private static int hourOf(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(Calendar.HOUR_OF_DAY);
    }

    private static void appendSeg(SharedPreferences sp, long nightStart, Row r) {
        JSONArray segs;
        String k = "slpn_" + nightStart;
        String cur = sp.getString(k, null);
        if (cur == null) {
            segs = new JSONArray();
        } else {
            try {
                segs = new JSONArray(cur);
            } catch (JSONException e) {
                segs = new JSONArray();
            }
        }
        try {
            long s0 = r.s;
            long e0 = r.e;
            int tp0 = r.type;
            for (int i = 0; i < segs.length(); i++) {
                JSONArray x = segs.getJSONArray(i);
                if (x.getLong(0) == s0 && x.getLong(1) == e0 && x.getInt(2) == tp0) {
                    return;
                }
            }
        } catch (Throwable ignored) {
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
                return 2;
            case 22104:
                return 5;
            case 22105:
            default:
                return 4;
            case 22106:
                return 3;
        }
    }

    private static void writeNight(SharedPreferences sp, long nightStart, JSONArray segs, String ss) throws JSONException {
        Throwable t = null;
        JSONArray segs2;
        JSONArray segs3;
        long deepMin;
        try {
            JSONArray segs4 = sortSegs(segs);
            try {
                String phaseK = "slpstate_" + nightStart;
                String phase = sp.getString(phaseK, "none");
                long[] st = sleepStats(segs4);
                long e = st[0];
                long lightMin = st[1];
                long remMin = st[2];
                long wakeMin = st[3];
                long fallAsleepMs = st[4];
                long sleepOutMs = st[5];
                if ("rows".equals(phase)) {
                    segs3 = segs4;
                    deepMin = e;
                } else {
                    List<Object> rows = new ArrayList<>();
                    int n = segs4.length();
                    int i = 0;
                    while (true) {
                        long[] st2 = st;
                        int n2 = n;
                        if (i >= n2) {
                            break;
                        }
                        segs2 = segs4;
                        JSONArray a = segs4.getJSONArray(i);
                        int i2 = i;
                        try {
                            long s = a.getLong(0);
                            long e2 = a.getLong(1);
                            int mapped = mapStage(a.getInt(2));
                            long curT = s;
                            while (curT < e2) {
                                long deepMin2 = e;
                                long deepMin3 = e2;
                                long te = Math.min(curT + 60000, deepMin3);
                                Object o = cSleep.newInstance();
                                JSONArray a2 = a;
                                XposedHelpers.callMethod(o, "setSsoid", new Object[]{ss});
                                XposedHelpers.callMethod(o, "setDeviceUniqueId", new Object[]{deviceId});
                                XposedHelpers.callMethod(o, "setStartTimestamp", new Object[]{Long.valueOf(curT)});
                                XposedHelpers.callMethod(o, "setEndTimestamp", new Object[]{Long.valueOf(te)});
                                XposedHelpers.callMethod(o, "setSleepState", new Object[]{Integer.valueOf(mapped)});
                                XposedHelpers.callMethod(o, "setDisplay", new Object[]{1});
                                XposedHelpers.callMethod(o, "setSyncStatus", new Object[]{0});
                                XposedHelpers.callMethod(o, "setDataVersion", new Object[]{11});
                                List<Object> rows2 = rows;
                                rows2.add(o);
                                curT += 60000;
                                rows = rows2;
                                n2 = n2;
                                a = a2;
                                e2 = deepMin3;
                                e = deepMin2;
                            }
                            int n3 = n2;
                            long deepMin4 = e;
                            i = i2 + 1;
                            st = st2;
                            segs4 = segs2;
                            n = n3;
                            e = deepMin4;
                        } catch (Throwable th) {
                            Log.i("[导] writeNight 异常: " + th);
                            return;
                        }
                    }
                    segs3 = segs4;
                    deepMin = e;
                    List<Object> rows3 = rows;
                    int total = rows3.size();
                    int code = 0;
                    int from = 0;
                    while (from < total) {
                        List<Object> chunk = rows3.subList(from, Math.min(from + 200, total));
                        List<Object> rows4 = rows3;
                        code = insertTable(1010, new ArrayList(chunk));
                        if (code != 0) {
                            break;
                        }
                        from += 200;
                        rows3 = rows4;
                    }
                    if (code == 0) {
                        Log.i("[导] 睡眠段写入成功 " + total + " 行 night=" + nightStart);
                        sp.edit().putString(phaseK, "rows").commit();
                    } else {
                        Log.i("[导] 睡眠段写入失败 code=" + code + " 行数=" + total);
                        return;
                    }
                }
                if (!"stat".equals(phase)) {
                    Object o2 = cSleepDataStat.newInstance();
                    XposedHelpers.callMethod(o2, "setSsoid", new Object[]{ss});
                    XposedHelpers.callMethod(o2, "setDeviceUniqueId", new Object[]{deviceId});
                    XposedHelpers.callMethod(o2, "setDate", new Object[]{Integer.valueOf(sleepDate(sleepOutMs))});
                    XposedHelpers.callMethod(o2, "setFallAsleep", new Object[]{Long.valueOf(dayMin(fallAsleepMs))});
                    XposedHelpers.callMethod(o2, "setSleepOut", new Object[]{Long.valueOf(dayMin(sleepOutMs))});
                    XposedHelpers.callMethod(o2, "setTotalSleepTime", new Object[]{Long.valueOf(deepMin + lightMin + remMin)});
                    XposedHelpers.callMethod(o2, "setTotalDeepSleepTime", new Object[]{Long.valueOf(deepMin)});
                    XposedHelpers.callMethod(o2, "setTotalLightlySleepTime", new Object[]{Long.valueOf(lightMin)});
                    XposedHelpers.callMethod(o2, "setTotalRemTime", new Object[]{Long.valueOf(remMin)});
                    XposedHelpers.callMethod(o2, "setTotalWakeUpTime", new Object[]{Long.valueOf(wakeMin)});
                    XposedHelpers.callMethod(o2, "setSyncStatus", new Object[]{0});
                    XposedHelpers.callMethod(o2, "setTimezone", new Object[]{tz()});
                    List<Object> l = new ArrayList<>(1);
                    l.add(o2);
                    int code2 = insertTable(1011, l);
                    if (code2 != 0) {
                        Log.i("[导] 睡眠日统计写入失败 code=" + code2);
                        return;
                    }
                    Log.i("[导] 睡眠日统计写入成功 date=" + sleepDate(sleepOutMs) + " 总时长=" + (deepMin + lightMin + remMin) + "分");
                }
                long maxEnd = 0;
                for (int i = 0; i < segs4.length(); i++) {
                    long se = segs4.getJSONArray(i).getLong(1);
                    if (se > maxEnd) {
                        maxEnd = se;
                    }
                }
                sp.edit().putString("slp_" + nightStart, "1").putLong("slp_end_" + nightStart, maxEnd).remove(phaseK).commit();
            } catch (Throwable th2) {
                Log.i("[导] writeNight 异常: " + th2);
                segs2 = segs4;
            }
        } catch (Throwable th3) {
            Log.i("[导] writeNight 异常: " + th3);
            segs2 = segs;
        }
    }

    private static JSONArray sortSegs(JSONArray segs) {
        try {
            int n = segs.length();
            ArrayList<long[]> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                JSONArray a = segs.getJSONArray(i);
                list.add(new long[]{a.getLong(0), a.getLong(1), a.getInt(2)});
            }
            Collections.sort(list, new Comparator<long[]>() { // from class: dev.bcbcoloros.HeytapImport.9
                @Override // java.util.Comparator
                public int compare(long[] x, long[] y) {
                    if (x[0] < y[0]) {
                        return -1;
                    }
                    return x[0] > y[0] ? 1 : 0;
                }
            });
            JSONArray out = new JSONArray();
            for (int i2 = 0; i2 < list.size(); i2++) {
                long[] a2 = list.get(i2);
                JSONArray b = new JSONArray();
                b.put(a2[0]);
                b.put(a2[1]);
                b.put((int) a2[2]);
                out.put(b);
            }
            return out;
        } catch (Throwable th) {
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

    private static boolean insertBatch(int table, List<Object> models, List<Long> ids) {
        if (models.isEmpty()) {
            return true;
        }
        int code = insertTable(table, models);
        if (code == 0) {
            done(ids);
            lastWriteAt = System.currentTimeMillis();
            Log.i("[导] 表" + table + " 写入成功 " + models.size() + " 条");
            return true;
        } else {
            bump(ids);
            Log.i("[导] 表" + table + " 写入失败 code=" + code);
            return false;
        }
    }

    private static int insertTable(int table, List<Object> models) {
        try {
            Object opt = cInsertOption.newInstance();
            XposedHelpers.callMethod(opt, "setDataTable", new Object[]{Integer.valueOf(table)});
            XposedHelpers.callMethod(opt, "setDatas", new Object[]{models});
            Object observable = XposedHelpers.callMethod(api, "insertSportHealthData", new Object[]{opt});
            return awaitWrite(observable);
        } catch (Throwable t) {
            Log.i("[导] insertTable 异常 table=" + table + ": " + t);
            return -1;
        }
    }

    private static int awaitWrite(Object observable) {
        if (cObserver == null) {
            return -1;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final int[] code = {-1};
        try {
            Object obs = Proxy.newProxyInstance(cl, new Class[]{cObserver}, new InvocationHandler() { // from class: dev.bcbcoloros.HeytapImport.10
                @Override // java.lang.reflect.InvocationHandler
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    String n = method.getName();
                    if ("onSubscribe".equals(n)) {
                        return null;
                    }
                    if ("onNext".equals(n)) {
                        try {
                            Object bean = args[0];
                            code[0] = ((Integer) XposedHelpers.callMethod(bean, "getErrorCode", new Object[0])).intValue();
                        } catch (Throwable th) {
                        }
                        return null;
                    }
                    if ("onError".equals(n)) {
                        code[0] = -2;
                        latch.countDown();
                        return null;
                    }
                    if (!"onComplete".equals(n)) {
                        return null;
                    }
                    latch.countDown();
                    return null;
                }
            });
            XposedHelpers.callMethod(observable, "subscribe", new Object[]{obs});
            if (!latch.await(20L, TimeUnit.SECONDS)) {
                Log.i("[导] 等写入回调超时，按可重试失败处理");
                return -3;
            }
            return code[0];
        } catch (Throwable t) {
            Log.i("[导] awaitWrite 异常: " + t);
            return -1;
        }
    }

    private static Calendar cal(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c;
    }

    private static int ymd(long ms) {
        Calendar c = cal(ms);
        return (c.get(1) * 10000) + ((c.get(2) + 1) * 100) + c.get(5);
    }

    private static long dayStartMs(int date) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(0L);
        c.set(date / 10000, ((date / 100) % 100) - 1, date % 100, 0, 0, 0);
        return c.getTimeInMillis();
    }

    private static int dayMin(long ms) {
        Calendar c = cal(ms);
        int h = c.get(11);
        return ((h < 20 ? h + 24 : h) * 60) + c.get(12);
    }

    private static int sleepDate(long wakeMs) {
        Calendar c = cal(wakeMs);
        if (c.get(11) >= 20) {
            c.add(5, 1);
        }
        return (c.get(1) * 10000) + ((c.get(2) + 1) * 100) + c.get(5);
    }

    private static String tz() {
        return TimeZone.getDefault().getID();
    }

    private static void registerDiagReceiver() {
        try {
            IntentFilter f = new IntentFilter();
            f.addAction("dev.bcbcoloros.HEALTH_SYNC");
            f.addAction("dev.bcbcoloros.HEALTH_DIAG");
            f.addAction("dev.bcbcoloros.HEALTH_DEVICE");
            f.addAction("dev.bcbcoloros.HEALTH_RECORD");
            f.addAction("dev.bcbcoloros.HEALTH_PURGE_SLEEP");
            f.addAction("dev.bcbcoloros.HEALTH_HRV_FIX");
            BroadcastReceiver r = new BroadcastReceiver() { // from class: dev.bcbcoloros.HeytapImport.11
                @Override // android.content.BroadcastReceiver
                public void onReceive(Context c, Intent i) {
                    String d;
                    String a = i.getAction();
                    if ("dev.bcbcoloros.HEALTH_RECORD".equals(a)) {
                        int uid = -1;
                        try {
                            uid = getSentFromUid();
                        } catch (Throwable th) {
                        }
                        if (uid == Process.myUid() || HeytapImport.uidIsHuawei(c, uid)) {
                            long seq = i.getLongExtra("seq", 0L);
                            // 只有整批成功落入 SQLite 队列（或确认是已处理的重复批次）才 ACK。
                            if (HeytapImport.ingestBatch(i.getStringExtra("batch"), seq)) {
                                if (seq > 0) {
                                    HeytapImport.ackSeq(seq);
                                }
                                HeytapImport.Q.offer("drain");
                            }
                            return;
                        }
                        return;
                    }
                    if (Shared.debugToken(i)) {
                        if ("dev.bcbcoloros.HEALTH_SYNC".equals(a)) {
                            Log.i("[导] 收到 HEALTH_SYNC");
                            HeytapImport.Q.offer("drain");
                            return;
                        }
                        if ("dev.bcbcoloros.HEALTH_DIAG".equals(a)) {
                            HeytapImport.Q.offer("diag");
                            return;
                        }
                        if ("dev.bcbcoloros.HEALTH_PURGE_SLEEP".equals(a)) {
                            Log.i("[导] 收到 PURGE_SLEEP");
                            HeytapImport.Q.offer("purge_sleep");
                            return;
                        }
                        if ("dev.bcbcoloros.HEALTH_HRV_FIX".equals(a)) {
                            Log.i("[卡] 收到 HEALTH_HRV_FIX");
                            HeytapImport.Q.offer("hrvfix");
                        } else if ("dev.bcbcoloros.HEALTH_DEVICE".equals(a) && (d = i.getStringExtra("dev")) != null && d.length() > 0) {
                            HeytapImport.deviceId = d;
                            HeytapImport.prefs().edit().putString("dev", d).commit();
                            Log.i("[导] deviceUniqueId 更新为 " + d);
                        }
                    }
                }
            };
            ctx.registerReceiver(r, f, 2);
            Log.i("[导] 调试接收器已注册");
        } catch (Throwable t) {
            Log.i("[导] 调试接收器注册失败: " + t);
        }
    }

    static void ackSeq(long seq) {
        try {
            Intent a = new Intent(Constants.ACTION_HEALTH_ACK);
            a.setPackage("com.huawei.health");
            a.putExtra("seq", seq);
            a.putExtra("tk", Constants.HEALTH_TK);
            Shared.broadcast(ctx, a);
        } catch (Throwable ignored) {
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static boolean uidIsHuawei(Context c, int uid) {
        if (uid < 0) {
            return false;
        }
        try {
            String[] pkgs = c.getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if ("com.huawei.health".equals(p)) {
                        return true;
                    }
                }
            }
        } catch (Throwable th) {
        }
        return false;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void diag() {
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
        sb.append(" ssoid=").append(usable(ssoid) ? "长度" + ssoid.length() : "无");
        sb.append(" dev=").append(deviceId);
        Log.i(sb.toString());
        int n = queryPending().size();
        Log.i("[导] 队列待处理: " + n + " 行");
        purgePrefs();
    }

    /** 供只读状态页（StatusCenter）读取的 OPPO 导入进程摘要。 */
    static void fillStatus(org.json.JSONObject o) {
        try {
            o.put("apiReady", api != null && cInsertOption != null);
            o.put("syncEnabled", ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH));
            o.put("ssoidReady", usable(ssoid));
            o.put("hrvHook", cPhysStatus != null && cPhysStat != null);
            o.put("queuePending", pendingCount());
            o.put("lastIngestAt", lastIngestAt);
            o.put("lastWriteAt", lastWriteAt);
            long processed = 0L;
            long latestSeq = 0L;
            if (qdb != null) {
                Cursor c = null;
                try {
                    c = qdb.rawQuery("SELECT count(*), COALESCE(max(seq),0) FROM processed_seq", null);
                    if (c.moveToFirst()) {
                        processed = c.getLong(0);
                        latestSeq = c.getLong(1);
                    }
                } finally {
                    if (c != null) c.close();
                }
            }
            o.put("processedBatches", processed);
            o.put("latestSeq", latestSeq);
        } catch (Throwable t) {
            Log.i("[导] fillStatus 异常: " + t);
        }
    }

    private static void purgePrefs() {
        try {
            SharedPreferences sp = prefs();
            // yyyyMMdd 不能直接减 400000；按日历回退 90 天得到真正的截止日期。
            Calendar cut = Calendar.getInstance();
            cut.add(Calendar.DAY_OF_YEAR, -90);
            int cutoff = ymd(cut.getTimeInMillis());
            Map<String, ?> all = sp.getAll();
            int removed = 0;
            for (String k : all.keySet()) {
                if (k.startsWith("stp_")) {
                    try {
                        if (Integer.parseInt(k.substring(4, 12)) < cutoff) {
                            sp.edit().remove(k).commit();
                            removed++;
                        }
                    } catch (Throwable th) {
                    }
                } else if (k.startsWith("day_") || k.startsWith("dayins_")) {
                    String num = k.substring(k.indexOf(95) + 1);
                    try {
                        if (num.length() >= 8 && Integer.parseInt(num.substring(0, 8)) < cutoff) {
                            sp.edit().remove(k).commit();
                            removed++;
                        }
                    } catch (Throwable th2) {
                    }
                }
            }
            if (removed > 0) {
                Log.i("[导] 清理过期指纹 " + removed + " 条");
            }
        } catch (Throwable t) {
            Log.i("[导] purgePrefs 异常: " + t);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static SharedPreferences prefs() {
        return ctx.getSharedPreferences(PREFS, 0);
    }

    private static class Row {
        long e;
        long id;
        String m;
        long s;
        int type;
        double v;

        private Row() {
        }
    }
}
