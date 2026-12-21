package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v0.6.2 队列接收入口（运行在 dev.bcbcoloros 自身进程，不依赖 Xposed）：
 * 华为健康进程用带共享身份的广播把采集批发送过来，这里写入中转队列 DB。
 * 队列 DB 文件与 HealthQueueProvider 共用同一个 bcbx_queue.db。
 * 只接受 UID 属于 com.huawei.health 的发送方（API 34+ getSentFromUid）。
 */
public class HealthQueueReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (intent == null || context == null) return;
            if (!Constants.ACTION_HEALTH_RECORD.equals(intent.getAction())) return;
            if (!trustedSender(context)) return;
            String batch = intent.getStringExtra("batch");
            if (batch == null || batch.length() == 0) return;
            JSONArray arr = new JSONArray(batch);
            SQLiteDatabase db = context.openOrCreateDatabase("bcbx_queue.db", Context.MODE_PRIVATE, null);
            try {
                db.execSQL("CREATE TABLE IF NOT EXISTS queue("
                        + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "ts INTEGER,"
                        + "type INTEGER,"
                        + "payload TEXT,"
                        + "state INTEGER DEFAULT 0)");
                db.beginTransaction();
                try {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        ContentValues cv = new ContentValues();
                        cv.put("ts", System.currentTimeMillis());
                        cv.put("type", o.optInt("t", 0));
                        cv.put("payload", o.toString());
                        cv.put("state", 0);
                        db.insert("queue", null, cv);
                    }
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            } finally {
                db.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean trustedSender(Context context) {
        try {
            int uid = getSentFromUid();
            if (uid < 0) return false;
            if (uid == android.os.Process.myUid()) return true;
            PackageManager pm = context.getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if ("com.huawei.health".equals(p)) return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }
}
