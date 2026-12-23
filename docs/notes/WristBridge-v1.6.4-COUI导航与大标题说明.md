# WristBridge v1.6.4 COUI 底部导航 + 折叠大标题（2026-12-23 22:45）

## 版本

- versionName **1.6.4** / versionCode **58**
- APK：`WristBridge-v1.6.4-coui.apk`（22,907,653 字节）
  - SHA-256 `7D20A554BEDACA7D25BC9736BEE87596F9358B251D15DC1D8F78879AE81D1D28`
- 源码：`WristBridge-v1.6.4-coui-src.zip`（不含 keystore）
- 手机已安装 v1.6.4（`pm install -r` 后重新打开）。

## 用户反馈与参考

用户反馈两点：

1. 上一版底部导航是自己画的文字 Row，不是 COUI 设计；
2. 每个一级导航页的标题要有「滑到顶部放大、往下滚缩小」的折叠大标题效果。

已查看手机上安装的 LuckyTool（`com.luckyzyx.luckytool`）以及其源码：

- `ui/compose/components/UiStyle.kt` 的 `CouiTabsBar` 使用
  `com.itos.coui.navigation.NavigationBar`（悬浮胶囊底栏）+ `CouiNavigationItem`
  （标题 + 未选中/选中图标），图标来自独立的 `com.github.itoseo.coui-kit:coui-icons`；
- `ui/compose/components/coui/CouiPageScaffold.kt` 的页面标题为
  `CouiTextKind.HomeTitle` 大标题，并由 `CouiTopAppBarScrollBehavior` + nestedScroll 折叠。

## v1.6.4 改动

### 1. 底部导航改用 COUI 官方组件

- `settings.gradle` 增加 `https://jitpack.io` 仓库；
- `app/build.gradle` 增加：
  ```groovy
  implementation('com.github.itoseo.coui-kit:coui-icons:17.0.1') {
      exclude group: 'com.github.itoseo.coui-kit', module: 'coui'
  }
  ```
  注：coui-icons 的传递依赖会再引入一份同版本 coui，导致 duplicate class；
  已用 exclude 排除，继续使用原来的 `io.github.itoseo:coui:17.0.1`。
- 底部导航改成 `CouiNavigationBar`：
  - 用 `CouiFloatingRenderer()`（Android 14+，构造失败则回退到旧的自绘底部栏）渲染悬浮胶囊；
  - `CouiNavigationItem` 使用 COUI 图标：
    - 首页：Outlined.Favorite / Filled.Favorite
    - 功能：Outlined.SliderCustom
    - 诊断：Outlined.Info / Filled.Info
    - 设置：Outlined.Setting / Filled.Setting
  - 菜单宽度按 LuckyTool 的算法：每项 52dp、项间距 8dp，加上 kit 的两侧附件位；
  - 选中项用实心图标 + 强调色，未选中描边图标；
  - 点击项仍然走 `selectTab()`，二级页时再次点「功能」回功能列表。

### 2. 折叠大标题

- TopAppBar 从固定 `TopAppBar` 换成 `com.itos.coui.topappbar.LargeTopAppBar`；
- 使用 `CouiTopAppBarDefaults.exitUntilCollapsedScrollBehavior()`；
- Scaffold 增加 `Modifier.nestedScroll(topBarScroll.nestedScrollConnection)`；
- 标题使用 `CouiTextKind.HomeTitle`（展开时大字号，收起时回到普通栏标题）；
- 切换底部 Tab / 功能页时仍 `scrollState.scrollTo(0)`，标题回到展开态；
- 顶栏动作（返回 / 刷新）保留在 LargeTopAppBar 的 actions 中。

## 真机验证（v1.6.4）

- 首页展开态截图：标题「WristBridge」为超大字号；底部为 COUI 悬浮胶囊底栏，带
  首页/功能/诊断/设置图标与文字。
- 向下滑：标题从大字号收起为顶部小字号（`screenshot-home-collapsed-v164.png`）。
- 滑回顶部：标题重新放大（`shot-v164-reexpanded.png` 验证）。
- 点底部「功能」：标题变为大字号「功能」，功能列表 4 项正常显示（`screenshot-functions-v164.png`）。
- 底部导航未与手势条重叠；悬浮胶囊位于手势条上方。

## 文件

- `WristBridge-v1.6.4-coui.apk`
- `WristBridge-v1.6.4-coui-src.zip`
- `screenshot-home-expanded-v164.png`
- `screenshot-home-collapsed-v164.png`
- `screenshot-functions-v164.png`
