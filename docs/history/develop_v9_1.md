# SubDashboard v9.1 — UI 信息架构重构（状态/信息迁移 + 卡片适配修复）

> **⚠️ 状态标记（2026-08-06）**：本文为 v9.1 历史记录，包名/组件名均为 v9.4 更名前的旧命名（`top.mlyr.subscreencenter` → 现 `top.mlyr.rearsurface`）。v9.2 的设置入口劫持（`miui.intent.action.rearscreen_setting` 重定向 + `updateHeaderList` 改名）与"背屏截屏"深链在当前代码中仍生效。

> 日期：2026-08-04
> 本次版本为纯 App 层（UI）调整，不涉及 `SubscreenHook.java` 与背屏渲染核心逻辑，无需重启手机，仅 `force-stop` + `am start` 生效。

---

## 一、设计意图

v9 重写 UI 后，主页 / 设置 / 关于 三页存在大量互相冗余的信息（模块版本、状态、更新信息等）。用户打开 App 停留在主页，其意图应更明确指向"使用功能"，而非"查看工作状态"。因此本次将信息按职责重组：

| 页面 | 职责 | 内容 |
|---|---|---|
| **主页** | 行动入口（预留） | 清空为纯占位页，后续用于实质性业务 UI |
| **设置** | 配置 + 状态诊断 | 顶部：模块状态卡 + Root 检测卡；下方：电源/手势配置 |
| **关于** | 信息 + 归属 | 设备信息 + 模块信息（状态/版本/渠道/提交）+ 更新检测 + GitHub |

---

## 二、主页 → 设置页：状态卡片迁移

### 迁移内容

将主页的 `WorkingStatusCard`（绿/红模块状态卡）与 `RootWarningCard`（Root 检测警告卡）**完整迁移**至设置页 LazyColumn 最顶端（"显示"分组标题之前），采用设置页既有的 `ArtRevealItem` 级联入场动画。

### 代码变更（`ConfigScreen.kt`）

- 顶部新增状态逻辑：
  - `isActivated = isModuleActivated(context)`
  - `hasRootAccess`（`RootHelper.hasRootAccess()`，IO 线程异步检测）
  - `statusTitle` / `showRootWarning` 派生
- 新增两个 LazyColumn item：`WorkingStatusCard(...)`、条件 `RootWarningCard()`
- 文件末尾新增迁移组件：`StatusCardPalette` / `customStatusCardPalette` / `WorkingStatusCard` / `RootWarningCard`

### 代码变更（`HomeScreen.kt`）

- 精简为最小页面壳：`Scaffold` + "背屏" TopAppBar + 空 LazyColumn（预留注释）
- `isModuleActivated` 迁至 `ConfigScreen.kt` 顶层（同包公共函数，About 页仍可调用）
- 移除全部卡片组件、调色板、root 检测逻辑及相关 import

> 说明：设备上显示"未检测到 Root 权限"为原有检测逻辑结果（`su` 退出码），`top.mlyr.subscreencenter` 需在 KernelSU 管理器授权。迁移未改变该行为。

---

## 三、关于页：卡片迁移 + 显示问题适配

### 3.1 迁移

将主页的 `ModuleInfoCard` / `UpdateInfoCard` / `UpdateWarningCard` 迁移至关于页 GitHub 卡上方，并保留更新检测逻辑（OkHttp 拉取 GitHub commit）。

### 3.2 卡片显示问题根因（深入排查）

迁移初期出现"宽度不对、部分标题文字缺失"，通过对 miuix.kmp 库反编译定位：

| 问题 | 根因 |
|---|---|
| **宽度错误** | 原生卡片（设备信息卡 / GitHub 卡）内容为 `BasicComponent`，其内部应用 `fillMaxWidth()` 撑满宽度；迁移卡使用了无 `fillMaxWidth` 的 wrap-content `Column` + 自定义 `InfoLine`，导致 Card 收缩为内容宽度 |
| **标题缺失** | 自定义 `InfoLine` 用 `headline1` 样式 + 默认前景色，在透明纹理卡上与主题色不匹配；原生 `BasicComponent` 用 `onBackground` 标题色 / `onSurfaceVariantSummary` 值色 |

### 3.3 修复方案（对齐原生卡片实现）

- `AboutBlurCard`：Card 增加 `Modifier.fillMaxWidth()`，去掉多余 Column padding
- 行组件全部改用 `BasicComponent`（title/summary + 主题色）
- 水平内边距：`BasicComponentDefaults.InsideMargin`（16dp）start/end，保持与设备信息卡 x=91 对齐
- **顶/底边距**：参考 GitHub 卡配置 —— 包装 Column top/bottom = `8dp`，与行内 `vertical=8dp` 叠加为 16dp（等价于 GitHub 卡默认 `InsideMargin` 16dp）
- **内部行距**：参考设备信息卡 —— 每行 `insideMargin = PaddingValues(vertical = 8.dp)`（行距 16dp，与设备信息卡一致）

### 3.4 卡片合并

- 设备信息卡：移除"模块版本"行（避免与模块信息卡重复）
- 模块信息卡：合并原"模块信息" + "版本更新"两卡为一张，顺序为 状态 / 模块版本 / 发布渠道 / 当前提交 / 最新提交；移除"版本更新"表头
- 更新警告卡（黄色，检测到新版本时显示）保留在模块信息卡之后

---

## 四、关于页字段调整

| 字段 | 变更 | 原因 |
|---|---|---|
| 系统版本 | `16` → `Android 16` | 硬编码 "Android" 前缀 + 动态显示版本号（15/16/17） |
| 模块版本 | `1.0.0-f760440-r42-dev` → `1.0.0 (r42)` | 与主页状态卡"版本"显示一致；`dev`/`f760440` 已由发布渠道/提交行单独展示，无需在版本内重复 |
| 版本代号 | 删除 | 无实际作用 |
| 副屏版本 | 删除 | 无实际作用（`DeviceConfigTools.getSubScreenVersion` 一并移除） |

---

## 五、主页"版本"显示优化（方案 C）

主页状态卡此前显示 `Build 42`——这是 `versionCode = 4 + HEAD 提交数`（自动递增，保证 `adb install -r` 单调升级），纯开发内部编号，对开发者与用户都晦涩。

优化为语义化显示：

```
Build 42          →   版本 1.0.0 (r42)
```

- 展示：`versionName (r buildNumber)`，即 `PROJECT_APP_VERSION_NAME` + `(r${BUILD_NUMBER})`
- 底层 `versionCode` 机制保持不变（升级依赖），仅调整展示层
- 字符串资源 `home_working_version`：`Build %1$d` → `版本 %1$s (r%2$d)`

---

## 六、构建 / 依赖优化（工作树遗留改动，随本版本提交）

以下改动在 v9.1 会话前已存在于工作树，与 UI 重写配套，一并纳入本次提交：

| 文件 | 变更 |
|---|---|
| `app/build.gradle.kts` | debug 构建开启 R8 优化（`optimization { enable = true }`）；移除 `compose-material3` 与 `gson` 依赖（v9 已迁移至 miuix.kmp，均未使用） |
| `gradle/libs.versions.toml` | 移除 `gson` 版本与库声明 |
| `app/src/main/keepRules/rules.keep` | 新增 R8 keep 规则（`SubscreenHook` / `SubScreenService` / `MainActivity`），防止开启 R8 后 LSPosed 入口类被裁剪导致模块失效 |

---

## 七、变更文件清单

```
LSPound Module/app/src/main/java/top/mlyr/subscreen/ui/screen/HomeScreen.kt    精简为主页占位壳；isModuleActivated 迁出
LSPound Module/app/src/main/java/top/mlyr/subscreen/ui/screen/ConfigScreen.kt  状态卡/Root卡迁入 + 状态逻辑 + 卡片组件
LSPound Module/app/src/main/java/top/mlyr/subscreen/ui/screen/AboutScreen.kt   卡片迁移/合并 + BasicComponent 适配 + 字段调整
LSPound Module/app/src/main/java/top/mlyr/subscreen/utils/other/DeviceConfigTools.kt  移除 getSubScreenVersion
LSPound Module/app/src/main/res/values/strings.xml                             home_working_version 格式化 + 删除无用资源
LSPound Module/app/build.gradle.kts                                           debug R8 + 移除 material3/gson
LSPound Module/gradle/libs.versions.toml                                      移除 gson
LSPound Module/app/src/main/keepRules/rules.keep                              R8 keep 规则（LSPosed 入口）
```

---

## 八、构建与部署

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat assembleDebug --no-configuration-cache   # BUILD SUCCESSFUL
adb install -r "LSPound Module\app\build\outputs\apk\debug\app-debug.apk"
adb shell "am force-stop top.mlyr.subscreencenter; am start -n top.mlyr.subscreencenter/top.mlyr.subscreen.MainActivity"
```

## 九、验证

- 设置页顶部：模块状态卡（模块工作正常 / 版本 1.0.0 (r42)）→ Root 警告卡 → "显示"分组
- 关于页：设备信息卡（设备型号 / Android 16 / OS 版本）→ 模块信息卡（状态/模块版本/发布渠道/当前提交/最新提交）→ GitHub 卡，内容 x=91 全宽对齐，行距与设备信息卡一致
- 主页：仅"背屏"标题占位，无内容

---

# v9.2 附加：官方设置"妙想背屏"入口劫持

> 改动量小，不单独开 v9.2 文档，作为 v9.1 的追加章节记录。日期：2026-08-04。
> 核心目标：官方设置首页的"妙想背屏"入口点击后路由至我们 APK 的配置界面。

## 一、探索结论（关键逆向发现）

通过 LSPosed 注入 `com.android.settings` 进程，Hook `MiuiSettings.updateHeaderList(List)` dump 首页全部 Header：

- 妙想背屏 header：`id=2131430616`、`fragment="com.android.settings.subscreen.MiuiSubScreenSettings"`、`titleRes=2132094135`、`title=null`、`intent=null`
- `MiuiSettings` 继承链：`miuix.appcompat.app.AppCompatActivity`（**非 AOSP PreferenceActivity**），因此 `onHeaderClick`/`switchToHeader` 标准路径不适用
- **点击路径追踪**（Hook `Activity.startActivityForResult` + 官方 fragment 生命周期）：点击"妙想背屏"**不打开该 fragment**，而是启动
  ```
  Intent { act=miui.intent.action.rearscreen_setting pkg=com.android.thememanager }
  ```
  即官方入口是深链到 **ThemeManager（主题壁纸）** 的背屏设置页。因此 `header.intent` 字段劫持无效（点击分发按 header.id 走 MIUI 自有注册表，不读 Header 字段）。

## 二、劫持实现（SubscreenHook.java → `installSettingsHomeHijack`）

针对 `com.android.settings` 进程：

1. **点击重定向**：Hook `Activity.startActivityForResult(Intent,int,Bundle)` / `startActivity(Intent)` / `startActivity(Intent,Bundle)` 三个入口，命中 `act=miui.intent.action.rearscreen_setting` 即把 `param.args[0]` 替换为：
   ```
   top.mlyr.subscreencenter/top.mlyr.subscreen.MainActivity  +  open_tab=config
   ```
2. **入口改名**：Hook `MiuiSettings.updateHeaderList(List)`，按 fragment 匹配妙想背屏 header，`title` 字段写入 "背屏设置"、`titleRes` 清零（AOSP 适配器优先取 `title` CharSequence，与 HyperCeiler 注入入口的显示模式一致）。

**MainActivity.kt**：读 `open_tab` intent extra，为 `config` 时初始落在设置 tab。

## 三、官方背屏截屏设置直达入口

逆向 `com.android.thememanager` 的 `ScreenshotAssistantController`（设置项 key=`screenshot`）确认官方背屏截屏设置页属 `com.miui.screenshot`（截图 App）：

```
PersonalizeConstants.jk  = "com.miui.screenshot.ui.activity.RearScreenshotPreferenceActivity"
PersonalizeConstants.mcp = "com.miui.screenshot"
PersonalizeConstants.a9  = "miui.intent.action.SCREENSHOT_REAR_SETTINGS"
```

配置页新增"背屏截屏（官方）"卡片，启动方式选用 **action + setPackage**（比硬编码组件类名更抗 ROM 升级）：
```
Intent("miui.intent.action.SCREENSHOT_REAR_SETTINGS").setPackage("com.miui.screenshot")
```
两条启动路径（显式组件 / action）均已 `adb shell am start` 实机验证有效且效果一致。

## 四、设置页布局调整（ConfigScreen.kt）

- 移除"显示"分组（主题模式/导航栏样式迁出，`config_group_display` 字符串一并删除）
- 新增"其它设置"分组（`config_group_other`），位于"背屏电源"之下，包含：主题模式 / 导航栏样式 / 背屏截屏（官方）
- 背屏电源分组仅剩：自动亮度 / 亮度滑块 / 保持唤醒 / 禁用背屏保护 / ToSleep WakeUp
- "官方妙想背屏设置"卡片已移除（原保留目的仅剩背屏截屏配置，现已有更直接的截屏入口）

## 五、变更文件清单

```
LSPound Module/app/src/main/java/top/mlyr/subscreen/SubscreenHook.java    settings 进程劫持：startActivity* 重定向 + updateHeaderList 改名
LSPound Module/app/src/main/java/top/mlyr/subscreen/MainActivity.kt      open_tab extra 支持（初始 tab = config）
LSPound Module/app/src/main/java/top/mlyr/subscreen/ui/screen/ConfigScreen.kt  截屏入口卡 + 布局重组（删显示组/增其它设置组）
LSPound Module/app/src/main/res/values/strings.xml                       新增 config_group_other / 截屏入口字符串，删除 config_group_display
LSPound Module/app/src/main/res/values/arrays.xml                        xposed_scope 增加 com.android.settings
```

## 六、构建与部署

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug --no-configuration-cache
```

- `SubscreenHook.java` 变更（新增 settings scope 进程注入）需**完全重启手机**
- 纯 App 层变更（MainActivity/ConfigScreen）：`am force-stop` + `am start` 即可

## 七、验证

- 设置首页入口显示"背屏设置"（改名生效）
- 点击该入口 → 跳转我们 APK 配置页（劫持生效）
- 我们配置页 → "背屏截屏（官方）" → 打开截图 App 背屏截屏设置页
- 日志 `[v92]`：`hooked Activity.startActivity*` ×3、`RENAMED 妙想背屏 -> 背屏设置`、`REDIRECTED ...` 各一次

## 八、参考

- HyperCeiler 的 settings 首页注入范式：`SystemSettingsB`（minSdk 36）/ `HyperCeilerSettings`（Hook `MiuiSettings.updateHeaderList` 注入自绘 header）——本项目劫持方式更简单，无需模块资源注入
- 背屏亮度/设置相关逆向情报源：`thememanager_app_jadx_Brightness_control.md`（`PersonalizeConstants` 另有 `miui.intent.action.rearscreen_aod_setting`、`miui.intent.action.rearscreen_new_list` 等可复用深链）
