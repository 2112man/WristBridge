package dev.bcbcoloros

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.itos.coui.button.Button
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.layout.CouiPageColors
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Group
import com.itos.coui.layout.Item
import com.itos.coui.layout.Scaffold
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import com.itos.coui.topappbar.TopAppBar
import com.itos.coui.topappbar.TopAppBarButton
import com.itos.coui.topappbar.TopAppBarButtonGroup
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private data class DebugStep(
    val action: String,
    val key: String,
    val pkg: String,
    val title: String,
    val text: String,
    val progress: Int,
    val op: Int,
    val viaSystemUi: Boolean = false,
    val seedlingKind: String = "",
    val liveAlert: Boolean = false,
)

private data class HistoryItem(
    val id: String,
    val time: Long,
    val action: String,
    val detail: String,
    val json: String,
    val status: String,
    val message: String,
)

/**
 * 实况窗调试台：
 * - 模拟模板（高德导航/普通文本/进度条/多卡并行）自动序列或单步推送到真实华为实况窗通道；
 * - 查看 SystemUI hook 持续捕获并持久化的最近 50 条真实卡片，可清空；
 * - 选择捕获记录编辑标题/正文/进度后作为新卡片重放；
 * - 记录每一步的华为提交结果、操作历史，并可复制生成的原始 JSON。
 */
class MoonDebugActivity : ComponentActivity() {
    private val history = mutableStateListOf<HistoryItem>()
    private var records by mutableStateOf<List<JSONObject>>(emptyList())
    private var recordsLoaded by mutableStateOf(false)
    private var configState by mutableStateOf<Map<String, Boolean>>(emptyMap())
    private var recordsNonce: String? = null
    private val resultNonce: String = UUID.randomUUID().toString()

    private val debugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                StatusCenter.ACTION_DEBUG_RESPONSE -> {
                    if (intent.getStringExtra("nonce") != recordsNonce) return
                    val payload = intent.getStringExtra("payload") ?: return
                    try {
                        val arr = JSONObject(payload).optJSONArray("records") ?: JSONArray()
                        val list = ArrayList<JSONObject>()
                        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { list.add(it) }
                        records = list
                        recordsLoaded = true
                    } catch (_: Throwable) {
                        recordsLoaded = true
                    }
                }
                StatusCenter.ACTION_MOON_RESULT -> {
                    if (intent.getStringExtra("debug_nonce") != resultNonce) return
                    val id = intent.getStringExtra("debug_id") ?: return
                    val idx = history.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        val ok = intent.getBooleanExtra("ok", false)
                        history[idx] = history[idx].copy(
                            status = if (ok) "ok" else "fail",
                            message = intent.getStringExtra("msg") ?: if (ok) "已提交华为健康" else "提交失败",
                        )
                        saveHistory()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, R.anim.slide_in_right, R.anim.slide_out_left)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.slide_in_left, R.anim.slide_out_right)
        }
        enableEdgeToEdge()
        loadHistory()
        configState = ConfigCenter.readAll(this)
        val filter = IntentFilter().apply {
            addAction(StatusCenter.ACTION_DEBUG_RESPONSE)
            addAction(StatusCenter.ACTION_MOON_RESULT)
        }
        registerReceiver(debugReceiver, filter, Context.RECEIVER_EXPORTED)
        setContent {
            CouiTheme {
                val backProgress = remember { mutableFloatStateOf(0f) }
                val view = androidx.compose.ui.platform.LocalView.current
                CouiBackGestureTracking()
                PredictiveBackHandler { progress ->
                    try {
                        progress.collect { event ->
                            backProgress.floatValue = backGestureFraction(event, view.width.toFloat())
                        }
                        if (android.os.Build.VERSION.SDK_INT >= 34) {
                            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
                        }
                        finish()
                    } catch (cancel: CancellationException) {
                        backProgress.floatValue = 0f
                        throw cancel
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = backProgress.floatValue
                            translationX = p * size.width
                            clip = p > 0.001f
                            shape = RoundedCornerShape(28.dp)
                            shadowElevation = if (p > 0.001f) 18f else 0f
                        },
                ) {
                    DebugScreen()
                }
            }
        }
    }

    override fun finish() {
        super.finish()
        if (android.os.Build.VERSION.SDK_INT < 34) {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
        }
    }

    override fun onResume() {
        super.onResume()
        configState = ConfigCenter.readAll(this)
        requestRecords(false)
    }

    override fun onDestroy() {
        try { unregisterReceiver(debugReceiver) } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun requestRecords(clear: Boolean) {
        val nonce = UUID.randomUUID().toString()
        recordsNonce = nonce
        if (clear) {
            records = emptyList()
            recordsLoaded = false
        }
        StatusCenter.requestDebugData(this, nonce, clear)
    }

    private fun configBlockReason(key: String): String? {
        if (configState[ConfigCenter.KEY_LIVE] != true) return "实况窗总开关已关闭"
        if (key.startsWith("bcbx:amap:") && configState[ConfigCenter.KEY_LIVE_AMAP] != true) return "高德导航实况窗开关已关闭"
        if (key.startsWith("bcbx:seed:") && configState[ConfigCenter.KEY_LIVE_GENERIC] != true) return "通用实况窗开关已关闭"
        return null
    }

    private fun addHistory(item: HistoryItem) {
        history.add(item)
        while (history.size > 50) history.removeAt(0)
        saveHistory()
    }

    private fun sendStep(step: DebugStep): Boolean {
        val id = UUID.randomUUID().toString()
        val detail = "${step.title} · ${step.text}" + if (step.progress >= 0) " · ${step.progress}%" else ""
        val block = configBlockReason(step.key)
        if (block != null) {
            addHistory(HistoryItem(id, System.currentTimeMillis(), "${step.action}（已拦截）", detail, "", "blocked", block))
            return false
        }
        try {
            if (step.liveAlert) {
                // 通知型流体云（LiveAlert）仿真：走真实 capture/deliverLiveAlert 链路。
                val raw = JSONObject()
                    .put("pkg", step.pkg)
                    .put("key", step.key)
                    .put("title", step.title)
                    .put("text", step.text)
                    .put("progress", step.progress)
                    .toString()
                val label = when (step.op) { 0 -> "LiveAlert·新建"; 1 -> "LiveAlert·更新"; else -> "LiveAlert·结束" }
                addHistory(HistoryItem(id, System.currentTimeMillis(), label, detail, raw, "pending", "已注入 SystemUI，等待华为结果"))
                StatusCenter.injectDebugLiveAlert(this, raw, id, resultNonce, step.op == 2)
                return true
            }
            if (step.viaSystemUi) {
                // 高德打车仿真：伪造 Seedling 原始 JSON 注入 SystemUI，走真实 onCardUiData 链路。
                val raw = when (step.seedlingKind) {
                    "hellobike" -> helloBikeSeedlingJson(step.op, step.title)
                    else -> taxiSeedlingJson(step.op, step.title, step.progress)
                }
                val label = when (step.op) { 0 -> "注入·新建"; 1 -> "注入·更新"; else -> "注入·结束" }
                addHistory(HistoryItem(id, System.currentTimeMillis(), label, detail, raw, "pending", "已注入 SystemUI，等待华为结果"))
                StatusCenter.injectDebugSeedling(this, raw, id, resultNonce, step.op == 2)
                return true
            }
            val ev = JSONObject()
                .put("key", step.key)
                .put("nativeId", MoonPayload.identity(step.key))
                .put("package", step.pkg)
                .put("title", step.title)
                .put("text", step.text)
                .put("progress", step.progress)
            val json = MoonPayload.nativeJson(ev, step.op).toString()
            addHistory(HistoryItem(id, System.currentTimeMillis(), step.action, detail, json, "pending", "已发送，等待华为结果"))
            val i = Intent(Constants.ACTION_MOON_EVENT).apply {
                setPackage(Constants.PKG_HEALTH)
                putExtra("json", json)
                putExtra(Constants.MOON_TOKEN_KEY, Constants.MOON_TOKEN)
                putExtra("debug_id", id)
                putExtra("debug_nonce", resultNonce)
            }
            Shared.broadcast(this, i)
            return true
        } catch (t: Throwable) {
            addHistory(HistoryItem(id, System.currentTimeMillis(), "${step.action}（异常）", detail, "", "fail", t.toString()))
            return false
        }
    }

    /** 构造伪造的高德 Seedling 原始 JSON（与真实插件卡片同结构：card_unique_key/options/ui_data）。 */
    private fun taxiSeedlingJson(op: Int, text: String, progress: Int): String {
        val ui = JSONObject()
        when (op) {
            0 -> {
                ui.put("titleInLock", text)
                    .put("subTitleInLock", "司机正赶来，请到上车点等候")
                    .put("cardPrimaryInfo", "高德打车")
                    .put("cardSecondaryInfo", "行程进行中")
                    .put("capsuleLeftText", "打车")
                    .put("capsuleRightText", text)
            }
            1 -> {
                ui.put("primaryInfo", text)
                    .put("secondaryInfo", "高德打车")
                    .put("progress_icon", "assets/images/default_ride_icon.png")
            }
            else -> {
                ui.put("titleInLock", text)
            }
        }
        val root = JSONObject()
            .put("card_unique_key", "10009999&0&20_sid=bcbxdebugtaxi")
            .put("options", JSONObject()
                .put("dataSourcePkgName", "com.autonavi.minimap")
                .put("pageId", "pages/taxi_debug"))
            .put("ui_data", ui)
        if (op == 0 || op == 1) {
            // 华为实况窗「进度可视化模板」：event=TAXI + type=3 + progress，手环显示三段进度条。
            root.put("__bcbxDebug", JSONObject()
                .put("progress", progress)
                .put("event", "TAXI")
                .put("liveType", 3))
        }
        return root.toString()
    }

    /** 构造伪造的支付宝哈啰单车 Seedling 原始 JSON（字段取自 2026-12-21 真机捕获记录）。 */
    private fun helloBikeSeedlingJson(op: Int, title: String): String {
        val ui = JSONObject()
            .put("title", if (title.isBlank()) "骑行中" else title)
            .put("desc", "费用实时计价中")
            .put("rideStart", "骑行时长：")
            .put("rideTime", if (op == 1) "约2分钟" else "约1分钟")
            .put("rideDesc", if (op == 1) "骑行时长约2分钟" else "骑行时长约1分钟")
            .put("btn_txt", "还车")
            .put("orderStatus", 0)
            .put("carType", 0)
            .put("orderId", "C202612216481026511")
            .put("refLink", "alipays://platformapi/debug")
        return JSONObject()
            .put("card_unique_key", "10000806&16&30_sid=bcbxdebughello_rk=debug_sk=debug")
            .put("options", JSONObject()
                .put("dataSourcePkgName", "com.eg.android.AlipayGphone")
                .put("pageId", "pages/ride_debug"))
            .put("ui_data", ui)
            .toString()
    }

    private fun copyText(text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("WristBridge 实况窗调试", text))
        Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }

    private fun loadHistory() {
        try {
            val raw = getSharedPreferences("bcbx_moon_debug", Context.MODE_PRIVATE).getString("history", null)
            if (raw.isNullOrEmpty()) return
            val arr = JSONArray(raw)
            history.clear()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                history.add(HistoryItem(
                    o.optString("id"), o.optLong("time"), o.optString("action"), o.optString("detail"),
                    o.optString("json"), o.optString("status"), o.optString("message"),
                ))
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveHistory() {
        try {
            val arr = JSONArray()
            for (h in history) {
                arr.put(JSONObject()
                    .put("id", h.id).put("time", h.time).put("action", h.action).put("detail", h.detail)
                    .put("json", h.json).put("status", h.status).put("message", h.message))
            }
            getSharedPreferences("bcbx_moon_debug", Context.MODE_PRIVATE).edit().putString("history", arr.toString()).apply()
        } catch (_: Throwable) {
        }
    }

    @Composable
    private fun DebugScreen() {
        val colors = CouiPageDefaults.themeColors()
        val scrollState = rememberScrollState()
        val scope = rememberCoroutineScope()
        val masterOn = configState[ConfigCenter.KEY_LIVE] ?: true
        val amapOn = configState[ConfigCenter.KEY_LIVE_AMAP] ?: true
        val genericOn = configState[ConfigCenter.KEY_LIVE_GENERIC] ?: true

        var preset by rememberSaveable { mutableStateOf("amap") }
        var amapCreate by rememberSaveable { mutableStateOf("120米 右转 测试路") }
        var amapUpdate by rememberSaveable { mutableStateOf("80米 右转 测试路") }
        var genericTitle by rememberSaveable { mutableStateOf("WristBridge 测试") }
        var genericCreate by rememberSaveable { mutableStateOf("这是一条实况窗测试消息") }
        var genericUpdate by rememberSaveable { mutableStateOf("内容已更新：测试成功") }
        var progressTitle by rememberSaveable { mutableStateOf("下载测试") }
        var progressText by rememberSaveable { mutableStateOf("文件传输中") }
        var progressStart by rememberSaveable { mutableStateOf("30") }
        var progressUpdate by rememberSaveable { mutableStateOf("70") }
        var taxiCreate by rememberSaveable { mutableStateOf("司机已接单 · 距您300米") }
        var taxiUpdate by rememberSaveable { mutableStateOf("粤B·D12345 预计2分钟到达") }
        var taxiCreateProgress by rememberSaveable { mutableStateOf("15") }
        var taxiUpdateProgress by rememberSaveable { mutableStateOf("60") }
        var helloTitle by rememberSaveable { mutableStateOf("骑行中") }
        var livePkg by rememberSaveable { mutableStateOf("com.sankuai.meituan") }
        var liveCreateTitle by rememberSaveable { mutableStateOf("外卖已接单") }
        var liveCreateText by rememberSaveable { mutableStateOf("商家已接单，预计12:30送达") }
        var liveUpdateTitle by rememberSaveable { mutableStateOf("骑手正在配送") }
        var liveUpdateText by rememberSaveable { mutableStateOf("预计8分钟送达") }
        var liveCreateProgress by rememberSaveable { mutableStateOf("30") }
        var liveUpdateProgress by rememberSaveable { mutableStateOf("70") }
        var updateSec by rememberSaveable { mutableStateOf(2) }
        var endSec by rememberSaveable { mutableStateOf(3) }
        var running by remember { mutableStateOf(false) }
        var seqStatus by remember { mutableStateOf("") }

        var selectedRecordId by rememberSaveable { mutableStateOf("") }
        var replayTitle by rememberSaveable { mutableStateOf("") }
        var replayText by rememberSaveable { mutableStateOf("") }
        var replayProgress by rememberSaveable { mutableStateOf("-1") }

        fun progressValue(raw: String): Int = (raw.toIntOrNull() ?: -1).coerceIn(-1, 100)

        fun applyLivePreset(pkg: String) {
            preset = "livealert"
            livePkg = pkg
            when (pkg) {
                "com.taobao.taobao" -> {
                    liveCreateTitle = "闪购订单已接单"
                    liveCreateText = "商家备货中，预计20分钟送达"
                    liveUpdateTitle = "骑手正在配送"
                    liveUpdateText = "预计10分钟送达"
                }
                "com.sdu.didi.psnger" -> {
                    liveCreateTitle = "司机已接单"
                    liveCreateText = "司机正赶来，距您300米"
                    liveUpdateTitle = "司机即将到达"
                    liveUpdateText = "预计2分钟到达上车点"
                }
                else -> {
                    liveCreateTitle = "外卖已接单"
                    liveCreateText = "商家已接单，预计12:30送达"
                    liveUpdateTitle = "骑手正在配送"
                    liveUpdateText = "预计8分钟送达"
                }
            }
        }

        fun stepsFor(p: String, op: Int): List<DebugStep> {
            val action = when (op) { 0 -> "新建"; 1 -> "更新"; else -> "结束" }
            return when (p) {
                "amap" -> listOf(DebugStep(
                    action, "bcbx:amap:debug-nav", "com.autonavi.minimap",
                    if (op == 0) amapCreate else amapUpdate, "高德导航", -1, op,
                ))
                "text" -> listOf(DebugStep(
                    action, "bcbx:seed:debug-text:1", "com.netease.cloudmusic", genericTitle,
                    if (op == 0) genericCreate else genericUpdate, -1, op,
                ))
                "progress" -> listOf(DebugStep(
                    action, "bcbx:seed:debug-progress:1", "com.tencent.qqmusic", progressTitle,
                    progressText, if (op == 0) progressValue(progressStart) else if (op == 1) progressValue(progressUpdate) else -1, op,
                ))
                "taxi" -> listOf(DebugStep(
                    action, "bcbx:amap:debug-taxi", "com.autonavi.minimap",
                    when (op) { 0 -> taxiCreate; 1 -> taxiUpdate; else -> "行程结束" },
                    "高德导航",
                    when (op) {
                        0 -> progressValue(taxiCreateProgress)
                        1 -> progressValue(taxiUpdateProgress)
                        else -> -1
                    },
                    op, viaSystemUi = true,
                ))
                "hellobike" -> listOf(DebugStep(
                    action, "bcbx:seed:com.eg.android.AlipayGphone:bcbxdebughello", "com.eg.android.AlipayGphone",
                    helloTitle, "哈啰单车", -1, op, viaSystemUi = true, seedlingKind = "hellobike",
                ))
                "livealert" -> listOf(DebugStep(
                    action, "bcbx:livealert:debug:$livePkg", livePkg,
                    when (op) { 0 -> liveCreateTitle; 1 -> liveUpdateTitle; else -> "订单结束" },
                    when (op) { 0 -> liveCreateText; 1 -> liveUpdateText; else -> "" },
                    when (op) { 0 -> progressValue(liveCreateProgress); 1 -> progressValue(liveUpdateProgress); else -> -1 },
                    op, liveAlert = true,
                ))
                else -> {
                    val aText = if (op == 0) amapCreate else amapUpdate
                    val bText = if (op == 0) genericCreate else genericUpdate
                    listOf(
                        DebugStep("$action·卡A", "bcbx:amap:debug-multi-a", "com.autonavi.minimap", aText, "高德导航", -1, op),
                        DebugStep("$action·卡B", "bcbx:seed:debug-multi-b", "com.netease.cloudmusic", genericTitle, bText, -1, op),
                    )
                }
            }
        }

        fun presetBlockReason(p: String): String? = when (p) {
            "amap" -> if (!masterOn) "实况窗总开关已关闭" else if (!amapOn) "高德导航实况窗开关已关闭" else null
            "taxi" -> if (!masterOn) "实况窗总开关已关闭" else if (!amapOn) "高德导航实况窗开关已关闭" else null
            "hellobike" -> if (!masterOn) "实况窗总开关已关闭" else if (!genericOn) "通用实况窗开关已关闭" else null
            "livealert" -> if (!masterOn) "实况窗总开关已关闭" else null
            "text", "progress" -> if (!masterOn) "实况窗总开关已关闭" else if (!genericOn) "通用实况窗开关已关闭" else null
            else -> if (!masterOn) "实况窗总开关已关闭" else if (!amapOn || !genericOn) "多卡并行需要同时开启高德导航与通用实况窗" else null
        }

        fun runSequence() {
            if (running) return
            val p = preset
            val block = presetBlockReason(p)
            if (block != null) {
                seqStatus = "无法运行：$block"
                return
            }
            running = true
            scope.launch {
                seqStatus = "运行中：新建…"
                stepsFor(p, 0).forEach { sendStep(it) }
                delay(updateSec.coerceAtLeast(1) * 1000L)
                seqStatus = "运行中：更新…"
                stepsFor(p, 1).forEach { sendStep(it) }
                delay(endSec.coerceAtLeast(1) * 1000L)
                seqStatus = "运行中：结束…"
                stepsFor(p, 2).forEach { sendStep(it) }
                running = false
                seqStatus = "序列完成：${updateSec}s 后更新，${endSec}s 后结束"
            }
        }

        val selectedRecord = records.firstOrNull { it.optString("id") == selectedRecordId }
        val block = presetBlockReason(preset)

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = { Text(text = "实况窗调试", kind = CouiTextKind.TopBar) },
                    navigationIcon = { CouiBackButton(onBack = { finish() }) },
                    actions = {},
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(padding)
                    .consumeWindowInsets(padding),
            ) {
                Spacer(Modifier.height(6.dp))
                Group(title = "当前门控", colors = colors, footer = "模拟推送与重放遵守状态页的实况窗开关；关闭时操作会被拦截并记录原因。") {
                    DebugRow("实况窗总开关", if (masterOn) "已开启" else "已关闭", colors, if (masterOn) DebugGood else DebugBad)
                    Divider()
                    DebugRow("高德导航实况窗", if (amapOn) "已开启" else "已关闭", colors, if (amapOn) DebugGood else DebugBad)
                    Divider()
                    DebugRow("其它应用通用实况窗", if (genericOn) "已开启" else "已关闭", colors, if (genericOn) DebugGood else DebugBad)
                }

                Group(title = "模拟测试", colors = colors, footer = "模拟卡片会真实推送到手环。自动序列默认：新建 → 2 秒后更新 → 3 秒后结束；可单步发送。") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { preset = "amap" },
                            enabled = !running,
                            style = if (preset == "amap") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "高德导航", kind = CouiTextKind.Button) }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { preset = "text" },
                            enabled = !running,
                            style = if (preset == "text") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "普通文本", kind = CouiTextKind.Button) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { preset = "progress" },
                            enabled = !running,
                            style = if (preset == "progress") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "进度条卡片", kind = CouiTextKind.Button) }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { preset = "multi" },
                            enabled = !running,
                            style = if (preset == "multi") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "多卡并行", kind = CouiTextKind.Button) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { preset = "taxi" },
                            enabled = !running,
                            style = if (preset == "taxi") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "高德打车（仿真注入）", kind = CouiTextKind.Button) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { preset = "hellobike" },
                            enabled = !running,
                            style = if (preset == "hellobike") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "哈啰单车（仿真注入）", kind = CouiTextKind.Button) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { applyLivePreset("com.sankuai.meituan") },
                            enabled = !running,
                            style = if (preset == "livealert" && livePkg == "com.sankuai.meituan") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "美团", kind = CouiTextKind.Button) }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { applyLivePreset("com.taobao.taobao") },
                            enabled = !running,
                            style = if (preset == "livealert" && livePkg == "com.taobao.taobao") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "淘宝闪购", kind = CouiTextKind.Button) }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { applyLivePreset("com.sdu.didi.psnger") },
                            enabled = !running,
                            style = if (preset == "livealert" && livePkg == "com.sdu.didi.psnger") CouiButtonStyle.Primary else CouiButtonStyle.Secondary,
                        ) { Text(text = "滴滴", kind = CouiTextKind.Button) }
                    }
                    Divider()
                    when (preset) {
                        "amap" -> {
                            DebugField("高德导航 · 新建文案", amapCreate, { amapCreate = it }, colors)
                            DebugField("高德导航 · 更新文案", amapUpdate, { amapUpdate = it }, colors)
                        }
                        "text" -> {
                            DebugField("标题", genericTitle, { genericTitle = it }, colors)
                            DebugField("新建正文", genericCreate, { genericCreate = it }, colors)
                            DebugField("更新正文", genericUpdate, { genericUpdate = it }, colors)
                        }
                        "progress" -> {
                            DebugField("标题", progressTitle, { progressTitle = it }, colors)
                            DebugField("正文", progressText, { progressText = it }, colors)
                            DebugField("新建进度（0-100）", progressStart, { progressStart = it.filter(Char::isDigit).take(3) }, colors, KeyboardType.Number)
                            DebugField("更新进度（0-100）", progressUpdate, { progressUpdate = it.filter(Char::isDigit).take(3) }, colors, KeyboardType.Number)
                        }
                        "taxi" -> {
                            DebugField("高德打车 · 接单文案（titleInLock）", taxiCreate, { taxiCreate = it }, colors)
                            DebugField("高德打车 · 行程中文案（primaryInfo）", taxiUpdate, { taxiUpdate = it }, colors)
                            DebugField("接单进度（0-100）", taxiCreateProgress, { taxiCreateProgress = it.filter(Char::isDigit).take(3) }, colors, KeyboardType.Number)
                            DebugField("行程中进度（0-100）", taxiUpdateProgress, { taxiUpdateProgress = it.filter(Char::isDigit).take(3) }, colors, KeyboardType.Number)
                            Text(
                                text = "通过 SystemUI 注入伪造的高德 Seedling 原始 JSON，走真实捕获/解析/门控/转发链路（高德 App 不参与）；使用华为实况窗进度可视化模板（event=TAXI、type=3、progress），手环显示三段进度条；第二行仍固定为“高德导航”。",
                                kind = CouiTextKind.ItemSummary,
                                color = colors.summary,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                            )
                        }
                        "hellobike" -> {
                            DebugField("哈啰单车 · 状态标题（title）", helloTitle, { helloTitle = it }, colors)
                            Text(
                                text = "注入伪造的支付宝 Seedling 原始 JSON（字段取自 2026-12-21 真机捕获记录）；手环显示为第一行状态「骑行中 · 费用实时计价中 · 骑行时长约1分钟」，第二行大字「哈啰单车」。更新时骑行时长变为约2分钟；需要开启“其它应用通用实况窗”开关。",
                                kind = CouiTextKind.ItemSummary,
                                color = colors.summary,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                            )
                        }
                        "livealert" -> {
                            DebugField("LiveAlert · 包名", livePkg, { livePkg = it }, colors)
                            DebugField("新建标题", liveCreateTitle, { liveCreateTitle = it }, colors)
                            DebugField("新建正文", liveCreateText, { liveCreateText = it }, colors)
                            DebugField("更新标题", liveUpdateTitle, { liveUpdateTitle = it }, colors)
                            DebugField("更新正文", liveUpdateText, { liveUpdateText = it }, colors)
                            DebugField("新建进度（0-100）", liveCreateProgress, { liveCreateProgress = it.filter(Char::isDigit).take(3) }, colors, KeyboardType.Number)
                            DebugField("更新进度（0-100）", liveUpdateProgress, { liveUpdateProgress = it.filter(Char::isDigit).take(3) }, colors, KeyboardType.Number)
                            Text(
                                text = "通知型流体云（LiveAlert）仿真，用于美团/淘宝闪购/滴滴等没有真实订单样本的场景：伪造通知的 pkg/title/text/progress，走真实 capture→deliverLiveAlert→HealthSide 链路。保持 OPPO 通知原始 title/text，不套用高德交换版式；progress>=0 时按华为实况窗进度可视化模板（type=3）显示。",
                                kind = CouiTextKind.ItemSummary,
                                color = colors.summary,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                            )
                        }
                        else -> {
                            Text(
                                text = "同时创建两张卡片：\n卡 A · 高德导航：$amapCreate\n卡 B · ${genericTitle}：$genericCreate\n更新时分别替换为更新文案，结束同时删除两张卡片。",
                                kind = CouiTextKind.ItemSummary,
                                color = colors.summary,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                            )
                        }
                    }
                    Divider()
                    DebugStepper("更新间隔", "新建后等待多久发送更新", updateSec, 1, 30, colors, !running) {
                        updateSec = it
                    }
                    Divider()
                    DebugStepper("结束延迟", "更新后等待多久发送结束", endSec, 1, 60, colors, !running) {
                        endSec = it
                    }
                    Divider()
                    if (block != null) {
                        Text(
                            text = "当前模板被门控：$block",
                            kind = CouiTextKind.ItemSummary,
                            color = DebugBad,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                    Button(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                        onClick = { runSequence() },
                        enabled = !running && block == null,
                        style = CouiButtonStyle.Primary,
                    ) {
                        Text(text = if (running) "序列运行中…" else "运行自动序列（新建 → 更新 → 结束）", kind = CouiTextKind.Button)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f), onClick = {
                                stepsFor(preset, 0).forEach { sendStep(it) }
                                seqStatus = "已发送：新建"
                            }, enabled = !running && block == null, style = CouiButtonStyle.Secondary,
                        ) { Text(text = "新建", kind = CouiTextKind.Button) }
                        Button(
                            modifier = Modifier.weight(1f), onClick = {
                                stepsFor(preset, 1).forEach { sendStep(it) }
                                seqStatus = "已发送：更新"
                            }, enabled = !running && block == null, style = CouiButtonStyle.Secondary,
                        ) { Text(text = "更新", kind = CouiTextKind.Button) }
                        Button(
                            modifier = Modifier.weight(1f), onClick = {
                                stepsFor(preset, 2).forEach { sendStep(it) }
                                seqStatus = "已发送：结束"
                            }, enabled = !running && block == null, style = CouiButtonStyle.Secondary,
                        ) { Text(text = "结束", kind = CouiTextKind.Button) }
                    }
                    if (seqStatus.isNotEmpty()) {
                        Text(
                            text = seqStatus,
                            kind = CouiTextKind.ItemSummary,
                            color = colors.summary,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp),
                        )
                    }
                }

                Group(
                    title = "最近捕获（${records.size}/50）",
                    colors = colors,
                    footer = "SystemUI hook 默认持续记录 Seedling 插件卡片与 LiveAlert 通知候选，保存最近 50 条到私有文件；未适配/被过滤的卡片也会记录，方便后续适配。",
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { requestRecords(false) },
                            style = CouiButtonStyle.Secondary,
                        ) { Text(text = "刷新捕获", kind = CouiTextKind.Button) }
                        Button(
                            modifier = Modifier.weight(1f),
                            onClick = { requestRecords(true); selectedRecordId = "" },
                            style = CouiButtonStyle.Secondary,
                        ) { Text(text = "清空捕获", kind = CouiTextKind.Button) }
                    }
                    if (records.isEmpty()) {
                        Divider()
                        Item(
                            title = { Text(text = if (recordsLoaded) "暂无捕获记录" else "正在读取 SystemUI 记录…", kind = CouiTextKind.ItemTitle, color = colors.title) },
                            summary = { Text(text = "打开高德导航或其它流体云 App 触发后，点“刷新捕获”即可在这里看到。", kind = CouiTextKind.ItemSummary, color = colors.summary) },
                        )
                    } else {
                        for (rec in records.sortedByDescending { it.optLong("time", 0L) }) {
                            val id = rec.optString("id")
                            val selected = id == selectedRecordId
                            Divider()
                            Item(
                                onClick = {
                                    selectedRecordId = id
                                    replayTitle = rec.optString("title")
                                    replayText = rec.optString("text")
                                    replayProgress = rec.optInt("progress", -1).toString()
                                },
                                title = {
                                    Text(
                                        text = (if (selected) "▶ " else "") + formatDebugTime(rec.optLong("time", 0L)) + " · " + rec.optString("pkg"),
                                        kind = CouiTextKind.ItemTitle,
                                        color = if (selected) colors.accent else colors.title,
                                    )
                                },
                                summary = {
                                    Text(
                                        text = "${debugChannelLabel(rec.optString("channel"))} · ${debugStatusLabel(rec.optString("status"))}" +
                                            (rec.optString("reason").takeIf { it.isNotEmpty() }?.let { "（$it）" } ?: "") +
                                            "\n${rec.optString("title")}：${rec.optString("text")}",
                                        kind = CouiTextKind.ItemSummary,
                                        color = colors.summary,
                                    )
                                },
                                trailing = { Text(text = "选择", kind = CouiTextKind.ItemValue, color = colors.accent) },
                            )
                        }
                    }
                    if (selectedRecord != null) {
                        Divider()
                        Text(
                            text = "已选记录原始数据（前 1200 字符，完整内容可复制）",
                            kind = CouiTextKind.ItemSummary,
                            color = colors.summary,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                        Text(
                            text = selectedRecord.optString("raw").take(1200),
                            kind = CouiTextKind.ItemSummary,
                            color = colors.title,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 2.dp),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                modifier = Modifier.weight(1f),
                                onClick = { copyText(selectedRecord.optString("raw")) },
                                style = CouiButtonStyle.Secondary,
                            ) { Text(text = "复制原始 JSON", kind = CouiTextKind.Button) }
                            Button(
                                modifier = Modifier.weight(1f),
                                onClick = { selectedRecordId = "" },
                                style = CouiButtonStyle.Secondary,
                            ) { Text(text = "取消选择", kind = CouiTextKind.Button) }
                        }
                    }
                }

                Group(
                    title = "重放编辑",
                    colors = colors,
                    footer = "选择上方一条捕获记录，修改标题/正文/进度后作为新卡片发送（op=0）；不会干扰真实的同名活动卡片。",
                ) {
                    if (selectedRecord == null) {
                        Item(
                            title = { Text(text = "尚未选择捕获记录", kind = CouiTextKind.ItemTitle, color = colors.title) },
                            summary = { Text(text = "在“最近捕获”列表点击一条记录的“选择”即可加载到这里。", kind = CouiTextKind.ItemSummary, color = colors.summary) },
                        )
                    } else {
                        DebugField("重放标题", replayTitle, { replayTitle = it }, colors)
                        DebugField("重放正文", replayText, { replayText = it }, colors, singleLine = false)
                        DebugField("进度（-1 无进度条，0-100 显示进度）", replayProgress, { replayProgress = it.filter { ch -> ch.isDigit() || ch == '-' }.take(4) }, colors, KeyboardType.Number)
                        val recPkg = selectedRecord.optString("pkg").ifEmpty { "com.example.debug" }
                        val recChannel = selectedRecord.optString("channel")
                        Button(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                            onClick = {
                                if (replayTitle.isBlank() || replayText.isBlank()) {
                                    Toast.makeText(this@MoonDebugActivity, "标题和正文不能为空", Toast.LENGTH_SHORT).show()
                                } else {
                                    val ts = System.currentTimeMillis()
                                    val key = when {
                                        recPkg == "com.autonavi.minimap" -> "bcbx:amap:debug-replay:$ts"
                                        recChannel == "seedling" -> "bcbx:seed:debug-replay:$ts"
                                        else -> "bcbx:debug:replay:$ts"
                                    }
                                    val prog = (replayProgress.toIntOrNull() ?: -1).coerceIn(-1, 100)
                                    sendStep(DebugStep("重放", key, recPkg, replayTitle, replayText, prog, 0))
                                    seqStatus = "已发送重放：$replayTitle"
                                }
                            },
                            style = CouiButtonStyle.Primary,
                        ) { Text(text = "作为新卡片重放", kind = CouiTextKind.Button) }
                    }
                }

                Group(
                    title = "操作历史（${history.size}）",
                    colors = colors,
                    footer = "点击历史条目可复制该步生成的华为实况窗 JSON；发送中→已提交/失败 为华为健康接收器返回的结果。",
                ) {
                    if (history.isEmpty()) {
                        Item(
                            title = { Text(text = "还没有调试操作", kind = CouiTextKind.ItemTitle, color = colors.title) },
                            summary = { Text(text = "发送模拟卡片或重放后，每一步会记录在这里。", kind = CouiTextKind.ItemSummary, color = colors.summary) },
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        ) {
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { history.clear(); saveHistory() },
                                style = CouiButtonStyle.Secondary,
                            ) { Text(text = "清空操作历史", kind = CouiTextKind.Button) }
                        }
                        for (h in history.reversed()) {
                            Divider()
                            val color = when (h.status) {
                                "ok" -> DebugGood
                                "fail" -> DebugBad
                                "blocked" -> DebugWarn
                                else -> colors.summary
                            }
                            Item(
                                onClick = {
                                    copyText(h.json.ifEmpty { "${h.action} ${h.detail} ${h.message}" })
                                },
                                title = {
                                    Text(
                                        text = "${formatDebugTime(h.time)} · ${h.action}",
                                        kind = CouiTextKind.ItemTitle,
                                        color = colors.title,
                                    )
                                },
                                summary = {
                                    Text(
                                        text = "${h.detail}\n${h.message}" + if (h.json.isNotEmpty()) "\nJSON: ${h.json.take(140)}…" else "",
                                        kind = CouiTextKind.ItemSummary,
                                        color = colors.summary,
                                    )
                                },
                                trailing = {
                                    Text(text = debugStatusLabel(h.status), kind = CouiTextKind.ItemValue, color = color)
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }
}

private val DebugGood = Color(0xFF28A56B)
private val DebugBad = Color(0xFFE25555)
private val DebugWarn = Color(0xFFE69A2D)

@Composable
private fun DebugRow(title: String, value: String, colors: CouiPageColors, color: Color) {
    Item(
        title = { Text(text = title, kind = CouiTextKind.ItemTitle, color = colors.title) },
        trailing = { Text(text = value, kind = CouiTextKind.ItemValue, color = color) },
    )
}

@Composable
private fun DebugField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    colors: CouiPageColors,
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            kind = CouiTextKind.ItemSummary,
            color = colors.summary,
            modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
        )
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            textStyle = TextStyle(color = colors.title, fontSize = 16.sp),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, colors.divider, RoundedCornerShape(12.dp))
                .background(colors.card, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            decorationBox = { inner ->
                Box { inner() }
            },
        )
    }
}

@Composable
private fun DebugStepper(
    title: String,
    summary: String,
    value: Int,
    min: Int,
    max: Int,
    colors: CouiPageColors,
    enabled: Boolean,
    onChange: (Int) -> Unit,
) {
    Item(
        title = { Text(text = title, kind = CouiTextKind.ItemTitle, color = colors.title) },
        summary = { Text(text = summary, kind = CouiTextKind.ItemSummary, color = colors.summary) },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { onChange((value - 1).coerceAtLeast(min)) },
                    enabled = enabled && value > min,
                    style = CouiButtonStyle.Secondary,
                ) { Text(text = "-", kind = CouiTextKind.Button) }
                Text(
                    text = "$value 秒",
                    kind = CouiTextKind.ItemValue,
                    color = colors.title,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                Button(
                    onClick = { onChange((value + 1).coerceAtMost(max)) },
                    enabled = enabled && value < max,
                    style = CouiButtonStyle.Secondary,
                ) { Text(text = "+", kind = CouiTextKind.Button) }
            }
        },
    )
}

private fun formatDebugTime(ms: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))

private fun debugChannelLabel(channel: String): String = when (channel) {
    "seedling" -> "Seedling"
    "livealert" -> "LiveAlert"
    else -> channel.ifEmpty { "未知通道" }
}

private fun debugStatusLabel(status: String): String = when (status) {
    "forwarded" -> "已转发"
    "ended" -> "已结束"
    "skipped" -> "已跳过"
    "unchanged" -> "未变化"
    "pending" -> "发送中"
    "ok" -> "已提交"
    "fail" -> "失败"
    "blocked" -> "已拦截"
    else -> status
}
