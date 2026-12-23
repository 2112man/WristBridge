package dev.bcbcoloros;

import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.sqlite.SQLiteDatabase;
import android.os.Process;
import org.json.JSONArray;
import org.json.JSONObject;

/* JADX INFO: loaded from: classes2.dex */
public class HealthQueueReceiver extends BroadcastReceiver {
    @Override // android.content.BroadcastReceiver
    public void onReceive(Context context, Intent intent) {
        String batch;
        if (intent == null || context == null) {
            return;
        }
        try {
            if ("dev.bcbcoloros.HEALTH_RECORD".equals(intent.getAction()) && trustedSender(context) && (batch = intent.getStringExtra("batch")) != null && batch.length() != 0) {
                JSONArray arr = new JSONArray(batch);
                SQLiteDatabase db = context.openOrCreateDatabase("bcbx_queue.db", 0, null);
                try {
                    db.execSQL("CREATE TABLE IF NOT EXISTS queue(_id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,type INTEGER,payload TEXT,state INTEGER DEFAULT 0)");
                    db.beginTransaction();
                    for (int i = 0; i < arr.length(); i++) {
                        try {
                            JSONObject o = arr.optJSONObject(i);
                            if (o != null) {
                                ContentValues cv = new ContentValues();
                                cv.put("ts", Long.valueOf(System.currentTimeMillis()));
                                cv.put("type", Integer.valueOf(o.optInt("t", 0)));
                                cv.put("payload", o.toString());
                                cv.put("state", (Integer) 0);
                                db.insert("queue", null, cv);
                            }
                        } catch (Throwable th) {
                            db.endTransaction();
                            throw th;
                        }
                    }
                    db.setTransactionSuccessful();
                    db.endTransaction();
                    db.close();
                } catch (Throwable th2) {
                    db.close();
                    throw th2;
                }
            }
        } catch (Throwable th3) {
        }
    }

    private boolean trustedSender(Context context) {
        try {
            int uid = getSentFromUid();
            if (uid < 0) {
                return false;
            }
            if (uid == Process.myUid()) {
                return true;
            }
            PackageManager pm = context.getPackageManager();
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if ("com.huawei.health".equals(p)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Throwable th) {
            return false;
        }
    }
}
