# WristBridge v1.5.5 倒计时实况窗适配（2026-12-23 21:30）

## 版本

- versionName **1.5.5** / versionCode **53**
- 包名 dev.bcbcoloros，签名 bcb.jks（CN=BCB OnPhone）
- APK：`WristBridge-v1.5.5-countdown.apk`（22,655,319 字节）
  - SHA-256 `6FB2C93BA1381897349370D1F3C993162E9395FCA3D5F4EFDE5E9B3350923116`
- 源码：`WristBridge-v1.5.5-countdown-src.zip`（新增 ClockCountdown.java，不含 keystore）
- 手机已安装 v1.5.5 并重启。

## Watch-bridge 0.1.206-beta 的实况窗适配范围（反编译结论）

Watch-bridge 没有“应用白名单”：

- **通用 LiveAlert 抓取**（`SystemMoonWindowHook`）：hook OPPO
  `OplusLiveAlertNotificationsRepository.entryToLiveAlert / setLiveAlerts`，
  凡是 ColorOS 系统判定为流体云（entryFlag & 2）的 promoted 通知都抓，
  不限包名，同样读取 `android.title/android.text/android.progress*`。
  它的界面也写着「按系统流体云的应用开关判定」。
  所以除了用户点名的 美团/淘宝闪购/滴滴，任何 ColorOS 流体云应用（通知型）
  理论上都可同步，无需按 App 加白名单。
- **App 专有包名只发现**：
  - `com.sankuai.meituan`：`HuaweiLiveNotificationAdapter` 修改华为健康
    `NotificationPushListener` 的 Bundle flags（`data_flags & ~35`，并要求
    `oplusLiveAlertAppConfig` extra），让美团通知不被华为健康过滤；
    这是华为健康普通通知链路的补丁，本模块走 HandleIntentService 实况窗链路，不需要照搬。
  - `com.autonavi.minimap`：`PantanalCardAdapter` 的默认包名（快照适配，见下）。
  - 没有发现滴滴/淘宝/支付宝等其它 app 的硬编码名单。
- **另外的实况窗来源：ColorOS 时钟倒计时**
  （`ClockCountdownHook`，安装在 `com.coloros.alarmclock` 进程）：
  - 读取 `content://com.coloros.alarmclock.alarmclock/timer_schedule`
    （`_id,state,duration,alert_time,pause_remain_time`）；
  - 每 15s 生成 `clock-countdown:<id>` 事件，标题「倒计时/倒计时已暂停」，
    正文「剩余 mm:ss」，progress 0..100，op 0/1/2；
  - 本版本已移植。
- **Pantanal 快照适配（未移植）**：`PantanalCardAdapter.sync()` 只在 root 调用
  `content call … pantanalSync` 时读取 `/data/local/tmp/watchbridge-pantanal.json`，
  是通用 `serviceProvider/shortTitle/ticker/title/brand/content/shortContent/des/progress`
  字段的兜底适配器；APK 内没有生成该快照的代码，手机也没有该文件/相关常驻脚本。
  因此它不是可直接启用的自动来源，本轮未接入；其字段名已补进我们 GENERIC_KEYS。

> 结论：除了通用 LiveAlert（已经与 Watch-bridge 同级，覆盖所有流体云通知应用）之外，
> 还有实质差异的“其他适配”是 **ColorOS 时钟倒计时**，本轮已补上。

## 本轮新增：ClockCountdown.java

- `ClockSide.installAll()` 在时钟进程安装 `ClockCountdown.install(appCtx)`；
- 注册 `ContentObserver` 监听 timer provider 变化（250ms 去抖），首次 1s 后读一次，
  每 15s（或距结束更近时）刷新；
- 读 timer 行：state 1=运行中、2=暂停；运行中 remaining=alert_time-elapsedRealtime，
  暂停 remaining=pause_remain_time；progress=(duration-min(duration,remaining))/duration*100；
- 文案：标题「倒计时」/「倒计时已暂停」，正文「剩余 MM:SS」（>=1h 为 H:MM:SS）；
- 组包：`MoonPayload.nativeJson(ev,op)` → ACTION_MOON_EVENT + MOON_TOKEN → 华为健康；
  key=`clock-countdown:<id>`，package=`com.coloros.alarmclock`；
- 结束：provider 里消失的 id 发 op=2；总开关 `live_window` 关闭时也结束已显示的倒计时。
- 每 15 秒 progress/剩余时间变化时发 op=1，由原有 auto 进度模板显示三段进度条。

## 真机验证（v1.5.5，用户确认）

由于没有现成的计时器，root 往 OPPO 时钟 provider 插入了一条测试行
`_id=99001,state=1,duration=600000,alert_time=now+600000,pause_remain_time=0`：

1. 插入后立即：日志 `[时钟] 倒计时实况窗 op=0 id=99001 title=倒计时 text=剩余 09:58 progress=0`，
   华为健康 `已提交华为健康推送 … comp=true`。
   用户确认手环显示「倒计时」+「剩余 09:xx」+ 三段进度条。
2. 之后每 15s 左右：`op=1 … text=剩余 09:48 progress=2`、`剩余 09:31 progress=4` 等，
   华为侧均 comp=true（倒计时在走）。
3. 删除测试行后：`倒计时实况窗 op=2 id=99001`（华为侧 comp=true），用户确认手环卡片消失。
4. 测试行已删除，provider 当前无记录（`No result found`）。

## v1.5.4 已有内容（保留）

- Seedling 卡片销毁后等待 15s → 改为 3s（用户最终要求）。
- 支付宝哈啰单车 Seedling 适配（第一行状态、第二行大字「哈啰单车」）。
- LiveAlert 通用通道 + 美团/淘宝闪购/滴滴仿真按钮；用户确认文案+进度条正常。
- 通用开关 `bcbx_cfg_live_generic` 之前为 0，已设为 1。

## 仍未验证 / 说明

- 真实美团/淘宝闪购/滴滴订单的流体云没有样本（若实际是 Seedling 还需真实样本）。
- 真实高德导航结束的 3s 延迟体感未复测。
- Pantanal 快照适配未移植（需要外部脚本生成快照，当前不存在）。
- 倒计时测试用 provider 插入行完成，未用真实 OPPO 时钟 UI 启动倒计时复测。
