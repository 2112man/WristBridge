package dev.bcbcoloros

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.itos.coui.button.Button
import com.itos.coui.button.CouiButtonStyle
import com.itos.coui.effect.CouiFloatingRenderer
import com.itos.coui.icons.CouiIcons
import com.itos.coui.layout.CouiPageDefaults
import com.itos.coui.layout.Divider
import com.itos.coui.layout.Group
import com.itos.coui.layout.Item
import com.itos.coui.layout.Scaffold
import com.itos.coui.navigation.CouiNavigationItem
import com.itos.coui.navigation.NavigationBar as CouiNavigationBar
import com.itos.coui.text.CouiTextKind
import com.itos.coui.text.Text
import com.itos.coui.theme.CouiTheme
import com.itos.coui.switch.Switch
import com.itos.coui.topappbar.CouiTopAppBarDefaults
import com.itos.coui.topappbar.LargeTopAppBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal val EXPECTED_ROLES = linkedMapOf(
    "system_server" to "系统服务",
    "huawei_main" to "华为健康·主进程",
    "huawei_daemon" to "华为健康·采集进程",
    "huawei_phone" to "华为健康·连接进程",
    "oppo_main" to "OPPO 健康·导入进程",
    "oppo_daemon" to "OPPO 健康·读表进程",
    "mydevices" to "设备空间",
    "alarmclock" to "时钟",
    "systemui" to "SystemUI 实况窗",
)

internal val COLOR_GOOD = Color(0xFF28A56B)
internal val COLOR_WARN = Color(0xFFE69A2D)
internal val COLOR_BAD = Color(0xFFE25555)

internal data class VerificationItem(val name: String, val summary: String, val status: String)

internal fun Map<String, JSONObject>.obj(role: String): JSONObject? = this[role]

internal fun formatClock(ms: Long): String {
    if (ms <= 0L) return "暂无记录"
    return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ms))
}

internal fun formatDateTime(ms: Long): String {
    if (ms <= 0L) return "--"
    return SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))
}

internal fun formatAge(ms: Long): String {
    if (ms <= 0L) return "时间未知"
    val delta = (System.currentTimeMillis() - ms).coerceAtLeast(0L)
    return when {
        delta < 60_000L -> "刚刚"
        delta < 3_600_000L -> "${delta / 60_000L} 分钟前"
        delta < 86_400_000L -> "${delta / 3_600_000L} 小时前"
        else -> formatDateTime(ms)
    }
}

internal data class BatterySample(val level: Int, val at: Long)

internal fun batterySample(obj: JSONObject?): BatterySample? {
    if (obj == null) return null
    val level = obj.optInt("battery", -1)
    if (level !in 0..100) return null
    return BatterySample(level, obj.optLong("batteryAt", 0L))
}

@Composable
internal fun RowItem(
    title: String,
    colors: com.itos.coui.layout.CouiPageColors,
    value: String? = null,
    valueColor: Color = colors.title,
    summary: String? = null,
) {
    Item(
        title = { Text(text = title, kind = CouiTextKind.ItemTitle, color = colors.title) },
        summary = if (summary == null) null else {
            { Text(text = summary, kind = CouiTextKind.ItemSummary, color = colors.summary) }
        },
        trailing = {
            if (value != null) {
                Text(text = value, kind = CouiTextKind.ItemValue, color = valueColor)
            }
        },
    )
}

@Composable
internal fun NavItem(
    title: String,
    summary: String,
    colors: com.itos.coui.layout.CouiPageColors,
    value: String? = null,
    valueColor: Color = colors.summary,
    onClick: () -> Unit,
) {
    Item(
        onClick = onClick,
        title = { Text(text = title, kind = CouiTextKind.ItemTitle, color = colors.title) },
        summary = { Text(text = summary, kind = CouiTextKind.ItemSummary, color = colors.summary) },
        trailing = {
            Text(
                text = value ?: "›",
                kind = CouiTextKind.ItemValue,
                color = valueColor,
            )
        },
    )
}

@Composable
internal fun SwitchItem(
    title: String,
    summary: String,
    checked: Boolean,
    colors: com.itos.coui.layout.CouiPageColors,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Item(
        title = { Text(text = title, kind = CouiTextKind.ItemTitle, color = colors.title) },
        summary = { Text(text = summary, kind = CouiTextKind.ItemSummary, color = colors.summary) },
        trailing = {
            Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        },
    )
}

@Composable
internal fun StatusScreen(
    roles: Map<String, JSONObject>,
    refreshing: Boolean,
    lastRefreshAt: Long,
    onRefresh: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    config: Map<String, Boolean>,
    onToggle: (String, Boolean) -> Unit,
) {
    val colors = CouiPageDefaults.themeColors()
    val context = LocalContext.current
    val healthOn = config[ConfigCenter.KEY_HEALTH] ?: true
    val liveOn = config[ConfigCenter.KEY_LIVE] ?: true
    val liveAmapOn = config[ConfigCenter.KEY_LIVE_AMAP] ?: true
    val liveGenericOn = config[ConfigCenter.KEY_LIVE_GENERIC] ?: true
    val dndControlOn = config[ConfigCenter.KEY_ALLOW_DND] ?: true
    val hotspotControlOn = config[ConfigCenter.KEY_ALLOW_HOTSPOT] ?: true
    val alarmLinkOn = config[ConfigCenter.KEY_ALARM_LINK] ?: true
    val batteryNotifyOn = config[ConfigCenter.KEY_BATTERY_NOTIFICATION] ?: true

    val md = roles.obj("mydevices")
    val hwMain = roles.obj("huawei_main")
    val hwPhone = roles.obj("huawei_phone")
    val hwDaemon = roles.obj("huawei_daemon")
    val oppoMain = roles.obj("oppo_main")
    val sysui = roles.obj("systemui")
    val sysServer = roles.obj("system_server")
    val clock = roles.obj("alarmclock")
    val oppoDaemon = roles.obj("oppo_daemon")

    // 手环电量：取各进程里时间最新的有效值，避免设备空间旧快照盖住华为健康实报。
    val mdRegistered = md?.optBoolean("registered", false) == true
    val batteryPick = listOfNotNull(
        batterySample(hwMain),
        batterySample(hwPhone),
        batterySample(hwDaemon),
        if (mdRegistered) batterySample(md) else null,
    ).maxByOrNull { it.at }
    val battery = batteryPick?.level ?: -1
    val batteryAt = batteryPick?.at ?: 0L
    val connState = hwPhone?.optInt("connState", -1) ?: hwMain?.optInt("connState", -1) ?: -1
    val connectedKnown = connState >= 0 || mdRegistered
    val connected = when {
        connState >= 0 -> connState == 1
        md != null -> md.optBoolean("connected", false)
        else -> false
    }
    val connText = when {
        !connectedKnown -> if (refreshing) "读取中…" else "等待上报"
        connected -> "已连接"
        else -> "未连接"
    }
    val connColor = when {
        !connectedKnown -> COLOR_WARN
        connected -> COLOR_GOOD
        else -> COLOR_BAD
    }
    val bandName = listOfNotNull(
        md?.optString("name"),
        hwPhone?.optString("name"),
        hwMain?.optString("name"),
    ).firstOrNull { it.isNotBlank() } ?: "华为手环"

    val loadedCount = roles.keys.count { it in EXPECTED_ROLES }
    val missingRoles = EXPECTED_ROLES.filterKeys { it !in roles.keys }
    val coreRoles = mutableSetOf("system_server", "mydevices", "systemui")
    if (healthOn) {
        coreRoles.add("huawei_daemon")
        coreRoles.add("oppo_main")
    }
    val coreMissing = coreRoles.any { it !in roles.keys }
    val overall = when {
        refreshing -> "正在读取状态…"
        roles.isEmpty() -> "未收到进程上报"
        loadedCount == EXPECTED_ROLES.size -> "全部进程运行正常"
        !coreMissing -> "核心功能运行正常"
        else -> "部分核心进程未响应"
    }
    val overallColor = when {
        refreshing || roles.isEmpty() -> COLOR_WARN
        loadedCount == EXPECTED_ROLES.size || !coreMissing -> COLOR_GOOD
        else -> COLOR_WARN
    }
    val o = oppoMain
    val oppoOk = o != null && o.optBoolean("apiReady", false) && o.optBoolean("ssoidReady", false)
    val healthText = when {
        !healthOn -> "已关闭"
        oppoMain == null -> if (refreshing) "读取中…" else "未上报"
        oppoOk -> "运行正常"
        else -> "未就绪"
    }
    val healthColor = when {
        !healthOn -> colors.summary
        oppoMain == null -> COLOR_WARN
        oppoOk -> COLOR_GOOD
        else -> COLOR_BAD
    }
    val pendingBatches = hwDaemon?.optInt("pendingBatches", -1) ?: -1
    val queuePending = o?.optInt("queuePending", -1) ?: -1
    val processed = o?.optLong("processedBatches", 0L) ?: 0L
    val latestSeq = o?.optLong("latestSeq", 0L) ?: 0L
    val lastWriteAt = o?.optLong("lastWriteAt", 0L) ?: 0L
    val lastFlushAt = hwDaemon?.optLong("lastFlushAt", 0L) ?: 0L
    val lastEventAt = sysui?.optLong("lastEventAt", 0L) ?: 0L
    val lastEventOp = sysui?.optInt("lastEventOp", -1) ?: -1
    val lastEventTitle = sysui?.optString("lastEventTitle").orEmpty()
    val lastEventText = sysui?.optString("lastEventText").orEmpty()
    val lastEventLabel = when (lastEventOp) {
        0 -> "新建"
        1 -> "更新"
        2 -> "结束"
        else -> "事件"
    }
    val lastEventSummary = if (lastEventAt > 0) "$lastEventLabel：$lastEventTitle · $lastEventText" else "暂无实况事件记录"
    val dnd = sysServer?.optBoolean("dnd")
    val hotspot = sysServer?.optBoolean("hotspot")
    val ringing = hwDaemon?.optBoolean("ringing", false) == true

    val notifOn = try {
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
    } catch (_: Throwable) { false }
    val batteryWhitelisted = try {
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: Throwable) { false }
    val bgRestricted = try {
        context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
    } catch (_: Throwable) { false }
    var bandMac by remember { mutableStateOf(ConfigCenter.readBandMac(context)) }
    val verificationItems = listOf(
        VerificationItem("健康同步", "手环→OPPO健康：步数/心率/睡眠/HRV 等（v1.1.0 起）", "已验证"),
        VerificationItem("实况窗·高德导航", "驾车/骑行/步行/公交文案与交换版式", "已验证"),
        VerificationItem("实况窗·高德打车", "仿真注入 + TAXI 三段进度条", "仿真验证"),
        VerificationItem("实况窗·哈啰单车", "支付宝 Seedling，仿真注入", "仿真验证"),
        VerificationItem("实况窗·LiveAlert", "美团 / 淘宝闪购 / 滴滴，仿真注入", "仿真验证"),
        VerificationItem("实况窗·时钟倒计时", "ColorOS 时钟 provider → 手环", "已验证"),
        VerificationItem("真实打车 / 外卖订单", "真实订单的流体云样本", "待验证"),
        VerificationItem("高德导航结束延迟", "结束后 3 秒收起实况窗", "已验证"),
        VerificationItem("闹钟 / 通知联动", "响铃、停止/贪睡、免打扰/热点回复", "部分验证"),
    )
    var selectedTab by rememberSaveable { mutableStateOf("home") }
    var functionKey by rememberSaveable { mutableStateOf("") }
    var userRefreshing by remember { mutableStateOf(false) }
    LaunchedEffect(refreshing) {
        if (!refreshing) userRefreshing = false
    }
    val tabs = listOf(
        "home" to "首页",
        "function" to "功能",
        "diag" to "诊断",
        "settings" to "设置",
    )
    val functionItems = listOf(
        Triple("health", "健康同步", if (!healthOn) "已关闭" else healthText),
        Triple("live", "实况窗", if (!liveOn) "已关闭" else if (sysui == null) "等待 SystemUI" else "转发中 · ${sysui.optInt("activeCount", 0)} 张卡片"),
        Triple("system", "系统联动", "免打扰 ${if (dnd == true) "开" else if (dnd == false) "关" else "未知"} · 热点 ${if (hotspot == true) "开" else if (hotspot == false) "关" else "未知"}"),
        Triple("alarm", "闹钟与通知", if (!alarmLinkOn) "联动已关闭" else if (ringing) "正在响铃" else "联动待命"),
    )
    val pagerState = rememberPagerState(
        initialPage = tabs.indexOfFirst { it.first == selectedTab }.coerceAtLeast(0),
        pageCount = { tabs.size },
    )
    val pagerScope = rememberCoroutineScope()
    LaunchedEffect(pagerState.settledPage) {
        selectedTab = tabs[pagerState.settledPage].first
    }

    fun launchSafe(intent: Intent, failHint: String = "无法打开对应设置") {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {
            Toast.makeText(context, failHint, Toast.LENGTH_SHORT).show()
        }
    }

    fun openAppDetails() {
        launchSafe(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    }

    fun openBatterySettings() {
        launchSafe(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), "请到 设置 → 电池 里检查 WristBridge")
    }

    fun openAutoStart() {
        val comps = listOf(
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplusos.safecenter.startupapp.StartupAppListActivity"),
        )
        for (comp in comps) {
            try {
                context.startActivity(Intent().setComponent(comp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Throwable) {
            }
        }
        Toast.makeText(context, "请到 设置 → 应用 → 自启动 里允许 WristBridge", Toast.LENGTH_SHORT).show()
        openAppDetails()
    }

    fun openNotificationSettings() {
        launchSafe(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            "请到 设置 → 通知 里管理 WristBridge",
        )
    }

    fun openPackage(pkg: String) {
        val li = context.packageManager.getLaunchIntentForPackage(pkg)
        if (li != null) context.startActivity(li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else Toast.makeText(context, "未安装 $pkg", Toast.LENGTH_SHORT).show()
    }

    fun editBandMac() {
        val edit = android.widget.EditText(context).apply {
            setText(bandMac)
            hint = "AA:BB:CC:DD:EE:FF"
            setSingleLine(true)
        }
        android.app.AlertDialog.Builder(context)
            .setTitle("设备匹配 MAC")
            .setMessage("填写蓝牙里已配对的手环 MAC（默认 ${Constants.BAND_MAC_DEFAULT}）。保存后请重新读取状态。")
            .setView(edit)
            .setPositiveButton("保存") { _, _ ->
                val mac = edit.text.toString().trim().uppercase()
                if (Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(mac)) {
                    ConfigCenter.requestSetBandMac(context, mac)
                    bandMac = mac
                    Toast.makeText(context, "已请求保存 MAC，稍后刷新状态", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "MAC 格式应为 AA:BB:CC:DD:EE:FF", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    val floatingRenderer = remember {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            runCatching { CouiFloatingRenderer() }.getOrNull()
        } else {
            null
        }
    }
    val navItems = listOf(
        CouiNavigationItem("首页", CouiIcons.Outlined.Favorite, CouiIcons.Filled.Favorite),
        CouiNavigationItem("功能", CouiIcons.Outlined.SliderCustom, CouiIcons.Outlined.SliderCustom),
        CouiNavigationItem("诊断", CouiIcons.Outlined.Info, CouiIcons.Filled.Info),
        CouiNavigationItem("设置", CouiIcons.Outlined.Setting, CouiIcons.Filled.Setting),
    )
    fun selectTab(id: String) {
        if (functionKey.isNotEmpty()) functionKey = ""
        val index = tabs.indexOfFirst { it.first == id }.coerceAtLeast(0)
        pagerScope.launch { pagerState.animateScrollToPage(index) }
    }

    fun openFunction(key: String) {
        functionKey = key
    }

    fun openMoonDebug() {
        try {
            context.startActivity(Intent(context, MoonDebugActivity::class.java))
        } catch (_: Throwable) {
            Toast.makeText(context, "无法打开调试台", Toast.LENGTH_SHORT).show()
        }
    }

    CouiStackHost(
            secondaryKey = functionKey,
            onSecondaryChange = { functionKey = it },
            root = {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = colors.background,
                    bottomBar = {
                        if (floatingRenderer != null) {
                            BoxWithConstraints(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                val menuWidth = (24.dp + 52.dp * navItems.size + 8.dp * (navItems.size - 1))
                                    .coerceAtMost(maxWidth - 32.dp)
                                CouiNavigationBar(
                                    modifier = Modifier.requiredWidth(menuWidth + 136.dp + 32.dp),
                                    renderer = floatingRenderer,
                                    items = navItems,
                                    selectedIndex = pagerState.currentPage,
                                    dark = CouiTheme.isDark,
                                    onSelection = { index ->
                                        tabs.getOrNull(index)?.let { selectTab(it.first) }
                                    },
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .background(colors.card)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                tabs.forEach { (id, label) ->
                                    val selected = selectedTab == id
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clickable { selectTab(id) }
                                            .padding(vertical = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(18.dp)
                                                .height(3.dp)
                                                .background(
                                                    if (selected) colors.accent else Color.Transparent,
                                                    RoundedCornerShape(2.dp),
                                                ),
                                        )
                                        Text(
                                            text = label,
                                            kind = CouiTextKind.ItemValue,
                                            color = if (selected) colors.accent else colors.summary,
                                        )
                                    }
                                }
                            }
                        }
                    },
                ) { padding ->
                    val overlayBottomBar = floatingRenderer != null
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (overlayBottomBar) {
                                    Modifier
                                } else {
                                    Modifier.padding(bottom = padding.calculateBottomPadding())
                                },
                            ),
                        userScrollEnabled = functionKey.isEmpty(),
                        beyondViewportPageCount = 0,
                    ) { index ->
                        val page = tabs[index].first
                        val title = when (page) {
                            "home" -> "WristBridge"
                            "function" -> "功能"
                            "diag" -> "诊断"
                            else -> "设置"
                        }
                        CouiTabPage(
                            title = title,
                            extraBottom = if (overlayBottomBar) padding.calculateBottomPadding() else 0.dp,
                            refreshing = userRefreshing,
                            onRefresh = {
                                userRefreshing = true
                                onRefresh()
                            },
                        ) {
                            if (page == "home") {
                Group(
                    title = "手环",
                    colors = colors,
                    footer = if (battery in 0..100) "电量更新于 ${formatAge(batteryAt)}" else "打开华为运动健康并保持手环连接后，下拉即可重新读取电量。",
                ) {
                    RowItem("设备名称", colors, value = bandName)
                    Divider()
                    RowItem("连接状态", colors, value = connText, valueColor = connColor)
                    Divider()
                    RowItem(
                        "手环电量",
                        colors,
                        value = if (battery in 0..100) "$battery%" else if (refreshing) "读取中…" else "暂无数据",
                        valueColor = when {
                            battery in 0..20 -> COLOR_BAD
                            battery in 21..100 -> colors.title
                            else -> COLOR_WARN
                        },
                        summary = if (battery in 0..100) formatAge(batteryAt) else null,
                    )
                }
                Group(title = "运行概况", colors = colors) {
                    NavItem(
                        title = "健康同步",
                        summary = if (!healthOn) "已关闭" else healthText,
                        colors = colors,
                        value = if (healthOn) "开" else "关",
                        valueColor = if (healthOn) COLOR_GOOD else colors.summary,
                        onClick = {
                            openFunction("health")
                        },
                    )
                    Divider()
                    NavItem(
                        title = "实况窗",
                        summary = if (!liveOn) "已关闭" else lastEventSummary,
                        colors = colors,
                        value = if (liveOn) "开" else "关",
                        valueColor = if (liveOn) COLOR_GOOD else colors.summary,
                        onClick = {
                            openFunction("live")
                        },
                    )
                    Divider()
                    NavItem(
                        title = "系统联动",
                        summary = "免打扰 ${if (dnd == true) "开" else if (dnd == false) "关" else "未知"} · 热点 ${if (hotspot == true) "开" else if (hotspot == false) "关" else "未知"}",
                        colors = colors,
                        onClick = {
                            openFunction("system")
                        },
                    )
                    Divider()
                    NavItem(
                        title = "闹钟联动",
                        summary = if (!alarmLinkOn) "已关闭" else if (ringing) "正在响铃" else "待命",
                        colors = colors,
                        onClick = {
                            openFunction("alarm")
                        },
                    )
                    Divider()
                    RowItem(
                        "模块状态",
                        colors,
                        value = overall,
                        valueColor = overallColor,
                        summary = if (refreshing) "正在刷新" else "上次刷新 ${formatClock(lastRefreshAt)}",
                    )
                }

                            }
                            if (page == "function") {
                    Group(title = "数据同步", colors = colors) {
                        NavItem(
                            title = "健康同步",
                            summary = functionItems[0].third,
                            colors = colors,
                            onClick = { openFunction("health") },
                        )
                    }
                    Group(title = "实况窗", colors = colors) {
                        NavItem(
                            title = "实况窗转发",
                            summary = functionItems[1].third,
                            colors = colors,
                            onClick = { openFunction("live") },
                        )
                    }
                    Group(title = "手机联动", colors = colors) {
                        NavItem(
                            title = "系统联动",
                            summary = functionItems[2].third,
                            colors = colors,
                            onClick = { openFunction("system") },
                        )
                        Divider()
                        NavItem(
                            title = "闹钟与通知",
                            summary = functionItems[3].third,
                            colors = colors,
                            onClick = { openFunction("alarm") },
                        )
                    }


                            }
                            if (page == "diag") {
                Group(
                    title = "环境体检",
                    colors = colors,
                    footer = if (notifOn && batteryWhitelisted && !bgRestricted && missingRoles.isEmpty()) {
                        "权限与环境正常。无法打开系统页面时，请手动到系统设置里检查。"
                    } else {
                        "建议检查：通知权限、电池优化、后台限制、未响应进程。对应进程未运行或模块尚未加载时可能属正常；重开目标 App 或重启手机后再刷新。"
                    },
                ) {
                    RowItem(
                        "应用通知权限",
                        colors,
                        value = if (notifOn) "已开启" else "未开启",
                        valueColor = if (notifOn) COLOR_GOOD else COLOR_WARN,
                        summary = "用于手环电量常驻通知和模块提醒。",
                    )
                    Divider()
                    RowItem(
                        "电池优化",
                        colors,
                        value = if (batteryWhitelisted) "已忽略" else "受限制",
                        valueColor = if (batteryWhitelisted) COLOR_GOOD else COLOR_WARN,
                        summary = "ColorOS 可能限制后台读取与同步。",
                    )
                    Divider()
                    RowItem(
                        "后台受限",
                        colors,
                        value = if (bgRestricted) "是" else "否",
                        valueColor = if (bgRestricted) COLOR_WARN else COLOR_GOOD,
                        summary = "系统是否限制后台运行。",
                    )
                    Divider()
                    RowItem(
                        "未响应进程",
                        colors,
                        value = if (missingRoles.isEmpty()) "全部已响应" else "${missingRoles.size} 个",
                        valueColor = if (missingRoles.isEmpty()) COLOR_GOOD else COLOR_WARN,
                    )
                    Divider()
                    NavItem("应用详情", "打开系统应用信息页", colors, onClick = { openAppDetails() })
                    Divider()
                    NavItem("电池优化", "检查是否允许后台运行", colors, onClick = { openBatterySettings() })
                    Divider()
                    NavItem("允许自启动", "打开 ColorOS 自启动设置", colors, onClick = { openAutoStart() })
                    Divider()
                    NavItem("通知设置", "管理 WristBridge 通知权限", colors, onClick = { openNotificationSettings() })
                }
                Group(
                    title = "模块诊断",
                    colors = colors,
                    footer = if (missingRoles.isEmpty()) {
                        "全部受支持进程均已响应。状态页按需采集，不驻留后台。"
                    } else {
                        "未响应：${missingRoles.values.joinToString("、")}。对应进程未运行或尚未加载模块时属正常现象。"
                    },
                ) {
                    val localContext = LocalContext.current
                    val versionText = remember(localContext) {
                        try {
                            val info = localContext.packageManager.getPackageInfo(localContext.packageName, 0)
                            "${info.versionName}（${info.versionCode}）"
                        } catch (_: Throwable) {
                            "未知"
                        }
                    }
                    RowItem("应用版本", colors, value = versionText)
                    Divider()
                    RowItem(
                        "运行模式",
                        colors,
                        value = if (Constants.DEBUG_ALLOW_SHELL) "调试版" else "正式版",
                        valueColor = if (Constants.DEBUG_ALLOW_SHELL) COLOR_WARN else COLOR_GOOD,
                        summary = if (Constants.DEBUG_ALLOW_SHELL) "调试口令通道开启" else "调试口令通道已关闭",
                    )
                    Divider()
                    RowItem(
                        "已响应进程",
                        colors,
                        value = "$loadedCount / ${EXPECTED_ROLES.size}",
                        valueColor = if (loadedCount == EXPECTED_ROLES.size) COLOR_GOOD else COLOR_WARN,
                        summary = roles.keys.sortedBy { EXPECTED_ROLES[it] ?: it }
                            .joinToString(" · ") { EXPECTED_ROLES[it] ?: it }
                            .ifEmpty { "等待目标进程回复…" },
                    )
                    Divider()
                    RowItem(
                        "Android 版本",
                        colors,
                        value = "${android.os.Build.VERSION.RELEASE} / ${android.os.Build.VERSION.SDK_INT}",
                        valueColor = colors.title,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = onRefresh,
                        enabled = !refreshing,
                        style = CouiButtonStyle.Secondary,
                    ) {
                        Text(text = if (refreshing) "刷新中…" else "刷新状态", kind = CouiTextKind.Button)
                    }
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = onCopy,
                        style = CouiButtonStyle.Primary,
                    ) {
                        Text(text = "复制诊断信息", kind = CouiTextKind.Button)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = onShare,
                        style = CouiButtonStyle.Secondary,
                    ) {
                        Text(text = "分享诊断日志", kind = CouiTextKind.Button)
                    }
                    Button(
                        modifier = Modifier.weight(1f),
                        onClick = onSave,
                        style = CouiButtonStyle.Secondary,
                    ) {
                        Text(text = "保存诊断日志", kind = CouiTextKind.Button)
                    }
                }
                Group(
                    title = "测试记录",
                    colors = colors,
                    footer = "标记来自真机 / 仿真测试记录，不代表所有机型组合都已验证。",
                ) {
                    verificationItems.forEachIndexed { index, item ->
                        if (index > 0) Divider()
                        val statusColor = when (item.status) {
                            "已验证" -> COLOR_GOOD
                            "待验证", "待实测" -> COLOR_BAD
                            else -> COLOR_WARN
                        }
                        RowItem(item.name, colors, value = item.status, valueColor = statusColor, summary = item.summary)
                    }
                    Divider()
                    Button(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                        onClick = {
                            openMoonDebug()
                        },
                        style = CouiButtonStyle.Secondary,
                    ) {
                        Text(text = "打开实况窗自检", kind = CouiTextKind.Button)
                    }
                }

                            }
                            if (page == "settings") {
                Group(
                    title = "手环",
                    colors = colors,
                    footer = "电量只同步当前匹配 MAC 的设备。识别不到手环时，再改这里的 MAC。",
                ) {
                    RowItem(
                        "匹配 MAC",
                        colors,
                        value = bandMac,
                        valueColor = if (bandMac.equals(Constants.BAND_MAC_DEFAULT, ignoreCase = true)) colors.summary else COLOR_GOOD,
                        summary = "默认 ${Constants.BAND_MAC_DEFAULT}",
                    )
                    Divider()
                    Button(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                        onClick = { editBandMac() },
                        style = CouiButtonStyle.Secondary,
                    ) {
                        Text(text = "编辑匹配 MAC", kind = CouiTextKind.Button)
                    }
                    Divider()
                    SwitchItem(
                        title = "手环电量常驻通知",
                        summary = "在手机通知栏显示当前手环电量。",
                        checked = batteryNotifyOn,
                        colors = colors,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_BATTERY_NOTIFICATION, it) },
                    )
                }
                Group(title = "相关应用", colors = colors) {
                    NavItem(
                        title = "华为运动健康",
                        summary = "查看手环连接与电量",
                        colors = colors,
                        onClick = { openPackage("com.huawei.health") },
                    )
                    Divider()
                    NavItem(
                        title = "OPPO 健康",
                        summary = "查看同步后的健康数据",
                        colors = colors,
                        onClick = { openPackage("com.heytap.health") },
                    )
                }
                Group(title = "关于", colors = colors) {
                    val localContext = LocalContext.current
                    val versionText = remember(localContext) {
                        try {
                            val info = localContext.packageManager.getPackageInfo(localContext.packageName, 0)
                            "${info.versionName}（${info.versionCode}）"
                        } catch (_: Throwable) {
                            "未知"
                        }
                    }
                    RowItem("应用版本", colors, value = versionText)
                    Divider()
                    RowItem(
                        "运行模式",
                        colors,
                        value = if (Constants.DEBUG_ALLOW_SHELL) "调试版" else "正式版",
                        valueColor = if (Constants.DEBUG_ALLOW_SHELL) COLOR_WARN else COLOR_GOOD,
                    )
                }

                            }
                        }
                    }
                }
            },
            secondary = { key, onBack ->
                val title = functionItems.firstOrNull { it.first == key }?.second ?: "功能"
                CouiSecondaryPage(title = title, onBack = onBack) {
                    if (key == "health") {
                Group(title = "开关", colors = colors) {
                    SwitchItem(
                        title = "健康同步总开关",
                        summary = "关闭后停止采集新数据与写入 OPPO 健康；已有健康数据不删除，已排队数据保留到重新开启。",
                        checked = healthOn,
                        colors = colors,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_HEALTH, it) },
                    )
                }
                Group(
                    title = "同步状态",
                    colors = colors,
                    footer = "待发送批次来自华为健康 pending 队列；待处理行数来自 OPPO 健康本地导入队列。",
                ) {
                    RowItem("OPPO 健康导入", colors, value = healthText, valueColor = healthColor)
                    Divider()
                    RowItem(
                        "待发送批次",
                        colors,
                        value = if (pendingBatches < 0) "未上报" else "$pendingBatches 批",
                        valueColor = when {
                            pendingBatches < 0 -> COLOR_WARN
                            pendingBatches == 0 -> COLOR_GOOD
                            else -> COLOR_WARN
                        },
                        summary = if (hwDaemon != null) "最近发送 ${formatClock(lastFlushAt)}" else null,
                    )
                    Divider()
                    RowItem(
                        "OPPO 待处理队列",
                        colors,
                        value = if (queuePending < 0) "未上报" else "$queuePending 行",
                        valueColor = when {
                            queuePending < 0 -> COLOR_WARN
                            queuePending == 0 -> COLOR_GOOD
                            else -> COLOR_WARN
                        },
                    )
                    Divider()
                    RowItem(
                        "已处理批次",
                        colors,
                        value = if (oppoMain == null) "未上报" else "$processed 批",
                        valueColor = if (oppoMain == null) COLOR_WARN else colors.title,
                        summary = if (oppoMain != null && latestSeq > 0) "最新 seq $latestSeq" else null,
                    )
                    Divider()
                    RowItem(
                        "最近入库时间",
                        colors,
                        value = formatClock(lastWriteAt),
                        valueColor = if (lastWriteAt > 0) colors.title else colors.summary,
                    )
                }

                    }
                    if (key == "live") {
                Group(
                    title = "开关",
                    colors = colors,
                    footer = "开关修改后跨进程即时生效；关闭时会给当前活动卡片发送结束事件。",
                ) {
                    SwitchItem(
                        title = "实况窗转发总开关",
                        summary = "关闭后先结束已显示的卡片，再停止转发新的实况窗事件。",
                        checked = liveOn,
                        colors = colors,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_LIVE, it) },
                    )
                    Divider()
                    SwitchItem(
                        title = "高德导航实况窗",
                        summary = "把高德导航的距离、动作与路名推送到手环实况窗。",
                        checked = liveAmapOn,
                        colors = colors,
                        enabled = liveOn,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_LIVE_AMAP, it) },
                    )
                    Divider()
                    SwitchItem(
                        title = "其它应用通用实况窗",
                        summary = "出行、音乐、录屏等白名单应用的通用兜底；不影响高德导航。",
                        checked = liveGenericOn,
                        colors = colors,
                        enabled = liveOn,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_LIVE_GENERIC, it) },
                    )
                }
                Group(title = "调试", colors = colors) {
                    NavItem(
                        title = "实况窗调试",
                        summary = "模拟推送、查看最近捕获、编辑后重放",
                        colors = colors,
                        onClick = {
                            openMoonDebug()
                        },
                    )
                }
                Group(
                    title = "运行状态",
                    colors = colors,
                    footer = "状态来自 SystemUI 插件通道。",
                ) {
                    RowItem(
                        "SystemUI 通道",
                        colors,
                        value = when {
                            sysui == null -> "未上报"
                            sysui.optBoolean("installed", false) -> "已加载"
                            else -> "未加载"
                        },
                        valueColor = when {
                            sysui == null -> COLOR_WARN
                            sysui.optBoolean("installed", false) -> COLOR_GOOD
                            else -> COLOR_BAD
                        },
                    )
                    Divider()
                    RowItem(
                        "当前实况窗",
                        colors,
                        value = if (sysui == null) "未上报" else "${sysui.optInt("activeCount", 0)} 个",
                        valueColor = if (sysui == null) COLOR_WARN else colors.title,
                    )
                    Divider()
                    RowItem(
                        "待发送事件",
                        colors,
                        value = if (sysui == null) "未上报" else "${sysui.optInt("pendingCount", 0)} 个",
                        valueColor = if (sysui == null) COLOR_WARN else colors.title,
                    )
                    Divider()
                    RowItem(
                        "最近事件",
                        colors,
                        value = if (lastEventAt > 0) formatClock(lastEventAt) else null,
                        valueColor = colors.summary,
                        summary = lastEventSummary,
                    )
                }

                    }
                    if (key == "system") {
                Group(
                    title = "开关",
                    colors = colors,
                    footer = "这些开关只影响手环回复触发的指令。",
                ) {
                    SwitchItem(
                        title = "手环回复控制免打扰",
                        summary = "允许后，手环回复“免打扰/勿扰”会切换手机免打扰；关闭后只忽略指令。",
                        checked = dndControlOn,
                        colors = colors,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_ALLOW_DND, it) },
                    )
                    Divider()
                    SwitchItem(
                        title = "手环回复控制热点",
                        summary = "允许后，手环回复“热点”会开关个人热点；关闭后只忽略指令。",
                        checked = hotspotControlOn,
                        colors = colors,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_ALLOW_HOTSPOT, it) },
                    )
                }
                Group(title = "当前状态", colors = colors) {
                    RowItem(
                        "免打扰",
                        colors,
                        value = when (dnd) {
                            true -> "已开启"
                            false -> "已关闭"
                            null -> "未上报"
                        },
                        valueColor = when (dnd) {
                            true -> COLOR_GOOD
                            false -> colors.title
                            null -> COLOR_WARN
                        },
                    )
                    Divider()
                    RowItem(
                        "个人热点",
                        colors,
                        value = when (hotspot) {
                            true -> "已开启"
                            false -> "已关闭"
                            null -> "未上报"
                        },
                        valueColor = when (hotspot) {
                            true -> COLOR_GOOD
                            false -> colors.title
                            null -> COLOR_WARN
                        },
                    )
                    Divider()
                    RowItem(
                        "设备空间",
                        colors,
                        value = when {
                            md == null -> "未上报"
                            mdRegistered -> "已注册"
                            else -> "待首次快照"
                        },
                        valueColor = when {
                            md == null -> COLOR_WARN
                            mdRegistered -> COLOR_GOOD
                            else -> COLOR_WARN
                        },
                    )
                }

                    }
                    if (key == "alarm") {
                Group(title = "开关", colors = colors) {
                    SwitchItem(
                        title = "手机闹钟联动到手环",
                        summary = "关闭后不再把手机闹钟推到手环，也忽略手环的停止/贪睡；正在响的会尝试结束。",
                        checked = alarmLinkOn,
                        colors = colors,
                        onCheckedChange = { onToggle(ConfigCenter.KEY_ALARM_LINK, it) },
                    )
                }
                Group(title = "当前状态", colors = colors) {
                    RowItem(
                        "联动状态",
                        colors,
                        value = when {
                            !alarmLinkOn -> "已关闭"
                            ringing -> "正在响铃"
                            clock != null && hwDaemon != null -> "待命中"
                            else -> "未上报"
                        },
                        valueColor = when {
                            !alarmLinkOn -> colors.summary
                            ringing -> COLOR_GOOD
                            clock != null && hwDaemon != null -> COLOR_GOOD
                            else -> COLOR_WARN
                        },
                    )
                }

                    }
                }
            },
        )
}
