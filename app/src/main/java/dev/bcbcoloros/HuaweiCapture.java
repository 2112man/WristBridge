package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.content.SharedPreferences;
import android.os.Looper;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/* JADX INFO: loaded from: classes2.dex */
final class HuaweiCapture {
    private static final int BATCH_MAX = 40;
    private static volatile Context ctx;
    private static Handler main;
    private static volatile boolean installed = false;
    private static final int LRU_MAX = 4096;
    private static final Map<String, Boolean> LRU = new LinkedHashMap(LRU_MAX, 0.75f, true);
    private static final AtomicInteger PARSE_FAIL = new AtomicInteger(0);
    private static final AtomicInteger CAPTURED = new AtomicInteger(0);
    private static final AtomicInteger SENT_BATCH = new AtomicInteger(0);
    private static final AtomicInteger SENT_FAIL = new AtomicInteger(0);
    private static final AtomicInteger CLIENT_LOG = new AtomicInteger(0);
    private static final Map<Integer, Boolean> CLIENTS = new LinkedHashMap();
    private static final LinkedList<String> BATCH = new LinkedList<>();
    private static boolean flushScheduled = false;
    private static final String PEND_PREFS = "bcbx-pending";
    private static boolean pendInit = false;
    private static long seqNext = 1L;
    private static volatile long lastFlushAt = 0L;

    private HuaweiCapture() {
    }

    static boolean wanted(int t) {
        if (t == 2 || t == 3 || t == 4 || t == 2002 || t == 2018 || t == 2105 || t == 2103 || t == 2034) {
            return true;
        }
        return (t >= 22101 && t <= 22107) || t == 500044;
    }

    static void install(Context c, ClassLoader cl) {
        if (installed) {
            return;
        }
        installed = true;
        ctx = c;
        main = new Handler(Looper.getMainLooper());
        String[] names = {"com.huawei.hihealthservice.store.merge.HiDataPointMerge", "com.huawei.hihealthservice.store.merge.HiHealthDataPointMerge", "com.huawei.hihealthservice.store.merge.HiHealthDataPointStressMerge", "com.huawei.hihealthservice.store.merge.HiDataCoreSessionMerge", "com.huawei.hihealthservice.store.merge.HiDicHealthDataMerge", "com.huawei.hihealthservice.store.merge.HiDataSessionMerge", "com.huawei.hihealthservice.store.merge.HiHealthDataSessionMerge"};
        for (String n : names) {
            hookAllDataMethods(cl, n);
        }
        registerDiag();
        pendInit();
        ConfigCenter.addListener(new Runnable() {
            public void run() {
                if (main == null) return;
                main.post(new Runnable() {
                    public void run() {
                        if (!ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH)) return;
                        synchronized (BATCH) {
                            flushBatchLocked();
                        }
                        pendReplayAll();
                    }
                });
            }
        });
        HealthBackfill.install(ctx, cl);
        Log.i("[采] 已安装v5(可靠投递+HRV归一化)。捕获: 步数2/距离3/热量4, 心率2002/2018/2105, 血氧2103, 压力2034, 睡眠22101-22107, HRV500044");
    }

    private static void hookAllDataMethods(ClassLoader cl, final String cn) {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(cn, cl);
            if (c == null) {
                Log.i("[采] 类不存在: " + cn);
                return;
            }
            Method[] methods = c.getDeclaredMethods();
            int hooked = 0;
            for (final Method m : methods) {
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != 0 && "com.huawei.hihealth.HiHealthData".equals(pts[0].getName())) {
                    try {
                        XposedBridge.hookMethod(m, new XC_MethodHook() { // from class: dev.bcbcoloros.HuaweiCapture.1
                            protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                                try {
                                    if (p.args != null && p.args.length != 0 && p.args[0] != null) {
                                        Object d = p.args[0];
                                        int t = ((Integer) XposedHelpers.callMethod(d, "getType", new Object[0])).intValue();
                                        if (t == 500044831) {
                                            t = 500044;
                                        }
                                        if (HuaweiCapture.wanted(t)) {
                                            long s = HuaweiCapture.num(d, "getStartTime");
                                            long e = HuaweiCapture.num(d, "getEndTime");
                                            double v = HuaweiCapture.dbl(d, "getValue");
                                            String mm = HuaweiCapture.str(d, "getMetaData");
                                            int cid = -1;
                                            try {
                                                cid = ((Integer) XposedHelpers.callMethod(d, "getClientId", new Object[0])).intValue();
                                            } catch (Throwable th) {
                                            }
                                            HuaweiCapture.logClient(cid);
                                            HuaweiCapture.capture(t, s, e, v, mm, cid);
                                        }
                                    }
                                } catch (Throwable t2) {
                                    if (HuaweiCapture.PARSE_FAIL.incrementAndGet() <= 10) {
                                        Log.i("[采] 解析失败(" + cn + "." + m.getName() + "): " + t2);
                                    }
                                }
                            }
                        });
                        hooked++;
                    } catch (Throwable th) {
                    }
                }
            }
            Log.i("[采] hook OK " + cn + " (" + hooked + " 个数据方法)");
        } catch (Throwable t) {
            Log.i("[采] hook FAIL " + cn + ": " + t);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static long num(Object d, String getter) {
        Object r = XposedHelpers.callMethod(d, getter, new Object[0]);
        if (r instanceof Number) return ((Number) r).longValue();
        return 0L;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static double dbl(Object d, String getter) {
        try {
            Object r = XposedHelpers.callMethod(d, getter, new Object[0]);
            if (r instanceof Number) return ((Number) r).doubleValue();
            return 0.0d;
        } catch (Throwable th) {
            return 0.0d;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static String str(Object d, String getter) {
        try {
            Object r = XposedHelpers.callMethod(d, getter, new Object[0]);
            if (r == null) {
                return null;
            }
            String s = String.valueOf(r);
            if (s.length() > LRU_MAX) {
                return null;
            }
            return s;
        } catch (Throwable th) {
            return null;
        }
    }

    static void capture(int t, long s, long e, double v, String m, int cid) {
        if (!ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH)) return;
        String fp = t + "|" + s + "|" + e + "|" + v;
        synchronized (LRU) {
            if (LRU.put(fp, Boolean.TRUE) != null) {
                return;
            }
            if (LRU.size() > LRU_MAX) {
                Iterator<String> it = LRU.keySet().iterator();
                int drop = LRU.size() - LRU_MAX;
                for (int i = 0; i < drop && it.hasNext(); i++) {
                    it.next();
                    it.remove();
                }
            }
            try {
                JSONObject o = new JSONObject();
                o.put("t", t);
                o.put("s", s);
                o.put("e", e);
                if (Double.isNaN(v) || Double.isInfinite(v)) {
                    o.put("v", 0);
                } else {
                    o.put("v", v);
                }
                if (m != null && m.length() > 0) {
                    o.put("m", m);
                }
                o.put("c", cid);
                final String payload = o.toString();
                if (main == null || ctx == null) {
                    return;
                }
                main.post(new Runnable() { // from class: dev.bcbcoloros.HuaweiCapture.2
                    @Override // java.lang.Runnable
                    public void run() {
                        synchronized (HuaweiCapture.BATCH) {
                            HuaweiCapture.BATCH.add(payload);
                            if (HuaweiCapture.BATCH.size() >= HuaweiCapture.BATCH_MAX) {
                                HuaweiCapture.flushBatchLocked();
                            } else if (!HuaweiCapture.flushScheduled) {
                                HuaweiCapture.flushScheduled = true;
                                HuaweiCapture.main.postDelayed(new Runnable() { // from class: dev.bcbcoloros.HuaweiCapture.2.1
                                    @Override // java.lang.Runnable
                                    public void run() {
                                        synchronized (HuaweiCapture.BATCH) {
                                            HuaweiCapture.flushScheduled = false;
                                            HuaweiCapture.flushBatchLocked();
                                        }
                                    }
                                }, 1500L);
                            }
                        }
                    }
                });
            } catch (Throwable th) {
            }
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void flushBatchLocked() {
        if (BATCH.isEmpty()) {
            return;
        }
        if (!ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH)) return;
        try {
            JSONArray arr = new JSONArray();
            for (String s : BATCH) {
                arr.put(new JSONObject(s));
            }
            int n = BATCH.size();
            BATCH.clear();
            long seq = seqNext++;
            SharedPreferences sp = ctx.getSharedPreferences(PEND_PREFS, Context.MODE_PRIVATE);
            sp.edit().putLong("seq", seq).putString("p_" + seq, arr.toString())
                    .putLong("t_" + seq, System.currentTimeMillis()).commit();
            lastFlushAt = System.currentTimeMillis();
            prunePending(sp);
            sendBatch(seq, arr.toString());
            int total = SENT_BATCH.addAndGet(n);
            if (total % 200 < n) {
                Log.i("[采] 已广播 " + total + " 点（本批 " + n + "，seq=" + seq + "）");
            }
        } catch (Throwable t) {
            if (PARSE_FAIL.incrementAndGet() <= 10) {
                Log.i("[采] 广播失败: " + t);
            }
        }
    }

    private static void sendBatch(long seq, String batchJson) {
        try {
            Intent i = new Intent(Constants.ACTION_HEALTH_RECORD);
            i.setPackage("com.heytap.health");
            i.putExtra("batch", batchJson);
            i.putExtra("seq", seq);
            if (!Shared.broadcast(ctx, i)) {
                SENT_FAIL.incrementAndGet();
            }
        } catch (Throwable t) {
            Log.i("[采] sendBatch 失败: " + t);
        }
    }

    private static void prunePending(SharedPreferences sp) {
        try {
            long now = System.currentTimeMillis();
            java.util.List<Long> seqs = new java.util.ArrayList<Long>();
            for (String k : sp.getAll().keySet()) {
                if (k.startsWith("p_")) {
                    try { seqs.add(Long.valueOf(Long.parseLong(k.substring(2)))); } catch (Throwable ignored) {}
                }
            }
            java.util.Collections.sort(seqs);
            SharedPreferences.Editor ed = sp.edit();
            int removed = 0;
            while (seqs.size() > 300) {
                long s = seqs.remove(0).longValue();
                ed.remove("p_" + s);
                ed.remove("t_" + s);
                removed++;
            }
            for (Long s0 : seqs) {
                long s = s0.longValue();
                long t = sp.getLong("t_" + s, 0L);
                if (t > 0 && now - t > 48L * 3600000L) {
                    ed.remove("p_" + s);
                    ed.remove("t_" + s);
                    removed++;
                }
            }
            if (removed > 0) {
                ed.commit();
            }
        } catch (Throwable ignored) {
        }
    }

    private static int pendCount(SharedPreferences sp) {
        int n = 0;
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("p_")) {
                n++;
            }
        }
        return n;
    }

    /** 供只读状态页读取的华为采集/可靠投递摘要。 */
    static void fillStatus(org.json.JSONObject o) {
        try {
            o.put("installed", installed);
            o.put("syncEnabled", ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH));
            o.put("sentPoints", SENT_BATCH.get());
            o.put("lastFlushAt", lastFlushAt);
            if (ctx != null) {
                SharedPreferences sp = ctx.getSharedPreferences(PEND_PREFS, Context.MODE_PRIVATE);
                o.put("pendingBatches", pendCount(sp));
                o.put("lastSeq", sp.getLong("seq", 0L));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void pendInit() {
        if (pendInit) {
            return;
        }
        pendInit = true;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PEND_PREFS, Context.MODE_PRIVATE);
            seqNext = sp.getLong("seq", 0L) + 1L;
            ctx.registerReceiver(new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) {
                    try {
                        if (!Constants.HEALTH_TK.equals(i.getStringExtra("tk"))) {
                            return;
                        }
                        if (!isOppHealthSender(this)) {
                            Log.i("[采] 拒绝未授权 ACK 发送方");
                            return;
                        }
                        long seq = i.getLongExtra("seq", 0L);
                        if (seq > 0) {
                            pendAck(seq);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, new IntentFilter(Constants.ACTION_HEALTH_ACK), 2);
            ctx.registerReceiver(new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) {
                    try {
                        if (!Constants.HEALTH_TK.equals(i.getStringExtra("tk"))) {
                            return;
                        }
                        if (!isOppHealthSender(this)) {
                            Log.i("[采] 拒绝未授权 RESYNC 发送方");
                            return;
                        }
                        Log.i("[采] 收到重发请求 RESYNC");
                        if (main != null) {
                            main.post(new Runnable() {
                                public void run() {
                                    pendReplayAll();
                                }
                            });
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, new IntentFilter(Constants.ACTION_HEALTH_RESYNC), 2);
            if (main != null) {
                main.postDelayed(replayLoop, 60000L);
            }
        } catch (Throwable t) {
            Log.i("[采] pendInit 失败: " + t);
        }
    }

    private static final Runnable replayLoop = new Runnable() {
        public void run() {
            try {
                pendReplayAll();
            } catch (Throwable ignored) {
            }
            if (main != null) {
                main.postDelayed(this, 60000L);
            }
        }
    };

    private static void pendReplayAll() {
        try {
            if (!ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH)) return;
            SharedPreferences sp = ctx.getSharedPreferences(PEND_PREFS, Context.MODE_PRIVATE);
            java.util.List<Long> seqs = new java.util.ArrayList<Long>();
            for (String k : sp.getAll().keySet()) {
                if (k.startsWith("p_")) {
                    try { seqs.add(Long.valueOf(Long.parseLong(k.substring(2)))); } catch (Throwable ignored) {}
                }
            }
            if (seqs.isEmpty()) {
                return;
            }
            java.util.Collections.sort(seqs);
            for (Long s : seqs) {
                String b = sp.getString("p_" + s, null);
                if (b != null) {
                    sendBatch(s.longValue(), b);
                }
            }
            Log.i("[采] 重播未确认批次 " + seqs.size() + " 批（最早 " + seqs.get(0) + " 最新 " + seqs.get(seqs.size() - 1) + "）");
        } catch (Throwable t) {
            Log.i("[采] pendReplayAll 失败: " + t);
        }
    }

    private static void pendAck(long seq) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PEND_PREFS, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit();
            // 只确认收到的那个 seq。不能按 <=seq 累计清理：批次可能乱序到达/重播，
            // 若批次 10 已到而批次 9 的首次广播丢了，累计 ACK 会把尚未送达的 9 一起删掉。
            boolean removed = sp.contains("p_" + seq);
            ed.remove("p_" + seq).remove("t_" + seq);
            ed.commit();
            if (removed) {
                Log.i("[采] 收到 ACK seq=" + seq + " 清掉该批，剩 " + pendCount(sp));
            }
        } catch (Throwable t) {
            Log.i("[采] pendAck 失败: " + t);
        }
    }

    /** ACK/RESYNC 只接受 OPPO 健康进程发出的事件（发送方身份由系统提供，不能只靠静态口令）。 */
    private static boolean isOppHealthSender(BroadcastReceiver r) {
        try {
            int uid = ((Integer) XposedHelpers.callMethod(r, "getSentFromUid")).intValue();
            if (uid < 0) return false;
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
            if (pkgs == null) return false;
            for (String p : pkgs) {
                if ("com.heytap.health".equals(p)) return true;
            }
        } catch (Throwable t) {
            Log.i("[采] 校验 ACK/RESYNC 发送方失败: " + t);
        }
        return false;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void logClient(int cid) {
        if (cid < 0) {
            return;
        }
        synchronized (CLIENTS) {
            if (CLIENTS.containsKey(Integer.valueOf(cid))) {
                return;
            }
            CLIENTS.put(Integer.valueOf(cid), Boolean.TRUE);
            if (CLIENT_LOG.incrementAndGet() <= 30) {
                Log.i("[采] 观察到 clientId=" + cid);
            }
        }
    }

    private static void registerDiag() {
        try {
            IntentFilter f = new IntentFilter("dev.bcbcoloros.HEALTH_DIAG");
            BroadcastReceiver r = new BroadcastReceiver() { // from class: dev.bcbcoloros.HuaweiCapture.3
                @Override // android.content.BroadcastReceiver
                public void onReceive(Context c, Intent i) {
                    int buffered;
                    if (Shared.debugToken(i)) {
                        synchronized (HuaweiCapture.BATCH) {
                            buffered = HuaweiCapture.BATCH.size();
                        }
                        Log.i("[采] 诊断: 已广播 " + HuaweiCapture.SENT_BATCH.get() + " 点; 发送失败 " + HuaweiCapture.SENT_FAIL.get() + "; 缓冲 " + buffered + " 条");
                    }
                }
            };
            ctx.registerReceiver(r, f, 2);
        } catch (Throwable t) {
            Log.i("[采] 诊断接收器注册失败: " + t);
        }
    }
}
