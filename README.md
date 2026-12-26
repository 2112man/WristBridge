# WristBridge

华为手环 × ColorOS 互联模块（LSPosed / Xposed）。把华为手环 11 Pro 和 ColorOS 17 手机打通：健康数据同步到 OPPO 健康、导航/流体云实况窗上腕、设备空间手环卡片、闹钟联动、手环回复控制勿扰/热点、电量通知与手机状态推送。

**当前版本：v1.7.5（versionCode 69）**

> 个人自用项目，仅适配下文列出的环境。不同 ROM / App 版本混淆名可能变化，升级后需重新核对 hook 点。

## v1.7.5 亮点

- **电量同步**：华为运动健康 17.0.11.310 后改接新 hook，并按匹配 MAC 过滤。
- **COUI 页面**：首页 / 功能 / 诊断 / 设置可左右滑动；功能二级页为完整独立页面，带大标题和返回。
- **预测式返回**：二级页左右边缘跟手返回，对照系统设置页的侧滑效果。
- **下拉刷新**：打开应用、回到前台和停留期间自动刷新；顶部下拉仍可手动刷新。列表可从底部悬浮菜单下方穿过。
- **体积**：release 打开 R8 与资源收缩，仅保留 `arm64-v8a`。

## 功能

### 健康数据同步（华为运动健康 → OPPO 健康）
- 实时采集 + 30 天历史回填：步数 / 距离 / 热量、心率、血氧、压力、睡眠、HRV（1073 原始点 + 1074 日统计）。
- 修复 OPPO 健康首页「身心状态」（HRV）卡片不显示：补齐 `stress / stressState / avgStress` 等字段，并在 `SportDaemonService` 进程读时兜底。

### 实况窗（多来源）
- **高德地图**：驾车 / 骑行 / 步行 / 公交导航文案；第一行路线指引、第二行大字「高德导航」。Seedling 卡片销毁后 3 秒结束（等待可调，见 `LiveWindowSide.scheduleEnd`）。
- **支付宝哈啰单车**：`com.eg.android.AlipayGphone` 的 Seedling 卡（`rideTime/rideDesc/rideStart`），第一行状态、第二行大字「哈啰单车」。
- **LiveAlert 通知型流体云**：`OplusLiveAlertNotificationsRepository` 通用捕获，不限包名；title/text 保持 OPPO 原样，progress 0..100 走华为进度模板。已用仿真验证美团 / 淘宝闪购 / 滴滴。
- **ColorOS 时钟倒计时**：读取 `com.coloros.alarmclock` 的 timer provider，15 秒刷新「剩余 mm:ss」+ 三段进度条。
- **调试台**：`MoonDebugActivity` 模拟/闭环调试，带注入、最近捕获、历史记录、编辑重放。

### UI（v1.7.5）
- 首页：手环名称、连接、电量，以及健康同步 / 实况窗 / 系统联动 / 闹钟概况。
- 功能：按数据同步 / 实况窗 / 手机联动分组，进入后为完整二级页。
- 诊断：环境体检、功能验证标记、模块诊断、日志导出。
- 设置：设备匹配 MAC、电量常驻通知、相关应用和版本信息。

### 设备空间手环卡片
- 在「设备空间」注入虚拟手环卡：官方样式图标（华为手环 11 Pro 黑色表带，1008×1008 透明图内嵌）、电量、连接状态。
- 卡片名称动态跟随系统蓝牙名：蓝牙里改名后自动同步。

### 手环 ↔ 手机联动
- 闹钟联动：手机闹钟响铃同步到手环；手环上「停止 / 贪睡」控制手机闹钟。
- 手环回复指令：回复「免打扰 / 开启热点 / 关闭热点」等 → 手机切换勿扰 / 热点；其它回复被拦截，不再触发华为默认逻辑。
- 手机状态推送：把「下个闹钟 / 免打扰 / 热点」推送到手环通知，状态变化时自动更新。
- 电量常驻通知：通知栏常驻显示手环电量（低重要性）。

## 适配环境

| 项 | 版本 |
|---|---|
| 手机 | OPPO PKT110，ColorOS 17（Android 17 / SDK 37），Root + LSPosed |
| 手环 | 华为手环 11 Pro（HUAWEI Band 11 Pro） |
| 华为运动健康 | 17.0.11.310（`com.huawei.health`） |
| OPPO 健康 | 6.11.11（`com.heytap.health`） |
| 设备空间 | 17.25.30（`com.heytap.mydevices`） |
| 时钟 | 17.9.10（`com.coloros.alarmclock`） |
| 模块 | 包名 `dev.bcbcoloros`，`versionName 1.7.5` / `versionCode 69` |

## 安装

1. 安装 APK（Release 附件 `WristBridge-v1.7.5.apk`）。
2. 在 LSPosed 中启用 **WristBridge**，作用域勾选：
   - 系统框架（`android`）
   - 华为运动健康（`com.huawei.health`）
   - 设备空间（`com.heytap.mydevices`）
   - 时钟（`com.coloros.alarmclock`）
   - OPPO 健康（`com.heytap.health`）
   - 系统界面（`com.android.systemui`）
3. 重启手机。
4. OPPO 健康、华为健康、设备空间的 hook 进入各自进程生效；实况窗调试请从状态页「功能 → 实况窗 → 实况窗调试」进入。

## 配置说明

- **手环 MAC**：默认 `F8:3B:7E:0A:24:D3`。可在应用「设置 → 设备匹配（高级）」里修改；保存经 system_server 写入 `Settings.Global` 的 `bcbx_band_mac`，`MyDevicesSide` 会读取它匹配蓝牙设备。
- **通用实况窗开关**：「其它应用通用实况窗」控制 `bcbx:seed:` 卡（包括支付宝哈啰单车）；使用应开启。
- **设备空间卡片**：若卡片异常，把 `MyDevicesSide.ENABLED` 改为 `false` 可整体关闭。
- **实况窗白名单**：`LiveWindowSide.GENERIC_PKGS` 可增删 Seedling 通用兜底的 App 包名；LiveAlert 通知型不限包名。

## 构建

- 环境：JDK 17、Android SDK Platform 37.1（compileSdk 37 minor 1）、Gradle 9.6.0（Wrapper 已提供）、LSPosed API 82。
- 命令（Windows）：`gradlew.bat assembleRelease`，产物位于 `app/build/outputs/apk/release/app-release.apk`。
- 依赖：`de.robv.android.xposed:api:82`（仅 compileOnly）、`io.github.itoseo:coui:17.0.1`、`com.github.itoseo.coui-kit:coui-icons:17.0.1`（通过 JitPack，已排除其传递的 coui 避免 duplicate class）、AndroidX activity-compose/core-ktx。
- **本仓库不含签名 keystore**。`app/build.gradle` 的 release 暂用 debug 签名；要发正式签名请自行配置 `signingConfigs.release`。

## 实况窗协议备注

- 华为实况窗进度可视化模板：`event=TAXI`（打车）/一般 `OTHER`，`type=3`，`feature.progressType=0`、`indicatorType=1`、`progress=0..100`；手环 11 Pro 实测可显示三段进度条，无需 nodeIcon / indicatorIcon。
- `notification.live.event=TAXI` 等字段由 `MoonPayload.nativeJson()` 生成，再经 `HealthSide` 的 `HandleIntentService` 通道提交给华为健康。
- SystemUI 侧调试注入入口只有 UI 进程 UID 才能调用；注入的 Seedling JSON 用 `__bcbxDebug` 传 progress/event/liveType。

## 目录结构

```
app/src/main/java/dev/bcbcoloros/
├── ModuleEntry.java        LSPosed 入口，按包名/进程分发
├── HealthSide.java         华为健康侧 hook（连接/电量/回复/闹钟转发/实况窗推送）
├── HuaweiCapture.java      华为 HiHealth 数据采集
├── HealthBackfill.java     历史数据回填（30 天）
├── HeytapImport.java       OPPO 健康写入（含 HRV 卡片修复）
├── HealthQueue*.java       健康数据中转队列
├── MyDevicesSide.java      设备空间虚拟手环卡（图标/名称/电量/连接）
├── MdBridge.java           华为健康 → 设备空间 快照广播
├── ClockSide.java          ColorOS 时钟 hook（响铃开始/结束、停止/贪睡）
├── ClockCountdown.java     ColorOS 倒计时 → 手环实况窗
├── RingBridge.java         手机闹钟 → 手环响铃消息
├── StatusPusher.java       手机状态（闹钟/勿扰/热点）推送到手环
├── BatteryNotifier.java    手环电量常驻通知
├── Controllers.java        勿扰 / 热点 开关执行（system_server）
├── SystemSide.java         system_server 指令接收器
├── LiveWindowSide.java     SystemUI 流体云 → 实况窗事件（Seedling / LiveAlert）
├── MoonPayload.java        华为实况窗 JSON 载荷
├── StatusCenter.java       状态页跨进程只读状态
├── ConfigCenter.java       跨进程开关（Settings.Global + 广播）
├── MoonDebugActivity.kt    实况窗调试台（模拟/捕获/重放）
├── MainActivity.kt         Activity 生命周期、状态广播、诊断导出
├── StatusScreen.kt         四个一级页和功能二级页
├── CouiNav.kt              COUI 页面骨架、二级页栈、预测式返回
├── CouiPullRefresh.kt      COUI 下拉刷新
├── BandIconData.java       内嵌手环图标（1008×1008 PNG）
├── CommandParser.java      手环回复文本 → 指令
├── Shared.java / Log.java / Constants.java
```

## 版本历史

- **v1.7.5** (69)：电量 hook 适配华为健康 17.0.11.310；COUI 分页与预测式返回；下拉刷新与底栏穿透；R8 缩小安装包。
- v1.6.4 (58)：COUI 悬浮胶囊底部导航 + 折叠大标题；一级页 4 个 Tab；功能二级页。
- v1.6.1 (55)：主页面改造（顶部标签）；v1.6.2/1.6.3 中间迭代。
- v1.6.0 (54)：诊断/日志导出、功能验证标记与自检、环境体检与快捷入口、设备匹配 MAC 可编辑。
- v1.5.5 (53)：ColorOS 时钟倒计时实况窗。
- v1.5.4 (52)：Seedling 结束延迟 3s、支付宝哈啰单车适配、LiveAlert 仿真（美团/淘宝闪购/滴滴）。
- v1.5.2 (50)：高德打车仿真注入 + 华为实况窗三段进度条。
- v1.5.1 (49)：高德打车仿真注入模板（SystemUI 完整链路）。
- v1.5.0 (48)：高德全部导航模式排版交换 + 骑行/步行/公交适配。
- v1.4.0 (47)：实况窗调试台（模拟、捕获、重放、回执、历史）。
- v1.3.0 (46)：8 个跨进程开关。
- v1.2.0 (45)：COUI 只读状态页。
- v1.1.0：真实手机源码优化、ACK/去重/重试/睡眠扫描/HRV 修复。
- v1.0.0 (43)：改名 WristBridge，关闭调试后门，设备空间图标与蓝牙名绑定。
- v0.5 ~ v0.9.x：健康数据同步与 30 天回填、HRV、实况窗从 0 到 1、闹钟联动。

## 文档

- [v1.7.5 电量同步与 COUI 交互说明](docs/notes/WristBridge-v1.7.5-电量同步与COUI交互说明.md)
- [v1.6.4 COUI 导航与大标题说明](docs/notes/WristBridge-v1.6.4-COUI导航与大标题说明.md)
- [v1.6.3 底部导航与功能二级页说明](docs/notes/WristBridge-v1.6.3-底部导航与功能二级页说明.md)
- [v1.6.0 诊断与体验增强说明](docs/notes/WristBridge-v1.6.0-诊断与体验增强说明.md)
- [v1.5.5 倒计时实况窗适配说明](docs/notes/WristBridge-v1.5.5-倒计时实况窗适配说明.md)
- [v1.5.4 实况窗兼容与仿真适配说明](docs/notes/WristBridge-v1.5.4-实况窗兼容与仿真适配说明.md)
- [v1.5.2 高德打车仿真与三段进度条说明](docs/notes/WristBridge-v1.5.2-高德打车仿真与三段进度条说明.md)
- 截图：`docs/images/screenshot-home-v175.png`、`docs/images/screenshot-diag-scroll-v175.png`、`docs/images/screenshot-back-mid-v175.png`

## 已知限制

- 真实美团 / 淘宝闪购 / 滴滴订单的流体云尚未拿到真实样本；目前验证的是 LiveAlert 仿真链路（若实际走 Seedling 还需样本确认）。
- 真实高德导航结束后的 3 秒结束延迟已按体感确认。
- 通知范围三档 / 应用选择 / 手机清除→手表跟随尚未实现（需要 hook 华为健康 NotificationPushListener，属于独立工作量）。
- 未接入 Pantanal 快照（`/data/local/tmp/watchbridge-pantanal.json` 需要 root 脚本生成）。

## 安全设计

- 正式版 `Constants.DEBUG_ALLOW_SHELL = false`：所有调试口令广播失效。
- `system_server` 指令只接受发送方 uid 为华为健康的广播。
- 实况窗事件从 SystemUI 广播到华为健康时带内部 token 校验。
- 普通通知快捷回复仅处理以 `#` 开头的文本，避免误拦截正常回复。

## 免责声明

- 本项目仅供个人自用与学习交流，与华为、OPPO、高德等厂商无关。
- 模块通过 hook 本机已安装应用的内部接口实现功能，相关 App 更新后可能失效；使用风险自负。

## 致谢

- 原版 BandClockBridge 的功能思路。
- Watch-bridge 项目对华为实况窗 / 流体云的逆向分析参考。
- LuckyTool 的 COUI 布局与折叠大标题参考。
