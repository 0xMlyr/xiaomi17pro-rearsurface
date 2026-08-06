# RearSurface — Xiaomi 17 Pro 背屏控制模块

> **⚠️ 状态标记（2026-08-06）**：本文部分内容已过期，与当前代码不一致，权威参考为 `docs/ref/REFERENCE.md`。
> 已知过期点：① 状态机现为 **7 态**（含 `GESTURE_MODE` / `OVERLAY_ON_GESTURE` / `BUSINESS_SERVICE`），非文中的 4 态；② 背屏手势服务已于 v8.4 实现，非"构想阶段"；③ 控制面板的"背屏唤醒/息屏按钮"已于 v10.2 移除（保留带参 `requestServiceOn(page)`）；④ "进程保活开关"已于 v9 移除（保活默认全开）；⑤ 已新增 v10 二维码镜像功能，`QRCodePage`/`LaunchPage` 未列入文末结构图。

基于 LSPosed 的 Xiaomi 17 Pro 背屏完全控制系统。绕过系统权限壁垒，将背屏从官方封闭生态中解放为可自由编程的副显示屏。

---

## 设备与环境

| 项目 | 值 |
|---|---|
| 设备 | Xiaomi 25098PN5AC (Xiaomi 17 Pro) |
| 系统 | Android 16 (SDK 36) / HyperOS 3.0.315.0 |
| Root | KernelSU |
| 框架 | LSPosed (minVersion 93) |
| 主屏 | 1220 × 2656, 520 dpi |
| 背屏 | 904 × 572, 450 dpi, Display #1 |
| 构建 | AGP 9.3.1, Gradle 9.5.0, JDK 21 |

---

## 功能

### 背屏全权控制

| 能力 | 实现 |
|---|---|
| 唤醒 / 息屏 | Hook PMS BinderService，独立控制背屏 PowerGroup，不影响主屏 |
| 亮度调节 | 直连 DisplayManager Binder（transact 16777200），0.0~1.0 |
| 亮度查询 | transact 16777202 实时回读当前亮度值 |
| 自动亮度开关 | Settings.Secure + transact 16777214 重置短模型 |
| 防超时息屏 | FLAG_KEEP_SCREEN_ON（Window 层） |
| 双击拦截 | Hook goToSleepWithDisplayId / wakeUpWithDisplayId (reason=6)，阻断系统双击 |
| 禁用背屏保护 | Hook DualScreenCoverManager.showCoverView，阻止主屏全屏时锁定背屏 |
| 进程保活 | Binder.linkToDeath 内核级回调，App 崩溃后被秒级拉起 |

### 背屏内容

| 页面 | 功能 |
|---|---|
| DesktopPage（默认）| Jetpack Compose Canvas 点阵时钟，HH:mm，白 + 橙双色 |
| DashboardPage | 系统监控：CPU 负载、温度、RAM/Swap、公网 IP，实时刷新 |
| Charging（Overlay）| Rive 充电动画，插电时 4 秒自动显示；电量百分比 / 充电状态文字仅在 Overlay `createView` 时注入一次，不实时刷新（既定设计） |

### 主屏控制面板 (Compose UI)

- 背屏唤醒 / 息屏按钮
- 亮度滑块（0.0 ~ 1.0，默认 0.5）
- 自动亮度开关（默认开启）
- Keep Awake 开关（防止超时自动息屏）
- 禁用背屏保护开关（默认开启）
- 进程保护开关（默认关闭）

---

## 架构

```
┌─ LSPosed 模块 (SystemServiceHook) — 注入 system_server ────┐
│  权限绕过：addWindowBegin / hasPermission                    │
│  电源控制：wakeUpWithDisplayId / goToSleepWithDisplayId     │
│  亮度控制：原始 Binder transact 直连 DisplayManager          │
│  双击拦截：goToSleep (reason=6) 阻断 + relay UserDoubleClick│
│  进程保活：Binder.linkToDeath → startApp                    │
│  广播延迟优化：FLAG_RECEIVER_FOREGROUND (505ms → 5ms)       │
│  procState 防杀：ProcessStateRecord Hook                    │
│  ProcessPolicy 白名单                                       │
│  逐 hook 独立重试 + 状态上报（HookUtil/HookStatus）           │
└─────────────────────────────────────────────────────────────┘

┌─ LSPosed 模块 (SettingsHook) — 注入 com.android.settings ──┐
│  妙想背屏入口改名 + 深链重定向到本模块配置页                  │
└─────────────────────────────────────────────────────────────┘

┌─ App 进程 (SubScreenService + MainActivity) ───────────────┐
│  SubscreendisplayStateMachine (4 状态事件驱动)              │
│  HostPresentation (双层页面框架 + LifecycleOwner)            │
│    ├── appLayer (ServicePage: 独占全屏)                     │
│    └── overlayLayer (OverlayPage: 叠加通知)                 │
│  MainActivity (Jetpack Compose Material3 控制面板)          │
└─────────────────────────────────────────────────────────────┘
```

### 状态机

```
OFF                 — 双熄静默
OVERLAY_ONLY        — 仅叠加通知（如充电动画）
SERVICE_ONLY        — 服务页全屏（如点阵时钟）
OVERLAY_ON_SERVICE  — 服务页 + 叠加通知

事件：UserDoubleClick / OverlayRequest / OverlayFinished / ServiceTimeout
```

---

## 版本演进与技术细节

### v1: 突破权限壁垒 (HelloApp)

背屏持有者 `com.xiaomi.subscreencenter` 注册为 `SECONDARY_HOME`，任何第三方 App 使用 Presentation API 在 Display #1 创建 TYPE_PRESENTATION (2037) 窗口时，Xiaomi 的 `WindowManagerServiceStub` 返回 -8 (`ADD_PERMISSION_DENIED`)，Client 端收到 `BadTokenException`。

**突破手段**：通过 LSPosed Hook system_server 中的 WindowManagerServiceStub 实现类（由 `@MiuiStubHead` 从外部 jar 动态加载），强制 `addWindowBegin()` 返回 false、`hasPermission()` 返回 true，使 WMS 返回 `ADD_OKAY`。

代价：Presentation 窗口须绑定 App 进程——App 被杀即消失。

### v2: 寄生架构

放弃独立 App 进程，将 Presentation 寄生在 `com.miui.home`（`android:persistent="true"` 系统进程）。桌面进程永不销毁，Presentation 借用其 ViewRootImpl 渲染管线，零额外守护开销。

**额外发现**：当 Display #1 上无任何窗口附着时，Xiaomi 的触控驱动/电源 HAL 关闭该 Display 的触控硬件——这是双击无反应的根因。寄生注入后 Presentation 窗口稳定附着，触控始终有效。

### v3: 背屏电源控制

通过调用栈回溯定位到 PMS 的 `BinderService` 中两个 Xiaomi 独有方法：`wakeUpWithDisplayId(displayId=1)` 和 `goToSleepWithDisplayId(displayId=1)`。反射获取 PMS 私有内部类实例，在 system_server 上下文（UID 1000）中直接调用。首次实现了仅操作背屏而不影响主屏的电源控制。

同时引入了基础仪表盘：时间、CPU 负载、RAM/Swap、温度、公网 IP 的实时刷新。

### v4: 架构分离 + 亮度控制

LSPosed 模块专职权限绕过与电源控制，独立 APK 承载全部业务逻辑。逆向 ThemeManager (`com.android.thememanager`) 的 `BrightnessController` 反编译代码，完整还原了官方背屏亮度控制的 Binder IPC 通道：

- 非标准接口令牌：`"android.view.android.hardware.display.IDisplayManager"`
- 事务码 16777200（SET）、16777201（SET_TRACKING）、16777202（GET）、16777214（RESET_AUTO）
- 值域 0.0~1.0 归一化浮点数，PWM 占空比映射由 DisplayManagerService 服务端处理

### v5: 多页面框架

将单体 DashboardPresentation 拆分为三层抽象：`Page`（createView/onAttach/onDetach 生命周期）、`PageManager`（注册表 + 顺序调度）、`HostPresentation`（唯一 Presentation 窗口）。技术栈自由——Compose 页面和 Canvas 页面可共存于同一框架。切换顺序强制 onDetach(旧) → removeAllViews → addView(新) → onAttach(新)，防止资源抢占。

MainActivity 从 AppCompatActivity 迁移至 Jetpack Compose Material3。

### v6: 双层页面 + Binder 保活

ServicePage 和 OverlayPage 分离：`appLayer`（全屏应用页）和 `overlayLayer`（叠加通知页）两层 FrameLayout 堆叠。ServicePage 独占替换，OverlayPage 可多个共存（LinkedHashMap 管理，卡片/动画形式叠加）。

引入 Binder.linkToDeath 保活：APK 进程死亡时内核通知 system_server → binderDied() → startService 秒级拉起。不受 Android 应用层调度策略影响——Binder 驱动在 Linux 内核级执行死亡通知。

DesktopPage 实现 Compose Canvas 点阵时钟：5×9 像素矩阵，Dp 直接计算无二次转换。

### v7: 事件驱动状态机

抹掉散落在三处（Hook、HostPresentation、SubScreenService）的四个布尔字段（`overlayActive`、`overlayStandaloneMode` 等），引入 `RearDisplayStateMachine` 作为唯一裁决中心。

- 四种逻辑状态，所有 IPC 和系统回调统一转换为 Event
- Hook 侧不再持有业务状态——`goToSleepWithDisplayId`/`wakeUpWithDisplayId(reason=6)` 被拦截后 relay UserDoubleClick 给状态机
- 页面不可调用 screenOn/screenOff，只能向状态机请求

### v7.1: 系统熄屏事件感知

Hook 拦截仅覆盖双击（reason=6），系统超时和电源键导致的背屏熄不经 BinderService，Hook 无法感知。引入 `HostPresentation.displayListener` + `pendingScreenOff` 意图 flag：状态机的 `screenOff()` 标记自身意图，displayListener 回调时区分"我们自己发起的 sleep"和"系统发起的 sleep"——后者强制过渡到 OFF 状态并通过 STATE_SYNC 同步 Hook 缓存。

### v8 (进行中): 背屏手势服务

构想阶段。灵感来自魅族手机背侧指纹传感器的滑动映射功能。利用 `MiuiSubscreenDoubleTapGesture.onPointerEvent` 的完整 MotionEvent 数据，在 system_server 内通过 `InputManager.injectInputEvent()` 构造 AXIS_VSCROLL 滚轮事件直接注入主屏——零 Binder 往返的触控映射。此处需区分"双熄静默"、"ServicePage 服务"、"背屏手势服务"三种工作模式，且需要绕过 AOSP 对 system_server 自身注入的保护（PID 检查）。

---

## 构建与部署

```powershell
$env:JAVA_HOME = "C:\Users\Ramitd\jdk-21"
.\gradlew.bat installDebug --no-configuration-cache
```

LSPosed Manager 中启用模块，作用域勾选 **android**（system_server）与 **com.android.settings**。首次安装或 Hook 代码（`hook/` 下文件、`xposed_init`）修改后需完全重启手机。仅 App 层变更只需：

```
adb shell "am force-stop top.mlyr.rearsurface; am start -n top.mlyr.rearsurface/top.mlyr.rearsurface.MainActivity"
```

---

## 关键逆向发现

- Xiaomi 17 Pro 背屏 Display #1 的 flags 值 0x418B：PRESENTATION(8) + TRUSTED(128) + OWN_DISPLAY_GROUP(256) + ROTATES_WITH_CONTENT(16384)。未使用 Android 16 原生定义的 FLAG_REAR (0x2000)
- 背屏拥有独立 PowerGroup (groupId=1)，与主屏 (groupId=0) 在 PMS 层完全隔离
- 双击 WAKE 与双击 SLEEP 走两条不同输入管线：WAKE 为 KeyEvent 经 PhoneWindowManagerStubImpl → DTM，SLEEP 为 MotionEvent 经 MiuiSubscreenDoubleTapGesture → PMS
- 系统超时、电源键、双击三种熄屏路径互不重叠，仅在 Handler Sandman 收束到 sleepPowerGroupLocked
- WindowManagerServiceStub 为实现 `@MiuiStubHead` 的 vendor 扩展，实现类在运行时从外部 jar 动态加载

---

## 已知局限

| 局限 | 原因 |
|---|---|
| 电源键强制息屏无法阻止 | 需 SleepToken + DreamService + platform 签名 |
| AOD 真息屏显示不可行 | 已探索 6 条路径，均触达权限/框架壁垒 |
| 应用安装后首次需手动打开 | Android stopped state 机制 |
| PMS 实例捕获依赖首次背屏事件 | handleDualScreenCoverEvent 触发前 power 控制失效（窗口极短） |

---

## 项目结构

```
RearSurface/app/src/main/java/top/mlyr/rearsurface/
├── hook/
│   ├── SettingsHook.java           ← 注入 com.android.settings（入口改名/重定向）
│   ├── SystemServiceHook.java      ← 注入 system_server（权限/电源/保活/手势）
│   ├── HookUtil.java               ← 统一 retry + 反射工具（逐 hook 独立重试）
│   └── HookStatus.java             ← Settings.Secure 状态上报（设置页卡片数据源）
├── SubScreenService.java           ← 前台 Service (生命周期/事件源)
├── MainActivity.kt                 ← Compose 控制面板
├── presentation/
│   ├── RearDisplayStateMachine.kt  ← 状态机核心
│   ├── HostPresentation.kt         ← Presentation 窗口 + 页面生命周期
│   ├── ServicePage.kt / ServicePageManager.kt
│   ├── OverlayPage.kt / OverlayPageManager.kt
│   └── BackgroundLayer.kt         ← 永久黑底
└── service/
    ├── servicepage/
    │   ├── DesktopPage.kt          ← 点阵时钟 (Compose Canvas)
    │   ├── DashboardPage.kt        ← 系统监控仪表盘
    │   └── ScreenViewDebug.java    ← cutout/圆角标定
    └── overlaypage/
        └── Charging.kt            ← Rive 充电动画
```
