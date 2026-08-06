# SubDashboard v5 — 背屏多页面架构升级

> **⚠️ 状态标记（2026-08-06）**：本文 Page/PageManager/HostPresentation 三层抽象为当前架构基础；切换顺序（onDetach→removeAllViews→addView→onAttach）仍为强制契约。包名/广播为更名前旧命名。

## 概述

v5 的核心变更不是新增功能，而是**为背屏内容建立了一个可扩展的多页面框架**。在此之前，背屏只有一个硬编码的 `DashboardPresentation`——仪表盘 UI、数据采集、窗口管理全部耦合在一个 Java 类里。v5 将框架层和页面实现层彻底分离，使得添加新页面（标定画布、充电动画、WebView 等）成为增加一个独立文件的事。

## 架构

```
┌─ LSPosed 模块 (未变) ──────────────────────────┐
│ SubscreenHook → system_server                   │
│   ├─ addWindowBegin / hasPermission (窗口准入)   │
│   ├─ WAKE / SLEEP / BRIGHTNESS / AUTO_BRIGHTNESS│
│   └─ GET_BRIGHTNESS → 查询后广播回传            │
├─────────────────────────────────────────────────┤
│ xposed_init: SubscreenHook only                 │
│ xposed_scope: android only                      │
└─────────────────────────────────────────────────┘

┌─ 独立 APK (top.mlyr.subscreencenter) ──────────┐
│ ┌─ presentation/ (通用框架)                     │
│ │   ├─ Page.kt                                  │
│ │   ├─ PageManager.kt                           │
│ │   └─ HostPresentation.kt                      │
│ ├─ servicepage/ (页面实现, 可无限扩展)           │
│ │   ├─ DashboardPage.kt                         │
│ │   └─ ScreenViewDebug.java                     │
│ ├─ SubScreenService.java                        │
│ └─ MainActivity.kt (Jetpack Compose)            │
│     ├─ ToSleep / WakeUp 按钮                    │
│     ├─ Keep Awake 开关                          │
│     ├─ Brightness Slider 0~1                    │
│     ├─ Auto Brightness 开关                     │
│     └─ Cycle Page 按钮                           │
└─────────────────────────────────────────────────┘
```

## 多页面框架

### 问题

v4 的 `DashboardPresentation` 是一个单体类，同时承担三件事：
1. Presentation 窗口管理（create、dismiss、FLAG_KEEP_SCREEN_ON）
2. 窗口几何布局（70% 宽度、右对齐、避开左侧挖孔区）
3. 仪表盘业务逻辑（数据采集、DisplayListener、刷新循环）

任何新的背屏内容页面都需要复制或修改这个类——不可持续。

### 方案

引入三层抽象：

```
Page (抽象基类)
  ├─ createView()  → 返回任意 View (Canvas/ViewGroup/WebView/...)
  ├─ onAttach()    → 启动生命周期 (线程/传感器/绘制循环)
  └─ onDetach()    → 释放所有资源

PageManager (注册表 + 调度器)
  ├─ register(Page)              → 注册页面
  └─ switchTo(id, display, on)   → 切换, 顺序强制:
       旧页 onDetach()
       → removeAllViews()
       → 新页 createView() + addView()
       → 新页 onAttach()

HostPresentation (唯一 Presentation 窗口)
  └─ 持有 PageManager, 代理 DisplayListener, 管理窗口属性
```

### 关键设计决策

**1. 切换顺序不可违反**

`PageManager.switchTo()` 的执行顺序是**强制且不可配置的**：

```
onDetach(旧) → removeAllViews → addView(新) → onAttach(新)
```

原因是资源抢占风险。以摄像头为例：如果新页面先 `createView()` 打开了 Camera，旧页面的 `onDetach()` 还没执行、还没释放旧的 Camera 引用，系统可能出现两个 Camera 同时打开的情况。先释放旧资源、再申请新资源，是唯一安全的顺序。

**2. onDetach 的语义是"显式释放"**

`removeAllViews()` 只把 View 从树上去掉，不会自动关掉后台线程、注销传感器、停止 Choreographer 回调。页面必须自己在 `onDetach()` 里做这些事。以下是一个完整释放的例子（`DashboardPage`）：

```kotlin
override fun onDetach() {
    refreshing = false          // 停止业务标志
    mainHandler?.removeCallbacksAndMessages(null)  // 清空主线程回调
    dm?.unregisterDisplayListener(listener)        // 注销显示器监听
    workerThread?.quitSafely()                     // 停止后台线程
    workerThread = null
    workerHandler = null
    // 将 View 引用置 null，防止 GC 延迟
    timeView = null; cpuView = null; // ...
}
```

**3. 窗口属性从框架层剥离**

v4 的 `HostPresentation` 硬编码了 `gravity=RIGHT` + `width=70%`。v5 中窗口改为全屏 `MATCH_PARENT × MATCH_PARENT`，原因是：
- 70% 宽度是仪表盘特化的需求，不应由框架强加
- 标定页面需要全屏才能看到完整的 cutout 和圆角
- 不同页面有不同的异形区避让需求

异形区适配现在是各页面的责任。`DashboardPage` 通过 `display.cutout.safeInsetLeft` 自行添加左侧 padding：

```kotlin
val cutoutLeft = display.cutout?.safeInsetLeft ?: 0
root.setPadding(pad + cutoutLeft, pad, pad, pad)
```

**4. 页面技术栈自由**

`Page` 接口只约束契约（createView/onAttach/onDetach），不约束实现方式。当前 `servicepage/` 下已有混编：

| 文件 | 语言 | 渲染方式 |
|---|---|---|
| `DashboardPage.kt` | Kotlin | `ViewGroup` + `TextView` + `HandlerThread` |
| `ScreenViewDebug.java` | Java | `Canvas` + `GradientDrawable` + `Paint` |

未来可以加入 `WebView` 页面（`onAttach` → `loadUrl` + `onResume`，`onDetach` → `onPause` + `destroy`）或 `Choreographer.FrameCallback` 驱动的动画页面，无需触碰框架代码。

## 包组织

```text
top.mlyr.subscreen/                    ← APK 源码包 (与 applicationId 不同)
├── presentation/                      ← 通用框架 (零业务依赖, 可独立复用)
│   ├── Page.kt                        ← 页面抽象
│   ├── PageManager.kt                 ← 注册 + 顺序切换
│   └── HostPresentation.kt           ← 唯一 Presentation 窗口
├── servicepage/                       ← 页面实现 (按需添加)
│   ├── DashboardPage.kt              ← 仪表盘
│   └── ScreenViewDebug.java          ← 标定画布
├── SubScreenService.java             ← 前台 Service, 框架调度
├── SubscreenHook.java                ← LSPosed 模块 (system_server)
└── MainActivity.kt                   ← Compose 控制面板
```

`presentation/` 下的三个类不依赖任何 Xiaomi 17 Pro 特化逻辑。`Page` 是纯接口，`PageManager` 是纯调度器，`HostPresentation` 的唯一特化是 `DisplayListener` 的 `displayId == 1` 过滤——这个可以参数化。

## 功能性变更

### UI: Jetpack Compose 重写

`MainActivity` 从 `AppCompatActivity` + 程序化 View 改为 `ComponentActivity` + `Material3 Compose`。暗色模式通过 `isSystemInDarkTheme()` 自动切换 `darkColorScheme()` / `lightColorScheme()`。

依赖变更：
- 移除 `appcompat` + `material` (View 组件库)
- 新增 Compose BOM `2024.12.01` + `activity-compose` + Material3
- Kotlin 由 AGP 9.3.1 内置捆绑，仅额外添加 `kotlin-compose` 编译器插件

### 亮度查询机制

新增 `GET_BRIGHTNESS` 广播 → `SubscreenHook` 通过 `transact(16777202)` 读取 Binder 返回的 4 float 数组 → `CURRENT_BRIGHTNESS` 广播回传 APK。自动亮度关闭时触发查询，Slider 显示当前实际亮度值而非上次手动设置的残留值。

### ThemeManager Hook 移除

`ThemeManagerHook.java` 现已删除。该 hook 的功能为纯诊断（日志输出），真正的亮度控制始终通过 `SubscreenHook` 的 Binder 直连完成。移除后 `xposed_scope` 仅剩 `android`，LSPosed 不再注入 ThemeManager 进程。

### BootReceiver 移除

`BootReceiver.java`、`RECEIVE_BOOT_COMPLETED` 权限以及 AndroidManifest 中的 `<receiver>` 声明均已移除。开机自启将在后续独立分支解决（预期方案：`SubscreenHook` 的 `BroadcastReceiver` 在 system_server 上下文中监听 `BOOT_COMPLETED`，不受应用层 stopped state 限制）。

## 背屏控制能力（汇总）

| 权力 | 实现 | 层级 |
|---|---|---|
| **唤醒** | `PMS$BinderService.wakeUpWithDisplayId(1)` | PMS 顶层 |
| **息屏** | `PMS$BinderService.goToSleepWithDisplayId(1)` | PMS 顶层 |
| **防息屏** | `FLAG_KEEP_SCREEN_ON` | Window 层 |
| **亮度调节** | `ServiceManager.getService("display")` → `transact(16777200)` | DisplayManager Binder |
| **亮度查询** | `transact(16777202)` 返回 4 float, [3]=current | DisplayManager Binder |
| **自动亮度开关** | `Settings.Secure.sub_display_screen_brightness_mode` + `transact(16777214)` | Settings + Binder |
| **页面管理** | `PageManager.switchTo()` 顺序调度 | 框架层 |
| **页面切换** | `top.mlyr.subscreen.CYCLE_PAGE` → `SubScreenService.cyclePage()` | Service 层 |

## 技术要点与注意事项

### 1. 永远不要在 onAttach 之前操作 View

View 在 `createView()` 返回后、`addView()` 执行前尚未 attach 到 Window，此时 `view.getDisplay()` 返回 null。任何依赖于 Display 的操作（如注册 DisplayListener）必须在 `onAttach()` 中执行——此时 View 已通过 `addView()` 挂载到了容器中，`display` 对象可用。

### 2. Canvas 页面的绘制循环生命周期

标定页面（`ScreenViewDebug`）是静态绘制，`createView` 中一次性完成所有 `onDraw`，没有持续循环。但如果未来添加基于 `Choreographer.FrameCallback` 的动画页面，启动和停止必须分别绑在 `onAttach` 和 `onDetach` 上。页面被切走后仍在后台空转的 `FrameCallback` 会白白消耗 GPU 资源。

### 3. `SubScreenService.cyclePage()` 是静态方法

`cyclePage()` 被声明为 `public static`，原因是它需要从 `onStartCommand` 调用时读取 `presentation` 引用（也是静态字段）。这限制了一次只能有一个 `HostPresentation` 实例——在当前的单背屏场景下是合理约束。

### 4. 页面 ID 管理

`PAGE_IDS` 数组定义了循环顺序。新增页面时需要在 `createPresentation()` 中 `register()`，并将 ID 加入数组。当前数组为 `{"dashboard", "debug"}`。

### 5. Kotlin/Java 混编的注意事项

`ScreenViewDebug.java` 调用 `top.mlyr.subscreen.presentation.Page`（Kotlin 类）。Kotlin 的 `open fun onDetach()` 在 Java 中为 `public void onDetach()`，重写时注意加 `@Override`。Kotlin 属性的 `private set` 在 Java 中不可见——这是之前 `HostPresentation.pageManager` 访问权限问题的根因，已通过 `setupAndShow()` 封装方法解决。

## 构建

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug
# App 层变更无需重启 (除非 SubscreenHook.java 被修改)
# 需要重启时: adb reboot
```

## 已知问题

### PMS 实例捕获依赖用户行为 (非致命)

**现状**：`SubscreenHook` 通过 Hook `PMS.handleDualScreenCoverEvent` 的首次触发来捕获 PMS 单例。该方法在背屏唤醒/息屏/超时事件中由 `wakePowerGroupLocked` / `sleepPowerGroupLocked` 调用，首次触发通常在用户双击背屏或合盖操作时。

**风险**：从 `handleLoadPackage("android")` 执行完毕到 `handleDualScreenCoverEvent` 首次触发之间存在时间窗口，此期间 `cachedPms == null`，电源控制（WAKE/SLEEP 广播）和亮度控制（BRIGHTNESS/GET_BRIGHTNESS 广播）均失效。该窗口在正常使用中很短（用户很快会触发事件），但在以下场景可能长期存在：
- 设计用于纯被动监控、不主动交互的用例
- 开机后长时间未触发任何背屏事件

**尝试过的替代方案**：
1. `ServiceManager.getService("power")` → `this$0` 反射 — `handleLoadPackage` 阶段 `getService("power")` 返回 null（PMS 尚未注册到 ServiceManager），不可行。
2. Hook `PMS.systemRunning()` 兜底 — Xiaomi 的 PMS 不存在该方法（`NoSuchMethodError`），不可行。
3. 构造函数 Hook — `XposedHelpers.findAndHookConstructor` / `XposedBridge.hookAllConstructors` 不在 compileOnly stubs jar 中，编译期不可行。

**当前状态**：维持原始方案，接受短暂失效窗口。实际使用中不影响体验。
```
# App 层变更无需重启 (除非 SubscreenHook.java 被修改)
# 需要重启时: adb reboot
```
