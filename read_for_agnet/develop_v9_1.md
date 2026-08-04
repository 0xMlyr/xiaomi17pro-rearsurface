# SubDashboard v9.1 — UI 信息架构重构（状态/信息迁移 + 卡片适配修复）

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
