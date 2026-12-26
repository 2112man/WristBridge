package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/**
 * 只读状态页的进程内状态上报器：每个被 LSPosed 注入的目标进程按需回复自己的运行状态。
 * 只接受 dev.bcbcoloros（UI 自己）UID 发出的请求；响应带一次性 nonce，避免其它 App 伪造状态。
 */
final class StatusCenter {
    static final String ACTION_REQUEST = "dev.bcbcoloros.UI_STATUS_REQUEST";
    static final String ACTION_RESPONSE = "dev.bcbcoloros.UI_STATUS_RESPONSE";
    static final String ACTION_DEBUG_REQUEST = "dev.bcbcoloros.UI_DEBUG_REQUEST";
    static final String ACTION_DEBUG_RESPONSE = "dev.bcbcoloros.UI_DEBUG_RESPONSE";
    static final String ACTION_MOON_RESULT = "dev.bcbcoloros.UI_MOON_RESULT";
    private static final String UI_PKG = "dev.bcbcoloros";
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static volatile Context appCtx;
    private static volatile String role = "";

    private StatusCenter() {}

    static void register(Context ctx, String roleName) {
        if (ctx == null || roleName == null) return;
        ConfigCenter.install(ctx);
        if (!REGISTERED.compareAndSet(false, true)) return;
        appCtx = ctx;
        role = roleName;
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    try {
                        if (i == null) return;
                        String action = i.getAction();
                        if (!ACTION_REQUEST.equals(action) && !ACTION_DEBUG_REQUEST.equals(action)) return;
                        int appUid = appCtx.getPackageManager().getPackageUid(UI_PKG, 0);
                        int sender = getSentFromUid();
                        if (sender != appUid) {
                            Log.i("[状态] 拒绝非 UI 请求 role=" + role + " sender=" + sender);
                            return;
                        }
                        if (ACTION_DEBUG_REQUEST.equals(action)) {
                            if ("systemui".equals(role)) {
                                String inject = i.getStringExtra("inject");
                                if (inject != null) {
                                    LiveWindowSide.injectDebugSeedling(inject, i.getBooleanExtra("inject_end", false),
                                            i.getStringExtra("debug_id"), i.getStringExtra("debug_nonce"));
                                }
                                String injectLive = i.getStringExtra("inject_live");
                                if (injectLive != null) {
                                    LiveWindowSide.injectDebugLiveAlert(injectLive, i.getBooleanExtra("inject_live_end", false),
                                            i.getStringExtra("debug_id"), i.getStringExtra("debug_nonce"));
                                }
                                if (i.getBooleanExtra("clear", false)) LiveWindowSide.clearDebugRecords();
                            }
                            respondDebug(i.getStringExtra("nonce"));
                        } else {
                            respond(i.getStringExtra("nonce"));
                        }
                    } catch (Throwable t) {
                        Log.i("[状态] 请求处理失败 role=" + role + ": " + t);
                    }
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_REQUEST);
            filter.addAction(ACTION_DEBUG_REQUEST);
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            Log.i("[状态] 状态上报已注册 role=" + role);
        } catch (Throwable t) {
            REGISTERED.set(false);
            Log.i("[状态] 注册失败 role=" + role + ": " + t);
        }
    }

    /** UI 进程调用：向所有相关目标包请求一次最新状态。 */
    static void requestStatus(Context ctx, String nonce) {
        if (ctx == null || nonce == null) return;
        String[] targets = {
                "android",
                "com.huawei.health",
                "com.heytap.health",
                "com.heytap.mydevices",
                "com.coloros.alarmclock",
                "com.android.systemui"
        };
        for (String pkg : targets) {
            try {
                Intent i = new Intent(ACTION_REQUEST);
                i.setPackage(pkg);
                i.putExtra("nonce", nonce);
                Shared.broadcast(ctx, i);
            } catch (Throwable t) {
                Log.i("[状态] 请求 " + pkg + " 失败: " + t);
            }
        }
    }

    /** 调试页调用：只向 SystemUI 请求最近捕获的实况窗卡片记录。 */
    static void requestDebugData(Context ctx, String nonce) {
        requestDebugData(ctx, nonce, false);
    }

    static void requestDebugData(Context ctx, String nonce, boolean clear) {
        if (ctx == null || nonce == null) return;
        try {
            Intent i = new Intent(ACTION_DEBUG_REQUEST);
            i.setPackage("com.android.systemui");
            i.putExtra("nonce", nonce);
            i.putExtra("clear", clear);
            Shared.broadcast(ctx, i);
        } catch (Throwable t) {
            Log.i("[状态] 请求调试数据失败: " + t);
        }
    }

    /**
     * 调试页调用：向 SystemUI 注入一条伪造的高德 Seedling 原始 JSON（endOnly=true 时改为结束该卡）。
     * 走与真实 Seedling 卡片相同的解析/转发链路；接收端仍按 UI UID 校验发送方。
     */
    static void injectDebugSeedling(Context ctx, String rawJson, String debugId, String debugNonce, boolean endOnly) {
        if (ctx == null || rawJson == null) return;
        try {
            Intent i = new Intent(ACTION_DEBUG_REQUEST);
            i.setPackage("com.android.systemui");
            i.putExtra("inject", rawJson);
            i.putExtra("inject_end", endOnly);
            i.putExtra("debug_id", debugId);
            i.putExtra("debug_nonce", debugNonce);
            Shared.broadcast(ctx, i);
        } catch (Throwable t) {
            Log.i("[状态] 请求调试注入失败: " + t);
        }
    }

    /**
     * 调试页调用：向 SystemUI 注入一条伪造的 LiveAlert（OPPO 通知型流体云）事件。
     * 走与真实 LiveAlert 通知相同的入队/回执/门控链路，用于没有真实订单样本时验证
     * 美团/淘宝闪购/滴滴等通知型流体云。
     */
    static void injectDebugLiveAlert(Context ctx, String rawJson, String debugId, String debugNonce, boolean endOnly) {
        if (ctx == null || rawJson == null) return;
        try {
            Intent i = new Intent(ACTION_DEBUG_REQUEST);
            i.setPackage("com.android.systemui");
            i.putExtra("inject_live", rawJson);
            i.putExtra("inject_live_end", endOnly);
            i.putExtra("debug_id", debugId);
            i.putExtra("debug_nonce", debugNonce);
            Shared.broadcast(ctx, i);
        } catch (Throwable t) {
            Log.i("[状态] 请求 LiveAlert 调试注入失败: " + t);
        }
    }

    private static void respondDebug(String nonce) {
        if (nonce == null || appCtx == null || !"systemui".equals(role)) return;
        try {
            JSONObject o = new JSONObject();
            o.put("role", role);
            o.put("ts", System.currentTimeMillis());
            o.put("records", LiveWindowSide.debugRecordsSnapshot());
            Intent resp = new Intent(ACTION_DEBUG_RESPONSE);
            resp.setPackage(UI_PKG);
            resp.putExtra("nonce", nonce);
            resp.putExtra("payload", o.toString());
            appCtx.sendBroadcast(resp);
        } catch (Throwable t) {
            Log.i("[状态] 回复调试数据失败: " + t);
        }
    }

    private static void respond(String nonce) {
        if (nonce == null || nonce.length() == 0 || appCtx == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("role", role);
            o.put("ts", System.currentTimeMillis());
            o.put("config", ConfigCenter.toJson());
            if ("system_server".equals(role)) {
                o.put("loaded", true);
                o.put("dnd", Controllers.isDndOn(appCtx));
                o.put("hotspot", Controllers.isHotspotOn(appCtx));
            } else if ("oppo_main".equals(role)) {
                o.put("loaded", true);
                HeytapImport.fillStatus(o);
            } else if ("oppo_daemon".equals(role)) {
                o.put("loaded", true);
            } else if ("huawei_daemon".equals(role)) {
                o.put("loaded", true);
                HuaweiCapture.fillStatus(o);
                RingBridge.fillStatus(o);
                MdBridge.fillStatus(o);
            } else if ("huawei_main".equals(role) || "huawei_phone".equals(role)) {
                o.put("loaded", true);
                MdBridge.fillStatus(o);
            } else if ("mydevices".equals(role)) {
                o.put("loaded", true);
                MyDevicesSide.fillStatus(o);
            } else if ("systemui".equals(role)) {
                o.put("loaded", true);
                LiveWindowSide.fillStatus(o);
            } else if ("alarmclock".equals(role)) {
                o.put("loaded", true);
            }
            Intent resp = new Intent(ACTION_RESPONSE);
            resp.setPackage(UI_PKG);
            resp.putExtra("nonce", nonce);
            resp.putExtra("role", role);
            resp.putExtra("payload", o.toString());
            appCtx.sendBroadcast(resp);
        } catch (Throwable t) {
            Log.i("[状态] 回复失败 role=" + role + ": " + t);
        }
    }
}
