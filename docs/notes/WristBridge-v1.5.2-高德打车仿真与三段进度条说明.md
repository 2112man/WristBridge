# WristBridge v1.5.2 高德打车仿真与三段进度条（2026-12-23 17:30）

## 版本

- versionName 1.5.2 / versionCode 50
- 包名 dev.bcbcoloros，签名仍为原 bcb.jks（CN=BCB OnPhone）
- APK：`WristBridge-v1.5.2-taxi-progress.apk`
  - 大小 22,622,551 字节
  - SHA-256 `D794E202A23646241511846CD96CD66384743C9C961D7655CE233725FE3C68D9`
- 源码：`WristBridge-v1.5.2-taxi-progress-src.zip`（不含 keystore）
- 手机已安装 v1.5.2 并重启验证。

## 背景

v1.5.1 先加入了「高德打车（仿真注入）」：调试台构造伪造的高德 Seedling 原始 JSON，
经 StatusCenter 的 UID 校验调试通道发给 SystemUI，再走 `LiveWindowSide.onCardUiData`
的真实解析/门控/pending/HealthSide/华为健康/手环链路（绕过高德 App 本身）。

v1.5.1 真机验证后用户反馈：手环能显示两行文案，但没有高德打车应有的「一条线、三段」进度条。

## 查到的华为实况窗进度可视化模板

参考阿里云 EMAS《华为实况窗推送指南》（https://help.aliyun.com/document_detail/2983768.html）
及华为实况窗设计规范：

- 进度可视化模板用于打车、外卖等需要呈现完整进程及当前进度节点的场景；
- 场景事件：`notification.live.event = "TAXI"`；
- 模板类型：`notification.live.type = 3`；
- `notification.live.feature`：
  - `notification.live.feature.progressType = 0`
  - `notification.live.feature.indicatorType = 1`
  - `notification.live.feature.progress = 0..100`
  - `notification.live.feature.progressColor = -13534473`（#FF317AF7）
  - `notification.live.feature.progressBgColor = 419430400`（#19000000）
- 该模板在华为手机上还支持 nodeIcons / indicatorIcon / extendType 等可选字段；
  **华为手环 11 Pro 上实测：只发上述 progress 字段即可显示三段进度条，无需 nodeIcon。**

## v1.5.2 代码改动

1. `MoonPayload.nativeJson`
   - `notification.live.event` 可由 ev 的 `event` 指定，缺省仍 `OTHER`；
   - `notification.live.type` 可由 ev 的 `liveType` 指定，缺省仍按 progress 是否 >=0 取 3/1；
   - progress >= 0 时按原逻辑生成 `notification.live.feature` 的 progressType/indicatorType/progress/颜色字段。
2. `LiveWindowSide.handleUiJson`
   - 解析注入 JSON 中的可选 `__bcbxDebug`：`progress`、`event`、`liveType`；
   - 注入的 ev 带上这些值并进入正常 pending/flush 流程；真实 Seedling 卡片不受影响（无 `__bcbxDebug`）。
3. `LiveWindowSide` 高德文案兜底
   - `amapText()` 取不到文案时，回退到 `genericText(ui, pui)`，尽量让高德新卡片（如打车）仍能把可读文案带给手环。
4. `MoonDebugActivity`
   - 「高德打车（仿真注入）」模板新增「接单进度（0-100）」默认 15、「行程中进度（0-100）」默认 60；
   - 注入的 Seedling JSON 增加 `__bcbxDebug: {progress, event:"TAXI", liveType:3}`；
   - 调试台说明文字更新为使用华为实况窗进度可视化模板。

## 真机验证（v1.5.2）

手机：OPPO PKT110 / ColorOS 17.0.1.201 / Android 17，Root + LSPosed 2.2.2；
手环：华为手环 11 Pro。手机安装 v1.5.2 后重启。

1. 调试台选「高德打车（仿真注入）」，点「新建」（progress=15）
   - SystemUI：`调试注入 Seedling endOnly=false len=383`
   - `高德导航 新建 pkg=com.autonavi.minimap title=司机已接单 · 距您300米 text=高德导航 sid=bcbxdebugtaxi key=10009999&0&20_sid=bcbxdebugtaxi`
   - `已发送事件 key=bcbx:amap:bcbxdebugtaxi op=0`
   - 华为健康：`已提交华为健康推送 from=systemui len=827 comp=true`
   - 手环显示「司机已接单 · 距您300米」+ 三段进度条（用户确认）。
2. 点「更新」（progress=60）
   - `高德导航 更新 ... title=粤B·D12345 预计2分钟到达 ... op=1`
   - 华为健康 `comp=true`；手环文案和进度条都更新（用户确认）。
3. 点「结束」
   - `调试注入 Seedling endOnly=true len=170`
   - `结束 key=bcbx:amap:bcbxdebugtaxi` → `已发送事件 ... op=2`
   - 华为健康 `comp=true`；手环卡片消失（用户确认）。
4. 调试台操作历史三条均为 `ok / 已提交华为健康`。

## 仍待验证 / 说明

- **真实高德打车 Seedling 卡片**仍未拿到真实样本。v1.5.2 的进度模板只在「仿真注入」中使用；
  真实高德卡片目前仍按 `amapText()` 文案走 event=OTHER、type=1 的文本模板。
  等有真实打车样本后，需要根据真实 `ui_data` 识别打车卡，并决定如何把真实阶段映射到 progress/TAXI 模板。
- 第二行文案仍固定为「高德导航」；真实打车是否改成「高德打车」需等真实卡片前缀/字段确认后再定。
- 用户已确认：手环上三段进度条的新建（15）、更新（60）、结束全部正常。

## 文件

- `WristBridge-v1.5.2-taxi-progress.apk`
- `WristBridge-v1.5.2-taxi-progress-src.zip`
- `screenshot-taxi-debug.png`（调试台新字段截图）

## 调试命令（如需直接广播测试华为健康通道）

健康侧接收器只校验 `MOON_TOKEN`，可用 adb shell root 直接发送：

```powershell
adb push payload.json /data/local/tmp/payload.json
adb shell "su -c 'J=\$(cat /data/local/tmp/payload.json); am broadcast -a dev.bcbcoloros.MOON_EVENT -p com.huawei.health --es bcbx_tk bcbx-moon-9f3a2c7d --es json \"\$J\"'"
```

JSON 需含 `packageName/notificationId/notificationKey/title/text/notification.live.operation/type/event/titleOverlay/contentOverlay/feature/capsule`。
其中 `notificationId` 必须是 `MoonPayload.identity(key)` 的值（key 的 SHA-256 前 4 字节按源码公式混合）。
