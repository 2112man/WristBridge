package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.util.SparseArray;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * v0.7 历史数据回填：在华为健康 :DaemonService 进程里通过 HiHealthNativeApi
 * 读取过去 N 天的健康数据（HiHealthData 已落库的），复用 HuaweiCapture 的
 * 广播通道（capture -> 批次广播 -> OPPO 健康 HeytapImport 写入）。
 * 触发广播：
 *   am broadcast -a dev.bcbcoloros.HEALTH_BACKFILL -p com.huawei.health \
 *     --es token bcbx-debug-7f3a --ei days 30
 * 每完成一天记 bf_<yyyyMMdd>=true，重复触发跳过已完成日期。
 */
final class HealthBackfill {

    private static volatile Context ctx;
    private static volatile ClassLoader cl;
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    // 每日读取类型：步数2 / 距离3 / 热量4 / 心率2002,2018,2105 / 血氧2103 / 压力2034
    private static final int[] TYPES_POINT = {2, 3, 4, 2002, 2018, 2105, 2103, 2034};
    // v0.8.2 HRV 500044 必须单独读（混在 TYPES_POINT 里批量读时服务端不返回）
    private static final int[] TYPES_HRV = {500044};
    // 睡眠分期段 22101-22107（sample_session_core）
    private static final int[] TYPES_SLEEP = {22101, 22102, 22103, 22104, 22105, 22106, 22107};

    private HealthBackfill() {
    }

    static void install(Context c, ClassLoader loader) {
        if (!INSTALLED.compareAndSet(false, true)) return;
        ctx = c;
        cl = loader;
        try {
            IntentFilter f = new IntentFilter(Constants.ACTION_HEALTH_BACKFILL);
            BroadcastReceiver r = new BroadcastReceiver() {
                public void onReceive(Context cc, Intent i) {
                    if (!Shared.debugToken(i)) return;
                    if (i.getBooleanExtra("probe", false)) {
                        Log.i("[回填] 收到 PROBE 指令");
                        Thread t = new Thread(new Runnable() {
                            public void run() {
                                probe();
                            }
                        }, "bcbx-probe");
                        t.setDaemon(true);
                        t.start();
                        return;
                    }
                    int days = i.getIntExtra(Constants.EXTRA_DAYS, 30);
                    if (days < 1) days = 1;
                    if (days > 365) days = 365;
                    final boolean force = i.getBooleanExtra("force", false);
                    Log.i("[回填] 收到回填指令 days=" + days + " force=" + force);
                    final int d = days;
                    Thread t = new Thread(new Runnable() {
                        public void run() {
                            HealthBackfill.run(d, force);
                        }
                    }, "bcbx-backfill");
                    t.setDaemon(true);
                    t.start();
                }
            };
            ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            Log.i("[回填] 注册接收器失败: " + t);
        }
    }

    /** v0.8.4 诊断：找 HRV(500044) 可读的窗口跨度上限 */
    private static void probe() {
        try {
            Class<?> cApi = XposedHelpers.findClassIfExists("com.huawei.hihealth.api.HiHealthNativeApi", cl);
            Class<?> cOpt = XposedHelpers.findClassIfExists("com.huawei.hihealth.HiDataReadOption", cl);
            Class<?> cListener = XposedHelpers.findClassIfExists(
                    "com.huawei.hihealth.data.listener.HiDataReadResultListener", cl);
            if (cApi == null || cOpt == null || cListener == null) {
                Log.i("[探索] 类缺失");
                return;
            }
            Object api = XposedHelpers.callStaticMethod(cApi, "e", ctx);
            if (api == null) {
                Log.i("[探索] api=null");
                return;
            }
            long now = System.currentTimeMillis();
            long ds = dayStart(now);
            long D = 86400000L;
            probeRange(api, cOpt, cListener, new int[]{500044}, now - D, now, "S1d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 2 * D, now, "S2d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 3 * D, now, "S3d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 5 * D, now, "S5d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 7 * D, now, "S7d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 14 * D, now, "S14d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 30 * D, now, "S30d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 31 * D, now, "S31d");
            probeRange(api, cOpt, cListener, new int[]{500044}, now - 45 * D, now, "S45d");
            probeRange(api, cOpt, cListener, new int[]{500044}, ds, now, "T-today");
            probeRange(api, cOpt, cListener, new int[]{500044}, ds - D, ds, "T-yesterday-full");
            probeRange(api, cOpt, cListener, new int[]{500044}, ds - D, now, "T-yst->now");
            Log.i("[探索] 完成v2");
        } catch (Throwable t) {
            Log.i("[探索] 异常: " + t);
        }
    }

    private static void probeDate(Object api, Class<?> cOpt, Class<?> cListener,
                                  int[] types, String date, String tag) {
        try {
            Class<?> cTft = XposedHelpers.findClassIfExists(
                    "com.huawei.hihealth.HiDataReadOption$TimeFormatType", cl);
            if (cTft == null) {
                Log.i("[探索] " + tag + " TimeFormatType 类缺失");
                return;
            }
            Object enumVal = XposedHelpers.getStaticObjectField(cTft, "DATE_FORMAT_YYYY_MM_DD");
            Object opt = cOpt.newInstance();
            XposedHelpers.callMethod(opt, "setType", (Object) types);
            XposedHelpers.callMethod(opt, "setTimeInterval", date, date, enumVal);
            doRead(api, cListener, opt, tag);
        } catch (Throwable t) {
            Log.i("[探索] " + tag + " 异常: " + t);
        }
    }

    private static void probeRange(Object api, Class<?> cOpt, Class<?> cListener,
                                   int[] types, long start, long end, String tag) {
        try {
            Object opt = cOpt.newInstance();
            XposedHelpers.callMethod(opt, "setType", (Object) types);
            XposedHelpers.callMethod(opt, "setTimeInterval", Long.valueOf(start), Long.valueOf(end));
            XposedHelpers.callMethod(opt, "setReadType", Integer.valueOf(0));
            doRead(api, cListener, opt, tag);
        } catch (Throwable t) {
            Log.i("[探索] " + tag + " 异常: " + t);
        }
    }

    private static void doRead(Object api, Class<?> cListener, Object opt, final String tag) {
        try {
            final CountDownLatch latch = new CountDownLatch(1);
            final int[] cnt = new int[]{0};
            final StringBuilder keys = new StringBuilder();
            InvocationHandler h = new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    String name = method.getName();
                    if ("onResult".equals(name) || "onResultIntent".equals(name)) {
                        int idx = "onResult".equals(name) ? 0 : 1;
                        if (args != null && args.length > idx) {
                            Object o = args[idx];
                            if (o instanceof SparseArray) {
                                SparseArray sa = (SparseArray) o;
                                keys.append("keys=");
                                for (int i = 0; i < sa.size(); i++) {
                                    Object v = sa.valueAt(i);
                                    int n = v instanceof List ? ((List) v).size() : 0;
                                    keys.append(sa.keyAt(i)).append(':').append(n).append(' ');
                                    cnt[0] += n;
                                }
                            } else if (o instanceof List) {
                                cnt[0] += ((List) o).size();
                                keys.append("list=").append(((List) o).size());
                            } else if (o != null) {
                                keys.append("obj=").append(o.getClass().getName());
                            }
                        }
                        Log.i("[探索] " + tag + " 收到 " + cnt[0] + " 点; " + keys);
                        latch.countDown();
                    }
                    return null;
                }
            };
            Object listener = Proxy.newProxyInstance(cl, new Class<?>[]{cListener}, h);
            XposedHelpers.callMethod(api, "readHiHealthData", opt, listener);
            latch.await(20, TimeUnit.SECONDS);
        } catch (Throwable t) {
            Log.i("[探索] " + tag + " doRead 异常: " + t);
        }
    }

    private static void run(int days, boolean force) {
        if (!ConfigCenter.isEnabled(ConfigCenter.KEY_HEALTH)) {
            Log.i("[回填] 健康同步总开关已关闭，跳过回填");
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            Log.i("[回填] 已有回填在跑，忽略本次");
            return;
        }
        try {
            Class<?> cApi = XposedHelpers.findClassIfExists("com.huawei.hihealth.api.HiHealthNativeApi", cl);
            Class<?> cOpt = XposedHelpers.findClassIfExists("com.huawei.hihealth.HiDataReadOption", cl);
            Class<?> cListener = XposedHelpers.findClassIfExists(
                    "com.huawei.hihealth.data.listener.HiDataReadResultListener", cl);
            if (cApi == null || cOpt == null || cListener == null) {
                Log.i("[回填] API 类缺失 api=" + (cApi != null) + " opt=" + (cOpt != null)
                        + " listener=" + (cListener != null));
                return;
            }
            Object api = XposedHelpers.callStaticMethod(cApi, "e", ctx);
            if (api == null) {
                Log.i("[回填] HiHealthNativeApi.e() 返回 null");
                return;
            }
            SharedPreferences sp = ctx.getSharedPreferences("bcbx-backfill", Context.MODE_PRIVATE);
            if (force) {
                Map<String, ?> all = sp.getAll();
                SharedPreferences.Editor ed = sp.edit();
                int cleared = 0;
                for (String k : all.keySet()) {
                    if (k.startsWith("bf_")) {
                        ed.remove(k);
                        cleared++;
                    }
                }
                ed.commit();
                Log.i("[回填] force=true，已清除 " + cleared + " 天回填标记");
            }
            long todayStart = dayStart(System.currentTimeMillis());
            int okDays = 0, skipDays = 0, failDays = 0;
            for (int i = 1; i <= days; i++) {
                long dStart = todayStart - (long) i * 86400000L;
                int ymd = ymd(dStart);
                if (sp.getBoolean("bf_" + ymd, false)) {
                    skipDays++;
                    continue;
                }
                boolean ok = doDay(api, cOpt, cListener, dStart, ymd);
                if (ok) {
                    okDays++;
                    sp.edit().putBoolean("bf_" + ymd, true).commit();
                } else {
                    failDays++;
                }
            }
            Log.i("[回填] 完成 days=" + days + " 成功 " + okDays + " 跳过 " + skipDays + " 失败 " + failDays);
            // v0.8.6：HRV 整段窗口端点必须严格用同一个 now 时刻计算——两次 currentTimeMillis
            // 会差几毫秒，窗口变成 30 天+几毫秒，刚好越过服务端 30 天上限被拒返回空。
            // 华为 HRV 查询硬上限 30 天；days 大于 30 时只读最近 30 天，避免整段查询直接被拒。
            int hrvDays = Math.min(days, 30);
            long hrvNow = System.currentTimeMillis();
            boolean hrvOk = readRange(api, cOpt, cListener, TYPES_HRV,
                    hrvNow - (long) hrvDays * 86400000L, hrvNow, 0, "HRV全段");
            Log.i("[回填] HRV 全段读取结果=" + hrvOk + " days=" + hrvDays
                    + (hrvDays != days ? "（已限制到 30 天上限，请求 " + days + " 天）" : ""));
        } catch (Throwable t) {
            Log.i("[回填] 异常: " + t);
        } finally {
            RUNNING.set(false);
        }
    }

    /** 回填一天：上午读点数据（D 00:00~24:00），再读"昨晚"的睡眠（D 12:00~D+1 12:00 中午切） */
    private static boolean doDay(Object api, Class<?> cOpt, Class<?> cListener, long dStart, int ymd) {
        boolean a = readRange(api, cOpt, cListener, TYPES_POINT, dStart, dStart + 86400000L, ymd, "点");
        boolean b = readRange(api, cOpt, cListener, TYPES_SLEEP,
                dStart + 12 * 3600000L, dStart + 36 * 3600000L, ymd, "睡眠");
        Log.i("[回填] " + ymd + " 结果 点=" + a + " 睡眠=" + b);
        // 两条读取都正常完成（允许某类当天确实 0 条）才算这一天回填成功；
        // 任何一条超时/异常都不能写 bf_ 标记，否则以后非 force 回填会永久跳过缺失的那一类数据。
        return a && b;
    }

    private static boolean readRange(Object api, Class<?> cOpt, Class<?> cListener,
                                     int[] types, long start, long end, int ymd, String tag) {
        try {
            Object opt = cOpt.newInstance();
            XposedHelpers.callMethod(opt, "setType", (Object) types);
            XposedHelpers.callMethod(opt, "setTimeInterval",
                    Long.valueOf(start), Long.valueOf(end));
            XposedHelpers.callMethod(opt, "setReadType", Integer.valueOf(0));
            final CountDownLatch latch = new CountDownLatch(1);
            final int[] cnt = new int[]{0};
            InvocationHandler h = new InvocationHandler() {
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    String name = method.getName();
                    if ("onResult".equals(name)) {
                        if (args != null && args.length >= 1) cnt[0] += collect(args[0]);
                        latch.countDown();
                    } else if ("onResultIntent".equals(name)) {
                        if (args != null && args.length >= 2) cnt[0] += collect(args[1]);
                        latch.countDown();
                    }
                    return null;
                }
            };
            Object listener = Proxy.newProxyInstance(cl, new Class<?>[]{cListener}, h);
            XposedHelpers.callMethod(api, "readHiHealthData", opt, listener);
            boolean done = latch.await(20, TimeUnit.SECONDS);
            if (!done) {
                Log.i("[回填] " + tag + " 读取超时 ymd=" + ymd);
                return false;
            }
            Log.i("[回填] " + tag + " ymd=" + ymd + " 收到 " + cnt[0] + " 点");
            return true;
        } catch (Throwable t) {
            Log.i("[回填] " + tag + " 读取异常 ymd=" + ymd + ": " + t);
            return false;
        }
    }

    /** 处理 readHiHealthData 回调里的数据：SparseArray<type, List<HiHealthData>> 或 List */
    private static int collect(Object result) {
        int n = 0;
        if (result == null) return 0;
        try {
            if (result instanceof SparseArray) {
                SparseArray sa = (SparseArray) result;
                int raw = 0;
                for (int i = 0; i < sa.size(); i++) {
                    Object v = sa.valueAt(i);
                    int key = sa.keyAt(i);
                    if (v instanceof List) {
                        List list = (List) v;
                        raw += list.size();
                        for (Object o : list) {
                            if (handlePoint(o, key)) n++;
                        }
                    }
                }
                if (raw > 0 && n == 0) {
                    Log.i("[回填] collect: 收到 " + raw + " 个元素但 handlePoint 全失败 key0="
                            + (sa.size() > 0 ? sa.keyAt(0) : -1));
                }
            } else if (result instanceof List) {
                for (Object o : (List) result) {
                    if (handlePoint(o, -1)) n++;
                }
            }
        } catch (Throwable t) {
            Log.i("[回填] collect 异常: " + t);
        }
        return n;
    }

    private static final java.util.concurrent.atomic.AtomicInteger HP_FAIL =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private static final java.util.concurrent.atomic.AtomicInteger HP_CLS =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private static boolean handlePoint(Object d, int key) {
        try {
            int t = ((Integer) XposedHelpers.callMethod(d, "getType")).intValue();
            if (HP_CLS.incrementAndGet() <= 3) {
                Log.i("[回填] handlePoint 首元素 类=" + d.getClass().getName()
                        + " type=" + t + " key=" + key);
            }
            // v0.8.8：SparseArray 的 key 是请求类型（500044），但元素的 getType() 可能是
            // 字典派生子类型（heartRateVariabilityRMSSD）。key 是 500044 时一律当 HRV 处理。
            if (key == 500044) {
                t = 500044;
            }
            if (!HuaweiCapture.wanted(t)) return false;
            long s = ((Number) XposedHelpers.callMethod(d, "getStartTime")).longValue();
            long e = ((Number) XposedHelpers.callMethod(d, "getEndTime")).longValue();
            double v = ((Number) XposedHelpers.callMethod(d, "getValue")).doubleValue();
            String m = null;
            try {
                Object r = XposedHelpers.callMethod(d, "getMetaData");
                if (r != null) m = String.valueOf(r);
            } catch (Throwable ignored) {
            }
            int cid = -1;
            try {
                cid = ((Integer) XposedHelpers.callMethod(d, "getClientId")).intValue();
            } catch (Throwable ignored) {
                try {
                    cid = ((Integer) XposedHelpers.callMethod(d, "getDeviceId")).intValue();
                } catch (Throwable ignored2) {
                }
            }
            HuaweiCapture.capture(t, s, e, v, m, cid);
            return true;
        } catch (Throwable t2) {
            if (HP_FAIL.incrementAndGet() <= 5) {
                Log.i("[回填] handlePoint 失败: " + t2 + " cls=" + d.getClass().getName());
            }
            return false;
        }
    }

    private static long dayStart(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private static int ymd(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100
                + c.get(Calendar.DAY_OF_MONTH);
    }
}
