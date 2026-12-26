package dev.bcbcoloros

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.itos.coui.theme.CouiTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * WristBridge 只读状态页。
 *
 * 页面本身不持有任何功能开关。每次进入/刷新时向被 LSPosed 注入的进程广播一次
 * UI_STATUS_REQUEST，各进程带 nonce 回复自己掌握的运行状态；所有数据都是只读展示。
 */
class MainActivity : ComponentActivity() {
    private var roleStatuses by mutableStateOf<Map<String, JSONObject>>(emptyMap())
    private var refreshing by mutableStateOf(false)
    private var lastRefreshAt by mutableStateOf(0L)
    private var configState by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var activeNonce: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val refreshTimeout = Runnable {
        refreshing = false
        lastRefreshAt = System.currentTimeMillis()
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || StatusCenter.ACTION_RESPONSE != intent.action) return
            if (intent.getStringExtra("nonce") != activeNonce) return
            val role = intent.getStringExtra("role") ?: return
            val payload = intent.getStringExtra("payload") ?: return
            val obj = try { JSONObject(payload) } catch (t: Throwable) { return }
            // 只接受本轮请求里已知的目标角色，忽略意外回包。
            if (role !in EXPECTED_ROLES) return
            roleStatuses = HashMap(roleStatuses).also { it[role] = obj }
            lastRefreshAt = System.currentTimeMillis()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, android.R.anim.fade_in, android.R.anim.fade_out)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, android.R.anim.fade_in, android.R.anim.fade_out)
        }
        enableEdgeToEdge()
        configState = ConfigCenter.readAll(this)
        registerReceiver(statusReceiver, IntentFilter(StatusCenter.ACTION_RESPONSE), Context.RECEIVER_EXPORTED)
        setContent {
            CouiTheme {
                CouiBackGestureTracking()
                StatusScreen(
                    roles = roleStatuses,
                    refreshing = refreshing,
                    lastRefreshAt = lastRefreshAt,
                    onRefresh = { refreshStatus() },
                    onCopy = { copyDiagnostics() },
                    onShare = { shareDiagnostics() },
                    onSave = { saveDiagnostics() },
                    config = configState,
                    onToggle = { key, value -> setConfig(key, value) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val stored = ConfigCenter.readAll(this)
        if (stored != configState) configState = stored
        refreshStatus()
        mainHandler.removeCallbacks(autoRefresh)
        mainHandler.postDelayed(autoRefresh, 8000L)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(autoRefresh)
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(refreshTimeout)
        mainHandler.removeCallbacks(autoRefresh)
        try { unregisterReceiver(statusReceiver) } catch (_: Throwable) {}
        super.onDestroy()
    }

    private val autoRefresh = object : Runnable {
        override fun run() {
            refreshStatus()
            mainHandler.postDelayed(this, 8000L)
        }
    }

    private fun refreshStatus() {
        val nonce = UUID.randomUUID().toString()
        activeNonce = nonce
        refreshing = true
        mainHandler.removeCallbacks(refreshTimeout)
        mainHandler.postDelayed(refreshTimeout, 3200L)
        StatusCenter.requestStatus(this, nonce)
    }

    private fun setConfig(key: String, value: Boolean) {
        configState = HashMap(configState).also { it[key] = value }
        ConfigCenter.requestSet(this, key, value)
    }

    private fun buildDiagnostics(): String {
        val info = packageManager.getPackageInfo(packageName, 0)
        val sb = StringBuilder()
        sb.appendLine("WristBridge 诊断信息")
        sb.appendLine("版本：${info.versionName}（${info.versionCode}）")
        sb.appendLine("运行模式：${if (Constants.DEBUG_ALLOW_SHELL) "调试版（调试口令开启）" else "正式版（调试口令关闭）"}")
        sb.appendLine("Android：${android.os.Build.VERSION.RELEASE} / SDK ${android.os.Build.VERSION.SDK_INT}")
        sb.appendLine("设备：${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        sb.appendLine("刷新时间：${formatDateTime(lastRefreshAt)}")
        sb.appendLine("导出时间：${formatDateTime(System.currentTimeMillis())}")
        sb.appendLine("设备匹配 MAC：${ConfigCenter.readBandMac(this)}")
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val pm = getSystemService(PowerManager::class.java)
            val am = getSystemService(ActivityManager::class.java)
            sb.appendLine("环境：通知权限=${nm?.areNotificationsEnabled()}，电池优化豁免=${pm?.isIgnoringBatteryOptimizations(packageName)}，后台受限=${am?.isBackgroundRestricted}")
        } catch (_: Throwable) {
        }
        sb.appendLine("功能开关：${configState.toSortedMap()}")
        sb.appendLine("已响应进程：${roleStatuses.keys.sorted().joinToString(", ")}")
        roleStatuses.toSortedMap().forEach { (role, data) ->
            sb.appendLine("[$role] $data")
        }
        try {
            val hist = getSharedPreferences("bcbx_moon_debug", Context.MODE_PRIVATE).getString("history", "")
            if (!hist.isNullOrEmpty()) {
                val arr = JSONArray(hist)
                sb.appendLine("实况窗调试历史（最近 ${minOf(arr.length(), 20)} 条，共 ${arr.length()} 条）：")
                val start = maxOf(0, arr.length() - 20)
                for (i in start until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    sb.appendLine("  ${formatDateTime(o.optLong("time", 0L))} | ${o.optString("action")} | ${o.optString("detail")} | ${o.optString("status")} | ${o.optString("message")}")
                }
            }
        } catch (_: Throwable) {
        }
        sb.appendLine("（日志由 WristBridge 导出；LSPosed 模块日志位于 /data/adb/lspd/log/modules_*.log）")
        return sb.toString().trim()
    }

    private fun copyDiagnostics() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("WristBridge 诊断信息", buildDiagnostics()))
        Toast.makeText(this, "诊断信息已复制", Toast.LENGTH_SHORT).show()
    }

    private fun shareDiagnostics() {
        try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "WristBridge 诊断日志")
                putExtra(Intent.EXTRA_TEXT, buildDiagnostics())
            }
            startActivity(Intent.createChooser(send, "分享诊断日志"))
        } catch (t: Throwable) {
            Toast.makeText(this, "分享失败：$t", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveDiagnostics() {
        try {
            val dir = File(getExternalFilesDir(null), "diagnostics")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "wristbridge-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date())}.txt")
            file.writeText(buildDiagnostics())
            Toast.makeText(this, "日志已保存：${file.absolutePath}", Toast.LENGTH_LONG).show()
        } catch (t: Throwable) {
            Toast.makeText(this, "保存日志失败：$t", Toast.LENGTH_SHORT).show()
        }
    }
}

