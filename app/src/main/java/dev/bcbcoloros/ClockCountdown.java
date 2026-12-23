package dev.bcbcoloros;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * ColorOS 时钟「倒计时」→ 手环实况窗。
 *
 * 来源参照 Watch-bridge 0.1.206 的 ClockCountdownHook：读取时钟 App 的
 * content://com.coloros.alarmclock.alarmclock/timer_schedule，每 15s 刷新一次
 * 「剩余 mm:ss」与进度，转成 clock-countdown:<id> 的华为实况窗事件。
 * 运行在 com.coloros.alarmclock 进程内（同包 UID，provider 可读）。
 */
final class ClockCountdown {
    private static final Uri SCHEDULES = Uri.parse("content://com.coloros.alarmclock.alarmclock/timer_schedule");
    private static final String[] COLUMNS = {"_id", "state", "duration", "alert_time", "pause_remain_time"};
    private static final long UPDATE_MS = 15000L;

    private static Context ctx;
    private static Handler worker;
    private static final Map<String, Long> sentRemaining = new HashMap<String, Long>();
    private static final Map<String, String> sentSig = new HashMap<String, String>();
    private static int failures = 0;
    private static long lastReadFailLog = 0;

    private static final Runnable REFRESH = new Runnable() {
        @Override
        public void run() {
            refresh();
        }
    };

    private ClockCountdown() {
    }

    static void install(Context context) {
        try {
            if (context == null) return;
            ctx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
            HandlerThread ht = new HandlerThread("bcbx-countdown");
            ht.start();
            worker = new Handler(ht.getLooper());
            ctx.getContentResolver().registerContentObserver(SCHEDULES, true, new ContentObserver(worker) {
                @Override
                public void onChange(boolean selfChange) {
                    schedule(250L);
                }
            });
            ConfigCenter.addListener(new Runnable() {
                @Override
                public void run() {
                    schedule(250L);
                }
            });
            schedule(1000L);
            Log.i("[时钟] 倒计时实况窗监控已安装");
        } catch (Throwable t) {
            Log.i("[时钟] 倒计时监控安装失败: " + t);
        }
    }

    private static void schedule(long delay) {
        Handler w = worker;
        if (w == null) return;
        w.removeCallbacks(REFRESH);
        w.postDelayed(REFRESH, delay);
    }

    private static final class Timer {
        String id;
        boolean paused;
        long remainingMs;
        int progress;

        String title() {
            return paused ? "倒计时已暂停" : "倒计时";
        }

        String text() {
            long sec = ((remainingMs - 1) / 1000L) + 1L;
            if (sec >= 3600L) {
                return String.format(Locale.ROOT, "剩余 %d:%02d:%02d",
                        sec / 3600L, (sec / 60L) % 60L, sec % 60L);
            }
            return String.format(Locale.ROOT, "剩余 %02d:%02d", sec / 60L, sec % 60L);
        }

        String sig() {
            return paused + "|" + text() + "|" + progress;
        }
    }

    private static Map<String, Timer> readSchedules() {
        Map<String, Timer> out = new LinkedHashMap<String, Timer>();
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(SCHEDULES, COLUMNS, null, null, null);
            if (c == null) throw new IllegalStateException("TIMER_SCHEDULE_QUERY_NULL");
            long now = SystemClock.elapsedRealtime();
            while (c.moveToNext()) {
                String id = Long.toString(c.getLong(0));
                int state = c.getInt(1);
                if (state != 1 && state != 2) continue;
                long duration = c.getLong(2);
                long alertTime = c.getLong(3);
                long pauseRemain = c.getLong(4);
                boolean paused = state == 2;
                long remaining = paused ? pauseRemain : (alertTime - now);
                if (remaining <= 0) continue;
                int progress = -1;
                if (duration > 0) {
                    long elapsed = duration - Math.min(duration, remaining);
                    progress = (int) (((elapsed * 100.0d) / duration));
                    if (progress < 0) progress = 0;
                    if (progress > 100) progress = 100;
                }
                Timer t = new Timer();
                t.id = id;
                t.paused = paused;
                t.remainingMs = remaining;
                t.progress = progress;
                out.put(id, t);
            }
            return out;
        } catch (Throwable t) {
            long now = SystemClock.elapsedRealtime();
            if (now - lastReadFailLog > 30000L) {
                lastReadFailLog = now;
                Log.i("[时钟] 读取倒计时失败: " + t);
            }
            return null;
        } finally {
            if (c != null) {
                try { c.close(); } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void refresh() {
        try {
            if (ctx == null) return;
            Map<String, Timer> schedules = readSchedules();
            if (schedules == null) {
                if (failures < 4) {
                    failures++;
                    schedule(3000L);
                }
                return;
            }
            boolean okAll = true;
            boolean masterOn = ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE);
            if (!masterOn) {
                // 总开关关闭：结束已经显示给手环的倒计时卡片，并停止刷新（配置监听器会再次唤醒）
                for (String id : new ArrayList<String>(sentRemaining.keySet())) {
                    if (send(id, null, 2)) {
                        sentRemaining.remove(id);
                        sentSig.remove(id);
                    } else {
                        okAll = false;
                    }
                }
                if (!sentRemaining.isEmpty() && failures < 4) {
                    failures++;
                    schedule(3000L);
                }
                return;
            }
            // 先结束已经消失的倒计时
            for (String id : new ArrayList<String>(sentRemaining.keySet())) {
                if (schedules.containsKey(id)) continue;
                if (send(id, null, 2)) {
                    sentRemaining.remove(id);
                    sentSig.remove(id);
                } else {
                    okAll = false;
                }
            }
            long soonest = Long.MAX_VALUE;
            for (Timer t : schedules.values()) {
                if (t.remainingMs < soonest) soonest = t.remainingMs;
                String sig = t.sig();
                boolean known = sentRemaining.containsKey(t.id);
                int op;
                if (!known) {
                    op = 0;
                } else if (!sig.equals(sentSig.get(t.id))) {
                    op = 1;
                } else {
                    op = -1;
                }
                if (op >= 0) {
                    if (send(t.id, t, op)) {
                        sentRemaining.put(t.id, Long.valueOf(t.remainingMs));
                        sentSig.put(t.id, sig);
                    } else {
                        okAll = false;
                    }
                }
            }
            if (okAll) failures = 0;
            long next = Math.min(UPDATE_MS, soonest);
            if (!okAll && failures < 4) {
                failures++;
                next = Math.min(next, 3000L);
            }
            if (next != Long.MAX_VALUE) schedule(Math.max(250L, next));
        } catch (Throwable t) {
            Log.i("[时钟] 倒计时刷新异常: " + t);
        }
    }

    private static boolean send(String id, Timer t, int op) {
        try {
            if (op != 2 && !ConfigCenter.isEnabled(ConfigCenter.KEY_LIVE)) return false;
            String key = "clock-countdown:" + id;
            String title = t == null ? "" : t.title();
            String text = t == null ? "" : t.text();
            int progress = t == null ? -1 : t.progress;
            JSONObject ev = new JSONObject()
                    .put("key", key)
                    .put("nativeId", MoonPayload.identity(key))
                    .put("package", "com.coloros.alarmclock")
                    .put("title", title)
                    .put("text", text)
                    .put("progress", progress)
                    .put("operation", op)
                    .put("atMs", System.currentTimeMillis());
            JSONObject nativeJson = MoonPayload.nativeJson(ev, op);
            android.content.Intent i = new android.content.Intent(Constants.ACTION_MOON_EVENT);
            i.setPackage(Constants.PKG_HEALTH);
            i.putExtra("json", nativeJson.toString());
            i.putExtra(Constants.MOON_TOKEN_KEY, Constants.MOON_TOKEN);
            ctx.sendBroadcast(i);
            Log.i("[时钟] 倒计时实况窗 op=" + op + " id=" + id + " title=" + title
                    + " text=" + text + " progress=" + progress);
            return true;
        } catch (Throwable t2) {
            Log.i("[时钟] 发送倒计时失败: " + t2);
            return false;
        }
    }
}
