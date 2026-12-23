package dev.bcbcoloros;

/* JADX INFO: loaded from: classes2.dex */
final class Constants {
    static final String ACTION_ALARM_CMD = "dev.bcbcoloros.ALARM_CMD";
    static final String ACTION_BAND = "dev.bcbcoloros.BAND_ACTION";
    static final String ACTION_HEALTH_ACK = "dev.bcbcoloros.HEALTH_ACK";
    static final String ACTION_HEALTH_BACKFILL = "dev.bcbcoloros.HEALTH_BACKFILL";
    static final String ACTION_HEALTH_DEVICE = "dev.bcbcoloros.HEALTH_DEVICE";
    static final String ACTION_HEALTH_DIAG = "dev.bcbcoloros.HEALTH_DIAG";
    static final String ACTION_HEALTH_HRV_FIX = "dev.bcbcoloros.HEALTH_HRV_FIX";
    static final String ACTION_HEALTH_PURGE_SLEEP = "dev.bcbcoloros.HEALTH_PURGE_SLEEP";
    static final String ACTION_HEALTH_RECORD = "dev.bcbcoloros.HEALTH_RECORD";
    static final String ACTION_HEALTH_RESYNC = "dev.bcbcoloros.HEALTH_RESYNC";
    static final String ACTION_HEALTH_SYNC = "dev.bcbcoloros.HEALTH_SYNC";
    static final String ACTION_MD_SNAPSHOT = "dev.bcbcoloros.MD_SNAPSHOT";
    static final String ACTION_MOON_EVENT = "dev.bcbcoloros.MOON_EVENT";
    static final String ACTION_PUSH_DEBUG = "dev.bcbcoloros.PUSH_STATUS";
    static final String ACTION_RING_EVENT = "dev.bcbcoloros.RING_EVENT";
    static final String ACTION_RING_TEST = "dev.bcbcoloros.RING_TEST";
    static final int BAND_ACTION_SNOOZE = 1;
    static final int BAND_ACTION_STOP = 2;
    static final String BAND_MAC_DEFAULT = "F8:3B:7E:0A:24:D3";
    static final boolean DEBUG_ALLOW_SHELL = false;
    static final String DEBUG_TOKEN = "bcbx-debug-7f3a";
    static final String HEALTH_TK = "bcbx-health-9f3a2c7d";
    static final int DND_ON_FILTER = 2;
    static final String EXTRA_DAYS = "days";
    static final String EXTRA_DEVICE = "dev";
    static final String EXTRA_OP = "op";
    static final String EXTRA_TOKEN = "token";
    static final String MOON_TOKEN = "bcbx-moon-9f3a2c7d";
    static final String MOON_TOKEN_KEY = "bcbx_tk";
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
    static final String PKG_OHEALTH = "com.heytap.health";
    static final String PROC_DAEMON = "com.huawei.health:DaemonService";
    static final String QUEUE_AUTHORITY = "dev.bcbcoloros.healthqueue";
    static final String REMOTE_KEY = "bandclock_remote_dnd";
    static final int T_DAYSTAT = 1002;
    static final int T_DETAIL = 1001;
    static final int T_HR = 1008;
    static final int T_HRV = 1073;
    static final int T_HRVSTAT = 1074;
    static final int T_SLEEP = 1010;
    static final int T_SLEEPSTAT = 1011;
    static final int T_SPO2 = 1014;
    static final int T_STRESS = 1017;

    private Constants() {
    }
}
