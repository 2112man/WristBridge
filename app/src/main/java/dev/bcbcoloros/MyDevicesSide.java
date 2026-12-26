package dev.bcbcoloros;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.HandlerThread;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/**
 * 设备空间（com.heytap.mydevices 17.25.30）一侧：注入一张虚拟的“华为手环”设备卡，显示电量和连接状态。
 * 思路参考了公开项目对设备空间内部类的分析；类名和签名已用 BCBMDProbe 在 17.25.30 上核对过，
 * getAppConfigurations 在 DeviceAppConfigManager 上不存在，改为运行期按返回类型寻找。
 * 整体为“尽力而为”：任何一步失败只记日志，不影响设备空间本身。
 */
final class MyDevicesSide {
    static final boolean ENABLED = true;

    private static final String SELF_PKG = "dev.bcbcoloros";
    private static final String VIRTUAL_AUTHORITY = "bcbx.virtual.devices";
    private static final String VIRTUAL_TABLE = "device_info_table_new";
    private static final String DEVICE_ID = "bcbx_huawei_band_1";
    private static final String HOST = Constants.PKG_MYDEVICES;
    /** 华为手环 11 Pro 的蓝牙 MAC（与蓝牙里已配对设备一致） */
    private static final String BAND_MAC = "F8:3B:7E:0A:24:D3";

    private static final AtomicBoolean DONE = new AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicInteger ICON_LOG = new java.util.concurrent.atomic.AtomicInteger(0);
    private static final java.util.concurrent.atomic.AtomicInteger OTHER_ICON_LOG = new java.util.concurrent.atomic.AtomicInteger(0);

    // 状态快照（由华为健康推送；也持久化到设备空间自己的 SharedPreferences）
    private static volatile boolean registered = false;
    private static volatile int battery = -1;
    private static volatile long batteryAt = 0L;
    private static volatile boolean connected = false;
    private static volatile String name = "华为手环";
    private static volatile long connectTime = 0;

    private static Context appCtx;
    private static Handler worker;
    private static ClassLoader loader;

    private static Object virtualApp;
    private static Object virtualConfig;
    private static Object cfgMgr;
    private static Field mapField;
    private static Object observer;
    private static Method obsAdd, obsUpdated, obsConn;
    private static Class<?> connectStateCls;
    private static volatile boolean observerAdded = false;
    /** 三态：null=尚未向当前观察者推送过连接状态；false/true=上次成功推送的值。 */
    private static volatile Boolean lastPushedConnected = null;
    private static volatile boolean observerRemoveHooked = false;
    private static Class<?> deviceAppCls;

    private MyDevicesSide() {}

    static void hook(final LoadPackageParam lp) {
        if (!ENABLED) return;
        XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!DONE.compareAndSet(false, true)) return;
                try {
                    install((Application) p.thisObject, lp.classLoader);
                } catch (Throwable t) {
                    Log.i("[设备空间] 安装失败: " + t);
                }
            }
        });
    }

    private static void install(Application app, ClassLoader cl) {
        appCtx = app;
        loader = cl;
        HandlerThread ht = new HandlerThread("bcbx-md");
        ht.start();
        worker = new Handler(ht.getLooper());
        restore();
        createVirtualObjects(cl);
        registerReceiver(app);
        safe("support", new Runnable() { public void run() { installSupportHooks(); } });
        safe("config", new Runnable() { public void run() { installConfigHooks(); } });
        safe("observer", new Runnable() { public void run() { installObserverHooks(); } });
        safe("query", new Runnable() { public void run() { installQueryHooks(); } });
        safe("icon", new Runnable() { public void run() { installIconHooks(); } });
        worker.postDelayed(new Runnable() {
            @Override
            public void run() {
                reinject();
                worker.postDelayed(this, 15000);
            }
        }, 15000);
        Log.i("[设备空间] 已安装（已有快照=" + registered + " 电量=" + battery + "）");
        StatusCenter.register(app, "mydevices");
    }

    private static void safe(String what, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            Log.i("[设备空间] 安装 " + what + " 失败: " + t);
        }
    }

    // ------------------------------------------------------------ 快照接收

    private static void registerReceiver(Context ctx) {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String from = null;
                int senderUid = -1;
                try {
                    from = (String) XposedHelpers.callMethod(this, "getSentFromPackage");
                } catch (Throwable ignored) {
                }
                try {
                    senderUid = ((Integer) XposedHelpers.callMethod(this, "getSentFromUid")).intValue();
                } catch (Throwable ignored) {
                }
                boolean uidOk = false;
                try {
                    uidOk = senderUid >= 0 && senderUid == c.getPackageManager().getPackageUid(Constants.PKG_HEALTH, 0);
                } catch (Throwable ignored) {
                }
                boolean ok = uidOk || Constants.PKG_HEALTH.equals(from)
                        || (Constants.DEBUG_ALLOW_SHELL
                        && Constants.DEBUG_TOKEN.equals(i.getStringExtra(Constants.EXTRA_TOKEN)));
                if (!ok) {
                    Log.i("[设备空间] 拒绝快照：发送方=" + from + " uid=" + senderUid);
                    return;
                }
                int b = i.getIntExtra("battery", -1);
                long batAt = i.getLongExtra("batteryAt", 0L);
                boolean fresh = i.getBooleanExtra("fresh", false);
                // 带 connected 就以它为准；只有“新电量”（手环在线才会有）时推断为已连接；定时补发不改变连接状态
                boolean conn = i.hasExtra("connected") ? i.getBooleanExtra("connected", true)
                        : (fresh || !registered ? true : connected);
                String n = i.getStringExtra("name");
                apply(b, batAt, conn, n);
            }
        };
        ctx.registerReceiver(r, new IntentFilter(Constants.ACTION_MD_SNAPSHOT), null, worker, Context.RECEIVER_EXPORTED);
        // v0.9.16：系统蓝牙里手环改名/别名变化时立刻同步设备空间卡片名称
        try {
            IntentFilter bf = new IntentFilter();
            bf.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
            bf.addAction("android.bluetooth.device.action.ALIAS_CHANGED");
            bf.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            ctx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    try {
                        String act = i == null ? "" : i.getAction();
                        Log.i("[设备空间] 蓝牙设备事件 " + act);
                        if (worker != null) {
                            worker.post(new Runnable() {
                                @Override
                                public void run() {
                                    refreshBtName(true);
                                }
                            });
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, bf, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            Log.i("[设备空间] 注册蓝牙名称广播失败: " + t);
        }
    }

    /** 从系统蓝牙已配对设备里读手环当前蓝牙名（优先用户设置的别名），读不到返回 null。 */
    private static String btBandName() {
        try {
            BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
            if (ad == null) return null;
            java.util.Set<BluetoothDevice> set = ad.getBondedDevices();
            if (set == null || set.isEmpty()) return null;
            BluetoothDevice hit = null;
            for (BluetoothDevice d : set) {
                try {
                    String configuredMac = ConfigCenter.readBandMac(appCtx);
                    if (configuredMac.equalsIgnoreCase(d.getAddress())) { hit = d; break; }
                } catch (Throwable ignored) {
                }
            }
            if (hit == null) {
                // MAC 不符时退而求其次：名字与当前已知名字一致/包含 Band 的设备
                for (BluetoothDevice d : set) {
                    try {
                        String n = d.getName();
                        if (n != null && (n.equals(name) || n.contains("Band 11") || n.toLowerCase().contains("huawei band"))) {
                            hit = d;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (hit == null) return null;
            String alias = null;
            try { alias = hit.getAlias(); } catch (Throwable ignored) { }
            if (alias != null && !alias.isEmpty()) return alias;
            String n = hit.getName();
            return (n != null && !n.isEmpty()) ? n : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 刷新蓝牙名；变了就持久化并重新推送，让设备空间刷新卡片。 */
    private static void refreshBtName(boolean log) {
        try {
            String bn = btBandName();
            if (bn == null || bn.isEmpty()) return;
            boolean diff = !bn.equals(name);
            if (log || diff) Log.i("[设备空间] 蓝牙名=" + bn + (diff ? "（原 " + name + "）" : ""));
            if (diff) {
                name = bn;
                persist();
                reinject();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void apply(int b, long batAt, boolean conn, String n) {
        int nb = (b >= 0 && b <= 100) ? b : battery;
        long nbAt = (b >= 0 && b <= 100)
                ? (batAt > 0 ? batAt : System.currentTimeMillis())
                : batteryAt;
        String oldName = name;
        String bn = btBandName();
        if (bn != null && !bn.isEmpty()) {
            name = bn;
        } else if (n != null && !n.isEmpty()) {
            name = n;
        }
        boolean changed = nb != battery || conn != connected || !registered || !name.equals(oldName);
        battery = nb;
        batteryAt = nbAt;
        if (conn && !connected) connectTime = System.currentTimeMillis();
        connected = conn;
        registered = true;
        persist();
        if (changed) {
            Log.i("[设备空间] 快照 电量=" + battery + " 连接=" + connected);
            reinject();
        }
    }

    private static SharedPreferences prefs() {
        return appCtx.getSharedPreferences("bcbx_snapshot", Context.MODE_PRIVATE);
    }

    private static void persist() {
        try {
            prefs().edit().putBoolean("reg", true).putInt("bat", battery).putLong("batAt", batteryAt)
                    .putBoolean("conn", connected).putString("name", name).putLong("ct", connectTime).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void restore() {
        try {
            SharedPreferences p = prefs();
            if (p.getBoolean("reg", false)) {
                registered = true;
                battery = p.getInt("bat", -1);
                batteryAt = p.getLong("batAt", 0L);
                connected = p.getBoolean("conn", false); // 沿用最后一次已知的连接状态
                name = p.getString("name", "华为手环");
                connectTime = p.getLong("ct", 0);
            }
        } catch (Throwable ignored) {
        }
    }

    static void fillStatus(org.json.JSONObject o) {
        try {
            o.put("registered", registered);
            o.put("battery", battery);
            o.put("batteryAt", batteryAt);
            o.put("connected", connected);
            o.put("name", name);
            o.put("connectTime", connectTime);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 虚拟对象

    private static void createVirtualObjects(ClassLoader cl) {
        try {
            Class<?> cardCls = Class.forName("com.oplus.mydevices.domain.entities.config.CardConfig", false, cl);
            Class<?> cfgCls = Class.forName("com.oplus.mydevices.domain.entities.config.DeviceAppConfig", false, cl);
            deviceAppCls = Class.forName("com.oplus.mydevices.domain.entities.config.DeviceApp", false, cl);
            Class<?> delCls = Class.forName("com.oplus.mydevices.domain.entities.config.DelDeviceMethod", false, cl);

            Object card = cardCls.getConstructor(String.class, long.class, int.class, int.class)
                    .newInstance(SELF_PKG, 1L, 0, 1);
            virtualConfig = cfgCls.getConstructor(String.class, long.class, String.class, cardCls, int.class,
                    String.class, String.class).newInstance(SELF_PKG, 1L, "1.0.0", card, -1,
                    VIRTUAL_AUTHORITY, VIRTUAL_TABLE);

            Object none = enumConst(delCls, "NONE");
            Constructor<?> k = deviceAppCls.getConstructor(String.class, String.class, long.class, int.class,
                    boolean.class, boolean.class, Boolean.class, delCls);
            virtualApp = k.newInstance("BCB Band", SELF_PKG, 1L, 0, false, false, Boolean.FALSE, none);
            Log.i("[设备空间] 虚拟 DeviceApp/DeviceAppConfig 创建成功");
        } catch (Throwable t) {
            Log.i("[设备空间] 创建虚拟对象失败: " + t);
        }
    }

    // ------------------------------------------------------------ 1. 应用支持表

    private static void installSupportHooks() {
        Class<?> c = XposedHelpers.findClassIfExists("com.heytap.mydevices.core.config.DeviceAppConfigManager", loader);
        if (c == null) {
            Log.i("[设备空间] 找不到 DeviceAppConfigManager");
            return;
        }
        XposedHelpers.findAndHookMethod(c, "isSupport", String.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (registered && SELF_PKG.equals(p.args[0])) p.setResult(Boolean.TRUE);
            }
        });
        XposedHelpers.findAndHookMethod(c, "getDeviceApp", String.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (registered && virtualApp != null && SELF_PKG.equals(p.args[0])) p.setResult(virtualApp);
            }
        });
        // 17.25.30 上没有 getAppConfigurations：按“无参、非静态、返回 CopyOnWriteArrayList 的方法”寻找
        int hooked = 0;
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic() || m.getParameterTypes().length != 0) continue;
            if (!CopyOnWriteArrayList.class.isAssignableFrom(m.getReturnType())) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    appendVirtualApp(p);
                }
            });
            hooked++;
            Log.i("[设备空间] hook 应用列表方法 DeviceAppConfigManager." + m.getName());
        }
        if (hooked == 0) {
            StringBuilder sb = new StringBuilder();
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterTypes().length == 0 && !Modifier.isStatic(m.getModifiers())) {
                    sb.append(m.getName()).append(':').append(m.getReturnType().getSimpleName()).append(' ');
                }
            }
            Log.i("[设备空间] 未找到应用列表方法；无参方法: " + sb);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void appendVirtualApp(XC_MethodHook.MethodHookParam p) {
        if (!registered || virtualApp == null) return;
        Object r = p.getResult();
        if (!(r instanceof List)) return;
        List list = (List) r;
        for (Object o : list) {
            if (o != null && !deviceAppCls.isInstance(o)) return; // 不是 DeviceApp 列表
            try {
                if (SELF_PKG.equals(XposedHelpers.callMethod(o, "getPackageName"))) return;
            } catch (Throwable ignored) {
            }
        }
        try {
            list.add(virtualApp);
        } catch (Throwable t) {
            List copy = new CopyOnWriteArrayList(list);
            copy.add(virtualApp);
            p.setResult(copy);
        }
    }

    // ------------------------------------------------------------ 2. 应用配置

    private static void installConfigHooks() {
        Class<?> c = XposedHelpers.findClassIfExists("com.heytap.mydevices.core.config.ConfigurationManager", loader);
        if (c == null) {
            Log.i("[设备空间] 找不到 ConfigurationManager");
            return;
        }
        for (Field f : c.getDeclaredFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && Map.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                mapField = f;
                break;
            }
        }
        XposedHelpers.findAndHookMethod(c, "getAppConfigurations", new XC_MethodHook() {
            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            protected void afterHookedMethod(MethodHookParam p) {
                cfgMgr = p.thisObject;
                if (!registered || virtualConfig == null) return;
                Object r = p.getResult();
                if (!(r instanceof List)) return;
                List list = (List) r;
                for (Object o : list) {
                    try {
                        if (SELF_PKG.equals(XposedHelpers.callMethod(o, "getPackageName"))) return;
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    list.add(virtualConfig);
                } catch (Throwable t) {
                    List copy = new ArrayList(list);
                    copy.add(virtualConfig);
                    p.setResult(copy);
                }
            }
        });
        XposedHelpers.findAndHookMethod(c, "getOrParseCardXmlConfig", String.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                cfgMgr = p.thisObject;
                if (registered && virtualConfig != null && SELF_PKG.equals(p.args[0])) p.setResult(virtualConfig);
            }
        });
        XC_MethodHook put = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                cfgMgr = p.thisObject;
                putInConfigMap();
            }

            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                putInConfigMap();
            }
        };
        XposedHelpers.findAndHookMethod(c, "queryAppConfig", put);
        Log.i("[设备空间] 配置 hook 已安装，Map 字段=" + (mapField == null ? "未找到" : mapField.getName()));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void putInConfigMap() {
        try {
            if (!registered || virtualConfig == null || cfgMgr == null || mapField == null) return;
            Map m = (Map) mapField.get(cfgMgr);
            if (m != null) m.put(SELF_PKG, virtualConfig);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ 3. 观察者

    private static void installObserverHooks() {
        Class<?> aam = XposedHelpers.findClassIfExists("com.heytap.mydevices.core.agent.AppAgentManager", loader);
        Class<?> iobs = XposedHelpers.findClassIfExists("com.oplus.mydevices.domain.ports.scanner.IDeviceAppObserver", loader);
        if (aam == null || iobs == null) {
            Log.i("[设备空间] 找不到 AppAgentManager 或 IDeviceAppObserver");
            return;
        }
        for (Method m : iobs.getDeclaredMethods()) {
            Class<?>[] ps = m.getParameterTypes();
            if (m.getName().equals("onDeviceAdd") && ps.length == 1) obsAdd = m;
            else if (m.getName().equals("onDeviceUpdated") && ps.length == 1) obsUpdated = m;
            else if (m.getName().equals("onDeviceConnectionStateChange") && ps.length == 2) {
                obsConn = m;
                connectStateCls = ps[1];
            }
        }
        XposedHelpers.findAndHookMethod(aam, "addDeviceObserver", String.class, iobs, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam p) {
                if (!SELF_PKG.equals(p.args[0])) return;
                observer = p.args[1];
                observerAdded = false;
                lastPushedConnected = null;
                Log.i("[设备空间] 捕获到观察者: " + observer.getClass().getName());
                hookObserverRemoval(observer.getClass());
                worker.post(new Runnable() { public void run() { pushObserverState(); } });
            }
        });
        XposedHelpers.findAndHookMethod(aam, "removeDeviceObserver", String.class, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                if (SELF_PKG.equals(p.args[0]) || DEVICE_ID.equals(p.args[0])) {
                    p.setResult(null);
                    worker.postDelayed(new Runnable() { public void run() { reinject(); } }, 1000);
                }
            }
        });
    }

    private static void hookObserverRemoval(Class<?> cls) {
        if (observerRemoveHooked) return;
        try {
            XposedBridge.hookAllMethods(cls, "onDeviceRemoved", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (p.args.length > 0 && (SELF_PKG.equals(p.args[0]) || DEVICE_ID.equals(p.args[0]))) {
                        p.setResult(null);
                        observerAdded = false;
                        lastPushedConnected = null;
                        worker.postDelayed(new Runnable() { public void run() { reinject(); } }, 1000);
                    }
                }
            });
            observerRemoveHooked = true;
        } catch (Throwable t) {
            Log.i("[设备空间] hook onDeviceRemoved 失败: " + t);
        }
    }

    private static void reinject() {
        if (worker == null) return;
        worker.post(new Runnable() {
            @Override
            public void run() {
                putInConfigMap();
                pushObserverState();
            }
        });
    }

    private static void pushObserverState() {
        try {
            if (!registered || observer == null || obsAdd == null || obsUpdated == null) return;
            if (!observerAdded) {
                obsAdd.invoke(observer, DEVICE_ID);
                observerAdded = true;
                Log.i("[设备空间] onDeviceAdd 已推送");
            } else {
                obsUpdated.invoke(observer, DEVICE_ID);
            }
            if (obsConn != null && connectStateCls != null
                    && !Boolean.valueOf(connected).equals(lastPushedConnected)) {
                try {
                    Object st = enumConst(connectStateCls, connected ? "CONNECTED" : "DISCONNECTED");
                    obsConn.invoke(observer, DEVICE_ID, st);
                    lastPushedConnected = connected;
                } catch (Throwable t) {
                    Log.i("[设备空间] 推送连接状态失败: " + t);
                    // 失败时不更新已推送状态，下次 reinject 继续重试。
                }
            }
        } catch (Throwable t) {
            Log.i("[设备空间] 推送观察者状态失败: " + t);
        }
    }

    // ------------------------------------------------------------ 4. 设备查询

    private static void installQueryHooks() {
        Class<?> scanner = XposedHelpers.findClassIfExists("com.heytap.mydevices.core.device.DeviceAppScannerImpl", loader);
        if (scanner == null) {
            Log.i("[设备空间] 找不到 DeviceAppScannerImpl");
            return;
        }
        for (Method m : scanner.getDeclaredMethods()) {
            Class<?> ret = m.getReturnType();
            if (ret.isPrimitive() || ret == Object.class || ret.getName().startsWith("java.")) continue;
            try {
                Method qa = ret.getDeclaredMethod("queryAllDevices", String.class);
                Method qb = ret.getDeclaredMethod("queryDeviceById", String.class, String.class);
                if (!List.class.isAssignableFrom(qa.getReturnType()) || qb.getReturnType() != String.class) continue;
                XposedBridge.hookMethod(qa, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!isVirtualUri(p.args[0])) return;
                        String j = safeJson();
                        List<String> out = new ArrayList<>();
                        if (j != null) out.add(j);
                        p.setResult(out);
                    }
                });
                XposedBridge.hookMethod(qb, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam p) {
                        if (!isVirtualUri(p.args[0])) return;
                        String j = safeJson();
                        p.setResult(j == null ? "" : j);
                    }
                });
                Log.i("[设备空间] 已 hook 设备查询类 " + ret.getName());
                return;
            } catch (NoSuchMethodException ignored) {
            }
        }
        Log.i("[设备空间] 未发现设备查询类");
    }

    private static Object enumConst(Class<?> cls, String n) {
        Object[] cs = cls.getEnumConstants();
        if (cs != null) {
            for (Object c : cs) {
                if (n.equals(String.valueOf(c))) return c;
            }
        }
        throw new IllegalArgumentException("枚举 " + cls.getName() + " 没有常量 " + n);
    }

    private static boolean isVirtualUri(Object uri) {
        return uri != null && String.valueOf(uri).contains(VIRTUAL_AUTHORITY);
    }

    private static String safeJson() {
        try {
            return registered ? deviceJson() : null;
        } catch (Throwable t) {
            Log.i("[设备空间] 生成 JSON 失败: " + t);
            return null;
        }
    }

    private static String deviceJson() throws Exception {
        String bn = btBandName();
        if (bn != null && !bn.isEmpty() && !bn.equals(name)) {
            name = bn;
            persist();
            Log.i("[设备空间] 查询时蓝牙名更新为 " + name);
        }
        long now = System.currentTimeMillis();
        boolean conn = connected;
        JSONArray bi = new JSONArray();
        JSONArray bl = new JSONArray();
        if (battery >= 0 && battery <= 100) {
            bi.put(new JSONObject().put("batteryType", "SINGLE").put("value", battery).put("charge", false));
            bl.put(battery);
        }
        JSONObject o = new JSONObject();
        o.put("autoSwitch", false);
        o.put("mBatteryInfoList", bi);
        o.put("mBatteryList", bl);
        o.put("cardStyle", 0);
        o.put("connectProtocol", 0);
        o.put("connection", new JSONObject()
                .put("connectState", conn ? "CONNECTED" : "DISCONNECTED")
                .put("coordinationState", "CAST")
                .put("lastConnectTime", connectTime)
                .put("lastDisconnectTime", conn ? 0 : now));
        o.put("data", "");
        o.put("mDeviceId", DEVICE_ID);
        o.put("feature", 0);
        o.put("iconUrl", "");
        o.put("isActive", conn);
        o.put("isSupportNoiseCanceling", false);
        o.put("linkageVersion", 0);
        o.put("mActionMenuList", new JSONArray());
        o.put("mAuthority", VIRTUAL_AUTHORITY);
        o.put("mConnectState", conn ? "CONNECTED" : "DISCONNECTED");
        o.put("mConnectTime", connectTime);
        o.put("mDeviceIcon", -1);
        o.put("mIconUrl", "");
        o.put("mIsSupportAudioConnect", false);
        o.put("mIsSupportMultiConnect", false);
        o.put("mPriority", 0);
        o.put("mTemplateList", new JSONArray());
        o.put("mMacAddress", "");
        o.put("modelId", "");
        o.put("mDeviceName", name);
        o.put("shortcuts", new JSONArray());
        o.put("status", 0);
        o.put("switchMenuList", new JSONArray());
        o.put("timestamp", now);
        o.put("mDeviceType", "WRISTBAND");
        o.put("versionCode", 1);
        o.put("videoUrl", "");
        o.put("associatedPackageName", SELF_PKG);
        return o.toString();
    }

    // ------------------------------------------------------------ 5. 图标

    private static boolean isOurs(Object device) {
        if (device == null) return false;
        try {
            Object pkg = XposedHelpers.callMethod(device, "getDeviceAppPackage");
            if (SELF_PKG.equals(pkg)) return true;
        } catch (Throwable ignored) {
        }
        try {
            return DEVICE_ID.equals(XposedHelpers.callMethod(device, "getDeviceId"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void installIconHooks() {
        Class<?> kt = XposedHelpers.findClassIfExists("com.oplus.mydevices.domain.entities.device.DeviceInfoKt", loader);
        Class<?> idev = XposedHelpers.findClassIfExists("com.oplus.mydevices.domain.ports.device.IDevice", loader);
        if (kt != null && idev != null) {
            XposedHelpers.findAndHookMethod(kt, "getPluginLookupPackage", idev, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (isOurs(p.args[0])) p.setResult(HOST);
                }
            });
        }
        Class<?> conv = XposedHelpers.findClassIfExists("com.heytap.mydevices.core.converter.product.DeviceIconConverter", loader);
        if (conv != null && idev != null) {
            XposedHelpers.findAndHookMethod(conv, "getDeviceBitmapIcon", idev, int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (isOurs(p.args[0])) p.setResult(drawIcon((Integer) p.args[1]));
                }
            });
            // 设备空间实际走的是“图标地址”：为我们的设备返回自己生成的 PNG（写在设备空间自己的缓存目录里）
            XposedHelpers.findAndHookMethod(conv, "convertIconUri", idev, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!isOurs(p.args[0])) return;
                    File f = iconFile();
                    if (f != null) {
                        p.setResult(Uri.fromFile(f).toString());
                        if (ICON_LOG.incrementAndGet() <= 3) Log.i("[设备空间] convertIconUri 返回自制图标 " + f.getName());
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    // 学习其他设备的图标地址形态（只记录形态，MAC 已打码）
                    if (isOurs(p.args[0]) || OTHER_ICON_LOG.incrementAndGet() > 6) return;
                    Log.i("[设备空间] 其他设备 convertIconUri 形态: " + shape(p.getResult()));
                }
            });
            XposedHelpers.findAndHookMethod(conv, "getIconFileByRawUri", idev, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam p) {
                    if (!isOurs(p.args[0])) return;
                    File f = iconFile();
                    if (f != null) {
                        p.setResult(f);
                        if (ICON_LOG.incrementAndGet() <= 6) Log.i("[设备空间] getIconFileByRawUri 返回自制图标");
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam p) {
                    if (isOurs(p.args[0]) || OTHER_ICON_LOG.incrementAndGet() > 6) return;
                    Object r = p.getResult();
                    Log.i("[设备空间] 其他设备 getIconFileByRawUri 形态: " + (r == null ? "null" : shape(r.toString())));
                }
            });
        }
    }

    private static volatile Bitmap assetIcon;

    /** 读取内置的手环 11 Pro 官方图（黑色表带 / 橙蓝表盘，1008x1008 透明底） */
    private static Bitmap loadAssetIcon() {
        Bitmap b = assetIcon;
        if (b != null) return b;
        try {
            b = BandIconData.decode();
            if (b != null) assetIcon = b;
            Log.i("[设备空间] 内置手环图标解码成功 " + (b == null ? "null" : b.getWidth() + "x" + b.getHeight()));
        } catch (Throwable t) {
            Log.i("[设备空间] 加载内置手环图标失败: " + t);
        }
        return b;
    }

    private static synchronized File iconFile() {
        try {
            File f = new File(appCtx.getCacheDir(), "bcbx_band_icon_v3.png");
            if (!f.exists() || f.length() == 0) {
                Bitmap b = drawIcon(512);
                try (FileOutputStream o = new FileOutputStream(f)) {
                    b.compress(Bitmap.CompressFormat.PNG, 100, o);
                }
            }
            return f;
        } catch (Throwable t) {
            Log.i("[设备空间] 生成图标文件失败: " + t);
            return null;
        }
    }

    private static String shape(Object o) {
        if (o == null) return "null";
        String s = String.valueOf(o).replaceAll("([0-9A-Fa-f]{2}[:\\-]){5}[0-9A-Fa-f]{2}", "xx:xx:xx:xx:xx:xx");
        return s.length() > 160 ? s.substring(0, 160) + "..." : s;
    }

    /** 手环图标：优先用内置官方产品图，失败时退回程序绘制的示意图。 */
    private static Bitmap drawIcon(int size) {
        int s = size > 32 ? size : 256;
        Bitmap src = loadAssetIcon();
        if (src != null) {
            try {
                if (src.getWidth() == s && src.getHeight() == s) return src;
                return Bitmap.createScaledBitmap(src, s, s, true);
            } catch (Throwable ignored) {
            }
        }
        Bitmap bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float w = s;
        p.setColor(Color.rgb(60, 64, 72));
        c.drawRoundRect(new RectF(w * 0.40f, w * 0.04f, w * 0.60f, w * 0.96f), w * 0.06f, w * 0.06f, p);
        p.setColor(Color.rgb(28, 30, 34));
        c.drawRoundRect(new RectF(w * 0.30f, w * 0.26f, w * 0.70f, w * 0.74f), w * 0.10f, w * 0.10f, p);
        p.setColor(Color.rgb(20, 22, 26));
        c.drawRoundRect(new RectF(w * 0.33f, w * 0.29f, w * 0.67f, w * 0.71f), w * 0.08f, w * 0.08f, p);
        p.setColor(Color.rgb(120, 200, 255));
        c.drawRoundRect(new RectF(w * 0.40f, w * 0.40f, w * 0.60f, w * 0.46f), w * 0.02f, w * 0.02f, p);
        return bmp;
    }
}
