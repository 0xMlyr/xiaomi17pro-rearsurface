# RearSurface 命名统一重构报告 + 后续命名规范声明

> 日期：2026-08-05
> 版本：v1.0.0（发布前统一）
> 设备：Xiaomi 17 Pro (ffe270c8)，Android 16 / HyperOS 3.0.315.0
> 状态：代码层全部完成；APK 已安装；LSPosed 重启用 + 完全重启待操作
> 本文档同时声明**项目后续命名规范**（见第四节），为项目唯一权威命名标准。

---

## 一、背景：多版本积累的命名混乱

项目从 v1 迭代至今，六个维度各自为政，共积累五组名称：

| 名称 | 曾承担的角色 | 当前状态 |
|---|---|---|
| `com.example.helloapp` | v1 namespace/applicationId/源码包 | 死亡（仅剩历史文档） |
| `HelloApp` | v1 工程名 / 项目目录 | 死亡（v2 改 `SubScreen`） |
| `top.mlyr.subscreen` | v2+ 源码包 + 广播 Action 前缀 | 统一前在用 |
| `SubDashboard` | 产品品牌（通知/主题/prefs/文档） | 统一前在用 |
| `SubScreenDashboard` | 记忆混叠名（仓库名 `xiaomi17pro-subscreen-dashboard` 相近） | 从未在代码出现 |
| `top.mlyr.subscreencenter` | v4+ applicationId / namespace（刻意模仿官方 `com.xiaomi.subscreencenter`） | 统一前在用 |

同一实体在不同层叫不同名字：Launcher 显示"背屏"、通知叫"SubDashboard"、工程叫"SubScreen"、包叫"subscreencenter"、源码包叫"subscreen"——心智税极高。恰逢 v1.0.0 发布前，决定一次性彻底统一。

---

## 二、统一决策（本轮定稿）

| 决策项 | 结论 |
|---|---|
| 产品名 / 应用名 | **RearSurface** |
| applicationId / namespace | **top.mlyr.rearsurface**（发布后不可变） |
| 源码包 | **top.mlyr.rearsurface** |
| Settings.Secure 键 | **rearsurface_*** |
| 广播 Action 前缀 | **top.mlyr.rearsurface.*** |
| 图标 | 新设计 icon.jpg（简单替换 legacy 位图） |
| GitHub 仓库 slug | **不改**（`xiaomi17pro-subscreen-dashboard`） |
| 项目目录 | **RearSurface**（原 `LSPound Module`，LSPound 系 LSPosed 拼错且目录带空格） |
| 历史文档 `read_for_agnet/` | 只写记录，不改写 |

---

## 三、实施详情

### 3.1 构建身份（Phase 1）

- `app/build.gradle.kts`：`namespace` / `applicationId` → `top.mlyr.rearsurface`；`VERSION_CODENAME "SubScreen"` → `"RearSurface"`
- 连锁更新 7 处生成类导入：`top.mlyr.rearsurface.R` / `.BuildConfig`
  （AppProperties、Charging、Launch、AboutScreen、ConfigScreen、Theme、OSVersionTools）

### 3.2 源码包改名（Phase 2）

- `git mv java/top/mlyr/subscreen java/top/mlyr/rearsurface`（保留 git 历史）
- 全库替换 `top.mlyr.subscreencenter` → `top.mlyr.rearsurface`，再 `top.mlyr.subscreen` → `top.mlyr.rearsurface`（顺序保证 `subscreencenter` 不误伤）
- **共 163 处 / 48 文件**，覆盖：44 个源码文件 package 声明与 import、`AndroidManifest.xml` 组件全限定名、`xposed_init` 双入口、`rules.keep` 4 条 keep 规则、`TARGET_PKG`、keeper/settings 重定向的 `setClassName` 字符串
- 关键一致性：`SystemServiceHook.TARGET_PKG == applicationId == top.mlyr.rearsurface`（驱动窗口白名单 / procstate / Greeze uid / Binder 保活，一处错全链断）

### 3.3 跨进程广播 Action（Phase 3）

约 30 处 `top.mlyr.subscreen.*` → `top.mlyr.rearsurface.*`，同一次全量替换保证 hook（system_server）与 App 进程两端字符串一致：
- `SystemServiceHook`：11 个 receiver 注册 action + 4 个发送端
- `SubScreenService`：5 个 receiver filter + 发送端
- `RearDisplayStateMachine`：WAKE / SLEEP / STATE_SYNC / POWER_SLEEP_CONSUMED
- `ConfigScreen`：COVER_BLOCK / AUTO_BRIGHTNESS / GET_BRIGHTNESS / BRIGHTNESS / EVENT_USER_DOUBLE_CLICK / GESTURE_CONFIG

### 3.4 Settings.Secure 运行键（Phase 4）

5 个全局键改 `rearsurface_*`（11 处，hook 写 / App 读双向同步）：

| 旧 | 新 |
|---|---|
| `subscreen_module_active` | `rearsurface_module_active` |
| `subscreen_hook_status_system` | `rearsurface_hook_status_system` |
| `subscreen_hook_status_settings` | `rearsurface_hook_status_settings` |
| `subscreen_power_sleep` | `rearsurface_power_sleep` |
| `subscreen_cover_block` | `rearsurface_cover_block` |

> 官方系统键 `sub_display_*`、`rear_*` 一律不动。

### 3.5 品牌统一（Phase 5）

- `strings.xml`：`app_name` 背屏 → RearSurface；`app_name_full` 同步
- Manifest `xposeddescription` → `RearSurface - Xiaomi 17 Pro 副屏控制模块`
- 主题 `Theme.SubDashboard` → `Theme.RearSurface`（themes.xml + values-night）
- `SubScreenService`：`CHANNEL_ID`/`PREFS_NAME` `subdashboard` → `rearsurface`；渠道名/通知标题 SubDashboard → RearSurface
- `PrefsManager.PREFS_NAME` → `rearsurface`
- `DashboardPage` 水印 + `HandlerThread` 名 → RearSurface
- `HomeScreen` 顶栏、`Launch` Rive run 文本 → RearSurface
- `rootProject.name` / `.idea/.name` → RearSurface

### 3.6 图标（Phase 6）

- 新设计 `icon.jpg`（3000×3000）预缩放到 1080×1080 → 覆盖 `res/drawable/ic_launcher.jpg`（manifest 原指向 `@drawable/ic_launcher`，roundIcon 同源，零改动接入）
- 删除 10 个**从未被 manifest 引用却打进 APK** 的 `mipmap-*/ic_launcher*.webp` 遗留 + 5 个空目录
- 清理 `.idea/workspace.xml` 中 `com.example.helloapp` 残留条目

### 3.7 编码卫生（Phase 7，顺带解决的历史债务）

- 全库唯一非 UTF-8 文件 `ConfigScreen.kt` 实为**双重乱码**（GBK 编码的 `锟斤拷`，即 U+FFFD 被当 GBK 二次解码的产物）——原始中文注释在入库前已不可恢复
- 处置：GBK→UTF-8 转码；4 处损坏注释按上下文重建为可读中文；2 处"注释+代码粘连"行剥离恢复代码（`Row(` / `Column(...)` 独立成行）
- 修复后全库源码 0 乱码标记，构建通过

### 3.8 工程层与目录（Phase 8）

- 根 `README.md`：标题、包名、部署命令、项目结构路径更新（v1 历史记载保留）
- `git mv "LSPound Module" "RearSurface"`（文件夹含空格 + LSPound 系 LSPosed 拼错，一并消除）

---

## 四、后续命名规范（项目唯一权威标准）

以下为**永久生效**的项目命名标准，任何后续提交不得再引入旧名。

### 4.1 身份命名表

| 维度 | 标准值 |
|---|---|
| 产品名 / 应用显示名 | `RearSurface` |
| applicationId / Gradle namespace | `top.mlyr.rearsurface`（**发布后不可变**） |
| 源码包根 | `top.mlyr.rearsurface` |
| 广播 Action 前缀 | `top.mlyr.rearsurface.` |
| Settings.Secure 键前缀 | `rearsurface_` |
| SharedPreferences 名 | `rearsurface` |
| 通知 channel id / 显示名 | `rearsurface` / `RearSurface` |
| 主题名 | `Theme.RearSurface` |
| Gradle 工程名（rootProject.name） | `RearSurface` |
| 项目目录 | `RearSurface/` |
| 版本代号（VERSION_CODENAME） | `RearSurface` |
| 版本号 | versionName `1.0.0`；versionCode `4 + git commit 数`（单调递增） |
| 图标 | `res/drawable/ic_launcher.jpg`（`@drawable/ic_launcher`） |
| GitHub 仓库 | `0xMlyr/xiaomi17pro-subscreen-dashboard`（不改） |

### 4.2 禁止引入的旧名

以下名称仅可出现在历史文档（`read_for_agnet/`、README 版本演进章节），**禁止**出现在代码、资源、构建脚本、配置文件、广播字符串、Settings 键、包名、目录名中：

```
HelloApp / com.example.helloapp
SubDashboard / SubScreenDashboard
top.mlyr.subscreen / top.mlyr.subscreencenter
subscreen_*（Settings 键 / prefs）
LSPound（目录与任何标识）
```

> 官方系统应用 `com.xiaomi.subscreencenter` 是被逆向/引用的对象，其包名属系统身份，不受本规范约束。

### 4.3 跨进程一致性红线

hook（system_server）与 App 进程共享以下字符串契约，任何改动必须**同一次提交内两端同步**，否则模块静默失效：

1. 广播 Action（`top.mlyr.rearsurface.*`）
2. `SystemServiceHook.TARGET_PKG`（必须 == applicationId）
3. Settings.Secure 键（hook 写 / App 读）
4. 组件全限定名（`top.mlyr.rearsurface.MainActivity` / `.SubScreenService`）

### 4.4 部署规范

applicationId 已变，升级路径为全新应用：

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
# 构建
.\gradlew.bat assembleDebug --no-configuration-cache   # workdir = RearSurface
# 安装（旧包已卸载则跳过第一句）
adb uninstall top.mlyr.subscreencenter
adb install -r "RearSurface\app\build\outputs\apk\debug\app-debug.apk"
# LSPosed 作用域不变：android + com.android.settings
# Hook 代码变更后必须 完全重启手机
adb reboot
# 激活验证
adb shell settings get secure rearsurface_module_active   # 期望 1
```

---

## 五、验证结果

| 项 | 结果 |
|---|---|
| `assembleDebug`（旧路径） | BUILD SUCCESSFUL |
| 源码目录 `git mv` 后重构建（新路径 RearSurface） | BUILD SUCCESSFUL in 49s |
| 全库旧名残留扫描（排除历史文档/build/.idea） | **0 处** |
| `TARGET_PKG` vs `applicationId` | 一致：`top.mlyr.rearsurface` |
| 乱码残留（锟斤拷 / U+FFFD / 粘连注释） | **0** |
| adb 卸载旧包 `top.mlyr.subscreencenter` | Success |
| adb 安装新包 | Success |
| 设备包信息 | `top.mlyr.rearsurface` v1.0.0 (versionCode 51)，targetSdk 36 |
| APK | `RearSurface\app\build\outputs\apk\debug\app-debug.apk`（18.3MB） |

## 六、遗留事项

1. **待操作**：LSPosed Manager 重新启用模块（作用域 android + com.android.settings）→ **完全重启手机**
2. 重启后验证：双击背屏 → 点阵时钟；充电 → Rive 动画；手势开关 → 滑动映射；`dumpsys greezer` 无该 uid；keeper 拉起
3. 历史文档中 `top.mlyr.subscreencenter` 等旧名仅作演进记录，不再与代码对应

---

*本文档由 v1.0.0 发布前命名统一重构会话整理。核心产出：六维命名归一到 `RearSurface` / `top.mlyr.rearsurface.`，编码债务清零，构建/安装验证通过，后续命名规范立档为唯一权威标准。*
