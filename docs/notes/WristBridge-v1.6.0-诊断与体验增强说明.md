# WristBridge v1.6.0 诊断与体验增强（2026-12-23 21:50）

按用户确认的 Watch-bridge 借鉴顺序，本轮完成了：

1. 诊断/日志导出
2. 功能验证标记与自检入口
3. 权限 / 后台体检 + 快捷入口
4. 设备匹配 MAC 可编辑（设备选择的简化版）

版本：**1.6.0 / versionCode 54**
APK：`WristBridge-v1.6.0-ui.apk`（22,688,087 字节）
SHA-256 `0802818F4BEA730BA3F8C148C4C6848305B5A49295E98791AB6419B84EE9ECD6`
源码：`WristBridge-v1.6.0-ui-src.zip`（不含 keystore）
手机已安装 v1.6.0 并重启。

## 1. 诊断 / 日志导出

- `buildDiagnostics()` 统一生成诊断文本，内容在原有版本/设备/开关/各进程 JSON 基础上增加：
  - 导出时间、当前匹配 MAC；
  - 环境：通知权限、电池优化豁免、后台受限；
  - 实况窗调试历史最近 20 条（从 `bcbx_moon_debug.history` 读取：时间/动作/详情/状态/消息）；
  - LSPosed 日志路径提示。
- 底部新增按钮：
  - 「分享诊断日志」→ `ACTION_SEND text/plain` + chooser（已验证会弹出系统选择器）；
  - 「保存诊断日志」→ `Android/data/dev.bcbcoloros/files/diagnostics/wristbridge-YYYYMMDD-HHmmss.txt`
    （已实测生成 3235 字节文件；Toast 显示绝对路径）。
- 原有「复制诊断信息」也改为调用同一 `buildDiagnostics()`。

## 2. 功能验证标记与自检入口

主状态页新增「功能验证」分组，逐项显示名称/说明/状态（绿=已验证，橙=仿真验证/部分验证，红=待验证/待实测）：

- 健康同步：已验证
- 实况窗·高德导航：已验证
- 实况窗·高德打车：仿真验证
- 实况窗·哈啰单车：仿真验证
- 实况窗·LiveAlert（美团/淘宝闪购/滴滴）：仿真验证
- 实况窗·时钟倒计时：已验证
- 真实打车 / 外卖订单：待验证
- 高德导航结束延迟（3s）：待实测
- 闹钟 / 通知联动：部分验证

底部有「打开实况窗自检」按钮，跳转 MoonDebugActivity（已有高德/打车/哈啰/LiveAlert 仿真模板）。

## 3. 权限 / 后台体检 + 快捷入口

主状态页「当前状态」下新增「环境体检」分组：

- 应用通知权限：`NotificationManager.areNotificationsEnabled()` → 已开启/未开启；
- 电池优化：`PowerManager.isIgnoringBatteryOptimizations()` → 已忽略/受限制；
- 后台受限：`ActivityManager.isBackgroundRestricted` → 是/否；
- 未响应进程：`missingRoles.size` + 具体角色名；
- 一行操作按钮：
  - 「应用详情」→ `ACTION_APPLICATION_DETAILS_SETTINGS`；
  - 「电池优化」→ `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`（失败回退电池设置）；
  - 「允许自启动」→ 依次尝试 ColorOS 的
    `com.coloros.safecenter/.permission.startup.StartupAppListActivity` 等 4 个组件，失败回退应用详情；
  - 「通知设置」→ `ACTION_APP_NOTIFICATION_SETTINGS`；
  - 「打开华为健康」→ `com.huawei.health` 启动页；
  - 「打开OPPO健康」→ `com.heytap.health` 启动页。

v1.6.0 首次启动环境体检实测显示：

- 应用通知权限：未开启
- 电池优化：受限制
- 后台受限：否
- 未响应进程：5 个（重启后目标 App 未启动时的正常状态）

> 用户现在可以直接在状态页看到这三项环境问题并点按钮跳到系统设置；本轮未替用户改通知权限/电池优化。

## 4. 设备匹配 MAC 可编辑（设备选择简化版）

- 新增「设备匹配（高级）」分组：显示当前匹配 MAC，默认 `F8:3B:7E:0A:24:D3`；
  「编辑匹配 MAC」弹 Android AlertDialog + EditText，校验 `AA:BB:CC:DD:EE:FF`。
- 跨进程保存：`ConfigCenter.ACTION_SET_BAND_MAC`（UI → system_server，仍校验 UI UID）→
  `Settings.Global` 键 `bcbx_band_mac`；`ConfigCenter.readBandMac()` 供 UI / MyDevicesSide 读取。
- `MyDevicesSide.btBandName()` 改为使用 `ConfigCenter.readBandMac(appCtx)` 进行蓝牙 MAC 匹配；
  找不到时仍回退原有名称匹配。
- 真机验证：打开对话框直接保存默认 MAC 后，`settings get global bcbx_band_mac` 返回
  `F8:3B:7E:0A:24:D3`（由 system_server 接收器写入成功）。

说明：这是「手动匹配 MAC」而不是读取华为运动健康已配对设备列表的完整选择器；
完整列表选择留待后续（需要接华为健康设备接口）。

## 5. 未做 / 仍待

- **通知范围与手机清除→手表跟随**（三档通知范围、应用选择、通知识别/清理）：这是 Watch-bridge 最大的额外功能，
  需要 hook 华为健康 `NotificationPushListener` 并处理应用选择/移除联动，工程量大，本轮未做。
- 读取已配对设备列表的完整设备选择 UI。
- 真实美团/淘宝闪购/滴滴订单流体云样本仍待验证。
- 真实高德导航结束的 3 秒延迟体感未复测。
- Pantanal 快照适配（需要外部 root 脚本生成 snapshot）未接入。

## 文件

- `WristBridge-v1.6.0-ui.apk`
- `WristBridge-v1.6.0-ui-src.zip`
- `screenshot-main-v160.png`（环境体检）
- `screenshot-bottom-v160.png`（功能验证 / 设备匹配 / 诊断日志按钮）
