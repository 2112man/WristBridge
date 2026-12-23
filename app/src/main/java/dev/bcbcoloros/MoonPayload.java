package dev.bcbcoloros;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.json.JSONObject;

/**
 * v0.9.5 实况窗（弦月窗）推送载荷：与 Watch-bridge 的 MoonWindowPayload 等价。
 * 华为健康用 LIVE_NOTIFICATION_PUSH_JSON_STRING 接收这套 "notification.live.*" 字段。
 */
final class MoonPayload {

    private MoonPayload() {
    }

    /** 通知 key -> 32 位 nativeId（0x40000000 | sha256 前 4 字节混合） */
    static int identity(String key) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        return (d[3] & 255) | ((d[0] & 63) << 24) | 0x40000000 | ((d[1] & 255) << 16) | ((d[2] & 255) << 8);
    }

    /** 事件 -> 华为实时通知原生 JSON（op: 0 新建 1 更新 2 删除） */
    static JSONObject nativeJson(JSONObject ev, int op) throws Exception {
        int progress = ev.optInt("progress", -1);
        String title = ev.optString("title");
        String text = ev.optString("text");
        // 可选：调试注入的进度可视化模板（如高德打车 TAXI）。普通卡片保持 OTHER / 文本类型。
        String event = ev.optString("event", "");
        if (event == null || event.length() == 0) event = "OTHER";
        int liveType = ev.optInt("liveType", progress >= 0 ? 3 : 1);
        JSONObject feature = new JSONObject();
        if (progress >= 0) {
            feature.put("notification.live.feature.progressType", 0)
                    .put("notification.live.feature.indicatorType", 1)
                    .put("notification.live.feature.progress", progress)
                    .put("notification.live.feature.progressColor", -13534473)
                    .put("notification.live.feature.progressBgColor", 419430400);
        }
        return new JSONObject()
                .put("packageName", ev.getString("package"))
                .put("notificationId", ev.getInt("nativeId"))
                .put("notificationKey", ev.getString("key"))
                .put("title", title)
                .put("text", text)
                .put("notification.live.operation", op)
                .put("notification.live.type", liveType)
                .put("notification.live.event", event)
                .put("notification.live.titleOverlay", title)
                .put("notification.live.contentOverlay", text)
                .put("notification.live.feature", feature)
                .put("notification.live.capsule", new JSONObject()
                        .put("notification.live.capsuleStatus", op == 2 ? 0 : 1)
                        .put("notification.live.capsuleType", 1)
                        .put("notification.live.capsuleTitle", title)
                        .put("notification.live.capsuleContent", text)
                        .put("notification.live.capsuleRemind", op == 0));
    }
}
