# SubDashboard v9 — UI 层重写（Miuix 设计语言 + REAREye 框架移植）

> **⚠️ 状态标记（2026-08-06）**：本文为 v9 历史记录，文中键名/包名均为 v9.4 更名前的旧命名（如 `subscreen_module_active` → 现 `rearsurface_module_active`，`top.mlyr.subscreencenter` → 现 `top.mlyr.rearsurface`）。UI 架构（Miuix + 三 Tab + 悬浮导航）现状仍成立。当前命名契约见 `docs/ref/REFERENCE.md`。

## 概述

v9 是对 APK UI 层的完整重写。此前 UI 是基于 Material3 的自绘控制面板，v9 将界面整体移植为基于 **Miuix（miuix.kmp）设计语言**的范式，框架与动效体系移植自同仓库中的 GPL-3.0 项目 REAREye（`Decompile File/REAREye-dev`）。本次重写不涉及背屏渲染（Presentation / Rive / 状态机）与 LSPosed Hook 的核心逻辑，仅在必要处做了接口适配。

核心目标：**主页 / 设置 / 关于 三 Tab** 架构，Miuix 深浅色主题，悬浮导航栏，细节对齐 REAREye（圆角、毛玻璃、级联入场动效、流光背景）。

---

## 环境信息

| 项目 | 旧值 (v8) | 新值 (v9) |
|---|---|---|
| Kotlin | 2.1.0 | **2.3.21** |
| Compose BOM | 2024.12.01 | **2026.05.00** |
| compileSdk | 36 (minor 1) | **37** |
| minSdk | 26 | **31** (miuix-blur 要求) |
| targetSdk | 36 | 36 |
| AGP / Gradle / JDK | 9.3.1 / 9.5.0 / 21 | 不变 |
| UI 依赖 | material3 | miuix.kmp 0.9.0 + haze + backdrop + capsule |

新引入依赖：

```
miuix-ui / miuix-icons / miuix-blur 0.9.0   top.yukonga.miuix.kmp
haze 1.7.2                                   dev.chrisbanes.haze
backdrop 1.0.6                               io.github.kyant0
capsule 2.1.3                                io.github.kyant0
okhttp 5.3.2 / gson 2.14.0                   （主页版本更新检测）
material-icons-core                          （替换 material-icons-extended）
```

> 环境备注：SDK 无 cmdline-tools，v9 首次构建前需手动安装 android-37.0 平台（`platform-37.0_r02.zip` 解压到 SDK/platforms/）。

---

## 一、工具链升级

升级 Kotlin 与 Compose 以匹配 miuix.kmp 0.9.0 的元数据版本要求：

1. `libs.versions.toml`：kotlin 2.3.21、compose-bom 2026.05.00、activity-compose 1.9.3 → 由 BOM 提升、lifecycle-runtime-compose 2.10.0。
2. `app/build.gradle.kts`：compileSdk → 37，minSdk → 31，`buildFeatures { buildConfig = true }`。
3. 新增 buildConfigField 注入 git 元数据（替代 gropify 生成类）：

```kotlin
buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
buildConfigField("String", "GIT_BRANCH", "\"$gitBranch\"")
buildConfigField("int", "BUILD_NUMBER", "$gitVersionCode")
buildConfigField("String", "BUILD_CHANNEL", "\"dev\"")
buildConfigField("String", "VERSION_CODENAME", "\"SubScreen\"")
```

`gitHash / gitBranch / gitVersionCode` 在构建脚本中通过 `git rev-parse` 等命令获取。

**兼容性验证**：升级后原有背屏页面（DesktopPage / DashboardPage / Charging / Launch / HostPresentation）在 Compose 1.11 下编译通过，无需改动。

---

## 二、UI 框架移植（REAREye 范式）

源码包 `top.mlyr.subscreen` 下新增 `ui/` 与 `utils/`，移植自 REAREye（GPL-3.0）：

```
ui/
├── theme/
│   ├── Theme.kt          AppThemeMode（仅 Miuix 跟随系统/浅色/深色）+ AppTheme
│   └── Acrylic.kt        haze 亚克力封装（rearAcrylicEffect / rearAcrylicSource）
├── components/
│   ├── motion/ArtMotion.kt        ArtVisibilityMotion / ArtRevealItem / ArtStaggeredReveal / ArtSwapContent
│   ├── navigation/
│   │   ├── FloatingBottomBar.kt   悬浮岛导航栏（三层绘制 + 毛玻璃）
│   │   ├── DampedDragAnimation.kt 阻尼拖拽指示器
│   │   ├── DragGestureInspector.kt
│   │   ├── InteractiveHighlight.kt AGSL 手势高光
│   │   └── RearNavigationBar.kt   3 Tab 精简版（仅悬浮样式，无 QuickAction）
│   └── card/Card.kt                SuperCard（BasicComponent 包装）
├── config/
│   ├── PrefsManager.kt            SharedPreferences 封装（替代 YukiHookPrefsBridge）
│   └── ModuleConfig.kt            ConfigKeys + ModuleNavigationBarMode
├── icon/AppIcons.kt               13 个手写 ImageVector（见体积优化）
└── screen/
    ├── HomeScreen.kt   主页：激活/root/版本/更新检测
    ├── ConfigScreen.kt 设置：原有全部设置项 + 主题/导航模式
    └── AboutScreen.kt  关于：图标 + 流光背景 + 设备信息 + GitHub 栏

utils/
├── RootHelper.kt                    su 检测/命令执行
├── PageUtils.kt                    pageContentPadding / BlurredBar
├── other/DeviceConfigTools.kt      设备名/系统版本/副屏版本
├── other/OSVersionTools.kt         XMS/OS 版本拼装
├── effect/                         流光背景（AGSL shader）
│   ├── BgEffectBackground.kt / BgEffectPainter.kt / BgEffectConfig.kt
│   ├── OS2BgFrag.kt / FrameTimeSeconds.kt / DeviceType.kt
└── blend/ColorBlendToken.kt + BlurExt.kt
```

### 导航架构（MainActivity）

- `String` 路由 + `AnimatedContent`，`MainScreenOrder = ["home", "config", "about"]`，页面转场参数与 REAREye 一致（210/280/110/190ms、1/9 与 1/12 位移）。
- 底部 `RearNavigationBar`（FloatingBottomBar）用 `ArtVisibilityMotion` 包裹，`onGloballyPositioned` 实测高度回传各页 `bottomInnerPadding`。
- `AppTheme`（Miuix 深浅色）包裹全树，主题模式持久化于 SharedPreferences。

### 主题

按需求裁剪：**仅保留 Miuix 跟随系统 / 浅色 / 深色**，去掉 REAREye 的 Monet 动态色与自定义配色——项目自身零配色、零圆角定制，全部来自 miuix.kmp 库（16dp 卡片、ContinuousCapsule 导航、surfaceContainer 底）。

---

## 三、三大页面

### 主页（HomeScreen）

移植 REAREye 主页结构并做适配：

- **激活检测**：不依赖 Xposed API 存在性（详见 v9 功能修复 §五.1），读取 Hook 写入的 `Settings.Secure` 标记。
- **Root 检测**：`RootHelper.hasRootAccess()`（su）。
- **版本信息**：`AppProperties`（BuildConfig 注入的 GIT_HASH / BUILD_NUMBER / BUILD_CHANNEL / VERSION_CODENAME）。
- **版本更新检测**：OkHttp 请求 `api.github.com/repos/$owner/$repo/commits/$branch`（owner/repo/branch 从 GIT_BRANCH 解析，指向本项目仓库），比较最新 commit 前 7 位与本地 GIT_HASH，有差异显示更新警告卡。
- 卡片体系：WorkingStatusCard（激活绿/未激活红调色板 + 右下角 198dp 大图标）、RootWarningCard、UpdateWarningCard、ModuleInfoCard、UpdateInfoCard，均带 `RevealItem` 级联入场。
- 删除：REAREye 的彩蛋（EasterEgg）、帧通知、快捷停止菜单。

### 设置（ConfigScreen）

**不抄 REAREye 的配置页**，将原 v8 设置页全部内容迁入新框架（SuperCard + RevealItem + 分组标题）：

- 显示：主题模式、导航栏样式
- 背屏电源：自动亮度、亮度滑块（自动亮度关闭时显示）、保持唤醒、禁用背屏保护、ToSleep/WakeUp 按钮
- 背屏手势：手势开关、（开启时显示）映射增益滑块、左右/上下翻转、实时触摸日志

日志框移除「清空日志」按钮，下方小字标注「仅保留最近 128 条日志」。

### 关于（AboutScreen）

移植 REAREye 关于页核心件套：

- 顶部图标 + 应用名 + 版本号，`textureBlur` 混合（logoBlendColors）。
- **流光背景** `BgEffectBackground`（AGSL RuntimeShader，暗色深蓝紫/浅色粉蓝点阵），滚动时三段式淡出。
- 设备信息卡（设备名/型号/系统版本/OS 版本/模块版本/版本代号/副屏版本，设备名需 root）。
- GitHub 仓库链接卡（SuperCard + Link 图标）。

---

## 四、体积优化（102MB → 44.9MB，-56%）

### 1. material-icons-extended → 手写图标集

`material-icons-extended` AAR 达 **35.7MB**（classes.dex 42MB），debug 构建不裁剪导致 APK 巨大。方案：

- 换用 `material-icons-core`（823KB），覆盖常用图标：Home / Settings / Info / CheckCircle / Warning / Lock。
- 剩余 13 个图标（AutoMode / BrightnessHigh / DarkMode / DoNotDisturb / Handshake / LightMode / Power / Security / SmartToy / SwapHoriz / SwapVert / Sync / TouchApp）从 AndroidX `material-icons-extended` 源码 jar 提取 path data，手写为 `ui/icon/AppIcons.kt` 的 `ImageVector by lazy`（`materialIcon` / `materialPath` DSL，Apache-2.0）。

### 2. ABI 过滤

`ndk { abiFilters += "arm64-v8a" }`，native lib（librive-android 等）从四 ABI 30.4MB 降为单 ABI。

| 项 | 优化前 | 优化后 |
|---|---|---|
| classes.dex | 42.2MB | 17.8MB |
| lib/ | 30.4MB (4 ABI) | 单 ABI |
| APK 总计 | 102MB | **44.9MB** |

---

## 五、功能修复

### 1. 模块激活检测失效（主页一直显示未激活）

- **根因**：原检测 `Class.forName("de.robv.android.xposed.XposedBridge")`。LSPosed 只在「被至少一个已启用模块 scope 覆盖的进程」注入 Xposed API，本模块 scope 仅 `android`（system_server），App 进程无 API → 恒 false。
- **修复**：`SubscreenHook.handleLoadPackage` 中，模块被加载进 system_server 时向 `Settings.Secure` 写 `subscreen_module_active = 1`（UID 1000 可写，App 可读，RDSM 读取 `subscreen_power_sleep` 已有先例）；`HomeScreen.isModuleActivated(context)` 改为读取该标记。需重启手机加载新 Hook。

### 2. 亮度滑块拖动时亮屏缺失

- 恢复 v8 行为：滑块首次 `onValueChange` 发送 `EVENT_USER_DOUBLE_CLICK` 唤醒背屏，`onValueChangeFinished` 重置标志，每次拖动会话只亮一次。

### 3. 进程守护开关定案（移除）

- **审查结论**：背屏服务必须常驻，开关关闭 ≠ 真正停止保活（`START_STICKY` 系统级拉起、Binder keeper 内核级拉起），该开关无实际用户选择效益。
- **处理**：移除 UI 开关及全部选择逻辑（`KEY_KEEPER_ENABLED`、`sendKeeperUnregister`、`onStartCommand` 的 keeper extra），**保活机制默认全开**：
  - `onCreate` 恒定 `sendKeeperBinder()` → Hook `linkToDeath`（日志验证 `KEEPER: linkToDeath OK`）
  - `onStartCommand` 恒定返回 `START_STICKY`
- 期间曾尝试「开关关闭 → START_NOT_STICKY」方案，后因设计意图确认（开关无意义）而弃用。

### 4. 设置页排序调整

- 实时触摸日志移入「背屏手势」分组，且手势开关关闭时不显示增益滑块/翻转开关/日志框。
- ToSleep/WakeUp 按钮移入「背屏电源」分组。

---

## 六、变更文件清单

```
app/build.gradle.kts                       工具链升级 + buildConfigField + abiFilters
gradle/libs.versions.toml                  版本升级 + 新依赖 + icons-core
app/src/main/AndroidManifest.xml           （未变，minSdk 影响编译期）
res/values/strings.xml                     新增 UI 字符串，删除 keeper/清空日志
MainActivity.kt                            重写为 3 Tab + 悬浮导航栏
AppProperties.kt                           BuildConfig 元数据访问器
ui/theme/Theme.kt + Acrylic.kt             主题/亚克力
ui/components/motion/ArtMotion.kt          动效库
ui/components/navigation/…                 悬浮导航 5 文件
ui/components/card/Card.kt                 SuperCard
ui/config/PrefsManager.kt + ModuleConfig.kt
ui/icon/AppIcons.kt                        手写图标集
ui/screen/HomeScreen.kt / ConfigScreen.kt / AboutScreen.kt
utils/RootHelper.kt + PageUtils.kt
utils/other/DeviceConfigTools.kt + OSVersionTools.kt
utils/effect/…（6 文件）+ utils/blend/…（2 文件）
SubscreenHook.java                         激活标记写入（仅此一处 Hook 变更）
SubScreenService.java                      移除 keeper 选择逻辑，保活恒定
```

---

## 七、构建与部署

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug --no-configuration-cache   # 或 assembleDebug + adb install -r
```

- `SubscreenHook.java` 变更（激活标记）需**完全重启手机**；其余 App 层变更 `am force-stop + am start` 即可。
- 部署验证命令：

```
adb install -r "LSPound Module\app\build\outputs\apk\debug\app-debug.apk"
adb shell "am force-stop top.mlyr.subscreencenter; am start -n top.mlyr.subscreencenter/top.mlyr.subscreen.MainActivity"
```

---

## 八、验证

- 工具链升级后全量编译通过（含背屏旧页面）。
- 三大页面正常显示，悬浮导航可切换，页面转场动效正常。
- 背屏 Launch 充电动画与状态机日志正常（`RDSM: OVERLAY_ONLY → OFF`）。
- 激活标记 `settings get secure subscreen_module_active` 返回 1，主页显示「模块工作正常」。
- keeper 保活：`REGISTER_KEEPER → linkToDeath OK`，force-stop 后进程被拉起。
- APK 44.9MB，安装成功。

---

## 九、后续方向

1. APK 体积仍可再压：debug 构建开启 R8/资源裁剪，或迁移 `com.composables:icons-material-symbols-*`。
2. 设置页可引入 REAREye 的声明式配置树（ConfigNode）范式统一管理设置项。
3. 关于页可补 Contributors / Licenses 二级页。
4. 激活检测可增加「检测失败降级」逻辑（Settings.Secure 读不到时回退显示未知）。

---

*本文档基于 v9 UI 重写会话记录整理。UI 框架来源 REAREye（GPL-3.0，`Decompile File/REAREye-dev`）；图标来源 AndroidX material-icons（Apache-2.0）。*
