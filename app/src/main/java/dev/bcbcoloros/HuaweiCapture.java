package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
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

/**
 * v0.6.2 华为健康侧采集：在 com.huawei.health:DaemonService 里 Hook
 * HiHealth 合并/写入入口，把手环健康点经广播发给 dev.bcbcoloros。
 * 变更：不再走 ContentProvider（华为健康进程因包可见性被拒 Unknown URL），
 * 改为批量广播（Shared.broadcast 带共享身份，v0.5.1 已验证可用）。
 * 捕获类型：步数2/距离3/热量4、心率2002/2018/2105、血氧2103、
 * 压力2034、睡眠段22101-22107、HRV500044（暂存不导入）。
 */
final class HuaweiCapture {

    private static volatile Context ctx;
    private static volatile boolean installed = false;
    private static Handler main;
    private static final int LRU_MAX = 4096;
    private static final Map<String, Boolean> LRU = new LinkedHashMap<String, Boolean>(LRU_MAX, 0.75f, true);
    private static final AtomicInteger PARSE_FAIL = new AtomicInteger(0);
    private static final AtomicInteger CAPTURED = new AtomicInteger(0);
    private static final AtomicInteger SENT_BATCH = new AtomicInteger(0);
    private static final AtomicInteger SENT_FAIL = new AtomicInteger(0);
    private static final AtomicInteger CLIENT_LOG = new AtomicInteger(0);
    private static final Map<Integer, Boolean> CLIENTS = new LinkedHashMap<Integer, Boolean>();
    private static final LinkedList<String> BATCH = new LinkedList<String>();
    private static final int BATCH_MAX = 40;
    private static boolean flushScheduled = false;

    private HuaweiCapture() {
    }

    static boolean wanted(int t) {
        if (t == 2 || t == 3 || t == 4) return true;
        if (t == 2002 || t == 2018 || t == 2105) return true;
        if (t == 2103) return true;
        if (t == 2034) return true;
        if (t >= 22101 && t <= 22107) return true;
        if (t == 500044) return true;
        return false;
    }

    static void install(Context c, ClassLoader cl) {
        if (installed) return;
        installed = true;
        ctx = c;
        main = new Handler(Looper.getMainLooper());
        String[] names = {
            "com.huawei.hihealthservice.store.merge.HiDataPointMerge",
            "com.huawei.hihealthservice.store.merge.HiHealthDataPointMerge",
            "com.huawei.hihealthservice.store.merge.HiHealthDataPointStressMerge",
            "com.huawei.hihealthservice.store.merge.HiDataCoreSessionMerge",
            "com.huawei.hihealthservice.store.merge.HiDicHealthDataMerge",
            "com.huawei.hihealthservice.store.merge.HiDataSessionMerge",
            "com.huawei.hihealthservice.store.merge.HiHealthDataSessionMerge",
        };
        for (String n : names) {
            hookAllDataMethods(cl, n);
        }
        registerDiag();
        HealthBackfill.install(ctx, cl);
        Log.i("[采] 已安装v4(广播到健康进程)。捕获: 步数2/距离3/热量4, 心率2002/2018/2105, 血氧2103, 压力2034, 睡眠22101-22107, HRV500044");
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
                if (pts.length == 0) continue;
                if (!"com.huawei.hihealth.HiHealthData".equals(pts[0].getName())) continue;
                try {
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        protected void beforeHookedMethod(XC_MethodHook.MethodHookParam p) {
                            try {
                                if (p.args == null || p.args.length == 0 || p.args[0] == null) return;
                                Object d = p.args[0];
                                int t = ((Integer) XposedHelpers.callMethod(d, "getType")).intValue();
                                if (!wanted(t)) return;
                                long s = num(d, "getStartTime");
                                long e = num(d, "getEndTime");
                                double v = dbl(d, "getValue");
                                String mm = str(d, "getMetaData");
                                int cid = -1;
                                try {
                                    cid = ((Integer) XposedHelpers.callMethod(d, "getClientId")).intValue();
                                } catch (Throwable ignored) {
                                }
                                logClient(cid);
                                capture(t, s, e, v, mm, cid);
                            } catch (Throwable t2) {
                                if (PARSE_FAIL.incrementAndGet() <= 10) {
                                    Log.i("[采] 解析失败(" + cn + "." + m.getName() + "): " + t2);
                                }
                            }
                        }
                    });
                    hooked++;
                } catch (Throwable ignored) {
                }
            }
            Log.i("[采] hook OK " + cn + " (" + hooked + " 个数据方法)");
        } catch (Throwable t) {
            Log.i("[采] hook FAIL " + cn + ": " + t);
        }
    }

    private static long num(Object d, String getter) {
        Object r = XposedHelpers.callMethod(d, getter);
        if (r instanceof Long) return ((Long) r).longValue();
        if (r instanceof Integer) return ((Integer) r).intValue();
        return 0L;
    }

    private static double dbl(Object d, String getter) {
        try {
            Object r = XposedHelpers.callMethod(d, getter);
            if (r instanceof Double) return ((Double) r).doubleValue();
            if (r instanceof Float) return ((Float) r).doubleValue();
            if (r instanceof Integer) return ((Integer) r).doubleValue();
            if (r instanceof Long) return ((Long) r).doubleValue();
        } catch (Throwable ignored) {
        }
        return 0d;
    }

    private static String str(Object d, String getter) {
        try {
            Object r = XposedHelpers.callMethod(d, getter);
            if (r == null) return null;
            String s = String.valueOf(r);
            if (s.length() > 4096) return null;
            return s;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void capture(final int t, final long s, final long e,
                                final double v, final String m, final int cid) {
        // 去重：类型|起|止|值
        final String fp = t + "|" + s + "|" + e + "|" + v;
        synchronized (LRU) {
            if (LRU.put(fp, Boolean.TRUE) != null) return;
            if (LRU.size() > LRU_MAX) {
                Iterator<String> it = LRU.keySet().iterator();
                int drop = LRU.size() - LRU_MAX;
                for (int i = 0; i < drop && it.hasNext(); i++) {
                    it.next();
                    it.remove();
                }
            }
        }
        final String payload;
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
            if (m != null && m.length() > 0) o.put("m", m);
            o.put("c", cid);
            payload = o.toString();
        } catch (Throwable t2) {
            return;
        }
        if (main == null || ctx == null) return;
        main.post(new Runnable() {
            public void run() {
                synchronized (BATCH) {
                    BATCH.add(payload);
                    if (BATCH.size() >= BATCH_MAX) {
                        flushBatchLocked();
                    } else if (!flushScheduled) {
                        flushScheduled = true;
                        main.postDelayed(new Runnable() {
                            public void run() {
                                synchronized (BATCH) {
                                    flushScheduled = false;
                                    flushBatchLocked();
                                }
                            }
                        }, 1500);
                    }
                }
            }
        });
    }

    private static void flushBatchLocked() {
        if (BATCH.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray();
            for (String s : BATCH) {
                try {
                    arr.put(new JSONObject(s));
                } catch (Throwable ignored) {
                }
            }
            int n = BATCH.size();
            BATCH.clear();
            Intent i = new Intent(Constants.ACTION_HEALTH_RECORD);
            i.setPackage("com.heytap.health");
            i.putExtra("batch", arr.toString());
            boolean ok = Shared.broadcast(ctx, i);
            if (ok) {
                int total = SENT_BATCH.addAndGet(n);
                if (total % 200 < n) {
                    Log.i("[采] 已广播 " + total + " 点（本批 " + n + "）");
                }
            } else {
                SENT_FAIL.addAndGet(n);
            }
        } catch (Throwable t) {
            if (PARSE_FAIL.incrementAndGet() <= 10) {
                Log.i("[采] 广播失败: " + t);
            }
        }
    }

    private static void logClient(int cid) {
        if (cid < 0) return;
        synchronized (CLIENTS) {
            if (CLIENTS.containsKey(Integer.valueOf(cid))) return;
            CLIENTS.put(Integer.valueOf(cid), Boolean.TRUE);
        }
        if (CLIENT_LOG.incrementAndGet() <= 30) {
            Log.i("[采] 观察到 clientId=" + cid);
        }
    }

    private static void registerDiag() {
        try {
            IntentFilter f = new IntentFilter(Constants.ACTION_HEALTH_DIAG);
            BroadcastReceiver r = new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) {
                    if (!Shared.debugToken(i)) return;
                    int buffered;
                    synchronized (BATCH) {
                        buffered = BATCH.size();
                    }
                    Log.i("[采] 诊断: 已广播 " + SENT_BATCH.get() + " 点; 发送失败 "
                            + SENT_FAIL.get() + "; 缓冲 " + buffered + " 条");
                }
            };
            ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            Log.i("[采] 诊断接收器注册失败: " + t);
        }
    }
}
