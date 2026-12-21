# WristBridge

华为手环 × ColorOS 互联模块（LSPosed / Xposed）。把华为手环 11 Pro 和 ColorOS 17 手机打通：健康数据同步到 OPPO 健康、导航实况窗上腕、设备空间手环卡片、闹钟联动、手环回复控制勿扰/热点、电量通知与手机状态推送。

> 个人自用项目，仅适配下文列出的环境。不同 ROM / App 版本混淆名可能变化，升级后需重新核对 hook 点。

## 功能

### 健康数据同步（华为运动健康 → OPPO 健康）
- 实时采集 + 30 天历史回填：步数 / 距离 / 热量、心率、血氧、压力、睡眠、HRV（1073 原始点 + 1074 日统计）。
- 修复 OPPO 健康首页「身心状态」（HRV）卡片不显示：补齐 `stress / stressState / avgStress` 等字段，并在 `SportDaemonService` 进程读时兜底。

### 实况窗（弦月窗）
- 高德地图导航 → 手环实况窗：标题「高德导航」，正文「距离 + 动作 + 路名」（如「90米 进入 蚝丰一路」），支持新建 / 更新 / 退出自动结束。
- 其它 App 走通用兜底（内置常用出行/外卖/音乐等白名单，系统相册类噪声卡片会被跳过）。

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
| 华为运动健康 | 17.0.11.300（`com.huawei.health`） |
| OPPO 健康 | 6.11.11（`com.heytap.health`） |
| 设备空间 | 17.25.30（`com.heytap.mydevices`） |
| 时钟 | 17.9.10（`com.coloros.alarmclock`） |
| 模块 | 包名 `dev.bcbcoloros`，versionName `1.0.0` / versionCode `43` |

## 安装

1. 安装 APK（见 Release 附件 `WristBridge-v1.0.0.apk`）。
2. 在 LSPosed 中启用 **WristBridge**，作用域勾选：
   - 系统框架（`android`）
   - 华为运动健康（`com.huawei.health`）
   - 设备空间（`com.heytap.mydevices`）
   - 时钟（`com.coloros.alarmclock`）
   - OPPO 健康（`com.heytap.health`）
   - 系统界面（`com.android.systemui`）
3. 重启手机。

## 配置说明

- 手环 MAC：`Constants.BAND_MAC_DEFAULT` 与 `MyDevicesSide.BAND_MAC` 默认是开发者手环的 MAC，请改成自己的手环 MAC（或保持一致）。
- 设备空间卡片：若卡片异常，把 `MyDevicesSide.ENABLED` 改为 `false` 可整体关闭。
- 实况窗白名单：`LiveWindowSide.GENERIC_PKGS` 可增删支持的 App 包名；高德走专门映射。

## 构建

- 环境：JDK 17+、Android SDK Platform 36、Gradle Wrapper 8.11.1
- 命令：`./gradlew assembleDebug`，产物位于 `app/build/outputs/apk/debug/app-debug.apk`
- 依赖：`de.robv.android.xposed:api:82`（仅编译期）

## 安全设计

- 正式版 `Constants.DEBUG_ALLOW_SHELL = false`：所有调试口令广播失效。
- `system_server` 指令只接受发送方 uid 为华为健康的广播。
- 实况窗事件从 SystemUI 广播到华为健康时带内部 token 校验。
- 普通通知快捷回复仅处理以 `#` 开头的文本，避免误拦截正常回复。

## 目录结构

```
app/src/main/java/dev/bcbcoloros/
├── ModuleEntry.java        LSPosed 入口，按包名/进程分发
├── HealthSide.java         华为健康侧 hook（连接/电量/回复/闹钟转发）
├── HuaweiCapture.java      华为 HiHealth 数据采集
├── HealthBackfill.java     历史数据回填（30 天）
├── HeytapImport.java       OPPO 健康写入（含 HRV 卡片修复）
├── HealthQueue*.java       健康数据中转队列
├── MyDevicesSide.java      设备空间虚拟手环卡（图标/名称/电量/连接）
├── MdBridge.java           华为健康 → 设备空间 快照广播
├── ClockSide.java          ColorOS 时钟 hook（响铃开始/结束、停止/贪睡）
├── RingBridge.java         手机闹钟 → 手环响铃消息
├── StatusPusher.java       手机状态（闹钟/勿扰/热点）推送到手环
├── BatteryNotifier.java    手环电量常驻通知
├── Controllers.java        勿扰 / 热点 开关执行（system_server）
├── SystemSide.java         system_server 指令接收器
├── LiveWindowSide.java     SystemUI 流体云 → 实况窗事件
├── MoonPayload.java        华为实况窗 JSON 载荷
├── BandIconData.java       内嵌手环图标（1008×1008 PNG）
├── CommandParser.java      手环回复文本 → 指令
├── Shared.java / Log.java / Constants.java
```

## 版本历史

- **v1.0.0** (43)：正式版。改名 WristBridge，关闭调试后门；实况窗（高德导航）、HRV 卡片修复、设备空间图标与蓝牙名绑定、回归验证完成。
- v0.9.x：HRV 卡片修复（1073/1074 stress 字段、守护进程读补齐）、实况窗从 0 到 1（高德 + 通用兜底）、设备空间图标与蓝牙名绑定。
- v0.5.1：设备空间卡片真实连接状态。
- v0.5：手机闹钟 ↔ 手环联动。
- v0.6.x – v0.8.x：华为健康 → OPPO 健康 全量数据同步与 30 天回填、HRV 采集。
- v0.1 – v0.5：手环回复控制勿扰/热点、状态推送、电量通知、设备空间卡片。

## 免责声明

- 本项目仅供个人自用与学习交流，与华为、OPPO、高德等厂商无关。
- 模块通过 hook 本机已安装应用的内部接口实现功能，相关 App 更新后可能失效；使用风险自负。

## 致谢

- 原版 BandClockBridge 的功能思路。
- Watch-bridge 项目对华为实况窗 / 流体云的逆向分析参考。
