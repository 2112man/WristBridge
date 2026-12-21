package dev.bcbcoloros;

final class Constants {
    // ---- 既有（勿删）----
    static final String ACTION_ALARM_CMD = "dev.bcbcoloros.ALARM_CMD";
    static final String ACTION_BAND = "dev.bcbcoloros.BAND_ACTION";
    static final String ACTION_MD_SNAPSHOT = "dev.bcbcoloros.MD_SNAPSHOT";
    static final String ACTION_PUSH_DEBUG = "dev.bcbcoloros.PUSH_STATUS";
    static final String ACTION_RING_EVENT = "dev.bcbcoloros.RING_EVENT";
    static final String ACTION_RING_TEST = "dev.bcbcoloros.RING_TEST";
    static final int BAND_ACTION_SNOOZE = 1;
    static final int BAND_ACTION_STOP = 2;
    static final boolean DEBUG_ALLOW_SHELL = false;
    static final String DEBUG_TOKEN = "bcbx-debug-7f3a";
    static final int DND_ON_FILTER = 2;
    static final String EXTRA_OP = "op";
    static final String EXTRA_TOKEN = "token";
    static final String OP_ALARM_SNOOZE = "SNOOZE";
    static final String OP_ALARM_STOP = "STOP";
    static final String OP_DND_OFF = "DND_OFF";
    static final String OP_DND_ON = "DND_ON";
    static final String OP_HOTSPOT_OFF = "HOTSPOT_OFF";
    static final String OP_HOTSPOT_ON = "HOTSPOT_ON";
    static final String OP_TOGGLE_DND = "TOGGLE_DND";
    static final String OP_TOGGLE_HOTSPOT = "TOGGLE_HOTSPOT";
    static final String PKG_CLOCK = "com.coloros.alarmclock";
    static final String PKG_HEALTH = "com.huawei.health";
    static final String PKG_MYDEVICES = "com.heytap.mydevices";
    static final String PROC_DAEMON = "com.huawei.health:DaemonService";
    static final String REMOTE_KEY = "bandclock_remote_dnd";

    // ---- v0.6 健康同步新增 ----
    static final String PKG_OHEALTH = "com.heytap.health";
    static final String QUEUE_AUTHORITY = "dev.bcbcoloros.healthqueue";
    static final String ACTION_HEALTH_SYNC = "dev.bcbcoloros.HEALTH_SYNC";
    static final String ACTION_HEALTH_DIAG = "dev.bcbcoloros.HEALTH_DIAG";
    static final String ACTION_HEALTH_DEVICE = "dev.bcbcoloros.HEALTH_DEVICE";
    static final String ACTION_HEALTH_RECORD = "dev.bcbcoloros.HEALTH_RECORD";
    static final String ACTION_HEALTH_BACKFILL = "dev.bcbcoloros.HEALTH_BACKFILL";
    static final String ACTION_HEALTH_PURGE_SLEEP = "dev.bcbcoloros.HEALTH_PURGE_SLEEP";
    // v0.9.3 修复 HRV 日统计(1074)的 stress/avgStress/stressState（身心状态卡片依赖）
    static final String ACTION_HEALTH_HRV_FIX = "dev.bcbcoloros.HEALTH_HRV_FIX";
    // v0.9.5 实况窗：SystemUI(流体云 hook) -> 华为健康进程(实况窗推送)
    static final String ACTION_MOON_EVENT = "dev.bcbcoloros.MOON_EVENT";
    /** v0.9.11：SystemUI → 华为健康的内部事件校验口令（避免任意应用伪造实况窗推送） */
    static final String MOON_TOKEN_KEY = "bcbx_tk";
    static final String MOON_TOKEN = "bcbx-moon-9f3a2c7d";
    static final String EXTRA_DAYS = "days";
    static final String EXTRA_DEVICE = "dev";
    // 手环 MAC（deviceUniqueId 统一用它，可经 HEALTH_DEVICE 调试广播覆盖）
    static final String BAND_MAC_DEFAULT = "F8:3B:7E:0A:24:D3";

    // OPPO 健康表号（Watch-bridge 已实测，勿改）
    static final int T_DETAIL = 1001;
    static final int T_DAYSTAT = 1002;
    static final int T_HR = 1008;
    static final int T_SLEEP = 1010;
    static final int T_SLEEPSTAT = 1011;
    static final int T_SPO2 = 1014;
    static final int T_STRESS = 1017;
    static final int T_HRV = 1073;
    static final int T_HRVSTAT = 1074;

    private Constants() {
    }
}
