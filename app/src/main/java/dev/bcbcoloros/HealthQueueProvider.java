package dev.bcbcoloros;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Binder;
import android.os.Process;

/**
 * v0.6 健康数据中转队列：
 * 华为健康进程（:DaemonService）采集到的健康点 -> insert 到这里；
 * OPPO 健康主进程的导入器 -> query 待处理行 -> 写入 OPPO 后 delete。
 * 只接受本模块、com.huawei.health、com.heytap.health 三个 UID 访问。
 */
public class HealthQueueProvider extends ContentProvider {

    private static final UriMatcher M = new UriMatcher(UriMatcher.NO_MATCH);
    static {
        M.addURI(Constants.QUEUE_AUTHORITY, "add", 1);
        M.addURI(Constants.QUEUE_AUTHORITY, "pending", 2);
        M.addURI(Constants.QUEUE_AUTHORITY, "bump", 3);
        M.addURI(Constants.QUEUE_AUTHORITY, "del", 4);
    }

    private DB db;

    @Override
    public boolean onCreate() {
        db = new DB(getContext());
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] proj, String sel, String[] args, String sort) {
        if (!callerOk()) return null;
        if (M.match(uri) != 2) return null;
        try {
            return db.getReadableDatabase().rawQuery(
                    "SELECT _id, ts, type, payload FROM queue WHERE state=0 ORDER BY _id LIMIT 400", null);
        } catch (Throwable t) {
            Log.i("[队] query 失败: " + t);
            return null;
        }
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        if (!callerOk()) return null;
        if (M.match(uri) != 1) return null;
        try {
            long ts = values == null || values.getAsLong("ts") == null
                    ? System.currentTimeMillis() : values.getAsLong("ts").longValue();
            int type = values == null || values.getAsInteger("type") == null
                    ? 0 : values.getAsInteger("type").intValue();
            String payload = values == null ? null : values.getAsString("payload");
            if (payload == null) return null;
            SQLiteDatabase d = db.getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("ts", ts);
            cv.put("type", type);
            cv.put("payload", payload);
            cv.put("state", 0);
            long id = d.insert("queue", null, cv);
            getContext().getContentResolver().notifyChange(
                    Uri.parse("content://" + Constants.QUEUE_AUTHORITY), null);
            return Uri.parse("content://" + Constants.QUEUE_AUTHORITY + "/add/" + id);
        } catch (Throwable t) {
            Log.i("[队] insert 失败: " + t);
            return null;
        }
    }

    @Override
    public int update(Uri uri, ContentValues values, String sel, String[] args) {
        if (!callerOk()) return 0;
        int m = M.match(uri);
        try {
            SQLiteDatabase d = db.getWritableDatabase();
            if (m == 3) { // bump：重试计数 +1；超过 5 次放弃
                d.execSQL("UPDATE queue SET state=state+1 WHERE " + sel, args);
                int n = 0;
                Cursor c = d.rawQuery("SELECT count(*) FROM queue WHERE state>=5", null);
                if (c.moveToFirst()) n = c.getInt(0);
                c.close();
                d.execSQL("DELETE FROM queue WHERE state>=5");
                return n;
            }
            if (m == 4) { // del：写成功，出队
                return d.delete("queue", sel, args);
            }
        } catch (Throwable t) {
            Log.i("[队] update 失败: " + t);
        }
        return 0;
    }

    @Override
    public int delete(Uri uri, String sel, String[] args) {
        if (!callerOk()) return 0;
        if (M.match(uri) != 4) return 0;
        try {
            return db.getWritableDatabase().delete("queue", sel, args);
        } catch (Throwable t) {
            Log.i("[队] delete 失败: " + t);
            return 0;
        }
    }

    private boolean callerOk() {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) return true;
        try {
            String[] pkgs = getContext().getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if ("com.huawei.health".equals(p) || "com.heytap.health".equals(p)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static class DB extends SQLiteOpenHelper {
        DB(android.content.Context c) {
            super(c, "bcbx_queue.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase d) {
            d.execSQL("CREATE TABLE IF NOT EXISTS queue("
                    + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "ts INTEGER,"
                    + "type INTEGER,"
                    + "payload TEXT,"
                    + "state INTEGER DEFAULT 0)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase d, int o, int n) {
        }
    }
}
