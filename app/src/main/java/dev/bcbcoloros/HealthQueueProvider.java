package dev.bcbcoloros;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.UriMatcher;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Binder;
import android.os.Process;

/* JADX INFO: loaded from: classes2.dex */
public class HealthQueueProvider extends ContentProvider {
    private static final UriMatcher M = new UriMatcher(-1);
    private DB db;

    static {
        M.addURI("dev.bcbcoloros.healthqueue", "add", 1);
        M.addURI("dev.bcbcoloros.healthqueue", "pending", 2);
        M.addURI("dev.bcbcoloros.healthqueue", "bump", 3);
        M.addURI("dev.bcbcoloros.healthqueue", "del", 4);
    }

    @Override // android.content.ContentProvider
    public boolean onCreate() {
        this.db = new DB(getContext());
        return true;
    }

    @Override // android.content.ContentProvider
    public Cursor query(Uri uri, String[] proj, String sel, String[] args, String sort) {
        if (!callerOk() || M.match(uri) != 2) {
            return null;
        }
        try {
            return this.db.getReadableDatabase().rawQuery("SELECT _id, ts, type, payload FROM queue WHERE state=0 ORDER BY _id LIMIT 400", null);
        } catch (Throwable t) {
            Log.i("[队] query 失败: " + t);
            return null;
        }
    }

    @Override // android.content.ContentProvider
    public String getType(Uri uri) {
        return null;
    }

    @Override // android.content.ContentProvider
    public Uri insert(Uri uri, ContentValues values) {
        long ts = System.currentTimeMillis();
        int type;
        if (!callerOk() || M.match(uri) != 1) {
            return null;
        }
        if (values != null) {
            try {
                ts = values.getAsLong("ts") == null ? System.currentTimeMillis() : values.getAsLong("ts").longValue();
            } catch (Throwable t) {
                Log.i("[队] insert 失败: " + t);
                return null;
            }
        }
        if (values == null || values.getAsInteger("type") == null) {
            type = 0;
        } else {
            type = values.getAsInteger("type").intValue();
        }
        String payload = values == null ? null : values.getAsString("payload");
        if (payload == null) {
            return null;
        }
        SQLiteDatabase d = this.db.getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("ts", Long.valueOf(ts));
        cv.put("type", Integer.valueOf(type));
        cv.put("payload", payload);
        cv.put("state", (Integer) 0);
        long id = d.insert("queue", null, cv);
        getContext().getContentResolver().notifyChange(Uri.parse("content://dev.bcbcoloros.healthqueue"), null);
        return Uri.parse("content://dev.bcbcoloros.healthqueue/add/" + id);
    }

    @Override // android.content.ContentProvider
    public int update(Uri uri, ContentValues values, String sel, String[] args) {
        if (!callerOk()) {
            return 0;
        }
        int m = M.match(uri);
        try {
            SQLiteDatabase d = this.db.getWritableDatabase();
            if (m == 3) {
                d.execSQL("UPDATE queue SET state=state+1 WHERE " + sel, args);
                Cursor c = d.rawQuery("SELECT count(*) FROM queue WHERE state>=5", null);
                int n = c.moveToFirst() ? c.getInt(0) : 0;
                c.close();
                d.execSQL("DELETE FROM queue WHERE state>=5");
                return n;
            }
            if (m == 4) {
                return d.delete("queue", sel, args);
            }
            return 0;
        } catch (Throwable t) {
            Log.i("[队] update 失败: " + t);
        }
        return 0;
    }

    @Override // android.content.ContentProvider
    public int delete(Uri uri, String sel, String[] args) {
        if (!callerOk() || M.match(uri) != 4) {
            return 0;
        }
        try {
            return this.db.getWritableDatabase().delete("queue", sel, args);
        } catch (Throwable t) {
            Log.i("[队] delete 失败: " + t);
            return 0;
        }
    }

    private boolean callerOk() {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) {
            return true;
        }
        try {
            String[] pkgs = getContext().getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if ("com.huawei.health".equals(p) || "com.heytap.health".equals(p)) {
                        return true;
                    }
                }
            }
        } catch (Throwable th) {
        }
        return false;
    }

    private static class DB extends SQLiteOpenHelper {
        DB(Context c) {
            super(c, "bcbx_queue.db", (SQLiteDatabase.CursorFactory) null, 1);
        }

        @Override // android.database.sqlite.SQLiteOpenHelper
        public void onCreate(SQLiteDatabase d) {
            d.execSQL("CREATE TABLE IF NOT EXISTS queue(_id INTEGER PRIMARY KEY AUTOINCREMENT,ts INTEGER,type INTEGER,payload TEXT,state INTEGER DEFAULT 0)");
        }

        @Override // android.database.sqlite.SQLiteOpenHelper
        public void onUpgrade(SQLiteDatabase d, int o, int n) {
        }
    }
}
