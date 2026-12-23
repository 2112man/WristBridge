# WristBridge v1.5.4 实况窗兼容与仿真适配（2026-12-23 21:05）

## 版本

- versionName **1.5.4** / versionCode **52**
- 包名 dev.bcbcoloros，签名仍为 bcb.jks（CN=BCB OnPhone）
- APK：`WristBridge-v1.5.4-live-compat.apk`（22,638,935 字节）
  - SHA-256 `DB86DE11EA8B5C35C949E783E651502605DAA7260F561ABC32BD61C84D4B0A4C`
- 源码：`WristBridge-v1.5.4-live-compat-src.zip`（不含 keystore）
- 手机已安装 v1.5.4 并重启。

v1.5.3 先完成实况窗结束延迟、哈啰单车、LiveAlert 仿真；v1.5.4 仅按用户要求把
Seedling 卡片销毁后的等待从 0.5s 回调为 **3s**（最终安装版本）。

## 1. 高德导航结束后手环残留时间

- 原因：`LiveWindowSide.scheduleEnd` 在 Seedling 卡片 `onDestroy/release` 后固定等待 15s
  才发 op=2，给界面重建留防抖时间。
- 用户要求改为 **3 秒**：`worker.postDelayed(r, 3000)`，日志文字同步改为 3s。
  （中途曾试 0.5s，后按用户要求回调为 3s。）
- 有新数据到来仍会 `cancelPendingEnd` 取消本次结束。
- 备注：3s 为按用户要求设置，尚未拿真实高德导航结束做体感复测。

## 2. 支付宝哈啰单车（Seedling 卡片适配）

根据用户桌面笔记《实况窗-支付宝适配笔记.md》（2026-12-21 真机捕获的记录）：

- 来源：支付宝内哈啰单车小程序，`dataSourcePkgName=com.eg.android.AlipayGphone`，sid=536879012，
  卡片 10000806（通知栏）/ 10000810（状态栏胶囊），两张同 sid 合并去重。
- 识别：`isAlipay && (ui.has("rideTime") || ui.has("rideDesc") || ui.has("rideStart"))`。
- 映射（用户选择与高德一样的交换版式）：
  - `title`（第一行状态）= `helloBikeText(ui)`：拼接 `title · desc · rideDesc`
    → 「骑行中 · 费用实时计价中 · 骑行时长约1分钟」；
    `rideDesc` 缺失时用 `rideStart+rideTime` 拼；
  - `text`（第二行大字固定）= **「哈啰单车」**；
  - 还车后仍走既有 onDestroy/release → scheduleEnd（3s）收尾。
- 需要开启「其它应用通用实况窗」开关（key 以 `bcbx:seed:` 开头，受 live_generic 门控）。
  **测试前手机上该开关是关闭的（bcbx_cfg_live_generic=0），本轮已通过 adb 设为 1。**
- 另外在 `GENERIC_KEYS` 末尾加了 Watch-bridge 用过的字段：
  `shortTitle, ticker, brand, shortContent, notificationTitle`。
- 调试台新增「哈啰单车（仿真注入）」按钮，伪造 Seedling JSON 走真实 SystemUI 解析链路。

### 真机验证（v1.5.3/v1.5.4，用户确认）

- 新建：日志 `哈啰单车 新建 ... title=骑行中 · 费用实时计价中 · 骑行时长约1分钟 text=哈啰单车`，
  华为 `comp=true`；用户确认手环文案一致。
- 更新：日志 `title=骑行中 · 费用实时计价中 · 骑行时长约2分钟 text=哈啰单车 op=1`；
  用户确认手环已更新为约2分钟。
- 结束：`op=2 comp=true`。

## 3. 美团 / 淘宝闪购 / 滴滴（LiveAlert 通知型流体云）

### Watch-bridge 0.1.206-beta 的分析结论

- `SystemMoonWindowHook` 直接 hook OPPO
  `OplusLiveAlertNotificationsRepository.entryToLiveAlert / setLiveAlerts`，
  对每条被系统判为 LiveAlert 的通知读取 `android.title/android.text/android.progress*`，
  **不限包名**、不带 app 特判（除美团的通知过滤补丁外）。
- 转成华为实况窗时 `MoonWindowPayload`：`event=OTHER`，progress>=0 时 `type=3`
  并填 `feature.progressType=0` 等进度字段。
- 华为手表无法使用的原因与我们的路线不同：Watch-bridge 需要特定华为健康版本的
  内部设备/能力接口（例如 1700008320/1700010320 的类名）以及手表能力 219/84；
  本模块继续走已验证的 `HandleIntentService` 实况窗通道，不依赖手表能力。
- Watch-bridge 对美团的特殊处理（`HuaweiLiveNotificationAdapter`）是修改华为健康
  `NotificationPushListener` 的 Bundle flags（`data_flags & ~35`）以让美团通知不被过滤；
  那属于华为健康"普通通知"链路，本模块不经过该链路，因此未照搬。
- `PantanalCardAdapter` 是读取 `/data/local/tmp/watchbridge-pantanal.json` 快照的辅助适配，
  字段 fallback：`shortTitle/ticker/title/brand`、`content/shortContent/des/notificationTitle`、`progress`。
  其中常用字段名已补进我们的 GENERIC_KEYS。

### 我们做的改动

- 把 `capture()` 里的入队逻辑抽成 `deliverLiveAlert(key,pkg,title,text,progress,debugId,debugNonce,sbn,promoted)`，
  真实 LiveAlert 通知与调试仿真共用同一段 pending/flush/HealthSide 链路。
- 新增调试通道：
  - `StatusCenter.injectDebugLiveAlert` → `ACTION_DEBUG_REQUEST` 的 `inject_live` extra（仍校验 UI UID）
  - `LiveWindowSide.injectDebugLiveAlert` → worker 线程 → `deliverLiveAlert`
  - 结束走 `inject_live_end=true` → `end(key)`（op=2）并回传 debug_id/nonce。
- 调试台新增三个按钮：**美团 / 淘宝闪购 / 滴滴**（LiveAlert 仿真），默认包名分别为
  `com.sankuai.meituan` / `com.taobao.taobao` / `com.sdu.didi.psnger`；
  新建/更新标题正文、进度 0-100 都可编辑（默认 30/70）；包名也可改。
- **显示策略（用户确认）**：保持 OPPO 通知的原始 title/text，不做高德式交换；
  progress>=0 用华为实况窗进度可视化模板（type=3）。
- LiveAlert 真实通知路径本身原来就不限包名，上述三家已在通用列表中；改动主要是
  补齐无样本时的仿真验证手段与字段 fallback。

### 真机验证（v1.5.3/v1.5.4，用户确认）

| App | 包名 | 仿真事件 | 手环结果 |
|---|---|---|---|
| 美团 | com.sankuai.meituan | 新建 title=外卖已接单 text=商家已接单，预计12:30送达 progress=30 | 文案+三段进度条正常（用户确认） |
| 美团 | 同上 | 更新 title=骑手正在配送 text=预计8分钟送达 progress=70 | 文案和进度都更新（用户确认） |
| 美团 | 同上 | 结束 op=2 | 日志 comp=true |
| 淘宝闪购 | com.taobao.taobao | 新建 title=闪购订单已接单 text=商家备货中，预计20分钟送达 progress=30 | 文案+进度条正常（用户确认） |
| 淘宝闪购 | 同上 | 更新（骑手正在配送/预计10分钟送达）→ 结束 | 日志 op=1/op=2 comp=true |
| 滴滴 | com.sdu.didi.psnger | 新建 title=司机已接单 text=司机正赶来，距您300米 progress=30 | 文案+进度条正常（用户确认） |
| 滴滴 | 同上 | 结束 op=2 | 日志 comp=true |

这些是**仿真 LiveAlert**（伪造事件直接进入 SystemUI 的 LiveAlert 入队函数），
不是从真实 App 通知触发的。真实订单仍无样本。

## 4. 仍未验证 / 说明

- 真实美团/淘宝闪购/滴滴订单的流体云没有样本：如果它们实际走通知型 LiveAlert，
  本次验证的通用链路应可用；如果走 Seedling `ui_data` 卡片，仍需真实样本确认字段。
- 真实高德导航结束的 3s 延迟体感未复测。
- 支付宝哈啰单车已用捕获样本字段仿真验证；真实余额/时长变化仍需实际骑车验证。
- `live_generic` 通用开关原为关闭，本轮测试已打开；如果用户想关掉，在状态页开关里操作。

## 文件

- `WristBridge-v1.5.4-live-compat.apk`
- `WristBridge-v1.5.4-live-compat-src.zip`
- `screenshot-debug-v154.png`
